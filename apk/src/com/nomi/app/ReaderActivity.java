package com.nomi.app;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.style.BackgroundColorSpan;
import android.text.style.LineHeightSpan;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure reading view (v0.5.0): typography-first reader, completely separated from listening.
 * Reading progress is stored independently from listening progress (Library.updateReadProgress).
 */
public class ReaderActivity extends Activity {

    private static class Theme {
        int bg;
        int surface;
        int text;
        int muted;
        int accent;
        int line;
        boolean light;
    }

    private String bookId;
    private Library.Book book;
    private BookParser.BookContent content;
    private int chapterIdx = 0;
    private int pendingChapter = -1;
    private int pendingSeg = 0;
    private int targetSeg = 0;
    private int curSeg = 0;
    private boolean loaded = false;
    // follow-narration mode (v0.6.0): highlight & auto-scroll the paragraph currently being read aloud
    private boolean followMode = false;
    private boolean followActive = false;
    private int followPara = -1;
    // v0.8.0: user manually browsed away from the spoken position (free reading while listening continues)
    private boolean followSuspended = false;
    private TextView followBackBtn;
    private Runnable followRunnable;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private Runnable saveRunnable;

    private LinearLayout root;
    private ScrollView scrollView;
    private LinearLayout contentCol;
    private LinearLayout bottomBar;
    private TextView backBtn;
    private TextView topTitle;
    private TextView topSub;
    private TextView bottomInfo;
    private TextView bottomPrev;
    private TextView bottomNext;
    private final List<TextView> topBtns = new ArrayList<>();
    private final List<TextView> paraViews = new ArrayList<>();
    private final List<String> paras = new ArrayList<>();
    private TextView chapterTitleView;
    private TextView chapterMetaView;
    private View headerLine;
    private Theme theme = themeOf("ink");
    private Dialog sheet;

    // paginated "paper page-turn" mode (v0.7.0)
    private boolean pageMode = false;
    private FrameLayout stage;
    private FrameLayout pageLayer;
    private TextView pageBack;
    private TextView pageFront;
    private final List<int[]> pages = new ArrayList<>();
    private SpannableStringBuilder pageFull = new SpannableStringBuilder();
    // highlight span of the spoken paragraph inside pageFull (paged follow mode)
    private Object followBgSpan;
    // chapter index that the current `pages` / `pageFull` were built from (-1 = none)
    private int pagesChapter = -1;
    private Layout pageLayoutSrc;
    private final List<Integer> paraStarts = new ArrayList<>();
    private int curPage = 0;
    private boolean pageAnimating = false;
    private int lastLayerW = 0;
    private int lastLayerH = 0;
    private boolean landLastPage = false;
    private int pageLandPara = -1;
    private final Runnable paginateRunnable = new Runnable() {
        @Override
        public void run() {
            paginate();
        }
    };

    private static Theme themeOf(String name) {
        Theme t = new Theme();
        if ("night".equals(name)) {
            t.bg = 0xFF000000;
            t.surface = 0xFF141414;
            t.text = 0xFFD2D2DA;
            t.muted = 0xFF8A8A96;
            t.accent = 0xFFD9C39A;
            t.line = 0xFF232323;
            t.light = false;
        } else if ("paper".equals(name)) {
            t.bg = 0xFFF6F2E9;
            t.surface = 0xFFFFFFFF;
            t.text = 0xFF2B2A33;
            t.muted = 0xFF8A8578;
            t.accent = 0xFF9A6B2F;
            t.line = 0xFFE2DCCF;
            t.light = true;
        } else if ("sepia".equals(name)) {
            t.bg = 0xFFEFE3CC;
            t.surface = 0xFFF7EEDB;
            t.text = 0xFF4A3B2A;
            t.muted = 0xFF8C7A62;
            t.accent = 0xFF9A6B2F;
            t.line = 0xFFDCCDB3;
            t.light = true;
        } else if ("green".equals(name)) {
            t.bg = 0xFFDCE8D5;
            t.surface = 0xFFEAF2E4;
            t.text = 0xFF253226;
            t.muted = 0xFF6B7D6B;
            t.accent = 0xFF3E6B4A;
            t.line = 0xFFC3D4BC;
            t.light = true;
        } else {
            t.bg = 0xFF0D0F24;
            t.surface = 0xFF171A38;
            t.text = 0xFFE4E1F4;
            t.muted = 0xFF9694BA;
            t.accent = 0xFFF2D6A6;
            t.line = 0xFF262A54;
            t.light = false;
        }
        return t;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        bookId = getIntent() == null ? null : getIntent().getStringExtra("bookId");
        pendingChapter = getIntent() == null ? -1 : getIntent().getIntExtra("chapter", -1);
        pendingSeg = getIntent() == null ? 0 : Math.max(0, getIntent().getIntExtra("seg", 0));
        followMode = getIntent() != null && getIntent().getBooleanExtra("follow", false);
        if (bookId == null || bookId.length() == 0) {
            finish();
            return;
        }
        book = Library.get(this, bookId);
        if (book == null) {
            Ui.toast(this, "这本书已不在书架上");
            finish();
            return;
        }
        theme = themeOf(Prefs.readTheme(this));
        setContentView(buildRoot());
        applyTheme();
        loadContent();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!Ui.ensureTheme(this)) {
            return;
        }
        TimerUi.onResume(this);
        if (followMode) {
            startFollow();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        stopFollow();
        TimerUi.onPause(this);
        if (loaded) {
            saveProgress(curSeg, true);
            SyncClient.schedulePush(this);
        }
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        dismissSheet();
        super.onDestroy();
    }

    private void dismissSheet() {
        if (sheet != null) {
            try {
                sheet.dismiss();
            } catch (Throwable ignored) {
            }
            sheet = null;
        }
    }

    // ------------------------------------------------------------------ follow-narration mode (v0.6.0)

    private void startFollow() {
        if (followRunnable == null) {
            followRunnable = new Runnable() {
                @Override
                public void run() {
                    try {
                        followTick();
                    } catch (Throwable ignored) {
                    }
                    handler.postDelayed(this, 400);
                }
            };
        }
        handler.removeCallbacks(followRunnable);
        handler.postDelayed(followRunnable, 250);
    }

    private void stopFollow() {
        if (followRunnable != null) {
            handler.removeCallbacks(followRunnable);
        }
    }

    /** Map the current playback segment to a paragraph index of the rendered chapter. */
    private int paraForPlayback(ScriptBuilder.ChapterScript sc, int segIdx, int paraCount) {
        if (sc == null || sc.segs == null || sc.segs.isEmpty() || paraCount <= 0) {
            return -1;
        }
        int si = Math.max(0, Math.min(segIdx, sc.segs.size() - 1));
        ScriptBuilder.Seg s = sc.segs.get(si);
        boolean std = ScriptBuilder.MODE_READ.equals(PlaybackService.stateMode) || ScriptBuilder.MODE_ROLE.equals(PlaybackService.stateMode);
        int p;
        if (std && s != null) {
            p = s.para;
        } else {
            p = (int) Math.floor((si + 0.5) * (double) paraCount / sc.segs.size());
        }
        return Math.max(0, Math.min(paraCount - 1, p));
    }

    /**
     * Poll playback state every 400ms. In "live follow" state it keeps the reader on the spoken
     * paragraph (scroll highlight or page turn); after the user browses freely (followSuspended)
     * it only refreshes the status bars / back-to-follow button and never moves the reader.
     */
    private void followTick() {
        if (!loaded || content == null || book == null) {
            return;
        }
        PlaybackService svc = PlaybackService.get();
        boolean active = svc != null && PlaybackService.stateScript != null && bookId.equals(PlaybackService.stateBookId);
        followActive = active;
        if (followMode && followSuspended) {
            if (!active) {
                // playback ended while the user was browsing freely: drop the highlight only
                if (pageMode) {
                    if (followBgSpan != null) {
                        clearFollowPageSpan();
                        refreshPageText();
                    }
                    followPara = -1;
                } else if (followPara != -1) {
                    applyFollowPara(-1, false);
                }
            }
            updateFollowBackBtn();
            updateFollowBarsOnly();
            return;
        }
        if (pageMode) {
            followTickPaged(active);
        } else {
            followTickScroll(active);
        }
        updateFollowBackBtn();
        updateFollowBarsOnly();
    }

    /** Scroll mode: auto chapter switch + paragraph highlight + smooth scroll to the spoken paragraph. */
    private void followTickScroll(boolean active) {
        if (active) {
            boolean reloaded = false;
            int pc = PlaybackService.stateChapter;
            if (pc != chapterIdx && pc >= 0 && pc < content.chapters.size()) {
                saveProgress(curSeg, true);
                chapterIdx = pc;
                curSeg = 0;
                targetSeg = 0;
                renderChapter(true);
                reloaded = true;
            }
            if (!paraViews.isEmpty()) {
                int para = paraForPlayback(PlaybackService.stateScript, PlaybackService.stateSeg, paraViews.size());
                if (para >= 0 && (para != followPara || reloaded)) {
                    applyFollowPara(para, reloaded);
                }
            }
        } else if (followPara != -1) {
            applyFollowPara(-1, false);
        }
    }

    /** Paged mode: auto chapter switch, keep the spoken paragraph highlighted and show its page. */
    private void followTickPaged(boolean active) {
        if (!active) {
            if (followBgSpan != null || followPara != -1) {
                followPara = -1;
                clearFollowPageSpan();
                refreshPageText();
            }
            return;
        }
        int pc = PlaybackService.stateChapter;
        if (pc != chapterIdx && pc >= 0 && pc < content.chapters.size()) {
            saveProgress(curSeg, true);
            chapterIdx = pc;
            curSeg = 0;
            targetSeg = 0;
            followPara = -1;
            // paginate() scheduled by renderChapter will land on the spoken paragraph
            renderChapter(true);
            return;
        }
        if (pages.isEmpty() || pageLayoutSrc == null || paraStarts.isEmpty() || paras.isEmpty() || pagesChapter != chapterIdx) {
            return;
        }
        int targetPara = paraForPlayback(PlaybackService.stateScript, PlaybackService.stateSeg, paras.size());
        if (targetPara < 0) {
            return;
        }
        boolean paraChanged = targetPara != followPara;
        if (paraChanged) {
            followPara = targetPara;
            applyFollowPageSpan(targetPara);
        }
        int targetPage = pageForPara(targetPara);
        if (targetPage < 0 || targetPage >= pages.size()) {
            targetPage = Math.max(0, Math.min(targetPage, pages.size() - 1));
        }
        if (targetPage != curPage) {
            if (pageAnimating) {
                return; // wait for the running page turn to finish, the next tick will catch up
            }
            if (targetPage == curPage + 1) {
                flipTo(targetPage, true);
            } else {
                showPage(targetPage, false);
            }
        } else if (paraChanged && !pageAnimating) {
            refreshPageText();
            updateBars();
        }
    }

    /** Mark that the user is browsing freely; auto-follow stops moving the reader until 回正 is pressed. */
    private void suspendFollow() {
        if (!followMode || followSuspended) {
            return;
        }
        followSuspended = true;
        updateFollowBackBtn();
        updateBars();
    }

    private void updateFollowBackBtn() {
        if (followBackBtn == null) {
            return;
        }
        followBackBtn.setVisibility(followMode && followSuspended ? View.VISIBLE : View.GONE);
    }

    /** 回正: resume live follow and immediately jump to the current spoken position. */
    private void snapToFollowNow() {
        if (!loaded || content == null) {
            return;
        }
        followSuspended = false;
        PlaybackService svc = PlaybackService.get();
        boolean active = svc != null && PlaybackService.stateScript != null && bookId.equals(PlaybackService.stateBookId);
        followActive = active;
        if (active) {
            int pc = PlaybackService.stateChapter;
            if (pc != chapterIdx && pc >= 0 && pc < content.chapters.size()) {
                saveProgress(curSeg, true);
                chapterIdx = pc;
                curSeg = 0;
                targetSeg = 0;
                followPara = -1;
                renderChapter(true);
            }
            if (pageMode) {
                if (pages.isEmpty() || pageLayoutSrc == null || paraStarts.isEmpty() || paras.isEmpty() || pagesChapter != chapterIdx) {
                    // fresh chapter / not paginated yet: paginate() lands on the spoken paragraph
                    schedulePaginate();
                } else {
                    int targetPara = paraForPlayback(PlaybackService.stateScript, PlaybackService.stateSeg, paras.size());
                    if (targetPara >= 0) {
                        followPara = targetPara;
                        applyFollowPageSpan(targetPara);
                        int targetPage = Math.max(0, Math.min(pageForPara(targetPara), pages.size() - 1));
                        showPage(targetPage, false);
                    }
                }
            } else if (!paraViews.isEmpty()) {
                // also covers the just re-rendered chapter: scroll to the spoken paragraph now
                int targetPara = paraForPlayback(PlaybackService.stateScript, PlaybackService.stateSeg, paraViews.size());
                if (targetPara >= 0) {
                    applyFollowPara(targetPara, true);
                }
            }
        } else {
            followPara = -1;
            if (pageMode) {
                clearFollowPageSpan();
                refreshPageText();
            } else {
                for (int i = 0; i < paraViews.size(); i++) {
                    paraViews.get(i).setBackgroundColor(0x00000000);
                    if (i < paras.size() && paraViews.get(i).getText() instanceof android.text.Spanned) {
                        paraViews.get(i).setText(paras.get(i));
                    }
                }
            }
        }
        updateFollowBackBtn();
        updateBars();
    }

    // ---- paged follow highlight helpers

    private void clearFollowPageSpan() {
        if (followBgSpan != null && pageFull != null) {
            try {
                pageFull.removeSpan(followBgSpan);
            } catch (Throwable ignored) {
            }
        }
        followBgSpan = null;
    }

    /** Put a translucent accent background behind paragraph `para` inside pageFull. */
    private void applyFollowPageSpan(int para) {
        if (pageFull == null) {
            followBgSpan = null;
            return;
        }
        clearFollowPageSpan();
        if (para < 0 || para >= paraStarts.size() || pageFull.length() == 0) {
            return;
        }
        int len = pageFull.length();
        int start = Math.max(0, Math.min(paraStarts.get(para), len));
        int end = para + 1 < paraStarts.size() ? Math.min(paraStarts.get(para + 1) - 1, len) : len;
        while (end > start && pageFull.charAt(end - 1) == '\n') {
            end--;
        }
        if (end <= start) {
            return;
        }
        int hl = (theme.accent & 0x00FFFFFF) | 0x30000000;
        BackgroundColorSpan span = new BackgroundColorSpan(hl);
        pageFull.setSpan(span, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        followBgSpan = span;
    }

    /** Re-slice the current page so pageFront/pageBack pick up the latest highlight span. */
    private void refreshPageText() {
        if (pageFront == null || pageBack == null || pageAnimating || pages.isEmpty()) {
            return;
        }
        if (curPage < 0 || curPage >= pages.size()) {
            return;
        }
        CharSequence t = pageSlice(curPage);
        pageFront.setText(t);
        pageBack.setText(t);
    }

    private void updateFollowBarsOnly() {
        if (followMode) {
            updateBars();
        }
    }

    /**
     * Locate the substring of the current playback segment (the sentence actually being read) inside
     * the paragraph text. Returns null when it cannot be matched (e.g. AI-retold 说书/哄睡 text).
     */
    private int[] currentSentenceRange(String base) {
        if (base == null || base.length() == 0) {
            return null;
        }
        ScriptBuilder.ChapterScript sc = PlaybackService.stateScript;
        if (sc == null || sc.segs == null || sc.segs.isEmpty()) {
            return null;
        }
        int si = Math.max(0, Math.min(PlaybackService.stateSeg, sc.segs.size() - 1));
        ScriptBuilder.Seg seg = sc.segs.get(si);
        String t = seg == null || seg.text == null ? "" : seg.text.trim();
        if (t.length() == 0) {
            return null;
        }
        int idx = base.indexOf(t);
        if (idx >= 0) {
            return new int[]{idx, idx + t.length()};
        }
        // tolerate quote / punctuation differences: match a distinctive core fragment
        String core = t.replaceAll("[\\s“”\"‘’「」『』]", "");
        if (core.length() >= 6) {
            String head = core.substring(0, Math.min(14, core.length()));
            int h = base.replaceAll("[\\s“”\"‘’「」『』]", "").indexOf(head);
            if (h >= 0) {
                // map back roughly: highlight whole paragraph slice starting at first non-space near h
                int start = 0;
                int seen = 0;
                for (int i = 0; i < base.length(); i++) {
                    if (" \t“”\"‘’「」『』".indexOf(base.charAt(i)) < 0) {
                        if (seen == h) {
                            start = i;
                            break;
                        }
                        seen++;
                    }
                }
                return new int[]{start, base.length()};
            }
        }
        return null;
    }

    private void applyFollowPara(int para, boolean force) {
        if (para == followPara && !force) {
            return;
        }
        // v1.2 精准高亮：恢复上一段纯文本，再只给当前正在朗读的那一句加背景，避免整段泛亮。
        for (int i = 0; i < paraViews.size(); i++) {
            TextView pv = paraViews.get(i);
            pv.setBackgroundColor(0x00000000);
            if (i < paras.size() && pv.getText() instanceof android.text.Spanned) {
                pv.setText(paras.get(i));
            }
        }
        followPara = para;
        if (para >= 0 && para < paraViews.size()) {
            int hl = (theme.accent & 0x00FFFFFF) | 0x30000000;
            TextView curTv = paraViews.get(para);
            String base = para < paras.size() ? paras.get(para) : curTv.getText().toString();
            int[] range = currentSentenceRange(base);
            if (range != null) {
                android.text.SpannableString ss = new android.text.SpannableString(base);
                ss.setSpan(new BackgroundColorSpan(hl), range[0], range[1], Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                curTv.setText(ss);
            } else {
                curTv.setBackground(Ui.bg(hl, 10, this));
            }
            final int target = para;
            scrollView.post(new Runnable() {
                @Override
                public void run() {
                    if (target >= 0 && target < paraViews.size()) {
                        int y = paraViews.get(target).getTop() - Ui.dp(ReaderActivity.this, 72);
                        scrollView.smoothScrollTo(0, Math.max(0, y));
                    }
                }
            });
        }
    }

    private void followTogglePlay() {
        boolean active = PlaybackService.get() != null && PlaybackService.stateScript != null && bookId.equals(PlaybackService.stateBookId);
        if (active) {
            PlaybackService.get().togglePause();
        } else {
            PlaybackService.play(this, bookId, chapterIdx, Prefs.lastPlayMode(this), 0);
        }
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    followTick();
                } catch (Throwable ignored) {
                }
            }
        }, 500);
    }

    private void openPlayerTab() {
        saveProgress(curSeg, true);
        Intent i = new Intent(this, MainActivity.class);
        i.putExtra("tab", "player");
        i.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        startActivity(i);
    }

    // ------------------------------------------------------------------ root layout

    private View buildRoot() {
        root = Ui.col(this);
        root.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout top = Ui.row(this);
        top.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 8));

        backBtn = UiKit.circle(this, "back", 40, theme.surface, theme.text, 24);
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        top.addView(backBtn);

        LinearLayout titles = Ui.col(this);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = Ui.dp(this, 12);
        titles.setLayoutParams(tlp);
        topTitle = Ui.tv(this, book.title == null ? "未命名" : book.title, 16, theme.text, true);
        topTitle.setSingleLine(true);
        topTitle.setEllipsize(TextUtils.TruncateAt.END);
        titles.addView(topTitle);
        topSub = Ui.tv(this, "纯阅读", 11, theme.accent, false);
        topSub.setPadding(0, Ui.dp(this, 2), 0, 0);
        topSub.setSingleLine(true);
        titles.addView(topSub);
        top.addView(titles);

        String[] labels = {"听", "书签", "Aa", "目录"};
        for (int i = 0; i < labels.length; i++) {
            final int which = i;
            TextView b = new TextView(this);
            b.setText(labels[i]);
            b.setTextSize(13);
            b.setTypeface(Ui.SANS_BOLD);
            b.setGravity(Gravity.CENTER);
            b.setPadding(Ui.dp(this, 13), Ui.dp(this, 9), Ui.dp(this, 13), Ui.dp(this, 9));
            b.setBackground(Ui.bgStroke(theme.surface, 999, theme.line, 1, this));
            b.setTextColor(theme.text);
            b.setClickable(true);
            b.setFocusable(true);
            LinearLayout.LayoutParams lp = Ui.lpWrap();
            lp.leftMargin = Ui.dp(this, 8);
            b.setLayoutParams(lp);
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (which == 0) {
                        if (followMode) {
                            openPlayerTab();
                        } else {
                            listenFromHere();
                        }
                    } else if (which == 1) {
                        addBookmarkAtCurrent();
                    } else if (which == 2) {
                        showTypeSheet();
                    } else {
                        showTocSheet();
                    }
                }
            });
            topBtns.add(b);
            top.addView(b);
        }
        root.addView(top);

        scrollView = new ScrollView(this);
        scrollView.setVerticalScrollBarEnabled(false);
        scrollView.setFillViewport(true);
        scrollView.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        contentCol = Ui.col(this);
        scrollView.addView(contentCol, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        scrollView.setOnScrollChangeListener(new View.OnScrollChangeListener() {
            @Override
            public void onScrollChange(View v, int scrollX, int scrollY, int oldScrollX, int oldScrollY) {
                if (!loaded || paraViews.isEmpty()) {
                    return;
                }
                int limit = scrollY + Ui.dp(ReaderActivity.this, 64);
                int found = curSeg;
                for (int i = 0; i < paraViews.size(); i++) {
                    if (paraViews.get(i).getTop() <= limit) {
                        found = i;
                    } else {
                        break;
                    }
                }
                if (found != curSeg) {
                    curSeg = found;
                }
                scheduleSave();
            }
        });
        // v0.8.0: touching the scroll view is a manual navigation -> enter free-reading (suspend auto follow)
        scrollView.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN && followMode && followActive && !pageMode) {
                    suspendFollow();
                }
                return false;
            }
        });
        stage = new FrameLayout(this);
        stage.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        scrollView.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        stage.addView(scrollView);

        pageLayer = new FrameLayout(this);
        pageLayer.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        pageLayer.setPadding(Ui.dp(this, 10), Ui.dp(this, 6), Ui.dp(this, 10), Ui.dp(this, 8));
        pageLayer.setVisibility(View.GONE);
        pageBack = new TextView(this);
        pageBack.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        pageFront = new TextView(this);
        pageFront.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        pageLayer.addView(pageBack);
        pageLayer.addView(pageFront);
        final GestureDetector pageGesture = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float velocityX, float velocityY) {
                if (e1 == null || e2 == null) {
                    return false;
                }
                float dx = e2.getX() - e1.getX();
                float dy = e2.getY() - e1.getY();
                if (Math.abs(dx) > Ui.dp(ReaderActivity.this, 44) && Math.abs(dx) > Math.abs(dy) * 1.2f) {
                    if (dx < 0) {
                        pageNext(true);
                    } else {
                        pagePrev(true);
                    }
                    return true;
                }
                return false;
            }

            @Override
            public boolean onSingleTapUp(MotionEvent e) {
                float w = pageLayer.getWidth();
                if (w <= 0) {
                    return false;
                }
                if (e.getX() > w * 0.68f) {
                    pageNext(true);
                    return true;
                }
                if (e.getX() < w * 0.32f) {
                    pagePrev(true);
                    return true;
                }
                return false;
            }
        });
        pageLayer.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                return pageGesture.onTouchEvent(event);
            }
        });
        stage.addView(pageLayer);
        // floating "回正" button: visible only while following but the user browsed away
        followBackBtn = new TextView(this);
        followBackBtn.setText("↺ 回正 · 回到朗读位置");
        followBackBtn.setTextSize(13);
        followBackBtn.setTypeface(Ui.SANS_BOLD);
        followBackBtn.setGravity(Gravity.CENTER);
        followBackBtn.setPadding(Ui.dp(this, 14), Ui.dp(this, 9), Ui.dp(this, 14), Ui.dp(this, 9));
        followBackBtn.setBackground(Ui.bg(Ui.ACCENT, 999, this));
        followBackBtn.setTextColor(Ui.ON_ACCENT);
        followBackBtn.setElevation(Ui.dp(this, 6));
        followBackBtn.setClickable(true);
        followBackBtn.setFocusable(true);
        followBackBtn.setVisibility(View.GONE);
        followBackBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                snapToFollowNow();
            }
        });
        FrameLayout.LayoutParams fbp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
        fbp.rightMargin = Ui.dp(this, 14);
        fbp.bottomMargin = Ui.dp(this, 14);
        stage.addView(followBackBtn, fbp);
        stage.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int left, int top, int right, int bottom, int oldLeft, int oldTop, int oldRight, int oldBottom) {
                int w = right - left;
                int h = bottom - top;
                if (pageMode && w > 0 && h > 0 && (w != lastLayerW || h != lastLayerH)) {
                    lastLayerW = w;
                    lastLayerH = h;
                    schedulePaginate();
                }
            }
        });
        root.addView(stage);

        bottomBar = Ui.row(this);
        bottomBar.setPadding(Ui.dp(this, 18), Ui.dp(this, 8), Ui.dp(this, 18), Ui.dp(this, 10));
        bottomPrev = makeBarBtn(followMode ? "播放控制台" : "上一章");
        bottomPrev.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (followMode) {
                    openPlayerTab();
                } else if (pageMode) {
                    pagePrev(true);
                } else {
                    goChapter(chapterIdx - 1);
                }
            }
        });
        bottomBar.addView(bottomPrev);
        bottomInfo = Ui.tv(this, "", 12, theme.muted, false);
        bottomInfo.setGravity(Gravity.CENTER);
        bottomInfo.setSingleLine(true);
        bottomBar.addView(bottomInfo, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bottomNext = makeBarBtn(followMode ? "继续" : "下一章");
        bottomNext.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (followMode) {
                    followTogglePlay();
                } else if (pageMode) {
                    pageNext(true);
                } else {
                    goChapter(chapterIdx + 1);
                }
            }
        });
        bottomBar.addView(bottomNext);
        root.addView(bottomBar);

        // loading placeholder
        contentCol.removeAllViews();
        contentCol.setPadding(Ui.dp(this, 24), Ui.dp(this, 24), Ui.dp(this, 24), Ui.dp(this, 40));
        TextView loading = Ui.tv(this, "正在翻开书页…", 14, theme.muted, false);
        loading.setGravity(Gravity.CENTER);
        loading.setPadding(0, Ui.dp(this, 80), 0, 0);
        contentCol.addView(loading, Ui.lpMatchWrap());
        return root;
    }

    private TextView makeBarBtn(String text) {
        TextView b = new TextView(this);
        b.setText(text);
        b.setTextSize(13);
        b.setTypeface(Ui.SANS_BOLD);
        b.setGravity(Gravity.CENTER);
        b.setPadding(Ui.dp(this, 16), Ui.dp(this, 9), Ui.dp(this, 16), Ui.dp(this, 9));
        b.setBackground(Ui.bgStroke(theme.surface, 999, theme.line, 1, this));
        b.setTextColor(theme.text);
        b.setClickable(true);
        b.setFocusable(true);
        return b;
    }

    // ------------------------------------------------------------------ content

    private void loadContent() {
        final Context app = getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final BookParser.BookContent bc = Library.parseBook(app, book);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing()) {
                                return;
                            }
                            if (bc == null || bc.chapters == null || bc.chapters.isEmpty()) {
                                Ui.toast(ReaderActivity.this, "这本书没有可阅读的章节");
                                finish();
                                return;
                            }
                            content = bc;
                            int ch;
                            int seg;
                            if (pendingChapter >= 0) {
                                ch = pendingChapter;
                                seg = pendingSeg;
                            } else {
                                ch = book.readChapter;
                                seg = book.readSeg;
                                if (ch == 0 && seg == 0 && book.lastChapter > 0) {
                                    ch = book.lastChapter;
                                    seg = book.lastSeg;
                                }
                            }
                            chapterIdx = Math.max(0, Math.min(ch, content.chapters.size() - 1));
                            targetSeg = Math.max(0, seg);
                            loaded = true;
                            renderChapter(false);
                        }
                    });
                } catch (final Throwable t) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            String msg = t.getMessage() == null ? t.toString() : t.getMessage();
                            Ui.toast(ReaderActivity.this, "打开失败：" + msg);
                            finish();
                        }
                    });
                }
            }
        }, "nomi-reader-load").start();
    }

    private void renderChapter(boolean keepPosition) {
        if (content == null || chapterIdx < 0 || chapterIdx >= content.chapters.size()) {
            return;
        }
        BookParser.Chapter ch = content.chapters.get(chapterIdx);
        contentCol.removeAllViews();
        paraViews.clear();
        paras.clear();
        followPara = -1;
        int m = Ui.dp(this, Prefs.readMargin(this));
        contentCol.setPadding(m, Ui.dp(this, 6), m, Ui.dp(this, 40));

        String ctitle = ch.title == null ? "" : ch.title.trim();
        if (ctitle.length() == 0) {
            ctitle = "第 " + (chapterIdx + 1) + " 章";
        }
        chapterTitleView = Ui.serif(this, ctitle, 25, theme.text, true);
        chapterTitleView.setLineSpacing(Ui.dp(this, 3), 1.25f);
        contentCol.addView(chapterTitleView, Ui.lpMatchWrap());

        String[] rawParas = ch.text == null ? new String[0] : ch.text.split("\n+");
        int charCount = 0;
        List<String> clean = new ArrayList<>();
        for (String p : rawParas) {
            String t = p == null ? "" : p.trim();
            if (t.length() > 0) {
                clean.add(t);
                charCount += t.length();
            }
        }
        chapterMetaView = Ui.tv(this, "第 " + (chapterIdx + 1) + " / " + content.chapters.size() + " 章  ·  " + charCount + " 字", 12, theme.muted, false);
        LinearLayout.LayoutParams mlp = Ui.lpMatchWrap();
        mlp.topMargin = Ui.dp(this, 8);
        contentCol.addView(chapterMetaView, mlp);

        headerLine = new View(this);
        headerLine.setBackgroundColor(theme.line);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(this, 0.6f)));
        hlp.topMargin = Ui.dp(this, 16);
        hlp.bottomMargin = Ui.dp(this, 18);
        contentCol.addView(headerLine, hlp);

        int fs = Ui.dp(this, Prefs.readParaSpacing(this));
        for (int i = 0; i < clean.size(); i++) {
            final int idx = i;
            paras.add(clean.get(i));
            TextView tv = makeParagraph(clean.get(i));
            tv.setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View v) {
                    showParaMenu(idx);
                    return true;
                }
            });
            LinearLayout.LayoutParams plp = Ui.lpMatchWrap();
            plp.bottomMargin = fs;
            contentCol.addView(tv, plp);
            paraViews.add(tv);
        }

        LinearLayout footer = Ui.col(this);
        footer.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams flp = Ui.lpMatchWrap();
        flp.topMargin = Ui.dp(this, 26);
        TextView fin = new TextView(this);
        boolean hasNext = chapterIdx + 1 < content.chapters.size();
        fin.setText(hasNext ? "下一章" : "已读完本章");
        fin.setTextSize(14);
        fin.setTypeface(Ui.SANS_BOLD);
        fin.setGravity(Gravity.CENTER);
        fin.setPadding(Ui.dp(this, 26), Ui.dp(this, 11), Ui.dp(this, 26), Ui.dp(this, 11));
        fin.setBackground(Ui.bgStroke(theme.surface, 999, theme.line, 1, this));
        fin.setTextColor(hasNext ? theme.accent : theme.muted);
        if (hasNext) {
            fin.setClickable(true);
            fin.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    goChapter(chapterIdx + 1);
                }
            });
        }
        footer.addView(fin);
        contentCol.addView(footer, flp);

        curSeg = Math.max(0, Math.min(targetSeg, Math.max(0, paraViews.size() - 1)));
        targetSeg = 0;
        updateBars();
        if (followMode) {
            topSub.setText(followSuspended ? "自由阅读中 · " + ctitle : (followActive ? "跟随朗读中 · " : "跟随朗读（未播放） · ") + ctitle);
        } else {
            topSub.setText("纯阅读 · " + ctitle);
        }

        pageMode = usePageMode();
        if (pageMode) {
            scrollView.setVisibility(View.GONE);
            pageLayer.setVisibility(View.VISIBLE);
            pagesChapter = -1; // pages still belong to the previous chapter until paginate() runs
            stylePageViews();
            schedulePaginate();
        } else {
            if (pageLayer != null) {
                pageLayer.setVisibility(View.GONE);
            }
            scrollView.setVisibility(View.VISIBLE);
            final int scrollToSeg = curSeg;
            scrollView.post(new Runnable() {
                @Override
                public void run() {
                    if (scrollToSeg > 0 && scrollToSeg < paraViews.size()) {
                        int y = paraViews.get(scrollToSeg).getTop() - Ui.dp(ReaderActivity.this, 16);
                        scrollView.scrollTo(0, Math.max(0, y));
                    } else {
                        scrollView.scrollTo(0, 0);
                    }
                }
            });
        }
        saveProgress(curSeg, true);
        if (!keepPosition) {
            SyncClient.schedulePush(this);
        }
    }

    private TextView makeParagraph(String text) {
        TextView tv = new TextView(this);
        tv.setText((Prefs.readIndent(this) ? "\u3000\u3000" : "") + text);
        tv.setTextSize(Prefs.fontSize(this));
        tv.setTextColor(theme.text);
        tv.setTypeface(readerTypeface());
        tv.setLineSpacing(0f, Prefs.readLineSpacing(this));
        tv.setLetterSpacing(0.02f);
        tv.setBackgroundColor(0x00000000);
        tv.setTextIsSelectable(false);
        // v0.8.0: paragraph views are long-clickable, so they consume ACTION_DOWN and the ScrollView's own
        // OnTouchListener would never see manual scrolls. Catch the touch here to enter free-reading mode.
        tv.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN && followMode && followActive && !pageMode) {
                    suspendFollow();
                }
                return false;
            }
        });
        return tv;
    }

    private Typeface readerTypeface() {
        return "sans".equals(Prefs.readFont(this)) ? Ui.SANS : Ui.SERIF;
    }

    private void applyTypography() {
        String indent = Prefs.readIndent(this) ? "\u3000\u3000" : "";
        Typeface tf = readerTypeface();
        float fs = Prefs.fontSize(this);
        float ls = Prefs.readLineSpacing(this);
        int paraGap = Ui.dp(this, Prefs.readParaSpacing(this));
        for (int i = 0; i < paraViews.size() && i < paras.size(); i++) {
            TextView tv = paraViews.get(i);
            tv.setText(indent + paras.get(i));
            tv.setTextSize(fs);
            tv.setTypeface(tf);
            tv.setLineSpacing(0f, ls);
            tv.setTextColor(theme.text);
            LinearLayout.LayoutParams plp = (LinearLayout.LayoutParams) tv.getLayoutParams();
            plp.bottomMargin = paraGap;
            tv.setLayoutParams(plp);
        }
        if (pageMode) {
            pagesChapter = -1; // typography changed: old pagination is stale until paginate() rebuilds it
            stylePageViews();
            schedulePaginate();
        }
    }

    private void applyTheme() {
        theme = themeOf(Prefs.readTheme(this));
        if (root != null) {
            root.setBackgroundColor(theme.bg);
        }
        try {
            getWindow().setStatusBarColor(theme.bg);
            getWindow().setNavigationBarColor(theme.bg);
            int flags = getWindow().getDecorView().getSystemUiVisibility();
            if (theme.light) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if (Build.VERSION.SDK_INT >= 26) {
                    flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                }
            } else {
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if (Build.VERSION.SDK_INT >= 26) {
                    flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                }
            }
            getWindow().getDecorView().setSystemUiVisibility(flags);
        } catch (Throwable ignored) {
        }
        if (backBtn != null) {
            backBtn.setTextColor(theme.text);
            backBtn.setBackground(Ui.bgStroke(theme.surface, 999, theme.line, 1, this));
        }
        if (topTitle != null) {
            topTitle.setTextColor(theme.text);
        }
        if (topSub != null) {
            topSub.setTextColor(theme.accent);
        }
        for (TextView b : topBtns) {
            b.setTextColor(theme.text);
            b.setBackground(Ui.bgStroke(theme.surface, 999, theme.line, 1, this));
        }
        if (bottomBar != null) {
            bottomBar.setBackgroundColor(theme.bg);
        }
        styleBarBtn(bottomPrev);
        styleBarBtn(bottomNext);
        if (bottomInfo != null) {
            bottomInfo.setTextColor(theme.muted);
        }
        if (chapterTitleView != null) {
            chapterTitleView.setTextColor(theme.text);
        }
        if (chapterMetaView != null) {
            chapterMetaView.setTextColor(theme.muted);
        }
        if (headerLine != null) {
            headerLine.setBackgroundColor(theme.line);
        }
        if (loaded) {
            contentCol.setPadding(Ui.dp(this, Prefs.readMargin(this)), Ui.dp(this, 6), Ui.dp(this, Prefs.readMargin(this)), Ui.dp(this, 40));
            applyTypography();
            rebuildFooterColors();
            if (followMode && !pageMode && followPara >= 0 && !followSuspended) {
                int keep = followPara;
                followPara = -1;
                applyFollowPara(keep, false);
            }
            if (pageMode) {
                stylePageViews();
                schedulePaginate();
            }
        }
    }

    private void styleBarBtn(TextView b) {
        if (b != null) {
            b.setTextColor(theme.text);
            b.setBackground(Ui.bgStroke(theme.surface, 999, theme.line, 1, this));
        }
    }

    private void rebuildFooterColors() {
        // footer colors are refreshed on next render; nothing heavy needed here
    }

    private void updateBars() {
        if (content == null) {
            return;
        }
        int total = content.chapters.size();
        String title = content.chapters.get(chapterIdx).title == null ? "" : content.chapters.get(chapterIdx).title.trim();
        if (followMode) {
            boolean playingNow = followActive && PlaybackService.statePlaying && !PlaybackService.statePaused;
            bottomPrev.setText("播放控制台");
            bottomPrev.setAlpha(1f);
            bottomPrev.setEnabled(true);
            bottomPrev.setTextColor(theme.text);
            bottomNext.setText(followActive ? (playingNow ? "暂停" : "继续") : "继续听");
            bottomNext.setAlpha(1f);
            bottomNext.setEnabled(true);
            bottomNext.setTextColor(theme.text);
            if (pageMode) {
                int pcount = Math.max(1, pages.size());
                int shown = Math.min(curPage + 1, pcount);
                bottomInfo.setText((followSuspended ? "自由阅读" : "跟随朗读中") + " · 第 " + shown + " / " + pcount + " 页 · 第 " + (chapterIdx + 1) + " / " + total + " 章");
            } else {
                bottomInfo.setText((followSuspended ? "自由阅读中" : "跟随朗读中") + " · 第 " + (chapterIdx + 1) + " / " + total + " 章 · 第 " + (curSeg + 1) + "/" + Math.max(1, paraViews.size()) + " 段");
            }
            if (topSub != null) {
                topSub.setText(followSuspended ? "自由阅读中 · " + (title.length() > 0 ? title : "") : (followActive ? "跟随朗读中 · " : "跟随朗读（未播放） · ") + (title.length() > 0 ? title : ""));
            }
            updateFollowBackBtn();
            return;
        }
        if (pageMode) {
            int pcount = Math.max(1, pages.size());
            int shown = Math.min(curPage + 1, pcount);
            bottomInfo.setText("第 " + shown + " / " + pcount + " 页  ·  第 " + (chapterIdx + 1) + " / " + total + " 章  ·  " + Math.round(shown * 100f / pcount) + "%");
            bottomPrev.setText("上一章");
            bottomNext.setText("下一章");
            boolean canPrev = curPage > 0 || chapterIdx > 0;
            boolean canNext = curPage < pages.size() - 1 || chapterIdx < total - 1;
            bottomPrev.setAlpha(canPrev ? 1f : 0.35f);
            bottomPrev.setEnabled(canPrev);
            bottomPrev.setTextColor(canPrev ? theme.text : theme.muted);
            bottomNext.setAlpha(canNext ? 1f : 0.35f);
            bottomNext.setEnabled(canNext);
            bottomNext.setTextColor(canNext ? theme.text : theme.muted);
            if (topSub != null) {
                topSub.setText("翻页阅读 · " + (title.length() > 0 ? title : "") + " · 左右滑动或点两侧翻页");
            }
            return;
        }
        bottomInfo.setText("第 " + (chapterIdx + 1) + " / " + total + " 章  ·  " + (title.length() > 0 ? title : "") + "  ·  " + (curSeg + 1) + "/" + Math.max(1, paraViews.size()) + " 段");
        if (chapterIdx <= 0) {
            bottomPrev.setTextColor(theme.muted);
            bottomPrev.setAlpha(0.35f);
            bottomPrev.setEnabled(false);
        } else {
            bottomPrev.setAlpha(1f);
            bottomPrev.setEnabled(true);
            bottomPrev.setTextColor(theme.text);
        }
        if (chapterIdx >= total - 1) {
            bottomNext.setAlpha(0.35f);
            bottomNext.setEnabled(false);
        } else {
            bottomNext.setAlpha(1f);
            bottomNext.setEnabled(true);
        }
    }

    private void goChapter(int idx) {
        if (content == null || idx < 0 || idx >= content.chapters.size() || idx == chapterIdx) {
            return;
        }
        // manual chapter navigation while following -> free reading; followTick never calls goChapter()
        if (followMode) {
            suspendFollow();
        }
        saveProgress(curSeg, true);
        chapterIdx = idx;
        curSeg = 0;
        renderChapter(false);
        SyncClient.schedulePush(this);
    }

    private void scheduleSave() {
        if (saveRunnable != null) {
            handler.removeCallbacks(saveRunnable);
        }
        saveRunnable = new Runnable() {
            @Override
            public void run() {
                saveProgress(curSeg, true);
                updateBars();
            }
        };
        handler.postDelayed(saveRunnable, 700);
    }

    private void saveProgress(int seg, boolean record) {
        if (content == null || book == null) {
            return;
        }
        String ctitle = content.chapters.get(chapterIdx).title == null ? "" : content.chapters.get(chapterIdx).title;
        Library.updateReadProgress(getApplicationContext(), bookId, chapterIdx, Math.max(0, seg));
        if (record) {
            History.record(getApplicationContext(), bookId, book.title, chapterIdx, Math.max(0, seg), ctitle, "read");
        }
    }

    private void listenFromHere() {
        saveProgress(curSeg, true);
        PlaybackService.play(this, bookId, chapterIdx, Prefs.lastPlayMode(this), 0);
        Intent i = new Intent(this, MainActivity.class);
        i.putExtra("tab", "player");
        i.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        startActivity(i);
        finish();
    }

    // ------------------------------------------------------------------ paginated reading + simulated page turn (v0.7.0)

    private boolean usePageMode() {
        return Prefs.readPaged(this);
    }

    private static class ParaGapSpan implements LineHeightSpan {
        private final int extra;

        ParaGapSpan(int extra) {
            this.extra = extra;
        }

        @Override
        public void chooseHeight(CharSequence text, int start, int end, int spanstartV, int lineHeight, Paint.FontMetricsInt fm) {
            fm.descent += extra;
        }
    }

    /** Card color of a paper page: slightly lifted from the reading background. */
    private int pagePaperColor() {
        if (theme.light) {
            return theme.surface;
        }
        int r = Math.min(255, ((theme.bg >> 16) & 0xFF) + 7);
        int g = Math.min(255, ((theme.bg >> 8) & 0xFF) + 8);
        int b = Math.min(255, (theme.bg & 0xFF) + 16);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private GradientDrawable pageBg() {
        return Ui.bgStroke(pagePaperColor(), 14, theme.line, 1, this);
    }

    private void styleOnePage(TextView tv) {
        tv.setTextSize(Prefs.fontSize(this));
        tv.setTextColor(theme.text);
        tv.setTypeface(readerTypeface());
        tv.setLetterSpacing(0.02f);
        tv.setLineSpacing(0f, Prefs.readLineSpacing(this));
        tv.setIncludeFontPadding(false);
        tv.setGravity(Gravity.TOP | Gravity.START);
        tv.setPadding(Ui.dp(this, Prefs.readMargin(this)), Ui.dp(this, 18), Ui.dp(this, Prefs.readMargin(this)), Ui.dp(this, 18));
        tv.setBackground(pageBg());
        tv.setTextIsSelectable(false);
        tv.setClickable(false);
    }

    private void stylePageViews() {
        if (pageFront == null) {
            return;
        }
        if (pageLayer != null) {
            pageLayer.setBackgroundColor(theme.bg);
        }
        styleOnePage(pageFront);
        styleOnePage(pageBack);
    }

    private void styleBarBtnDummy() {
    }

    private void schedulePaginate() {
        if (pageLayer == null) {
            return;
        }
        handler.removeCallbacks(paginateRunnable);
        handler.postDelayed(paginateRunnable, 40);
    }

    private void paginate() {
        if (pageLayer == null || content == null || !pageMode || isFinishing()) {
            return;
        }
        int layerW = pageLayer.getWidth();
        int layerH = pageLayer.getHeight();
        if (layerW <= 0 || layerH <= 0 || paras.isEmpty()) {
            return;
        }
        int padH = Ui.dp(this, Prefs.readMargin(this)) * 2 + pageLayer.getPaddingLeft() + pageLayer.getPaddingRight();
        int padV = Ui.dp(this, 18) * 2 + pageLayer.getPaddingTop() + pageLayer.getPaddingBottom() + Ui.dp(this, 10);
        int textW = layerW - padH;
        int textH = layerH - padV;
        if (textW <= 40 || textH <= 40) {
            return;
        }
        SpannableStringBuilder full = new SpannableStringBuilder();
        paraStarts.clear();
        String indent = Prefs.readIndent(this) ? "\u3000\u3000" : "";
        int gap = Ui.dp(this, Prefs.readParaSpacing(this));
        for (int i = 0; i < paras.size(); i++) {
            paraStarts.add(full.length());
            full.append(indent).append(paras.get(i));
            if (i < paras.size() - 1) {
                full.append("\n");
                if (gap > 0) {
                    full.setSpan(new ParaGapSpan(gap), full.length() - 1, full.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }
        }
        // Measure with an off-screen TextView styled EXACTLY like the visible page, so line breaks and
        // line heights are guaranteed to match what pageFront/pageBack will render.
        TextView measure = new TextView(this);
        styleOnePage(measure);
        measure.setPadding(0, 0, 0, 0);
        measure.setBackground(null);
        measure.setText(full, TextView.BufferType.SPANNABLE);
        measure.measure(View.MeasureSpec.makeMeasureSpec(textW, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        Layout lay = measure.getLayout();
        pages.clear();
        if (lay == null || lay.getLineCount() <= 0) {
            curPage = 0;
            pageLayoutSrc = null;
            pageFull = full;
            pagesChapter = chapterIdx;
            followBgSpan = null;
            pageFront.setText("");
            pageBack.setText("");
            return;
        }
        int lineCount = lay.getLineCount();
        int sLine = 0;
        while (sLine < lineCount) {
            int top = lay.getLineTop(sLine);
            int eLine = sLine;
            while (eLine < lineCount && lay.getLineBottom(eLine) - top <= textH) {
                eLine++;
            }
            if (eLine == sLine) {
                eLine = sLine + 1;
            }
            pages.add(new int[]{sLine, eLine});
            sLine = eLine;
        }
        pageLayoutSrc = lay;
        pageFull = full;
        pagesChapter = chapterIdx;
        followBgSpan = null; // new builder: old highlight span is gone with the old pageFull

        boolean followingNow = followMode && !followSuspended && followActive
                && PlaybackService.stateChapter == chapterIdx && !paras.isEmpty();
        int target;
        if (followingNow) {
            int fp = paraForPlayback(PlaybackService.stateScript, PlaybackService.stateSeg, paras.size());
            if (fp < 0) {
                fp = followPara >= 0 ? followPara : curSeg;
            }
            fp = Math.max(0, Math.min(fp, paras.size() - 1));
            followPara = fp;
            applyFollowPageSpan(fp);
            target = pageForPara(fp);
            landLastPage = false;
            pageLandPara = -1;
        } else if (landLastPage) {
            target = pages.size() - 1;
            landLastPage = false;
            pageLandPara = -1;
        } else {
            int para = pageLandPara >= 0 ? pageLandPara : curSeg;
            target = pageForPara(para);
            landLastPage = false;
            pageLandPara = -1;
        }
        curPage = Math.max(0, Math.min(target, pages.size() - 1));
        pageAnimating = false;
        pageFront.animate().cancel();
        pageBack.animate().cancel();
        pageFront.setRotationY(0f);
        pageFront.setAlpha(1f);
        pageBack.setRotationY(0f);
        pageFront.setText(pageSlice(curPage));
        pageBack.setText(pageSlice(curPage));
        syncParaFromPage();
        if (followingNow && followPara >= 0 && followPara < paras.size()) {
            curSeg = followPara;
            saveProgress(curSeg, false);
        }
        updateBars();
    }

    private int pageForPara(int para) {
        if (pages.isEmpty() || pageLayoutSrc == null || paraStarts.isEmpty()) {
            return 0;
        }
        int p = Math.max(0, Math.min(para, paraStarts.size() - 1));
        int off = Math.max(0, Math.min(paraStarts.get(p), Math.max(0, pageFull.length() - 1)));
        int line = pageLayoutSrc.getLineForOffset(off);
        // pages are contiguous line ranges [sLine, eLine): return the page that really holds this line
        for (int i = 0; i < pages.size(); i++) {
            int[] pg = pages.get(i);
            if (line >= pg[0] && line < pg[1]) {
                return i;
            }
        }
        int per = Math.max(1, pages.get(0)[1] - pages.get(0)[0]);
        return Math.max(0, Math.min(pages.size() - 1, line / per));
    }

    private CharSequence pageSlice(int page) {
        if (page < 0 || page >= pages.size() || pageLayoutSrc == null) {
            return "";
        }
        int[] pg = pages.get(page);
        int len = pageFull.length();
        int start = Math.max(0, Math.min(pageLayoutSrc.getLineStart(pg[0]), len));
        int end = Math.max(start, Math.min(pageLayoutSrc.getLineEnd(pg[1] - 1), len));
        CharSequence sub = pageFull.subSequence(start, end);
        int e = sub.length();
        while (e > 0 && sub.charAt(e - 1) == '\n') {
            e--;
        }
        return sub.subSequence(0, e);
    }

    private void syncParaFromPage() {
        if (pageLayoutSrc == null || curPage < 0 || curPage >= pages.size() || paraStarts.isEmpty()) {
            return;
        }
        int off = pageLayoutSrc.getLineStart(pages.get(curPage)[0]);
        int para = 0;
        for (int i = 0; i < paraStarts.size(); i++) {
            if (paraStarts.get(i) <= off) {
                para = i;
            } else {
                break;
            }
        }
        curSeg = Math.max(0, Math.min(para, Math.max(0, paras.size() - 1)));
    }

    private void applyMode() {
        pageMode = loaded && usePageMode();
        if (scrollView != null) {
            scrollView.setVisibility(pageMode ? View.GONE : View.VISIBLE);
        }
        if (pageLayer != null) {
            pageLayer.setVisibility(pageMode ? View.VISIBLE : View.GONE);
        }
        if (pageMode) {
            pagesChapter = -1; // pagination from an earlier visit is stale; paginate() will rebuild it
            stylePageViews();
            schedulePaginate();
        } else if (loaded) {
            pagesChapter = -1; // pagination from an earlier visit is stale; paginate() will rebuild it
            final int seg = curSeg;
            scrollView.post(new Runnable() {
                @Override
                public void run() {
                    if (seg > 0 && seg < paraViews.size()) {
                        int y = paraViews.get(seg).getTop() - Ui.dp(ReaderActivity.this, 16);
                        scrollView.scrollTo(0, Math.max(0, y));
                    } else {
                        scrollView.scrollTo(0, 0);
                    }
                }
            });
        }
        updateBars();
    }

    /** Flip to a page without animation (or with the forward paper turn when animateForward). */
    private void showPage(int page, boolean animateForward) {
        if (!pageMode || pages.isEmpty() || pageLayoutSrc == null) {
            return;
        }
        if (page < 0 || page >= pages.size()) {
            return;
        }
        if (animateForward) {
            flipTo(page, true);
            return;
        }
        pageAnimating = false;
        if (pageFront != null) {
            pageFront.animate().cancel();
            pageFront.setRotationY(0f);
            pageFront.setAlpha(1f);
        }
        if (pageBack != null) {
            pageBack.animate().cancel();
            pageBack.setRotationY(0f);
        }
        curPage = page;
        CharSequence t = pageSlice(curPage);
        pageFront.setText(t);
        pageBack.setText(t);
        syncParaFromPage();
        if (followMode && !followSuspended && followPara >= 0 && followPara < paras.size()) {
            curSeg = followPara;
        }
        updateBars();
        saveProgress(curSeg, true);
    }

    /** manual=true for taps / swipes / bottom-bar buttons; followTick never calls these for navigation. */
    private void pageNext(boolean manual) {
        if (manual && followMode) {
            suspendFollow();
        }
        if (!pageMode || pages.isEmpty() || pageAnimating) {
            return;
        }
        if (curPage >= pages.size() - 1) {
            if (content != null && chapterIdx < content.chapters.size() - 1) {
                landLastPage = false;
                pageLandPara = 0;
                goChapter(chapterIdx + 1);
            } else {
                Ui.toast(this, "已经是最后一页");
            }
            return;
        }
        flipTo(curPage + 1, true);
    }

    private void pagePrev(boolean manual) {
        if (manual && followMode) {
            suspendFollow();
        }
        if (!pageMode || pages.isEmpty() || pageAnimating) {
            return;
        }
        if (curPage <= 0) {
            if (chapterIdx > 0) {
                landLastPage = true;
                pageLandPara = -1;
                goChapter(chapterIdx - 1);
            } else {
                Ui.toast(this, "已经是第一页");
            }
            return;
        }
        flipTo(curPage - 1, false);
    }

    /** Simulated paper page turn: the top sheet rotates around the spine (left edge) in 3D. */
    private void flipTo(final int target, final boolean forward) {
        if (target < 0 || target >= pages.size()) {
            return;
        }
        pageAnimating = true;
        final CharSequence newText = pageSlice(target);
        final CharSequence oldText = pageSlice(curPage);
        pageFront.animate().cancel();
        pageBack.animate().cancel();
        float density = getResources().getDisplayMetrics().density;
        pageFront.setPivotX(0f);
        pageFront.setPivotY(pageFront.getHeight() / 2f);
        pageBack.setPivotX(0f);
        pageBack.setPivotY(pageBack.getHeight() / 2f);
        pageFront.setCameraDistance(14000f * density);
        pageBack.setCameraDistance(14000f * density);
        if (forward) {
            pageFront.setText(oldText);
            pageBack.setText(newText);
            pageFront.setRotationY(0f);
            pageFront.setAlpha(1f);
            pageFront.animate()
                    .rotationY(-86f)
                    .alpha(0.35f)
                    .setDuration(320)
                    .withEndAction(new Runnable() {
                        @Override
                        public void run() {
                            curPage = target;
                            pageFront.setRotationY(0f);
                            pageFront.setAlpha(1f);
                            // re-slice so a highlight span updated during the animation is picked up
                            CharSequence landed = pageSlice(curPage);
                            pageFront.setText(landed);
                            pageBack.setText(landed);
                            pageAnimating = false;
                            syncParaFromPage();
                            if (followMode && !followSuspended && followPara >= 0 && followPara < paras.size()) {
                                curSeg = followPara;
                            }
                            updateBars();
                            saveProgress(curSeg, true);
                        }
                    })
                    .start();
        } else {
            pageBack.setText(oldText);
            pageFront.setText(newText);
            pageFront.setRotationY(-86f);
            pageFront.setAlpha(0.35f);
            pageFront.animate()
                    .rotationY(0f)
                    .alpha(1f)
                    .setDuration(320)
                    .withEndAction(new Runnable() {
                        @Override
                        public void run() {
                            curPage = target;
                            CharSequence landed = pageSlice(curPage);
                            pageFront.setText(landed);
                            pageBack.setText(landed);
                            pageAnimating = false;
                            syncParaFromPage();
                            if (followMode && !followSuspended && followPara >= 0 && followPara < paras.size()) {
                                curSeg = followPara;
                            }
                            updateBars();
                            saveProgress(curSeg, true);
                        }
                    })
                    .start();
        }
    }

    // ------------------------------------------------------------------ bookmarks

    private String currentParagraph() {
        if (curSeg >= 0 && curSeg < paras.size()) {
            return paras.get(curSeg);
        }
        return paras.isEmpty() ? "" : paras.get(0);
    }

    private void addBookmarkAtCurrent() {
        if (!loaded) {
            return;
        }
        int seg = Math.max(0, Math.min(curSeg, Math.max(0, paras.size() - 1)));
        if (Bookmarks.has(getApplicationContext(), bookId, chapterIdx, seg)) {
            Ui.toast(this, "这一段已经添加过书签");
            return;
        }
        String title = content.chapters.get(chapterIdx).title == null ? "" : content.chapters.get(chapterIdx).title;
        Bookmarks.add(getApplicationContext(), bookId, book.title, chapterIdx, seg, title, parag(seg), "");
        Ui.toast(this, "已添加书签 · 第 " + (chapterIdx + 1) + " 章第 " + (seg + 1) + " 段");
        SyncClient.schedulePush(this);
    }

    private String parag(int seg) {
        if (seg >= 0 && seg < paras.size()) {
            return paras.get(seg);
        }
        return "";
    }

    private void copyText(String text) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("诺眠", text));
                Ui.toast(this, "已复制到剪贴板");
            }
        } catch (Throwable t) {
            Ui.toast(this, "复制失败");
        }
    }

    private void shareText(String text) {
        try {
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_SUBJECT, "《" + (book.title == null ? "" : book.title) + "》");
            i.putExtra(Intent.EXTRA_TEXT, text + "\n\n—— 摘自《" + (book.title == null ? "" : book.title) + "》· 诺眠 Nomi");
            startActivity(Intent.createChooser(i, "分享段落"));
        } catch (Throwable t) {
            Ui.toast(this, "无法分享：" + t.getMessage());
        }
    }

    private void showParaMenu(final int idx) {
        dismissSheet();
        final String text = parag(idx);
        if (text.length() == 0) {
            return;
        }
        LinearLayout box = Ui.col(this);
        TextView preview = Ui.serif(this, "「" + ScriptBuilder.clip(text, 70) + "」", 14, Ui.TEXT_SOFT, false);
        preview.setLineSpacing(Ui.dp(this, 3), 1.35f);
        preview.setPadding(Ui.dp(this, 2), 0, Ui.dp(this, 2), Ui.dp(this, 12));
        box.addView(preview);

        final boolean has = Bookmarks.has(getApplicationContext(), bookId, chapterIdx, idx);
        TextView bm = Ui.optionRow(this, has ? "删除此处书签" : "添加书签（记下这一段）", false, has);
        bm.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissSheet();
                if (has) {
                    List<Bookmarks.Bookmark> list = Bookmarks.listForBook(getApplicationContext(), bookId);
                    for (Bookmarks.Bookmark b : list) {
                        if (b.chapter == chapterIdx && b.seg == idx) {
                            Bookmarks.remove(getApplicationContext(), b.id);
                        }
                    }
                    Ui.toast(ReaderActivity.this, "已删除书签");
                } else {
                    String title = content.chapters.get(chapterIdx).title == null ? "" : content.chapters.get(chapterIdx).title;
                    Bookmarks.add(getApplicationContext(), bookId, book.title, chapterIdx, idx, title, text, "");
                    Ui.toast(ReaderActivity.this, "已添加书签");
                }
                SyncClient.schedulePush(ReaderActivity.this);
            }
        });
        box.addView(bm);

        TextView copy = Ui.optionRow(this, "复制段落", false, false);
        copy.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissSheet();
                copyText(text);
            }
        });
        box.addView(copy);

        TextView share = Ui.optionRow(this, "分享段落", false, false);
        share.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissSheet();
                shareText(text);
            }
        });
        box.addView(share);

        sheet = Ui.bottomSheet(this, "第 " + (idx + 1) + " 段", box);
    }

    // ------------------------------------------------------------------ TOC

    private void showTocSheet() {
        if (content == null) {
            return;
        }
        dismissSheet();
        LinearLayout box = Ui.col(this);
        TextView tip = Ui.tv(this, "已读至第 " + (chapterIdx + 1) + " / " + content.chapters.size() + " 章 · 点击切换章节", 12, Ui.MUTED, false);
        tip.setPadding(Ui.dp(this, 2), 0, Ui.dp(this, 2), Ui.dp(this, 10));
        box.addView(tip);
        for (int i = 0; i < content.chapters.size(); i++) {
            final int ci = i;
            String t = content.chapters.get(i).title == null ? "" : content.chapters.get(i).title.trim();
            if (t.length() == 0) {
                t = "未命名章节";
            }
            TextView row = Ui.optionRow(this, "第 " + (i + 1) + " 章 · " + t, i == chapterIdx, false);
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dismissSheet();
                    if (followMode) {
                        suspendFollow();
                    }
                    saveProgress(curSeg, true);
                    landLastPage = false;
                    pageLandPara = 0;
                    if (ci == chapterIdx) {
                        curSeg = 0;
                        if (pageMode) {
                            curPage = 0;
                            pageLandPara = 0;
                            schedulePaginate();
                        } else {
                            scrollView.post(new Runnable() {
                                @Override
                                public void run() {
                                    scrollView.scrollTo(0, 0);
                                }
                            });
                        }
                        updateBars();
                    } else {
                        goChapter(ci);
                    }
                }
            });
            box.addView(row);
        }
        sheet = Ui.bottomSheet(this, "目录", box);
    }

    // ------------------------------------------------------------------ typography sheet

    private void styleChip(TextView chip, boolean selected) {
        chip.setTypeface(selected ? Ui.SANS_BOLD : Ui.SANS);
        chip.setTextColor(selected ? Ui.ON_ACCENT : Ui.TEXT_SOFT);
        if (selected) {
            chip.setBackground(Ui.bg(Ui.ACCENT, 999, this));
        } else {
            chip.setBackground(Ui.bgStroke(Ui.SURFACE2, 999, Ui.STROKE, 1, this));
        }
    }

    private TextView sheetChip(String text, boolean selected) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(13);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
        t.setClickable(true);
        t.setFocusable(true);
        styleChip(t, selected);
        return t;
    }

    private TextView rowTitle(String text) {
        TextView t = Ui.tv(this, text, 13, Ui.TEXT, true);
        t.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 6));
        return t;
    }

    private SeekBar sheetSeek(int max, int progress, final String key) {
        SeekBar sb = new SeekBar(this);
        sb.setMax(max);
        sb.setProgress(Math.max(0, Math.min(max, progress)));
        sb.setProgressTintList(android.content.res.ColorStateList.valueOf(Ui.ACCENT));
        sb.setThumbTintList(android.content.res.ColorStateList.valueOf(Ui.ACCENT));
        sb.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(Ui.SURFACE3));
        sb.setPadding(Ui.dp(this, 4), Ui.dp(this, 6), Ui.dp(this, 4), Ui.dp(this, 6));
        return sb;
    }

    private void showTypeSheet() {
        dismissSheet();
        final LinearLayout box = Ui.col(this);

        // font size
        LinearLayout sizeRow = Ui.row(this);
        sizeRow.addView(Ui.tv(this, "字号", 14, Ui.TEXT, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView minus = UiKit.circle(this, "−", 34, Ui.SURFACE2, Ui.TEXT, 18);
        final TextView sizeVal = Ui.tv(this, String.valueOf(Math.round(Prefs.fontSize(this))), 15, Ui.ACCENT, true);
        sizeVal.setGravity(Gravity.CENTER);
        sizeVal.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(this, 46), ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView plus = UiKit.circle(this, "＋", 34, Ui.SURFACE2, Ui.TEXT, 16);
        minus.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs.setFontSize(ReaderActivity.this, Math.max(14f, Prefs.fontSize(ReaderActivity.this) - 1f));
                sizeVal.setText(String.valueOf(Math.round(Prefs.fontSize(ReaderActivity.this))));
                applyTypography();
            }
        });
        plus.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs.setFontSize(ReaderActivity.this, Math.min(30f, Prefs.fontSize(ReaderActivity.this) + 1f));
                sizeVal.setText(String.valueOf(Math.round(Prefs.fontSize(ReaderActivity.this))));
                applyTypography();
            }
        });
        sizeRow.addView(minus);
        sizeRow.addView(sizeVal);
        sizeRow.addView(plus);
        box.addView(sizeRow);

        box.addView(rowTitle("阅读方式"));
        LinearLayout modeRow = Ui.row(this);
        final TextView chipPage = sheetChip("翻页 · 仿真翻阅", Prefs.readPaged(this));
        final TextView chipScroll = sheetChip("上下滚动", !Prefs.readPaged(this));
        LinearLayout.LayoutParams m1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        m1.rightMargin = Ui.dp(this, 8);
        modeRow.addView(chipPage, m1);
        modeRow.addView(chipScroll, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        chipPage.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs.setReadPaged(ReaderActivity.this, true);
                styleChip(chipPage, true);
                styleChip(chipScroll, false);
                landLastPage = false;
                pageLandPara = Math.max(0, Math.min(curSeg, Math.max(0, paras.size() - 1)));
                applyMode();
                if (followMode && !followSuspended) {
                    // live follow: land on the spoken paragraph right away in the new reading mode
                    snapToFollowNow();
                }
            }
        });
        chipScroll.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs.setReadPaged(ReaderActivity.this, false);
                styleChip(chipPage, false);
                styleChip(chipScroll, true);
                applyMode();
                if (followMode && !followSuspended) {
                    snapToFollowNow();
                }
            }
        });
        box.addView(modeRow, Ui.lpMatchWrap());

        box.addView(rowTitle("行距"));
        SeekBar ls = sheetSeek(120, Math.round((Prefs.readLineSpacing(this) - 1.2f) * 100f), "ls");
        ls.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) {
                    Prefs.setReadLineSpacing(ReaderActivity.this, 1.2f + p / 100f);
                    applyTypography();
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
            }
        });
        box.addView(ls);

        box.addView(rowTitle("段间距"));
        SeekBar ps = sheetSeek(36, Math.round(Prefs.readParaSpacing(this)), "ps");
        ps.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) {
                    Prefs.setReadParaSpacing(ReaderActivity.this, p);
                    applyTypography();
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
            }
        });
        box.addView(ps);

        box.addView(rowTitle("页边距"));
        SeekBar mg = sheetSeek(28, Math.round(Prefs.readMargin(this) - 12f), "mg");
        mg.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) {
                    Prefs.setReadMargin(ReaderActivity.this, 12f + p);
                    if (loaded) {
                        contentCol.setPadding(Ui.dp(ReaderActivity.this, Prefs.readMargin(ReaderActivity.this)), Ui.dp(ReaderActivity.this, 6),
                                Ui.dp(ReaderActivity.this, Prefs.readMargin(ReaderActivity.this)), Ui.dp(ReaderActivity.this, 40));
                    }
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
            }
        });
        box.addView(mg);

        // font family
        box.addView(rowTitle("字体"));
        LinearLayout fontRow = Ui.row(this);
        final TextView chipSerif = sheetChip("宋体 · 衬线", "serif".equals(Prefs.readFont(this)));
        final TextView chipSans = sheetChip("黑体 · 无衬线", "sans".equals(Prefs.readFont(this)));
        LinearLayout.LayoutParams c1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        c1.rightMargin = Ui.dp(this, 8);
        fontRow.addView(chipSerif, c1);
        fontRow.addView(chipSans, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        chipSerif.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs.setReadFont(ReaderActivity.this, "serif");
                styleChip(chipSerif, true);
                styleChip(chipSans, false);
                applyTypography();
            }
        });
        chipSans.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs.setReadFont(ReaderActivity.this, "sans");
                styleChip(chipSerif, false);
                styleChip(chipSans, true);
                applyTypography();
            }
        });
        box.addView(fontRow);

        // indent
        LinearLayout indentRow = Ui.row(this);
        indentRow.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 4));
        indentRow.addView(Ui.tv(this, "段首缩进两字", 14, Ui.TEXT, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Switch sw = UiKit.toggle(this, Prefs.readIndent(this), null);
        sw.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                Prefs.setReadIndent(ReaderActivity.this, isChecked);
                applyTypography();
            }
        });
        indentRow.addView(sw);
        box.addView(indentRow);

        // theme swatches：v5 五枚实体色块圆环（纸白 / 羊皮纸 / 护眼绿 / 墨夜 / 纯黑），选中态双环高亮
        box.addView(rowTitle("阅读主题"));
        LinearLayout themeRow = Ui.row(this);
        themeRow.setGravity(Gravity.CENTER);
        final String[] ids = {"paper", "sepia", "green", "ink", "night"};
        final String[] names = {"纸白", "羊皮纸", "护眼绿", "墨夜", "纯黑"};
        final int[] dots = {0xFFFFFFFF, 0xFFF4ECD8, 0xFFDDECD9, 0xFF141726, 0xFF000000};
        final List<FrameLayout> swatches = new ArrayList<>();
        String cur = Prefs.readTheme(this);
        for (int i = 0; i < ids.length; i++) {
            final String id = ids[i];
            final FrameLayout ring = new FrameLayout(this);
            ring.setContentDescription("阅读主题 " + names[i]);
            ring.setClickable(true);
            ring.setFocusable(true);
            View dot = new View(this);
            GradientDrawable dg = new GradientDrawable();
            dg.setShape(GradientDrawable.OVAL);
            dg.setColor(dots[i]);
            dg.setStroke(Math.max(1, Ui.dp(this, 0.8f)), i >= 3 ? 0x33FFFFFF : 0x22000000);
            dot.setBackground(dg);
            FrameLayout.LayoutParams dotLp = new FrameLayout.LayoutParams(Ui.dp(this, 30), Ui.dp(this, 30));
            dotLp.gravity = Gravity.CENTER;
            ring.addView(dot, dotLp);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(Ui.dp(this, 44), Ui.dp(this, 44));
            if (i > 0) {
                slp.leftMargin = Ui.dp(this, 8);
            }
            ring.setLayoutParams(slp);
            swatches.add(ring);
            themeRow.addView(ring);
            ring.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Prefs.setReadTheme(ReaderActivity.this, id);
                    applyTheme();
                    for (int k = 0; k < swatches.size(); k++) {
                        boolean sel = ids[k].equals(id);
                        swatches.get(k).setBackground(sel
                                ? Ui.bgStroke(0x00000000, 999, Ui.BRAND, 2f, ReaderActivity.this)
                                : Ui.bgStroke(0x00000000, 999, 0x00000000, 0f, ReaderActivity.this));
                    }
                }
            });
            boolean sel = id.equals(cur);
            ring.setBackground(sel
                    ? Ui.bgStroke(0x00000000, 999, Ui.BRAND, 2f, this)
                    : Ui.bgStroke(0x00000000, 999, 0x00000000, 0f, this));
        }
        box.addView(themeRow);

        TextView note = Ui.tv(this, "排版只影响纯阅读视图，与朗读播放互不干扰；设置会自动保存。", 11, Ui.MUTED, false);
        note.setPadding(0, Ui.dp(this, 12), 0, 0);
        box.addView(note);

        TextView done = Ui.primaryBtn(this, "完成");
        done.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissSheet();
            }
        });
        LinearLayout.LayoutParams dlp = Ui.lpMatchWrap();
        dlp.topMargin = Ui.dp(this, 14);
        box.addView(done, dlp);

        sheet = Ui.bottomSheet(this, "阅读排版", box);
    }
}

