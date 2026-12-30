package com.nomi.app;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * §5.0 品牌闪屏：仅 Logo + 应用名 + 主张 + 版本号，无任何按钮。
 * 状态机：T+0~300ms 静态底色 → T+300~900ms 品牌淡入并并行初始化 / 登录态校验 / 广告预加载
 * → T+900ms 广告决策（有填充进广告页；无填充 / 超时 / 频控 / 未同意隐私则直接进入下一屏）。
 */
public class SplashActivity extends Activity {

    private static final long BRAND_AT = 300L;
    private static final long DECIDE_AT = 900L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean gone = false;
    private View brandView;

    private final Runnable brandIn = new Runnable() {
        @Override
        public void run() {
            View brand = brandView;
            if (brand == null) {
                return;
            }
            if (Ui.isReducedMotion(SplashActivity.this)) {
                brand.setAlpha(1f);
                return;
            }
            brand.setAlpha(0f);
            brand.setTranslationY(Ui.dp(SplashActivity.this, 10));
            brand.animate().alpha(1f).translationY(0f).setDuration(420)
                    .setInterpolator(new DecelerateInterpolator()).start();
        }
    };

    private final Runnable decide = new Runnable() {
        @Override
        public void run() {
            AdManager.decide(SplashActivity.this, new AdManager.Decision() {
                @Override
                public void onDecision(boolean show, AdManager.AdCreative creative) {
                    if (gone || isFinishing()) {
                        return;
                    }
                    gone = true;
                    if (show && creative != null) {
                        Intent i = new Intent(SplashActivity.this, AdActivity.class);
                        i.putExtra("advertiser", creative.advertiser);
                        i.putExtra("title", creative.title);
                        i.putExtra("asset", creative.asset);
                        i.putExtra("duration", creative.durationSec);
                        startActivity(i);
                    } else {
                        route();
                    }
                    finish();
                    overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
                }
            });
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        CrashLog.install(this);
        Ui.init(this);
        AdManager.noteSessionStart(this);
        // 并行执行初始化与登录态校验（本机为同步轻量操作，不阻塞主线程）
        try {
            Prefs.sp(this);
            AccountStore.current(this);
            UpdateUi.autoCheck(this);
        } catch (Throwable ignored) {
        }
        setContentView(buildRoot());
        Ui.syncBars(this);
        startedAt = android.os.SystemClock.uptimeMillis();
        handler.postDelayed(brandIn, BRAND_AT);
        handler.postDelayed(decide, DECIDE_AT);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (!gone) {
            handler.removeCallbacks(brandIn);
            handler.removeCallbacks(decide);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!gone) {
            handler.removeCallbacks(brandIn);
            handler.removeCallbacks(decide);
            long elapsed = android.os.SystemClock.uptimeMillis() - startedAt;
            handler.postDelayed(brandIn, Math.max(0, BRAND_AT - elapsed));
            handler.postDelayed(decide, Math.max(0, DECIDE_AT - elapsed));
        }
    }

    private long startedAt = 0L;

    @Override
    protected void onDestroy() {
        gone = true;
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private void route() {
        Intent next;
        if (AccountStore.isLoggedIn(this)) {
            next = new Intent(this, MainActivity.class);
        } else {
            next = new Intent(this, LoginActivity.class);
        }
        try {
            startActivity(next);
        } catch (Throwable ignored) {
        }
    }

    private View buildRoot() {
        FrameLayout root = new FrameLayout(this);
        // 品牌底色：与 App 图标一致的深蓝紫渐变（纯色底，无动画）
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF0B0D16, 0xFF1E2148, 0xFF4A3525});
        root.setBackground(bg);

        LinearLayout brand = Ui.col(this);
        brandView = brand;
        brand.setGravity(Gravity.CENTER_HORIZONTAL);
        brand.setAlpha(0f);
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.gravity = Gravity.CENTER;
        root.addView(brand, blp);

        // ---- v5 月晕光环（102dp，圆角 29dp，品牌紫 → 琥珀金 145° 渐变）+ 真实 App PNG 图标（禁止重绘 Logo）
        FrameLayout halo = new FrameLayout(this);
        android.graphics.drawable.GradientDrawable haloBg = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                new int[]{0x528A8EFF, 0x42E6B86E});
        haloBg.setCornerRadius(Ui.dp(this, 29));
        halo.setBackground(haloBg);
        halo.setPadding(Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6));
        halo.setElevation(Ui.dp(this, 12));
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_launcher);
        logo.setScaleType(ImageView.ScaleType.CENTER_CROP);
        logo.setContentDescription("诺眠应用图标");
        android.graphics.drawable.GradientDrawable logoBg = new android.graphics.drawable.GradientDrawable();
        logoBg.setCornerRadius(Ui.dp(this, 23));
        logo.setBackground(logoBg);
        logo.setClipToOutline(true);
        halo.addView(logo, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(Ui.dp(this, 102), Ui.dp(this, 102));
        brand.addView(halo, hlp);

        // ---- 衬线粗体「诺眠」28sp
        TextView name = new TextView(this);
        name.setText("诺眠");
        name.setTextSize(28);
        name.setTextColor(0xFFFFFFFF);
        name.setTypeface(Ui.SERIF_BOLD);
        name.setLetterSpacing(0.12f);
        name.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams nlp = Ui.lpWrap();
        nlp.topMargin = Ui.dp(this, 18);
        brand.addView(name, nlp);

        // ---- 等宽金色 NOMI · NO MIND
        TextView latin = Ui.tnum(this, "NOMI · NO MIND", 10f, Ui.GOLD_BRIGHT, true);
        latin.setLetterSpacing(0.24f);
        latin.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams llp = Ui.lpWrap();
        llp.topMargin = Ui.dp(this, 6);
        brand.addView(latin, llp);

        // ---- 衬线主张
        TextView claim = new TextView(this);
        claim.setText("把书本揉进梦乡，哄你做一个美梦");
        claim.setTextSize(14f);
        claim.setTypeface(Ui.SERIF);
        claim.setTextColor(0xD9FFFFFF);
        claim.setLetterSpacing(0.04f);
        claim.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams clp = Ui.lpWrap();
        clp.topMargin = Ui.dp(this, 12);
        brand.addView(claim, clp);

        // ---- 3 枚精简胶囊徽章（双色矢量图标）：本地优先 / 离线朗读 / 月光助眠
        LinearLayout feats = Ui.row(this);
        feats.setGravity(Gravity.CENTER);
        feats.addView(splashChip("shield", Ui.OK, "本地优先"));
        feats.addView(splashChip("voice", Ui.BRAND, "离线朗读"));
        feats.addView(splashChip("lullaby", Ui.GOLD, "月光助眠"));
        LinearLayout.LayoutParams flp = Ui.lpWrap();
        flp.topMargin = Ui.dp(this, 14);
        brand.addView(feats, flp);

        TextView version = Ui.tnum(this, "v" + BuildInfo.VERSION, 10f, 0x99FFFFFF, false);
        version.setGravity(Gravity.CENTER);
        version.setLetterSpacing(0.12f);
        FrameLayout.LayoutParams vlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        vlp.bottomMargin = Ui.dp(this, 28);
        root.addView(version, vlp);
        return root;
    }

    /** 闪屏底部精简胶囊徽章：深色半透明胶囊 + 双色图标 + 轻文字。 */
    private LinearLayout splashChip(String iconName, int iconColor, String text) {
        LinearLayout chip = Ui.row(this);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setBackground(Ui.bgStroke(0x1FFFFFFF, 999, 0x24FFFFFF, 0.6f, this));
        chip.setPadding(Ui.dp(this, 10), Ui.dp(this, 5), Ui.dp(this, 10), Ui.dp(this, 5));
        chip.addView(Ui.icon(this, iconName, iconColor, 12));
        TextView t = Ui.tv(this, text, 10.5f, 0xD9FFFFFF, false);
        t.setPadding(Ui.dp(this, 4), 0, 0, 0);
        chip.addView(t);
        LinearLayout.LayoutParams lp = Ui.lpWrap();
        lp.leftMargin = Ui.dp(this, 3);
        lp.rightMargin = Ui.dp(this, 3);
        chip.setLayoutParams(lp);
        return chip;
    }
}
