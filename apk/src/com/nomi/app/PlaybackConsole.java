package com.nomi.app;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.animation.DecelerateInterpolator;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * §5.7 播放控制页（聆听）：
 * 顶部收起 / 状态 / 更多；页内左右滑动在「朗读」与「音乐」两页之间切换（顶部小标签也可点按切换）。
 * <ul>
 *   <li>朗读页：248 封面 + 封面主色低透明渐变底；中间为可上下拖动的整章文字（当前段高亮、自动滚动，点击进入看书朗读）；
 *       底部玻璃控制面板（进度、4 种朗读方式 chip、上一段/播放/下一段、4 项工具：目录 / 声线 / 混音 / 定时）。</li>
 *   <li>音乐页：内嵌封面（无图时渐变占位）+ 歌名 / 歌手 · 专辑；中间随音乐滚动高亮的本地优先歌词（同名 .lrc 优先，
 *       其次内嵌歌词）；底部玻璃面板（进度拖动、播放方式轮换按钮、上一首/播放/下一首、定时 / AI 音乐）。
 *       音乐信息 / 歌词·曲库统一从右上角「⋯」进入独立音乐页；「AI 音乐」弹出面板（音乐改编 + AI 识谱 / 其他 AI 音乐功能）。</li>
 * </ul>
 */
public final class PlaybackConsole {

    public interface Host {
        void goToShelf();

        void goToMe();

        void openReader(String bookId);

        void importMusic();
    }

    private PlaybackConsole() {
    }

    public static View create(Activity a, Host host) {
        return new ConsoleView(a, host);
    }

    /** Called by MainActivity.onResume / bottom sheet callbacks to refresh immediately. */
    public static void onHostResume(View consoleView) {
        if (consoleView instanceof ConsoleView) {
            try {
                ((ConsoleView) consoleView).forceRefresh();
            } catch (Throwable ignored) {
            }
        }
    }

    /** Called when the 聆听 tab is shown: pick the page matching what is actually playing. */
    public static void onTabShown(View consoleView) {
        if (consoleView instanceof ConsoleView) {
            try {
                ((ConsoleView) consoleView).autoPageOnShown();
            } catch (Throwable ignored) {
            }
        }
    }

    /** Jump to the book page (0) or music page (1) of the player. */
    public static void showPage(View consoleView, int page) {
        if (consoleView instanceof ConsoleView) {
            try {
                ((ConsoleView) consoleView).setPageNow(page);
            } catch (Throwable ignored) {
            }
        }
    }

    private static int blend(int from, int to, float t) {
        float u = 1f - t;
        int a = Math.round(((from >> 24) & 0xFF) * u + ((to >> 24) & 0xFF) * t);
        int r = Math.round(((from >> 16) & 0xFF) * u + ((to >> 16) & 0xFF) * t);
        int g = Math.round(((from >> 8) & 0xFF) * u + ((to >> 8) & 0xFF) * t);
        int b = Math.round((from & 0xFF) * u + (to & 0xFF) * t);
        return (a << 24) | (r << 16) | (g << 8) | b;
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

    /**
     * Horizontal two-page container with no external dependency. Page 0 / page 1 are laid out at full
     * size, but only the active page is drawn: during a drag it follows with gentle resistance and a
     * slight fade, and a page switch cross-fades / slides the old page out before the new one slides in
     * (so two different bottom panels are never shown side by side mid-swipe).
     * Horizontal drags are intercepted (except drags that start on a SeekBar, which keeps working);
     * vertical drags fall through to the page's ScrollViews.
     */
    private static final class SwipePager extends FrameLayout {
        interface OnPageChanged {
            void onPageChanged(int page);
        }

        private static final int PAGE_COUNT = 2;

        private final int slop;
        private int page = 0;
        private float dragOffset = 0f;
        private float downX;
        private float downY;
        private boolean dragging = false;
        private boolean downOnSeek = false;
        private ValueAnimator anim;
        private OnPageChanged listener;

        SwipePager(Context c) {
            super(c);
            slop = ViewConfiguration.get(c).getScaledTouchSlop();
            setClipChildren(true);
            setClipToPadding(true);
        }

        void setOnPageChanged(OnPageChanged l) {
            listener = l;
        }

        int getPage() {
            return page;
        }

        void setPage(int p, boolean animate) {
            p = Math.max(0, Math.min(PAGE_COUNT - 1, p));
            cancelAnim();
            if (getWidth() <= 0) {
                boolean ch = p != page;
                page = p;
                dragOffset = 0f;
                requestLayout();
                if (ch && listener != null) {
                    listener.onPageChanged(page);
                }
                return;
            }
            if (p == page) {
                if (animate) {
                    animateBack();
                } else {
                    dragOffset = 0f;
                    applyVisual();
                }
                return;
            }
            settle(p, animate);
        }

        private void cancelAnim() {
            if (anim != null) {
                ValueAnimator a = anim;
                anim = null;
                try {
                    a.cancel();
                } catch (Throwable ignored) {
                }
            }
        }

        /** Spring back to the settled page without showing the other page. */
        private void animateBack() {
            final float from = dragOffset;
            if (Math.abs(from) < 0.5f) {
                dragOffset = 0f;
                applyVisual();
                return;
            }
            ValueAnimator va = ValueAnimator.ofFloat(from, 0f);
            va.setDuration(180L);
            va.setInterpolator(new DecelerateInterpolator());
            va.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator animation) {
                    dragOffset = ((Float) animation.getAnimatedValue()).floatValue();
                    applyVisual();
                }
            });
            anim = va;
            va.start();
        }

        /**
         * Switch pages with a clean cross-fade + slight slide: the old page fades / slides out alone,
         * then the new page fades / slides in. Two full pages are never shown side by side mid-transition.
         */
        private void settle(final int target, boolean animate) {
            int w = getWidth();
            if (!animate || w <= 0) {
                boolean ch = target != page;
                page = target;
                dragOffset = 0f;
                applyVisual();
                if (ch && listener != null) {
                    listener.onPageChanged(page);
                }
                return;
            }
            if (target == page) {
                animateBack();
                return;
            }
            final int from = page;
            final int dir = target > from ? 1 : -1; // moving to next page → content leaves to the left
            final View oldV = getChildAt(from);
            final View newV = getChildAt(target);
            final float startTx = oldV.getTranslationX();
            final float startAlpha = oldV.getAlpha();
            final float outTx = -dir * w * 0.26f;
            ValueAnimator out = ValueAnimator.ofFloat(0f, 1f);
            out.setDuration(130L);
            out.setInterpolator(new DecelerateInterpolator());
            out.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator animation) {
                    float t = ((Float) animation.getAnimatedValue()).floatValue();
                    oldV.setTranslationX(startTx + (outTx - startTx) * t);
                    oldV.setAlpha(startAlpha * (1f - t));
                }
            });
            out.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator a) {
                    if (anim != a) {
                        return;
                    }
                    page = target;
                    dragOffset = 0f;
                    applyVisual();
                    final float inTx = dir * w * 0.18f;
                    newV.setTranslationX(inTx);
                    newV.setAlpha(0f);
                    if (listener != null) {
                        listener.onPageChanged(page);
                    }
                    final ValueAnimator in = ValueAnimator.ofFloat(0f, 1f);
                    in.setDuration(160L);
                    in.setInterpolator(new DecelerateInterpolator());
                    in.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                        @Override
                        public void onAnimationUpdate(ValueAnimator animation) {
                            float t = ((Float) animation.getAnimatedValue()).floatValue();
                            float inv = 1f - t;
                            newV.setTranslationX(inTx * inv);
                            newV.setAlpha(1f - inv);
                        }
                    });
                    in.addListener(new AnimatorListenerAdapter() {
                        @Override
                        public void onAnimationEnd(Animator a) {
                            if (anim != a) {
                                return;
                            }
                            anim = null;
                            dragOffset = 0f;
                            applyVisual();
                        }
                    });
                    anim = in;
                    in.start();
                }
            });
            anim = out;
            out.start();
        }

        /** Draw only the active page: during a drag it follows with gentle resistance and a slight fade. */
        private void applyVisual() {
            int w = Math.max(1, getWidth());
            float progress = Math.max(-1f, Math.min(1f, dragOffset / w));
            for (int i = 0; i < getChildCount(); i++) {
                View child = getChildAt(i);
                if (i == page) {
                    if (child.getVisibility() != VISIBLE) {
                        child.setVisibility(VISIBLE);
                    }
                    child.setTranslationX(-dragOffset * 0.16f);
                    child.setAlpha(1f - 0.22f * Math.abs(progress));
                } else {
                    if (child.getVisibility() != INVISIBLE) {
                        child.setVisibility(INVISIBLE);
                    }
                    child.setTranslationX(0f);
                    child.setAlpha(1f);
                }
            }
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (!dragging) {
                dragOffset = 0f;
            }
            applyVisual();
        }

        @Override
        protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            applyVisual();
        }

        @Override
        protected void onDetachedFromWindow() {
            cancelAnim();
            super.onDetachedFromWindow();
        }

        /** Deepest visible view under (x, y) given in {@code v}'s own coordinates. */
        private static View deepest(View v, float x, float y) {
            if (v.getVisibility() != View.VISIBLE) {
                return null;
            }
            if (!(v instanceof ViewGroup)) {
                return v;
            }
            ViewGroup g = (ViewGroup) v;
            for (int i = g.getChildCount() - 1; i >= 0; i--) {
                View c = g.getChildAt(i);
                if (c.getVisibility() != View.VISIBLE) {
                    continue;
                }
                float cx = x + g.getScrollX() - c.getLeft() - c.getTranslationX();
                float cy = y + g.getScrollY() - c.getTop() - c.getTranslationY();
                if (cx >= 0 && cx < c.getWidth() && cy >= 0 && cy < c.getHeight()) {
                    View r = deepest(c, cx, cy);
                    if (r != null) {
                        return r;
                    }
                }
            }
            return g;
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent ev) {
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
                View hit = deepest(this, ev.getX(), ev.getY());
                downOnSeek = hit instanceof SeekBar;
                if (anim != null) {
                    cancelAnim();
                    dragOffset = 0f;
                    applyVisual();
                }
            }
            return super.dispatchTouchEvent(ev);
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                downX = ev.getX();
                downY = ev.getY();
                dragging = false;
                return false;
            }
            if (action == MotionEvent.ACTION_MOVE) {
                if (downOnSeek || dragging) {
                    return dragging;
                }
                float x = ev.getX();
                float y = ev.getY();
                float dx = x - downX;
                float dy = y - downY;
                if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * 1.3f) {
                    boolean can = (dx < 0 && page < PAGE_COUNT - 1) || (dx > 0 && page > 0);
                    if (can) {
                        dragging = true;
                        if (getParent() != null) {
                            getParent().requestDisallowInterceptTouchEvent(true);
                        }
                        return true;
                    }
                }
                return false;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                dragging = false;
            }
            return false;
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                downX = ev.getX();
                downY = ev.getY();
                dragging = false;
                return true;
            }
            if (action == MotionEvent.ACTION_MOVE) {
                float dx = ev.getX() - downX;
                float off = -dx;
                if (page == 0 && off < 0) {
                    off *= 0.22f;
                }
                if (page == PAGE_COUNT - 1 && off > 0) {
                    off *= 0.22f;
                }
                dragOffset = off;
                applyVisual();
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                float total = -(ev.getX() - downX); // > 0 means moving toward the next page
                int w = Math.max(1, getWidth());
                int target = page;
                if (action == MotionEvent.ACTION_UP) {
                    if (total > w * 0.22f && page < PAGE_COUNT - 1) {
                        target = page + 1;
                    } else if (total < -w * 0.22f && page > 0) {
                        target = page - 1;
                    }
                }
                dragging = false;
                settle(target, true);
                return true;
            }
            return super.onTouchEvent(ev);
        }
    }

    private static final class ConsoleView extends LinearLayout {
        private final Activity a;
        private final Host host;
        private final Handler handler = new Handler(Looper.getMainLooper());
        private boolean running = false;

        // ---- shared chrome
        private View statusDot;
        private TextView statusTv;
        private View moreTop;
        private SwipePager pager;
        private TextView pageTabBook;
        private TextView pageTabMusic;
        private String bgKey = "";

        // ---- book page
        private FrameLayout coverBox;
        private TextView titleTv;
        private TextView subTv;
        private LinearLayout bookEmptyBox;
        private ScrollView bookTextScroll;
        private TextView bookTextView;
        private TextView bookTextHint;
        private LinearLayout panel;
        private SeekBar segBar;
        private TextView timeLeft;
        private TextView timeRight;
        private TextView btnPrev;
        private TextView btnPlay;
        private TextView btnNext;
        private final List<TextView> timerLabels = new ArrayList<>();
        private final TextView[] modeChips = new TextView[ScriptBuilder.MODES.length];
        private SpannableStringBuilder bookSpannable;
        private int[] bookOffsets = new int[0];
        private Object[] bookHL;
        private String bookTextKey = "";
        private int lastBookSeg = -2;
        private long bookHoldUntil = 0L;
        private String coverKey = "";
        private boolean dragging = false;
        private boolean filling = false;
        private int lastMax = -1;

        // book state shared with the chrome
        private String bookStatusWord = "待开始";
        private String bookStatusVoice = "";
        private boolean bookIsPlaying = false;
        private int bookTint = 0xFF7A6BD8;

        // ---- music page
        private FrameLayout musicCoverBox;
        private ImageView musicCoverIv;
        private ImageView musicCoverGlyph;
        private TextView musicCoverLabel;
        private TextView musicTitleTv;
        private TextView musicSubTv;
        private ScrollView musicTextScroll;
        private TextView musicLyricTv;
        private TextView musicTextHint;
        private LinearLayout musicPanel;
        private SeekBar musicPosBar;
        private TextView musicPosLabel;
        private TextView musicDurLabel;
        private TextView musicPrev;
        private TextView musicPlay;
        private TextView musicNext;
        private TextView musicModeLabel;
        private SpannableStringBuilder musicSpannable;
        private int[] musicLineStarts = new int[0];
        private Object[] musicHL;
        private int musicActiveLine = -2;
        private long musicHoldUntil = 0L;
        private String musicKey = null;
        private MusicMeta.Meta musicMeta;
        private MusicMeta.Lyrics musicLyrics;
        private int musicTint = 0xFF7A6BD8;
        private String musicDisplayTitle = "";
        private String musicStatusWord = "未播放";
        private boolean musicIsPlaying = false;
        private boolean musicDragging = false;
        private boolean musicFilling = false;
        private int lastMusicProg = -1;
        private float lastAppliedLyricSp = -1f;
        private int lastSweepLit = -1;

        private boolean wordSweepEnabled() {
            try {
                return a.getSharedPreferences(Ui.PREFS, Context.MODE_PRIVATE).getBoolean("lyric_word_sweep", true);
            } catch (Throwable ignored) {
                return true;
            }
        }

        private final Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (!running) {
                    return;
                }
                try {
                    if (isShown()) {
                        refresh();
                        VolumeGuard.check(a);
                    }
                } catch (Throwable t) {
                    CrashLog.note(a, "PlaybackConsole.tick", t);
                }
                handler.postDelayed(this, Ambience.musicPlaying() ? 80L : 400L);
            }
        };

        ConsoleView(Activity a, Host host) {
            super(a);
            this.a = a;
            this.host = host;
            setOrientation(VERTICAL);
            setBackground(Ui.heroBg(a));
            setPadding(Ui.dp(a, 20), Ui.dp(a, 18), Ui.dp(a, 20), Ui.dp(a, 12));
            setClipChildren(false);
            setClipToPadding(false);
            build();
            pager.setPage(pickDefaultPage(), false);
            updatePageTabs(pager.getPage());
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            if (!running) {
                running = true;
                handler.post(tick);
                try {
                    refresh();
                } catch (Throwable t) {
                    CrashLog.note(a, "PlaybackConsole.attach", t);
                }
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            running = false;
            handler.removeCallbacks(tick);
            super.onDetachedFromWindow();
        }

        void forceRefresh() {
            try {
                refresh();
            } catch (Throwable t) {
                CrashLog.note(a, "PlaybackConsole.refresh", t);
            }
            if (running) {
                handler.removeCallbacks(tick);
                handler.postDelayed(tick, 400L);
            }
        }

        private int dp(float v) {
            return Ui.dp(a, v);
        }

        private int pickDefaultPage() {
            boolean music = Ambience.musicPlaying() || Ambience.isMusicPaused();
            boolean book = PlaybackService.stateScript != null
                    && (PlaybackService.statePlaying || PlaybackService.statePreparing);
            if (music && !book) {
                return 1;
            }
            if (book) {
                return 0;
            }
            if (!music) {
                boolean hasBook = PlaybackService.stateScript != null || candidateId() != null;
                if (!hasBook && shownTrack().length() > 0) {
                    return 1;
                }
            }
            return 0;
        }

        /** When the tab is shown again: follow music if only music is active, follow book if only book is active. */
        void autoPageOnShown() {
            if (pager == null) {
                return;
            }
            boolean music = Ambience.musicPlaying() || Ambience.isMusicPaused();
            boolean book = PlaybackService.stateScript != null
                    && (PlaybackService.statePlaying || PlaybackService.statePreparing);
            if (music && !book) {
                pager.setPage(1, false);
            } else if (book && !music) {
                pager.setPage(0, false);
            }
            updatePageTabs(pager.getPage());
            forceRefresh();
        }

        void setPageNow(int p) {
            if (pager == null) {
                return;
            }
            pager.setPage(p, false);
            updatePageTabs(pager.getPage());
            forceRefresh();
        }

        private void handlePageChanged(int page) {
            updatePageTabs(page);
            try {
                refresh();
            } catch (Throwable t) {
                CrashLog.note(a, "PlaybackConsole.pageChanged", t);
            }
        }

        private void stylePageTab(TextView t, boolean sel) {
            t.setTextColor(sel ? Ui.BRAND : Ui.TEXT3);
            t.setTypeface(sel ? Ui.SANS_BOLD : Ui.SANS);
            t.setBackground(sel ? Ui.bg(Ui.BRAND_SOFT, 999, a) : Ui.bg(0x00000000, 999, a));
            t.setSelected(sel);
            Object tag = t.getTag();
            if (tag instanceof String) {
                applyCompoundIcon(t, (String) tag, 14);
            }
        }

        /** 给 TextView 左侧装配 ic_nomi_* 双色图标（按当前文字色 tint）。 */
        private void applyCompoundIcon(TextView t, String iconName, int iconDp) {
            android.graphics.drawable.Drawable d = a.getDrawable(NomiRes.id(iconName));
            if (d != null) {
                d = d.mutate();
                d.setTint(t.getCurrentTextColor());
                int px = dp(iconDp);
                d.setBounds(0, 0, px, px);
            }
            t.setCompoundDrawables(d, null, null, null);
            t.setCompoundDrawablePadding(dp(4));
        }

        /** 把旧字符 glyph（▶ / Ⅱ / ⏮ / ⏭）映射为双色矢量图标并居中绘制。 */
        private void setCtlGlyph(TextView t, String glyph, int iconDp) {
            String name = "more";
            if ("▶".equals(glyph)) {
                name = "play";
            } else if ("Ⅱ".equals(glyph)) {
                name = "pause";
            } else if ("⏮".equals(glyph)) {
                name = "prev";
            } else if ("⏭".equals(glyph)) {
                name = "next";
            }
            t.setTag(name);
            t.setText("");
            android.graphics.drawable.Drawable d = a.getDrawable(NomiRes.id(name));
            if (d != null) {
                d = d.mutate();
                d.setTint(t.getCurrentTextColor());
                int px = dp(iconDp);
                d.setBounds(0, 0, px, px);
                int btnW = t.getLayoutParams() != null && t.getLayoutParams().width > 0 ? t.getLayoutParams().width : dp(iconDp >= 22 ? 58 : 44);
                int pad = Math.max(0, (btnW - px) / 2);
                t.setPadding(pad, 0, pad, 0);
            }
            t.setCompoundDrawables(d, null, null, null);
        }

        private void updatePageTabs(int page) {
            if (pageTabBook == null || pageTabMusic == null) {
                return;
            }
            stylePageTab(pageTabBook, page == 0);
            stylePageTab(pageTabMusic, page == 1);
        }

        private TextView pageTab(String label, String iconName, String cd, final int page) {
            TextView t = new TextView(a);
            t.setText(label);
            t.setTag(iconName);
            t.setTextSize(12.5f);
            t.setGravity(Gravity.CENTER);
            t.setSingleLine(true);
            t.setMinWidth(dp(76));
            t.setPadding(dp(14), 0, dp(14), 0);
            t.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)));
            applyCompoundIcon(t, iconName, 14);
            t.setClickable(true);
            t.setFocusable(true);
            t.setContentDescription(cd);
            t.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (pager != null) {
                        pager.setPage(page, true);
                    }
                }
            });
            return t;
        }

        // ------------------------------------------------------------ build

        private void build() {
            // ---- 1. 顶栏（固定 44dp）：左侧收起 + 中间「朗读 / 音乐」页签 + 右侧三点，两页完全一致
            LinearLayout top = Ui.row(a);
            top.setGravity(Gravity.CENTER_VERTICAL);
            FrameLayout collapse = new FrameLayout(a);
            collapse.setBackground(Ui.bgStroke(Ui.CARD, 999, Ui.LINE, 0.7f, a));
            collapse.setElevation(dp(2));
            collapse.setContentDescription("收起播放页");
            collapse.setClickable(true);
            collapse.setFocusable(true);
            FrameLayout.LayoutParams clpic = new FrameLayout.LayoutParams(dp(20), dp(20));
            clpic.gravity = Gravity.CENTER;
            collapse.addView(Ui.icon(a, "down", Ui.TEXT2, 20), clpic);
            collapse.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    host.goToShelf();
                }
            });
            top.addView(collapse, new LinearLayout.LayoutParams(dp(36), dp(36)));

            LinearLayout tabs = Ui.row(a);
            tabs.setGravity(Gravity.CENTER);
            pageTabBook = pageTab("朗读", "chapters", "切换到书籍朗读页", 0);
            pageTabMusic = pageTab("音乐", "music", "切换到音乐播放页", 1);
            tabs.addView(pageTabBook);
            LinearLayout.LayoutParams t2lp = Ui.lpWrap();
            t2lp.leftMargin = dp(6);
            tabs.addView(pageTabMusic, t2lp);
            top.addView(tabs, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

            FrameLayout moreBtn = new FrameLayout(a);
            moreBtn.setBackground(Ui.bgStroke(Ui.CARD, 999, Ui.LINE, 0.7f, a));
            moreBtn.setElevation(dp(2));
            moreBtn.setContentDescription("更多播放设置");
            moreBtn.setClickable(true);
            moreBtn.setFocusable(true);
            FrameLayout.LayoutParams mopic = new FrameLayout.LayoutParams(dp(20), dp(20));
            mopic.gravity = Gravity.CENTER;
            moreBtn.addView(Ui.icon(a, "more", Ui.TEXT2, 20), mopic);
            moreTop = moreBtn;
            moreBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (pager != null && pager.getPage() == 1) {
                        openMusicPage(0);
                    } else {
                        openSettingsPage();
                    }
                }
            });
            top.addView(moreBtn, new LinearLayout.LayoutParams(dp(36), dp(36)));
            addView(top, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));

            // ---- 3. 两页：左 朗读 / 右 音乐
            pager = new SwipePager(a);
            pager.setOnPageChanged(new SwipePager.OnPageChanged() {
                @Override
                public void onPageChanged(int page) {
                    // NOTE: must qualify — an unqualified call would resolve to this anonymous method itself
                    // and recurse until StackOverflowError.
                    handlePageChanged(page);
                }
            });
            pager.addView(buildBookPage(), new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            pager.addView(buildMusicPage(), new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            addView(pager, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }

        // ------------------------------------------------------------ book page build

        private View buildBookPage() {
            LinearLayout page = Ui.col(a);

            page.addView(buildHeroBlock(false), Ui.lpMatchWrap());

            // v5 舒朗 3 行歌词视窗（居中留白，避免 10+ 行密密麻麻堆砌；点击进入全屏阅读）
            FrameLayout textHost = new FrameLayout(a);
            LinearLayout.LayoutParams thlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            thlp.topMargin = dp(8);
            thlp.bottomMargin = dp(2);
            bookTextScroll = new ScrollView(a);
            bookTextScroll.setVerticalScrollBarEnabled(false);
            bookTextScroll.setVerticalFadingEdgeEnabled(true);
            bookTextScroll.setFadingEdgeLength(dp(30));
            bookTextScroll.setFillViewport(false);
            bookTextScroll.setClipChildren(false);
            bookTextScroll.setClipToPadding(false);
            bookTextView = Ui.tv(a, "", 14.5f, Ui.TEXT3, false);
            bookTextView.setLineSpacing(dp(6), 1.65f);
            bookTextView.setGravity(Gravity.CENTER_HORIZONTAL);
            bookTextView.setPadding(dp(16), dp(22), dp(16), dp(22));
            bookTextView.setClickable(true);
            bookTextView.setContentDescription("章节文字，上下滑动查看，点击进入看书朗读");
            bookTextView.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openBookReader();
                }
            });
            bookTextScroll.addView(bookTextView, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            bookTextScroll.setOnTouchListener(new View.OnTouchListener() {
                @Override
                public boolean onTouch(View v, MotionEvent event) {
                    int act = event.getActionMasked();
                    if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_MOVE) {
                        bookHoldUntil = SystemClock.uptimeMillis() + 4000L;
                    }
                    return false;
                }
            });
            bookTextScroll.setClickable(true);
            bookTextScroll.setFocusable(true);
            bookTextScroll.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openBookReader();
                }
            });
            FrameLayout.LayoutParams bslp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(156));
            bslp.gravity = Gravity.CENTER_VERTICAL;
            textHost.addView(bookTextScroll, bslp);

            bookEmptyBox = Ui.col(a);
            bookEmptyBox.setGravity(Gravity.CENTER);
            bookEmptyBox.setVisibility(View.GONE);
            textHost.addView(bookEmptyBox, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            page.addView(textHost, thlp);

            bookTextHint = Ui.tv(a, "", 10.5f, Ui.TEXT3, false);
            bookTextHint.setGravity(Gravity.CENTER);
            bookTextHint.setSingleLine(true);
            bookTextHint.setEllipsize(TextUtils.TruncateAt.END);
            bookTextHint.setPadding(0, dp(4), 0, dp(4));
            bookTextHint.setClickable(true);
            bookTextHint.setFocusable(true);
            bookTextHint.setContentDescription("进入看书朗读");
            bookTextHint.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openBookReader();
                }
            });
            page.addView(bookTextHint, Ui.lpMatchWrap());

            // ---- 底部液态玻璃控制舱（与音乐页共用同一外壳/进度/主控三键）
            panel = buildDock(false);
            final PlaybackSheets.Changed cb = new PlaybackSheets.Changed() {
                @Override
                public void onChanged() {
                    forceRefresh();
                }
            };
            LinearLayout tools = buildToolsRow();
            tools.addView(toolBtn("chapters", "目录", Ui.BRAND, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    PlaybackSheets.showToc(a, cb, false);
                }
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            tools.addView(toolBtn("roles", "模式", Ui.BRAND, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    PlaybackSheets.showModes(a, cb);
                }
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            tools.addView(toolBtn("voice", "声线", Ui.BRAND, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    PlaybackSheets.showVoiceSpeed(a, cb);
                }
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            tools.addView(toolBtn("mixer", "混音", Ui.BRAND, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    PlaybackSheets.showMix(a, new PlaybackSheets.MixHost() {
                        @Override
                        public void importMusic() {
                            host.importMusic();
                        }

                        @Override
                        public void onChanged() {
                            forceRefresh();
                        }
                    });
                }
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            tools.addView(toolBtn("timer", "定时", Ui.BRAND, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    PlaybackSheets.showTimer(a, cb);
                }
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            panel.addView(tools, Ui.lpMatchWrap());
            page.addView(panel, Ui.lpMatchWrap());
            return page;
        }

        private static final int COVER_SIZE_DP = 206;

        /** v5 统一中央封面区：1:1 封面 + 圆角 22dp（含实体专辑图圆角裁剪）+ 底部扩散光晕，朗读/音乐同一套尺寸与字阶。 */
        private LinearLayout buildHeroBlock(boolean music) {
            LinearLayout mid = Ui.col(a);
            mid.setGravity(Gravity.CENTER_HORIZONTAL);
            mid.setPadding(0, dp(16), 0, dp(4));

            FrameLayout stage = new FrameLayout(a);
            stage.setClipChildren(false);
            stage.setClipToPadding(false);

            FrameLayout glow = new FrameLayout(a);
            GradientDrawable glowBg = new GradientDrawable();
            glowBg.setShape(GradientDrawable.OVAL);
            glowBg.setGradientType(GradientDrawable.RADIAL_GRADIENT);
            glowBg.setColors(new int[]{Ui.alpha(Ui.BRAND, 0.34f), Ui.alpha(Ui.GOLD, 0.15f), 0x00000000});
            glowBg.setGradientRadius(dp(126));
            glow.setBackground(glowBg);
            glow.setTranslationY(dp(14));
            FrameLayout.LayoutParams glp = new FrameLayout.LayoutParams(dp(COVER_SIZE_DP + 64), dp(COVER_SIZE_DP + 64));
            glp.gravity = Gravity.CENTER;
            stage.addView(glow, glp);

            FrameLayout box = new FrameLayout(a);
            box.setClipChildren(false);
            box.setClipToPadding(false);
            if (music) {
                musicCoverBox = box;
                musicCoverIv = new ImageView(a);
                musicCoverIv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                musicCoverIv.setContentDescription("专辑封面");
                musicCoverIv.setVisibility(View.GONE);
                musicCoverBox.addView(musicCoverIv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                musicCoverGlyph = Ui.icon(a, "music", 0xFFFFFFFF, 68);
                musicCoverGlyph.setContentDescription("音乐占位图标");
                FrameLayout.LayoutParams mcgLp = new FrameLayout.LayoutParams(dp(68), dp(68));
                mcgLp.gravity = Gravity.CENTER;
                musicCoverBox.addView(musicCoverGlyph, mcgLp);
                musicCoverLabel = Ui.tv(a, "", 14, 0xFFFFFFFF, true);
                musicCoverLabel.setMaxLines(2);
                musicCoverLabel.setEllipsize(TextUtils.TruncateAt.END);
                musicCoverLabel.setLineSpacing(dp(1), 1.15f);
                musicCoverLabel.setPadding(dp(14), dp(10), dp(14), dp(12));
                musicCoverBox.addView(musicCoverLabel, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START));
            } else {
                coverBox = box;
            }
            box.setElevation(dp(8));
            box.setOutlineProvider(new android.view.ViewOutlineProvider() {
                @Override
                public void getOutline(View view, android.graphics.Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(22));
                }
            });
            box.setClipToOutline(true);
            FrameLayout.LayoutParams boxLp = new FrameLayout.LayoutParams(dp(COVER_SIZE_DP), dp(COVER_SIZE_DP));
            boxLp.gravity = Gravity.CENTER;
            stage.addView(box, boxLp);

            mid.addView(stage, new LinearLayout.LayoutParams(dp(COVER_SIZE_DP), dp(COVER_SIZE_DP)));

            TextView title = Ui.serif(a, "", 19, Ui.TEXT, true);
            title.setGravity(Gravity.CENTER);
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setLineSpacing(dp(1), 1.2f);
            LinearLayout.LayoutParams tlp = Ui.lpMatchWrap();
            tlp.topMargin = dp(14);
            mid.addView(title, tlp);

            TextView sub = Ui.tv(a, "", 12, Ui.TEXT2, false);
            sub.setGravity(Gravity.CENTER);
            sub.setSingleLine(true);
            sub.setEllipsize(TextUtils.TruncateAt.END);
            sub.setPadding(0, dp(5), 0, 0);
            mid.addView(sub, Ui.lpMatchWrap());
            if (music) {
                musicTitleTv = title;
                musicSubTv = sub;
            } else {
                titleTv = title;
                subTv = sub;
                sub.setClickable(true);
                sub.setFocusable(true);
                sub.setPadding(dp(12), dp(5), dp(12), dp(5));
                sub.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        PlaybackSheets.showModes(a, new PlaybackSheets.Changed() {
                            @Override
                            public void onChanged() {
                                forceRefresh();
                            }
                        });
                    }
                });
            }
            return mid;
        }

        /** v5 统一底部液态玻璃控制舱：同一容器高度/内边距/进度条/等宽时间/主控三键比例与间距。 */
        private LinearLayout buildDock(final boolean music) {
            LinearLayout dock = Ui.col(a);
            dock.setBackground(Ui.glass(a, 26));
            dock.setElevation(dp(14));
            dock.setPadding(dp(14), dp(12), dp(14), dp(10));
            dock.setClipChildren(false);
            dock.setClipToPadding(false);

            SeekBar bar;
            if (music) {
                musicPosBar = Ui.seek(a, 1000, 0);
                musicPosBar.setContentDescription("音乐播放进度");
                musicPosBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                    @Override
                    public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                        if (fromUser && !musicFilling && musicPosLabel != null) {
                            int dur = musicDur();
                            if (dur > 0) {
                                musicPosLabel.setText(MusicMeta.formatDuration((int) (dur * (progress / 1000f))));
                            }
                        }
                    }

                    @Override
                    public void onStartTrackingTouch(SeekBar seekBar) {
                        musicDragging = true;
                    }

                    @Override
                    public void onStopTrackingTouch(SeekBar seekBar) {
                        musicDragging = false;
                        if (shownTrack().length() == 0) {
                            return;
                        }
                        int dur = musicDur();
                        if (dur > 0) {
                            int target = (int) (dur * (seekBar.getProgress() / 1000f));
                            Ambience.seekMusic(target);
                            MusicService.send(a, MusicService.ACTION_SYNC);
                        }
                        forceRefresh();
                    }
                });
                bar = musicPosBar;
            } else {
                segBar = Ui.seek(a, 100, 0);
                segBar.setContentDescription("朗读进度，按段跳转");
                segBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                    @Override
                    public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                        if (fromUser && !filling) {
                            PlaybackService.seekToSeg(a, progress);
                        }
                    }

                    @Override
                    public void onStartTrackingTouch(SeekBar seekBar) {
                        dragging = true;
                    }

                    @Override
                    public void onStopTrackingTouch(SeekBar seekBar) {
                        dragging = false;
                        if (PlaybackService.stateScript != null) {
                            PlaybackService.seekToSeg(a, seekBar.getProgress());
                        }
                    }
                });
                bar = segBar;
            }
            dock.addView(bar, Ui.lpMatchWrap());

            LinearLayout times = Ui.row(a);
            times.setPadding(dp(2), 0, dp(2), dp(4));
            TextView left = Ui.tnum(a, music ? "0:00" : "-- / --", 10, Ui.TEXT3, false);
            times.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView right = Ui.tnum(a, music ? "0:00" : "未开始", 10, Ui.TEXT3, false);
            right.setGravity(Gravity.END);
            times.addView(right);
            dock.addView(times, Ui.lpMatchWrap());
            if (music) {
                musicPosLabel = left;
                musicDurLabel = right;
            } else {
                timeLeft = left;
                timeRight = right;
            }

            LinearLayout ctrl = Ui.row(a);
            ctrl.setGravity(Gravity.CENTER);
            ctrl.setPadding(0, dp(6), 0, dp(6));
            TextView prev = ctlCircle("⏮", 40, 15, false);
            TextView play = ctlCircle("▶", 62, 22, true);
            TextView next = ctlCircle("⏭", 40, 15, false);
            if (music) {
                musicPrev = prev;
                musicPlay = play;
                musicNext = next;
                prev.setContentDescription("上一首");
                play.setContentDescription("播放或暂停音乐");
                next.setContentDescription("下一首");
                prev.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (Ambience.musicNames(a).isEmpty()) {
                            Ui.toast(a, "先在曲库导入音乐");
                            return;
                        }
                        Ambience.prevMusic(a);
                        MusicService.send(a, MusicService.ACTION_SYNC);
                        forceRefresh();
                    }
                });
                play.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (shownTrack().length() == 0) {
                            Ui.toast(a, "曲库还没有音乐，先导入一首吧");
                            openMusicPage(1);
                            return;
                        }
                        Ambience.toggleMusic(a);
                        MusicService.send(a, MusicService.ACTION_SYNC);
                        forceRefresh();
                    }
                });
                next.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (Ambience.musicNames(a).isEmpty()) {
                            Ui.toast(a, "先在曲库导入音乐");
                            return;
                        }
                        Ambience.nextMusic(a);
                        MusicService.send(a, MusicService.ACTION_SYNC);
                        forceRefresh();
                    }
                });
            } else {
                btnPrev = prev;
                btnPlay = play;
                btnNext = next;
                prev.setContentDescription("上一段");
                play.setContentDescription("播放或暂停");
                next.setContentDescription("下一段");
                prev.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        onPrev();
                    }
                });
                play.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        onPlay();
                    }
                });
                next.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        onNext();
                    }
                });
            }
            ctrl.addView(prev, new LinearLayout.LayoutParams(dp(40), dp(40)));
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(dp(62), dp(62));
            plp.leftMargin = dp(26);
            plp.rightMargin = dp(26);
            ctrl.addView(play, plp);
            ctrl.addView(next, new LinearLayout.LayoutParams(dp(40), dp(40)));
            dock.addView(ctrl, Ui.lpMatchWrap());
            return dock;
        }

        /** 朗读/音乐共用的工具行容器：同一高度、间距与单行 6 槽位。 */
        private LinearLayout buildToolsRow() {
            LinearLayout tools = Ui.row(a);
            tools.setGravity(Gravity.CENTER);
            tools.setMinimumHeight(dp(48));
            LinearLayout.LayoutParams lp = Ui.lpMatchWrap();
            lp.topMargin = dp(2);
            tools.setLayoutParams(lp);
            return tools;
        }

        private TextView ctlCircle(String glyph, int sizeDp, float textSp, boolean primary) {
            TextView t = new TextView(a);
            t.setTextSize(textSp);
            t.setGravity(Gravity.CENTER);
            if (primary) {
                t.setTypeface(Ui.SANS_BOLD);
                t.setTextColor(Ui.isNight() ? 0xFF090B14 : 0xFFFFFFFF);
                t.setBackground(Ui.creamGrad(a, 999));
                t.setElevation(dp(6));
            } else {
                t.setTextColor(Ui.TEXT);
                t.setBackground(Ui.bg(Ui.FILL, 999, a));
            }
            setCtlGlyph(t, glyph, sizeDp >= 60 ? 26 : 18);
            t.setClickable(true);
            t.setFocusable(true);
            return t;
        }

        // ------------------------------------------------------------ music page build

        private View buildMusicPage() {
            LinearLayout page = Ui.col(a);

            page.addView(buildHeroBlock(true), Ui.lpMatchWrap());

            // 唯一可滚动区域：歌词（当前播放行高亮并自动滚动）；点击进入全屏歌词页
            FrameLayout textHost = new FrameLayout(a);
            LinearLayout.LayoutParams thlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            thlp.topMargin = dp(8);
            thlp.bottomMargin = dp(2);
            musicTextScroll = new ScrollView(a);
            musicTextScroll.setVerticalScrollBarEnabled(false);
            musicTextScroll.setVerticalFadingEdgeEnabled(true);
            // 音乐 5 行歌词视窗（上下各 2 行 + 中间当前唱句居中高亮）
            musicTextScroll.setFadingEdgeLength(dp(36));
            musicTextScroll.setFillViewport(false);
            musicTextScroll.setClipChildren(false);
            musicTextScroll.setClipToPadding(false);
            musicLyricTv = Ui.tv(a, "", Math.max(12f, lyricFontSp() - 2f), Ui.TEXT3, false);
            musicLyricTv.setLineSpacing(dp(3), 1.32f);
            musicLyricTv.setLetterSpacing(0.02f);
            musicLyricTv.setGravity(Gravity.CENTER_HORIZONTAL);
            musicLyricTv.setPadding(dp(16), dp(54), dp(16), dp(54));
            musicLyricTv.setClickable(true);
            musicLyricTv.setContentDescription("音乐歌词，轻点打开全屏歌词");
            final View.OnClickListener openLyrics = new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openFullscreenLyrics();
                }
            };
            musicLyricTv.setOnClickListener(openLyrics);
            musicTextScroll.addView(musicLyricTv, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            musicTextScroll.setOnTouchListener(new View.OnTouchListener() {
                @Override
                public boolean onTouch(View v, MotionEvent event) {
                    int act = event.getActionMasked();
                    if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_MOVE) {
                        musicHoldUntil = SystemClock.uptimeMillis() + 4000L;
                    }
                    return false;
                }
            });
            musicTextScroll.setClickable(true);
            musicTextScroll.setFocusable(true);
            musicTextScroll.setOnClickListener(openLyrics);
            FrameLayout.LayoutParams mslp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(170));
            mslp.gravity = Gravity.CENTER_VERTICAL;
            textHost.addView(musicTextScroll, mslp);
            page.addView(textHost, thlp);

            musicTextHint = Ui.tv(a, "", 10.5f, Ui.TEXT3, false);
            musicTextHint.setGravity(Gravity.CENTER);
            musicTextHint.setSingleLine(true);
            musicTextHint.setEllipsize(TextUtils.TruncateAt.END);
            musicTextHint.setPadding(0, dp(4), 0, dp(4));
            musicTextHint.setClickable(true);
            musicTextHint.setFocusable(true);
            musicTextHint.setContentDescription("进入全屏歌词");
            musicTextHint.setOnClickListener(openLyrics);
            page.addView(musicTextHint, Ui.lpMatchWrap());

            // ---- 底部液态玻璃控制舱（与朗读页对称 4 项工具：列表循环 / 定时 / 歌单 / AI 音乐）
            musicPanel = buildDock(true);
            final PlaybackSheets.Changed cb = new PlaybackSheets.Changed() {
                @Override
                public void onChanged() {
                    forceRefresh();
                }
            };
            LinearLayout tools = buildToolsRow();
            tools.addView(modeSwitchBtn(), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            tools.addView(toolBtn("timer", "定时", Ui.BRAND, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    PlaybackSheets.showTimer(a, cb);
                }
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            tools.addView(toolBtn("playlist", "歌单", Ui.BRAND, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    try {
                        a.startActivity(new Intent(a, PlaylistActivity.class));
                    } catch (Throwable t) {
                        Ui.toast(a, "歌单选择暂时无法打开");
                    }
                }
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            tools.addView(toolBtn("sparkle", "AI 音乐", Ui.GOLD, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    AiMusicSheet.showMenu(a, cb);
                }
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            musicPanel.addView(tools, Ui.lpMatchWrap());
            page.addView(musicPanel, Ui.lpMatchWrap());
            return page;
        }

        private float lyricFontSp() {
            try {
                float v = a.getSharedPreferences(Ui.PREFS, Context.MODE_PRIVATE).getFloat("lyric_font_sp", 16f);
                return Math.max(13f, Math.min(22f, v));
            } catch (Throwable ignored) {
                return 16f;
            }
        }

        private void setLyricFontSp(float sp) {
            float clamped = Math.max(13f, Math.min(22f, sp));
            try {
                a.getSharedPreferences(Ui.PREFS, Context.MODE_PRIVATE).edit().putFloat("lyric_font_sp", clamped).apply();
            } catch (Throwable ignored) {
            }
            if (musicLyricTv != null) {
                musicLyricTv.setTextSize(Math.max(12f, clamped - 2f));
            }
        }

        /** 沉浸式全屏歌词视图（点击播放页中间歌词打开；支持自动居中滚动、字号调节与时间偏移校准）。 */
        private void openFullscreenLyrics() {
            final android.app.Dialog d = new android.app.Dialog(a, android.R.style.Theme_DeviceDefault_NoActionBar);
            LinearLayout root = Ui.col(a);
            root.setBackground(Ui.pageBg(a));
            root.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            LinearLayout top = Ui.row(a);
            top.setGravity(Gravity.CENTER_VERTICAL);
            top.setPadding(dp(16), dp(18), dp(16), dp(10));
            FrameLayout back = new FrameLayout(a);
            back.setBackground(Ui.bgStroke(Ui.CARD, 999, Ui.LINE, 0.7f, a));
            back.setClickable(true);
            back.setFocusable(true);
            back.setContentDescription("关闭全屏歌词");
            FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(dp(18), dp(18));
            blp.gravity = Gravity.CENTER;
            back.addView(Ui.icon(a, "down", Ui.TEXT2, 18), blp);
            back.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    try {
                        d.dismiss();
                    } catch (Throwable ignored) {
                    }
                }
            });
            top.addView(back, new LinearLayout.LayoutParams(dp(36), dp(36)));

            LinearLayout titleCol = Ui.col(a);
            titleCol.setGravity(Gravity.CENTER_HORIZONTAL);
            String curTitle = musicTitleTv != null && musicTitleTv.getText() != null ? musicTitleTv.getText().toString() : "全屏歌词";
            TextView tt = Ui.serif(a, curTitle, 16, Ui.TEXT, true);
            tt.setSingleLine(true);
            tt.setEllipsize(TextUtils.TruncateAt.END);
            titleCol.addView(tt);
            String curSub = musicSubTv != null && musicSubTv.getText() != null ? musicSubTv.getText().toString() : "";
            if (curSub.length() > 0) {
                TextView st = Ui.tv(a, curSub, 11, Ui.TEXT3, false);
                st.setSingleLine(true);
                st.setEllipsize(TextUtils.TruncateAt.END);
                titleCol.addView(st);
            }
            LinearLayout.LayoutParams tclp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tclp.leftMargin = dp(8);
            tclp.rightMargin = dp(8);
            top.addView(titleCol, tclp);

            TextView manage = Ui.tv(a, "编辑/匹配", 12, Ui.BRAND, true);
            manage.setPadding(dp(8), dp(6), dp(4), dp(6));
            manage.setClickable(true);
            manage.setFocusable(true);
            manage.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    try {
                        d.dismiss();
                    } catch (Throwable ignored) {
                    }
                    openMusicPage(1);
                }
            });
            top.addView(manage);
            root.addView(top, Ui.lpMatchWrap());

            final ScrollView fsScroll = new ScrollView(a);
            fsScroll.setVerticalScrollBarEnabled(false);
            fsScroll.setVerticalFadingEdgeEnabled(true);
            fsScroll.setFadingEdgeLength(dp(44));
            final TextView fsTv = Ui.tv(a, "", lyricFontSp(), Ui.TEXT2, false);
            fsTv.setLineSpacing(dp(6), 1.48f);
            fsTv.setLetterSpacing(0.025f);
            fsTv.setGravity(Gravity.CENTER_HORIZONTAL);
            fsTv.setPadding(dp(24), dp(80), dp(24), dp(96));
            fsScroll.addView(fsTv, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            final long[] fsHoldUntil = new long[]{0L};
            fsScroll.setOnTouchListener(new View.OnTouchListener() {
                @Override
                public boolean onTouch(View v, MotionEvent event) {
                    int act = event.getActionMasked();
                    if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_MOVE) {
                        fsHoldUntil[0] = SystemClock.uptimeMillis() + 4000L;
                    }
                    return false;
                }
            });
            root.addView(fsScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            // 底部控制条：字号调节（A- / A+）+ 歌词时间准度校准（-0.5s / +0.5s）
            LinearLayout ctrlBar = Ui.row(a);
            ctrlBar.setGravity(Gravity.CENTER_VERTICAL);
            ctrlBar.setBackground(Ui.glass(a, 18));
            ctrlBar.setPadding(dp(12), dp(8), dp(12), dp(8));
            final TextView fontLbl = Ui.tnum(a, Math.round(lyricFontSp()) + "sp", 11.5f, Ui.TEXT2, true);
            fontLbl.setPadding(dp(6), 0, dp(6), 0);
            TextView fontMinus = Ui.tv(a, "A-", 12, Ui.TEXT, true);
            fontMinus.setBackground(Ui.bg(Ui.FILL, 999, a));
            fontMinus.setPadding(dp(10), dp(5), dp(10), dp(5));
            fontMinus.setClickable(true);
            fontMinus.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    float nv = Math.max(13f, lyricFontSp() - 1f);
                    setLyricFontSp(nv);
                    fsTv.setTextSize(nv);
                    fontLbl.setText(Math.round(nv) + "sp");
                }
            });
            TextView fontPlus = Ui.tv(a, "A+", 12, Ui.TEXT, true);
            fontPlus.setBackground(Ui.bg(Ui.FILL, 999, a));
            fontPlus.setPadding(dp(10), dp(5), dp(10), dp(5));
            fontPlus.setClickable(true);
            fontPlus.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    float nv = Math.min(22f, lyricFontSp() + 1f);
                    setLyricFontSp(nv);
                    fsTv.setTextSize(nv);
                    fontLbl.setText(Math.round(nv) + "sp");
                }
            });
            ctrlBar.addView(fontMinus);
            ctrlBar.addView(fontLbl);
            ctrlBar.addView(fontPlus);

            View spGap = new View(a);
            ctrlBar.addView(spGap, new LinearLayout.LayoutParams(0, 1, 1f));

            final String trackNm = shownTrack();
            final TextView offLbl = Ui.tnum(a, "", 11, Ui.TEXT2, true);
            offLbl.setPadding(dp(6), 0, dp(6), 0);
            final Runnable paintOff = new Runnable() {
                @Override
                public void run() {
                    float o = trackNm.length() == 0 ? 0f : Prefs.lrcOffsetSec(a, trackNm);
                    offLbl.setText((o > 0.01f ? "+" : "") + String.format(Locale.US, "%.1fs", o));
                }
            };
            paintOff.run();
            TextView offMinus = Ui.tv(a, "-0.5s", 11.5f, Ui.TEXT, true);
            offMinus.setBackground(Ui.bg(Ui.FILL, 999, a));
            offMinus.setPadding(dp(9), dp(5), dp(9), dp(5));
            offMinus.setClickable(true);
            offMinus.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (trackNm.length() == 0) {
                        return;
                    }
                    float nv = Math.max(-15f, Prefs.lrcOffsetSec(a, trackNm) - 0.5f);
                    Prefs.setLrcOffsetSec(a, trackNm, nv);
                    musicKey = "";
                    paintOff.run();
                    forceRefresh();
                }
            });
            TextView offPlus = Ui.tv(a, "+0.5s", 11.5f, Ui.TEXT, true);
            offPlus.setBackground(Ui.bg(Ui.FILL, 999, a));
            offPlus.setPadding(dp(9), dp(5), dp(9), dp(5));
            offPlus.setClickable(true);
            offPlus.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (trackNm.length() == 0) {
                        return;
                    }
                    float nv = Math.min(15f, Prefs.lrcOffsetSec(a, trackNm) + 0.5f);
                    Prefs.setLrcOffsetSec(a, trackNm, nv);
                    musicKey = "";
                    paintOff.run();
                    forceRefresh();
                }
            });
            ctrlBar.addView(offMinus);
            ctrlBar.addView(offLbl);
            ctrlBar.addView(offPlus);
            LinearLayout.LayoutParams cblp = Ui.lpMatchWrap();
            cblp.setMargins(dp(16), dp(6), dp(16), dp(18));
            root.addView(ctrlBar, cblp);

            final int[] lastFsLine = new int[]{-2};
            final Runnable syncFs = new Runnable() {
                @Override
                public void run() {
                    if (!d.isShowing()) {
                        return;
                    }
                    if (musicLyricTv != null && musicLyricTv.getText() != null && musicLyricTv.getText().length() > 0) {
                        fsTv.setText(musicLyricTv.getText());
                        if (musicActiveLine != lastFsLine[0] && musicActiveLine >= 0
                                && musicLineStarts != null && musicActiveLine < musicLineStarts.length
                                && SystemClock.uptimeMillis() >= fsHoldUntil[0]) {
                            lastFsLine[0] = musicActiveLine;
                            final int off = musicLineStarts[musicActiveLine];
                            fsScroll.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (fsTv.getLayout() == null) {
                                        return;
                                    }
                                    int o = Math.max(0, Math.min(off, fsTv.length()));
                                    int line = fsTv.getLayout().getLineForOffset(o);
                                    int lineCenter = fsTv.getPaddingTop()
                                            + (fsTv.getLayout().getLineTop(line) + fsTv.getLayout().getLineBottom(line)) / 2;
                                    fsScroll.smoothScrollTo(0, Math.max(0, lineCenter - fsScroll.getHeight() / 2));
                                }
                            });
                        }
                    } else {
                        fsTv.setText("暂无歌词\n\n点击右上角「编辑/匹配」导入或联网匹配 .lrc 歌词");
                    }
                    handler.postDelayed(this, 180L);
                }
            };
            d.setContentView(root);
            if (d.getWindow() != null) {
                d.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            }
            d.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
                @Override
                public void onDismiss(android.content.DialogInterface dialog) {
                    handler.removeCallbacks(syncFs);
                }
            });
            d.show();
            syncFs.run();
        }

        private LinearLayout toolBtn(String glyph, String label, int tint, View.OnClickListener l) {
            LinearLayout col = Ui.col(a);
            col.setGravity(Gravity.CENTER);
            col.setPadding(dp(2), dp(5), dp(2), dp(5));
            col.setClickable(true);
            col.setFocusable(true);
            col.setContentDescription(label);
            // v5：按工具语义使用 69 枚双色矢量图标（ic_nomi_*），不再使用字符 glyph
            String iconName = "more";
            if ("目录".equals(label)) {
                iconName = "chapters";
            } else if ("模式".equals(label)) {
                iconName = "roles";
            } else if ("声线".equals(label)) {
                iconName = "voice";
            } else if ("混音".equals(label)) {
                iconName = "mixer";
            } else if ("定时".equals(label)) {
                iconName = "timer";
            } else if (label != null && label.startsWith("AI 音乐")) {
                iconName = "sparkle";
            } else if ("歌单".equals(label)) {
                iconName = "playlist";
            } else if ("曲库".equals(label)) {
                iconName = "music";
            } else if ("歌词".equals(label)) {
                iconName = "lyrics";
            }
            col.addView(Ui.icon(a, iconName, tint, 20));
            TextView lb = Ui.tv(a, label, 10.5f, tint == Ui.GOLD ? Ui.GOLD : Ui.TEXT2, false);
            lb.setGravity(Gravity.CENTER);
            lb.setSingleLine(true);
            lb.setPadding(0, dp(3), 0, 0);
            col.addView(lb);
            if ("定时".equals(label)) {
                // 朗读页与音乐页各有一个「定时」按钮，两个都要跟随倒计时刷新
                timerLabels.add(lb);
            }
            col.setOnClickListener(l);
            return col;
        }

        /** 单个播放方式按钮：显示当前方式，点击按 列表循环 → 单曲循环 → 顺序播放 → 随机播放 轮换。 */
        private LinearLayout modeSwitchBtn() {
            LinearLayout col = Ui.col(a);
            col.setGravity(Gravity.CENTER);
            col.setPadding(dp(2), dp(5), dp(2), dp(5));
            col.setClickable(true);
            col.setFocusable(true);
            col.setContentDescription("切换播放方式");
            col.addView(Ui.icon(a, "playlist", Ui.BRAND, 18));
            musicModeLabel = Ui.tv(a, Ambience.musicPlayModeLabel(a), 10.5f, Ui.TEXT2, false);
            musicModeLabel.setGravity(Gravity.CENTER);
            musicModeLabel.setSingleLine(true);
            musicModeLabel.setPadding(0, dp(3), 0, 0);
            col.addView(musicModeLabel);
            col.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    String[] modes = Ambience.MUSIC_MODES;
                    String cur = Prefs.musicPlayMode(a);
                    int idx = 0;
                    for (int i = 0; i < modes.length; i++) {
                        if (modes[i].equals(cur)) {
                            idx = i;
                            break;
                        }
                    }
                    int next = (idx + 1) % modes.length;
                    Prefs.setMusicPlayMode(a, modes[next]);
                    Ambience.applyMusicPlayMode(a);
                    Ui.toast(a, "播放方式：" + Ambience.MUSIC_MODE_LABELS[next]);
                    forceRefresh();
                }
            });
            return col;
        }

        private void openSettingsPage() {
            try {
                a.startActivity(new Intent(a, PlaybackSettingsActivity.class));
            } catch (Throwable t) {
                Ui.toast(a, "播放设置暂时无法打开");
            }
        }

        private void openMusicPage(int tab) {
            try {
                Intent i = new Intent(a, MusicActivity.class);
                i.putExtra(MusicActivity.EXTRA_TAB, tab);
                // 通过 `...` 进入时复用已有的音乐页并显式切到目标分段（歌曲信息 / 歌词），
                // 修复「歌词页无法过渡到歌曲信息页」的问题。
                i.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                a.startActivity(i);
            } catch (Throwable t) {
                Ui.toast(a, "音乐页暂时无法打开");
            }
        }

        private void openBookReader() {
            if (host == null) {
                return;
            }
            if (isLoaded() && !ScriptBuilder.MODE_READ.equals(ScriptBuilder.normalizeMode(PlaybackService.stateMode))) {
                Ui.toast(a, "当前模式仅显示正在朗读的这一句，整理后的文稿保存在本机缓存中");
                return;
            }
            String bid = isLoaded() ? PlaybackService.stateBookId : candidateId();
            if (bid == null || Library.get(a, bid) == null) {
                return;
            }
            host.openReader(bid);
        }

        /** Switch the narration mode from the chips in the control panel (works even without an active service). */
        private void switchMode(final String md) {
            final String bid = isLoaded() ? PlaybackService.stateBookId : candidateId();
            if (bid == null || bid.length() == 0 || Library.get(a, bid) == null) {
                Ui.toast(a, "先在「资产」里选一本书");
                return;
            }
            final String cur = isLoaded() ? PlaybackService.stateMode : Prefs.lastPlayMode(a);
            if (md.equals(cur) && isLoaded() && PlaybackService.statePlaying) {
                Ui.toast(a, "当前已是「" + ScriptBuilder.modeLabel(md) + "」");
                return;
            }
            PlaybackSheets.gateMode(a, bid, md, new Runnable() {
                @Override
                public void run() {
                    int ch = isLoaded() ? PlaybackService.stateChapter : Prefs.lastPlayChapter(a);
                    int sg = isLoaded() && md.equals(cur) ? PlaybackService.stateSeg : 0;
                    PlaybackService.play(a, bid, Math.max(0, ch), md, Math.max(0, sg));
                    Prefs.setLastMode(a, md);
                    Ui.toast(a, "已切换为「" + ScriptBuilder.modeLabel(md) + "」 · " + ScriptBuilder.modeHint(md));
                    forceRefresh();
                }
            });
        }

        // ------------------------------------------------------------ actions

        private boolean isLoaded() {
            return PlaybackService.stateScript != null && PlaybackService.stateBookId != null
                    && PlaybackService.stateBookId.length() > 0;
        }

        private String candidateId() {
            if (isLoaded()) {
                return PlaybackService.stateBookId;
            }
            try {
                String last = Prefs.lastBookId(a);
                if (last != null && last.length() > 0 && Library.get(a, last) != null) {
                    return last;
                }
                List<Library.Book> bs = Library.list(a);
                if (bs != null && !bs.isEmpty()) {
                    return bs.get(0).id;
                }
            } catch (Throwable ignored) {
            }
            return null;
        }

        private void resumeCandidate() {
            String id = candidateId();
            if (id == null || Library.get(a, id) == null) {
                Ui.toast(a, "还没有可朗读的书：先到「资产」导入书籍，或去「发现」加入公版书");
                host.goToShelf();
                return;
            }
            int ch = 0;
            int sg = 0;
            String mode = "";
            try {
                if (id.equals(Prefs.lastBookId(a))) {
                    ch = Prefs.lastPlayChapter(a);
                    sg = Prefs.lastPlaySeg(a);
                    mode = Prefs.lastPlayMode(a);
                }
                if (mode == null || mode.length() == 0) {
                    mode = Prefs.lastMode(a);
                }
                if (mode == null || mode.length() == 0) {
                    mode = ScriptBuilder.MODE_READ;
                }
            } catch (Throwable ignored) {
                mode = ScriptBuilder.MODE_READ;
            }
            PlaybackService.play(a, id, Math.max(0, ch), mode, Math.max(0, sg));
            forceRefresh();
        }

        private void onPlay() {
            if (isLoaded()) {
                PlaybackService svc = PlaybackService.get();
                if (svc != null) {
                    svc.togglePause();
                } else {
                    PlaybackService.play(a, PlaybackService.stateBookId, PlaybackService.stateChapter,
                            PlaybackService.stateMode, PlaybackService.stateSeg);
                }
                forceRefresh();
            } else {
                resumeCandidate();
            }
        }

        private void onPrev() {
            if (isLoaded()) {
                PlaybackService svc = PlaybackService.get();
                if (svc != null) {
                    svc.prevSeg();
                    forceRefresh();
                    return;
                }
            }
            resumeCandidate();
        }

        private void onNext() {
            if (isLoaded()) {
                PlaybackService svc = PlaybackService.get();
                if (svc != null) {
                    svc.nextSeg();
                    forceRefresh();
                    return;
                }
            }
            resumeCandidate();
        }

        // ------------------------------------------------------------ refresh

        private String fmtSpeed(float v) {
            return String.format(Locale.US, "%.2f", v);
        }

        private void refresh() {
            if (panel == null || pager == null || musicPanel == null) {
                return;
            }
            refreshBook();
            refreshMusic();
            refreshChrome();
        }

        // ---- book page

        private void refreshBook() {
            boolean loaded = isLoaded();
            Library.Book book = null;
            String title;
            String author = "";
            String voice = PlaybackSheets.currentVoiceLabel(a);
            String statusWord;
            String sub;
            int seg = -1;
            int count = 0;
            String bookId = "";

            if (loaded) {
                bookId = PlaybackService.stateBookId;
                book = Library.get(a, bookId);
                title = PlaybackService.stateBookTitle != null && PlaybackService.stateBookTitle.length() > 0
                        ? PlaybackService.stateBookTitle : (book == null ? "未命名" : book.title);
                author = book == null ? "" : (book.author == null ? "" : book.author);
                seg = Math.max(0, PlaybackService.stateSeg);
                count = Math.max(PlaybackService.stateSegCount, PlaybackService.stateScript == null ? 0 : PlaybackService.stateScript.segs.size());
                if (count <= 0) {
                    count = 1;
                }
                if (PlaybackService.statePlaying) {
                    statusWord = "正在朗读";
                } else if (PlaybackService.statePreparing) {
                    statusWord = "正在准备";
                } else if (PlaybackService.statePaused) {
                    statusWord = "已暂停";
                } else {
                    statusWord = "已停止";
                }
                sub = ScriptBuilder.modeLabel(PlaybackService.stateMode) + " · " + voice
                        + " · 语速 " + fmtSpeed(Prefs.playbackSpeed(a)) + "×";
            } else {
                String cid = candidateId();
                if (cid != null) {
                    book = Library.get(a, cid);
                }
                if (book != null) {
                    title = book.title == null || book.title.length() == 0 ? "未命名" : book.title;
                    author = book.author == null ? "" : book.author;
                    boolean listened = book.lastChapter > 0 || book.lastSeg > 0;
                    statusWord = "待开始";
                    sub = listened
                            ? "点击播放，从第 " + (book.lastChapter + 1) + " 章 · 第 " + (book.lastSeg + 1) + " 段继续"
                            : "点击播放，开始第一晚的朗读";
                } else {
                    title = "还没有在听的书";
                    author = "";
                    statusWord = "待开始";
                    sub = "去「资产」导入书籍，或从「发现」加入公版书";
                }
            }

            bookStatusWord = statusWord;
            bookStatusVoice = voice;
            bookIsPlaying = loaded && PlaybackService.statePlaying;

            titleTv.setText(title);
            subTv.setText(sub);

            // cover
            java.io.File coverFile = book == null ? null : Library.coverFile(a, book.id);
            String newCoverKey = title + "|" + author + "|" + (book == null ? "empty" : book.id) + "|"
                    + (coverFile == null ? "" : coverFile.lastModified() + ":" + coverFile.length()) + "|" + Ui.isNight();
            if (!newCoverKey.equals(coverKey)) {
                coverKey = newCoverKey;
                coverBox.removeAllViews();
                View cover = Ui.bookCover(a, book == null ? "诺眠" : title, author, COVER_SIZE_DP, COVER_SIZE_DP, 24, coverFile);
                coverBox.addView(cover, new FrameLayout.LayoutParams(dp(COVER_SIZE_DP), dp(COVER_SIZE_DP)));
                coverBox.setElevation(dp(8));
            }
            bookTint = Ui.COVER_GRADS[Ui.coverIndex(book == null ? "诺眠" : title)][0];

            // text area
            String cid = loaded ? bookId : candidateId();
            String textKey;
            if (loaded) {
                ScriptBuilder.ChapterScript sc = PlaybackService.stateScript;
                int size = sc == null || sc.segs == null ? 0 : sc.segs.size();
                int firstHash = size > 0 && sc.segs.get(0).text != null ? sc.segs.get(0).text.hashCode() : 0;
                int lastHash = size > 0 && sc.segs.get(size - 1).text != null ? sc.segs.get(size - 1).text.hashCode() : 0;
                textKey = "L|" + bookId + "|" + PlaybackService.stateMode + "|" + size + "|" + firstHash + "|" + lastHash
                        + "|" + (Prefs.showOriginalText(a) ? "1" : "0") + "|" + Ui.isNight();
            } else {
                textKey = "I|" + (cid == null ? "none" : cid) + "|" + title + "|" + Ui.isNight();
            }
            if (!textKey.equals(bookTextKey)) {
                bookTextKey = textKey;
                rebuildBookText(loaded, cid, title);
            }
            if (loaded) {
                updateBookHighlight(seg);
            }
            if (bookTextHint != null) {
                boolean priv = loaded && !ScriptBuilder.MODE_READ.equals(ScriptBuilder.normalizeMode(PlaybackService.stateMode));
                String hint = loaded
                        ? (priv ? "隐私保护 · 仅显示当前正在朗读的这一句" : "上下滑动看更多 · 轻点文字进入看书朗读 ›")
                        : "上下滑动看更多 · 轻点上方提示开始播放";
                if (!hint.equals(bookTextHint.getText().toString())) {
                    bookTextHint.setText(hint);
                }
                bookTextHint.setClickable(!priv);
            }

            // seek + times
            filling = true;
            if (loaded) {
                segBar.setEnabled(true);
                segBar.setAlpha(1f);
                int max = Math.max(1, count - 1);
                if (max != lastMax) {
                    lastMax = max;
                    segBar.setMax(max);
                }
                if (!dragging) {
                    segBar.setProgress(Math.max(0, Math.min(max, seg)));
                }
                timeLeft.setText(String.format(Locale.US, "%02d / %02d", Math.min(count, seg + 1), count));
                timeRight.setText("共 " + count + " 段");
            } else {
                segBar.setEnabled(false);
                segBar.setAlpha(0.35f);
                lastMax = 1;
                segBar.setMax(1);
                segBar.setProgress(0);
                timeLeft.setText("-- / --");
                timeRight.setText("未开始");
            }
            filling = false;

            // play glyph
            String g = loaded ? (PlaybackService.statePlaying ? "Ⅱ" : (PlaybackService.statePreparing ? "…" : "▶")) : "▶";
            setCtlGlyph(btnPlay, g, 26);
            btnPlay.setContentDescription(loaded && PlaybackService.statePlaying ? "暂停" : "播放");
            btnPrev.setAlpha(loaded ? 1f : 0.55f);
            btnNext.setAlpha(loaded ? 1f : 0.55f);

            // mode chips: highlight the active narration mode
            String curMode = loaded ? PlaybackService.stateMode : Prefs.lastPlayMode(a);
            if (curMode == null || curMode.length() == 0) {
                curMode = Prefs.lastMode(a);
            }
            for (int i = 0; i < modeChips.length; i++) {
                TextView chip = modeChips[i];
                if (chip == null) {
                    continue;
                }
                boolean on = ScriptBuilder.MODES[i].equals(curMode);
                Object tag = chip.getTag();
                if (tag == null || ((Boolean) tag) != on) {
                    chip.setTag(on);
                    chip.setTextColor(on ? Ui.BRAND_INK : Ui.TEXT2);
                    chip.setTypeface(on ? Ui.SANS_BOLD : Ui.SANS);
                    chip.setBackground(on ? Ui.bg(Ui.BRAND, 999, a) : Ui.bg(Ui.CARD, 999, a));
                    chip.setElevation(on ? 0 : dp(1));
                }
                chip.setAlpha(loaded ? 1f : 0.72f);
            }

            // timer labels（朗读页 + 音乐页）
            for (int ti = 0; ti < timerLabels.size(); ti++) {
                TextView tl = timerLabels.get(ti);
                if (tl == null) {
                    continue;
                }
                try {
                    if (SleepTimer.active()) {
                        tl.setText(SleepTimer.format(SleepTimer.remainingMs()));
                        tl.setTextColor(Ui.BRAND);
                    } else {
                        tl.setText("定时");
                        tl.setTextColor(Ui.TEXT2);
                    }
                } catch (Throwable ignored) {
                    tl.setText("定时");
                }
            }
        }

        private void rebuildBookText(boolean loaded, String cid, String title) {
            bookEmptyBox.removeAllViews();
            bookSpannable = null;
            bookOffsets = new int[0];
            bookHL = null;
            lastBookSeg = -2;
            bookTextView.setGravity(Gravity.CENTER_HORIZONTAL);
            bookTextView.setTextColor(Ui.TEXT3);
            bookTextView.setTextSize(14.5f);
            bookTextView.setText("");
            bookTextScroll.scrollTo(0, 0);

            if (!loaded) {
                bookEmptyBox.setVisibility(View.VISIBLE);
                bookTextScroll.setVisibility(View.GONE);
                boolean has = cid != null;
                String tipText = has ? "轻点播放，从上次停下的地方继续" : "去「资产」导入书籍，或到「发现」加入公版书 ›";
                TextView tip = Ui.tv(a, tipText, 14.5f, Ui.BRAND, true);
                tip.setGravity(Gravity.CENTER);
                tip.setPadding(dp(10), dp(8), dp(10), dp(8));
                tip.setBackground(Ui.bg(Ui.BRAND_SOFT, 999, a));
                tip.setClickable(true);
                tip.setFocusable(true);
                tip.setContentDescription(has ? "开始播放" : "去资产页");
                tip.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (candidateId() != null) {
                            resumeCandidate();
                        } else if (host != null) {
                            host.goToShelf();
                        }
                    }
                });
                bookEmptyBox.addView(tip, Ui.lpWrap());
                String noteText = has
                        ? "声线、混音与定时都在下方工具行；右上角「⋯」可打开完整播放设置。左右滑动可切到音乐播放页。"
                        : "支持 EPUB / TXT 书籍与本地音频；进度与书签只保存在本机。左右滑动可切到音乐播放页。";
                TextView note = Ui.tv(a, noteText, 11.5f, Ui.TEXT3, false);
                note.setGravity(Gravity.CENTER);
                note.setLineSpacing(dp(2), 1.5f);
                note.setPadding(dp(10), dp(8), dp(10), dp(2));
                bookEmptyBox.addView(note, Ui.lpMatchWrap());
                return;
            }

            bookEmptyBox.setVisibility(View.GONE);
            bookTextScroll.setVisibility(View.VISIBLE);
            ScriptBuilder.ChapterScript sc = PlaybackService.stateScript;
            if (sc == null || sc.segs == null || sc.segs.isEmpty()) {
                bookTextView.setText("正在准备这一章的朗读脚本…");
                return;
            }
            if (!Prefs.showOriginalText(a)) {
                bookTextView.setText("朗读时显示原文已关闭\n可在「播放设置 → 本篇」重新开启");
                return;
            }
            // v1.2 隐私保护：除通读外，AI 整理后的朗读文本属于隐私内容，
            // 模式界面只能查看当前正在朗读的那一句（不能上滑/点击查看完整文稿）。
            String modeNow = ScriptBuilder.normalizeMode(PlaybackService.stateMode);
            if (!ScriptBuilder.MODE_READ.equals(modeNow)) {
                renderPrivateSentence(Math.max(0, Math.min(sc.segs.size() - 1, PlaybackService.stateSeg)));
                return;
            }
            SpannableStringBuilder sb = new SpannableStringBuilder();
            int n = sc.segs.size();
            int[] offs = new int[n + 1];
            for (int i = 0; i < n; i++) {
                ScriptBuilder.Seg s = sc.segs.get(i);
                if (i > 0 && s.newPara) {
                    sb.append("\n");
                }
                offs[i] = sb.length();
                String text = s.text == null ? "" : s.text.trim();
                if (text.length() == 0) {
                    text = "……";
                }
                sb.append(text);
                sb.append("\n");
            }
            offs[n] = sb.length();
            bookSpannable = sb;
            bookOffsets = offs;
            bookTextView.setText(bookSpannable);
        }

        /**
         * v1.2 非通读模式（扮演读书 / 说书 / 哄睡故事）的隐私展示：仅显示当前正在朗读的这一句，
         * 不渲染整章整理文稿，也禁止通过上滑或点击进入查看完整改编文本。
         */
        private void renderPrivateSentence(int seg) {
            ScriptBuilder.ChapterScript sc = PlaybackService.stateScript;
            if (sc == null || sc.segs == null || sc.segs.isEmpty()) {
                bookTextView.setText("正在准备当前句…");
                return;
            }
            int idx = Math.max(0, Math.min(sc.segs.size() - 1, seg));
            ScriptBuilder.Seg s = sc.segs.get(idx);
            String text = s == null || s.text == null ? "" : s.text.trim();
            if (text.length() == 0) {
                text = "……";
            }
            bookSpannable = null;
            bookOffsets = new int[0];
            bookHL = null;
            lastBookSeg = idx;
            SpannableStringBuilder sb = new SpannableStringBuilder(text);
            int en = sb.length();
            if (en > 0) {
                sb.setSpan(new ForegroundColorSpan(Ui.TEXT), 0, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new StyleSpan(Typeface.BOLD), 0, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            bookTextView.setText(sb);
            bookTextScroll.scrollTo(0, 0);
        }

        private void updateBookHighlight(int seg) {
            String modeNow = ScriptBuilder.normalizeMode(PlaybackService.stateMode);
            if (!ScriptBuilder.MODE_READ.equals(modeNow)) {
                int cur = seg < 0 ? 0 : seg;
                if (cur != lastBookSeg) {
                    renderPrivateSentence(cur);
                }
                return;
            }
            if (bookSpannable == null || bookOffsets == null || bookOffsets.length < 2) {
                return;
            }
            int n = bookOffsets.length - 1;
            int cur = seg < 0 ? -1 : Math.max(0, Math.min(n - 1, seg));
            if (cur == lastBookSeg) {
                return;
            }
            lastBookSeg = cur;
            if (bookHL != null) {
                for (int i = 0; i < bookHL.length; i++) {
                    bookSpannable.removeSpan(bookHL[i]);
                }
                bookHL = null;
            }
            if (cur >= 0) {
                int st = bookOffsets[cur];
                int en = Math.min(bookOffsets[cur + 1], bookSpannable.length());
                if (st < en) {
                    ForegroundColorSpan fg = new ForegroundColorSpan(Ui.TEXT);
                    StyleSpan bold = new StyleSpan(Typeface.BOLD);
                    RelativeSizeSpan rs = new RelativeSizeSpan(1.12f);
                    bookSpannable.setSpan(fg, st, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    bookSpannable.setSpan(bold, st, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    bookSpannable.setSpan(rs, st, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    bookHL = new Object[]{fg, bold, rs};
                }
            }
            bookTextView.setText(bookSpannable);
            if (cur >= 0 && SystemClock.uptimeMillis() >= bookHoldUntil) {
                final int st = bookOffsets[cur];
                bookTextScroll.post(new Runnable() {
                    @Override
                    public void run() {
                        if (bookSpannable == null || bookTextView.getLayout() == null) {
                            return;
                        }
                        int off = Math.max(0, Math.min(st, bookTextView.length()));
                        int line = bookTextView.getLayout().getLineForOffset(off);
                        int lineCenter = bookTextView.getPaddingTop()
                                + (bookTextView.getLayout().getLineTop(line) + bookTextView.getLayout().getLineBottom(line)) / 2;
                        int y = lineCenter - bookTextScroll.getHeight() / 2;
                        bookTextScroll.smoothScrollTo(0, Math.max(0, y));
                    }
                });
            }
        }

        // ---- music page

        /** The track the music page describes: what is loaded, else the last selected, else the first in the library. */
        private String shownTrack() {
            File dir = Library.musicDir(a);
            String n = Ambience.currentMusicName();
            if (n != null && n.length() > 0 && new File(dir, n).isFile()) {
                return n;
            }
            String t = Prefs.musicTrack(a);
            if (t != null && t.length() > 0 && new File(dir, t).isFile()) {
                return t;
            }
            List<String> names = Ambience.musicNames(a);
            if (!names.isEmpty()) {
                return names.get(0);
            }
            return "";
        }

        private int musicDur() {
            int dur = Ambience.musicDuration();
            if (dur <= 0 && musicMeta != null) {
                dur = musicMeta.durationMs;
            }
            return dur;
        }

        private void refreshMusic() {
            String nm = shownTrack();
            String key = musicKeyFor(nm);
            if (!key.equals(musicKey)) {
                musicKey = key;
                loadMusicTrack(nm);
            }
            boolean playing = Ambience.musicPlaying();
            boolean paused = Ambience.isMusicPaused();
            musicIsPlaying = playing;
            musicStatusWord = playing ? "正在播放" : (paused ? "已暂停" : "未播放");
            String g = playing ? "Ⅱ" : "▶";
            setCtlGlyph(musicPlay, g, 26);
            musicPlay.setContentDescription(playing ? "暂停音乐" : "播放音乐");

            int dur = musicDur();
            int pos = Math.max(0, Ambience.musicPosition());
            if (nm.length() > 0 && dur > 0) {
                musicPosBar.setEnabled(true);
                if (!musicDragging) {
                    int p = (int) Math.max(0, Math.min(1000L, 1000L * Math.min(pos, dur) / dur));
                    if (p != lastMusicProg) {
                        lastMusicProg = p;
                        musicPosBar.setProgress(p);
                    }
                    musicPosLabel.setText(MusicMeta.formatDuration(Math.min(pos, dur)));
                    musicDurLabel.setText(MusicMeta.formatDuration(dur));
                }
            } else {
                lastMusicProg = -1;
                musicPosBar.setEnabled(false);
                if (!musicDragging) {
                    musicPosBar.setProgress(0);
                    musicPosLabel.setText("0:00");
                    musicDurLabel.setText("0:00");
                }
            }

            // play-mode button label
            if (musicModeLabel != null) {
                String modeLabel = Ambience.musicPlayModeLabel(a);
                if (!modeLabel.equals(musicModeLabel.getText().toString())) {
                    musicModeLabel.setText(modeLabel);
                }
            }

            if (musicLyricTv != null) {
                float curSp = lyricFontSp();
                if (Math.abs(curSp - lastAppliedLyricSp) > 0.01f) {
                    lastAppliedLyricSp = curSp;
                    musicLyricTv.setTextSize(Math.max(12f, curSp - 2f));
                }
            }
            updateMusicHighlight(pos, playing || paused);
        }

        /** Auto / manual online lyric match; on success the .lrc appears and musicKeyFor() reloads lyrics. */
        private void requestOnlineLrc(final String nm, final boolean force) {
            if (nm == null || nm.length() == 0) {
                return;
            }
            if (!force && LrcFinder.wasAttempted(nm)) {
                return;
            }
            LrcFinder.findAndSave(a, nm, force, new LrcFinder.Callback() {
                @Override
                public void onDone(File lrc, String source, String message) {
                    if (lrc != null) {
                        Ui.toast(a, "已匹配歌词：" + lrc.getName() + (source != null && source.length() > 0 ? "（" + source + "）" : ""));
                        forceRefresh();
                    } else {
                        if (!force && message != null && !message.contains("未找到") && !message.contains("已有")) {
                            LrcFinder.forget(nm);
                        }
                        if (force) {
                            Ui.toast(a, "未找到匹配歌词" + (message != null && message.length() > 0 ? "：" + message : ""));
                        }
                    }
                }
            });
        }

        /** Track + sidecar .lrc stamp, so importing / replacing an .lrc refreshes the lyrics right away. */
        private String musicKeyFor(String nm) {
            if (nm == null || nm.length() == 0) {
                return "";
            }
            try {
                String off = String.valueOf(Prefs.lrcOffsetSec(a, nm));
                File lrc = MusicMeta.findLrc(new File(Library.musicDir(a), nm));
                if (lrc != null && lrc.isFile()) {
                    return nm + "|" + off + "|" + lrc.getName() + "|" + lrc.length() + "|" + lrc.lastModified();
                }
                return nm + "|" + off;
            } catch (Throwable ignored) {
            }
            return nm;
        }

        private void loadMusicTrack(String nm) {
            if (musicLyricTv == null) {
                return;
            }
            musicActiveLine = -2;
            musicSpannable = null;
            musicLineStarts = new int[0];
            musicHL = null;
            musicLyrics = null;
            musicMeta = null;
            lastMusicProg = -1;
            musicTextScroll.scrollTo(0, 0);
            musicLyricTv.setTextColor(Ui.TEXT3);
            musicLyricTv.setTextSize(14.5f);

            if (nm.length() == 0) {
                musicDisplayTitle = "还没有本地音乐";
                musicTitleTv.setText(musicDisplayTitle);
                musicSubTv.setText("到曲库导入 mp3 / m4a / wav / flac");
                int[] grad = Ui.COVER_GRADS[Ui.coverIndex("nomi-music") % Ui.COVER_GRADS.length];
                musicTint = grad[0];
                musicCoverIv.setVisibility(View.GONE);
                musicCoverIv.setImageDrawable(null);
                musicCoverGlyph.setVisibility(View.VISIBLE);
                musicCoverLabel.setVisibility(View.GONE);
                musicCoverBox.setBackground(Ui.bgGradient(grad[0], grad[1], 24, a));
                musicLyricTv.setText("曲库还没有音乐\n\n点右上角「⋯」进入音乐页，在「歌词·曲库」导入本机音频（mp3 / m4a / wav / flac），\n再到「资产」点击这首歌导入对应的 .lrc 歌词，即可在这里看到同步歌词。");
                musicTextHint.setText("上下滑动歌词 · 轻点进入全屏歌词 / 导入音乐");
                return;
            }

            MusicMeta.Meta m = MusicMeta.read(a, nm);
            musicMeta = m;
            String t = m.title == null || m.title.trim().length() == 0 ? nm : m.title.trim();
            musicDisplayTitle = t;
            musicTitleTv.setText(t);
            String sub = joinDot(m.artist, m.album);
            musicSubTv.setText(sub.length() == 0 ? "未知歌手 · 未知专辑" : sub);
            int[] grad = Ui.COVER_GRADS[Ui.coverIndex(nm) % Ui.COVER_GRADS.length];
            musicTint = grad[0];
            if (m.cover != null) {
                musicCoverBox.setBackground(Ui.bg(Ui.CARD, 24, a));
                musicCoverIv.setImageBitmap(m.cover);
                musicCoverIv.setVisibility(View.VISIBLE);
                musicCoverGlyph.setVisibility(View.GONE);
                musicCoverLabel.setVisibility(View.GONE);
            } else {
                musicCoverIv.setImageDrawable(null);
                musicCoverIv.setVisibility(View.GONE);
                musicCoverBox.setBackground(Ui.bgGradient(grad[0], grad[1], 24, a));
                musicCoverGlyph.setVisibility(View.VISIBLE);
                musicCoverLabel.setText(t);
                musicCoverLabel.setVisibility(View.VISIBLE);
            }

            MusicMeta.Lyrics ly = MusicMeta.lyrics(a, nm);
            musicLyrics = ly;
            if (ly.isEmpty()) {
                musicLyricTv.setText("暂无歌词\n\n轻点这里进入音乐页「歌词·曲库」，点击「联网匹配歌词」后才会联网检索（按歌名 / 歌手双向匹配并保存为同名 .lrc 仅供本机显示）；\n也可以导入本地 .lrc 歌词文件或手动编辑歌词。\n歌词版权归原权利人所有；第三方兜底来源默认关闭，可在「歌词匹配与第三方来源说明」中查看并主动启用。");
                musicTextHint.setText("暂无歌词 · 轻点进入音乐页手动联网匹配 / 导入 / 编辑歌词");
                // v1.2: 联网匹配只能由用户主动触发，这里不再自动请求。
                return;
            }
            if (!ly.synced || ly.lines.isEmpty()) {
                String raw = ly.raw == null ? "" : ly.raw.trim();
                musicLyricTv.setText(raw.length() == 0 ? "（纯音乐 / 暂无歌词）" : raw);
                musicTextHint.setText("纯文本歌词（无时间轴）");
                return;
            }
            SpannableStringBuilder sb = new SpannableStringBuilder();
            int sz = ly.lines.size();
            int[] starts = new int[sz];
            for (int i = 0; i < sz; i++) {
                String line = ly.lines.get(i).text;
                if (line == null) {
                    line = "";
                }
                starts[i] = sb.length();
                sb.append(line.length() == 0 ? "♪" : line);
                if (i < sz - 1) {
                    sb.append("\n");
                }
            }
            musicSpannable = sb;
            musicLineStarts = starts;
            musicLyricTv.setText(sb);
            float off = Prefs.lrcOffsetSec(a, nm);
            musicTextHint.setText("歌词来源：" + (ly.source == null || ly.source.length() == 0 ? "本地歌词" : ly.source)
                    + (ly.synced ? " · 跟随播放高亮" : "")
                    + (Math.abs(off) > 0.001f ? " · 偏移 " + (off > 0 ? "+" : "") + String.format(Locale.US, "%.1f", off) + "s" : "")
                    + " · 轻点全屏歌词");
        }

        private void updateMusicHighlight(int pos, boolean active) {
            if (musicSpannable == null || musicLineStarts == null || musicLineStarts.length == 0
                    || musicLyrics == null || !musicLyrics.synced) {
                return;
            }
            int idx = musicLyrics.indexAt(pos);
            boolean sweep = wordSweepEnabled();
            boolean lineChanged = (idx != musicActiveLine);
            if (!lineChanged && (!sweep || !active || idx < 0)) {
                return;
            }
            int old = musicActiveLine;
            if (idx >= 0 && idx < musicLineStarts.length) {
                int st = musicLineStarts[idx];
                int en = idx + 1 < musicLineStarts.length ? musicLineStarts[idx + 1] - 1 : musicSpannable.length();
                if (en <= st) {
                    en = Math.min(musicSpannable.length(), st + 1);
                }
                en = Math.min(en, musicSpannable.length());
                int lineLen = Math.max(0, en - st);
                int lit = lineLen;
                if (sweep && lineLen > 1 && idx < musicLyrics.lines.size()) {
                    int startMs = musicLyrics.lines.get(idx).timeMs;
                    int nextMs = (idx + 1 < musicLyrics.lines.size()) ? musicLyrics.lines.get(idx + 1).timeMs : (startMs + Math.max(1800, lineLen * 320));
                    int rawGap = Math.max(500, nextMs - startMs);
                    // 避免间奏长留白把单行拖成龟速：按自然演唱节奏（约 330ms/字）封顶
                    int singDur = Math.min(rawGap, Math.max(1200, lineLen * 330));
                    float frac = Math.max(0f, Math.min(1f, (pos - startMs) / (float) singDur));
                    lit = Math.max(1, Math.min(lineLen, (int) Math.ceil(frac * lineLen)));
                }
                // 同一行且点亮字数未变化：直接跳过，零重绘零卡顿
                if (!lineChanged && lit == lastSweepLit) {
                    return;
                }
                musicActiveLine = idx;
                lastSweepLit = lit;
                if (musicHL != null) {
                    for (int i = 0; i < musicHL.length; i++) {
                        musicSpannable.removeSpan(musicHL[i]);
                    }
                    musicHL = null;
                }
                if (st < en) {
                    StyleSpan bold = new StyleSpan(Typeface.BOLD);
                    RelativeSizeSpan rs = new RelativeSizeSpan(1.12f);
                    musicSpannable.setSpan(bold, st, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    musicSpannable.setSpan(rs, st, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    if (sweep && lineLen > 1 && lit < lineLen) {
                        ForegroundColorSpan fgLit = new ForegroundColorSpan(Ui.BRAND);
                        ForegroundColorSpan fgRest = new ForegroundColorSpan(Ui.alpha(Ui.TEXT, 0.72f));
                        musicSpannable.setSpan(fgLit, st, st + lit, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        musicSpannable.setSpan(fgRest, st + lit, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        musicHL = new Object[]{fgLit, fgRest, bold, rs};
                    } else {
                        ForegroundColorSpan fg = new ForegroundColorSpan(Ui.BRAND);
                        musicSpannable.setSpan(fg, st, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        musicHL = new Object[]{fg, bold, rs};
                    }
                }
                musicLyricTv.setText(musicSpannable);
                if (lineChanged && active && SystemClock.uptimeMillis() >= musicHoldUntil) {
                    final int off = st;
                    musicTextScroll.post(new Runnable() {
                        @Override
                        public void run() {
                            if (musicSpannable == null || musicLyricTv.getLayout() == null) {
                                return;
                            }
                            int o = Math.max(0, Math.min(off, musicLyricTv.length()));
                            int line = musicLyricTv.getLayout().getLineForOffset(o);
                            int lineCenter = musicLyricTv.getPaddingTop()
                                    + (musicLyricTv.getLayout().getLineTop(line) + musicLyricTv.getLayout().getLineBottom(line)) / 2;
                            int y = lineCenter - musicTextScroll.getHeight() / 2;
                            musicTextScroll.smoothScrollTo(0, Math.max(0, y));
                        }
                    });
                }
            } else if (old != -2) {
                musicActiveLine = idx;
                lastSweepLit = -1;
                if (musicHL != null) {
                    for (int i = 0; i < musicHL.length; i++) {
                        musicSpannable.removeSpan(musicHL[i]);
                    }
                    musicHL = null;
                }
                musicLyricTv.setText(musicSpannable, TextView.BufferType.SPANNABLE);
            }
        }

        // ---- shared chrome (status, more button, background tint)

        private void refreshChrome() {
            int page = pager.getPage();
            if (page == 0) {
                if (statusTv != null) {
                    statusTv.setText(bookStatusWord + " · " + bookStatusVoice);
                }
                if (statusDot != null) {
                    statusDot.setBackground(Ui.bg(bookIsPlaying ? Ui.OK : Ui.TEXT3, 999, a));
                }
                moreTop.setContentDescription("更多播放设置");
            } else {
                if (statusTv != null) {
                    String st = musicStatusWord + (musicDisplayTitle != null && musicDisplayTitle.length() > 0 ? " · " + musicDisplayTitle : "");
                    statusTv.setText(st);
                }
                if (statusDot != null) {
                    statusDot.setBackground(Ui.bg(musicIsPlaying ? Ui.OK : Ui.TEXT3, 999, a));
                }
                moreTop.setContentDescription("打开音乐页");
            }
            int tint = page == 0 ? bookTint : musicTint;
            int top = blend(Ui.BG, tint, 0.16f);
            String bgK = page + "|" + Integer.toHexString(top) + "|" + Integer.toHexString(Ui.BG);
            if (!bgK.equals(bgKey)) {
                bgKey = bgK;
                GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{top, Ui.BG, Ui.BG});
                bg.setGradientType(GradientDrawable.LINEAR_GRADIENT);
                setBackground(bg);
            }
        }
    }
}
