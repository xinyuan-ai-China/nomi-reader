package com.nomi.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputFilter;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 账号登录 / 注册（调用官方账号服务 AccountStore）。登录是可选的，不登录也能使用全部本地功能。
 *
 * v5 屏 02 / 03：
 * 1) 登录页只保留邮箱 + 6 位验证码，无昵称输入框、无登录/注册切换；正常状态干净留白，
 *    仅在实际失败时于表单下方显示 warn-soft 轻提示条（不展示任何内部重试策略或开发说明）；
 * 2) 验证码校验通过后：已有账户直接登录进入应用；未注册的新邮箱再弹出「设置昵称」步骤完成首次注册（可跳过）。
 */
public final class AuthUi {

    public interface Done {
        void onLoggedIn(AccountStore.Profile p);
    }

    private AuthUi() {
    }

    /** v5 邮箱验证码登录弹层（供「我的」等页切换账号时复用）。 */
    public static void show(final Activity a, final Done done) {
        final LinearLayout box = Ui.col(a);
        box.addView(Ui.tv(a, "邮箱验证码登录", 15.5f, Ui.TEXT, true));
        box.addView(Ui.spacer(a, 12));

        // 邮箱输入框（fbox：图标 + 无底输入）
        LinearLayout emailBox = Ui.row(a);
        emailBox.setGravity(Gravity.CENTER_VERTICAL);
        emailBox.setBackground(Ui.bgStroke(Ui.CARD, 14, Ui.LINE, 0.7f, a));
        emailBox.setElevation(Ui.dp(a, 2));
        emailBox.setPadding(Ui.dp(a, 13), 0, Ui.dp(a, 13), 0);
        emailBox.addView(Ui.icon(a, "mail", Ui.BRAND, 16));
        final EditText eEmail = new EditText(a);
        eEmail.setBackgroundColor(0x00000000);
        eEmail.setHint("输入邮箱地址");
        eEmail.setHintTextColor(Ui.TEXT3);
        eEmail.setTextColor(Ui.TEXT);
        eEmail.setTextSize(13.5f);
        eEmail.setSingleLine(true);
        eEmail.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        eEmail.setPadding(Ui.dp(a, 9), 0, 0, 0);
        emailBox.addView(eEmail, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        box.addView(emailBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, 48)));

        // 验证码输入框 + 获取验证码轻胶囊
        LinearLayout codeBox = Ui.row(a);
        codeBox.setGravity(Gravity.CENTER_VERTICAL);
        codeBox.setBackground(Ui.bgStroke(Ui.CARD, 14, Ui.LINE, 0.7f, a));
        codeBox.setElevation(Ui.dp(a, 2));
        codeBox.setPadding(Ui.dp(a, 13), 0, Ui.dp(a, 8), 0);
        LinearLayout.LayoutParams cblp = Ui.lpMatchWrap();
        cblp.topMargin = Ui.dp(a, 10);
        codeBox.addView(Ui.icon(a, "shield", Ui.BRAND, 16));
        final EditText eCode = new EditText(a);
        eCode.setBackgroundColor(0x00000000);
        eCode.setHint("6 位邮箱验证码");
        eCode.setHintTextColor(Ui.TEXT3);
        eCode.setTextColor(Ui.TEXT);
        eCode.setTextSize(13.5f);
        eCode.setSingleLine(true);
        eCode.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        eCode.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
        eCode.setPadding(Ui.dp(a, 9), 0, Ui.dp(a, 6), 0);
        codeBox.addView(eCode, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        final TextView sendCode = new TextView(a);
        sendCode.setText("获取验证码");
        sendCode.setTextSize(11.5f);
        sendCode.setTypeface(Ui.SANS_BOLD);
        sendCode.setTextColor(Ui.BRAND);
        sendCode.setGravity(Gravity.CENTER);
        sendCode.setPadding(Ui.dp(a, 11), Ui.dp(a, 6), Ui.dp(a, 11), Ui.dp(a, 6));
        sendCode.setBackground(Ui.bgStroke(Ui.BRAND_SOFT, 999, Ui.alpha(Ui.BRAND, 0.22f), 0.7f, a));
        sendCode.setClickable(true);
        sendCode.setFocusable(true);
        codeBox.addView(sendCode);
        box.addView(codeBox, cblp);

        // 仅在实际失败时出现的柔和 warn-soft 轻提示条（默认隐藏，正常状态干净留白）
        final TextView status = Ui.tv(a, "", 11.5f, Ui.WARN, false);
        status.setLineSpacing(Ui.dp(a, 2), 1.4f);
        status.setBackground(Ui.bg(Ui.WARN_SOFT, 12, a));
        status.setPadding(Ui.dp(a, 12), Ui.dp(a, 9), Ui.dp(a, 12), Ui.dp(a, 9));
        LinearLayout.LayoutParams slp0 = Ui.lpMatchWrap();
        slp0.topMargin = Ui.dp(a, 10);
        status.setLayoutParams(slp0);
        status.setVisibility(View.GONE);
        box.addView(status);

        final TextView go = Ui.primaryBtn(a, "验证并进入", 46);
        LinearLayout.LayoutParams glp = Ui.lpMatchWrap();
        glp.topMargin = Ui.dp(a, 12);
        box.addView(go, glp);

        final Dialog[] holder = new Dialog[1];
        final Handler cooldownHandler = new Handler(Looper.getMainLooper());
        final Runnable showErr = new Runnable() {
            @Override
            public void run() {
                if (status.getText() == null || status.getText().length() == 0) {
                    status.setVisibility(View.GONE);
                } else {
                    status.setVisibility(View.VISIBLE);
                }
            }
        };
        sendCode.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String email = eEmail.getText().toString().trim();
                if (email.length() == 0 || !looksLikeEmail(email)) {
                    status.setText("请填写正确的邮箱地址，例如 name@example.com");
                    showErr.run();
                    return;
                }
                status.setText("");
                status.setVisibility(View.GONE);
                sendCode.setEnabled(false);
                sendCode.setText("发送中…");
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            AccountStore.sendEmailCode(a, email, AccountStore.PURPOSE_LOGIN);
                            a.runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    sendCode.setEnabled(true);
                                    startCooldown(sendCode, cooldownHandler, 60);
                                    showSentReminder(a, email);
                                }
                            });
                        } catch (final Throwable t) {
                            a.runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    sendCode.setEnabled(true);
                                    sendCode.setText("获取验证码");
                                    status.setText(friendlyShort(t));
                                    showErr.run();
                                }
                            });
                        }
                    }
                }, "nomi-code-login").start();
            }
        });
        go.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String email = eEmail.getText().toString().trim();
                final String code = eCode.getText().toString().trim();
                if (email.length() == 0 || !looksLikeEmail(email)) {
                    status.setText("请填写正确的邮箱地址，例如 name@example.com");
                    showErr.run();
                    return;
                }
                if (!code.matches("\\d{6}")) {
                    status.setText("请输入 6 位数字验证码");
                    showErr.run();
                    return;
                }
                status.setText("");
                status.setVisibility(View.GONE);
                go.setEnabled(false);
                go.setText("正在验证…");
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            // 先不带昵称验证：新邮箱由服务端返回 created=true，再由客户端弹出「设置昵称」步骤完成注册资料。
                            final AccountStore.Profile p = AccountStore.loginWithCode(a, email, code, "");
                            a.runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    go.setEnabled(true);
                                    go.setText("验证并进入");
                                    if (p.created) {
                                        if (holder[0] != null) {
                                            try {
                                                holder[0].dismiss();
                                            } catch (Throwable ignored) {
                                            }
                                        }
                                        showNicknameStep(a, p, done);
                                    } else {
                                        dismissAndFinish(a, holder[0], p, done);
                                    }
                                }
                            });
                        } catch (final Throwable t) {
                            a.runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    go.setEnabled(true);
                                    go.setText("验证并进入");
                                    status.setText(friendlyShort(t));
                                    showErr.run();
                                }
                            });
                        }
                    }
                }, "nomi-code-login-verify").start();
            }
        });
        holder[0] = Ui.bottomSheet(a, "邮箱登录", box);
    }

    /**
     * v5 屏 03「设置昵称（新用户分流）」：验证码通过后仅对未注册新邮箱弹出。
     * 可跳过（自动使用邮箱前缀昵称），也可填写 0–30 字昵称完成进入。
     */
    public static void showNicknameStep(final Activity a, final AccountStore.Profile p, final Done done) {
        if (a == null || a.isFinishing()) {
            return;
        }
        final Dialog[] dlg = new Dialog[1];
        LinearLayout box = Ui.col(a);

        // ---- 标题行：user-edit 双色图标 + 「给自己取个名字吧」 + 验证通过标签
        LinearLayout head = Ui.row(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Ui.icon(a, "user-edit", Ui.BRAND, 19));
        TextView title = Ui.serif(a, "给自己取个名字吧", 18, Ui.TEXT, true);
        LinearLayout.LayoutParams tlp = Ui.lpWeight(1f);
        tlp.leftMargin = Ui.dp(a, 8);
        head.addView(title, tlp);
        LinearLayout tag = Ui.row(a);
        tag.setGravity(Gravity.CENTER_VERTICAL);
        tag.setBackground(Ui.bg(Ui.OK_SOFT, 999, a));
        tag.setPadding(Ui.dp(a, 8), Ui.dp(a, 4), Ui.dp(a, 9), Ui.dp(a, 4));
        tag.addView(Ui.icon(a, "check", Ui.OK, 11));
        TextView tagT = Ui.tv(a, "验证通过", 10.5f, Ui.OK, true);
        tagT.setPadding(Ui.dp(a, 3), 0, 0, 0);
        tag.addView(tagT);
        head.addView(tag);
        box.addView(head, Ui.lpMatchWrap());
        box.addView(Ui.spacer(a, 12));

        // ---- brand-soft 轻提示卡：为 email 取个昵称吧
        final String emailText = p.email == null || p.email.length() == 0 ? "你的邮箱" : p.email;
        String hintFull = "为 " + emailText + " 取个昵称吧，之后可在「我的」里随时修改。";
        SpannableString hintSpan = new SpannableString(hintFull);
        int s = hintFull.indexOf(emailText);
        if (s >= 0) {
            hintSpan.setSpan(new StyleSpan(android.graphics.Typeface.BOLD), s, s + emailText.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            hintSpan.setSpan(new ForegroundColorSpan(Ui.TEXT), s, s + emailText.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        TextView tip = Ui.tv(a, "", 12, Ui.TEXT2, false);
        tip.setText(hintSpan);
        tip.setLineSpacing(Ui.dp(a, 2), 1.5f);
        tip.setBackground(Ui.bg(Ui.BRAND_SOFT, 12, a));
        tip.setPadding(Ui.dp(a, 12), Ui.dp(a, 10), Ui.dp(a, 12), Ui.dp(a, 10));
        box.addView(tip, Ui.lpMatchWrap());
        box.addView(Ui.spacer(a, 12));

        // ---- 昵称输入：标签 + 0/30 计数 + 圆角输入框
        LinearLayout labelRow = Ui.row(a);
        labelRow.setGravity(Gravity.CENTER_VERTICAL);
        labelRow.addView(Ui.tv(a, "昵称（最多 30 个字）", 11, Ui.TEXT2, false), Ui.lpWeight(1f));
        final TextView counter = Ui.tnum(a, "0/30", 10.5f, Ui.TEXT3, false);
        counter.setGravity(Gravity.END);
        labelRow.addView(counter);
        box.addView(labelRow, Ui.lpMatchWrap());
        box.addView(Ui.spacer(a, 6));

        final EditText eNick = new EditText(a);
        eNick.setHint("输入昵称");
        eNick.setHintTextColor(Ui.TEXT3);
        eNick.setTextColor(Ui.TEXT);
        eNick.setTextSize(14.5f);
        eNick.setTypeface(Ui.SANS_MEDIUM);
        eNick.setSingleLine(true);
        eNick.setBackground(Ui.bgStroke(Ui.CARD, 14, Ui.LINE, 0.7f, a));
        eNick.setElevation(Ui.dp(a, 2));
        eNick.setPadding(Ui.dp(a, 14), 0, Ui.dp(a, 14), 0);
        eNick.setFilters(new InputFilter[]{new InputFilter.LengthFilter(30)});
        if (p.nickname != null && p.nickname.length() > 0) {
            eNick.setText(p.nickname);
            eNick.setSelection(eNick.getText().length());
        }
        box.addView(eNick, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, 48)));

        // 仅真实失败时出现的 warn-soft 错误条
        final TextView err = Ui.tv(a, "", 11.5f, Ui.WARN, false);
        err.setLineSpacing(Ui.dp(a, 2), 1.4f);
        err.setBackground(Ui.bg(Ui.WARN_SOFT, 12, a));
        err.setPadding(Ui.dp(a, 12), Ui.dp(a, 9), Ui.dp(a, 12), Ui.dp(a, 9));
        LinearLayout.LayoutParams elp = Ui.lpMatchWrap();
        elp.topMargin = Ui.dp(a, 10);
        err.setLayoutParams(elp);
        err.setVisibility(View.GONE);
        box.addView(err);

        final int limit = 30;
        counter.setText(eNick.getText().length() + "/" + limit);
        eNick.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                int n = s == null ? 0 : s.length();
                counter.setText(n + "/" + limit);
                counter.setTextColor(n > limit - 1 ? Ui.WARN : Ui.TEXT3);
                if (err.getVisibility() == View.VISIBLE) {
                    err.setVisibility(View.GONE);
                }
            }
        });

        final TextView finish = Ui.primaryBtn(a, "完成并进入", 46);
        LinearLayout.LayoutParams flp = Ui.lpMatchWrap();
        flp.topMargin = Ui.dp(a, 14);
        box.addView(finish, flp);

        // 底部文字按钮「先跳过」（跳过自动使用邮箱前缀）
        final TextView skip = new TextView(a);
        skip.setText("先跳过");
        skip.setTextSize(12.5f);
        skip.setTypeface(Ui.SANS_MEDIUM);
        skip.setTextColor(Ui.TEXT2);
        skip.setGravity(Gravity.CENTER);
        skip.setBackgroundColor(0x00000000);
        skip.setClickable(true);
        skip.setFocusable(true);
        skip.setContentDescription("先跳过，使用邮箱前缀作为昵称");
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, 40));
        slp.topMargin = Ui.dp(a, 8);
        box.addView(skip, slp);

        final Runnable doSkip = new Runnable() {
            @Override
            public void run() {
                try {
                    if (dlg[0] != null) {
                        dlg[0].dismiss();
                    }
                } catch (Throwable ignored) {
                }
                dismissAndFinish(a, null, p, done);
            }
        };
        skip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                doSkip.run();
            }
        });
        finish.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String nick = eNick.getText().toString().trim();
                if (nick.length() == 0) {
                    err.setText("请填写昵称，或点击下方「先跳过」");
                    err.setVisibility(View.VISIBLE);
                    return;
                }
                if (nick.length() > 30) {
                    err.setText("昵称不能超过 30 个字");
                    err.setVisibility(View.VISIBLE);
                    return;
                }
                err.setVisibility(View.GONE);
                finish.setEnabled(false);
                finish.setText("正在保存…");
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            final AccountStore.Profile updated = AccountStore.updateProfile(a, nick, p.signature == null ? "" : p.signature);
                            a.runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    finish.setEnabled(true);
                                    finish.setText("完成并进入");
                                    try {
                                        if (dlg[0] != null) {
                                            dlg[0].dismiss();
                                        }
                                    } catch (Throwable ignored) {
                                    }
                                    dismissAndFinish(a, null, updated != null ? updated : p, done);
                                }
                            });
                        } catch (final Throwable t) {
                            a.runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    finish.setEnabled(true);
                                    finish.setText("完成并进入");
                                    err.setText(friendlyShort(t));
                                    err.setVisibility(View.VISIBLE);
                                }
                            });
                        }
                    }
                }, "nomi-nickname-save").start();
            }
        });
        dlg[0] = Ui.bottomSheet(a, "", box);
    }

    private static void dismissAndFinish(Activity a, Dialog toDismiss, AccountStore.Profile p, Done done) {
        if (toDismiss != null) {
            try {
                toDismiss.dismiss();
            } catch (Throwable ignored) {
            }
        }
        String who = p == null ? "" : (p.nickname != null && p.nickname.length() > 0 ? p.nickname : (p.email == null ? "" : p.email));
        if (who.length() > 0) {
            Ui.toast(a, "已登录：" + who);
        }
        if (done != null) {
            done.onLoggedIn(p);
        }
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
                    btn.setAlpha(1f);
                    btn.setText("获取验证码");
                    return;
                }
                btn.setEnabled(false);
                btn.setAlpha(0.55f);
                btn.setText("重新发送 " + left[0] + "s");
                left[0]--;
                handler.postDelayed(tick[0], 1000);
            }
        };
        tick[0].run();
    }

    private static void showSentReminder(final Activity a, final String email) {
        if (a == null || a.isFinishing()) {
            return;
        }
        String msg = "验证码已发送至：\n" + email + "\n\n"
                + "请查收邮件并输入 6 位验证码。如未收到，可检查垃圾邮件 / 广告邮件文件夹，或稍后重新发送。";
        try {
            new AlertDialog.Builder(a)
                    .setTitle("验证码已发送")
                    .setMessage(msg)
                    .setPositiveButton("知道了", null)
                    .show();
        } catch (Throwable ignored) {
        }
    }

    /**
     * v5 面向用户的精简错误提示：只说明遇到了什么、怎么办，不暴露主机名、重试次数或内部策略。
     */
    public static String friendlyShort(Throwable t) {
        if (t == null) {
            return "操作未完成，请稍后重试";
        }
        if (t instanceof AccountStore.ApiException) {
            AccountStore.ApiException e = (AccountStore.ApiException) t;
            if (e.status == 0) {
                String code = e.code == null ? "" : e.code;
                if ("timeout".equals(code)) {
                    return "请求超时，请检查网络后重试";
                }
                if ("dns".equals(code)) {
                    return "网络解析失败，请检查网络后重试";
                }
                if ("tls".equals(code)) {
                    return "安全连接中断，请检查网络后重试";
                }
                if ("connect".equals(code) || "reset".equals(code)) {
                    return "无法连接服务器，请检查网络后重试";
                }
                return "无法连接服务器，请检查网络后重试";
            }
            if (e.status == 429) {
                return "操作太频繁，请稍后再试";
            }
            if (e.status >= 500) {
                return "服务器开小差了，请稍后再试";
            }
            String m = e.getMessage();
            if (m != null && m.length() > 0 && m.length() <= 60) {
                return m;
            }
            return "操作未完成，请稍后重试";
        }
        if (t instanceof java.net.UnknownHostException) {
            return "网络解析失败，请检查网络后重试";
        }
        if (t instanceof java.net.SocketTimeoutException) {
            return "请求超时，请检查网络后重试";
        }
        if (t instanceof java.net.ConnectException) {
            return "无法连接服务器，请检查网络后重试";
        }
        String m = t.getMessage();
        if (m != null && m.length() > 0 && m.length() <= 60 && !m.contains("http") && !m.contains("Exception")) {
            return m;
        }
        return "无法连接服务器，请检查网络后重试";
    }

    /** 兼容旧调用：统一转精简提示，避免把内部网络细节直接展示给用户。 */
    public static String friendly(Throwable t) {
        return friendlyShort(t);
    }
}
