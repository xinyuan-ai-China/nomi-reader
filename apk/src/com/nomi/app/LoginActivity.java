package com.nomi.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * §5.1 登录引导页（独立于品牌闪屏）：Logo + 应用名 + 主张 + 登录按钮组 + 协议小字。
 * 「先随便听听」无需登录即可进入 App。隐私政策首次使用前必须同意。
 */
public class LoginActivity extends Activity {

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
        if (AccountStore.isLoggedIn(this) && UiPrivacy.accepted(this)) {
            enterMain();
        }
    }

    private void askPrivacy() {
        new AlertDialog.Builder(this)
                .setTitle("隐私与本地优先说明")
                .setMessage("诺眠把书籍、进度、书签与设置默认保存在你的设备本机，不会自动上传。\n\n"
                        + "· 账号与云同步为可选功能：使用运营方提供的账号服务，通过邮箱验证码登录 / 自动注册；\n"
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

    private void showProviderUnavailable(final String name) {
        LinearLayout box = Ui.col(this);
        TextView t = Ui.tv(this, name + "需要接入对应的登录服务商。当前版本内置的是用户可自行部署的邮箱账号服务：登录后可在多台设备同步书签、进度与设置；不登录也能完整使用全部本地功能。", 13, Ui.TEXT2, false);
        t.setLineSpacing(Ui.dp(this, 3), 1.5f);
        box.addView(t);
        box.addView(Ui.spacer(this, 14));
        TextView mail = Ui.primaryBtn(this, "使用邮箱账号登录 / 注册");
        mail.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                AuthUi.show(LoginActivity.this, new AuthUi.Done() {
                    @Override
                    public void onLoggedIn(AccountStore.Profile p) {
                        enterMain();
                    }
                });
            }
        });
        box.addView(mail);
        Ui.bottomSheet(this, name, box);
    }

    private View buildRoot() {
        LinearLayout root = Ui.col(this);
        root.setBackgroundColor(Ui.BG);
        root.setPadding(Ui.dp(this, 28), 0, Ui.dp(this, 28), Ui.dp(this, 24));

        LinearLayout hero = Ui.col(this);
        hero.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        root.addView(hero, hlp);

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_launcher);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        logo.setContentDescription("诺眠应用图标");
        hero.addView(logo, new LinearLayout.LayoutParams(Ui.dp(this, 92), Ui.dp(this, 92)));

        TextView name = Ui.tv(this, "诺眠", 26, Ui.TEXT, true);
        name.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams nlp = Ui.lpWrap();
        nlp.topMargin = Ui.dp(this, 16);
        hero.addView(name, nlp);

        TextView latin = Ui.tv(this, "NOMI", 10, Ui.TEXT3, false);
        latin.setLetterSpacing(0.4f);
        latin.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams llp = Ui.lpWrap();
        llp.topMargin = Ui.dp(this, 4);
        hero.addView(latin, llp);

        TextView slogan = Ui.tv(this, "把一整本书，轻轻读进梦里", 13.5f, Ui.TEXT2, false);
        slogan.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams slp = Ui.lpWrap();
        slp.topMargin = Ui.dp(this, 16);
        hero.addView(slogan, slp);

        TextView phone = Ui.primaryBtn(this, "邮箱验证码登录 / 注册");
        phone.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                AuthUi.show(LoginActivity.this, new AuthUi.Done() {
                    @Override
                    public void onLoggedIn(AccountStore.Profile p) {
                        enterMain();
                    }
                });
            }
        });
        root.addView(phone, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 50)));

        TextView wechat = Ui.ghostBtn(this, "先随便听听（游客，无需登录）");
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 50));
        wlp.topMargin = Ui.dp(this, 10);
        wechat.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                enterMain();
            }
        });
        root.addView(wechat, wlp);

        TextView guest = Ui.textBtn(this, "先随便听听", Ui.TEXT2);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        glp.gravity = Gravity.CENTER_HORIZONTAL;
        glp.topMargin = Ui.dp(this, 6);
        guest.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                enterMain();
            }
        });
        root.addView(guest, glp);

        LinearLayout agreeRow = Ui.row(this);
        agreeRow.setGravity(Gravity.CENTER);
        agreeRow.setPadding(0, Ui.dp(this, 14), 0, 0);
        TextView pre = Ui.tv(this, "登录即代表同意", 10.5f, Ui.TEXT3, false);
        agreeRow.addView(pre);
        TextView user = Ui.tv(this, "《用户协议》", 10.5f, Ui.BRAND, false);
        user.setClickable(true);
        user.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LegalDocs.show(LoginActivity.this, LegalDocs.TITLE_AGREEMENT, LegalDocs.AGREEMENT);
            }
        });
        agreeRow.addView(user);
        agreeRow.addView(Ui.tv(this, "与", 10.5f, Ui.TEXT3, false));
        TextView privacy = Ui.tv(this, "《隐私政策》", 10.5f, Ui.BRAND, false);
        privacy.setClickable(true);
        privacy.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LegalDocs.show(LoginActivity.this, LegalDocs.TITLE_PRIVACY, LegalDocs.PRIVACY);
            }
        });
        agreeRow.addView(privacy);
        root.addView(agreeRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return root;
    }

    private void showDoc(String title, String body) {
        LinearLayout box = Ui.col(this);
        TextView t = Ui.tv(this, body, 13, Ui.TEXT2, false);
        t.setLineSpacing(Ui.dp(this, 3), 1.55f);
        box.addView(t);
        box.addView(Ui.spacer(this, 10));
        TextView ok = Ui.primaryBtn(this, "我知道了");
        box.addView(ok);
        final android.app.Dialog d = Ui.bottomSheet(this, title, box);
        ok.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    d.dismiss();
                } catch (Throwable ignored) {
                }
            }
        });
    }
}
