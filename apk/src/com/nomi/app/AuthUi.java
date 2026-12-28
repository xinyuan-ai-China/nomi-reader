package com.nomi.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 账号登录 / 注册（自托管账号服务，AccountStore）。登录是可选能力：
 * 不登录也可以使用全部本地功能。
 */
public final class AuthUi {

    public interface Done {
        void onLoggedIn(AccountStore.Profile p);
    }

    private AuthUi() {
    }

    public static void show(final Activity a, final Done done) {
        final LinearLayout box = Ui.col(a);
        final EditText eServer = Ui.edit(a, "账号服务地址（由运营方提供，如 https://nomi.example.com）", AccountStore.serverUrl(a), false);
        box.addView(Ui.formField(a, "账号服务地址", eServer));
        box.addView(Ui.tv(a, "邮箱验证码登录 / 注册", 14, Ui.TEXT, true));
        box.addView(Ui.spacer(a, 8));
        final EditText eEmail = Ui.edit(a, "邮箱", "", false);
        box.addView(Ui.formField(a, "邮箱", eEmail));
        final TextView sendCode = Ui.ghostBtn(a, "发送邮箱验证码", 42);
        box.addView(sendCode, Ui.lpMatchWrap());
        final EditText eCode = Ui.edit(a, "6 位邮箱验证码", "", false);
        LinearLayout.LayoutParams clp = Ui.lpMatchWrap();
        clp.topMargin = Ui.dp(a, 8);
        box.addView(Ui.formField(a, "验证码", eCode), clp);
        final EditText eNick = Ui.edit(a, "昵称（首次验证码登录自动注册时可选）", "", false);
        box.addView(Ui.formField(a, "昵称（可选）", eNick));
        final TextView status = Ui.tv(a, "输入邮箱获取 6 位验证码：已注册邮箱直接登录，未注册邮箱验证通过后自动注册。若收件箱未收到，请检查垃圾邮件 / 广告邮件 / 订阅邮件文件夹。", 11, Ui.TEXT3, false);
        status.setLineSpacing(Ui.dp(a, 2), 1.3f);
        box.addView(status);
        box.addView(Ui.spacer(a, 8));
        final Dialog[] holder = new Dialog[1];
        final Handler cooldownHandler = new Handler(Looper.getMainLooper());
        final Runnable applyServer = new Runnable() {
            @Override
            public void run() {
                String s = eServer.getText().toString().trim();
                if (s.length() > 0) {
                    try {
                        AccountStore.setServerUrl(a, s);
                    } catch (Throwable ignored) {
                    }
                }
            }
        };
        sendCode.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String srv = eServer.getText().toString().trim();
                if (srv.length() == 0 && AccountStore.serverUrl(a).length() == 0) {
                    status.setText("请先填写运营方提供的账号服务地址");
                    return;
                }
                applyServer.run();
                final String email = eEmail.getText().toString().trim();
                if (email.length() == 0 || !looksLikeEmail(email)) {
                    status.setText("请先填写正确的邮箱地址，例如 name@example.com");
                    return;
                }
                status.setText("正在发送验证码…");
                sendCode.setEnabled(false);
                sendCode.setText("发送中…");
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            final AccountStore.CodeResult r = AccountStore.sendEmailCode(a, email, AccountStore.PURPOSE_LOGIN);
                            a.runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    sendCode.setText("重新发送邮箱验证码");
                                    startCooldown(sendCode, cooldownHandler, 60);
                                    status.setText("验证码已发送至 " + email + "，请填写 6 位验证码后点「验证码登录 / 注册」"
                                            + (r.devCode.length() > 0 ? "（开发环境验证码 " + r.devCode + "）" : ""));
                                    showSentReminder(a, email, r.devCode);
                                }
                            });
                        } catch (final Throwable t) {
                            a.runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    sendCode.setEnabled(true);
                                    sendCode.setText("发送邮箱验证码");
                                    status.setText(friendly(t));
                                }
                            });
                        }
                    }
                }, "nomi-code-login").start();
            }
        });
        final TextView go = Ui.primaryBtn(a, "验证码登录 / 注册");
        go.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String srv = eServer.getText().toString().trim();
                if (srv.length() == 0 && AccountStore.serverUrl(a).length() == 0) {
                    status.setText("请先填写运营方提供的账号服务地址");
                    return;
                }
                applyServer.run();
                final String email = eEmail.getText().toString().trim();
                final String code = eCode.getText().toString().trim();
                final String nick = eNick.getText().toString().trim();
                status.setText("正在验证并登录…");
                go.setEnabled(false);
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            final AccountStore.Profile p = AccountStore.loginWithCode(a, email, code, nick);
                            a.runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    go.setEnabled(true);
                                    if (holder[0] != null) {
                                        holder[0].dismiss();
                                    }
                                    Ui.toast(a, "已登录：" + (p.nickname.length() > 0 ? p.nickname : p.email));
                                    if (done != null) {
                                        done.onLoggedIn(p);
                                    }
                                }
                            });
                        } catch (final Throwable t) {
                            a.runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    go.setEnabled(true);
                                    status.setText(friendly(t));
                                }
                            });
                        }
                    }
                }, "nomi-code-login-verify").start();
            }
        });
        box.addView(go, Ui.lpMatchWrap());
        holder[0] = Ui.bottomSheet(a, "邮箱验证码登录 / 注册", box);
    }

    private static boolean looksLikeEmail(String s) {
        if (s == null) {
            return false;
        }
        int at = s.indexOf('@');
        if (at <= 0 || at != s.lastIndexOf('@') || at >= s.length() - 3) {
            return false;
        }
        String domain = s.substring(at + 1);
        return s.indexOf(' ') < 0 && domain.indexOf('.') > 0 && !domain.endsWith(".");
    }

    private static void startCooldown(final TextView btn, final Handler handler, final int seconds) {
        final int[] left = {seconds};
        final Runnable[] tick = new Runnable[1];
        tick[0] = new Runnable() {
            @Override
            public void run() {
                if (left[0] <= 0) {
                    btn.setEnabled(true);
                    btn.setText("重新发送邮箱验证码");
                    return;
                }
                btn.setEnabled(false);
                btn.setText("重新发送（" + left[0] + " 秒）");
                left[0]--;
                handler.postDelayed(tick[0], 1000);
            }
        };
        tick[0].run();
    }

    private static void showSentReminder(final Activity a, final String email, final String devCode) {
        if (a == null || a.isFinishing()) {
            return;
        }
        String msg = "验证码已发送至：\n" + email + "\n\n"
                + "如果收件箱没收到，请检查：\n"
                + "· 垃圾邮件 / 广告邮件 / 订阅邮件\n"
                + "· 邮箱地址是否填写正确\n\n"
                + "同一邮箱 60 秒后可重新发送；验证码 10 分钟内有效。"
                + (devCode != null && devCode.length() > 0 ? "\n\n开发环境验证码：" + devCode : "");
        try {
            new AlertDialog.Builder(a)
                    .setTitle("验证码已发送")
                    .setMessage(msg)
                    .setPositiveButton("知道了", null)
                    .show();
        } catch (Throwable ignored) {
        }
    }

    public static String friendly(Throwable t) {
        if (t == null) {
            return "操作失败，请重试";
        }
        String m = t.getMessage();
        if (m == null || m.length() == 0) {
            m = t.toString();
        }
        if (t instanceof AccountStore.ApiException) {
            int st = ((AccountStore.ApiException) t).status;
            if (st == 0) {
                return "无法连接账号服务：" + m;
            }
        }
        return m;
    }
}
