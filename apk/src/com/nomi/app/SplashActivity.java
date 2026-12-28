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
                new int[]{0xFF1C1A66, 0xFF3A2FA8, 0xFF6B5BE0});
        root.setBackground(bg);

        LinearLayout brand = Ui.col(this);
        brandView = brand;
        brand.setGravity(Gravity.CENTER_HORIZONTAL);
        brand.setAlpha(0f);
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.gravity = Gravity.CENTER;
        root.addView(brand, blp);

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_launcher);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        logo.setContentDescription("诺眠应用图标");
        brand.addView(logo, new LinearLayout.LayoutParams(Ui.dp(this, 104), Ui.dp(this, 104)));

        TextView name = new TextView(this);
        name.setText("诺眠");
        name.setTextSize(28);
        name.setTextColor(0xFFFFFFFF);
        name.setTypeface(Ui.SANS_BOLD);
        name.setLetterSpacing(0.08f);
        name.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams nlp = Ui.lpWrap();
        nlp.topMargin = Ui.dp(this, 22);
        brand.addView(name, nlp);

        TextView latin = new TextView(this);
        latin.setText("NOMI");
        latin.setTextSize(10);
        latin.setTextColor(0xCCFFFFFF);
        latin.setLetterSpacing(0.4f);
        latin.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams llp = Ui.lpWrap();
        llp.topMargin = Ui.dp(this, 8);
        brand.addView(latin, llp);

        TextView claim = new TextView(this);
        claim.setText("把一整本书，轻轻读进梦里");
        claim.setTextSize(13.5f);
        claim.setTextColor(0xD9FFFFFF);
        claim.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams clp = Ui.lpWrap();
        clp.topMargin = Ui.dp(this, 26);
        brand.addView(claim, clp);

        TextView version = new TextView(this);
        version.setText("v" + BuildInfo.VERSION);
        version.setTextSize(10.5f);
        version.setTextColor(0x99FFFFFF);
        version.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams vlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        vlp.bottomMargin = Ui.dp(this, 28);
        root.addView(version, vlp);
        return root;
    }
}
