package com.nomi.app;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import java.util.Locale;

/** v2 基础组件（兼容旧调用的同时映射到 §3 token）：封面、头像、胶囊、开关、进度条与卡片。 */
public final class UiKit {

    private UiKit() {
    }

    /** 旧接口：渐变容器。v2 内容卡片不再使用描边，改用实色 card。 */
    public static GradientDrawable grad(int top, int bottom, float radiusDp, Context c, int strokeColor) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{top, bottom});
        g.setCornerRadius(Ui.dp(c, radiusDp));
        return g;
    }

    public static int coverColor(String key, boolean top) {
        int[] g = Ui.COVER_GRADS[Ui.coverIndex(key)];
        return top ? g[0] : g[g.length - 1];
    }

    /** 统一 3:4 封面占位（渐变 + 书名 + 作者）。 */
    public static View cover(Context c, String title, int wDp, int hDp) {
        return Ui.bookCover(c, title, "", wDp, hDp, Math.max(8f, wDp / 10f));
    }

    public static View cover(Context c, String title, String author, int wDp, int hDp, float radiusDp) {
        return Ui.bookCover(c, title, author, wDp, hDp, radiusDp);
    }

    /** 圆形头像：brand 渐变底 + 昵称首字。 */
    public static TextView avatar(Context c, String name, int sizeDp) {
        String t = name == null || name.trim().length() == 0 ? "诺" : name.trim();
        int cp = t.codePointAt(0);
        String ch = new String(Character.toChars(cp)).toUpperCase(Locale.ROOT);
        TextView v = new TextView(c);
        v.setText(ch);
        v.setTextSize(Math.max(12f, sizeDp / 2.5f));
        v.setTextColor(0xFFFFFFFF);
        v.setTypeface(Ui.SANS_BOLD);
        v.setGravity(Gravity.CENTER);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{Ui.BRAND, Ui.BRAND2});
        g.setShape(GradientDrawable.OVAL);
        v.setBackground(g);
        v.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(c, sizeDp), Ui.dp(c, sizeDp)));
        return v;
    }

    /** 胶囊：选中 brand 实心。 */
    public static TextView chip(Context c, String text, boolean selected) {
        return Ui.chip(c, text, selected);
    }

    /** 圆形图标按钮（fill 底 + text-2 图标）。 */
    public static TextView circle(Context c, String glyph, int sizeDp, int bgColor, int fgColor, float textSp) {
        TextView t = new TextView(c);
        t.setTextSize(textSp);
        t.setTextColor(fgColor);
        t.setTypeface(Ui.SANS_MEDIUM);
        t.setGravity(Gravity.CENTER);
        t.setBackground(Ui.bg(bgColor, 999, c));
        t.setClickable(true);
        t.setFocusable(true);
        int btnPx = Ui.dp(c, sizeDp);
        t.setLayoutParams(new LinearLayout.LayoutParams(btnPx, btnPx));
        String key = Ui.iconKeyFor(glyph);
        if (key != null) {
            android.graphics.drawable.Drawable d = c.getDrawable(NomiRes.id(key));
            if (d != null) {
                d = d.mutate();
                d.setTint(fgColor);
                int px = Ui.dp(c, Math.max(14f, Math.min(22f, sizeDp * 0.46f)));
                d.setBounds(0, 0, px, px);
                int pad = Math.max(0, (btnPx - px) / 2);
                t.setPadding(pad, 0, pad, 0);
                t.setText("");
                t.setCompoundDrawables(d, null, null, null);
            } else {
                t.setText(glyph);
            }
        } else {
            t.setText(glyph);
        }
        return t;
    }

    /** 标准开关：开启 brand，关闭 fill。 */
    public static Switch toggle(Context c, boolean checked, CompoundButton.OnCheckedChangeListener l) {
        Switch sw = new Switch(c);
        sw.setChecked(checked);
        int[][] states = new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}};
        sw.setThumbTintList(new ColorStateList(states, new int[]{Ui.BRAND, Ui.isNight() ? 0xFF6D748E : 0xFFC9C2B6}));
        sw.setTrackTintList(new ColorStateList(states, new int[]{Ui.alpha(Ui.BRAND, 0.46f), Ui.FILL}));
        if (l != null) {
            sw.setOnCheckedChangeListener(l);
        }
        return sw;
    }

    /** 圆角进度条轨道（填充 brand）。 */
    public static LinearLayout progress(Context c, float frac, int heightDp) {
        LinearLayout t = new LinearLayout(c);
        t.setOrientation(LinearLayout.HORIZONTAL);
        GradientDrawable g = new GradientDrawable();
        g.setColor(Ui.FILL);
        g.setCornerRadius(Ui.dp(c, heightDp));
        t.setBackground(g);
        t.setWeightSum(1000f);
        f(frac, t, heightDp);
        return t;
    }

    public static void setProgress(LinearLayout t, float frac, Context c) {
        if (t == null) {
            return;
        }
        frac = Math.max(0f, Math.min(1f, frac));
        t.removeAllViews();
        t.setWeightSum(1000f);
        if (frac > 0f) {
            View fill = new View(c);
            fill.setBackground(Ui.progressGrad(c));
            fill.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1f, frac * 1000f)));
            t.addView(fill);
        }
        if (frac < 1f) {
            View rest = new View(c);
            rest.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1f, 1000f - frac * 1000f)));
            t.addView(rest);
        }
    }

    private static void f(float frac, LinearLayout t, int heightDp) {
        frac = Math.max(0f, Math.min(1f, frac));
        if (frac > 0f) {
            View fill = new View(t.getContext());
            fill.setBackground(Ui.progressGrad(t.getContext()));
            fill.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1f, frac * 1000f)));
            t.addView(fill);
        }
        if (frac < 1f) {
            View rest = new View(t.getContext());
            rest.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1f, 1000f - frac * 1000f)));
            t.addView(rest);
        }
    }

    /** 卡片容器：card 实色 + 圆角，无描边。 */
    public static LinearLayout card(Context c, int color, float radiusDp) {
        LinearLayout l = Ui.col(c);
        l.setBackground(Ui.bg(Ui.CARD, radiusDp, c));
        l.setElevation(Ui.dp(c, 2));
        return l;
    }

    /** 旧接口：面板 → card 实色。 */
    public static GradientDrawable panel(Context c, float radiusDp) {
        return Ui.bg(Ui.CARD, radiusDp, c);
    }

    /** 旧接口：内嵌面板 → card-2 实色（不再嵌套描边卡片）。 */
    public static GradientDrawable innerPanel(Context c, float radiusDp) {
        return Ui.bg(Ui.CARD2, radiusDp, c);
    }
}
