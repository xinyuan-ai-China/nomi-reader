package com.nomi.app;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * v2 home: four tabs — 资产 (books + audio + bookmarks) · 发现 (search / community) ·
 * 聆听 (player console, §5.7) · 我的 (personal homepage, §5.16).
 * Bottom floating glass capsule 高 60 / 左右 12 / 距底 22 with a glass mini player above it.
 */
public class MainActivity extends Activity implements PlaybackConsole.Host, MeTab.Host, PlaybackSheets.MixHost {

    private static final int REQ_IMPORT = 101;
    private static final int REQ_NOTIF = 102;
    private static final int REQ_MUSIC = 103;
    private static final int REQ_PICK_LRC = 104;

    private static final int TAB_ASSETS = 0;
    private static final int TAB_DISCOVER = 1;
    private static final int TAB_LISTEN = 2;
    private static final int TAB_ME = 3;

    private static final String[] NAV_ICONS = {"assets", "discover", "listen", "me"};
    private static final String[] NAV_TEXTS = {"资产", "发现", "聆听", "我的"};

    private final LinearLayout[] navItems = new LinearLayout[4];
    private final android.widget.ImageView[] navIcons = new android.widget.ImageView[4];
    private final TextView[] navLabels = new TextView[4];
    private static final Map<String, String> DURATION_CACHE = new HashMap<>();

    private FrameLayout container;
    private int tab = TAB_ASSETS;
    private int assetsFilter = 0; // 0 all · 1 books · 2 audio · 3 bookmarks
    private View consoleView;
    private boolean importing = false;
    private boolean musicImportFromConsole = false;
    /** Track waiting for a user-picked .lrc lyrics file (REQ_PICK_LRC). */
    private String pendingLrcMusic = "";
    private Dialog sheet;
    private Dialog miniSheet;
    private final java.util.Set<String> coverTried = new java.util.HashSet<>();
    private final Runnable reopenMiniSheet = new Runnable() {
        @Override
        public void run() {
            if (resumed && !isFinishing()) {
                showMiniControls();
            }
        }
    };

    // ---- bottom glass dock
    private LinearLayout miniBar;
    private FrameLayout miniCoverBox;
    private TextView miniTitle;
    private TextView miniSub;
    private TextView miniPlay;
    private String miniCoverKey = "";

    private boolean resumed = false;
    private final Handler ticker = new Handler(Looper.getMainLooper());
    private final Runnable tickRunnable = new Runnable() {
        @Override
        public void run() {
            if (!resumed) {
                return;
            }
            updateMiniBar();
            try {
                VolumeGuard.check(MainActivity.this);
            } catch (Throwable ignored) {
            }
            ticker.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        CrashLog.install(this);
        Ui.init(this);
        super.onCreate(savedInstanceState);
        Ui.init(this);
        int wanted = TAB_ASSETS;
        if (savedInstanceState != null) {
            wanted = savedInstanceState.getInt("tab", TAB_ASSETS);
        }
        String t = getIntent() == null ? null : getIntent().getStringExtra("tab");
        if (t != null) {
            wanted = parseTab(t);
        }
        if (savedInstanceState == null) {
            // A fresh launch (not a background activity resuming): a leftover "timer exit pending" flag
            // from a previous process must never close the newly launched app.
            Prefs.setTimerExitPending(this, false);
        }
        setContentView(buildRoot());
        Ui.syncBars(this);
        switchTab(wanted);
        if (getIntent() != null && getIntent().getBooleanExtra("openMusic", false)) {
            getIntent().removeExtra("openMusic");
            container.post(new Runnable() {
                @Override
                public void run() {
                    showPlaylist();
                }
            });
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            try {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent == null) {
            return;
        }
        String t = intent.getStringExtra("tab");
        if (t != null) {
            switchTab(parseTab(t));
        }
        if (intent.getBooleanExtra("openMusic", false)) {
            intent.removeExtra("openMusic");
            showPlaylist();
        }
    }

    private static int parseTab(String t) {
        if ("discover".equals(t) || "1".equals(t)) {
            return TAB_DISCOVER;
        }
        if ("player".equals(t) || "listen".equals(t) || "2".equals(t)) {
            return TAB_LISTEN;
        }
        if ("me".equals(t) || "3".equals(t)) {
            return TAB_ME;
        }
        return TAB_ASSETS;
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!Ui.ensureTheme(this)) {
            return;
        }
        Ui.syncBars(this);
        TimerUi.onResume(this);
        UpdateUi.onResume(this);
        // v1.2.0+: 每次启动 / 回到前台检查一次（内部按 24 小时节流，每天自动检测一次新版本）
        UpdateUi.autoCheck(this);
        if (tab == TAB_ASSETS || tab == TAB_DISCOVER || tab == TAB_ME) {
            switchTab(tab);
        } else {
            // 重建播放页，让背景与文字颜色跟随最新的主题 token（播放状态保存在 PlaybackService 静态字段中）
            consoleView = null;
            switchTab(TAB_LISTEN);
        }
        resumed = true;
        ticker.removeCallbacks(tickRunnable);
        ticker.post(tickRunnable);
        CrashLog.showPendingDialog(this);
        refreshProfileIfStale();
    }

    private long lastProfileRefreshAt = 0L;

    /**
     * Refreshes the cached account profile at most once per minute when resuming, so a NOMI PRO
     * purchase / redemption made on another device (or in the browser) is reflected promptly.
     */
    private void refreshProfileIfStale() {
        if (!AccountStore.isLoggedIn(this)) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastProfileRefreshAt < 60_000L) {
            return;
        }
        lastProfileRefreshAt = now;
        final boolean wasPro = MeTab.isProActive(this);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    AccountStore.refresh(MainActivity.this);
                } catch (Throwable ignored) {
                    return;
                }
                final boolean nowPro = MeTab.isProActive(MainActivity.this);
                if (wasPro != nowPro) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (!isFinishing()) {
                                refreshMe();
                            }
                        }
                    });
                }
            }
        }, "nomi-profile-refresh").start();
    }

    @Override
    protected void onPause() {
        resumed = false;
        ticker.removeCallbacks(tickRunnable);
        ticker.removeCallbacks(reopenMiniSheet);
        TimerUi.onPause(this);
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt("tab", tab);
    }

    @Override
    protected void onDestroy() {
        ticker.removeCallbacks(tickRunnable);
        ticker.removeCallbacks(reopenMiniSheet);
        closeSheets();
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_NOTIF && grantResults != null && grantResults.length > 0
                && grantResults[0] != PackageManager.PERMISSION_GRANTED) {
            Ui.toast(this, "未授予通知权限：后台朗读仍可进行，但状态栏看不到媒体控制按钮");
        }
    }

    // ------------------------------------------------------------------ root / dock

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    private View buildRoot() {
        LinearLayout root = Ui.col(this);
        root.setBackground(Ui.pageBg(this));
        root.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        container = new FrameLayout(this);
        container.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(container);

        LinearLayout dock = Ui.col(this);
        dock.setPadding(dp(12), 0, dp(12), dp(10));

        // ---- glass mini player (floats above the capsule tab) · v5 圆角 17 / 高约 51
        miniBar = Ui.row(this);
        miniBar.setBackground(Ui.glass(this, 17));
        miniBar.setElevation(dp(10));
        miniBar.setPadding(dp(10), dp(7), dp(10), dp(7));
        LinearLayout.LayoutParams mblp = Ui.lpMatchWrap();
        mblp.bottomMargin = dp(8);
        miniBar.setLayoutParams(mblp);
        miniBar.setClickable(true);
        miniBar.setFocusable(true);
        miniBar.setContentDescription("打开播放控制");
        miniBar.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showMiniControls();
            }
        });
        miniCoverBox = new FrameLayout(this);
        miniCoverBox.setLayoutParams(new LinearLayout.LayoutParams(dp(36), dp(36)));
        miniBar.addView(miniCoverBox);
        LinearLayout mtxt = Ui.col(this);
        LinearLayout.LayoutParams mtlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        mtlp.leftMargin = dp(10);
        mtlp.rightMargin = dp(8);
        mtxt.setLayoutParams(mtlp);
        miniTitle = Ui.tv(this, "", 13, Ui.TEXT, true);
        miniTitle.setSingleLine(true);
        miniTitle.setEllipsize(TextUtils.TruncateAt.END);
        mtxt.addView(miniTitle);
        miniSub = Ui.tv(this, "", 10.5f, Ui.TEXT3, false);
        miniSub.setSingleLine(true);
        miniSub.setEllipsize(TextUtils.TruncateAt.END);
        miniSub.setPadding(0, dp(2), 0, 0);
        mtxt.addView(miniSub);
        miniBar.addView(mtxt);
        miniPlay = new TextView(this);
        miniPlay.setText("");
        miniPlay.setTextColor(Ui.isNight() ? 0xFF090B14 : 0xFFFFFFFF);
        miniPlay.setGravity(Gravity.CENTER);
        miniPlay.setBackground(Ui.brandGrad(this, 999));
        miniPlay.setLayoutParams(new LinearLayout.LayoutParams(dp(34), dp(34)));
        setMiniPlayIcon("play");
        miniPlay.setContentDescription("播放或暂停");
        miniPlay.setClickable(true);
        miniPlay.setFocusable(true);
        miniPlay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // v0.9.3: the mini bar opens the playback options sheet (book + music controls)
                showMiniControls();
            }
        });
        miniBar.addView(miniPlay);
        FrameLayout miniClose = new FrameLayout(this);
        miniClose.setContentDescription("停止播放");
        miniClose.setClickable(true);
        miniClose.setFocusable(true);
        FrameLayout.LayoutParams mclp = new FrameLayout.LayoutParams(dp(15), dp(15));
        mclp.gravity = Gravity.CENTER;
        miniClose.addView(Ui.icon(this, "close", Ui.TEXT3, 15), mclp);
        miniClose.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stopEverything();
            }
        });
        miniBar.addView(miniClose, new LinearLayout.LayoutParams(dp(30), dp(34)));
        miniBar.setVisibility(View.GONE);
        dock.addView(miniBar);

        // ---- floating glass capsule tab: v5 高 56、圆角 28、选中项为 brand-soft 药丸
        LinearLayout nav = Ui.row(this);
        nav.setBackground(Ui.glass(this, 28));
        nav.setElevation(dp(14));
        nav.setPadding(dp(5), dp(4), dp(5), dp(4));
        for (int i = 0; i < 4; i++) {
            final int which = i;
            LinearLayout item = Ui.col(this);
            item.setGravity(Gravity.CENTER);
            item.setClickable(true);
            item.setFocusable(true);
            item.setContentDescription(NAV_TEXTS[i]);
            item.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (which == TAB_DISCOVER) {
                        if (tab != TAB_DISCOVER) {
                            openDiscover();
                        }
                    } else if (tab != which) {
                        switchTab(which);
                    }
                }
            });
            android.widget.ImageView ic = Ui.icon(this, NAV_ICONS[i], Ui.TEXT3, 20);
            item.addView(ic);
            TextView lb = Ui.tv(this, NAV_TEXTS[i], 10, Ui.TEXT3, false);
            lb.setGravity(Gravity.CENTER);
            lb.setPadding(0, dp(1), 0, 0);
            item.addView(lb);
            navItems[i] = item;
            navIcons[i] = ic;
            navLabels[i] = lb;
            nav.addView(item, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        }
        LinearLayout.LayoutParams navlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        dock.addView(nav, navlp);
        root.addView(dock, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return root;
    }

    private void updateNav() {
        for (int i = 0; i < 4; i++) {
            boolean sel = i == tab;
            navItems[i].setSelected(sel);
            if (sel) {
                navItems[i].setBackground(Ui.bg(Ui.BRAND_SOFT, 999, this));
            } else {
                navItems[i].setBackground(Ui.bg(0x00000000, 999, this));
            }
            Ui.tintIcon(navIcons[i], sel ? Ui.BRAND : Ui.TEXT3);
            navLabels[i].setTextColor(sel ? Ui.BRAND : Ui.TEXT3);
            navLabels[i].setTypeface(sel ? Ui.SANS_BOLD : Ui.SANS);
        }
    }

    /** 发现功能仅对已登录用户开放；游客点击时先引导登录。 */
    private void openDiscover() {
        if (AccountStore.isLoggedIn(this)) {
            switchTab(TAB_DISCOVER);
            return;
        }
        Ui.toast(this, "登录后即可使用发现功能");
        AuthUi.show(this, new AuthUi.Done() {
            @Override
            public void onLoggedIn(AccountStore.Profile p) {
                if (!isFinishing()) {
                    switchTab(TAB_DISCOVER);
                }
            }
        });
    }

    private void switchTab(int t) {
        tab = Math.max(0, Math.min(3, t));
        if (tab == TAB_DISCOVER && !AccountStore.isLoggedIn(this)) {
            tab = TAB_ME;
            Ui.toast(this, "登录后即可使用发现功能");
        }
        closeSheets();
        container.removeAllViews();
        if (tab == TAB_ASSETS) {
            container.addView(buildAssets(), new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else if (tab == TAB_DISCOVER) {
            View dv = DiscoverTab.create(this, new DiscoverTab.Host() {
                @Override
                public void openMe() {
                    switchTab(TAB_ME);
                }
            });
            container.addView(dv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } else if (tab == TAB_LISTEN) {
            if (consoleView == null) {
                consoleView = PlaybackConsole.create(this, this);
            }
            if (consoleView.getParent() instanceof ViewGroup) {
                ((ViewGroup) consoleView.getParent()).removeView(consoleView);
            }
            container.addView(consoleView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            PlaybackConsole.onHostResume(consoleView);
            PlaybackConsole.onTabShown(consoleView);
        } else {
            container.addView(MeTab.create(this, this), new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        updateNav();
        updateMiniBar();
    }

    // ------------------------------------------------------------------ mini player

    private void updateMiniBar() {
        if (miniBar == null) {
            return;
        }
        // The 聆听 tab has its own full controls (book + music pages), so the floating mini bar is hidden there.
        if (tab == TAB_LISTEN) {
            if (miniBar.getVisibility() != View.GONE) {
                miniBar.setVisibility(View.GONE);
            }
            return;
        }
        boolean reading = PlaybackService.stateScript != null;
        boolean music = Ambience.musicPlaying() || Ambience.isMusicPaused();
        boolean noise = Ambience.noisePlaying();
        if (!reading && !music && !noise) {
            miniBar.setVisibility(View.GONE);
            return;
        }
        String title;
        String sub;
        String glyph;
        String coverTitle;
        if (reading) {
            title = PlaybackService.stateBookTitle != null && PlaybackService.stateBookTitle.length() > 0
                    ? PlaybackService.stateBookTitle
                    : (Library.get(this, PlaybackService.stateBookId) != null ? Library.get(this, PlaybackService.stateBookId).title : "正在朗读");
            sub = "第 " + (PlaybackService.stateChapter + 1) + " 章 · " + ScriptBuilder.modeLabel(PlaybackService.stateMode)
                    + " · " + PlaybackSheets.currentVoiceLabel(this);
            glyph = PlaybackService.statePlaying ? "Ⅱ" : (PlaybackService.statePreparing ? "…" : "▶");
            coverTitle = title;
        } else if (music) {
            String cur = Ambience.currentMusicName();
            title = cur != null && cur.length() > 0 ? cur : "纯音乐";
            sub = "纯音乐 · " + Ambience.musicPlayModeLabel(this);
            glyph = Ambience.musicPlaying() ? "Ⅱ" : "▶";
            coverTitle = "♪";
        } else {
            title = Ambience.labelFor(this, Ambience.currentNoiseId());
            sub = "白噪声 · 循环播放";
            glyph = "■";
            coverTitle = "≈";
        }
        if (miniBar.getVisibility() != View.VISIBLE) {
            miniBar.setVisibility(View.VISIBLE);
        }
        miniTitle.setText(title);
        miniSub.setText(sub);
        String iconName = ("Ⅱ".equals(glyph) || "■".equals(glyph)) ? "pause" : "play";
        if (!iconName.equals(miniPlay.getTag())) {
            setMiniPlayIcon(iconName);
        }
        if (!coverTitle.equals(miniCoverKey)) {
            miniCoverKey = coverTitle;
            miniCoverBox.removeAllViews();
            if ("♪".equals(coverTitle) || "≈".equals(coverTitle)) {
                FrameLayout icBox = new FrameLayout(this);
                icBox.setBackground(Ui.creamGrad(this, 9));
                FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(dp(18), dp(18));
                ilp.gravity = Gravity.CENTER;
                icBox.addView(Ui.icon(this, "♪".equals(coverTitle) ? "music" : "whitenoise", Ui.BRAND_INK, 18), ilp);
                miniCoverBox.addView(icBox, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            } else {
                View cv = Ui.bookCover(this, coverTitle, "", 36, 36, 9);
                miniCoverBox.addView(cv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
        }
    }

    private void setMiniPlayIcon(String name) {
        if (miniPlay == null) {
            return;
        }
        miniPlay.setTag(name);
        miniPlay.setText("");
        android.graphics.drawable.Drawable d = getDrawable(NomiRes.id(name));
        if (d != null) {
            d = d.mutate();
            d.setTint(Ui.isNight() ? 0xFF090B14 : 0xFFFFFFFF);
            int px = dp(15);
            d.setBounds(0, 0, px, px);
            int pad = Math.max(0, (dp(34) - px) / 2);
            miniPlay.setPadding(pad, 0, pad, 0);
        }
        miniPlay.setCompoundDrawables(d, null, null, null);
    }

    private void toggleMiniPlay() {
        if (PlaybackService.stateScript != null) {
            PlaybackService svc = PlaybackService.get();
            if (svc != null) {
                svc.togglePause();
            } else {
                String bid = PlaybackService.stateBookId;
                if (bid != null && bid.length() > 0 && Library.get(this, bid) != null) {
                    PlaybackService.play(this, bid, PlaybackService.stateChapter, PlaybackService.stateMode, PlaybackService.stateSeg);
                }
            }
        } else if (Ambience.musicPlaying() || Ambience.isMusicPaused()) {
            if (Ambience.musicNames(this).isEmpty()) {
                showPlaylist();
                return;
            }
            Ambience.toggleMusic(this);
            MusicService.send(this, MusicService.ACTION_SYNC);
        } else if (Ambience.noisePlaying()) {
            Ambience.stopNoise();
            Prefs.setAmbEnabled(this, false);
        } else {
            switchTab(TAB_LISTEN);
            return;
        }
        updateMiniBar();
        PlaybackConsole.onHostResume(consoleView);
    }

    // ------------------------------------------------------------------ mini player options sheet

    private void reopenMiniSheetSoon() {
        ticker.removeCallbacks(reopenMiniSheet);
        ticker.postDelayed(reopenMiniSheet, 160L);
    }

    private TextView miniBtn(String label, boolean primary) {
        TextView b = primary ? Ui.primaryBtn(this, label, 38) : Ui.ghostBtn(this, label, 38);
        b.setTextSize(12.5f);
        b.setPadding(dp(4), 0, dp(4), 0);
        b.setSingleLine(true);
        return b;
    }

    private String miniMusicTitle() {
        String nm = null;
        String cur = Ambience.currentMusicName();
        if (cur != null && cur.length() > 0) {
            nm = cur;
        }
        if (nm == null) {
            String t = Prefs.musicTrack(this);
            if (t != null && t.length() > 0) {
                nm = t;
            }
        }
        if (nm == null) {
            List<String> names = Ambience.musicNames(this);
            if (!names.isEmpty()) {
                nm = names.get(0);
            }
        }
        if (nm == null) {
            return "本地音乐";
        }
        try {
            MusicMeta.Meta m = MusicMeta.read(this, nm);
            if (m != null && m.title != null && m.title.trim().length() > 0) {
                return m.title.trim();
            }
        } catch (Throwable ignored) {
        }
        return nm;
    }

    private void styleMiniPlayBtn(TextView b, boolean playing) {
        if (b == null) {
            return;
        }
        if (playing) {
            b.setText("暂停");
            b.setTextColor(Ui.BRAND);
            b.setTypeface(Ui.SANS_BOLD);
            b.setBackground(Ui.bgStroke(Ui.CARD, 12, Ui.BRAND, 1.2f, this));
        } else {
            b.setText("继续播放");
            b.setTextColor(Ui.BRAND_INK);
            b.setTypeface(Ui.SANS_BOLD);
            b.setBackground(Ui.brandGrad(this, 12));
        }
    }

    private void styleMiniStatePill(TextView pill, boolean playing, String playingLabel, String pausedLabel) {
        if (pill == null) {
            return;
        }
        pill.setText(playing ? playingLabel : pausedLabel);
        pill.setTextColor(playing ? Ui.OK : Ui.TEXT3);
        pill.setBackground(Ui.bg(playing ? Ui.OK_SOFT : Ui.FILL, 999, this));
    }

    /**
     * Tapping the floating mini player opens this sheet: one card for book narration, one for music.
     * Each card updates in place (no dismiss/reopen bounce) and shows unmistakable playing vs paused state.
     */
    private void showMiniControls() {
        if (isFinishing()) {
            return;
        }
        ticker.removeCallbacks(reopenMiniSheet);
        if (miniSheet != null) {
            try {
                miniSheet.dismiss();
            } catch (Throwable ignored) {
            }
            miniSheet = null;
        }
        final Dialog[] holder = new Dialog[1];
        final Runnable close = new Runnable() {
            @Override
            public void run() {
                try {
                    if (holder[0] != null) {
                        holder[0].dismiss();
                    }
                } catch (Throwable ignored) {
                }
            }
        };

        LinearLayout box = Ui.col(this);
        boolean reading = PlaybackService.stateScript != null;
        boolean musicActive = Ambience.musicPlaying() || Ambience.isMusicPaused();
        boolean hasMusicLib = !Ambience.musicNames(this).isEmpty();
        boolean showMusic = musicActive || hasMusicLib;
        boolean noise = Ambience.noisePlaying();

        if (!reading && !showMusic && !noise) {
            TextView t = Ui.tv(this, "现在没有正在播放的内容。", 13, Ui.TEXT2, false);
            t.setPadding(dp(2), dp(4), dp(2), dp(6));
            box.addView(t, Ui.lpMatchWrap());
        }

        final TextView[] bookSubRef = new TextView[1];
        final TextView[] bookPillRef = new TextView[1];
        final TextView[] bookPlayRef = new TextView[1];
        final TextView[] musicTitleRef = new TextView[1];
        final TextView[] musicSubRef = new TextView[1];
        final TextView[] musicPillRef = new TextView[1];
        final TextView[] musicPlayRef = new TextView[1];

        final Runnable refreshInPlace = new Runnable() {
            @Override
            public void run() {
                if (bookSubRef[0] != null) {
                    boolean bp = PlaybackService.statePlaying;
                    String bState = bp ? "正在朗读"
                            : (PlaybackService.statePreparing ? "正在准备" : (PlaybackService.statePaused ? "已暂停" : "已停止"));
                    bookSubRef[0].setText("书籍朗读 · 第 " + (PlaybackService.stateChapter + 1) + " 章 · "
                            + ScriptBuilder.modeLabel(PlaybackService.stateMode) + " · " + bState);
                    styleMiniStatePill(bookPillRef[0], bp, "正在朗读", PlaybackService.statePreparing ? "准备中" : "已暂停");
                    styleMiniPlayBtn(bookPlayRef[0], bp);
                }
                if (musicSubRef[0] != null) {
                    boolean mp = Ambience.musicPlaying();
                    boolean ma = mp || Ambience.isMusicPaused();
                    if (musicTitleRef[0] != null) {
                        musicTitleRef[0].setText(miniMusicTitle());
                    }
                    String mState = ma ? (mp ? "正在播放" : "已暂停") : "未在播放";
                    musicSubRef[0].setText("音乐播放 · " + Ambience.musicPlayModeLabel(MainActivity.this) + " · " + mState);
                    styleMiniStatePill(musicPillRef[0], mp, "正在播放", ma ? "已暂停" : "未播放");
                    styleMiniPlayBtn(musicPlayRef[0], mp);
                }
                updateMiniBar();
            }
        };
        final Runnable scheduleRefresh = new Runnable() {
            @Override
            public void run() {
                refreshInPlace.run();
                ticker.postDelayed(refreshInPlace, 140L);
            }
        };

        // ---- book narration card
        if (reading) {
            String title = PlaybackService.stateBookTitle != null && PlaybackService.stateBookTitle.length() > 0
                    ? PlaybackService.stateBookTitle : null;
            if (title == null || title.length() == 0) {
                Library.Book b = Library.get(this, PlaybackService.stateBookId);
                title = b != null && b.title != null && b.title.length() > 0 ? b.title : "正在朗读";
            }
            LinearLayout card = Ui.cardBox(this, 16, 14, 12);
            LinearLayout.LayoutParams clp = Ui.lpMatchWrap();
            clp.bottomMargin = dp(10);
            LinearLayout headRow = Ui.row(this);
            headRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView tvTitle = Ui.tv(this, title, 15, Ui.TEXT, true);
            tvTitle.setSingleLine(true);
            tvTitle.setEllipsize(TextUtils.TruncateAt.END);
            headRow.addView(tvTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView bPill = Ui.tv(this, "", 10.5f, Ui.OK, true);
            bPill.setPadding(dp(8), dp(3), dp(8), dp(3));
            LinearLayout.LayoutParams bpLp = Ui.lpWrap();
            bpLp.leftMargin = dp(8);
            headRow.addView(bPill, bpLp);
            card.addView(headRow, Ui.lpMatchWrap());
            bookPillRef[0] = bPill;

            TextView tvSub = Ui.tv(this, "", 11.5f, Ui.TEXT3, false);
            tvSub.setSingleLine(true);
            tvSub.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams slp = Ui.lpMatchWrap();
            slp.topMargin = dp(3);
            card.addView(tvSub, slp);
            bookSubRef[0] = tvSub;

            LinearLayout row = Ui.row(this);
            LinearLayout.LayoutParams rlp = Ui.lpMatchWrap();
            rlp.topMargin = dp(10);
            card.addView(row, rlp);
            TextView bPrev = miniBtn("上一段", false);
            bPrev.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    PlaybackService svc = PlaybackService.get();
                    if (svc != null) {
                        svc.prevSeg();
                    }
                    scheduleRefresh.run();
                }
            });
            row.addView(bPrev, btnLp(0));
            TextView bPlay = miniBtn("暂停", true);
            bookPlayRef[0] = bPlay;
            bPlay.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    toggleBookFromMini();
                    scheduleRefresh.run();
                }
            });
            row.addView(bPlay, btnLp(1));
            TextView bNext = miniBtn("下一段", false);
            bNext.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    PlaybackService svc = PlaybackService.get();
                    if (svc != null) {
                        svc.nextSeg();
                    }
                    scheduleRefresh.run();
                }
            });
            row.addView(bNext, btnLp(2));
            TextView bOpen = miniBtn("朗读页", false);
            bOpen.setContentDescription("进入播放页朗读");
            bOpen.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    close.run();
                    switchTab(TAB_LISTEN);
                    PlaybackConsole.showPage(consoleView, 0);
                }
            });
            row.addView(bOpen, btnLp(3));
            box.addView(card, clp);
        }

        // ---- music card
        if (showMusic) {
            LinearLayout card = Ui.cardBox(this, 16, 14, 12);
            LinearLayout.LayoutParams clp = Ui.lpMatchWrap();
            clp.bottomMargin = dp(10);
            LinearLayout headRow = Ui.row(this);
            headRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView tvTitle = Ui.tv(this, miniMusicTitle(), 15, Ui.TEXT, true);
            tvTitle.setSingleLine(true);
            tvTitle.setEllipsize(TextUtils.TruncateAt.END);
            headRow.addView(tvTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            musicTitleRef[0] = tvTitle;
            TextView mPill = Ui.tv(this, "", 10.5f, Ui.OK, true);
            mPill.setPadding(dp(8), dp(3), dp(8), dp(3));
            LinearLayout.LayoutParams mpLp = Ui.lpWrap();
            mpLp.leftMargin = dp(8);
            headRow.addView(mPill, mpLp);
            card.addView(headRow, Ui.lpMatchWrap());
            musicPillRef[0] = mPill;

            TextView tvSub = Ui.tv(this, "", 11.5f, Ui.TEXT3, false);
            tvSub.setSingleLine(true);
            tvSub.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams slp = Ui.lpMatchWrap();
            slp.topMargin = dp(3);
            card.addView(tvSub, slp);
            musicSubRef[0] = tvSub;

            LinearLayout row = Ui.row(this);
            LinearLayout.LayoutParams rlp = Ui.lpMatchWrap();
            rlp.topMargin = dp(10);
            card.addView(row, rlp);
            TextView mPrev = miniBtn("上一首", false);
            mPrev.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (!Ambience.musicNames(MainActivity.this).isEmpty()) {
                        Ambience.prevMusic(MainActivity.this);
                        MusicService.send(MainActivity.this, MusicService.ACTION_SYNC);
                    }
                    scheduleRefresh.run();
                }
            });
            row.addView(mPrev, btnLp(0));
            TextView mPlay = miniBtn("暂停", true);
            musicPlayRef[0] = mPlay;
            mPlay.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (Ambience.musicNames(MainActivity.this).isEmpty()) {
                        Ui.toast(MainActivity.this, "曲库还没有音乐，先到音乐页导入一首吧");
                    } else {
                        Ambience.toggleMusic(MainActivity.this);
                        MusicService.send(MainActivity.this, MusicService.ACTION_SYNC);
                    }
                    scheduleRefresh.run();
                }
            });
            row.addView(mPlay, btnLp(1));
            TextView mNext = miniBtn("下一首", false);
            mNext.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (!Ambience.musicNames(MainActivity.this).isEmpty()) {
                        Ambience.nextMusic(MainActivity.this);
                        MusicService.send(MainActivity.this, MusicService.ACTION_SYNC);
                    }
                    scheduleRefresh.run();
                }
            });
            row.addView(mNext, btnLp(2));
            TextView mOpen = miniBtn("音乐页", false);
            mOpen.setContentDescription("进入播放页音乐");
            mOpen.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    close.run();
                    switchTab(TAB_LISTEN);
                    PlaybackConsole.showPage(consoleView, 1);
                }
            });
            row.addView(mOpen, btnLp(3));
            box.addView(card, clp);
        }
        refreshInPlace.run();

        // ---- white noise row
        if (noise) {
            LinearLayout card = Ui.cardBox(this, 16, 14, 12);
            LinearLayout.LayoutParams clp = Ui.lpMatchWrap();
            clp.bottomMargin = dp(10);
            TextView tvTitle = Ui.tv(this, Ambience.labelFor(this, Ambience.currentNoiseId()) + " · 白噪声循环播放中", 13, Ui.TEXT, false);
            card.addView(tvTitle, Ui.lpMatchWrap());
            TextView stopNoise = miniBtn("停止白噪声", false);
            LinearLayout.LayoutParams nlp = Ui.lpMatchWrap();
            nlp.topMargin = dp(10);
            nlp.height = dp(38);
            stopNoise.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Ambience.stopNoise();
                    Prefs.setAmbEnabled(MainActivity.this, false);
                    close.run();
                    reopenMiniSheetSoon();
                }
            });
            card.addView(stopNoise, nlp);
            box.addView(card, clp);
        }

        if (reading || showMusic || noise) {
            TextView stopAll = Ui.dangerBtn(this, "停止全部播放");
            LinearLayout.LayoutParams stlp = Ui.lpMatchWrap();
            stlp.topMargin = dp(4);
            stopAll.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    close.run();
                    stopEverything();
                }
            });
            box.addView(stopAll, stlp);
        }

        Dialog d = Ui.bottomSheet(this, "播放控制", box);
        holder[0] = d;
        miniSheet = d;
    }

    private LinearLayout.LayoutParams btnLp(int index) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(38), 1f);
        if (index > 0) {
            lp.leftMargin = dp(7);
        }
        return lp;
    }

    private void toggleBookFromMini() {
        if (PlaybackService.stateScript != null) {
            PlaybackService svc = PlaybackService.get();
            if (svc != null) {
                svc.togglePause();
            } else {
                String bid = PlaybackService.stateBookId;
                if (bid != null && bid.length() > 0 && Library.get(this, bid) != null) {
                    PlaybackService.play(this, bid, PlaybackService.stateChapter, PlaybackService.stateMode, PlaybackService.stateSeg);
                }
            }
        } else {
            switchTab(TAB_LISTEN);
        }
        updateMiniBar();
        PlaybackConsole.onHostResume(consoleView);
    }

    private void stopEverything() {
        PlaybackService svc = PlaybackService.get();
        if (svc != null) {
            svc.stopAll();
        }
        try {
            Ambience.stop();
        } catch (Throwable ignored) {
        }
        Prefs.setAmbEnabled(this, false);
        MusicService.send(this, MusicService.ACTION_SYNC);
        updateMiniBar();
        PlaybackConsole.onHostResume(consoleView);
    }

    // ------------------------------------------------------------------ Host: PlaybackConsole

    @Override
    public void goToShelf() {
        switchTab(TAB_ASSETS);
    }

    @Override
    public void goToMe() {
        switchTab(TAB_ME);
    }

    /** PlaybackConsole entry: open the reader in "follow narration" mode (live highlight + auto scroll). */
    @Override
    public void openReader(String bookId) {
        openFollowReader(bookId);
    }

    private void openFollowReader(String bookId) {
        if (bookId == null || Library.get(this, bookId) == null) {
            Ui.toast(this, "这本书已不在资产里");
            return;
        }
        Intent i = new Intent(this, ReaderActivity.class);
        i.putExtra("bookId", bookId);
        i.putExtra("follow", true);
        if (bookId.equals(PlaybackService.stateBookId) && PlaybackService.stateScript != null) {
            i.putExtra("chapter", PlaybackService.stateChapter);
            i.putExtra("seg", 0);
        }
        startActivity(i);
    }

    // ------------------------------------------------------------------ Host: MeTab

    @Override
    public void openSettings() {
        startActivity(new Intent(this, SettingsActivity.class));
    }

    @Override
    public void openReader(String bookId, int chapter, int seg) {
        if (bookId == null || Library.get(this, bookId) == null) {
            Ui.toast(this, "这本书已不在资产里");
            return;
        }
        Intent i = new Intent(this, ReaderActivity.class);
        i.putExtra("bookId", bookId);
        if (chapter >= 0) {
            i.putExtra("chapter", chapter);
            i.putExtra("seg", Math.max(0, seg));
        }
        startActivity(i);
    }

    @Override
    public void startListening(String bookId, int chapter, int seg) {
        if (bookId == null || Library.get(this, bookId) == null) {
            Ui.toast(this, "这本书已不在资产里");
            return;
        }
        String mode = PlaybackSheets.currentMode(this, bookId);
        PlaybackService.play(this, bookId, Math.max(0, chapter), mode, Math.max(0, seg));
        switchTab(TAB_LISTEN);
    }

    @Override
    public void refreshMe() {
        if (tab == TAB_ME) {
            switchTab(TAB_ME);
        }
    }

    // ------------------------------------------------------------------ Host: importMusic / MixHost

    @Override
    public void importMusic() {
        musicImportFromConsole = true;
        pickMusic();
    }

    @Override
    public void onChanged() {
        updateMiniBar();
        PlaybackConsole.onHostResume(consoleView);
    }

    private void showPlaylist() {
        closeSheets();
        MusicUi.show(this, new MusicUi.Host() {
            @Override
            public void importMusic() {
                importMusic();
            }
        });
    }

    // ------------------------------------------------------------------ sheet helpers

    private void closeSheets() {
        if (sheet != null) {
            try {
                sheet.dismiss();
            } catch (Throwable ignored) {
            }
            sheet = null;
        }
        if (miniSheet != null) {
            try {
                miniSheet.dismiss();
            } catch (Throwable ignored) {
            }
            miniSheet = null;
        }
        PlaybackSheets.dismissTracked();
        MusicUi.dismiss();
    }

    private LinearLayout sheetAction(String glyph, String title, String sub, boolean danger, View.OnClickListener l) {
        LinearLayout row = Ui.row(this);
        row.setBackground(Ui.bg(Ui.FILL, 12, this));
        row.setPadding(dp(10), dp(10), dp(10), dp(10));
        LinearLayout.LayoutParams lp = Ui.lpMatchWrap();
        lp.bottomMargin = dp(8);
        row.setLayoutParams(lp);
        // 旧字符 glyph 统一映射为 ic_nomi_* 双色图标（仅作为内部映射键，绝不再直接绘制字符）
        String icName;
        if ("▶".equals(glyph)) {
            icName = "play";
        } else if ("Ⅱ".equals(glyph)) {
            icName = "pause";
        } else if ("✦".equals(glyph)) {
            icName = "sparkle";
        } else if ("❑".equals(glyph)) {
            icName = "bookmark";
        } else if ("♪".equals(glyph)) {
            icName = "music";
        } else if ("≈".equals(glyph)) {
            icName = "whitenoise";
        } else {
            icName = "more";
        }
        FrameLayout icBox = new FrameLayout(this);
        icBox.setBackground(Ui.bg(danger ? Ui.bgSoft(Ui.WARN) : Ui.BRAND_SOFT, 11, this));
        FrameLayout.LayoutParams iclp = new FrameLayout.LayoutParams(dp(16), dp(16));
        iclp.gravity = Gravity.CENTER;
        icBox.addView(Ui.icon(this, icName, danger ? Ui.WARN : Ui.BRAND, 16), iclp);
        row.addView(icBox, new LinearLayout.LayoutParams(dp(34), dp(34)));
        LinearLayout col = Ui.col(this);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.leftMargin = dp(11);
        col.setLayoutParams(clp);
        col.addView(Ui.tv(this, title, 14, danger ? (Ui.isNight() ? Ui.WARN : 0xFFC0562A) : Ui.TEXT, true));
        if (sub != null && sub.length() > 0) {
            TextView st = Ui.tv(this, sub, 11, Ui.TEXT3, false);
            st.setPadding(0, dp(2), 0, 0);
            col.addView(st);
        }
        row.addView(col);
        row.addView(Ui.icon(this, "chev", Ui.TEXT3, 15));
        row.setClickable(true);
        row.setFocusable(true);
        row.setContentDescription(title);
        row.setOnClickListener(l);
        return row;
    }

    private LinearLayout sheetHeader(String title, String action, View.OnClickListener onAction) {
        LinearLayout row = Ui.row(this);
        row.addView(Ui.tv(this, title, 18, Ui.TEXT, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (action != null) {
            TextView act = Ui.tv(this, action, 13, Ui.BRAND, true);
            act.setPadding(dp(10), dp(6), dp(2), dp(6));
            act.setClickable(true);
            act.setFocusable(true);
            if (onAction != null) {
                act.setOnClickListener(onAction);
            }
            row.addView(act);
        }
        LinearLayout.LayoutParams lp = Ui.lpMatchWrap();
        lp.bottomMargin = dp(12);
        row.setLayoutParams(lp);
        return row;
    }

    // ------------------------------------------------------------------ assets page (§5.2)

    private TextView avatarButton() {
        AccountStore.Profile p = AccountStore.current(this);
        String name = "访";
        if (p != null && p.loggedIn) {
            if (p.nickname != null && p.nickname.trim().length() > 0) {
                name = p.nickname.trim();
            } else if (p.email != null && p.email.trim().length() > 0) {
                name = p.email.trim();
            }
        }
        String ch = new String(Character.toChars(name.codePointAt(0)));
        TextView av = new TextView(this);
        av.setText(ch.toUpperCase(Locale.ROOT));
        av.setTextSize(14);
        av.setTypeface(Ui.SANS_BOLD);
        av.setTextColor(0xFFFFFFFF);
        av.setGravity(Gravity.CENTER);
        av.setBackground(Ui.brandGrad(this, 999));
        av.setElevation(dp(2));
        av.setLayoutParams(new LinearLayout.LayoutParams(dp(36), dp(36)));
        av.setClickable(true);
        av.setFocusable(true);
        av.setContentDescription("个人主页");
        av.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchTab(TAB_ME);
            }
        });
        return av;
    }

    /** 三枚迷你音柱（继续聆听眉题前的 eq 律动标记）。 */
    private LinearLayout eqBars() {
        LinearLayout eq = Ui.row(this);
        eq.setGravity(Gravity.BOTTOM);
        int[] hs = {5, 9, 6};
        for (int i = 0; i < hs.length; i++) {
            View bar = new View(this);
            bar.setBackground(Ui.bg(Ui.BRAND, 1.5f, this));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(2), dp(hs[i]));
            if (i > 0) {
                lp.leftMargin = dp(1.5f);
            }
            eq.addView(bar, lp);
        }
        return eq;
    }

    /** v5 资产页「继续聆听」主卡：封面 52×68 + 眉题 + 书名 / 进度 / 声线 + 进度条 + 渐变播放圆钮。 */
    private View buildContinueCard() {
        String bid = Prefs.lastBookId(this);
        if (bid == null || bid.length() == 0) {
            return null;
        }
        final Library.Book lb = Library.get(this, bid);
        if (lb == null) {
            return null;
        }
        final int ch = Math.max(0, PlaybackSheets.currentChapter(this, bid));
        final int seg = Math.max(0, PlaybackSheets.currentSeg(this, bid));
        final String mode = ScriptBuilder.modeLabel(PlaybackSheets.currentMode(this, bid));
        final String voice = PlaybackSheets.currentVoiceLabel(this);
        int total = Math.max(1, lb.totalChapters);
        int pct = Math.max(0, Math.min(100, Math.round(ch * 100f / total)));

        LinearLayout card = Ui.row(this);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(Ui.tintCard(this, 18));
        card.setElevation(dp(2));
        card.setPadding(dp(12), dp(12), dp(12), dp(12));
        card.addView(Ui.bookCover(this, lb.title, Library.isChatBook(lb) ? "锁定哄睡" : lb.author, 52, 68, 11, Library.coverFile(this, bid)));
        LinearLayout info = Ui.col(this);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ilp.leftMargin = dp(11);
        info.setLayoutParams(ilp);
        // 眉题：三枚迷你跳动音柱（eq）+ 继续聆听
        LinearLayout eyRow = Ui.row(this);
        eyRow.setGravity(Gravity.CENTER_VERTICAL);
        eyRow.addView(eqBars());
        TextView ey = Ui.tv(this, "继续聆听 · " + mode + (PlaybackService.statePlaying ? " · 正在播放" : ""), 10, Ui.BRAND, true);
        LinearLayout.LayoutParams eylp = Ui.lpWrap();
        eylp.leftMargin = dp(5);
        eyRow.addView(ey, eylp);
        info.addView(eyRow);
        TextView title = Ui.tv(this, lb.title, 13.5f, Ui.TEXT, true);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setPadding(0, dp(3), 0, 0);
        info.addView(title);
        TextView sub = Ui.tv(this, "第 " + (ch + 1) + " 章 · 第 " + (seg + 1) + " 段 · " + voice + " · " + pct + "%", 10.5f, Ui.TEXT3, false);
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        sub.setPadding(0, dp(2), 0, 0);
        info.addView(sub);
        LinearLayout bar = UiKit.progress(this, pct / 100f, 3);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3));
        blp.topMargin = dp(7);
        info.addView(bar, blp);
        card.addView(info);
        // 渐变播放圆钮（双色矢量 play 图标）
        FrameLayout orb = new FrameLayout(this);
        orb.setBackground(Ui.brandGrad(this, 999));
        orb.setElevation(dp(4));
        orb.setContentDescription("继续播放 " + lb.title);
        FrameLayout.LayoutParams plpic = new FrameLayout.LayoutParams(dp(16), dp(16));
        plpic.gravity = Gravity.CENTER;
        orb.addView(Ui.icon(this, "play", Ui.isNight() ? 0xFF090B14 : 0xFFFFFFFF, 16), plpic);
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(dp(38), dp(38));
        olp.leftMargin = dp(10);
        orb.setLayoutParams(olp);
        orb.setClickable(true);
        orb.setFocusable(true);
        orb.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String m = PlaybackSheets.currentMode(MainActivity.this, bid);
                int c = PlaybackSheets.currentChapter(MainActivity.this, bid);
                int s = PlaybackSheets.currentSeg(MainActivity.this, bid);
                PlaybackService.play(MainActivity.this, bid, Math.max(0, c), m, Math.max(0, s));
                Ui.toast(MainActivity.this, "继续播放：" + lb.title);
                switchTab(TAB_LISTEN);
            }
        });
        card.addView(orb);
        card.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchTab(TAB_LISTEN);
            }
        });
        return card;
    }

    private View buildAssets() {
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        sv.setBackground(Ui.pageBg(this));
        LinearLayout content = Ui.col(this);
        content.setPadding(dp(20), dp(14), dp(20), dp(14));

        // ---- 1. header: v5 眉题 + 大标题「资产」 + 搜索圆钮 36
        LinearLayout head = Ui.row(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout headTitle = Ui.titleStack(this, "MY SANCTUARY", "资产");
        head.addView(headTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        FrameLayout search = new FrameLayout(this);
        search.setBackground(Ui.bgStroke(Ui.CARD, 999, Ui.LINE, 0.7f, this));
        search.setElevation(dp(2));
        search.setContentDescription("搜索资产");
        search.setClickable(true);
        search.setFocusable(true);
        search.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showAssetSearch();
            }
        });
        FrameLayout.LayoutParams slpic = new FrameLayout.LayoutParams(dp(18), dp(18));
        slpic.gravity = Gravity.CENTER;
        search.addView(Ui.icon(this, "search", Ui.TEXT2, 18), slpic);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(dp(36), dp(36));
        slp.rightMargin = dp(8);
        head.addView(search, slp);
        // v5 头像入口（36dp 圆纽 → 我的）
        head.addView(avatarButton());
        content.addView(head, Ui.lpMatchWrap());

        // ---- 2. 分段切换（全部 / 书籍 / 音频 / 书签）
        Ui.Segmented seg = new Ui.Segmented(this, new String[]{"全部", "书籍", "音频", "书签"}, assetsFilter, new Ui.Segmented.OnPick() {
            @Override
            public void onPick(int index) {
                assetsFilter = index;
                switchTab(TAB_ASSETS);
            }
        });
        LinearLayout.LayoutParams seglp = Ui.lpMatchWrap();
        seglp.topMargin = dp(12);
        seglp.bottomMargin = dp(14);
        seg.setLayoutParams(seglp);
        content.addView(seg);

        // ---- 2.5 v5「继续聆听」主卡（有最近在听的书时显示）
        View continueCard = buildContinueCard();
        if (continueCard != null) {
            LinearLayout.LayoutParams cclp = Ui.lpMatchWrap();
            cclp.bottomMargin = dp(14);
            content.addView(continueCard, cclp);
        }

        // ---- 3. 金刚区 4 项：导入书籍、导入音频、白噪声、记忆书签（不得出现睡眠定时）
        LinearLayout kk = Ui.row(this);
        kk.setGravity(Gravity.TOP);
        LinearLayout k1 = kingItem("book-plus", "导入书籍", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickBook();
            }
        });
        LinearLayout k2 = kingItem("audio-in", "导入音频", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                musicImportFromConsole = false;
                pickMusic();
            }
        });
        LinearLayout k3 = kingItem("whitenoise", "白噪声", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PlaybackSheets.showNoisePicker(MainActivity.this, MainActivity.this);
            }
        });
        LinearLayout k4 = kingItem("bookmark", "记忆书签", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                MeTab.openBookmarks(MainActivity.this, MainActivity.this);
            }
        });
        kk.addView(k1, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        kk.addView(k2, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        kk.addView(k3, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        kk.addView(k4, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        content.addView(kk, Ui.lpMatchWrap());
        addCloudDriveCard(content);

        List<Library.Book> books = Library.list(this);
        List<String> audios = Ambience.musicNames(this);
        List<Community.AiTrack> aiTracks = Community.aiTracks(this);
        List<Bookmarks.Bookmark> marks = Bookmarks.list(this);

        if (assetsFilter == 3) {
            buildBookmarkList(content, marks);
        } else {
            if (assetsFilter != 2) {
                buildBooksGroup(content, books);
            }
            if (assetsFilter != 1) {
                buildAudioGroup(content, audios);
                buildAiMusicGroup(content, aiTracks);
            }
            if (assetsFilter == 0 && books.isEmpty() && audios.isEmpty() && aiTracks.isEmpty()) {
                content.removeAllViews();
                content.addView(head, Ui.lpMatchWrap());
                content.addView(seg);
                content.addView(kk, Ui.lpMatchWrap());
                addCloudDriveCard(content);
                buildEmptyAssets(content);
            }
        }
        content.addView(Ui.spacer(this, 8));
        sv.addView(content, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return sv;
    }

    /**
     * 把「云盘 · NAS 导入」卡片与上方金刚区拉开间距。
     * v1.2 修复：此前直接 addView(card, Ui.lpMatchWrap()) 会覆盖卡片自带的 topMargin，
     * 导致云盘卡片紧贴上方图标区；统一由这里设置外边距，保证与下方书籍区的分组留白一致。
     */
    private void addCloudDriveCard(LinearLayout content) {
        LinearLayout.LayoutParams lp = Ui.lpMatchWrap();
        lp.topMargin = dp(18);
        lp.bottomMargin = dp(2);
        content.addView(cloudDriveCard(), lp);
    }

    /** v1.1.0: 资产页「导入书籍 / 导入音频 / 白噪声 / 记忆书签」下方的云盘 · NAS 模块（PRO）。 */
    private View cloudDriveCard() {
        LinearLayout card = Ui.row(this);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(Ui.bg(Ui.CARD, 14, this));
        card.setElevation(dp(2));
        card.setPadding(dp(14), dp(12), dp(12), dp(12));
        card.setClickable(true);
        card.setFocusable(true);
        card.setContentDescription("云盘与 NAS 导入");

        FrameLayout icBox = new FrameLayout(this);
        icBox.setBackground(Ui.bg(Ui.BRAND_SOFT, 12, this));
        FrameLayout.LayoutParams iclp = new FrameLayout.LayoutParams(dp(19), dp(19));
        iclp.gravity = Gravity.CENTER;
        icBox.addView(Ui.icon(this, "cloud-nas", Ui.BRAND, 19), iclp);
        card.addView(icBox, new LinearLayout.LayoutParams(dp(40), dp(40)));

        LinearLayout col = Ui.col(this);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.leftMargin = dp(11);
        col.setLayoutParams(clp);
        LinearLayout tRow = Ui.row(this);
        tRow.setGravity(Gravity.CENTER_VERTICAL);
        tRow.addView(Ui.tv(this, "云盘 · NAS 导入", 13.5f, Ui.TEXT, true));
        TextView pro = Ui.tv(this, "PRO", 9, Ui.GOLD, true);
        pro.setPadding(dp(5), dp(1), dp(5), dp(1));
        pro.setBackground(Ui.bg(Ui.GOLD_SOFT, 6, this));
        LinearLayout.LayoutParams plp = Ui.lpWrap();
        plp.leftMargin = dp(6);
        tRow.addView(pro, plp);
        col.addView(tRow);
        TextView sub = Ui.tv(this, "WebDAV / HTTP 目录 / JSON 列表，文件留在本机", 10.5f, Ui.TEXT3, false);
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams slp = Ui.lpMatchWrap();
        slp.topMargin = dp(2);
        col.addView(sub, slp);
        card.addView(col);
        TextView go = Ui.tv(this, "连接 ›", 11.5f, Ui.TEXT3, false);
        LinearLayout.LayoutParams glp = Ui.lpWrap();
        glp.leftMargin = dp(6);
        card.addView(go, glp);

        card.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!MeTab.isProActive(MainActivity.this)) {
                    MeTab.showProLockDialog(MainActivity.this, "云盘 / NAS 导入",
                            "第三方云盘与 NAS 直连导入属于 NOMI PRO 权益；不赞助仍可正常使用本地阅读、听书、离线语音与发现页公版资源。");
                    return;
                }
                startActivity(new Intent(MainActivity.this, CloudDriveActivity.class));
            }
        });
        return card;
    }

    /** v5 金刚区：45×45 卡片图标盒 + 69 枚双色矢量图标 ic_nomi_*（白噪声为床头琥珀金强调色）。 */
    private LinearLayout kingItem(String iconName, String label, boolean gold, View.OnClickListener l) {
        LinearLayout item = Ui.col(this);
        item.setGravity(Gravity.CENTER_HORIZONTAL);
        item.setClickable(true);
        item.setFocusable(true);
        item.setContentDescription(label);
        item.setOnClickListener(l);
        FrameLayout box = new FrameLayout(this);
        if (gold) {
            box.setBackground(Ui.bgStroke(Ui.mix(Ui.CARD, Ui.GOLD, 0.12f), 15, Ui.alpha(Ui.GOLD, 0.38f), 1f, this));
        } else {
            box.setBackground(Ui.bg(Ui.CARD, 15, this));
        }
        box.setElevation(dp(2));
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(dp(21), dp(21));
        ilp.gravity = Gravity.CENTER;
        box.addView(Ui.icon(this, iconName, gold ? Ui.GOLD : Ui.BRAND, 20), ilp);
        item.addView(box, new LinearLayout.LayoutParams(dp(45), dp(45)));
        TextView lb = Ui.tv(this, label, 10.5f, Ui.TEXT2, false);
        lb.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lbp = Ui.lpWrap();
        lbp.topMargin = dp(5.5f);
        item.addView(lb, lbp);
        return item;
    }

    /** v5 屏 05 资产空态：原创双色「弯月与展开书卷」插画 + 衬线引导语 + 主/次按钮。 */
    private void buildEmptyAssets(LinearLayout content) {
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                new int[]{Ui.mix(Ui.CARD, Ui.BRAND, Ui.isNight() ? 0.10f : 0.06f), Ui.CARD});
        bg.setCornerRadius(dp(18));
        bg.setStroke(Math.max(1, dp(0.6f)), Ui.alpha(Ui.LINE, 0.9f));
        LinearLayout card = Ui.col(this);
        card.setBackground(bg);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(dp(16), dp(22), dp(16), dp(20));
        card.setElevation(dp(2));
        LinearLayout.LayoutParams clp = Ui.lpMatchWrap();
        clp.topMargin = dp(16);
        card.setLayoutParams(clp);

        EmptyShelfView art = new EmptyShelfView(this);
        art.setContentDescription("弯月与展开的书卷");
        card.addView(art, new LinearLayout.LayoutParams(dp(78), dp(66)));

        TextView t = Ui.serif(this, "书架空空，今晚想枕哪一页？", 17, Ui.TEXT, true);
        t.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tlp = Ui.lpMatchWrap();
        tlp.topMargin = dp(10);
        card.addView(t, tlp);

        TextView d = Ui.tv(this, "导入 EPUB / TXT 书籍或本地音频，进度与书签只存在本机；也可去「发现」拾取公版书与助眠乐库。", 11.5f, Ui.TEXT3, false);
        d.setGravity(Gravity.CENTER);
        d.setLineSpacing(dp(2), 1.45f);
        LinearLayout.LayoutParams dlp = Ui.lpMatchWrap();
        dlp.topMargin = dp(6);
        card.addView(d, dlp);

        LinearLayout btns = Ui.row(this);
        btns.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams blp = Ui.lpMatchWrap();
        blp.topMargin = dp(14);
        card.addView(btns, blp);

        // 主按钮：导入本地书籍（plus 图标 + 品牌渐变）
        TextView imp = new TextView(this);
        imp.setText("导入本地书籍");
        imp.setTextSize(12.5f);
        imp.setTypeface(Ui.SANS_BOLD);
        imp.setTextColor(Ui.isNight() ? 0xFF090B14 : 0xFFFFFFFF);
        imp.setGravity(Gravity.CENTER);
        imp.setBackground(Ui.creamGrad(this, 11));
        imp.setElevation(dp(2));
        imp.setContentDescription("导入本地书籍");
        imp.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickBook();
            }
        });
        btns.addView(imp, new LinearLayout.LayoutParams(0, dp(40), 1f));

        TextView go = Ui.tv(this, "去发现页逛逛", 12.5f, Ui.TEXT, true);
        go.setGravity(Gravity.CENTER);
        go.setBackground(Ui.bgStroke(Ui.CARD2, 11, Ui.LINE, 0.7f, this));
        go.setElevation(dp(1));
        go.setContentDescription("去发现页逛逛");
        go.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openDiscover();
            }
        });
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(0, dp(40), 1f);
        glp.leftMargin = dp(8);
        btns.addView(go, glp);

        content.addView(card);
    }

    private void buildBooksGroup(final LinearLayout content, List<Library.Book> books) {
        boolean hasChat = false;
        for (Library.Book b : books) {
            if (Library.isChatBook(b)) {
                hasChat = true;
                break;
            }
        }
        String bookTitle = "书籍 · " + books.size() + (hasChat ? "（含 AI 对话资产）" : "");
        content.addView(Ui.sectionHead(this, bookTitle, "管理", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showBooksManage();
            }
        }));
        if (books.isEmpty()) {
            LinearLayout card = Ui.cardBox(this, 14, 16, 16);
            card.setGravity(Gravity.CENTER_HORIZONTAL);
            card.addView(Ui.tv(this, "还没有书籍", 14, Ui.TEXT, true));
            TextView d = Ui.tv(this, "点上方「导入书籍」添加 EPUB / TXT，或到「发现」把公版书加入资产。", 11.5f, Ui.TEXT3, false);
            d.setGravity(Gravity.CENTER);
            d.setPadding(0, dp(4), 0, dp(4));
            card.addView(d);
            content.addView(card, Ui.lpMatchWrap());
            return;
        }
        float density = getResources().getDisplayMetrics().density;
        int cols = getResources().getConfiguration().screenWidthDp >= 600 ? 4 : 3;
        float innerW = getResources().getDisplayMetrics().widthPixels / density - 40f;
        float gap = 12f;
        float wDp = (innerW - gap * (cols - 1)) / cols;
        if (wDp < 60f) {
            wDp = 60f;
        }
        float hDp = wDp * 4f / 3f;

        LinearLayout grid = Ui.col(this);
        for (int start = 0; start < books.size(); start += cols) {
            LinearLayout row = Ui.row(this);
            row.setGravity(Gravity.TOP);
            LinearLayout.LayoutParams rlp = Ui.lpMatchWrap();
            if (start > 0) {
                rlp.topMargin = dp(16);
            }
            row.setLayoutParams(rlp);
            for (int k = 0; k < cols; k++) {
                int idx = start + k;
                LinearLayout.LayoutParams cellLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (k > 0) {
                    cellLp.leftMargin = dp(gap);
                }
                if (idx < books.size()) {
                    row.addView(buildBookCell(books.get(idx), wDp, hDp), cellLp);
                } else {
                    row.addView(new View(this), cellLp);
                }
            }
            grid.addView(row);
        }
        content.addView(grid, Ui.lpMatchWrap());
        // Backfill covers for books already in the shelf that have no cover.jpg yet (background, once each).
        final List<Library.Book> needCover = new java.util.ArrayList<>();
        for (Library.Book b : books) {
            if (b != null && Library.coverFile(this, b.id) == null && coverTried.add(b.id)) {
                needCover.add(b);
            }
        }
        if (!needCover.isEmpty()) {
            final android.content.Context app = getApplicationContext();
            new Thread(new Runnable() {
                @Override
                public void run() {
                    boolean changed = false;
                    for (Library.Book b : needCover) {
                        if (Community.fetchCoverForBook(app, b)) {
                            changed = true;
                        }
                    }
                    if (changed) {
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                if (!isFinishing() && tab == TAB_ASSETS) {
                                    switchTab(TAB_ASSETS);
                                }
                            }
                        });
                    }
                }
            }, "nomi-cover").start();
        }
    }

    private View buildBookCell(final Library.Book b, float wDp, float hDp) {
        LinearLayout cell = Ui.col(this);
        cell.setClickable(true);
        cell.setFocusable(true);
        final boolean chat = Library.isChatBook(b);
        cell.setContentDescription(b.title + "，" + progressText(b));
        // AI 哄睡对话资产：封面副标题统一「锁定哄睡」，与普通书籍清晰区分
        cell.addView(Ui.bookCover(this, b.title, chat ? "锁定哄睡" : b.author, Math.round(wDp), Math.round(hDp), 10, Library.coverFile(this, b.id)));
        TextView t = Ui.tv(this, b.title == null || b.title.length() == 0 ? "未命名" : b.title, 11.5f, Ui.TEXT, true);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = Ui.lpMatchWrap();
        tlp.topMargin = dp(6);
        cell.addView(t, tlp);
        TextView pr = Ui.tv(this, progressText(b), 10, Ui.TEXT3, false);
        pr.setSingleLine(true);
        pr.setPadding(0, dp(2), 0, 0);
        cell.addView(pr);
        cell.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showBookActions(b);
            }
        });
        cell.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                confirmDelete(b);
                return true;
            }
        });
        return cell;
    }

    private String progressText(Library.Book b) {
        if (Library.isChatBook(b)) {
            return "哄睡专享";
        }
        boolean listened = b.lastChapter > 0 || b.lastSeg > 0;
        if (!listened) {
            return "未开始";
        }
        if (b.totalChapters > 0) {
            int pct = Math.round(100f * (b.lastChapter + 1) / (float) b.totalChapters);
            pct = Math.max(1, Math.min(100, pct));
            return "已听 " + pct + "%";
        }
        return "第 " + (b.lastChapter + 1) + " 章";
    }

    private void buildAudioGroup(final LinearLayout content, List<String> names) {
        content.addView(Ui.sectionHead(this, "音频 · " + names.size(), "管理", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showPlaylist();
            }
        }));
        if (names.isEmpty()) {
            LinearLayout card = Ui.cardBox(this, 14, 16, 16);
            card.setGravity(Gravity.CENTER_HORIZONTAL);
            card.addView(Ui.tv(this, "还没有导入音频", 14, Ui.TEXT, true));
            TextView d = Ui.tv(this, "导入 mp3 / m4a / wav / flac 本地音乐，可在播放页「混音」里与白噪声、朗读一起播放。", 11.5f, Ui.TEXT3, false);
            d.setGravity(Gravity.CENTER);
            d.setPadding(0, dp(4), 0, dp(2));
            card.addView(d);
            TextView imp = Ui.textBtn(this, "＋ 导入音频", Ui.BRAND);
            imp.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    musicImportFromConsole = false;
                    pickMusic();
                }
            });
            card.addView(imp);
            content.addView(card, Ui.lpMatchWrap());
            return;
        }
        final String curName = Ambience.currentMusicName();
        final boolean curActive = Ambience.musicPlaying() || Ambience.isMusicPaused();
        for (int i = 0; i < names.size(); i++) {
            final String nm = names.get(i);
            boolean isCur = curActive && nm.equals(curName);
            LinearLayout row = Ui.row(this);
            row.setBackground(isCur ? Ui.bgStroke(Ui.CARD, 12, Ui.BRAND, 1.5f, this) : Ui.bg(Ui.CARD, 12, this));
            row.setElevation(dp(2));
            row.setPadding(dp(10), dp(9), dp(12), dp(9));
            LinearLayout.LayoutParams rlp = Ui.lpMatchWrap();
            rlp.bottomMargin = dp(8);
            row.setLayoutParams(rlp);

            TextView ic = Ui.tv(this, Ambience.musicPlaying() && isCur ? "Ⅱ" : "♪", 15, Ui.BRAND_INK, true);
            ic.setGravity(Gravity.CENTER);
            ic.setBackground(Ui.creamGrad(this, 10));
            row.addView(ic, new LinearLayout.LayoutParams(dp(36), dp(36)));

            String dur = durationOf(nm);
            LinearLayout col = Ui.col(this);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            clp.leftMargin = dp(10);
            col.setLayoutParams(clp);
            TextView nt = Ui.tv(this, nm, 13.5f, isCur ? Ui.BRAND : Ui.TEXT, true);
            nt.setSingleLine(true);
            nt.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            col.addView(nt);
            File lrcSide = MusicMeta.findLrc(new File(Library.musicDir(this), nm));
            String audioSub = "本地音频 · " + dur + (lrcSide != null ? " · 歌词：" + lrcSide.getName() : " · 未导入 LRC");
            TextView subTv = Ui.tv(this, audioSub, 10.5f, Ui.TEXT3, false);
            subTv.setSingleLine(true);
            subTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            col.addView(subTv);
            row.addView(col);
            row.addView(Ui.tnum(this, dur, 11.5f, Ui.TEXT3, false));
            row.setClickable(true);
            row.setFocusable(true);
            row.setContentDescription("打开 " + nm + " 的播放与歌词导入选项");
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    // v0.9.3: tapping a music asset opens the actions sheet (play / import .lrc / music info)
                    showAudioActions(nm);
                }
            });
            row.setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View v) {
                    confirmRemoveMusic(nm);
                    return true;
                }
            });
            content.addView(row);
        }
    }

    /** v0.9.3: AI generated tracks (AI 创作 / 哄睡 / 音乐改编) live in Community.aiTracks; list them in 资产 too. */
    private void buildAiMusicGroup(final LinearLayout content, final List<Community.AiTrack> tracks) {
        if (tracks.isEmpty()) {
            return;
        }
        LinearLayout head = Ui.sectionHead(this, "AI 音乐 · " + tracks.size(), null, null);
        LinearLayout.LayoutParams hlp = Ui.lpMatchWrap();
        hlp.topMargin = dp(16);
        head.setLayoutParams(hlp);
        content.addView(head);
        final String curName = Ambience.currentMusicName();
        final boolean curActive = Ambience.musicPlaying() || Ambience.isMusicPaused();
        for (int i = 0; i < tracks.size(); i++) {
            final Community.AiTrack tr = tracks.get(i);
            final String name = tr.name == null || tr.name.trim().length() == 0 ? "AI 音乐" : tr.name.trim();
            boolean isCur = curActive && AiMusicSheet.libraryCopyName(tr).equals(curName);
            LinearLayout row = Ui.row(this);
            row.setBackground(isCur ? Ui.bgStroke(Ui.CARD, 12, Ui.BRAND, 1.5f, this) : Ui.bg(Ui.CARD, 12, this));
            row.setElevation(dp(2));
            row.setPadding(dp(10), dp(9), dp(12), dp(9));
            LinearLayout.LayoutParams rlp = Ui.lpMatchWrap();
            rlp.bottomMargin = dp(8);
            row.setLayoutParams(rlp);

            FrameLayout icBox = new FrameLayout(this);
            icBox.setBackground(Ui.goldCard(this, 10));
            FrameLayout.LayoutParams iclp = new FrameLayout.LayoutParams(dp(15), dp(15));
            iclp.gravity = Gravity.CENTER;
            icBox.addView(Ui.icon(this, "sparkle", Ui.GOLD, 15), iclp);
            row.addView(icBox, new LinearLayout.LayoutParams(dp(36), dp(36)));

            File tf = AiMusicSheet.trackFile(tr);
            String type = tr.instrument != null && tr.instrument.trim().length() > 0 ? tr.instrument.trim() : "AI 生成";
            String dur = MusicMeta.formatDuration(Math.max(0, tr.durationSec) * 1000);
            LinearLayout col = Ui.col(this);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            clp.leftMargin = dp(10);
            col.setLayoutParams(clp);
            TextView nt = Ui.tv(this, name, 13.5f, isCur ? Ui.BRAND : Ui.TEXT, true);
            nt.setSingleLine(true);
            nt.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(nt);
            String sub = "AI 生成 · " + type + " · "
                    + (tf == null ? "文件已丢失" : (tr.inMix ? "已加入曲库" : "未加入曲库"));
            if (isCur) {
                sub = (Ambience.musicPlaying() ? "正在播放 · " : "已暂停 · ") + sub;
            }
            TextView st = Ui.tv(this, sub, 10.5f, tf == null ? Ui.WARN : Ui.TEXT3, false);
            st.setSingleLine(true);
            st.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(st);
            row.addView(col);
            row.addView(Ui.tnum(this, dur, 11.5f, Ui.TEXT3, false));
            row.setClickable(true);
            row.setFocusable(true);
            row.setContentDescription("打开 AI 音乐 " + name + " 的播放与删除选项");
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showAiTrackActions(tr);
                }
            });
            content.addView(row);
        }
    }

    /** Actions for an AI generated track in 资产: add to library &amp; play, or delete. */
    private void showAiTrackActions(final Community.AiTrack tr) {
        closeSheets();
        final String name = tr == null || tr.name == null || tr.name.trim().length() == 0 ? "AI 音乐" : tr.name.trim();
        final File tf = AiMusicSheet.trackFile(tr);
        LinearLayout box = Ui.col(this);
        TextView title = Ui.tv(this, name, 15, Ui.TEXT, true);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        box.addView(title);
        String subText = "✦ AI 音乐 · 时长 " + MusicMeta.formatDuration(Math.max(0, tr.durationSec) * 1000)
                + (tf == null ? " · 音频文件已丢失" : (tr.inMix ? " · 已加入曲库" : " · 保存在本机，可加入曲库播放"));
        TextView sub = Ui.tv(this, subText, 12, Ui.TEXT2, false);
        sub.setLineSpacing(dp(3), 1.35f);
        LinearLayout.LayoutParams slp = Ui.lpMatchWrap();
        slp.topMargin = dp(4);
        slp.bottomMargin = dp(12);
        box.addView(sub, slp);

        box.addView(sheetAction("▶", tr.inMix ? "播放这首 AI 音乐" : "加入曲库并播放", "复制到本机音乐库并在后台播放，可像本地音乐一样在播放页查看歌词与导入 LRC", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeSheets();
                if (tf == null) {
                    Ui.toast(MainActivity.this, "音频文件已丢失，请删除后重新生成");
                    return;
                }
                if (!AiMusicSheet.playAiTrack(MainActivity.this, tr)) {
                    Ui.toast(MainActivity.this, "加入曲库失败，请检查存储空间");
                    return;
                }
                Ui.toast(MainActivity.this, "正在播放：" + name);
                updateMiniBar();
                if (tab == TAB_ASSETS) {
                    switchTab(TAB_ASSETS);
                }
            }
        }));
        box.addView(sheetAction("✕", "删除这首 AI 音乐", "同时删除本机生成文件与已加入曲库的副本；若正在播放会停止", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeSheets();
                AiMusicSheet.deleteAiTrack(MainActivity.this, tr);
                Ui.toast(MainActivity.this, "已删除 AI 曲目");
                updateMiniBar();
                if (tab == TAB_ASSETS) {
                    switchTab(TAB_ASSETS);
                }
            }
        }));
        box.addView(Ui.tv(this, "加入曲库后也会出现在上方「音频」列表，可点击它导入对应的 .lrc 歌词。", 11, Ui.TEXT3, false));
        sheet = Ui.bottomSheet(this, "AI 音乐", box);
    }

    private void buildBookmarkList(LinearLayout content, List<Bookmarks.Bookmark> marks) {
        content.addView(Ui.sectionHead(this, "书签 · " + marks.size(), "添加当前段", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                addCurrentBookmark();
            }
        }));
        if (marks.isEmpty()) {
            LinearLayout card = Ui.cardBox(this, 14, 16, 16);
            card.setGravity(Gravity.CENTER_HORIZONTAL);
            card.addView(Ui.tv(this, "还没有书签", 14, Ui.TEXT, true));
            TextView d = Ui.tv(this, "朗读或阅读时，在「聆听 → 目录」或阅读器里把想记住的段落加为书签，它会一直保存在本机。", 11.5f, Ui.TEXT3, false);
            d.setGravity(Gravity.CENTER);
            d.setPadding(0, dp(4), 0, 0);
            d.setLineSpacing(dp(2), 1.45f);
            card.addView(d);
            content.addView(card, Ui.lpMatchWrap());
            return;
        }
        for (final Bookmarks.Bookmark bm : marks) {
            LinearLayout row = Ui.col(this);
            row.setBackground(Ui.bg(Ui.CARD, 12, this));
            row.setElevation(dp(2));
            row.setPadding(dp(14), dp(12), dp(12), dp(10));
            LinearLayout.LayoutParams rlp = Ui.lpMatchWrap();
            rlp.bottomMargin = dp(8);
            row.setLayoutParams(rlp);
            LinearLayout top = Ui.row(this);
            top.setGravity(Gravity.TOP);
            top.addView(Ui.bookCover(this, bm.bookTitle == null || bm.bookTitle.length() == 0 ? "书签" : bm.bookTitle, "", 26, 34, 6));
            String snippet = bm.text == null ? "" : bm.text.trim();
            if (snippet.length() > 60) {
                snippet = snippet.substring(0, 60) + "…";
            }
            TextView tx = Ui.tv(this, snippet.length() == 0 ? "（无原文）" : snippet, 12.5f, Ui.TEXT, false);
            tx.setLineSpacing(dp(2), 1.5f);
            tx.setMaxLines(2);
            tx.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams txlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            txlp.leftMargin = dp(10);
            top.addView(tx, txlp);
            row.addView(top);
            LinearLayout bottom = Ui.row(this);
            LinearLayout.LayoutParams blp = Ui.lpMatchWrap();
            blp.topMargin = dp(8);
            bottom.setLayoutParams(blp);
            String src = (bm.bookTitle == null || bm.bookTitle.length() == 0 ? "未知书籍" : bm.bookTitle)
                    + " · 第 " + (bm.chapter + 1) + " 章 · 第 " + Math.max(0, bm.seg + 1) + " 段";
            TextView st = Ui.tv(this, src, 10.5f, Ui.TEXT3, false);
            st.setSingleLine(true);
            st.setEllipsize(TextUtils.TruncateAt.END);
            bottom.addView(st, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView open = Ui.textBtn(this, "去阅读", Ui.BRAND);
            open.setTextSize(12);
            open.setPadding(dp(8), dp(4), dp(2), dp(4));
            open.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openReader(bm.bookId, bm.chapter, bm.seg);
                }
            });
            bottom.addView(open);
            row.addView(bottom);
            content.addView(row);
        }
    }

    private void addCurrentBookmark() {
        String bid = PlaybackService.stateBookId;
        if (PlaybackService.stateScript == null || bid == null || bid.length() == 0 || Library.get(this, bid) == null) {
            Ui.toast(this, "先在「聆听」开始朗读，再把当前段加入书签");
            return;
        }
        int ch = PlaybackService.stateChapter;
        int seg = PlaybackService.stateSeg;
        if (Bookmarks.has(this, bid, ch, seg)) {
            Ui.toast(this, "当前段已经在书签里了");
            return;
        }
        String text = "";
        if (PlaybackService.stateScript != null && seg >= 0 && seg < PlaybackService.stateScript.segs.size()) {
            text = PlaybackService.stateScript.segs.get(seg).text;
        }
        Library.Book b = Library.get(this, bid);
        Bookmarks.add(this, bid, b == null ? "" : b.title, ch, seg,
                PlaybackService.stateChapterTitle == null ? "" : PlaybackService.stateChapterTitle,
                text == null ? "" : text, "");
        Ui.toast(this, "已把当前段加入书签");
        switchTab(TAB_ASSETS);
    }

    private String durationOf(String name) {
        String cached = DURATION_CACHE.get(name);
        if (cached != null) {
            return cached;
        }
        String out = "--:--";
        MediaMetadataRetriever mmr = null;
        try {
            File f = new File(Library.musicDir(this), name);
            if (f.exists()) {
                mmr = new MediaMetadataRetriever();
                mmr.setDataSource(f.getAbsolutePath());
                String ms = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                if (ms != null) {
                    long d = Long.parseLong(ms) / 1000L;
                    out = String.format(Locale.US, "%d:%02d", d / 60, d % 60);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (mmr != null) {
                try {
                    mmr.release();
                } catch (Throwable ignored) {
                }
            }
        }
        DURATION_CACHE.put(name, out);
        return out;
    }

    private void playMusicAsset(String name) {
        Ambience.playMusicFile(this, name, Prefs.musicVolume(this));
        Prefs.setMusicTrack(this, name);
        MusicService.send(this, MusicService.ACTION_SYNC);
        Ui.toast(this, "正在播放：" + name);
        updateMiniBar();
        if (tab == TAB_ASSETS) {
            switchTab(TAB_ASSETS);
        }
    }

    /**
     * v0.9.3: tapping a music asset in 资产 shows its lyrics status and offers to import / replace the
     * matching .lrc file (also lets the user play it or open the music info page).
     */
    private void showAudioActions(final String name) {
        closeSheets();
        MusicMeta.Lyrics ly = MusicMeta.lyrics(this, name);
        File lrcFile = MusicMeta.findLrc(new File(Library.musicDir(this), name));
        String lrcState;
        if (lrcFile != null && !ly.isEmpty() && ly.source != null && ly.source.indexOf(".lrc") >= 0) {
            lrcState = "已导入歌词：" + lrcFile.getName() + (ly.synced ? "（时间轴）" : "（纯文本）");
        } else if (!ly.isEmpty()) {
            lrcState = "当前歌词来自" + ly.source + "；可导入同名 .lrc 歌词文件来替换";
        } else if (lrcFile != null) {
            lrcState = "歌词文件 " + lrcFile.getName() + " 内容为空或无法识别，请重新选择";
        } else {
            lrcState = "尚未导入对应的 .lrc 歌词文件";
        }
        LinearLayout box = Ui.col(this);
        TextView title = Ui.tv(this, name, 15, Ui.TEXT, true);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        box.addView(title);
        TextView sub = Ui.tv(this, "♪ 音乐资产 · " + lrcState, 12, Ui.TEXT2, false);
        sub.setLineSpacing(dp(3), 1.35f);
        LinearLayout.LayoutParams slp = Ui.lpMatchWrap();
        slp.topMargin = dp(4);
        slp.bottomMargin = dp(12);
        box.addView(sub, slp);

        box.addView(sheetAction("▶", "播放这首音乐", "立即在后台播放，并可在聆听页切到音乐页查看歌词", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeSheets();
                playMusicAsset(name);
            }
        }));
        boolean hasLrc = lrcFile != null;
        box.addView(sheetAction("≡", hasLrc ? "更换 LRC 歌词文件" : "导入 LRC 歌词文件", "选择这首歌对应的 .lrc 文件，导入后在音乐页信息 / 歌词中显示", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeSheets();
                pickLrc(name);
            }
        }));
        if (hasLrc) {
            box.addView(sheetAction("✕", "删除 LRC 歌词", "删除这首歌当前使用的 .lrc 歌词文件并清除偏移", true, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    closeSheets();
                    boolean ok = MusicMeta.deleteLrc(MainActivity.this, name);
                    Ui.toast(MainActivity.this, ok ? "已删除歌词文件" : "没有可删除的歌词文件");
                    if (tab == TAB_ASSETS) {
                        switchTab(TAB_ASSETS);
                    }
                }
            }));
        }
        box.addView(sheetAction("⌕", "联网匹配歌词", "仅在你点击后触发：按「歌名 - 歌手」或「歌手 - 歌名」双向检索（并读取音频内嵌标签），默认优先 LRCLIB 等开放歌词库，匹配后保存为同名 .lrc 仅用于本机个人显示；网易云等第三方兜底来源默认关闭，可在音乐页「歌词匹配与第三方来源说明」中主动启用", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeSheets();
                LrcFinder.forget(name);
                Ui.toast(MainActivity.this, "正在联网匹配歌词…");
                LrcFinder.findAndSave(MainActivity.this, name, true, new LrcFinder.Callback() {
                    @Override
                    public void onDone(File lrc, String source, String message) {
                        if (isFinishing()) {
                            return;
                        }
                        if (lrc != null) {
                            Ui.toast(MainActivity.this, "已匹配歌词：" + lrc.getName() + (source != null && source.length() > 0 ? "（" + source + "）" : ""));
                            if (tab == TAB_ASSETS) {
                                switchTab(TAB_ASSETS);
                            }
                        } else {
                            Ui.toast(MainActivity.this, "未找到匹配歌词" + (message != null && message.length() > 0 ? "：" + message : ""));
                        }
                    }
                });
            }
        }));
        box.addView(sheetAction("ⓘ", "音乐信息与歌词", "打开音乐信息页，查看元数据、已导入的 LRC 文件与歌词", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeSheets();
                try {
                    Intent i = new Intent(MainActivity.this, MusicActivity.class);
                    i.putExtra(MusicActivity.EXTRA_TAB, 0);
                    startActivity(i);
                } catch (Throwable t) {
                    Ui.toast(MainActivity.this, "音乐页暂时无法打开");
                }
            }
        }));
        box.addView(Ui.tv(this, "长按资产中的音乐可移除；LRC 歌词只保存在本机，不会上传。", 11, Ui.TEXT3, false));
        sheet = Ui.bottomSheet(this, "音乐与歌词", box);
    }

    /** Open the system file picker for an .lrc lyrics file matching {@code name}. */
    private void pickLrc(final String name) {
        pendingLrcMusic = name == null ? "" : name;
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"text/plain", "application/octet-stream", "text/*", "*/*"});
            startActivityForResult(i, REQ_PICK_LRC);
        } catch (Throwable t) {
            pendingLrcMusic = "";
            Ui.toast(this, "无法打开歌词文件选择器：" + t.getMessage());
        }
    }

    // ------------------------------------------------------------------ book / audio actions

    private void showBookActions(final Library.Book b) {
        closeSheets();
        String title = b.title == null || b.title.length() == 0 ? "未命名" : b.title;
        LinearLayout box = Ui.col(this);

        LinearLayout headRow = Ui.row(this);
        headRow.addView(Ui.bookCover(this, title, b.author, 46, 62, 10));
        LinearLayout hcol = Ui.col(this);
        LinearLayout.LayoutParams hclp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        hclp.leftMargin = dp(12);
        hcol.setLayoutParams(hclp);
        TextView t = Ui.tv(this, title, 17, Ui.TEXT, true);
        t.setMaxLines(2);
        t.setEllipsize(TextUtils.TruncateAt.END);
        hcol.addView(t);
        StringBuilder mb = new StringBuilder();
        if (b.author != null && b.author.trim().length() > 0) {
            mb.append(b.author.trim());
        }
        if (b.totalChapters > 0) {
            if (mb.length() > 0) {
                mb.append(" · ");
            }
            mb.append("共 ").append(b.totalChapters).append(" 章");
        }
        if (b.chars > 0) {
            if (mb.length() > 0) {
                mb.append(" · ");
            }
            mb.append(formatChars(b.chars));
        }
        TextView mt = Ui.tv(this, mb.toString(), 11.5f, Ui.TEXT3, false);
        mt.setPadding(0, dp(4), 0, 0);
        mt.setSingleLine(true);
        mt.setEllipsize(TextUtils.TruncateAt.END);
        hcol.addView(mt);
        headRow.addView(hcol);
        LinearLayout.LayoutParams hrlp = Ui.lpMatchWrap();
        hrlp.bottomMargin = dp(14);
        box.addView(headRow, hrlp);

        final boolean listened = b.lastChapter > 0 || b.lastSeg > 0;
        final boolean loaded = PlaybackService.stateScript != null && b.id.equals(PlaybackService.stateBookId);
        final boolean read = b.readChapter > 0 || b.readSeg > 0;

        box.addView(sheetAction("▶", listened ? "继续听书" : "开始听书",
                listened ? "从第 " + (b.lastChapter + 1) + " 章 · 第 " + (b.lastSeg + 1) + " 段继续收听" : "使用当前朗读方式从头开始",
                false, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        closeSheets();
                        startListening(b.id, b.lastChapter, b.lastSeg);
                    }
                }));

        if (loaded) {
            box.addView(sheetAction("◉", "跟随朗读", "边听边看：实时高亮当前朗读的段落并自动翻到视野内", false,
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            closeSheets();
                            openFollowReader(b.id);
                        }
                    }));
        }

        box.addView(sheetAction("❑", read ? "继续阅读" : "纯阅读",
                read ? "翻页阅读 · 第 " + (b.readChapter + 1) + " 章 · 与听书进度独立" : "翻页阅读 · 从第一章开始 · 不会自动播放",
                false, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        closeSheets();
                        if (read) {
                            openReader(b.id, b.readChapter, b.readSeg);
                        } else {
                            openReader(b.id, -1, 0);
                        }
                    }
                }));

        boolean isBookFile = "txt".equalsIgnoreCase(b.format) || "epub".equalsIgnoreCase(b.format);
        if (isBookFile) {
            String aiState = BookAi.hasCleaned(this, b.id) ? "已整理 · 可重新整理或清除整理稿" : "先清理排版与段落，再识别人物与形象";
            box.addView(sheetAction("✦", "AI 整理与人物识别", aiState, false,
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            closeSheets();
                            try {
                                Intent i = new Intent(MainActivity.this, AdvancedDeveloperActivity.class);
                                i.putExtra(AdvancedDeveloperActivity.EXTRA_BOOK_ID, b.id);
                                startActivity(i);
                            } catch (Throwable t) {
                                Ui.toast(MainActivity.this, "暂时无法打开书稿整理");
                            }
                        }
                    }));
        }

        box.addView(sheetAction("✕", "从资产移除", "同时清除本地缓存语音、角色与进度，且无法恢复", true,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        closeSheets();
                        confirmDelete(b);
                    }
                }));

        sheet = Ui.bottomSheet(this, null, box);
    }

    private void confirmDelete(final Library.Book b) {
        closeSheets();
        final String title = b.title == null || b.title.length() == 0 ? "未命名" : b.title;
        LinearLayout box = Ui.col(this);
        TextView msg = Ui.tv(this, "从资产移除《" + title + "》？\n本地缓存的朗读语音、角色和阅读进度会一并清除，且无法恢复。", 14, Ui.TEXT2, false);
        msg.setLineSpacing(dp(4), 1.3f);
        box.addView(msg);
        TextView cancel = Ui.ghostBtn(this, "取消");
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeSheets();
            }
        });
        TextView ok = Ui.dangerBtn(this, "移除");
        ok.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeSheets();
                if (b.id != null && b.id.equals(PlaybackService.stateBookId)) {
                    PlaybackService svc = PlaybackService.get();
                    if (svc != null) {
                        svc.stopAll();
                    }
                }
                Library.delete(MainActivity.this, b.id);
                if (tab == TAB_ASSETS || tab == TAB_ME) {
                    switchTab(tab);
                }
                Ui.toast(MainActivity.this, "已从资产移除");
            }
        });
        box.addView(Ui.sheetActions(this, cancel, ok));
        sheet = Ui.bottomSheet(this, "移除书籍", box);
    }

    private void confirmRemoveMusic(final String name) {
        closeSheets();
        LinearLayout box = Ui.col(this);
        TextView msg = Ui.tv(this, "从音频资产移除「" + name + "」？\n只会删除本机上的这个音频文件，无法恢复。", 14, Ui.TEXT2, false);
        msg.setLineSpacing(dp(4), 1.3f);
        box.addView(msg);
        TextView cancel = Ui.ghostBtn(this, "取消");
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeSheets();
            }
        });
        TextView ok = Ui.dangerBtn(this, "移除");
        ok.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeSheets();
                File f = new File(Library.musicDir(MainActivity.this), name);
                boolean wasCur = name.equals(Ambience.currentMusicName());
                if (f.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
                MusicStore.forgetTrack(MainActivity.this, name);
                DURATION_CACHE.remove(name);
                if (wasCur) {
                    Ambience.stopMusic();
                    MusicService.send(MainActivity.this, MusicService.ACTION_SYNC);
                }
                Ui.toast(MainActivity.this, "已移除音频：" + name);
                if (tab == TAB_ASSETS) {
                    switchTab(TAB_ASSETS);
                }
                updateMiniBar();
            }
        });
        box.addView(Ui.sheetActions(this, cancel, ok));
        sheet = Ui.bottomSheet(this, "移除音频", box);
    }

    private void showBooksManage() {
        closeSheets();
        final List<Library.Book> books = Library.list(this);
        LinearLayout box = Ui.col(this);
        box.addView(sheetHeader("管理书籍 · " + books.size(), "完成", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeSheets();
            }
        }));
        if (books.isEmpty()) {
            box.addView(Ui.tv(this, "还没有书籍。导入 EPUB / TXT 后可在这里查看进度并移除。", 12, Ui.TEXT3, false));
        } else {
            TextView hint = Ui.meta(this, "长按资产页的封面也可移除；点「移除」会同时清除该书的缓存语音、角色与进度。");
            hint.setLineSpacing(dp(2), 1.4f);
            box.addView(hint);
            for (final Library.Book b : books) {
                LinearLayout row = Ui.row(this);
                row.setBackground(Ui.bg(Ui.FILL, 12, this));
                row.setPadding(dp(10), dp(8), dp(8), dp(8));
                LinearLayout.LayoutParams rlp = Ui.lpMatchWrap();
                rlp.topMargin = dp(8);
                row.setLayoutParams(rlp);
                row.addView(Ui.bookCover(this, b.title, b.author, 34, 46, 7));
                LinearLayout col = Ui.col(this);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                clp.leftMargin = dp(10);
                col.setLayoutParams(clp);
                TextView nt = Ui.tv(this, b.title == null || b.title.length() == 0 ? "未命名" : b.title, 13.5f, Ui.TEXT, true);
                nt.setSingleLine(true);
                nt.setEllipsize(TextUtils.TruncateAt.END);
                col.addView(nt);
                String sub = progressText(b) + " · 共 " + b.totalChapters + " 章" + (b.author != null && b.author.length() > 0 ? " · " + b.author : "");
                TextView st = Ui.tv(this, sub, 10.5f, Ui.TEXT3, false);
                st.setSingleLine(true);
                st.setEllipsize(TextUtils.TruncateAt.END);
                col.addView(st);
                row.addView(col);
                row.setClickable(true);
                row.setFocusable(true);
                row.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        closeSheets();
                        showBookActions(b);
                    }
                });
                TextView rm = new TextView(this);
                rm.setText("移除");
                rm.setTextSize(11.5f);
                rm.setTypeface(Ui.SANS_MEDIUM);
                rm.setTextColor(Ui.isNight() ? Ui.WARN : 0xFFC0562A);
                rm.setGravity(Gravity.CENTER);
                rm.setBackground(Ui.bg(Ui.bgSoft(Ui.WARN), 999, this));
                rm.setPadding(dp(10), dp(6), dp(10), dp(6));
                rm.setContentDescription("移除 " + nt.getText());
                rm.setClickable(true);
                rm.setFocusable(true);
                rm.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        confirmDelete(b);
                    }
                });
                row.addView(rm);
                box.addView(row);
            }
        }
        sheet = Ui.bottomSheet(this, null, box);
    }

    private void showAssetSearch() {
        closeSheets();
        final LinearLayout box = Ui.col(this);
        box.addView(Ui.tv(this, "搜索资产", 18, Ui.TEXT, true));
        final EditText e = Ui.edit(this, "书名、作者、音频名或书签文字", "", false);
        e.setSingleLine(true);
        LinearLayout.LayoutParams elp = Ui.lpMatchWrap();
        elp.topMargin = dp(10);
        box.addView(e, elp);
        final LinearLayout results = Ui.col(this);
        LinearLayout.LayoutParams rlp = Ui.lpMatchWrap();
        rlp.topMargin = dp(10);
        box.addView(results, rlp);
        final Runnable render = new Runnable() {
            @Override
            public void run() {
                renderSearchResults(results, e.getText().toString());
            }
        };
        e.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                render.run();
            }
        });
        render.run();
        sheet = Ui.bottomSheet(this, null, box);
        try {
            e.requestFocus();
            sheet.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        } catch (Throwable ignored) {
        }
    }

    private void renderSearchResults(LinearLayout out, String raw) {
        out.removeAllViews();
        String q = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (q.length() == 0) {
            TextView hint = Ui.meta(this, "输入书名、作者、音频名或书签里的文字，即可在本机资产里筛选。");
            hint.setLineSpacing(dp(2), 1.45f);
            out.addView(hint);
            return;
        }
        int hits = 0;
        // books
        for (final Library.Book b : Library.list(this)) {
            String hay = ((b.title == null ? "" : b.title) + " " + (b.author == null ? "" : b.author)).toLowerCase(Locale.ROOT);
            if (!hay.contains(q)) {
                continue;
            }
            hits++;
            LinearLayout row = searchRow("assets", b.title, "书籍 · " + progressText(b));
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    closeSheets();
                    showBookActions(b);
                }
            });
            out.addView(row);
        }
        // audio
        for (final String nm : Ambience.musicNames(this)) {
            if (!nm.toLowerCase(Locale.ROOT).contains(q)) {
                continue;
            }
            hits++;
            LinearLayout row = searchRow("music", nm, "本地音频 · " + durationOf(nm));
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    closeSheets();
                    playMusicAsset(nm);
                }
            });
            out.addView(row);
        }
        // bookmarks
        for (final Bookmarks.Bookmark bm : Bookmarks.list(this)) {
            String hay = ((bm.text == null ? "" : bm.text) + " " + (bm.bookTitle == null ? "" : bm.bookTitle)).toLowerCase(Locale.ROOT);
            if (!hay.contains(q)) {
                continue;
            }
            hits++;
            String sn = bm.text == null ? "" : bm.text.trim();
            if (sn.length() > 26) {
                sn = sn.substring(0, 26) + "…";
            }
            LinearLayout row = searchRow("bookmark", sn.length() == 0 ? "书签" : sn,
                    "书签 · " + (bm.bookTitle == null ? "" : bm.bookTitle) + " · 第 " + (bm.chapter + 1) + " 章");
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    closeSheets();
                    openReader(bm.bookId, bm.chapter, bm.seg);
                }
            });
            out.addView(row);
        }
        if (hits == 0) {
            TextView none = Ui.tv(this, "没有找到匹配「" + raw.trim() + "」的资产", 12.5f, Ui.TEXT3, false);
            none.setPadding(0, dp(8), 0, dp(8));
            out.addView(none);
        }
    }

    private LinearLayout searchRow(String iconName, String title, String sub) {
        LinearLayout row = Ui.row(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(Ui.bg(Ui.CARD, 12, this));
        row.setElevation(dp(1));
        row.setPadding(dp(10), dp(9), dp(10), dp(9));
        LinearLayout.LayoutParams lp = Ui.lpMatchWrap();
        lp.bottomMargin = dp(7);
        row.setLayoutParams(lp);
        FrameLayout icBox = new FrameLayout(this);
        icBox.setBackground(Ui.bg(Ui.BRAND_SOFT, 9, this));
        FrameLayout.LayoutParams iclp = new FrameLayout.LayoutParams(dp(15), dp(15));
        iclp.gravity = Gravity.CENTER;
        icBox.addView(Ui.icon(this, iconName, Ui.BRAND, 15), iclp);
        row.addView(icBox, new LinearLayout.LayoutParams(dp(32), dp(32)));
        LinearLayout col = Ui.col(this);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.leftMargin = dp(10);
        col.setLayoutParams(clp);
        TextView t = Ui.tv(this, title == null || title.length() == 0 ? "未命名" : title, 13, Ui.TEXT, true);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(t);
        TextView s = Ui.tv(this, sub, 10.5f, Ui.TEXT3, false);
        s.setSingleLine(true);
        s.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(s);
        row.addView(col);
        row.addView(Ui.icon(this, "chev", Ui.TEXT3, 15));
        row.setClickable(true);
        row.setFocusable(true);
        return row;
    }

    private static String formatChars(long chars) {
        if (chars >= 10000) {
            return String.format(Locale.CHINA, "%.1f 万字", chars / 10000.0);
        }
        return chars + " 字";
    }

    // ------------------------------------------------------------------ import

    private void pickBook() {
        if (importing) {
            Ui.toast(this, "正在导入，请稍候…");
            return;
        }
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "application/epub+zip", "text/plain"
        });
        try {
            startActivityForResult(i, REQ_IMPORT);
        } catch (Throwable t) {
            try {
                Intent j = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                j.addCategory(Intent.CATEGORY_OPENABLE);
                j.setType("*/*");
                startActivityForResult(j, REQ_IMPORT);
            } catch (Throwable t2) {
                Ui.toast(this, "无法打开文件选择器：" + t2.getMessage());
            }
        }
    }

    private void pickMusic() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("audio/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/*"});
        try {
            startActivityForResult(i, REQ_MUSIC);
        } catch (Throwable t) {
            try {
                Intent j = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                j.addCategory(Intent.CATEGORY_OPENABLE);
                j.setType("*/*");
                startActivityForResult(j, REQ_MUSIC);
            } catch (Throwable t2) {
                Ui.toast(this, "无法打开音乐选择器：" + t2.getMessage());
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_LRC) {
            final String musicName = pendingLrcMusic == null ? "" : pendingLrcMusic;
            pendingLrcMusic = "";
            if (resultCode != RESULT_OK || data == null || data.getData() == null || musicName.length() == 0) {
                return;
            }
            final Uri lrcUri = data.getData();
            final android.content.Context lrcApp = getApplicationContext();
            Ui.toast(this, "正在导入歌词…");
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        final File out = MusicMeta.importLrc(lrcApp, musicName, lrcUri);
                        final MusicMeta.Lyrics ly = MusicMeta.lyrics(lrcApp, musicName);
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                Ui.toast(MainActivity.this, "已导入歌词：" + out.getName()
                                        + (ly.synced ? "（时间轴歌词）" : "（纯文本歌词）")
                                        + "\n歌曲：" + musicName);
                                PlaybackConsole.onHostResume(consoleView);
                                updateMiniBar();
                                if (tab == TAB_ASSETS) {
                                    switchTab(TAB_ASSETS);
                                }
                            }
                        });
                    } catch (final Throwable t) {
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                String msg = t.getMessage() == null ? t.toString() : t.getMessage();
                                Ui.toast(MainActivity.this, "导入歌词失败：" + msg);
                            }
                        });
                    }
                }
            }, "nomi-lrc-import").start();
            return;
        }
        if (requestCode == REQ_MUSIC) {
            if (resultCode != RESULT_OK || data == null || data.getData() == null) {
                if (musicImportFromConsole) {
                    musicImportFromConsole = false;
                    container.post(new Runnable() {
                        @Override
                        public void run() {
                            showPlaylist();
                        }
                    });
                }
                return;
            }
            final Uri mUri = data.getData();
            final android.content.Context mApp = getApplicationContext();
            Ui.toast(this, "正在导入音乐…");
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        final File f = Library.importMusic(mApp, mUri);
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                Prefs.setMusicTrack(mApp, f.getName());
                                DURATION_CACHE.remove(f.getName());
                                Ui.toast(MainActivity.this, "已导入音乐：" + f.getName());
                                if (musicImportFromConsole) {
                                    musicImportFromConsole = false;
                                    showPlaylist();
                                } else {
                                    if (tab == TAB_ASSETS) {
                                        assetsFilter = 2;
                                        switchTab(TAB_ASSETS);
                                    }
                                    updateMiniBar();
                                }
                            }
                        });
                    } catch (final Throwable t) {
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                String msg = t.getMessage() == null ? t.toString() : t.getMessage();
                                Ui.toast(MainActivity.this, "导入音乐失败：" + msg);
                                if (musicImportFromConsole) {
                                    musicImportFromConsole = false;
                                    showPlaylist();
                                }
                            }
                        });
                    }
                }
            }, "nomi-music-import").start();
            return;
        }
        if (requestCode != REQ_IMPORT || resultCode != RESULT_OK || data == null) {
            return;
        }
        final Uri uri = data.getData();
        if (uri == null) {
            return;
        }
        importing = true;
        Ui.toast(this, "正在导入书籍…");
        final android.content.Context app = getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final Library.Book b = Library.importUri(app, uri);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            importing = false;
                            assetsFilter = 1;
                            switchTab(TAB_ASSETS);
                            Ui.toast(MainActivity.this, "已导入《" + b.title + "》（" + b.totalChapters + " 章）");
                        }
                    });
                } catch (final Throwable t) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            importing = false;
                            if (tab == TAB_ASSETS) {
                                switchTab(TAB_ASSETS);
                            }
                            String msg = t.getMessage() == null ? t.toString() : t.getMessage();
                            Ui.toast(MainActivity.this, "导入失败：" + msg);
                        }
                    });
                }
            }
        }, "nomi-import").start();
    }
}
