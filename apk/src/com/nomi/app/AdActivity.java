package com.nomi.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** §5.0 广告展示页：全屏 9:16 素材 + 右上角跳过（热区 ≥44×44）+ 左下角「广告」标识，最长 5 秒。 */
public class AdActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private int remain = 5;
    private TextView skip;
    private boolean finished = false;
    private String advertiser = "";
    private String clickUrl = "";

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (finished) {
                return;
            }
            if (remain <= 1) {
                leave(false);
                return;
            }
            remain--;
            skip.setText("跳过 " + remain);
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.init(this);
        advertiser = getIntent() == null ? "" : getIntent().getStringExtra("advertiser");
        String asset = getIntent() == null ? "" : getIntent().getStringExtra("asset");
        clickUrl = getIntent() == null ? "" : getIntent().getStringExtra("clickUrl");
        if (advertiser == null) {
            advertiser = "";
        }
        int duration = getIntent() == null ? 5 : getIntent().getIntExtra("duration", 5);
        remain = Math.max(1, Math.min(5, duration));

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF0B0C12);
        // 素材未就绪时使用品牌底色，禁止白屏 / 黑屏闪烁
        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        boolean loaded = false;
        if (asset != null && asset.length() > 0) {
            try {
                if (asset.startsWith("/") || asset.startsWith("file:")) {
                    Bitmap bm = BitmapFactory.decodeFile(asset.startsWith("file:") ? android.net.Uri.parse(asset).getPath() : asset);
                    if (bm != null) {
                        img.setImageBitmap(bm);
                        loaded = true;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (!loaded) {
            // 素材加载失败立即收起
            leave(false);
            return;
        }
        root.addView(img, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        final View clickArea = new View(this);
        clickArea.setClickable(true);
        clickArea.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                AdManager.track(AdActivity.this, "ad_click", advertiser);
                // 不自动跳转外部链接、不自动下载；仅提示
                Ui.toast(AdActivity.this, "广告详情需广告主页面提供，当前未自动跳转");
            }
        });
        FrameLayout.LayoutParams calp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        // 与跳过按钮保持 ≥8dp 间距
        calp.topMargin = Ui.dp(this, 68);
        root.addView(clickArea, calp);

        // 跳过：右上角，点击热区 44×44 以上
        FrameLayout skipWrap = new FrameLayout(this);
        skipWrap.setClickable(true);
        skipWrap.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                leave(true);
            }
        });
        GradientDrawableHelper.pill(skipWrap, 0x66000000);
        skip = new TextView(this);
        skip.setText("跳过 " + remain);
        skip.setTextSize(12);
        skip.setTextColor(0xFFFFFFFF);
        skip.setGravity(Gravity.CENTER);
        skip.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 12), 0);
        skipWrap.addView(skip, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 30), Gravity.CENTER));
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 44));
        slp.gravity = Gravity.TOP | Gravity.END;
        slp.topMargin = Ui.dp(this, 12);
        slp.rightMargin = Ui.dp(this, 16);
        root.addView(skipWrap, slp);

        // 广告标识：左下角
        TextView label = new TextView(this);
        label.setText("广告 · " + (advertiser.length() > 0 ? advertiser : "广告主"));
        label.setTextSize(9.5f);
        label.setTextColor(0xCCFFFFFF);
        label.setPadding(Ui.dp(this, 8), Ui.dp(this, 4), Ui.dp(this, 8), Ui.dp(this, 4));
        label.setBackground(Ui.bg(0x66000000, 6, this));
        FrameLayout.LayoutParams llp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.gravity = Gravity.BOTTOM | Gravity.START;
        llp.leftMargin = Ui.dp(this, 16);
        llp.bottomMargin = Ui.dp(this, 22);
        root.addView(label, llp);

        setContentView(root);
        AdManager.track(this, "ad_impression", advertiser);
        handler.postDelayed(tick, 1000);
    }

    private static final class GradientDrawableHelper {
        static void pill(View v, int color) {
            android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
            g.setColor(color);
            g.setCornerRadius(v.getResources().getDisplayMetrics().density * 15);
            v.setBackground(g);
        }
    }

    @Override
    public void onBackPressed() {
        leave(true);
    }

    private void leave(boolean skipped) {
        if (finished) {
            return;
        }
        finished = true;
        handler.removeCallbacksAndMessages(null);
        if (skipped) {
            AdManager.track(this, "ad_skip", advertiser);
        }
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
        finish();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (!finished) {
            handler.removeCallbacks(tick);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!finished) {
            handler.removeCallbacks(tick);
            handler.postDelayed(tick, 1000);
        }
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
