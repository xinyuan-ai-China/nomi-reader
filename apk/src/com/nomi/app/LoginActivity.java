package com.nomi.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * v5 屏 02「邮箱登录」：极简登录页（真实 App PNG 图标 + 月晕光环 + 仅邮箱 / 6 位验证码）。
 * - 无昵称输入框、无登录/注册切换；
 * - 正常状态保持干净留白，仅在实际失败时于表单下方显示 warn-soft 轻提示条（简洁自然文案，不展示内部重试策略）；
 * - 验证通过后：已有账号直接进入；未注册新邮箱进入 v5 屏 03「设置昵称」分流。
 */
public class LoginActivity extends Activity {

    private final Handler cooldownHandler = new Handler(Looper.getMainLooper());
    private EditText eEmail;
    private EditText eCode;
    private TextView sendCode;
    private TextView errorStrip;
    private TextView goBtn;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.init(this);
        setContentView(buildRoot());
        Ui.syncBars(this);
        if (!UiPrivacy.accepted(this)) {
            askPrivacy();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (AccountStore.isLoggedIn(this) && UiPrivacy.accepted(this) && (errorStrip == null || errorStrip.getVisibility() == View.GONE)) {
            // 仅当确认已登录且不是正在展示错误时自动进入；登录成功回调会显式 enterMain
        }
    }

    @Override
    protected void onDestroy() {
        cooldownHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private void askPrivacy() {
        new AlertDialog.Builder(this)
                .setTitle("隐私与本地优先说明")
                .setMessage("诺眠把书籍、进度、书签与设置默认保存在你的设备本机，不会自动上传。\n\n"
                        + "· 账号与云同步为可选功能，使用邮箱验证码登录；\n"
                        + "· 仅在你同意后才会初始化广告与统计；\n"
                        + "· 你可以随时在「设置 → 关于」查看说明。\n\n同意《用户协议》与《隐私政策》后继续使用。")
                .setCancelable(false)
                .setNegativeButton("不同意并退出", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        finishAffinity();
                    }
                })
                .setPositiveButton("同意并继续", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        UiPrivacy.setAccepted(LoginActivity.this, true);
                    }
                })
                .show();
    }

    private void enterMain() {
        try {
            startActivity(new Intent(this, MainActivity.class));
        } catch (Throwable ignored) {
        }
        finish();
    }

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    private View buildRoot() {
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        sv.setBackground(Ui.heroBg(this));

        LinearLayout root = Ui.col(this);
        int navH = 0;
        try {
            int rid = getResources().getIdentifier("navigation_bar_height", "dimen", "android");
            if (rid > 0) {
                navH = getResources().getDimensionPixelSize(rid);
            }
        } catch (Throwable ignored) {
        }
        root.setPadding(dp(22), dp(14), dp(22), dp(18) + navH);

        // ---- 顶部：返回（游客进入） + 居中标题「邮箱登录」
        LinearLayout top = Ui.row(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout back = new FrameLayout(this);
        back.setBackground(Ui.bgStroke(Ui.CARD, 999, Ui.LINE, 0.7f, this));
        back.setElevation(dp(2));
        back.setContentDescription("返回");
        back.setClickable(true);
        back.setFocusable(true);
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                enterMain();
            }
        });
        FrameLayout.LayoutParams blpic = new FrameLayout.LayoutParams(dp(18), dp(18));
        blpic.gravity = Gravity.CENTER;
        back.addView(Ui.icon(this, "back", Ui.TEXT2, 18), blpic);
        top.addView(back, new LinearLayout.LayoutParams(dp(36), dp(36)));
        TextView title = Ui.tv(this, "邮箱登录", 15.5f, Ui.TEXT, true);
        title.setGravity(Gravity.CENTER);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        View spacer = new View(this);
        top.addView(spacer, new LinearLayout.LayoutParams(dp(36), dp(36)));
        root.addView(top, Ui.lpMatchWrap());

        // 顶部弹性留白：把品牌区与登录卡托到屏幕黄金视觉中心，不再顶在最上方
        View topFlex = new View(this);
        topFlex.setMinimumHeight(dp(24));
        root.addView(topFlex, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.75f));

        // ---- 真实 App PNG 图标 + 柔月光晕（圆角裁剪，无厚重暗框）
        FrameLayout halo = new FrameLayout(this);
        halo.setBackground(Ui.bgGradient(Ui.alpha(Ui.BRAND, 0.28f), Ui.alpha(Ui.GOLD, 0.22f), 24, this));
        halo.setPadding(dp(2), dp(2), dp(2), dp(2));
        halo.setElevation(dp(8));
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_launcher);
        logo.setScaleType(ImageView.ScaleType.CENTER_CROP);
        logo.setContentDescription("诺眠应用图标");
        logo.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View view, android.graphics.Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(21));
            }
        });
        logo.setClipToOutline(true);
        halo.addView(logo, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(88), dp(88));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        root.addView(halo, hlp);

        TextView name = Ui.serif(this, "诺眠 · NOMI", 25, Ui.TEXT, true);
        name.setGravity(Gravity.CENTER);
        name.setLetterSpacing(0.06f);
        LinearLayout.LayoutParams nlp = Ui.lpMatchWrap();
        nlp.topMargin = dp(16);
        root.addView(name, nlp);

        TextView en = Ui.tnum(this, "NO MIND · 放空思绪", 10f, Ui.GOLD, true);
        en.setGravity(Gravity.CENTER);
        en.setLetterSpacing(0.18f);
        LinearLayout.LayoutParams elp = Ui.lpMatchWrap();
        elp.topMargin = dp(5);
        root.addView(en, elp);

        TextView slogan = Ui.serif(this, "把书本揉进梦乡，哄你做一个美梦", 12.5f, Ui.TEXT2, false);
        slogan.setGravity(Gravity.CENTER);
        slogan.setLetterSpacing(0.04f);
        LinearLayout.LayoutParams slp = Ui.lpMatchWrap();
        slp.topMargin = dp(6);
        root.addView(slogan, slp);

        // ---- 三枚精简胶囊徽章（配双色矢量图标）
        LinearLayout feats = Ui.row(this);
        feats.setGravity(Gravity.CENTER);
        feats.addView(loginChip("shield", Ui.OK, "本地优先"));
        feats.addView(loginChip("voice", Ui.BRAND, "离线朗读"));
        feats.addView(loginChip("sync", Ui.GOLD, "可选云同步"));
        LinearLayout.LayoutParams flp = Ui.lpWrap();
        flp.gravity = Gravity.CENTER_HORIZONTAL;
        flp.topMargin = dp(14);
        root.addView(feats, flp);

        // ---- 居中浮层登录卡：把输入框与操作按钮收进统一卡片，视觉有重心、不空荡
        LinearLayout form = Ui.col(this);
        form.setBackground(Ui.bgStroke(Ui.CARD, 22, Ui.LINE, 0.8f, this));
        form.setElevation(dp(6));
        form.setPadding(dp(16), dp(20), dp(16), dp(18));
        LinearLayout.LayoutParams fmlp = Ui.lpMatchWrap();
        fmlp.topMargin = dp(28);

        LinearLayout emailBox = Ui.row(this);
        emailBox.setGravity(Gravity.CENTER_VERTICAL);
        emailBox.setBackground(Ui.bgStroke(Ui.isNight() ? Ui.CARD2 : Ui.FILL, 14, Ui.LINE, 0.8f, this));
        emailBox.setPadding(dp(14), 0, dp(14), 0);
        emailBox.addView(Ui.icon(this, "mail", Ui.BRAND, 17));
        eEmail = new EditText(this);
        eEmail.setBackgroundColor(0x00000000);
        eEmail.setHint("输入邮箱地址");
        eEmail.setHintTextColor(Ui.TEXT3);
        eEmail.setTextColor(Ui.TEXT);
        eEmail.setTextSize(14f);
        eEmail.setSingleLine(true);
        eEmail.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        eEmail.setPadding(dp(10), 0, 0, 0);
        eEmail.setContentDescription("邮箱地址");
        emailBox.addView(eEmail, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        form.addView(emailBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50)));

        LinearLayout codeBox = Ui.row(this);
        codeBox.setGravity(Gravity.CENTER_VERTICAL);
        codeBox.setBackground(Ui.bgStroke(Ui.isNight() ? Ui.CARD2 : Ui.FILL, 14, Ui.LINE, 0.8f, this));
        codeBox.setPadding(dp(14), 0, dp(8), 0);
        LinearLayout.LayoutParams cblp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50));
        cblp.topMargin = dp(12);
        codeBox.addView(Ui.icon(this, "shield", Ui.BRAND, 17));
        eCode = new EditText(this);
        eCode.setBackgroundColor(0x00000000);
        eCode.setHint("6 位邮箱验证码");
        eCode.setHintTextColor(Ui.TEXT3);
        eCode.setTextColor(Ui.TEXT);
        eCode.setTextSize(14f);
        eCode.setSingleLine(true);
        eCode.setInputType(InputType.TYPE_CLASS_NUMBER);
        eCode.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
        eCode.setPadding(dp(10), 0, dp(6), 0);
        eCode.setContentDescription("邮箱验证码");
        codeBox.addView(eCode, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        sendCode = new TextView(this);
        sendCode.setText("获取验证码");
        sendCode.setTextSize(12f);
        sendCode.setTypeface(Ui.SANS_BOLD);
        sendCode.setTextColor(Ui.BRAND);
        sendCode.setGravity(Gravity.CENTER);
        sendCode.setPadding(dp(12), dp(7), dp(12), dp(7));
        sendCode.setBackground(Ui.bgStroke(Ui.BRAND_SOFT, 999, Ui.alpha(Ui.BRAND, 0.25f), 0.7f, this));
        sendCode.setClickable(true);
        sendCode.setFocusable(true);
        sendCode.setContentDescription("获取邮箱验证码");
        codeBox.addView(sendCode);
        form.addView(codeBox, cblp);

        // 仅在真实失败时出现的柔和 warn-soft 轻提示条
        errorStrip = Ui.tv(this, "", 11.5f, Ui.WARN, false);
        errorStrip.setLineSpacing(dp(2), 1.4f);
        errorStrip.setBackground(Ui.bg(Ui.WARN_SOFT, 12, this));
        errorStrip.setPadding(dp(12), dp(9), dp(12), dp(9));
        LinearLayout.LayoutParams errlp = Ui.lpMatchWrap();
        errlp.topMargin = dp(10);
        errorStrip.setLayoutParams(errlp);
        errorStrip.setVisibility(View.GONE);
        form.addView(errorStrip);

        goBtn = Ui.primaryBtn(this, "验证并进入", 48);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        glp.topMargin = dp(18);
        form.addView(goBtn, glp);

        TextView guest = Ui.ghostBtn(this, "先随便听听（暂不登录）", 44);
        guest.setContentDescription("游客模式进入");
        guest.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                enterMain();
            }
        });
        LinearLayout.LayoutParams glp2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        glp2.topMargin = dp(10);
        form.addView(guest, glp2);
        root.addView(form, fmlp);

        // 底部弹性留白：把协议行自然沉到底部，消除大面积空白断层
        View botFlex = new View(this);
        botFlex.setMinimumHeight(dp(24));
        root.addView(botFlex, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));

        // ---- 协议行（沉底居中）
        LinearLayout agreeRow = Ui.row(this);
        agreeRow.setGravity(Gravity.CENTER);
        agreeRow.setPadding(0, dp(8), 0, dp(4));
        agreeRow.addView(Ui.tv(this, "登录即代表同意", 9.8f, Ui.TEXT3, false));
        TextView user = Ui.tv(this, "《用户协议》", 9.8f, Ui.BRAND, false);
        user.setClickable(true);
        user.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LegalDocs.show(LoginActivity.this, LegalDocs.TITLE_AGREEMENT, LegalDocs.AGREEMENT);
            }
        });
        agreeRow.addView(user);
        agreeRow.addView(Ui.tv(this, "与", 9.8f, Ui.TEXT3, false));
        TextView privacy = Ui.tv(this, "《隐私政策》", 9.8f, Ui.BRAND, false);
        privacy.setClickable(true);
        privacy.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LegalDocs.show(LoginActivity.this, LegalDocs.TITLE_PRIVACY, LegalDocs.PRIVACY);
            }
        });
        agreeRow.addView(privacy);
        LinearLayout.LayoutParams alpq = Ui.lpWrap();
        alpq.gravity = Gravity.CENTER_HORIZONTAL;
        alpq.topMargin = dp(4);
        root.addView(agreeRow, alpq);

        sv.addView(root, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        bindActions();
        return sv;
    }

    private LinearLayout loginChip(String iconName, int iconColor, String text) {
        LinearLayout chip = Ui.row(this);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setBackground(Ui.bgStroke(Ui.CARD, 999, Ui.LINE, 0.7f, this));
        chip.setElevation(dp(1));
        chip.setPadding(dp(9), dp(5), dp(10), dp(5));
        chip.addView(Ui.icon(this, iconName, iconColor, 13));
        TextView t = Ui.tv(this, text, 10.5f, Ui.TEXT2, false);
        t.setPadding(dp(4), 0, 0, 0);
        chip.addView(t);
        LinearLayout.LayoutParams lp = Ui.lpWrap();
        lp.leftMargin = dp(3);
        lp.rightMargin = dp(3);
        chip.setLayoutParams(lp);
        return chip;
    }

    private void showError(String msg) {
        if (errorStrip == null) {
            return;
        }
        if (msg == null || msg.length() == 0) {
            errorStrip.setVisibility(View.GONE);
            return;
        }
        errorStrip.setText(msg);
        errorStrip.setVisibility(View.VISIBLE);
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

    private void startCooldown(final int seconds) {
        final int[] left = {seconds};
        final Runnable[] tick = new Runnable[1];
        tick[0] = new Runnable() {
            @Override
            public void run() {
                if (isFinishing() || sendCode == null) {
                    return;
                }
                if (left[0] <= 0) {
                    sendCode.setEnabled(true);
                    sendCode.setText("获取验证码");
                    sendCode.setAlpha(1f);
                    return;
                }
                sendCode.setEnabled(false);
                sendCode.setAlpha(0.55f);
                sendCode.setText("重新发送 " + left[0] + "s");
                left[0]--;
                cooldownHandler.postDelayed(tick[0], 1000);
            }
        };
        tick[0].run();
    }

    private void showSentReminder(String email) {
        if (isFinishing()) {
            return;
        }
        try {
            new AlertDialog.Builder(this)
                    .setTitle("验证码已发送")
                    .setMessage("验证码已发送至：\n" + email + "\n\n如未收到，请检查垃圾邮件 / 广告邮件 / 订阅邮件，并确认邮箱地址填写正确。同一邮箱 60 秒后可重新发送，验证码 10 分钟内有效。")
                    .setPositiveButton("知道了", null)
                    .show();
        } catch (Throwable ignored) {
        }
    }

    private void bindActions() {
        sendCode.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String email = eEmail.getText().toString().trim();
                if (email.length() == 0 || !looksLikeEmail(email)) {
                    showError("请填写正确的邮箱地址，例如 name@example.com");
                    return;
                }
                showError("");
                sendCode.setEnabled(false);
                sendCode.setText("发送中…");
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            AccountStore.sendEmailCode(LoginActivity.this, email, AccountStore.PURPOSE_LOGIN);
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    if (isFinishing()) {
                                        return;
                                    }
                                    startCooldown(60);
                                    showSentReminder(email);
                                }
                            });
                        } catch (final Throwable t) {
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    if (isFinishing()) {
                                        return;
                                    }
                                    sendCode.setEnabled(true);
                                    sendCode.setText("获取验证码");
                                    showError(AuthUi.friendlyShort(t));
                                }
                            });
                        }
                    }
                }, "nomi-code-login").start();
            }
        });
        goBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String email = eEmail.getText().toString().trim();
                final String code = eCode.getText().toString().trim();
                if (email.length() == 0 || !looksLikeEmail(email)) {
                    showError("请填写正确的邮箱地址，例如 name@example.com");
                    return;
                }
                if (!code.matches("\\d{6}")) {
                    showError("请输入 6 位数字验证码");
                    return;
                }
                showError("");
                goBtn.setEnabled(false);
                goBtn.setText("正在验证…");
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            final AccountStore.Profile p = AccountStore.loginWithCode(LoginActivity.this, email, code, "");
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    if (isFinishing()) {
                                        return;
                                    }
                                    goBtn.setEnabled(true);
                                    goBtn.setText("验证并进入");
                                    if (p.created) {
                                        AuthUi.showNicknameStep(LoginActivity.this, p, new AuthUi.Done() {
                                            @Override
                                            public void onLoggedIn(AccountStore.Profile profile) {
                                                enterMain();
                                            }
                                        });
                                    } else {
                                        Ui.toast(LoginActivity.this, "已登录：" + (p.nickname.length() > 0 ? p.nickname : p.email));
                                        enterMain();
                                    }
                                }
                            });
                        } catch (final Throwable t) {
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    if (isFinishing()) {
                                        return;
                                    }
                                    goBtn.setEnabled(true);
                                    goBtn.setText("验证并进入");
                                    showError(AuthUi.friendlyShort(t));
                                }
                            });
                        }
                    }
                }, "nomi-code-login-verify").start();
            }
        });
    }
}
