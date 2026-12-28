package com.nomi.app;

import android.app.Activity;
import android.app.Dialog;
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
        final TextView status = Ui.tv(a, "输入邮箱并获取 6 位邮箱验证码：已注册邮箱直接登录，未注册邮箱验证通过后自动注册。不再提供密码登录与本机免验证码账号。", 11, Ui.TEXT3, false);
        status.setLineSpacing(Ui.dp(a, 2), 1.3f);
        box.addView(status);
        box.addView(Ui.spacer(a, 8));
        final Dialog[] holder = new Dialog[1];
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
                status.setText("正在发送验证码…");
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            final AccountStore.CodeResult r = AccountStore.sendEmailCode(a, email, AccountStore.PURPOSE_LOGIN);
                            a.runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    status.setText("验证码已发送，请查收邮箱并填写后点「验证码登录 / 注册」"
                                            + (r.devCode.length() > 0 ? "（开发环境验证码 " + r.devCode + "）" : ""));
                                }
                            });
                        } catch (final Throwable t) {
                            a.runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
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
