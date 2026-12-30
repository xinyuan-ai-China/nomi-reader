package com.nomi.app;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * v0.9.3 独立音乐页（播放页右上角「⋯」/ 播放设置页右上角进入）：
 * 「信息」正在播放 + 进度拖动 + 控制 + 4 种播放方式 + 音量 + 更多元数据（含内嵌专辑图）；
 * 「歌词 · 曲库」合并页：上方为歌词（本地优先：同名 / 已导入 .lrc 时间轴歌词 &gt; 内嵌歌词），
 * 下方为本地音频列表、导入、移除，点击任意音乐文件可编辑（导入 / 更换 LRC、查看歌词、播放、移除）。
 * AI 识谱 / 音乐改编已移至播放页「AI 音乐」面板，只作用于正在播放的音乐，生成的曲目在资产页查看。
 * 不覆盖 {@link Ambience#setMusicListener}（由 MusicService 占用），本页用 500ms 轮询刷新。
 */
public final class MusicActivity extends Activity {

    public static final String EXTRA_TAB = "tab";

    private static final String[] TABS = {"信息", "歌词·曲库"};

    private static final int REQ_PICK_LIB = 4101;
    private static final int REQ_PICK_LRC = 4104;

    private int tab = 0;
    private Ui.Segmented seg;
    private LinearLayout bodyHost;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Dialog editSheet;

    // ---- info tab (metadata only; playback controls live on the player page)
    private LinearLayout metaGroup;
    private String npFile = "";
    /** Track waiting for a user-picked .lrc lyrics file (REQ_PICK_LRC). */
    private String pendingLrcMusic = "";

    // ---- lyrics + library tab
    private TextView lyrSource;
    private ScrollView lyrScroll;
    private LinearLayout lyrBox;
    private MusicMeta.Lyrics lyr;
    private String lyrShownFile = "";
    /** Track selected in the library list for lyric viewing; empty means the current / first track. */
    private String lyricsTrack = "";
    private List<TextView> lineViews = new ArrayList<>();
    private int lastLine = -2;
    private int lastLineLit = -1;
    private long lyrHoldUntil = 0L;
    private LinearLayout libList;
    private LinearLayout libPlaylistBar;
    private TextView lrcOffsetBtn;

    // v1.1.0: all metadata / lyrics file IO runs off the main thread, so switching tabs and
    // tapping "信息 / 歌词·曲库" from the player's "⋯" entry can never be blocked by MediaMetadataRetriever.
    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final Map<String, String[]> infoCache = new ConcurrentHashMap<>();
    private int libToken = 0;
    private int lyrToken = 0;
    private int metaToken = 0;

    private final Runnable tickRunnable = new Runnable() {
        @Override
        public void run() {
            try {
                tick();
            } catch (Throwable ignored) {
            }
            long delay = (tab == 1 && Ambience.musicPlaying()) ? 100L : 450L;
            handler.postDelayed(this, delay);
        }
    };

    private float lyricFontSp() {
        try {
            float v = getSharedPreferences(Ui.PREFS, MODE_PRIVATE).getFloat("lyric_font_sp", 16f);
            return Math.max(13f, Math.min(22f, v));
        } catch (Throwable ignored) {
            return 16f;
        }
    }

    private void setLyricFontSp(float sp) {
        float clamped = Math.max(13f, Math.min(22f, sp));
        try {
            getSharedPreferences(Ui.PREFS, MODE_PRIVATE).edit().putFloat("lyric_font_sp", clamped).apply();
        } catch (Throwable ignored) {
        }
        applyLyricFontSizes();
    }

    private boolean wordSweepEnabled() {
        try {
            return getSharedPreferences(Ui.PREFS, MODE_PRIVATE).getBoolean("lyric_word_sweep", true);
        } catch (Throwable ignored) {
            return true;
        }
    }

    private void setWordSweepEnabled(boolean on) {
        try {
            getSharedPreferences(Ui.PREFS, MODE_PRIVATE).edit().putBoolean("lyric_word_sweep", on).apply();
        } catch (Throwable ignored) {
        }
        lastLine = -2;
        updateLyricsHighlight();
    }

    private void applyLyricFontSizes() {
        if (lineViews == null) {
            return;
        }
        float base = Math.max(12f, lyricFontSp() - 1f);
        for (int i = 0; i < lineViews.size(); i++) {
            TextView tv = lineViews.get(i);
            if (tv != null) {
                tv.setTextSize(i == lastLine ? (base + 2f) : base);
            }
        }
    }

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Ui.init(this);
        super.onCreate(savedInstanceState);
        Ui.init(this);
        setContentView(build());
        Ui.syncBars(this);
        int startTab = 0;
        try {
            if (getIntent() != null) {
                startTab = getIntent().getIntExtra(EXTRA_TAB, 0);
            }
        } catch (Throwable ignored) {
        }
        showTab(startTab);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent != null) {
            setIntent(intent);
        }
        if (intent == null) {
            return;
        }
        int startTab = 0;
        try {
            startTab = intent.getIntExtra(EXTRA_TAB, -1);
        } catch (Throwable ignored) {
        }
        if (startTab >= 0) {
            // 从播放页 `...` 再次进入时显式切到「信息」或「歌词·曲库」，保证两页之间可互相过渡。
            requestTab(startTab);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!Ui.ensureTheme(this)) {
            return;
        }
        handler.removeCallbacks(tickRunnable);
        handler.post(tickRunnable);
        // v0.9.3: receive sleep-timer broadcasts here too, so a timer set for music stops everything
        // and asks / exits right on the music page.
        TimerUi.onResume(this);
        if (tab == 0) {
            refreshNowPlaying(true);
        } else if (tab == 1 && libList != null) {
            lyrShownFile = "";
            refreshLibrary();
            loadLyrics();
        }
    }

    @Override
    protected void onPause() {
        TimerUi.onPause(this);
        handler.removeCallbacks(tickRunnable);
        dismissEditSheet();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(tickRunnable);
        dismissEditSheet();
        try {
            bg.shutdownNow();
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    private void dismissEditSheet() {
        if (editSheet != null) {
            try {
                editSheet.dismiss();
            } catch (Throwable ignored) {
            }
            editSheet = null;
        }
    }

    // ================================================================ root

    private View build() {
        LinearLayout root = Ui.col(this);
        root.setBackground(Ui.pageBg(this));
        root.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 顶部栏：返回 + 标题
        LinearLayout top = Ui.row(this);
        top.setPadding(dp(16), dp(10), dp(16), dp(8));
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
                finish();
            }
        });
        FrameLayout.LayoutParams blpic = new FrameLayout.LayoutParams(dp(18), dp(18));
        blpic.gravity = Gravity.CENTER;
        back.addView(Ui.icon(this, "back", Ui.TEXT2, 18), blpic);
        top.addView(back, new LinearLayout.LayoutParams(dp(36), dp(36)));
        TextView title = Ui.tv(this, "音乐", 15, Ui.TEXT, true);
        title.setPadding(dp(10), 0, 0, 0);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(top, Ui.lpMatchWrap());

        // 分段：信息 / 歌词·曲库
        LinearLayout segWrap = Ui.row(this);
        segWrap.setPadding(dp(16), dp(2), dp(16), dp(10));
        seg = new Ui.Segmented(this, TABS, 0, new Ui.Segmented.OnPick() {
            @Override
            public void onPick(int index) {
                requestTab(index);
            }
        });
        segWrap.addView(seg);
        root.addView(segWrap, Ui.lpMatchWrap());

        bodyHost = Ui.col(this);
        bodyHost.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(bodyHost);
        return root;
    }

    /** 统一切页入口：post 到主线程消息队列，避免在点击分发/移除旧视图过程中被吞掉或阻塞。 */
    private void requestTab(final int index) {
        handler.post(new Runnable() {
            @Override
            public void run() {
                if (!isFinishing() && !isDestroyed()) {
                    showTab(index);
                }
            }
        });
    }

    /** Reset references of the previous tab and build the selected one. */
    private void showTab(int index) {
        if (bodyHost == null) {
            return;
        }
        dismissEditSheet();
        tab = Math.max(0, Math.min(TABS.length - 1, index));
        if (seg != null) {
            seg.setSelected(tab, false);
        }
        metaGroup = null;
        npFile = "";
        lyrSource = null;
        lyrScroll = null;
        lyrBox = null;
        lyr = null;
        lyrShownFile = "";
        lrcOffsetBtn = null;
        lineViews = new ArrayList<>();
        lastLine = -2;
        libList = null;

        bodyHost.removeAllViews();
        LinearLayout.LayoutParams fill = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        if (tab == 0) {
            bodyHost.addView(buildInfo(), fill);
            refreshNowPlaying(true);
            tick();
        } else {
            bodyHost.addView(buildMerged(), fill);
            refreshLibrary();
            loadLyrics();
        }
    }

    // ================================================================ tab 1: 信息

    private View buildInfo() {
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout c = Ui.col(this);
        c.setPadding(dp(16), dp(6), dp(16), dp(28));

        // 只保留歌曲元数据（封面 / 进度 / 播控 / 播放方式 / 音量等播放模块已去掉，统一在播放页操作）
        metaGroup = Ui.listGroup(this);
        c.addView(metaGroup, Ui.lpMatchWrap());

        TextView note = Ui.tv(this, "歌曲信息与封面优先读取本地文件的内嵌标签；歌词优先读取音乐同目录下的同名 .lrc，其次读取内嵌歌词。所有内容只保存在本机。", 11, Ui.TEXT3, false);
        note.setLineSpacing(dp(2), 1.45f);
        note.setPadding(dp(2), dp(12), dp(2), 0);
        c.addView(note, Ui.lpMatchWrap());

        // 歌曲信息页 ↔ 歌词·曲库页 的显式入口，避免进入后无法切换
        TextView toLyrics = Ui.ghostBtn(this, "查看歌词与曲库", 44);
        LinearLayout.LayoutParams tllp = Ui.lpMatchWrap();
        tllp.topMargin = dp(14);
        toLyrics.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                requestTab(1);
            }
        });
        c.addView(toLyrics, tllp);
        TextView toPolicy = Ui.textBtn(this, "歌词匹配与第三方来源说明", Ui.BRAND);
        toPolicy.setPadding(dp(2), dp(10), dp(2), dp(4));
        toPolicy.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showLyricsPolicySheet();
            }
        });
        c.addView(toPolicy, Ui.lpWrap());

        sv.addView(c, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return sv;
    }

    /** The track the info tab describes: what is loaded, else the last selected, else the first in the library. */
    private String shownTrack() {
        File dir = Library.musicDir(this);
        String n = Ambience.currentMusicName();
        if (n != null && n.length() > 0 && new File(dir, n).isFile()) {
            return n;
        }
        String t = Prefs.musicTrack(this);
        if (t != null && t.length() > 0 && new File(dir, t).isFile()) {
            return t;
        }
        List<String> names = Ambience.musicNames(this);
        if (!names.isEmpty()) {
            return names.get(0);
        }
        return "";
    }

    /** Track whose lyrics are shown in the merged tab: the one picked in the list, else {@link #shownTrack()}. */
    private String lyricsTrackName() {
        if (lyricsTrack != null && lyricsTrack.length() > 0) {
            if (new File(Library.musicDir(this), lyricsTrack).isFile()) {
                return lyricsTrack;
            }
            lyricsTrack = "";
        }
        return shownTrack();
    }

    private void refreshNowPlaying(boolean force) {
        if (metaGroup == null) {
            return; // not on the info tab
        }
        String nm = shownTrack();
        if (!force && nm.equals(npFile)) {
            return;
        }
        npFile = nm;
        final int tok = ++metaToken;
        if (nm.length() == 0) {
            fillMeta(null, null);
            return;
        }
        final String name = nm;
        final android.content.Context app = getApplicationContext();
        bg.execute(new Runnable() {
            @Override
            public void run() {
                final MusicMeta.Meta m = MusicMeta.read(app, name);
                final MusicMeta.Lyrics ly = MusicMeta.lyrics(app, name);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (tok != metaToken || metaGroup == null || tab != 0 || isFinishing()) {
                            return;
                        }
                        fillMeta(m, ly);
                    }
                });
            }
        });
    }

    private void fillMeta(MusicMeta.Meta m, MusicMeta.Lyrics ly) {
        if (metaGroup == null) {
            return;
        }
        metaGroup.removeAllViews();
        if (m == null) {
            // 暂无播放歌曲：优雅空态 + 一键去本地曲库（绝不静默拦截切页）
            LinearLayout empty = Ui.col(this);
            empty.setGravity(Gravity.CENTER_HORIZONTAL);
            empty.setBackground(Ui.bg(Ui.CARD, 16, this));
            empty.setElevation(dp(2));
            empty.setPadding(dp(20), dp(26), dp(20), dp(22));
            empty.addView(Ui.icon(this, "music", Ui.BRAND, 38));
            TextView et = Ui.serif(this, "暂无正在播放的歌曲", 17, Ui.TEXT, true);
            et.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams etlp = Ui.lpMatchWrap();
            etlp.topMargin = dp(10);
            empty.addView(et, etlp);
            TextView es = Ui.tv(this, "导入本地音乐后，这里会显示歌曲信息、标签与内嵌封面。", 11.5f, Ui.TEXT3, false);
            es.setGravity(Gravity.CENTER);
            es.setLineSpacing(dp(2), 1.4f);
            LinearLayout.LayoutParams eslp = Ui.lpMatchWrap();
            eslp.topMargin = dp(5);
            empty.addView(es, eslp);
            TextView go = Ui.primaryBtn(this, "去本地曲库", 42);
            LinearLayout.LayoutParams glp = Ui.lpMatchWrap();
            glp.topMargin = dp(14);
            go.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    requestTab(1);
                }
            });
            empty.addView(go, glp);
            metaGroup.addView(empty, Ui.lpMatchWrap());
            return;
        }
        if (ly == null) {
            ly = MusicMeta.lyrics(this, m.path);
        }
        String lyrInfo = ly.isEmpty() ? "暂无歌词" : ly.source + (ly.synced ? "（时间轴）" : "（纯文本）");
        addKv("歌名", emptyDash(m.title), true);
        addKv("歌手", emptyDash(m.artist), false);
        addKv("专辑", emptyDash(m.album), false);
        addKv("专辑艺人", emptyDash(m.albumArtist), false);
        addKv("年份", emptyDash(m.year), false);
        addKv("流派", emptyDash(m.genre), false);
        addKv("时长", m.durationMs > 0 ? MusicMeta.formatDuration(m.durationMs) : "—", false);
        addKv("格式", (emptyDash(m.format)) + (m.mime.length() > 0 ? " · " + m.mime : ""), false);
        addKv("码率", m.bitrateKbps > 0 ? m.bitrateKbps + " kbps" : "—", false);
        addKv("采样率", m.sampleRate > 0 ? String.format(Locale.US, "%.1f kHz", m.sampleRate / 1000f) : "—", false);
        addKv("文件大小", MusicMeta.formatSize(m.fileSize), false);
        addKv("封面", m.cover != null ? "内嵌封面" : "未内嵌（使用渐变封面）", false);
        addKv("歌词", lyrInfo, false);
        addKv("文件名", emptyDash(m.fileName), false);
        addKv("存储位置", "本机 · 音乐库", false);
        // v1.3: 在线曲库加入的完整曲目，清晰展示来源站点、作者署名与许可协议
        String srcLine = Community.trackSourceLine(this, m.fileName);
        if (srcLine.length() > 0) {
            addKv("来源 / 许可", srcLine, false);
        }
    }

    private static String emptyDash(String s) {
        return s == null || s.trim().length() == 0 ? "—" : s.trim();
    }

    private void addKv(String key, String value, boolean first) {
        if (metaGroup == null) {
            return;
        }
        if (!first) {
            Ui.listDivider(this, metaGroup, 14);
        }
        LinearLayout row = Ui.row(this);
        row.setPadding(dp(14), dp(10), dp(14), dp(10));
        TextView k = Ui.tv(this, key, 12, Ui.TEXT3, false);
        row.addView(k, new LinearLayout.LayoutParams(dp(74), ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView v = Ui.tv(this, value == null ? "—" : value, 13, Ui.TEXT, false);
        v.setGravity(Gravity.END);
        row.addView(v, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        metaGroup.addView(row, Ui.lpMatchWrap());
    }

    private static String joinDot(String a, String b) {
        StringBuilder sb = new StringBuilder();
        if (a != null && a.trim().length() > 0) {
            sb.append(a.trim());
        }
        if (b != null && b.trim().length() > 0) {
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            sb.append(b.trim());
        }
        return sb.toString();
    }

    private static void appendDot(StringBuilder sb, String s) {
        if (s == null || s.length() == 0) {
            return;
        }
        if (sb.length() > 0) {
            sb.append(" · ");
        }
        sb.append(s);
    }

    private void postTick() {
        if (handler != null) {
            handler.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        tick();
                    } catch (Throwable ignored) {
                    }
                }
            });
        }
    }

    /** Called every 500 ms: sync progress / state / lyrics highlight. */
    private void tick() {
        try {
            VolumeGuard.check(this);
        } catch (Throwable ignored) {
        }
        if (tab == 1 && lyrBox != null) {
            String nm = lyricsTrackName();
            if (!nm.equals(lyrShownFile)) {
                loadLyrics();
            } else {
                updateLyricsHighlight();
            }
        }
    }

    // ================================================================ tab 2: 歌词 · 曲库

    private View buildMerged() {
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        lyrScroll = sv;
        LinearLayout c = Ui.col(this);
        c.setPadding(dp(16), dp(6), dp(16), dp(90));

        // ---- 歌词区
        LinearLayout lyrHead = Ui.row(this);
        TextView lh = Ui.tv(this, "歌词", 15, Ui.TEXT, true);
        lyrHead.addView(lh, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        // 歌词区 → 歌曲信息页 的显式入口（修复无法从歌词页过渡到歌曲信息页）
        TextView toInfo = Ui.tv(this, "歌曲信息", 12, Ui.BRAND, true);
        toInfo.setPadding(dp(8), dp(6), dp(8), dp(6));
        toInfo.setClickable(true);
        toInfo.setFocusable(true);
        toInfo.setContentDescription("查看歌曲信息页");
        toInfo.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                requestTab(0);
            }
        });
        lyrHead.addView(toInfo);
        lrcOffsetBtn = Ui.tv(this, "偏移 0.0s", 12, Ui.TEXT2, false);
        lrcOffsetBtn.setPadding(dp(8), dp(6), dp(8), dp(6));
        lrcOffsetBtn.setClickable(true);
        lrcOffsetBtn.setFocusable(true);
        lrcOffsetBtn.setContentDescription("调整歌词快慢偏移");
        lrcOffsetBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showLrcOffsetSheet(lyricsTrackName());
            }
        });
        lyrHead.addView(lrcOffsetBtn);
        TextView followBtn = Ui.tv(this, "跟随正在播放", 12, Ui.BRAND, true);
        followBtn.setPadding(dp(10), dp(6), dp(2), dp(6));
        followBtn.setClickable(true);
        followBtn.setFocusable(true);
        followBtn.setContentDescription("查看正在播放音乐的歌词");
        followBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                lyricsTrack = "";
                lyrShownFile = "";
                loadLyrics();
                if (lyrScroll != null) {
                    lyrScroll.smoothScrollTo(0, 0);
                }
            }
        });
        lyrHead.addView(followBtn);
        c.addView(lyrHead, Ui.lpMatchWrap());

        lyrSource = Ui.tv(this, "", 11.5f, Ui.TEXT3, false);
        lyrSource.setPadding(dp(2), dp(6), dp(2), dp(6));
        lyrSource.setLineSpacing(dp(2), 1.4f);
        c.addView(lyrSource, Ui.lpMatchWrap());

        // ---- 歌词快捷调节条：字号（A- / A+）+ 逐字落笔跳动开关（与播放页同步生效）
        LinearLayout lyrCtrl = Ui.row(this);
        lyrCtrl.setGravity(Gravity.CENTER_VERTICAL);
        lyrCtrl.setBackground(Ui.bgStroke(Ui.CARD, 12, Ui.LINE, 0.7f, this));
        lyrCtrl.setPadding(dp(10), dp(6), dp(10), dp(6));
        LinearLayout.LayoutParams lclp = Ui.lpMatchWrap();
        lclp.bottomMargin = dp(8);

        final TextView fontLbl = Ui.tnum(this, Math.round(lyricFontSp()) + "sp", 11.5f, Ui.TEXT2, true);
        fontLbl.setPadding(dp(6), 0, dp(6), 0);
        TextView fontMinus = Ui.tv(this, "A-", 11.5f, Ui.TEXT, true);
        fontMinus.setBackground(Ui.bg(Ui.FILL, 999, this));
        fontMinus.setPadding(dp(10), dp(4), dp(10), dp(4));
        fontMinus.setClickable(true);
        fontMinus.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                float nv = Math.max(13f, lyricFontSp() - 1f);
                setLyricFontSp(nv);
                fontLbl.setText(Math.round(nv) + "sp");
            }
        });
        TextView fontPlus = Ui.tv(this, "A+", 11.5f, Ui.TEXT, true);
        fontPlus.setBackground(Ui.bg(Ui.FILL, 999, this));
        fontPlus.setPadding(dp(10), dp(4), dp(10), dp(4));
        fontPlus.setClickable(true);
        fontPlus.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                float nv = Math.min(22f, lyricFontSp() + 1f);
                setLyricFontSp(nv);
                fontLbl.setText(Math.round(nv) + "sp");
            }
        });
        lyrCtrl.addView(fontMinus);
        lyrCtrl.addView(fontLbl);
        lyrCtrl.addView(fontPlus);

        View ctrlGap = new View(this);
        lyrCtrl.addView(ctrlGap, new LinearLayout.LayoutParams(0, 1, 1f));

        final TextView sweepPill = Ui.tv(this, "", 11.5f, Ui.BRAND, true);
        sweepPill.setPadding(dp(10), dp(4), dp(10), dp(4));
        sweepPill.setClickable(true);
        sweepPill.setFocusable(true);
        final Runnable paintSweep = new Runnable() {
            @Override
            public void run() {
                boolean on = wordSweepEnabled();
                sweepPill.setText(on ? "逐字落笔：开" : "逐字落笔：关");
                sweepPill.setTextColor(on ? Ui.BRAND : Ui.TEXT3);
                sweepPill.setBackground(Ui.bg(on ? Ui.BRAND_SOFT : Ui.FILL, 999, MusicActivity.this));
            }
        };
        paintSweep.run();
        sweepPill.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setWordSweepEnabled(!wordSweepEnabled());
                paintSweep.run();
            }
        });
        lyrCtrl.addView(sweepPill);
        c.addView(lyrCtrl, lclp);

        lyrBox = Ui.col(this);
        lyrBox.setPadding(dp(2), dp(2), dp(2), dp(10));
        c.addView(lyrBox, Ui.lpMatchWrap());

        // ---- 曲库区
        LinearLayout head = Ui.row(this);
        LinearLayout.LayoutParams hlp = Ui.lpMatchWrap();
        hlp.topMargin = dp(16);
        head.setLayoutParams(hlp);
        TextView h = Ui.tv(this, "本地曲库", 15, Ui.TEXT, true);
        head.addView(h, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView imp = Ui.tv(this, "导入音乐", 13, Ui.BRAND, true);
        imp.setPadding(dp(10), dp(6), dp(2), dp(6));
        imp.setClickable(true);
        imp.setFocusable(true);
        imp.setContentDescription("导入音乐");
        imp.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickMusic();
            }
        });
        head.addView(imp);
        c.addView(head, hlp);

        HorizontalScrollView plHsv = new HorizontalScrollView(this);
        plHsv.setHorizontalScrollBarEnabled(false);
        libPlaylistBar = Ui.row(this);
        libPlaylistBar.setPadding(0, dp(2), 0, dp(2));
        plHsv.addView(libPlaylistBar);
        c.addView(plHsv, Ui.lpMatchWrap());

        TextView tip = Ui.tv(this, "点击任意音乐文件可编辑：导入 / 更换 LRC 歌词、查看歌词、播放或从曲库移除。右上「歌单与排序」可新建歌单并按住拖动自定义顺序。", 11, Ui.TEXT3, false);
        tip.setLineSpacing(dp(2), 1.4f);
        tip.setPadding(dp(2), dp(4), dp(2), dp(8));
        c.addView(tip, Ui.lpMatchWrap());

        libList = Ui.col(this);
        c.addView(libList, Ui.lpMatchWrap());

        TextView note = Ui.tv(this, "支持 mp3 / m4a / wav / flac / ogg 等本机音频；导入后复制到本机音乐库，卸载 App 不影响原始文件。同名 .lrc 歌词会与音频一起识别。", 11, Ui.TEXT3, false);
        note.setLineSpacing(dp(2), 1.45f);
        note.setPadding(dp(2), dp(14), dp(2), 0);
        c.addView(note, Ui.lpMatchWrap());

        sv.addView(c, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sv.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                int a = event.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_MOVE) {
                    lyrHoldUntil = SystemClock.uptimeMillis() + 4000L;
                }
                return false;
            }
        });
        return sv;
    }

    private void addLyricsHint(String text) {
        if (lyrBox == null) {
            return;
        }
        TextView t = Ui.tv(this, text, 12.5f, Ui.TEXT2, false);
        t.setLineSpacing(dp(3), 1.55f);
        t.setPadding(dp(2), dp(12), dp(2), 0);
        lyrBox.addView(t, Ui.lpMatchWrap());
    }

    /** Short copyright hint shown next to the 「联网匹配歌词」 button (verbatim required copy). */
    public static final String LYRICS_COPY_HINT = "歌词版权归原权利人所有，仅用于本机个人播放显示；第三方来源由你主动启用，使用后请遵守其服务条款。";

    /** "联网匹配歌词" button + short hint: matching only runs on explicit user action. */
    private void addLyricsMatchBtn(final String nm) {
        if (lyrBox == null) {
            return;
        }
        TextView btn = Ui.ghostBtn(this, "联网匹配歌词", 44);
        btn.setContentDescription("联网匹配歌词");
        LinearLayout.LayoutParams lp = Ui.lpMatchWrap();
        lp.topMargin = dp(10);
        btn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                lyricsTrack = nm;
                LrcFinder.forget(nm);
                Ui.toast(MusicActivity.this, "正在联网匹配歌词…");
                requestOnlineLrc(nm, true);
            }
        });
        lyrBox.addView(btn, lp);
        TextView hint = Ui.tv(this, LYRICS_COPY_HINT, 10.5f, Ui.TEXT3, false);
        hint.setLineSpacing(dp(2), 1.4f);
        hint.setPadding(dp(2), dp(6), dp(2), 0);
        lyrBox.addView(hint, Ui.lpMatchWrap());
    }

    private void addLyricsPolicyLink() {
        if (lyrBox == null) {
            return;
        }
        TextView link = Ui.textBtn(this, "歌词匹配与第三方来源说明", Ui.BRAND);
        link.setPadding(dp(2), dp(8), dp(2), dp(2));
        link.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showLyricsPolicySheet();
            }
        });
        lyrBox.addView(link, Ui.lpWrap());
    }

    /**
     * 「歌词匹配与第三方来源说明」：写明只主动触发、仅保存同名 .lrc 本机显示、版权归属、
     * 默认优先 LRCLIB、第三方兜底默认关闭且仅技术转接（不缓存/不托管/不上传）、权利人通知渠道。
     */
    private void showLyricsPolicySheet() {
        dismissEditSheet();
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(this);
        box.addView(Ui.tv(this, "歌词匹配与第三方来源说明", 16, Ui.TEXT, true));
        String policy = "1. 联网匹配仅在你主动点击「联网匹配歌词」时触发，用于为本地已有的音频查找歌词并保存为同名 .lrc 文件，供本机个人播放时显示；本应用不会自动联网抓取歌词，也不会分发、再分发或将其用于商业用途。\n\n"
                + "2. 歌词著作权归各自权利人及版权方所有，本应用不主张任何歌词权利，也不托管、不缓存歌词到任何服务器；匹配结果只保存在你的本机音乐目录。\n\n"
                + "3. 默认优先使用 LRCLIB 等开放授权歌词库；网易云音乐等第三方兜底来源默认关闭，只有你在下方主动启用后才会在开放库未命中时作技术转接查询，不使用你的账号、不缓存、不托管、不上传音频文件或个人数据。\n\n"
                + "4. 权利人如认为相关歌词展示侵犯权益，可通过联系邮箱 " + LegalDocs.CONTACT_EMAIL + " 或 GitHub Issues（https://github.com/xinyuan-ai-China/nomi-reader/issues）提交权属信息与通知；经核实后我们会停止该来源匹配并移除相关配置。";
        TextView body = Ui.tv(this, policy, 12.5f, Ui.TEXT2, false);
        body.setLineSpacing(dp(3), 1.5f);
        body.setPadding(0, dp(8), 0, dp(8));
        box.addView(body, Ui.lpMatchWrap());
        box.addView(Ui.toggleRow(this, "启用第三方兜底歌词来源（网易云音乐等）", "默认关闭；启用后仅在 LRCLIB 未命中时作技术转接查询，使用即表示你同意遵守其服务条款", Prefs.thirdPartyLyricsEnabled(this), new Ui.OnToggle() {
            @Override
            public void onChange(boolean checked) {
                Prefs.setThirdPartyLyricsEnabled(MusicActivity.this, checked);
                Ui.toast(MusicActivity.this, checked ? "已启用第三方兜底歌词来源（仅作技术转接）" : "已关闭第三方兜底歌词来源（仅使用 LRCLIB 等开放库）");
            }
        }));
        TextView close = Ui.ghostBtn(this, "关闭", 44);
        LinearLayout.LayoutParams clp = Ui.lpMatchWrap();
        clp.topMargin = dp(10);
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    if (holder[0] != null) {
                        holder[0].dismiss();
                    }
                } catch (Throwable ignored) {
                }
            }
        });
        box.addView(close, clp);
        holder[0] = Ui.bottomSheet(this, "歌词匹配与第三方来源说明", box);
    }

    /** 手动选择 / 修改歌词：编辑当前歌曲的歌词文本（支持 LRC 时间轴），保存为同名 .lrc。 */
    private void showEditLyricsSheet(final String nm) {
        dismissEditSheet();
        final Dialog[] holder = new Dialog[1];
        String initial = "";
        File lrcFile = MusicMeta.findLrc(new File(Library.musicDir(this), nm));
        if (lrcFile != null && lrcFile.isFile()) {
            initial = Library.readText(lrcFile);
            if (initial == null) {
                initial = "";
            }
        }
        if (initial.trim().length() == 0) {
            MusicMeta.Lyrics ly = MusicMeta.lyrics(this, nm);
            if (ly != null && ly.raw != null) {
                initial = ly.raw;
            }
        }
        LinearLayout box = Ui.col(this);
        TextView head = Ui.tv(this, "编辑歌词 · " + nm, 14, Ui.TEXT, true);
        head.setSingleLine(true);
        head.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        box.addView(head);
        TextView tip = Ui.tv(this, "可直接输入或修改歌词：带 [mm:ss.xx] 时间轴的 LRC 会逐行高亮，纯文本则整段显示。保存后写入本机同名 .lrc，立即生效。", 11, Ui.TEXT3, false);
        tip.setLineSpacing(dp(2), 1.4f);
        tip.setPadding(0, dp(4), 0, dp(8));
        box.addView(tip);
        final EditText edit = Ui.edit(this, "输入歌词（可含 LRC 时间轴）", initial, true);
        edit.setMinLines(10);
        edit.setMaxLines(16);
        edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        box.addView(edit, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(260)));
        LinearLayout actions = Ui.row(this);
        LinearLayout.LayoutParams alp = Ui.lpMatchWrap();
        alp.topMargin = dp(10);
        actions.setLayoutParams(alp);
        TextView cancel = Ui.ghostBtn(this, "取消", 44);
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    if (holder[0] != null) {
                        holder[0].dismiss();
                    }
                } catch (Throwable ignored) {
                }
            }
        });
        TextView save = Ui.primaryBtn(this, "保存歌词", 44);
        save.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String text = edit.getText() == null ? "" : edit.getText().toString();
                if (text.trim().length() == 0) {
                    Ui.toast(MusicActivity.this, "歌词内容不能为空");
                    return;
                }
                try {
                    MusicMeta.saveLrcText(MusicActivity.this, nm, text);
                    try {
                        if (holder[0] != null) {
                            holder[0].dismiss();
                        }
                    } catch (Throwable ignored) {
                    }
                    lyricsTrack = nm;
                    lyrShownFile = "";
                    refreshLibrary();
                    loadLyrics();
                    Ui.toast(MusicActivity.this, "已保存歌词到本机同名 .lrc");
                } catch (Throwable t) {
                    Ui.toast(MusicActivity.this, "保存歌词失败：" + (t.getMessage() == null ? t.toString() : t.getMessage()));
                }
            }
        });
        LinearLayout.LayoutParams a1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams a2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        a2.leftMargin = dp(8);
        actions.addView(cancel, a1);
        actions.addView(save, a2);
        box.addView(actions);
        holder[0] = Ui.bottomSheet(this, "编辑歌词", box);
        editSheet = holder[0];
    }

    /** "导入 LRC 歌词" button shown inside the lyrics area when there are no lyrics yet. */
    private void addLyricsPickBtn(final String nm) {
        if (lyrBox == null) {
            return;
        }
        TextView btn = Ui.primaryBtn(this, "选择 LRC 歌词文件", 44);
        btn.setContentDescription("选择 LRC 歌词文件");
        LinearLayout.LayoutParams lp = Ui.lpMatchWrap();
        lp.topMargin = dp(12);
        btn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickLrcFor(nm);
            }
        });
        lyrBox.addView(btn, lp);
    }

    /** Open the system file picker for an .lrc file matching {@code name}. */
    private void pickLrcFor(final String name) {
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

    /** Auto / manual online lyric match; on success reload library + lyrics for this track. */
    private void requestOnlineLrc(final String nm, final boolean force) {
        if (nm == null || nm.length() == 0) {
            return;
        }
        if (!force && LrcFinder.wasAttempted(nm)) {
            return;
        }
        LrcFinder.findAndSave(this, nm, force, new LrcFinder.Callback() {
            @Override
            public void onDone(File lrc, String source, String message) {
                if (isFinishing()) {
                    return;
                }
                if (lrc != null) {
                    Ui.toast(MusicActivity.this, "已匹配歌词：" + lrc.getName() + (source != null && source.length() > 0 ? "（" + source + "）" : ""));
                    refreshLibrary();
                    lyrShownFile = "";
                    loadLyrics();
                } else {
                    if (!force && message != null && !message.contains("未找到") && !message.contains("已有")) {
                        LrcFinder.forget(nm);
                    }
                    if (force) {
                        Ui.toast(MusicActivity.this, "未找到匹配歌词" + (message != null && message.length() > 0 ? "：" + message : ""));
                    }
                }
            }
        });
    }

    private static String offsetLabel(float sec) {
        return "偏移 " + (sec > 0 ? "+" : "") + String.format(Locale.US, "%.1f", sec) + " 秒";
    }

    private void refreshLrcOffsetLabel(String nm) {
        if (lrcOffsetBtn == null) {
            return;
        }
        float off = nm == null || nm.length() == 0 ? 0f : Prefs.lrcOffsetSec(this, nm);
        lrcOffsetBtn.setText("偏移 " + (off > 0 ? "+" : "") + String.format(Locale.US, "%.1f", off) + "s");
        lrcOffsetBtn.setTextColor(Math.abs(off) > 0.001f ? Ui.BRAND : Ui.TEXT2);
    }

    /** Per-song lyric speed adjustment: positive = lyrics later, negative = lyrics earlier; remembered. */
    private void showLrcOffsetSheet(final String nm) {
        if (nm == null || nm.length() == 0) {
            Ui.toast(this, "先在下方曲库选择一首音乐");
            return;
        }
        dismissEditSheet();
        final Dialog[] holder = new Dialog[1];
        final float cur = Prefs.lrcOffsetSec(this, nm);
        LinearLayout box = Ui.col(this);
        TextView title = Ui.tv(this, "《" + nm + "》", 14, Ui.TEXT, true);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        box.addView(title);
        TextView val = Ui.tv(this, offsetLabel(cur), 24, Ui.BRAND, true);
        val.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams vlp = Ui.lpMatchWrap();
        vlp.topMargin = dp(8);
        vlp.bottomMargin = dp(4);
        box.addView(val, vlp);
        TextView tip = Ui.tv(this, "正数 = 歌词延后显示（歌词比歌曲快时调大）；负数 = 歌词提前显示。调整结果会记住到这首歌，下次播放自动生效。", 12, Ui.TEXT2, false);
        tip.setLineSpacing(dp(2), 1.45f);
        LinearLayout.LayoutParams tlp = Ui.lpMatchWrap();
        tlp.bottomMargin = dp(10);
        box.addView(tip, tlp);
        final float[] opts = {-2f, -1f, -0.5f, 0.5f, 1f, 2f};
        for (int r = 0; r < 2; r++) {
            LinearLayout row = Ui.row(this);
            LinearLayout.LayoutParams rlp = Ui.lpMatchWrap();
            rlp.bottomMargin = dp(8);
            row.setLayoutParams(rlp);
            for (int k = 0; k < 3; k++) {
                final float delta = opts[r * 3 + k];
                TextView b = Ui.optionRow(this, (delta > 0 ? "+" : "") + String.format(Locale.US, "%.1f", delta) + " 秒", false, false);
                b.setGravity(Gravity.CENTER);
                b.setPadding(dp(4), dp(10), dp(4), dp(10));
                b.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        try {
                            if (holder[0] != null) {
                                holder[0].dismiss();
                            }
                        } catch (Throwable ignored) {
                        }
                        float next = Prefs.lrcOffsetSec(MusicActivity.this, nm) + delta;
                        Prefs.setLrcOffsetSec(MusicActivity.this, nm, next);
                        lyrShownFile = "";
                        loadLyrics();
                        refreshLibrary();
                        Ui.toast(MusicActivity.this, offsetLabel(Prefs.lrcOffsetSec(MusicActivity.this, nm)) + "（已记住）");
                        showLrcOffsetSheet(nm);
                    }
                });
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (k > 0) {
                    blp.leftMargin = dp(6);
                }
                row.addView(b, blp);
            }
            box.addView(row);
        }
        TextView reset = Ui.ghostBtn(this, "恢复 0.0 秒", 42);
        reset.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    if (holder[0] != null) {
                        holder[0].dismiss();
                    }
                } catch (Throwable ignored) {
                }
                Prefs.setLrcOffsetSec(MusicActivity.this, nm, 0f);
                lyrShownFile = "";
                loadLyrics();
                refreshLibrary();
                Ui.toast(MusicActivity.this, "已恢复 0.0 秒");
                showLrcOffsetSheet(nm);
            }
        });
        LinearLayout.LayoutParams rslp = Ui.lpMatchWrap();
        rslp.topMargin = dp(4);
        box.addView(reset, rslp);
        TextView close = Ui.ghostBtn(this, "关闭", 42);
        LinearLayout.LayoutParams clp = Ui.lpMatchWrap();
        clp.topMargin = dp(8);
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    if (holder[0] != null) {
                        holder[0].dismiss();
                    }
                } catch (Throwable ignored) {
                }
            }
        });
        box.addView(close, clp);
        holder[0] = Ui.bottomSheet(this, "歌词快慢调整", box);
    }

    private void loadLyrics() {
        if (lyrBox == null) {
            return;
        }
        final int tok = ++lyrToken;
        final LinearLayout box = lyrBox;
        box.removeAllViews();
        lineViews = new ArrayList<>();
        lyr = null;
        lastLine = -2;
        final String nm = lyricsTrackName();
        lyrShownFile = nm;
        refreshLrcOffsetLabel(nm);
        if (nm.length() == 0) {
            if (lyrSource != null) {
                lyrSource.setText("暂无歌曲");
            }
            addLyricsHint("先在下方「本地曲库」导入音乐，\n再点击音乐文件选择对应的 .lrc 歌词文件导入。");
            return;
        }
        if (lyrSource != null) {
            lyrSource.setText("正在读取歌词…");
        }
        final android.content.Context app = getApplicationContext();
        bg.execute(new Runnable() {
            @Override
            public void run() {
                final MusicMeta.Meta m = MusicMeta.read(app, nm);
                final MusicMeta.Lyrics ly = MusicMeta.lyrics(app, nm);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (tok != lyrToken || lyrBox != box || tab != 1 || isFinishing()) {
                            return;
                        }
                        renderLyrics(nm, m, ly);
                    }
                });
            }
        });
    }

    private void renderLyrics(String nm, MusicMeta.Meta m, MusicMeta.Lyrics ly) {
        if (lyrBox == null) {
            return;
        }
        final String title = m != null && m.title != null && m.title.length() > 0 ? m.title : nm;
        lyr = ly;
        if (ly == null) {
            ly = new MusicMeta.Lyrics();
        }
        if (ly.isEmpty()) {
            if (lyrSource != null) {
                lyrSource.setText("《" + title + "》 · 暂无歌词");
            }
            addLyricsHint("暂无歌词\n\n点击下方「联网匹配歌词」后才会联网检索（同时按「歌名 - 歌手」与「歌手 - 歌名」双向检索，并参考音频内嵌标签，匹配后保存为同名 .lrc 仅用于本机显示）；\n也可以导入本地 .lrc 歌词文件，或手动编辑歌词文本；\n也支持内嵌歌词（ID3 USLT / FLAC LYRICS / MP4 ©lyr）。");
            addLyricsMatchBtn(nm);
            addLyricsPickBtn(nm);
            addLyricsPolicyLink();
            return;
        }
        if (lyrSource != null) {
            float off = Prefs.lrcOffsetSec(this, nm);
            String offTxt = Math.abs(off) > 0.001f ? " · 偏移 " + offsetLabel(off).replace("偏移 ", "") : "";
            lyrSource.setText("《" + title + "》 · 歌词来源：" + ly.source + (ly.synced ? " · 时间轴歌词" : " · 纯文本") + offTxt);
        }
        final boolean fromLrc = ly.source != null && ly.source.indexOf(".lrc") >= 0;
        if (!ly.synced) {
            TextView t = Ui.tv(this, ly.raw, 15.5f, Ui.TEXT, false);
            t.setLineSpacing(dp(5), 1.6f);
            t.setTextIsSelectable(true);
            lyrBox.addView(t, Ui.lpMatchWrap());
            if (!fromLrc) {
                addLyricsReplaceBtn(nm);
            }
            return;
        }
        if (ly.lines.isEmpty()) {
            addLyricsHint("（纯音乐 / 暂无歌词）");
            return;
        }
        float baseSp = Math.max(12f, lyricFontSp() - 1f);
        for (int i = 0; i < ly.lines.size(); i++) {
            final MusicMeta.LrcLine ln = ly.lines.get(i);
            String text = ln.text;
            TextView t = Ui.tv(this, text == null || text.length() == 0 ? "·" : text, baseSp, Ui.TEXT3, false);
            t.setPadding(dp(4), dp(7), dp(4), dp(7));
            t.setLineSpacing(dp(2), 1.35f);
            t.setLetterSpacing(0.02f);
            t.setContentDescription(text);
            t.setClickable(true);
            t.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (Ambience.musicPlaying() || Ambience.isMusicPaused()) {
                        Ambience.seekMusic(Math.max(0, ln.timeMs));
                        MusicService.send(MusicActivity.this, MusicService.ACTION_SYNC);
                        lastLine = -2;
                        updateLyricsHighlight();
                    }
                }
            });
            lyrBox.addView(t, Ui.lpMatchWrap());
            lineViews.add(t);
        }
        lastLine = -2;
        updateLyricsHighlight();
        if (!fromLrc) {
            addLyricsReplaceBtn(nm);
        }
    }

    /** Small "import / replace LRC" link under embedded / plain lyrics. */
    private void addLyricsReplaceBtn(final String nm) {
        if (lyrBox == null) {
            return;
        }
        TextView b = Ui.textBtn(this, "导入 / 更换 LRC 歌词文件", Ui.BRAND);
        b.setPadding(dp(2), dp(14), dp(2), dp(6));
        b.setContentDescription("导入或更换 LRC 歌词文件");
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickLrcFor(nm);
            }
        });
        lyrBox.addView(b, Ui.lpWrap());
    }

    private void updateLyricsHighlight() {
        if (lyr == null || !lyr.synced || lineViews == null || lineViews.isEmpty()) {
            return;
        }
        int pos = Ambience.musicPosition();
        int idx = lyr.indexAt(pos);
        boolean lineChanged = (idx != lastLine);
        if (lineChanged) {
            int prev = lastLine;
            lastLine = idx;
            if (prev >= 0 && prev < lineViews.size()) {
                styleLyricLine(lineViews.get(prev), false, prev, pos, false);
            }
        }
        if (idx >= 0 && idx < lineViews.size()) {
            // 合并页下方还有曲库列表，自动滚动会打断浏览列表；这里做逐字落笔高亮与切行微弹动
            styleLyricLine(lineViews.get(idx), true, idx, pos, lineChanged);
        }
    }

    private void styleLyricLine(TextView t, boolean on, int lineIdx, int posMs, boolean animateBeat) {
        float base = Math.max(12f, lyricFontSp() - 1f);
        t.setTypeface(on ? Ui.SANS_BOLD : Ui.SANS);
        t.setTextSize(on ? (base + 2f) : base);
        String raw = (lyr != null && lineIdx >= 0 && lineIdx < lyr.lines.size() && lyr.lines.get(lineIdx).text != null)
                ? lyr.lines.get(lineIdx).text : "";
        if (raw.length() == 0) {
            raw = "·";
        }
        if (!on) {
            t.setText(raw);
            t.setTextColor(Ui.TEXT3);
            t.setScaleX(1f);
            t.setScaleY(1f);
            return;
        }
        if (wordSweepEnabled() && lyr != null && lineIdx >= 0 && lineIdx < lyr.lines.size() && raw.length() > 1) {
            int startMs = lyr.lines.get(lineIdx).timeMs;
            int nextMs = (lineIdx + 1 < lyr.lines.size()) ? lyr.lines.get(lineIdx + 1).timeMs : (startMs + Math.max(1800, raw.length() * 320));
            int rawGap = Math.max(500, nextMs - startMs);
            int singDur = Math.min(rawGap, Math.max(1200, raw.length() * 330));
            float frac = Math.max(0f, Math.min(1f, (posMs - startMs) / (float) singDur));
            int lit = Math.max(1, Math.min(raw.length(), (int) Math.ceil(frac * raw.length())));
            if (!animateBeat && lit == lastLineLit) {
                return;
            }
            lastLineLit = lit;
            android.text.SpannableString ss = new android.text.SpannableString(raw);
            ss.setSpan(new android.text.style.ForegroundColorSpan(Ui.BRAND), 0, lit, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (lit < raw.length()) {
                ss.setSpan(new android.text.style.ForegroundColorSpan(Ui.alpha(Ui.TEXT, 0.72f)), lit, raw.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            t.setText(ss);
        } else {
            lastLineLit = -1;
            t.setText(raw);
            t.setTextColor(Ui.BRAND);
        }
        if (animateBeat && !Ui.isReducedMotion(this)) {
            t.setPivotX(0f);
            t.setScaleX(0.96f);
            t.setScaleY(0.96f);
            t.animate().scaleX(1f).scaleY(1f).setDuration(180L).start();
        }
    }

    // ================================================================ 曲库（合并页下半部分）

    /** Lightweight per-track info: {title, artist, durationLabel}. */
    private static String[] quickInfo(File f) {
        String base = f.getName();
        int dot = base.lastIndexOf('.');
        if (dot > 0) {
            base = base.substring(0, dot);
        }
        String title = base;
        String artist = "";
        String dur = "--:--";
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            mmr.setDataSource(f.getAbsolutePath());
            String v = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE);
            if (v != null && v.trim().length() > 0) {
                title = v.trim();
            }
            v = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST);
            if (v != null) {
                artist = v.trim();
            }
            String ms = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (ms != null) {
                long d = Long.parseLong(ms);
                dur = MusicMeta.formatDuration((int) d);
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                mmr.release();
            } catch (Throwable ignored) {
            }
        }
        return new String[]{title, artist, dur};
    }

    private static String[] placeholderInfo(File f) {
        String base = f.getName();
        int dot = base.lastIndexOf('.');
        if (dot > 0) {
            base = base.substring(0, dot);
        }
        return new String[]{base, "", "--:--"};
    }

    private String libSubText(String nm, String[] info, boolean isCur) {
        File f = new File(Library.musicDir(this), nm);
        File lrcSide = MusicMeta.findLrc(f);
        String artist = info != null && info.length > 1 && info[1] != null ? info[1] : "";
        String sub = (artist.length() > 0 ? artist + " · " : "") + (lrcSide != null ? "歌词：" + lrcSide.getName() : "本地音频");
        if (isCur) {
            sub = (Ambience.musicPlaying() ? "正在播放 · " : "已暂停 · ") + sub;
        }
        return sub;
    }

    private void refreshLibrary() {
        if (libList == null) {
            return;
        }
        final int tok = ++libToken;
        libList.removeAllViews();
        if (libPlaylistBar != null) {
            libPlaylistBar.removeAllViews();
            final String activePl = MusicStore.activeId(this);
            for (final MusicStore.Playlist pl : MusicStore.playlists(this)) {
                boolean on = pl.id.equals(activePl);
                TextView chip = Ui.chip(this, pl.name, on);
                chip.setTextSize(11.5f);
                chip.setPadding(dp(11), dp(6), dp(11), dp(6));
                LinearLayout.LayoutParams clp = Ui.lpWrap();
                clp.rightMargin = dp(6);
                chip.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        Ambience.switchPlaylist(MusicActivity.this, pl.id);
                        MusicService.send(MusicActivity.this, MusicService.ACTION_SYNC);
                        refreshLibrary();
                    }
                });
                libPlaylistBar.addView(chip, clp);
            }
            TextView mgr = Ui.tv(this, "歌单与排序", 12, Ui.BRAND, true);
            mgr.setPadding(dp(8), dp(6), dp(4), dp(6));
            mgr.setClickable(true);
            mgr.setFocusable(true);
            mgr.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    startActivity(new Intent(MusicActivity.this, PlaylistActivity.class));
                }
            });
            libPlaylistBar.addView(mgr, Ui.lpWrap());
        }
        List<String> names = MusicStore.tracks(this, MusicStore.activeId(this));
        if (names.isEmpty()) {
            LinearLayout empty = Ui.col(this);
            empty.setBackground(Ui.bg(Ui.CARD, 14, this));
            empty.setElevation(dp(2));
            empty.setPadding(dp(16), dp(18), dp(16), dp(18));
            empty.setGravity(Gravity.CENTER_HORIZONTAL);
            empty.addView(Ui.icon(this, "music", Ui.BRAND, 28));
            TextView t = Ui.tv(this, "曲库还是空的", 14, Ui.TEXT, true);
            LinearLayout.LayoutParams tlp = Ui.lpWrap();
            tlp.topMargin = dp(8);
            empty.addView(t, tlp);
            TextView d = Ui.tv(this, "点右上角「导入音乐」添加本地 mp3 / m4a / wav / flac。\n生成的 AI 音乐会出现在「资产」页的 AI 音乐分组里。", 11.5f, Ui.TEXT3, false);
            d.setGravity(Gravity.CENTER);
            d.setLineSpacing(dp(2), 1.45f);
            LinearLayout.LayoutParams dlp = Ui.lpWrap();
            dlp.topMargin = dp(6);
            empty.addView(d, dlp);
            TextView b = Ui.primaryBtn(this, "导入音乐", 44);
            LinearLayout.LayoutParams blp = Ui.lpMatchWrap();
            blp.topMargin = dp(14);
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    pickMusic();
                }
            });
            empty.addView(b, blp);
            libList.addView(empty, Ui.lpMatchWrap());
            return;
        }
        final String curName = Ambience.currentMusicName();
        final boolean curActive = Ambience.musicPlaying() || Ambience.isMusicPaused();
        final String lyricNm = lyricsTrackName();
        File dir = Library.musicDir(this);
        final List<Runnable> pending = new ArrayList<>();
        for (int i = 0; i < names.size(); i++) {
            final String nm = names.get(i);
            final File f = new File(dir, nm);
            final String cacheKey = f.getAbsolutePath() + "|" + f.lastModified() + "|" + f.length();
            String[] info = infoCache.get(cacheKey);
            final boolean needInfo = info == null;
            if (info == null) {
                info = placeholderInfo(f);
            }
            final String[] shownInfo = info;
            boolean isCur = curActive && nm.equals(curName);
            boolean isLyr = nm.equals(lyricNm);
            LinearLayout row = Ui.row(this);
            row.setBackground(isCur ? Ui.bgStroke(Ui.CARD, 12, Ui.BRAND, 1.5f, this) : Ui.bg(Ui.CARD, 12, this));
            row.setElevation(dp(2));
            row.setPadding(dp(12), dp(9), dp(10), dp(9));
            LinearLayout.LayoutParams rlp = Ui.lpMatchWrap();
            rlp.bottomMargin = dp(8);
            row.setLayoutParams(rlp);

            row.addView(Ui.tnum(this, String.format(Locale.US, "%02d", i + 1), 11, isCur ? Ui.BRAND : Ui.TEXT3, true));
            LinearLayout col = Ui.col(this);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            clp.leftMargin = dp(10);
            col.setLayoutParams(clp);
            TextView nt = Ui.tv(this, nm, 13, isCur ? Ui.BRAND : Ui.TEXT, isCur || isLyr);
            nt.setSingleLine(true);
            nt.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            col.addView(nt);
            TextView st = Ui.tv(this, libSubText(nm, shownInfo, isCur), 10.5f, isCur ? Ui.OK : Ui.TEXT3, false);
            st.setSingleLine(true);
            st.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(st);
            row.addView(col);
            final TextView stRef = st;
            TextView dur = Ui.tnum(this, shownInfo.length > 2 ? shownInfo[2] : "--:--", 10.5f, Ui.TEXT3, false);
            final TextView durRef = dur;
            dur.setPadding(dp(8), 0, dp(6), 0);
            row.addView(dur);
            TextView edit = Ui.tv(this, "编辑", 11.5f, Ui.BRAND, true);
            edit.setPadding(dp(2), dp(4), dp(2), dp(4));
            row.addView(edit);

            row.setClickable(true);
            row.setFocusable(true);
            row.setContentDescription("编辑 " + nm);
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showTrackEditor(nm);
                }
            });
            libList.addView(row, rlp);
            if (needInfo) {
                pending.add(new Runnable() {
                    @Override
                    public void run() {
                        final String[] got = quickInfo(f);
                        infoCache.put(cacheKey, got);
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                if (tok != libToken || tab != 1 || isFinishing()) {
                                    return;
                                }
                                durRef.setText(got.length > 2 ? got[2] : "--:--");
                                boolean nowCur = nm.equals(Ambience.currentMusicName())
                                        && (Ambience.musicPlaying() || Ambience.isMusicPaused());
                                stRef.setText(libSubText(nm, got, nowCur));
                                stRef.setTextColor(nowCur ? Ui.OK : Ui.TEXT3);
                            }
                        });
                    }
                });
            }
        }
        if (!pending.isEmpty()) {
            bg.execute(new Runnable() {
                @Override
                public void run() {
                    for (Runnable r : pending) {
                        if (tok != libToken) {
                            break;
                        }
                        try {
                            r.run();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            });
        }
    }

    private LinearLayout editAction(String glyph, String title, String sub, boolean danger, View.OnClickListener l) {
        LinearLayout row = Ui.row(this);
        row.setBackground(Ui.bg(Ui.FILL, 12, this));
        row.setPadding(dp(10), dp(10), dp(10), dp(10));
        LinearLayout.LayoutParams lp = Ui.lpMatchWrap();
        lp.bottomMargin = dp(8);
        row.setLayoutParams(lp);
        String iconName;
        if ("☰".equals(glyph) || "≡".equals(glyph)) {
            iconName = "lyrics";
        } else if ("✎".equals(glyph)) {
            iconName = "user-edit";
        } else if ("✕".equals(glyph)) {
            iconName = "close";
        } else if ("▶".equals(glyph)) {
            iconName = "play";
        } else if ("±".equals(glyph)) {
            iconName = "timer";
        } else {
            iconName = "more";
        }
        FrameLayout icBox = new FrameLayout(this);
        icBox.setBackground(Ui.bg(danger ? Ui.bgSoft(Ui.WARN) : Ui.BRAND_SOFT, 11, this));
        FrameLayout.LayoutParams iclp = new FrameLayout.LayoutParams(dp(16), dp(16));
        iclp.gravity = Gravity.CENTER;
        icBox.addView(Ui.icon(this, iconName, danger ? Ui.WARN : Ui.BRAND, 16), iclp);
        row.addView(icBox, new LinearLayout.LayoutParams(dp(34), dp(34)));
        LinearLayout col = Ui.col(this);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.leftMargin = dp(11);
        col.setLayoutParams(clp);
        col.addView(Ui.tv(this, title, 14, danger ? (Ui.isNight() ? Ui.WARN : 0xFFC0562A) : Ui.TEXT, true));
        if (sub != null && sub.length() > 0) {
            TextView st = Ui.tv(this, sub, 11, Ui.TEXT3, false);
            st.setPadding(0, dp(2), 0, 0);
            st.setLineSpacing(dp(2), 1.35f);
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

    /** Tap a music file → edit sheet: view lyrics, import / replace .lrc, play, or remove from library. */
    private void showTrackEditor(final String nm) {
        dismissEditSheet();
        final File f = new File(Library.musicDir(this), nm);
        MusicMeta.Lyrics ly = MusicMeta.lyrics(this, nm);
        File lrcFile = MusicMeta.findLrc(f);
        String lrcState;
        if (lrcFile != null && !ly.isEmpty() && ly.source != null && ly.source.indexOf(".lrc") >= 0) {
            lrcState = "已导入歌词：" + lrcFile.getName() + (ly.synced ? "（时间轴）" : "（纯文本）");
        } else if (!ly.isEmpty()) {
            lrcState = "当前歌词来自" + ly.source + "，可导入 .lrc 歌词文件替换";
        } else if (lrcFile != null) {
            lrcState = "歌词文件 " + lrcFile.getName() + " 内容为空或无法识别，请重新选择";
        } else {
            lrcState = "尚未导入对应的 .lrc 歌词文件";
        }
        LinearLayout box = Ui.col(this);
        TextView title = Ui.tv(this, nm, 15, Ui.TEXT, true);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        box.addView(title);
        TextView sub = Ui.tv(this, "本地音乐 · " + lrcState, 12, Ui.TEXT2, false);
        sub.setLineSpacing(dp(3), 1.35f);
        LinearLayout.LayoutParams slp = Ui.lpMatchWrap();
        slp.topMargin = dp(4);
        slp.bottomMargin = dp(12);
        box.addView(sub, slp);

        box.addView(editAction("☰", "查看 / 编辑歌词", "在上方歌词区显示这首歌的歌词与 LRC 来源", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissEditSheet();
                lyricsTrack = nm;
                lyrShownFile = "";
                loadLyrics();
                refreshLibrary();
                if (lyrScroll != null) {
                    lyrScroll.smoothScrollTo(0, 0);
                }
            }
        }));
        box.addView(editAction("≡", lrcFile != null ? "更换 LRC 歌词文件" : "导入 LRC 歌词文件", "选择这首歌对应的 .lrc 文件，导入后立即生效", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissEditSheet();
                lyricsTrack = nm;
                pickLrcFor(nm);
            }
        }));
        box.addView(editAction("✎", "编辑歌词文本", "手动输入或修改这首歌的歌词（支持 LRC 时间轴），保存为同名 .lrc 并立即生效", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                lyricsTrack = nm;
                showEditLyricsSheet(nm);
            }
        }));
        box.addView(editAction("⌕", "联网匹配歌词", "用户主动触发：按「歌名 - 歌手」或「歌手 - 歌名」双向检索（并读取内嵌标签），默认优先 LRCLIB；结果保存为同名 .lrc 仅用于本机显示，第三方兜底来源默认关闭", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissEditSheet();
                lyricsTrack = nm;
                LrcFinder.forget(nm);
                Ui.toast(MusicActivity.this, "正在联网匹配歌词…");
                requestOnlineLrc(nm, true);
            }
        }));
        TextView matchHint = Ui.tv(this, LYRICS_COPY_HINT, 10.5f, Ui.TEXT3, false);
        matchHint.setLineSpacing(dp(2), 1.4f);
        matchHint.setPadding(dp(12), 0, dp(12), dp(8));
        box.addView(matchHint, Ui.lpMatchWrap());
        box.addView(editAction("§", "歌词匹配与第三方来源说明", "查看匹配范围、版权归属、第三方来源开关（默认关闭）与权利人联系方式", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showLyricsPolicySheet();
            }
        }));
        box.addView(editAction("±", "歌词快慢调整", "自定义歌词比歌曲快 / 慢几秒（正数延后，负数提前），按歌曲记住", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissEditSheet();
                lyricsTrack = nm;
                showLrcOffsetSheet(nm);
            }
        }));
        if (lrcFile != null) {
            box.addView(editAction("✕", "删除 LRC 歌词", "删除这首歌当前使用的 .lrc 歌词文件并清除偏移（可再联网匹配或重新导入）", true, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dismissEditSheet();
                    boolean ok = MusicMeta.deleteLrc(MusicActivity.this, nm);
                    Ui.toast(MusicActivity.this, ok ? "已删除歌词：" + lrcFile.getName() : "没有可删除的歌词");
                    refreshLibrary();
                    lyrShownFile = "";
                    loadLyrics();
                }
            }));
        }
        box.addView(editAction("▶", "播放这首音乐", "立即播放，并在上方歌词区跟随高亮", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissEditSheet();
                lyricsTrack = "";
                playLocal(nm);
                lyrShownFile = "";
                loadLyrics();
                if (lyrScroll != null) {
                    lyrScroll.smoothScrollTo(0, 0);
                }
            }
        }));
        box.addView(editAction("✕", "从曲库移除", "只删除本机音乐库里的副本，不影响原始文件", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissEditSheet();
                removeLocal(nm, f);
            }
        }));
        box.addView(Ui.tv(this, "LRC 歌词只保存在本机，不会上传；联网匹配仅在你点击后发生。", 11, Ui.TEXT3, false));
        editSheet = Ui.bottomSheet(this, "编辑音乐", box);
    }

    private void removeLocal(String nm, File f) {
        boolean wasCur = nm.equals(Ambience.currentMusicName());
        if (f != null && f.exists()) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
        MusicStore.forgetTrack(this, nm);
        if (wasCur) {
            Ambience.stopMusic();
            MusicService.send(MusicActivity.this, MusicService.ACTION_SYNC);
        }
        if (nm.equals(lyricsTrack)) {
            lyricsTrack = "";
        }
        Ui.toast(MusicActivity.this, "已从曲库移除：" + nm);
        refreshLibrary();
        lyrShownFile = "";
        loadLyrics();
    }

    private void playLocal(String name) {
        Ambience.playMusicFile(this, name, Prefs.musicVolume(this));
        Prefs.setMusicTrack(this, name);
        MusicService.send(this, MusicService.ACTION_SYNC);
        Ui.toast(this, "正在播放：" + name);
        refreshLibrary();
    }

    private void pickMusic() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("audio/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/*"});
        try {
            startActivityForResult(i, REQ_PICK_LIB);
        } catch (Throwable t) {
            try {
                Intent j = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                j.addCategory(Intent.CATEGORY_OPENABLE);
                j.setType("*/*");
                startActivityForResult(j, REQ_PICK_LIB);
            } catch (Throwable t2) {
                Ui.toast(this, "无法打开音乐选择器：" + t2.getMessage());
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        final Uri uri = data.getData();
        if (requestCode == REQ_PICK_LRC) {
            final String musicName = pendingLrcMusic == null ? "" : pendingLrcMusic;
            pendingLrcMusic = "";
            if (musicName.length() == 0) {
                return;
            }
            Ui.toast(this, "正在导入歌词…");
            final Context appCtx = getApplicationContext();
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        final File out = MusicMeta.importLrc(appCtx, musicName, uri);
                        final MusicMeta.Lyrics ly = MusicMeta.lyrics(appCtx, musicName);
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                Ui.toast(MusicActivity.this, "已导入歌词：" + out.getName()
                                        + (ly.synced ? "（时间轴歌词）" : "（纯文本歌词）"));
                                if (tab == 0) {
                                    refreshNowPlaying(true);
                                } else {
                                    refreshLibrary();
                                    lyrShownFile = "";
                                    loadLyrics();
                                }
                            }
                        });
                    } catch (final Throwable t) {
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                String msg = t.getMessage() == null ? t.toString() : t.getMessage();
                                Ui.toast(MusicActivity.this, "导入歌词失败：" + msg);
                            }
                        });
                    }
                }
            }, "nomi-lrc-import").start();
            return;
        }
        if (requestCode == REQ_PICK_LIB) {
            Ui.toast(this, "正在导入音乐…");
            final Context appCtx = getApplicationContext();
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        final File f = Library.importMusic(appCtx, uri);
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                Prefs.setMusicTrack(MusicActivity.this, f.getName());
                                Ui.toast(MusicActivity.this, "已导入音乐：" + f.getName());
                                if (tab == 1) {
                                    refreshLibrary();
                                }
                            }
                        });
                    } catch (final Throwable t) {
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                String msg = t.getMessage() == null ? t.toString() : t.getMessage();
                                Ui.toast(MusicActivity.this, "导入音乐失败：" + msg);
                            }
                        });
                    }
                }
            }, "nomi-music-import").start();
        }
    }
}
