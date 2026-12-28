package com.nomi.app;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

/**
 * NOMI v2 design system: 日间 / 夜间 / 跟随系统 三套主题共用的 token、drawable 与纯原生控件构造器。
 * 全部颜色都来自 §3 的 token 表；所有页面通过 {@link #init(Context)} 取得当前主题。
 */
public final class Ui {

    // ---------------------------------------------------------------- theme state
    public static final String THEME_SYSTEM = "system";
    public static final String THEME_LIGHT = "light";
    public static final String THEME_DARK = "dark";
    public static final String PREFS = "nomi_ui";
    public static final String KEY_THEME = "theme_mode";
    public static final String KEY_NOTIFY = "notify_replies";
    public static final String KEY_PRIVACY = "privacy_accepted";
    public static final String KEY_REDUCE_MOTION = "reduce_motion";

    private static boolean night = false;
    private static String mode = THEME_SYSTEM;
    private static boolean ready = false;
    /** Bumped whenever the light/dark scheme actually flips; Activities use it to rebuild once. */
    private static int themeGeneration = 0;
    private static final java.util.WeakHashMap<Activity, Integer> ACTIVITY_THEME_GEN = new java.util.WeakHashMap<>();

    // ---------------------------------------------------------------- palette tokens (§3.1)
    public static int BG;
    public static int BG_SOFT;
    public static int CARD;
    public static int CARD2;
    public static int FILL;
    public static int LINE;
    public static int SURFACE;
    public static int SURFACE2;
    public static int SURFACE3;
    public static int STROKE;
    public static int TEXT;
    public static int TEXT2;
    public static int TEXT3;
    public static int TEXT_SOFT;
    public static int READ_TEXT;
    public static int MUTED;
    public static int FAINT;
    public static int BRAND;
    public static int BRAND_INK;
    public static int BRAND_SOFT;
    public static int ACCENT;
    public static int ACCENT_SOFT;
    public static int ACCENT2;
    public static int ACCENT2_SOFT;
    public static int ON_ACCENT;
    public static int GOLD;
    public static int GOLD_BRIGHT;
    public static int GOLD_INK;
    public static int OK;
    public static int WARN;
    public static int DANGER;
    public static int DANGER_SOFT;
    public static int PAPER_HIGHLIGHT;
    public static int HIGHLIGHT_TEXT;
    public static int GLASS_1;
    public static int GLASS_2;
    public static int GLASS_HI;
    public static int GLASS_EDGE;
    public static int SCRIM;
    public static int MASK = 0xCC000000;

    public static final Typeface SERIF = Typeface.create("serif", Typeface.NORMAL);
    public static final Typeface SERIF_BOLD = Typeface.create("serif", Typeface.BOLD);
    public static final Typeface SANS = Typeface.create("sans-serif", Typeface.NORMAL);
    public static final Typeface SANS_MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    public static final Typeface SANS_BOLD = Typeface.create("sans-serif", Typeface.BOLD);

    static {
        applyTokens(false);
    }

    private Ui() {
    }

    private static void applyTokens(boolean dark) {
        if (night != dark) {
            themeGeneration++;
        }
        night = dark;
        if (dark) {
            BG = 0xFF0B0C12;
            CARD = 0xFF16181F;
            CARD2 = 0xFF1B1E27;
            FILL = 0xFF22252F;
            LINE = 0xFF252833;
            TEXT = 0xFFF2F3F7;
            TEXT2 = 0xFFA2A8B8;
            TEXT3 = 0xFF6E7587;
            BRAND = 0xFF8081F0;
            BRAND_INK = 0xFF0B0C12;
            BRAND_SOFT = 0xFF1E2036;
            GOLD = 0xFFD9B274;
            GOLD_BRIGHT = 0xFFF0D7AE;
            GOLD_INK = 0xFF2A1E0C;
            OK = 0xFF4CC38A;
            WARN = 0xFFE9A05C;
            GLASS_1 = 0xB8242530;
            GLASS_2 = 0x8F161820;
            GLASS_HI = 0x24FFFFFF;
            GLASS_EDGE = 0x17FFFFFF;
            SCRIM = 0x6B08090E;
            PAPER_HIGHLIGHT = 0x3D8081F0;
            HIGHLIGHT_TEXT = 0xFFF2F3F7;
        } else {
            BG = 0xFFF3F4F8;
            CARD = 0xFFFFFFFF;
            CARD2 = 0xFFF7F8FB;
            FILL = 0xFFEEF0F5;
            LINE = 0xFFE7EAF1;
            TEXT = 0xFF14161C;
            TEXT2 = 0xFF5B6272;
            TEXT3 = 0xFF8A91A2;
            BRAND = 0xFF5B5BD6;
            BRAND_INK = 0xFFFFFFFF;
            BRAND_SOFT = 0xFFEDEEFC;
            GOLD = 0xFFC59A5B;
            GOLD_BRIGHT = 0xFFE8C89B;
            GOLD_INK = 0xFF6B4A1E;
            OK = 0xFF22A06B;
            WARN = 0xFFE0873A;
            GLASS_1 = 0xC7FFFFFF;
            GLASS_2 = 0x8FFFFFFF;
            GLASS_HI = 0xF2FFFFFF;
            GLASS_EDGE = 0x12141828;
            SCRIM = 0x6B08090E;
            PAPER_HIGHLIGHT = 0x3D5B5BD6;
            HIGHLIGHT_TEXT = 0xFF14161C;
        }
        // legacy aliases
        BG_SOFT = CARD;
        SURFACE = CARD;
        SURFACE2 = CARD2;
        SURFACE3 = FILL;
        STROKE = LINE;
        TEXT_SOFT = TEXT2;
        READ_TEXT = TEXT;
        MUTED = TEXT2;
        FAINT = TEXT3;
        ACCENT = BRAND;
        ACCENT_SOFT = BRAND_SOFT;
        ACCENT2 = BRAND;
        ACCENT2_SOFT = BRAND_SOFT;
        ON_ACCENT = BRAND_INK;
        DANGER = WARN;
        DANGER_SOFT = 0x26E0873A;
        if (dark) {
            DANGER_SOFT = 0x26E9A05C;
        }
    }

    public static synchronized void init(Context c) {
        if (c == null) {
            return;
        }
        SharedPreferences sp = c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String m = sp.getString(KEY_THEME, THEME_SYSTEM);
        if (!THEME_LIGHT.equals(m) && !THEME_DARK.equals(m)) {
            m = THEME_SYSTEM;
        }
        mode = m;
        boolean dark;
        if (THEME_DARK.equals(m)) {
            dark = true;
        } else if (THEME_LIGHT.equals(m)) {
            dark = false;
        } else {
            int ui = c.getApplicationContext().getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            dark = ui == Configuration.UI_MODE_NIGHT_YES;
        }
        applyTokens(dark);
        ready = true;
    }

    /**
     * Call at the start of every Activity.onResume(): if the light/dark scheme changed since this
     * Activity last rendered (theme switch in 设置, or system dark-mode change), recreate() it once so
     * every view is rebuilt with fresh theme tokens — no stale colours / half-old-half-new pages.
     * Returns false when recreate() was triggered and the caller should skip the rest of onResume.
     */
    public static boolean ensureTheme(Activity a) {
        if (a == null) {
            return true;
        }
        init(a);
        Integer rec = ACTIVITY_THEME_GEN.get(a);
        int cur = themeGeneration;
        if (rec == null) {
            ACTIVITY_THEME_GEN.put(a, cur);
            return true;
        }
        if (rec.intValue() != cur) {
            ACTIVITY_THEME_GEN.put(a, cur);
            try {
                a.recreate();
            } catch (Throwable ignored) {
            }
            return false;
        }
        return true;
    }

    public static boolean isNight() {
        if (!ready) {
            applyTokens(false);
            ready = true;
        }
        return night;
    }

    public static String themeMode() {
        return mode;
    }

    public static String themeModeLabel(Context c) {
        String m = c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_THEME, THEME_SYSTEM);
        if (THEME_LIGHT.equals(m)) {
            return "日间";
        }
        if (THEME_DARK.equals(m)) {
            return "夜间";
        }
        return "跟随系统";
    }

    public static void setThemeMode(Context c, String m) {
        if (!THEME_LIGHT.equals(m) && !THEME_DARK.equals(m)) {
            m = THEME_SYSTEM;
        }
        c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_THEME, m).apply();
        init(c);
    }

    public static boolean isReducedMotion(Context c) {
        try {
            if (c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getBoolean(KEY_REDUCE_MOTION, false)) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        try {
            float scale = android.provider.Settings.Global.getFloat(c.getContentResolver(),
                    android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
            return scale == 0f;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 本地「减少动态效果」开关：开启后页面与面板直接切换、不做过渡/缩放动画。 */
    public static void setReducedMotion(Context c, boolean on) {
        try {
            c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putBoolean(KEY_REDUCE_MOTION, on).apply();
        } catch (Throwable ignored) {
        }
    }

    /** Apply status / navigation bar colours and window background for the active theme. */
    public static void syncBars(Activity a) {
        if (a == null) {
            return;
        }
        try {
            Window w = a.getWindow();
            if (w == null) {
                return;
            }
            w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            w.setStatusBarColor(BG);
            w.setNavigationBarColor(BG);
            View decor = w.getDecorView();
            if (Build.VERSION.SDK_INT >= 23) {
                int flags = decor.getSystemUiVisibility();
                if (!night) {
                    flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                } else {
                    flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                }
                if (Build.VERSION.SDK_INT >= 26) {
                    if (!night) {
                        flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                    } else {
                        flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                    }
                }
                decor.setSystemUiVisibility(flags);
            }
        } catch (Throwable ignored) {
        }
    }

    public static int dp(Context c, float v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    public static int alpha(int color, float a) {
        return (color & 0x00FFFFFF) | (((int) (Math.max(0f, Math.min(1f, a)) * 255f + 0.5f)) << 24);
    }

    // ---------------------------------------------------------------- drawables

    public static GradientDrawable bg(int color, float radiusDp, Context c) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    public static GradientDrawable bgStroke(int color, float radiusDp, int strokeColor, float strokeDp, Context c) {
        GradientDrawable g = bg(color, radiusDp, c);
        g.setStroke(Math.max(1, dp(c, strokeDp)), strokeColor);
        return g;
    }

    public static GradientDrawable bgGradient(int top, int bottom, float radiusDp, Context c) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{top, bottom});
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    /** 内容卡片：实色 card 底、圆角 12–16、无描边；阴影由调用方 setElevation 表达。 */
    public static GradientDrawable card(Context c, float radiusDp) {
        return bg(CARD, radiusDp, c);
    }

    /** 页面底色。 */
    public static GradientDrawable pageBg(Context c) {
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{BG, BG});
    }

    /** 主色渐变：仅用于主按钮 / 选中态 / 主控播放键。 */
    public static GradientDrawable creamGrad(Context c, float radiusDp) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{night ? 0xFF8E8FF5 : 0xFF6464E0, BRAND});
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    public static GradientDrawable brandGrad(Context c, float radiusDp) {
        return creamGrad(c, radiusDp);
    }

    /** 会员 / 付费元素专用黑金渐变。 */
    public static GradientDrawable goldCard(Context c, float radiusDp) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xFF2B2F3A, 0xFF12141B});
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    public static GradientDrawable goldBtn(Context c, float radiusDp) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xFFF3DFBE, 0xFFD9B274});
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    /** 玻璃材质：只用于底部 Tab、迷你播放条、播放控制面板与悬浮导航；不支持模糊时等价为半透明渐变。 */
    public static GradientDrawable glass(Context c, float radiusDp) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{GLASS_1, GLASS_2});
        g.setCornerRadius(dp(c, radiusDp));
        g.setStroke(Math.max(1, dp(c, 0.5f)), GLASS_EDGE);
        return g;
    }

    /** 封面占位渐变（§4）：蓝紫 / 玫紫 / 青绿 / 暖橙 / 紫。 */
    public static final int[][] COVER_GRADS = {
            {0xFF4C5FD7, 0xFF232A6B},
            {0xFFB0597A, 0xFF4A2145},
            {0xFF2F9E8F, 0xFF144A4E},
            {0xFFD08A46, 0xFF5B3420},
            {0xFF7A6BD8, 0xFF2B2458},
    };

    public static int coverIndex(String key) {
        String k = key == null || key.length() == 0 ? "书" : key;
        return Math.abs(k.hashCode()) % COVER_GRADS.length;
    }

    /** 统一封面：3:4 或 1:1，渐变占位 + 书名 + 作者，禁止单字 / 纯色。 */
    public static View bookCover(Context c, String title, String author, int wDp, int hDp, float radiusDp) {
        return bookCover(c, title, author, wDp, hDp, radiusDp, null);
    }

    /** Same cover, using a real downloaded cover image when available (falls back to gradient placeholder). */
    public static View bookCover(Context c, String title, String author, int wDp, int hDp, float radiusDp, java.io.File coverFile) {
        if (coverFile != null && coverFile.isFile() && coverFile.length() > 0) {
            try {
                BitmapFactory.Options b = new BitmapFactory.Options();
                b.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(coverFile.getAbsolutePath(), b);
                int sample = 1;
                int target = Math.max(64, dp(c, Math.min(wDp, hDp)));
                while (b.outWidth / sample > target * 2 && b.outHeight / sample > target * 2) {
                    sample *= 2;
                }
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inSampleSize = sample;
                android.graphics.Bitmap bm = BitmapFactory.decodeFile(coverFile.getAbsolutePath(), o);
                if (bm != null) {
                    FrameLayout box = new FrameLayout(c);
                    ImageView iv = new ImageView(c);
                    iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    iv.setImageBitmap(bm);
                    iv.setContentDescription("《" + (title == null ? "" : title) + "》封面");
                    GradientDrawable bg = new GradientDrawable();
                    bg.setColor(CARD2);
                    bg.setCornerRadius(dp(c, radiusDp));
                    box.setBackground(bg);
                    box.setClipToOutline(true);
                    box.addView(iv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                    box.setLayoutParams(new LinearLayout.LayoutParams(dp(c, wDp), dp(c, hDp)));
                    return box;
                }
            } catch (Throwable ignored) {
            }
        }
        String t = title == null || title.trim().length() == 0 ? "未命名" : title.trim();
        String a = author == null ? "" : author.trim();
        int[] g = COVER_GRADS[coverIndex(t)];
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.BOTTOM | Gravity.START);
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{g[0], g[1]});
        d.setCornerRadius(dp(c, radiusDp));
        box.setBackground(d);
        boolean small = Math.min(wDp, hDp) < 52;
        int pad = Math.max(4, Math.round(wDp * 0.09f));
        box.setPadding(pad, pad, pad, pad);
        if (!small) {
            TextView tv = new TextView(c);
            tv.setText(t);
            tv.setTextSize(Math.max(9f, Math.min(16f, wDp / 8.4f)));
            tv.setTextColor(0xFFFFFFFF);
            tv.setTypeface(SANS_BOLD);
            tv.setMaxLines(3);
            tv.setLineSpacing(dp(c, 1), 1.15f);
            tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            box.addView(tv);
            if (a.length() > 0 && hDp > wDp) {
                TextView av = new TextView(c);
                av.setText(a);
                av.setTextSize(Math.max(8f, Math.min(11f, wDp / 12f)));
                av.setTextColor(0xCCFFFFFF);
                av.setSingleLine(true);
                av.setEllipsize(android.text.TextUtils.TruncateAt.END);
                av.setPadding(0, dp(c, 2), 0, 0);
                box.addView(av);
            }
        }
        box.setLayoutParams(new LinearLayout.LayoutParams(dp(c, wDp), dp(c, hDp)));
        return box;
    }

    // ---------------------------------------------------------------- text

    public static TextView tv(Context c, String text, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setLineSpacing(0f, 1.35f);
        t.setTypeface(bold ? SANS_BOLD : SANS);
        t.setIncludeFontPadding(false);
        return t;
    }

    public static TextView tnum(Context c, String text, float sp, int color, boolean bold) {
        TextView t = tv(c, text, sp, color, bold);
        t.setFontFeatureSettings("tnum");
        return t;
    }

    public static TextView serif(Context c, String text, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setLineSpacing(0f, 1.4f);
        t.setTypeface(bold ? SERIF_BOLD : SERIF);
        t.setIncludeFontPadding(false);
        return t;
    }

    /** 大标题 30/700。 */
    public static TextView h1(Context c, String text) {
        TextView t = tv(c, text, 30, TEXT, true);
        t.setLetterSpacing(-0.02f);
        return t;
    }

    /** 页面标题 19–20/700。 */
    public static TextView h2(Context c, String text) {
        TextView t = tv(c, text, 19, TEXT, true);
        t.setLetterSpacing(-0.01f);
        return t;
    }

    /** 卡片 / 分组标题 16–17/600。 */
    public static TextView h3(Context c, String text) {
        TextView t = tv(c, text, 16, TEXT, true);
        return t;
    }

    public static TextView meta(Context c, String text) {
        return tv(c, text, 11, TEXT3, false);
    }

    /** Small letter-spaced overline label (kept for legacy screens). */
    public static TextView overline(Context c, String text, int color) {
        TextView t = tv(c, text + "", 11, color, true);
        t.setLetterSpacing(0.06f);
        return t;
    }

    // ---------------------------------------------------------------- buttons / chips

    public static TextView pill(Context c, String text, int bgColor, int textColor) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(13);
        t.setTextColor(textColor);
        t.setTypeface(SANS_MEDIUM);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(c, 14), dp(c, 8), dp(c, 14), dp(c, 8));
        t.setBackground(bg(bgColor, 999, c));
        t.setClickable(true);
        t.setFocusable(true);
        return t;
    }

    /** 主按钮：高 50、圆角 14、brand 底 + brand-ink 字。 */
    public static TextView primaryBtn(Context c, String text) {
        return primaryBtn(c, text, 50);
    }

    public static TextView primaryBtn(Context c, String text, int heightDp) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(15);
        t.setTypeface(SANS_BOLD);
        t.setTextColor(BRAND_INK);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(c, 18), 0, dp(c, 18), 0);
        t.setBackground(creamGrad(c, 14));
        t.setClickable(true);
        t.setFocusable(true);
        t.setMinHeight(dp(c, heightDp));
        t.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, heightDp)));
        t.setElevation(dp(c, 4));
        return t;
    }

    /** 次按钮：高 50、圆角 14、card 底 + text 字。 */
    public static TextView ghostBtn(Context c, String text) {
        return ghostBtn(c, text, 50);
    }

    public static TextView ghostBtn(Context c, String text, int heightDp) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(15);
        t.setTypeface(SANS_MEDIUM);
        t.setTextColor(TEXT);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(c, 16), 0, dp(c, 16), 0);
        t.setBackground(bg(CARD, 14, c));
        t.setClickable(true);
        t.setFocusable(true);
        t.setMinHeight(dp(c, heightDp));
        t.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, heightDp)));
        t.setElevation(dp(c, 2));
        return t;
    }

    public static TextView dangerBtn(Context c, String text) {
        TextView t = ghostBtn(c, text, 50);
        t.setTextColor(isNight() ? WARN : 0xFFC0562A);
        t.setBackground(bg(bgSoft(WARN), 14, c));
        return t;
    }

    public static int bgSoft(int color) {
        return (color & 0x00FFFFFF) | 0x1F000000;
    }

    public static TextView iconBtn(Context c, String glyph, int bgColor, int fgColor, float sizeDp, float textSp) {
        TextView t = new TextView(c);
        t.setText(glyph);
        t.setTextSize(textSp);
        t.setTextColor(fgColor);
        t.setTypeface(SANS_MEDIUM);
        t.setGravity(Gravity.CENTER);
        t.setBackground(bg(bgColor, 999, c));
        t.setClickable(true);
        t.setFocusable(true);
        t.setLayoutParams(new LinearLayout.LayoutParams(dp(c, sizeDp), dp(c, sizeDp)));
        return t;
    }

    /** 36×36 圆形图标按钮：fill 底 + text-2 图标。 */
    public static TextView iconCircle(Context c, String glyph) {
        TextView t = iconBtn(c, glyph, FILL, TEXT2, 36, 16);
        t.setContentDescription(glyph);
        return t;
    }

    public static TextView banner(Context c, int bgColor, int textColor) {
        TextView t = tv(c, "", 13, textColor, false);
        t.setBackground(bg(bgColor, 12, c));
        t.setPadding(dp(c, 14), dp(c, 10), dp(c, 14), dp(c, 10));
        t.setLineSpacing(0, 1.35f);
        t.setVisibility(View.GONE);
        return t;
    }

    // ---------------------------------------------------------------- layout

    public static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    public static LinearLayout col(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    public static View spacer(Context c, int heightDp) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(c, heightDp)));
        return v;
    }

    public static View gap(Context c, int widthDp) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(c, widthDp), 1));
        return v;
    }

    public static View flex(Context c) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        return v;
    }

    public static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    public static LinearLayout.LayoutParams lpMatchWrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    public static LinearLayout.LayoutParams lpWrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    public static LinearLayout.LayoutParams lpWeight(float weight) {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight);
    }

    public static LinearLayout.LayoutParams lpMargins(int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMargins(l, t, r, b);
        return p;
    }

    public static LinearLayout.LayoutParams lpWithMargins(int w, int h, int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(l, t, r, b);
        return p;
    }

    public static EditText edit(Context c, String hint, String value, boolean multiline) {
        EditText e = new EditText(c);
        e.setHint(hint);
        e.setHintTextColor(TEXT3);
        e.setTextColor(TEXT);
        e.setTextSize(13.5f);
        e.setBackground(bg(CARD, 12, c));
        e.setElevation(dp(c, 2));
        e.setPadding(dp(c, 14), dp(c, 11), dp(c, 14), dp(c, 11));
        if (value != null) {
            e.setText(value);
        }
        if (multiline) {
            e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            e.setMinLines(2);
            e.setGravity(Gravity.TOP | Gravity.START);
        } else {
            e.setInputType(InputType.TYPE_CLASS_TEXT);
            e.setSingleLine(true);
        }
        return e;
    }

    public static TextView label(Context c, String text) {
        TextView t = tv(c, text, 11, TEXT3, false);
        t.setPadding(dp(c, 2), 0, dp(c, 2), dp(c, 5));
        return t;
    }

    public static TextView sectionTitle(Context c, String text) {
        TextView t = tv(c, text, 11, TEXT3, false);
        t.setPadding(dp(c, 2), dp(c, 14), dp(c, 2), dp(c, 8));
        return t;
    }

    public static TextView card(Context c, int color, int radiusDp) {
        TextView t = new TextView(c);
        t.setBackground(bg(color, radiusDp, c));
        return t;
    }

    public static void toast(Context c, String msg) {
        if (c != null && msg != null) {
            try {
                Toast.makeText(c, msg, Toast.LENGTH_SHORT).show();
            } catch (Throwable ignored) {
            }
        }
    }

    public static LinearLayout field(Context c, String label, EditText edit) {
        LinearLayout box = col(c);
        box.addView(label(c, label));
        box.addView(edit, lpMatchWrap());
        box.setPadding(0, 0, 0, dp(c, 12));
        return box;
    }

    public static LinearLayout dialogBody(Context c) {
        LinearLayout l = col(c);
        l.setPadding(0, 0, 0, 0);
        return l;
    }

    public static ScrollView scroll(Context c, View child) {
        ScrollView s = new ScrollView(c);
        s.setFillViewport(true);
        s.setVerticalScrollBarEnabled(false);
        s.addView(child, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return s;
    }

    // ---------------------------------------------------------------- v2 components

    /** 内容卡片容器：card 底、圆角 12、内边距 16、轻阴影、无描边。 */
    public static LinearLayout cardBox(Context c) {
        LinearLayout l = col(c);
        l.setBackground(card(c, 12));
        l.setElevation(dp(c, 2));
        l.setPadding(dp(c, 16), dp(c, 16), dp(c, 16), dp(c, 16));
        return l;
    }

    public static LinearLayout cardBox(Context c, float radiusDp, int padH, int padV) {
        LinearLayout l = col(c);
        l.setBackground(card(c, radiusDp));
        l.setElevation(dp(c, 2));
        l.setPadding(dp(c, padH), dp(c, padV), dp(c, padH), dp(c, padV));
        return l;
    }

    /** 列表分组：card 底、圆角 12、行间 1dp line 分隔。 */
    public static LinearLayout listGroup(Context c) {
        LinearLayout l = col(c);
        l.setBackground(bg(CARD, 12, c));
        l.setElevation(dp(c, 2));
        return l;
    }

    public static void listDivider(Context c, LinearLayout group, int insetLeftDp) {
        View v = new View(c);
        v.setBackgroundColor(LINE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(c, 0.7f)));
        lp.leftMargin = dp(c, insetLeftDp);
        group.addView(v, lp);
    }

    /**
     * 列表行：左侧 30×30 圆角图标（brand-soft + brand）、标题 / 副标题、右侧值 + chevron。
     */
    public static LinearLayout listRow(Context c, String glyph, String title, String sub, String value, boolean danger, View.OnClickListener l) {
        LinearLayout row = row(c);
        row.setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12));
        row.setMinimumHeight(dp(c, 56));
        if (l != null) {
            row.setClickable(true);
            row.setFocusable(true);
            row.setOnClickListener(l);
        }
        TextView ic = new TextView(c);
        ic.setText(glyph);
        ic.setTextSize(15);
        ic.setTextColor(danger ? WARN : BRAND);
        ic.setGravity(Gravity.CENTER);
        ic.setBackground(bg(danger ? bgSoft(WARN) : BRAND_SOFT, 9, c));
        row.addView(ic, new LinearLayout.LayoutParams(dp(c, 30), dp(c, 30)));
        LinearLayout col = col(c);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.leftMargin = dp(c, 12);
        col.setLayoutParams(clp);
        TextView tt = tv(c, title, 14, danger ? (isNight() ? WARN : 0xFFC0562A) : TEXT, false);
        col.addView(tt);
        if (sub != null && sub.length() > 0) {
            TextView st = tv(c, sub, 11, TEXT3, false);
            st.setPadding(0, dp(c, 2), 0, 0);
            col.addView(st);
        }
        row.addView(col);
        if (value != null && value.length() > 0) {
            TextView vt = tnum(c, value, 12.5f, TEXT3, false);
            vt.setPadding(dp(c, 8), 0, 0, 0);
            row.addView(vt);
        }
        if (l != null) {
            TextView ch = tv(c, "›", 18, TEXT3, false);
            ch.setPadding(dp(c, 6), 0, 0, 0);
            row.addView(ch);
        }
        return row;
    }

    /** 24×14 视觉的线性图标底，用于状态点等。 */
    public static View dot(Context c, int color, int sizeDp) {
        View v = new View(c);
        v.setBackground(bg(color, 999, c));
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(c, sizeDp), dp(c, sizeDp)));
        return v;
    }

    /** 状态胶囊：9.5/600，圆角 5。 */
    public static TextView statePill(Context c, String text, int kind) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(9.5f);
        t.setTypeface(SANS_BOLD);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(c, 7), dp(c, 3), dp(c, 7), dp(c, 3));
        int bgC;
        int fgC;
        if (kind == 1) {
            bgC = bgSoft(OK);
            fgC = OK;
        } else if (kind == 2) {
            bgC = bgSoft(WARN);
            fgC = WARN;
        } else {
            bgC = FILL;
            fgC = TEXT3;
        }
        t.setBackground(bg(bgC, 5, c));
        t.setTextColor(fgC);
        return t;
    }

    /** 分段切换：高 38，fill 底，选中项 card 底 + 阴影 + 600。 */
    public static final class Segmented extends LinearLayout {
        private final Context c;
        private final TextView[] items;
        private int selected;
        private final OnPick pick;

        public interface OnPick {
            void onPick(int index);
        }

        public Segmented(Context c, String[] labels, int selected, OnPick pick) {
            super(c);
            this.c = c;
            this.pick = pick;
            this.selected = Math.max(0, Math.min(labels.length - 1, selected));
            setOrientation(HORIZONTAL);
            setBackground(bg(FILL, 11, c));
            setPadding(dp(c, 3), dp(c, 3), dp(c, 3), dp(c, 3));
            setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, 38)));
            items = new TextView[labels.length];
            for (int i = 0; i < labels.length; i++) {
                final int idx = i;
                TextView t = new TextView(c);
                t.setText(labels[i]);
                t.setTextSize(13);
                t.setGravity(Gravity.CENTER);
                t.setSingleLine(true);
                t.setPadding(dp(c, 4), 0, dp(c, 4), 0);
                t.setClickable(true);
                t.setFocusable(true);
                t.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (selected != idx) {
                            setSelected(idx, true);
                        }
                    }
                });
                items[i] = t;
                addView(t, new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            }
            style();
            setContentDescription(join(labels));
        }

        private static String join(String[] a) {
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < a.length; i++) {
                if (i > 0) {
                    b.append(" / ");
                }
                b.append(a[i]);
            }
            return b.toString();
        }

        private void style() {
            for (int i = 0; i < items.length; i++) {
                boolean on = i == selected;
                TextView t = items[i];
                t.setTypeface(on ? SANS_BOLD : SANS);
                t.setTextColor(on ? TEXT : TEXT2);
                if (on) {
                    t.setBackground(bg(CARD, 9, c));
                    t.setElevation(dp(c, 2));
                } else {
                    t.setBackgroundColor(Color.TRANSPARENT);
                    t.setElevation(0);
                }
            }
        }

        public void setSelected(int idx, boolean notify) {
            if (idx < 0 || idx >= items.length) {
                return;
            }
            selected = idx;
            style();
            if (notify && pick != null) {
                pick.onPick(idx);
            }
        }

        public int getSelected() {
            return selected;
        }
    }

    /** 分类 / 情绪胶囊：选中 brand 实心；未选中 card 底。 */
    public static TextView chip(Context c, String text, boolean selected) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(12);
        t.setTypeface(selected ? SANS_BOLD : SANS);
        t.setTextColor(selected ? BRAND_INK : TEXT2);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setPadding(dp(c, 12), dp(c, 7), dp(c, 12), dp(c, 7));
        t.setBackground(selected ? bg(BRAND, 999, c) : bg(CARD, 999, c));
        if (!selected) {
            t.setElevation(dp(c, 1));
        }
        t.setClickable(true);
        t.setFocusable(true);
        return t;
    }

    /** 标准滑块：轨道 4px、brand 填充、text-2 拇指。 */
    public static SeekBar seek(Context c, int max, int progress) {
        SeekBar sb = new SeekBar(c);
        sb.setMax(Math.max(1, max));
        sb.setProgress(Math.max(0, Math.min(max, progress)));
        sb.setProgressTintList(android.content.res.ColorStateList.valueOf(BRAND));
        sb.setThumbTintList(android.content.res.ColorStateList.valueOf(BRAND));
        sb.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(FILL));
        sb.setPadding(0, 0, 0, 0);
        sb.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, 32)));
        return sb;
    }

    /** 开关行：标题 + 副标题 + 标准开关。 */
    public static LinearLayout toggleRow(Context c, String title, String sub, boolean checked, final OnToggle onToggle) {
        LinearLayout row = row(c);
        row.setPadding(dp(c, 14), dp(c, 11), dp(c, 12), dp(c, 11));
        row.setMinimumHeight(dp(c, 52));
        LinearLayout col = col(c);
        col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        col.addView(tv(c, title, 14, TEXT, false));
        if (sub != null && sub.length() > 0) {
            TextView st = tv(c, sub, 11, TEXT3, false);
            st.setPadding(0, dp(c, 2), 0, 0);
            col.addView(st);
        }
        row.addView(col);
        TextView sw = new TextView(c);
        sw.setGravity(Gravity.CENTER);
        sw.setClickable(true);
        sw.setFocusable(true);
        sw.setContentDescription(title);
        final boolean[] state = {checked};
        final TextView swRef = sw;
        final Runnable paint = new Runnable() {
            @Override
            public void run() {
                boolean on = state[0];
                swRef.setText(on ? "●" : "○");
                swRef.setTextSize(13);
                swRef.setTextColor(on ? BRAND_INK : TEXT3);
                swRef.setBackground(bg(on ? BRAND : FILL, 999, c));
            }
        };
        paint.run();
        sw.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                state[0] = !state[0];
                paint.run();
                if (onToggle != null) {
                    onToggle.onChange(state[0]);
                }
            }
        });
        row.addView(sw, new LinearLayout.LayoutParams(dp(c, 44), dp(c, 26)));
        return row;
    }

    public interface OnToggle {
        void onChange(boolean checked);
    }

    /** 小标题行：分组名 17/600。 */
    public static LinearLayout sectionHead(Context c, String title, String action, View.OnClickListener onAction) {
        LinearLayout r = row(c);
        r.setPadding(0, dp(c, 18), 0, dp(c, 10));
        TextView t = tv(c, title, 16, TEXT, true);
        r.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (action != null) {
            TextView a = tv(c, action, 13, BRAND, true);
            a.setPadding(dp(c, 10), dp(c, 4), 0, dp(c, 4));
            if (onAction != null) {
                a.setClickable(true);
                a.setFocusable(true);
                a.setOnClickListener(onAction);
            }
            r.addView(a);
        }
        return r;
    }

    /** 底部次级文字按钮（如「先随便听听」）。 */
    public static TextView textBtn(Context c, String text, int color) {
        TextView t = tv(c, text, 14, color, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(c, 12), dp(c, 10), dp(c, 12), dp(c, 10));
        t.setClickable(true);
        t.setFocusable(true);
        return t;
    }

    /** 编辑框表单行：标签在框上方。 */
    public static LinearLayout formField(Context c, String label, EditText edit) {
        LinearLayout box = col(c);
        box.addView(label(c, label));
        box.addView(edit, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, edit.getMinLines() > 1 ? 72 : 42)));
        box.setPadding(0, 0, 0, dp(c, 12));
        return box;
    }

    // ---------------------------------------------------------------- bottom sheet

    /**
     * 底部弹窗：顶部圆角 22、grabber 36×4、标题 18/700、遮罩 rgba(8,9,14,.42)。
     */
    public static Dialog bottomSheet(Activity a, String title, View content) {
        final Dialog d = new Dialog(a);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout root = col(a);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{CARD, CARD});
        float r = dp(a, 22);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        root.setBackground(bg);
        root.setPadding(dp(a, 16), dp(a, 10), dp(a, 16), dp(a, 22));
        root.setClickable(true);

        View handle = new View(a);
        GradientDrawable hb = new GradientDrawable();
        hb.setColor(LINE);
        hb.setCornerRadius(dp(a, 2));
        handle.setBackground(hb);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(a, 36), dp(a, 4));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        hlp.bottomMargin = dp(a, 12);
        root.addView(handle, hlp);

        if (title != null && title.length() > 0) {
            TextView t = tv(a, title, 18, TEXT, true);
            t.setPadding(dp(a, 2), 0, 0, dp(a, 12));
            root.addView(t);
        }

        final ScrollView sv = new ScrollView(a);
        sv.setFillViewport(false);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final FrameLayout container = new FrameLayout(a);
        container.setBackgroundColor(Color.TRANSPARENT);
        container.addView(root, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        container.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    d.dismiss();
                } catch (Throwable ignored) {
                }
            }
        });
        d.setContentView(container);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = WindowManager.LayoutParams.MATCH_PARENT;
            lp.height = WindowManager.LayoutParams.MATCH_PARENT;
            lp.dimAmount = 0.42f;
            w.setAttributes(lp);
            w.setGravity(Gravity.BOTTOM);
        }
        d.setCanceledOnTouchOutside(true);
        try {
            d.show();
        } catch (Throwable ignored) {
        }
        // 底部弹窗避让系统导航区域
        try {
            Window win = d.getWindow();
            if (win != null) {
                View decor = win.getDecorView();
                int bottom = 0;
                if (Build.VERSION.SDK_INT >= 23) {
                    android.view.WindowInsets ins = win.getDecorView().getRootWindowInsets();
                    if (ins != null) {
                        bottom = ins.getSystemWindowInsetBottom();
                    }
                }
                if (bottom > 0) {
                    root.setPadding(dp(a, 16), dp(a, 10), dp(a, 16), dp(a, 22) + bottom);
                }
            }
        } catch (Throwable ignored) {
        }
        final int maxH = (int) (a.getResources().getDisplayMetrics().heightPixels * 0.86f);
        root.post(new Runnable() {
            @Override
            public void run() {
                try {
                    if (d.isShowing() && root.getHeight() > maxH) {
                        LinearLayout.LayoutParams p = (LinearLayout.LayoutParams) sv.getLayoutParams();
                        p.height = Math.max(dp(a, 180), maxH - (root.getHeight() - sv.getHeight()));
                        sv.setLayoutParams(p);
                    }
                } catch (Throwable ignored) {
                }
            }
        });
        return d;
    }

    public static LinearLayout sheetActions(Context c, View... buttons) {
        LinearLayout row = row(c);
        row.setPadding(0, dp(c, 14), 0, 0);
        for (int i = 0; i < buttons.length; i++) {
            View b = buttons[i];
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) {
                p.leftMargin = dp(c, 10);
            }
            if (b.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams old = (LinearLayout.LayoutParams) b.getLayoutParams();
                old.width = 0;
                old.weight = 1f;
                if (b instanceof TextView) {
                    old.height = dp(c, 48);
                }
                row.addView(b, old);
            } else {
                row.addView(b, p);
            }
        }
        return row;
    }

    public static TextView optionRow(Context c, String text, boolean selected, boolean danger) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(15);
        t.setTypeface(selected ? SANS_BOLD : SANS);
        t.setTextColor(danger ? (isNight() ? WARN : 0xFFC0562A) : (selected ? BRAND : TEXT));
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setPadding(dp(c, 14), dp(c, 13), dp(c, 14), dp(c, 13));
        if (selected) {
            t.setBackground(bg(BRAND_SOFT, 12, c));
        } else {
            t.setBackground(bg(FILL, 12, c));
        }
        t.setClickable(true);
        t.setFocusable(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(c, 8);
        t.setLayoutParams(lp);
        return t;
    }
}
