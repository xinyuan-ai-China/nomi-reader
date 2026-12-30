package com.nomi.app;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * v2 播放面板集合（§5.10 – §5.13 + 目录 · 书签）：三路混音、睡眠定时、朗读模式与角色、
 * 音色与语速、目录 · 书签。全部由 {@link Ui#bottomSheet} 承载，不嵌套弹窗。
 */
public final class PlaybackSheets {

    public interface Changed {
        void onChanged();
    }

    public interface MixHost extends Changed {
        void importMusic();
    }

    public static final String[] VOICE_NAMES = {
            "知夏", "温言", "书瑶", "清歌", "云深", "景行", "清风", "墨言",
            "Elena", "Mia", "Owen"
    };
    public static final String[] VOICE_DESC = {
            "睡前首选 · 语速偏慢", "低沉温婉 · 适合散文", "柔和细腻 · 贴近耳边", "清亮灵动 · 适合少女",
            "浑厚沉稳 · 适合历史", "沉稳克制 · 适合悬疑", "清朗干净 · 适合都市", "儒雅从容 · 适合长者",
            "标准美式英文 · 清晰自然", "清亮英文女声 · 适合轻快叙事", "沉稳英文男声 · 适合史诗与纪实"
    };
    public static final String[] VOICE_CAT = {
            "中文女声", "中文女声", "中文女声", "中文女声",
            "中文男声", "中文男声", "中文男声", "中文男声",
            "外文·女声", "外文·女声", "外文·男声"
    };
    public static final String[] VOICE_CATS = {"全部", "中文女声", "中文男声", "外文声线"};

    private static Dialog tracked;

    private PlaybackSheets() {
    }

    public static void dismissTracked() {
        if (tracked != null) {
            try {
                tracked.dismiss();
            } catch (Throwable ignored) {
            }
            tracked = null;
        }
    }

    private static void show(Activity a, String title, View content) {
        dismissTracked();
        tracked = Ui.bottomSheet(a, title, content);
    }

    /** Show a bottom sheet tracked by PlaybackSheets so closeSheets() / dismissTracked() can close it. */
    public static Dialog showPanel(Activity a, String title, View content) {
        show(a, title, content);
        return tracked;
    }

    /** True while a PlaybackSheets-tracked panel is currently on screen (used to avoid interrupting it). */
    public static boolean isShowing() {
        try {
            return tracked != null && tracked.isShowing();
        } catch (Throwable t) {
            return false;
        }
    }

    // ---------------------------------------------------------------- shared state helpers

    public static String currentBookId(Context c) {
        String id = PlaybackService.stateBookId;
        if (id != null && id.length() > 0 && Library.get(c, id) != null) {
            return id;
        }
        String lb = Prefs.lastBookId(c);
        return lb == null ? "" : lb;
    }

    public static boolean sameAsLoaded(Context c, String bookId) {
        return PlaybackService.stateScript != null && bookId != null && bookId.equals(PlaybackService.stateBookId);
    }

    public static int currentChapter(Context c, String bookId) {
        return sameAsLoaded(c, bookId) ? PlaybackService.stateChapter : Prefs.lastPlayChapter(c);
    }

    public static int currentSeg(Context c, String bookId) {
        return sameAsLoaded(c, bookId) ? PlaybackService.stateSeg : Prefs.lastPlaySeg(c);
    }

    public static String currentMode(Context c, String bookId) {
        Library.Book lb = bookId == null || bookId.length() == 0 ? null : Library.get(c, bookId);
        if (Library.isChatBook(lb)) {
            return ScriptBuilder.MODE_BEDTIME;
        }
        return sameAsLoaded(c, bookId) ? PlaybackService.stateMode : Prefs.lastPlayMode(c);
    }

    public static String currentVoiceLabel(Context c) {
        String v = Prefs.narratorVoice(c);
        if (v == null || v.length() == 0) {
            List<Characters.CharacterInfo> cs = Characters.load(c, currentBookId(c));
            Characters.CharacterInfo n = Characters.byId(Characters.NARRATOR, cs);
            if (n != null && n.voice != null && n.voice.length() > 0) {
                v = n.voice;
            }
        }
        int idx = parseInt(v, 0);
        if (v != null && v.length() == 0) {
            return "知夏";
        }
        if (idx >= 0 && idx < VOICE_NAMES.length) {
            return VOICE_NAMES[idx];
        }
        return "自定义声线";
    }

    public static String voiceName(String voice) {
        if (voice == null || voice.trim().length() == 0) {
            return VOICE_NAMES[0];
        }
        int idx = parseInt(voice.trim(), 0);
        if (idx >= 0 && idx < VOICE_NAMES.length) {
            return VOICE_NAMES[idx];
        }
        return "自定义声线";
    }

    private static int parseInt(String s, int fallback) {
        if (s == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable t) {
            return fallback;
        }
    }

    public static String currentSegText(Context c, String bookId) {
        if (sameAsLoaded(c, bookId) && PlaybackService.stateScript != null) {
            int seg = PlaybackService.stateSeg;
            if (seg >= 0 && seg < PlaybackService.stateScript.segs.size()) {
                return PlaybackService.stateScript.segs.get(seg).text;
            }
        }
        return "";
    }

    private static void restartAtCurrent(Activity a) {
        PlaybackService svc = PlaybackService.get();
        if (svc != null && PlaybackService.stateScript != null) {
            PlaybackService.seekToSeg(a, PlaybackService.stateSeg);
        }
    }

    // ---------------------------------------------------------------- small builders

    private static LinearLayout panelCol(Activity a) {
        LinearLayout box = Ui.col(a);
        box.setPadding(0, 0, 0, 0);
        return box;
    }

    private static LinearLayout header(Activity a, String title, String action, View.OnClickListener onAction) {
        LinearLayout row = Ui.row(a);
        TextView t = Ui.tv(a, title, 18, Ui.TEXT, true);
        row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (action != null) {
            TextView act = Ui.tv(a, action, 13, Ui.BRAND, true);
            act.setPadding(Ui.dp(a, 10), Ui.dp(a, 6), Ui.dp(a, 2), Ui.dp(a, 6));
            act.setClickable(true);
            act.setFocusable(true);
            if (onAction != null) {
                act.setOnClickListener(onAction);
            }
            row.addView(act);
        }
        LinearLayout.LayoutParams lp = Ui.lpMatchWrap();
        lp.bottomMargin = Ui.dp(a, 12);
        row.setLayoutParams(lp);
        return row;
    }

    private static LinearLayout cardRow(Activity a) {
        LinearLayout row = Ui.row(a);
        row.setBackground(Ui.bg(Ui.CARD, 14, a));
        row.setElevation(Ui.dp(a, 2));
        row.setPadding(Ui.dp(a, 12), Ui.dp(a, 12), Ui.dp(a, 12), Ui.dp(a, 12));
        LinearLayout.LayoutParams lp = Ui.lpMatchWrap();
        lp.bottomMargin = Ui.dp(a, 10);
        row.setLayoutParams(lp);
        return row;
    }

    private static TextView circleCtl(Activity a, String glyph, boolean active, int sizeDp, View.OnClickListener l) {
        TextView t = new TextView(a);
        t.setTextColor(active ? Ui.BRAND_INK : Ui.TEXT2);
        t.setGravity(Gravity.CENTER);
        t.setBackground(Ui.bg(active ? Ui.BRAND : Ui.FILL, 999, a));
        t.setClickable(true);
        t.setFocusable(true);
        String name = "more";
        String cd = "更多";
        if ("▶".equals(glyph)) {
            name = "play";
            cd = "播放";
        } else if ("Ⅱ".equals(glyph)) {
            name = "pause";
            cd = "暂停";
        } else if ("⏮".equals(glyph)) {
            name = "prev";
            cd = "上一首";
        } else if ("⏭".equals(glyph)) {
            name = "next";
            cd = "下一首";
        } else if ("＋".equals(glyph) || "+".equals(glyph)) {
            name = "plus";
            cd = "增加";
        } else if ("−".equals(glyph) || "-".equals(glyph)) {
            name = "minus";
            cd = "减少";
        } else if ("✕".equals(glyph)) {
            name = "close";
            cd = "移除";
        }
        t.setContentDescription(cd);
        // 旧字符 glyph 映射为 ic_nomi_* 双色图标居中绘制
        int iconDp = sizeDp <= 30 ? 15 : 18;
        int btnPx = Ui.dp(a, sizeDp);
        android.graphics.drawable.Drawable d = a.getDrawable(NomiRes.id(name));
        if (d != null) {
            d = d.mutate();
            d.setTint(t.getCurrentTextColor());
            int px = Ui.dp(a, iconDp);
            d.setBounds(0, 0, px, px);
            int pad = Math.max(0, (btnPx - px) / 2);
            t.setPadding(pad, 0, pad, 0);
            t.setCompoundDrawables(d, null, null, null);
        }
        t.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(a, sizeDp), Ui.dp(a, sizeDp)));
        if (l != null) {
            t.setOnClickListener(l);
        }
        return t;
    }

    private static TextView pillAction(Activity a, String text, int bg, int fg, View.OnClickListener l) {
        TextView t = new TextView(a);
        t.setText(text);
        t.setTextSize(12);
        t.setTypeface(Ui.SANS_MEDIUM);
        t.setTextColor(fg);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setPadding(Ui.dp(a, 12), Ui.dp(a, 7), Ui.dp(a, 12), Ui.dp(a, 7));
        t.setBackground(Ui.bg(bg, 999, a));
        t.setClickable(true);
        t.setFocusable(true);
        if (l != null) {
            t.setOnClickListener(l);
        }
        return t;
    }

    private static TextView note(Activity a, String text) {
        TextView t = Ui.tv(a, text, 11, Ui.TEXT3, false);
        t.setLineSpacing(Ui.dp(a, 2), 1.45f);
        t.setPadding(Ui.dp(a, 2), Ui.dp(a, 6), Ui.dp(a, 2), 0);
        return t;
    }

    private static View thinDivider(Activity a) {
        View v = new View(a);
        v.setBackgroundColor(Ui.LINE);
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(a, 0.7f))));
        return v;
    }

    // ================================================================ 三路混音 (§5.10)

    public static void showMix(final Activity a, final MixHost host) {
        final LinearLayout box = panelCol(a);
        box.addView(header(a, "三路混音", "停止全部", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Ambience.stop();
                Ambience.stopNoise();
                Ambience.stopMusic();
                Prefs.setAmbEnabled(a, false);
                MusicService.send(a, MusicService.ACTION_SYNC);
                dismissTracked();
                if (host != null) {
                    host.onChanged();
                }
            }
        }));

        // ---- music layer
        final boolean musicActive = Ambience.musicPlaying() || Ambience.isMusicPaused();
        LinearLayout mRow = cardRow(a);
        mRow.addView(iconBox(a, "♪", musicActive));
        LinearLayout mCol = Ui.col(a);
        LinearLayout.LayoutParams mclp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        mclp.leftMargin = Ui.dp(a, 10);
        mCol.setLayoutParams(mclp);
        final TextView mName = Ui.tv(a, "音乐", 13.5f, Ui.TEXT, true);
        mCol.addView(mName);
        final String mCur = Ambience.currentMusicName();
        String mStatus = mCur != null && mCur.length() > 0
                ? mCur + " · " + Ambience.musicPlayModeLabel(a) : "未选择曲目 · 点击曲名打开播放列表";
        final TextView mStat = Ui.tv(a, mStatus, 10.5f, Ui.TEXT3, false);
        mStat.setSingleLine(true);
        mStat.setEllipsize(TextUtils.TruncateAt.END);
        mStat.setPadding(0, Ui.dp(a, 2), 0, 0);
        mCol.addView(mStat);
        mRow.addView(mCol);
        final int mVol0 = Prefs.musicVolume(a);
        final TextView mPct = Ui.tnum(a, mVol0 + "%", 13, Ui.TEXT, true);
        mRow.addView(mPct);
        box.addView(mRow);
        View.OnClickListener openList = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // v0.9.3: the music row opens the standalone music page (info / 歌词·曲库).
                try {
                    a.startActivity(new android.content.Intent(a, MusicActivity.class));
                } catch (Throwable t) {
                    Ui.toast(a, "音乐页暂时无法打开");
                }
            }
        };
        mCol.setClickable(true);
        mCol.setOnClickListener(openList);

        LinearLayout mCtl = Ui.row(a);
        LinearLayout.LayoutParams mclp2 = Ui.lpMatchWrap();
        mclp2.bottomMargin = Ui.dp(a, 12);
        mCtl.setLayoutParams(mclp2);
        final TextView mPlay = circleCtl(a, Ambience.musicPlaying() ? "Ⅱ" : "▶", true, 30, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (Ambience.musicNames(a).isEmpty()) {
                    openList.onClick(v);
                    return;
                }
                Ambience.toggleMusic(a);
                MusicService.send(a, MusicService.ACTION_SYNC);
                refreshMix(a, host);
            }
        });
        mCtl.addView(circleCtl(a, "⏮", false, 30, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (Ambience.musicNames(a).isEmpty()) {
                    return;
                }
                Ambience.prevMusic(a);
                MusicService.send(a, MusicService.ACTION_SYNC);
                refreshMix(a, host);
            }
        }));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(Ui.dp(a, 30), Ui.dp(a, 30));
        plp.leftMargin = Ui.dp(a, 8);
        plp.rightMargin = Ui.dp(a, 8);
        mCtl.addView(mPlay, plp);
        mCtl.addView(circleCtl(a, "⏭", false, 30, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (Ambience.musicNames(a).isEmpty()) {
                    return;
                }
                Ambience.nextMusic(a);
                MusicService.send(a, MusicService.ACTION_SYNC);
                refreshMix(a, host);
            }
        }));
        SeekBar mSeek = Ui.seek(a, 100, mVol0);
        LinearLayout.LayoutParams mslp = new LinearLayout.LayoutParams(0, Ui.dp(a, 32), 1f);
        mslp.leftMargin = Ui.dp(a, 12);
        mSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) {
                    Prefs.setMusicVolume(a, p);
                    Ambience.setMusicVolume(p);
                    mPct.setText(p + "%");
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                if (host != null) {
                    host.onChanged();
                }
            }
        });
        mCtl.addView(mSeek, mslp);
        box.addView(mCtl);

        // ---- white noise layer
        final boolean noiseActive = Ambience.noisePlaying();
        LinearLayout nRow = cardRow(a);
        nRow.addView(iconBox(a, "≈", noiseActive));
        LinearLayout nCol = Ui.col(a);
        LinearLayout.LayoutParams nclp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        nclp.leftMargin = Ui.dp(a, 10);
        nCol.setLayoutParams(nclp);
        nCol.addView(Ui.tv(a, "白噪声", 13.5f, Ui.TEXT, true));
        String nStatus = noiseActive ? Ambience.labelFor(a, Ambience.currentNoiseId()) + " · 循环播放" : "未播放 · 选择一种背景音";
        final TextView nStat = Ui.tv(a, nStatus, 10.5f, Ui.TEXT3, false);
        nStat.setSingleLine(true);
        nStat.setEllipsize(TextUtils.TruncateAt.END);
        nStat.setPadding(0, Ui.dp(a, 2), 0, 0);
        nCol.addView(nStat);
        nRow.addView(nCol);
        final int nVol0 = Prefs.ambVolume(a);
        final TextView nPct = Ui.tnum(a, nVol0 + "%", 13, Ui.TEXT, true);
        nRow.addView(nPct);
        box.addView(nRow);

        LinearLayout nCtl = Ui.row(a);
        LinearLayout.LayoutParams nclp2 = Ui.lpMatchWrap();
        nclp2.bottomMargin = Ui.dp(a, 12);
        nCtl.setLayoutParams(nclp2);
        nCtl.addView(circleCtl(a, noiseActive ? "Ⅱ" : "▶", noiseActive, 30, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (Ambience.noisePlaying()) {
                    Ambience.stopNoise();
                    Prefs.setAmbEnabled(a, false);
                } else {
                    String id = Prefs.ambTrack(a);
                    if (id == null || id.length() == 0) {
                        id = Ambience.BUILTIN_IDS[0];
                    }
                    Ambience.playNoise(a, id, Prefs.ambVolume(a));
                    Prefs.setAmbTrack(a, id);
                    Prefs.setAmbEnabled(a, true);
                }
                refreshMix(a, host);
            }
        }));
        TextView pick = pillAction(a, "选曲", Ui.FILL, Ui.TEXT, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showNoisePicker(a, host);
            }
        });
        LinearLayout.LayoutParams plp2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(a, 30));
        plp2.leftMargin = Ui.dp(a, 10);
        nCtl.addView(pick, plp2);
        SeekBar nSeek = Ui.seek(a, 100, nVol0);
        LinearLayout.LayoutParams nslp = new LinearLayout.LayoutParams(0, Ui.dp(a, 32), 1f);
        nslp.leftMargin = Ui.dp(a, 12);
        nSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) {
                    Prefs.setAmbVolume(a, p);
                    Ambience.setVolume(p);
                    nPct.setText(p + "%");
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                if (host != null) {
                    host.onChanged();
                }
            }
        });
        nCtl.addView(nSeek, nslp);
        box.addView(nCtl);

        // ---- narration layer
        final int narr0 = Prefs.narrationVolume(a);
        final boolean playingNow = PlaybackService.get() != null || PlaybackService.statePlaying || PlaybackService.statePreparing;
        LinearLayout rRow = cardRow(a);
        rRow.addView(iconBox(a, "◉", narr0 > 0));
        LinearLayout rCol = Ui.col(a);
        LinearLayout.LayoutParams rclp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        rclp.leftMargin = Ui.dp(a, 10);
        rCol.setLayoutParams(rclp);
        rCol.addView(Ui.tv(a, "朗读", 13.5f, Ui.TEXT, true));
        final TextView rStat = Ui.tv(a, currentVoiceLabel(a) + " · " + ScriptBuilder.modeLabel(currentMode(a, currentBookId(a))), 10.5f, Ui.TEXT3, false);
        rStat.setSingleLine(true);
        rStat.setEllipsize(TextUtils.TruncateAt.END);
        rStat.setPadding(0, Ui.dp(a, 2), 0, 0);
        rCol.addView(rStat);
        rRow.addView(rCol);
        final TextView rPct = Ui.tnum(a, narr0 + "%", 13, narr0 > 0 ? Ui.TEXT : Ui.WARN, true);
        rRow.addView(rPct);
        box.addView(rRow);

        LinearLayout rCtl = Ui.row(a);
        LinearLayout.LayoutParams rclp2 = Ui.lpMatchWrap();
        rclp2.bottomMargin = Ui.dp(a, 4);
        rCtl.setLayoutParams(rclp2);
        final TextView rMute = pillAction(a, narr0 > 0 ? "静音" : "恢复", narr0 > 0 ? Ui.FILL : Ui.BRAND, narr0 > 0 ? Ui.TEXT : Ui.BRAND_INK, null);
        rCtl.addView(rMute);
        SeekBar rSeek = Ui.seek(a, 100, narr0);
        LinearLayout.LayoutParams rslp = new LinearLayout.LayoutParams(0, Ui.dp(a, 32), 1f);
        rslp.leftMargin = Ui.dp(a, 12);
        rSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            int last = -1;

            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) {
                    Prefs.setNarrationVolume(a, p);
                    rPct.setText(p + "%");
                    rPct.setTextColor(p > 0 ? Ui.TEXT : Ui.WARN);
                    rMute.setText(p > 0 ? "静音" : "恢复");
                    rMute.setBackground(Ui.bg(p > 0 ? Ui.FILL : Ui.BRAND, 999, a));
                    rMute.setTextColor(p > 0 ? Ui.TEXT : Ui.BRAND_INK);
                    if (last < 0) {
                        last = p;
                    }
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
                last = s.getProgress();
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                if (last >= 0) {
                    Prefs.setNarrationVolume(a, s.getProgress());
                }
                PlaybackService.setNarrationVolume(a, s.getProgress());
                // explicit re-speak with new volume from the current segment
                restartAtCurrent(a);
                if (host != null) {
                    host.onChanged();
                }
            }
        });
        rCtl.addView(rSeek, rslp);
        rMute.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int cur = Prefs.narrationVolume(a);
                if (cur > 0) {
                    Prefs.sp(a).edit().putInt("narr_last_vol", cur).apply();
                    Prefs.setNarrationVolume(a, 0);
                } else {
                    int back = Prefs.sp(a).getInt("narr_last_vol", 80);
                    Prefs.setNarrationVolume(a, back > 0 ? back : 80);
                }
                PlaybackService.setNarrationVolume(a, Prefs.narrationVolume(a));
                restartAtCurrent(a);
                refreshMix(a, host);
            }
        });
        box.addView(rCtl);

        // ---- 平衡音量（响度稳定）+ 朗读时自动播放音乐
        LinearLayout group = Ui.col(a);
        group.setBackground(Ui.bg(Ui.CARD, 12, a));
        group.setElevation(Ui.dp(a, 2));
        LinearLayout.LayoutParams glp = Ui.lpMatchWrap();
        glp.topMargin = Ui.dp(a, 8);
        group.setLayoutParams(glp);
        group.addView(Ui.toggleRow(a, "平衡音量（响度稳定）", "稳定朗读与音乐响度差，防止深夜忽大忽小", Prefs.balanceVolume(a), new Ui.OnToggle() {
            @Override
            public void onChange(boolean checked) {
                Prefs.setBalanceVolume(a, checked);
                Ambience.setNarrationDucked(PlaybackService.statePlaying && checked);
                if (host != null) {
                    host.onChanged();
                }
            }
        }));
        Ui.listDivider(a, group, 14);
        group.addView(Ui.toggleRow(a, "朗读时自动播放音乐", "开始朗读时自动播放音乐层，停止朗读时淡出", Prefs.musicEnabled(a), new Ui.OnToggle() {
            @Override
            public void onChange(boolean checked) {
                Prefs.setMusicEnabled(a, checked);
                if (host != null) {
                    host.onChanged();
                }
            }
        }));
        box.addView(group);
        box.addView(note(a, "三路音量互不影响并保存在本机；定时到点后音乐与白噪声一并淡出。"));
        show(a, null, box);
    }

    private static void refreshMix(Activity a, MixHost host) {
        dismissTracked();
        if (host != null) {
            host.onChanged();
        }
        showMix(a, host);
    }

    private static FrameLayout iconBox(Activity a, String glyph, boolean active) {
        String name = "more";
        if ("♪".equals(glyph)) {
            name = "music";
        } else if ("≈".equals(glyph)) {
            name = "whitenoise";
        } else if ("◉".equals(glyph)) {
            name = "voice";
        } else if ("✦".equals(glyph)) {
            name = "sparkle";
        }
        FrameLayout box = new FrameLayout(a);
        box.setBackground(Ui.bg(active ? Ui.BRAND_SOFT : Ui.FILL, 10, a));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Ui.dp(a, 15), Ui.dp(a, 15));
        lp.gravity = Gravity.CENTER;
        box.addView(Ui.icon(a, name, active ? Ui.BRAND : Ui.TEXT2, 15), lp);
        box.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(a, 30), Ui.dp(a, 30)));
        return box;
    }

    // ================================================================ 白噪声选曲 (§5.10)

    public static void showNoisePicker(final Activity a, final MixHost host) {
        final LinearLayout box = panelCol(a);
        box.addView(header(a, "选择白噪声", "停止", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Ambience.stopNoise();
                Prefs.setAmbEnabled(a, false);
                dismissTracked();
                if (host != null) {
                    host.onChanged();
                }
            }
        }));
        String cur = Ambience.currentNoiseId();
        for (int i = 0; i < Ambience.BUILTIN_IDS.length; i++) {
            final String id = Ambience.BUILTIN_IDS[i];
            boolean selected = Ambience.noisePlaying() && id.equals(cur);
            LinearLayout row = Ui.row(a);
            row.setBackground(selected ? Ui.bg(Ui.BRAND_SOFT, 12, a) : Ui.bg(Ui.CARD, 12, a));
            row.setElevation(Ui.dp(a, 2));
            row.setPadding(Ui.dp(a, 14), Ui.dp(a, 12), Ui.dp(a, 14), Ui.dp(a, 12));
            LinearLayout.LayoutParams lp = Ui.lpMatchWrap();
            lp.bottomMargin = Ui.dp(a, 8);
            row.setLayoutParams(lp);
            row.addView(Ui.tv(a, Ambience.BUILTIN_LABELS[i], 14, selected ? Ui.BRAND : Ui.TEXT, selected));
            row.addView(Ui.flex(a));
            row.addView(Ui.tv(a, selected ? "播放中" : (id.equals(Prefs.ambTrack(a)) ? "上次选择" : "选择"), 11, selected ? Ui.BRAND : Ui.TEXT3, false));
            row.setClickable(true);
            row.setFocusable(true);
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (Ambience.noisePlaying() && id.equals(Ambience.currentNoiseId())) {
                        Ambience.stopNoise();
                        Prefs.setAmbEnabled(a, false);
                    } else {
                        Ambience.playNoise(a, id, Prefs.ambVolume(a));
                        Prefs.setAmbTrack(a, id);
                        Prefs.setAmbEnabled(a, true);
                    }
                    dismissTracked();
                    if (host != null) {
                        host.onChanged();
                    }
                }
            });
            box.addView(row);
        }
        box.addView(note(a, "选曲后立即循环播放；三路混音中可单独调节白噪声音量。"));
        show(a, null, box);
    }

    // ================================================================ 睡眠定时 (§5.11)

    /** v5 睡眠定时双色月相渐变圆环（#8A8EFF → #E6B86E）。 */
    private static final class TimerRingView extends View {
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF oval = new RectF();
        private float frac = 1f;
        private boolean active = false;

        TimerRingView(Context c) {
            super(c);
            float sw = Ui.dp(c, 7);
            trackPaint.setStyle(Paint.Style.STROKE);
            trackPaint.setStrokeWidth(sw);
            trackPaint.setColor(Ui.FILL);
            arcPaint.setStyle(Paint.Style.STROKE);
            arcPaint.setStrokeWidth(sw);
            arcPaint.setStrokeCap(Paint.Cap.ROUND);
        }

        void setProgress(float fraction, boolean isActive) {
            float f = Math.max(0.03f, Math.min(1f, fraction));
            if (Math.abs(f - frac) > 0.004f || active != isActive) {
                frac = f;
                active = isActive;
                invalidate();
            }
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            float pad = Ui.dp(getContext(), 7);
            oval.set(pad, pad, w - pad, h - pad);
            arcPaint.setShader(new LinearGradient(0, 0, w, h, Ui.BRAND, Ui.GOLD, Shader.TileMode.CLAMP));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            canvas.drawOval(oval, trackPaint);
            if (active) {
                canvas.drawArc(oval, -90f, 360f * frac, false, arcPaint);
            }
        }
    }

    public static void showTimer(final Activity a, final Changed cb) {
        final LinearLayout box = panelCol(a);
        final int[] selMin = {Prefs.timerLastMinutes(a) > 0 ? Math.min(Prefs.TIMER_MAX_MINUTES, Prefs.timerLastMinutes(a)) : 30};
        final Handler h = new Handler(Looper.getMainLooper());
        final TextView[] big = new TextView[1];
        final TextView[] desc = new TextView[1];
        final EditText[] stepVal = new EditText[1];
        final boolean[] syncingStep = {false};
        final TextView[] startRef = new TextView[1];
        final TextView[] presets = new TextView[6];
        final int[] presetVals = {5, 10, 15, 30, 45, 60};
        final TimerRingView ring = new TimerRingView(a);

        final Runnable syncStart = new Runnable() {
            @Override
            public void run() {
                if (startRef[0] != null) {
                    startRef[0].setText((SleepTimer.active() ? "重新计时 · " : "开始计时 · ") + selMin[0] + " 分钟");
                }
            }
        };

        box.addView(header(a, "睡眠定时", "取消定时", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                SleepTimer.cancel();
                Prefs.setPendingRepeat(a, false);
                dismissTracked();
                if (cb != null) {
                    cb.onChanged();
                }
            }
        }));

        // v5 双色月相渐变圆环包裹等宽倒计时
        FrameLayout ringWrap = new FrameLayout(a);
        int ringPx = Ui.dp(a, 156);
        ringWrap.addView(ring, new FrameLayout.LayoutParams(ringPx, ringPx));
        LinearLayout ringCenter = Ui.col(a);
        ringCenter.setGravity(Gravity.CENTER);
        big[0] = Ui.tnum(a, "00:00", 30, Ui.TEXT, true);
        big[0].setGravity(Gravity.CENTER);
        ringCenter.addView(big[0], Ui.lpWrap());
        TextView ringSub = Ui.tv(a, "月相定时", 10, Ui.GOLD, true);
        ringSub.setPadding(0, Ui.dp(a, 3), 0, 0);
        ringCenter.addView(ringSub, Ui.lpWrap());
        FrameLayout.LayoutParams rclp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rclp.gravity = Gravity.CENTER;
        ringWrap.addView(ringCenter, rclp);
        LinearLayout.LayoutParams rwlp = new LinearLayout.LayoutParams(ringPx, ringPx);
        rwlp.gravity = Gravity.CENTER_HORIZONTAL;
        rwlp.topMargin = Ui.dp(a, 4);
        box.addView(ringWrap, rwlp);

        desc[0] = Ui.tv(a, "剩余时间 · 到点停止全部音频", 11, Ui.TEXT3, false);
        desc[0].setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams dlp = Ui.lpMatchWrap();
        dlp.topMargin = Ui.dp(a, 8);
        dlp.bottomMargin = Ui.dp(a, 14);
        box.addView(desc[0], dlp);

        // presets 3 x 2
        for (int r = 0; r < 2; r++) {
            LinearLayout row = Ui.row(a);
            LinearLayout.LayoutParams rlp = Ui.lpMatchWrap();
            rlp.bottomMargin = Ui.dp(a, 8);
            row.setLayoutParams(rlp);
            for (int c = 0; c < 3; c++) {
                final int idx = r * 3 + c;
                final int mins = presetVals[idx];
                TextView b = new TextView(a);
                b.setText(mins + " 分钟");
                b.setTextSize(13);
                b.setGravity(Gravity.CENTER);
                b.setLayoutParams(new LinearLayout.LayoutParams(0, Ui.dp(a, 44), 1f));
                if (c > 0) {
                    LinearLayout.LayoutParams p = (LinearLayout.LayoutParams) b.getLayoutParams();
                    p.leftMargin = Ui.dp(a, 8);
                    b.setLayoutParams(p);
                }
                b.setClickable(true);
                b.setFocusable(true);
                b.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        selMin[0] = mins;
                        applyTimer(a, mins);
                        stylePresets(a, presets, presetVals, selMin[0]);
                        syncingStep[0] = true;
                        stepVal[0].setText(String.valueOf(selMin[0]));
                        stepVal[0].setSelection(stepVal[0].getText().length());
                        syncingStep[0] = false;
                        syncStart.run();
                        paintCountdown(big[0], desc[0], ring, selMin[0]);
                        if (cb != null) {
                            cb.onChanged();
                        }
                    }
                });
                presets[idx] = b;
                row.addView(b);
            }
            box.addView(row);
        }

        // custom stepper
        LinearLayout custom = Ui.row(a);
        LinearLayout.LayoutParams cuslp = Ui.lpMatchWrap();
        cuslp.topMargin = Ui.dp(a, 6);
        cuslp.bottomMargin = Ui.dp(a, 12);
        custom.setLayoutParams(cuslp);
        LinearLayout ccol = Ui.col(a);
        ccol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ccol.addView(Ui.tv(a, "自定义时长", 13.5f, Ui.TEXT, false));
        ccol.addView(Ui.tv(a, "1 ~ 480 分钟", 10.5f, Ui.TEXT3, false));
        custom.addView(ccol);
        custom.addView(circleCtl(a, "−", false, 30, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selMin[0] = Math.max(1, selMin[0] - 1);
                syncingStep[0] = true;
                stepVal[0].setText(String.valueOf(selMin[0]));
                stepVal[0].setSelection(stepVal[0].getText().length());
                syncingStep[0] = false;
                stylePresets(a, presets, presetVals, selMin[0]);
                syncStart.run();
            }
        }));
        final EditText stepEdit = new EditText(a);
        stepEdit.setText(String.valueOf(selMin[0]));
        stepEdit.setTextSize(15f);
        stepEdit.setTypeface(Ui.MONO_BOLD);
        stepEdit.setTextColor(Ui.TEXT);
        stepEdit.setGravity(Gravity.CENTER);
        stepEdit.setSingleLine(true);
        stepEdit.setInputType(InputType.TYPE_CLASS_NUMBER);
        stepEdit.setFilters(new InputFilter[]{new InputFilter.LengthFilter(3)});
        stepEdit.setBackground(Ui.bgStroke(Ui.FILL, 10, Ui.LINE, 0.8f, a));
        stepEdit.setPadding(Ui.dp(a, 6), Ui.dp(a, 4), Ui.dp(a, 6), Ui.dp(a, 4));
        stepEdit.setContentDescription("输入自定义分钟数");
        stepEdit.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (syncingStep[0]) {
                    return;
                }
                String txt = s == null ? "" : s.toString().trim();
                if (txt.length() == 0) {
                    return;
                }
                try {
                    int val = Integer.parseInt(txt);
                    if (val > Prefs.TIMER_MAX_MINUTES) {
                        val = Prefs.TIMER_MAX_MINUTES;
                        syncingStep[0] = true;
                        stepEdit.setText(String.valueOf(val));
                        stepEdit.setSelection(stepEdit.getText().length());
                        syncingStep[0] = false;
                    }
                    if (val >= 1) {
                        selMin[0] = val;
                        stylePresets(a, presets, presetVals, selMin[0]);
                        syncStart.run();
                    }
                } catch (Throwable ignored) {
                }
            }
        });
        stepVal[0] = stepEdit;
        LinearLayout.LayoutParams selp = new LinearLayout.LayoutParams(Ui.dp(a, 58), Ui.dp(a, 34));
        selp.leftMargin = Ui.dp(a, 8);
        selp.rightMargin = Ui.dp(a, 8);
        custom.addView(stepEdit, selp);
        custom.addView(circleCtl(a, "＋", false, 30, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selMin[0] = Math.min(Prefs.TIMER_MAX_MINUTES, selMin[0] + 1);
                syncingStep[0] = true;
                stepVal[0].setText(String.valueOf(selMin[0]));
                stepVal[0].setSelection(stepVal[0].getText().length());
                syncingStep[0] = false;
                stylePresets(a, presets, presetVals, selMin[0]);
                syncStart.run();
            }
        }));
        box.addView(custom);

        final TextView start = Ui.primaryBtn(a, (SleepTimer.active() ? "重新计时 · " : "开始计时 · ") + selMin[0] + " 分钟", 46);
        startRef[0] = start;
        start.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                applyTimer(a, selMin[0]);
                paintCountdown(big[0], desc[0], ring, selMin[0]);
                syncStart.run();
                if (cb != null) {
                    cb.onChanged();
                }
            }
        });
        box.addView(start);

        // toggles
        LinearLayout group = Ui.col(a);
        group.setBackground(Ui.bg(Ui.CARD, 12, a));
        group.setElevation(Ui.dp(a, 2));
        LinearLayout.LayoutParams glp = Ui.lpMatchWrap();
        glp.topMargin = Ui.dp(a, 12);
        group.setLayoutParams(glp);
        group.addView(Ui.toggleRow(a, "本章播完停止", "只停止播放并道晚安，不退出、不询问", Prefs.sleepChapterEnd(a), new Ui.OnToggle() {
            @Override
            public void onChange(boolean checked) {
                Prefs.setSleepChapterEnd(a, checked);
                if (cb != null) {
                    cb.onChanged();
                }
            }
        }));
        Ui.listDivider(a, group, 14);
        group.addView(Ui.toggleRow(a, "计时结束退出软件", "到点停止全部音频并退出前台界面与播放服务", Prefs.timerExit(a), new Ui.OnToggle() {
            @Override
            public void onChange(boolean checked) {
                Prefs.setTimerExit(a, checked);
                if (cb != null) {
                    cb.onChanged();
                }
            }
        }));
        box.addView(group);
        box.addView(note(a, "锁屏与深度睡眠期间精准计时；到点平滑渐弱停止全部音频。"));
        stylePresets(a, presets, presetVals, selMin[0]);
        paintCountdown(big[0], desc[0], ring, selMin[0]);

        show(a, null, box);
        final Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (tracked == null) {
                    return;
                }
                try {
                    if (!tracked.isShowing()) {
                        return;
                    }
                } catch (Throwable t) {
                    return;
                }
                paintCountdown(big[0], desc[0], ring, selMin[0]);
                h.postDelayed(this, 500);
            }
        };
        h.postDelayed(tick, 500);
    }

    private static void stylePresets(Activity a, TextView[] presets, int[] vals, int selMin) {
        for (int i = 0; i < presets.length; i++) {
            if (presets[i] == null) {
                continue;
            }
            boolean on = vals[i] == selMin;
            presets[i].setTextColor(on ? Ui.BRAND_INK : Ui.TEXT);
            presets[i].setTypeface(on ? Ui.SANS_BOLD : Ui.SANS_MEDIUM);
            presets[i].setBackground(on ? Ui.brandGrad(a, 12) : Ui.bg(Ui.CARD, 12, a));
            presets[i].setElevation(Ui.dp(a, on ? 3 : 2));
        }
    }

    private static void paintCountdown(TextView big, TextView desc, TimerRingView ring, int totalMin) {
        if (SleepTimer.active()) {
            long rem = SleepTimer.remainingMs();
            big.setText(SleepTimer.format(rem));
            big.setTextColor(Ui.TEXT);
            desc.setText("剩余时间 · " + (SleepTimer.label().length() > 0 ? SleepTimer.label() + " · " : "") + "到点停止全部音频");
            if (ring != null) {
                long totalMs = Math.max(60000L, totalMin * 60000L);
                ring.setProgress(rem / (float) totalMs, true);
            }
        } else {
            big.setText("未设定");
            big.setTextColor(Ui.TEXT3);
            desc.setText("剩余时间 · 到点停止全部音频");
            if (ring != null) {
                ring.setProgress(0f, false);
            }
        }
    }

    private static void applyTimer(Activity a, int mins) {
        int m = Math.max(1, Math.min(Prefs.TIMER_MAX_MINUTES, mins));
        SleepTimer.set(a, m * 60000L, m + " 分钟后");
        Prefs.setTimerLastMinutes(a, m);
        Prefs.setPendingRepeat(a, false);
    }

    // ================================================================ 朗读模式与角色 (§5.12)

    public static void showModes(final Activity a, final Changed cb) {
        final String bid = currentBookId(a);
        final List<Characters.CharacterInfo> chars = bid.length() == 0 ? new ArrayList<Characters.CharacterInfo>() : Characters.load(a, bid);
        final LinearLayout box = panelCol(a);
        box.addView(header(a, "朗读模式与角色", "本书 " + chars.size() + " 个角色", null));

        String[] hints = new String[ScriptBuilder.MODES.length];
        for (int i = 0; i < ScriptBuilder.MODES.length; i++) {
            hints[i] = ScriptBuilder.modeHint(ScriptBuilder.MODES[i]);
        }
        String curMode = currentMode(a, bid);
        final boolean chatAsset = Library.isChatBook(bid.length() == 0 ? null : Library.get(a, bid));
        TtsProviders.Provider modeVp = Prefs.activeProvider(a);
        final boolean systemTts = modeVp != null && ("system".equals(modeVp.type) || "system".equals(modeVp.id));
        if (chatAsset) {
            TextView lockNote = Ui.tv(a, "此资产来自「AI 哄睡对话」，朗读时严格锁定为「哄睡故事」模式，不能切换为通读 / 扮演读书 / 说书 / 翻译听。", 11.5f, Ui.WARN, false);
            lockNote.setLineSpacing(Ui.dp(a, 2), 1.4f);
            lockNote.setPadding(Ui.dp(a, 2), 0, Ui.dp(a, 2), Ui.dp(a, 8));
            box.addView(lockNote);
        }
        int rows = (ScriptBuilder.MODES.length + 1) / 2;
        for (int r = 0; r < rows; r++) {
            LinearLayout row = Ui.row(a);
            row.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams rlp = Ui.lpMatchWrap();
            rlp.bottomMargin = Ui.dp(a, 10);
            row.setLayoutParams(rlp);
            for (int c = 0; c < 2; c++) {
                final int idx = r * 2 + c;
                if (idx >= ScriptBuilder.MODES.length) {
                    // 保持最后一行左对齐：补一个等宽占位
                    View pad = new View(a);
                    LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(0, 1, 1f);
                    if (c > 0) {
                        plp.leftMargin = Ui.dp(a, 10);
                    }
                    row.addView(pad, plp);
                    continue;
                }
                final String m = ScriptBuilder.MODES[idx];
                boolean on = m.equals(curMode);
                boolean sysLocked = systemTts && ScriptBuilder.MODE_ROLE.equals(m);
                boolean locked = (chatAsset && !ScriptBuilder.MODE_BEDTIME.equals(m)) || sysLocked;
                String iconName = "read-flow";
                String shortSub = "整理乱码断句，不改情节";
                if (ScriptBuilder.MODE_ROLE.equals(m)) {
                    iconName = "roles";
                    shortSub = "分轨旁白对白，推断音色";
                } else if (ScriptBuilder.MODE_THREE.equals(m)) {
                    iconName = "storyteller";
                    shortSub = "全书改编为说书文";
                } else if (ScriptBuilder.MODE_BEDTIME.equals(m)) {
                    iconName = "lullaby";
                    shortSub = "磨耳朵韵律 + 助眠引导";
                }
                LinearLayout card = Ui.col(a);
                card.setGravity(Gravity.CENTER_VERTICAL);
                if (on) {
                    card.setBackground(Ui.bgStroke(Ui.alpha(Ui.BRAND, 0.14f), 14, Ui.BRAND, 1.5f, a));
                } else {
                    card.setBackground(Ui.bgStroke(Ui.CARD, 14, Ui.LINE, 0.6f, a));
                }
                card.setElevation(Ui.dp(a, 2));
                card.setPadding(Ui.dp(a, 13), Ui.dp(a, 12), Ui.dp(a, 12), Ui.dp(a, 12));
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, Ui.dp(a, 74), 1f);
                if (c > 0) {
                    clp.leftMargin = Ui.dp(a, 10);
                }
                card.setLayoutParams(clp);

                LinearLayout titleRow = Ui.row(a);
                titleRow.setGravity(Gravity.CENTER_VERTICAL);
                int icColor = on ? Ui.BRAND : (ScriptBuilder.MODE_BEDTIME.equals(m) ? Ui.GOLD : Ui.BRAND);
                titleRow.addView(Ui.icon(a, iconName, locked ? Ui.TEXT3 : icColor, 16));
                TextView mt = Ui.tv(a, ScriptBuilder.MODE_LABELS[idx], 14, on ? Ui.BRAND : Ui.TEXT, true);
                mt.setSingleLine(true);
                mt.setPadding(Ui.dp(a, 7), 0, 0, 0);
                titleRow.addView(mt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                if (locked) {
                    titleRow.addView(Ui.icon(a, "lock", Ui.TEXT3, 12));
                }
                card.addView(titleRow, Ui.lpMatchWrap());

                String hintText = chatAsset && !ScriptBuilder.MODE_BEDTIME.equals(m)
                        ? "已锁定「哄睡故事」"
                        : (sysLocked ? "需切换诺眠离线语音" : shortSub);
                TextView h = Ui.tv(a, hintText, 11, Ui.TEXT3, false);
                h.setSingleLine(true);
                h.setEllipsize(TextUtils.TruncateAt.END);
                h.setPadding(0, Ui.dp(a, 6), 0, 0);
                card.addView(h, Ui.lpMatchWrap());

                card.setAlpha(locked ? 0.55f : 1f);
                card.setClickable(true);
                card.setFocusable(true);
                card.setContentDescription(ScriptBuilder.MODE_LABELS[idx] + "：" + hints[idx]);
                card.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (bid.length() == 0 || Library.get(a, bid) == null) {
                            Ui.toast(a, "先在「资产」里选一本书");
                            return;
                        }
                        if (Library.isChatBook(Library.get(a, bid)) && !ScriptBuilder.MODE_BEDTIME.equals(m)) {
                            Ui.toast(a, "AI 哄睡对话资产仅支持「哄睡故事」模式");
                            return;
                        }
                        if (systemTts && ScriptBuilder.MODE_ROLE.equals(m)) {
                            Ui.toast(a, "系统 TTS 不支持「扮演读书」，请先切换到诺眠离线语音");
                            return;
                        }
                        switchMode(a, bid, m, cb);
                    }
                });
                row.addView(card);
            }
            box.addView(row);
        }

        // v1.2.0+: 「翻译听」是原文 AI 朗读时的小开关（不再作为独立模式卡片）
        LinearLayout tlWrap = Ui.col(a);
        LinearLayout.LayoutParams tllp = Ui.lpMatchWrap();
        tllp.topMargin = Ui.dp(a, 2);
        tllp.bottomMargin = Ui.dp(a, 8);
        tlWrap.setLayoutParams(tllp);
        tlWrap.setBackground(Ui.bg(Ui.CARD, 12, a));
        tlWrap.setElevation(Ui.dp(a, 2));
        tlWrap.addView(Ui.toggleRow(a, "翻译听（外文 → 中文）", "原文 AI 朗读时的小开关：开启后按预读窗口把外文实时翻译为自然流畅的中文，再按当前朗读模式处理并自动匹配中文声线；译文缓存计入缓存管理（需先配置 AI 模型）", Prefs.translateListen(a), new Ui.OnToggle() {
            @Override
            public void onChange(boolean on) {
                if (chatAsset) {
                    Prefs.setTranslateListen(a, false);
                    Ui.toast(a, "哄睡对话资产已锁定「哄睡故事」，无需翻译听");
                    dismissTracked();
                    showModes(a, cb);
                    return;
                }
                if (on && !NarrationGenerator.aiAvailable(a)) {
                    Prefs.setTranslateListen(a, false);
                    dismissTracked();
                    showAiKeyRequiredNotice(a, "翻译听", "「翻译听」需要调用你自配的 AI 模型实时将外文译为中文并匹配中文声线朗读。请先配置至少一个可用的 AI API Key。");
                    return;
                }
                Prefs.setTranslateListen(a, on);
                Ui.toast(a, on ? "已开启翻译听：外文原文将实时翻译为中文朗读" : "已关闭翻译听：按原文语言朗读");
                // 已加载同一本书时按新开关重读当前段，立即生效
                if (bid.length() > 0 && sameAsLoaded(a, bid)) {
                    PlaybackService.play(a, bid, PlaybackService.stateChapter, PlaybackService.stateMode, PlaybackService.stateSeg);
                }
                if (cb != null) {
                    cb.onChanged();
                }
            }
        }), Ui.lpMatchWrap());
        box.addView(tlWrap);

        if (chars.isEmpty()) {
            TextView empty = Ui.tv(a, "本书还没有识别到角色。开始朗读「扮演读书」时会自动识别；也可以在下方按全书重新识别。", 12, Ui.TEXT3, false);
            empty.setLineSpacing(Ui.dp(a, 2), 1.4f);
            empty.setPadding(Ui.dp(a, 2), Ui.dp(a, 8), Ui.dp(a, 2), Ui.dp(a, 6));
            box.addView(empty);
        } else {
            for (int i = 0; i < chars.size(); i++) {
                final int index = i;
                final Characters.CharacterInfo ci = chars.get(i);
                LinearLayout row = Ui.row(a);
                row.setBackground(Ui.bg(Ui.CARD, 12, a));
                row.setElevation(Ui.dp(a, 2));
                row.setPadding(Ui.dp(a, 12), Ui.dp(a, 10), Ui.dp(a, 12), Ui.dp(a, 10));
                LinearLayout.LayoutParams rlp = Ui.lpMatchWrap();
                rlp.bottomMargin = Ui.dp(a, 8);
                row.setLayoutParams(rlp);
                row.addView(avatarCircle(a, ci.name, ci.color, 36));
                LinearLayout col = Ui.col(a);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                clp.leftMargin = Ui.dp(a, 10);
                col.setLayoutParams(clp);
                String nm = ci.name == null || ci.name.length() == 0 ? "角色 " + (i + 1) : ci.name;
                col.addView(Ui.tv(a, nm, 13.5f, Ui.TEXT, true));
                col.addView(Ui.tv(a, "音色 " + voiceName(ci.voice) + " · 音高 " + String.format(Locale.US, "%.2f", ci.pitch) + " · 语速 " + String.format(Locale.US, "%.2f", ci.rate), 10.5f, Ui.TEXT3, false));
                row.addView(col);
                row.addView(Ui.icon(a, "chev", Ui.TEXT3, 15));
                row.setClickable(true);
                row.setFocusable(true);
                row.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showCharEdit(a, bid, index, cb);
                    }
                });
                box.addView(row);
            }
        }

        // AI recognize roles (gold + PRO)
        LinearLayout aiRow = Ui.row(a);
        aiRow.setBackground(Ui.bg(Ui.CARD, 12, a));
        aiRow.setElevation(Ui.dp(a, 2));
        aiRow.setPadding(Ui.dp(a, 12), Ui.dp(a, 11), Ui.dp(a, 12), Ui.dp(a, 11));
        LinearLayout.LayoutParams ailp = Ui.lpMatchWrap();
        ailp.topMargin = Ui.dp(a, 6);
        aiRow.setLayoutParams(ailp);
        aiRow.addView(iconBox(a, "✦", false));
        LinearLayout aiCol = Ui.col(a);
        LinearLayout.LayoutParams aclp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        aclp.leftMargin = Ui.dp(a, 10);
        aiCol.setLayoutParams(aclp);
        aiCol.addView(Ui.tv(a, "AI 识别角色", 13.5f, Ui.GOLD, true));
        aiCol.addView(Ui.tv(a, "按全书重新识别有台词的角色", 10.5f, Ui.TEXT3, false));
        aiRow.addView(aiCol);
        aiRow.addView(Ui.statePill(a, "PRO", 2));
        aiRow.setClickable(true);
        aiRow.setFocusable(true);
        aiRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                aiRecognizeRoles(a, bid, cb);
            }
        });
        box.addView(aiRow);
        box.addView(note(a, "角色声线用于「扮演读书」；情绪（愤怒、温柔、耳语等）会自动微调音高、语速与音量。"));
        show(a, null, box);
    }

    private static TextView avatarCircle(Activity a, String name, int color, int sizeDp) {
        TextView v = new TextView(a);
        String t = name == null || name.trim().length() == 0 ? "角" : name.trim();
        v.setText(new String(Character.toChars(t.codePointAt(0))));
        v.setTextSize(Math.max(12f, sizeDp / 2.5f));
        v.setTypeface(Ui.SANS_BOLD);
        v.setTextColor(0xFFFFFFFF);
        v.setGravity(Gravity.CENTER);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{lighten(color), color});
        g.setShape(GradientDrawable.OVAL);
        v.setBackground(g);
        v.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(a, sizeDp), Ui.dp(a, sizeDp)));
        return v;
    }

    private static int lighten(int color) {
        int r = Math.min(255, ((color >> 16) & 0xFF) + 36);
        int g = Math.min(255, ((color >> 8) & 0xFF) + 36);
        int b = Math.min(255, (color & 0xFF) + 36);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static void aiRecognizeRoles(final Activity a, final String bid, final Changed cb) {
        if (bid == null || bid.length() == 0 || Library.get(a, bid) == null) {
            Ui.toast(a, "先在「资产」里选一本书");
            return;
        }
        final LlmClient.LlmConfig cfg = Prefs.llm(a);
        if (!cfg.ok()) {
            Ui.toast(a, "请先在「设置 → 高级与开发者 → AI 设置」配置模型");
            return;
        }
        Ui.toast(a, "正在 AI 识别角色，请稍候…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final Library.Book b = Library.get(a.getApplicationContext(), bid);
                    if (b == null) {
                        return;
                    }
                    BookParser.BookContent content = Library.parseBook(a.getApplicationContext(), b);
                    if (content == null || content.chapters.isEmpty()) {
                        throw new Exception("没有可读取的正文");
                    }
                    StringBuilder sb = new StringBuilder();
                    int ch = currentChapter(a.getApplicationContext(), bid);
                    if (ch >= 0 && ch < content.chapters.size()) {
                        String t = content.chapters.get(ch).text;
                        if (t != null) {
                            sb.append(t.length() > 4000 ? t.substring(0, 4000) : t);
                        }
                    }
                    for (int i = 0; i < content.chapters.size() && sb.length() < 7500; i++) {
                        if (i == ch) {
                            continue;
                        }
                        String t = content.chapters.get(i).text;
                        if (t != null && sb.length() < 7500) {
                            sb.append("\n").append(t.length() > 1500 ? t.substring(0, 1500) : t);
                        }
                    }
                    final List<Characters.CharacterInfo> found = LlmClient.extractCharacters(cfg, sb.toString());
                    final List<Characters.CharacterInfo> old = Characters.load(a.getApplicationContext(), bid);
                    // merge: keep existing edits for characters with the same name
                    final List<Characters.CharacterInfo> merged = new ArrayList<>();
                    final java.util.Set<String> seen = new java.util.HashSet<>();
                    for (Characters.CharacterInfo n : found) {
                        if (n.name == null || n.name.trim().length() == 0 || seen.contains(n.name)) {
                            continue;
                        }
                        seen.add(n.name);
                        boolean kept = false;
                        for (Characters.CharacterInfo o : old) {
                            if (n.name.equals(o.name)) {
                                o.aliases = n.aliases != null && n.aliases.length() > 0 ? n.aliases : o.aliases;
                                o.persona = n.persona != null && n.persona.length() > 0 ? n.persona : o.persona;
                                if (o.voice == null || o.voice.length() == 0) {
                                    o.voice = n.voice;
                                }
                                merged.add(o);
                                kept = true;
                                break;
                            }
                        }
                        if (!kept) {
                            n.id = Characters.nextId(merged);
                            merged.add(n);
                        }
                    }
                    if (merged.isEmpty()) {
                        for (Characters.CharacterInfo o : old) {
                            merged.add(o);
                        }
                    }
                    Characters.save(a.getApplicationContext(), bid, merged);
                    a.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            Ui.toast(a, "已识别 " + merged.size() + " 个角色");
                            dismissTracked();
                            if (cb != null) {
                                cb.onChanged();
                            }
                            showModes(a, cb);
                        }
                    });
                } catch (final Throwable t) {
                    a.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            String msg = t.getMessage() == null ? t.toString() : t.getMessage();
                            Ui.toast(a, "AI 识别失败：" + msg);
                        }
                    });
                }
            }
        }, "nomi-ai-roles").start();
    }

    private static void showCharEdit(final Activity a, final String bid, final int index, final Changed cb) {
        final List<Characters.CharacterInfo> chars = Characters.load(a, bid);
        if (index < 0 || index >= chars.size()) {
            return;
        }
        final Characters.CharacterInfo ci = chars.get(index);
        final LinearLayout box = panelCol(a);
        box.addView(header(a, (ci.name == null || ci.name.length() == 0 ? "角色" : ci.name) + " · 声线编辑", null, null));

        final int[] voiceSel = {parseInt(ci.voice, -1)};
        box.addView(Ui.label(a, "音色"));
        for (int r = 0; r < 2; r++) {
            LinearLayout row = Ui.row(a);
            LinearLayout.LayoutParams rlp = Ui.lpMatchWrap();
            rlp.bottomMargin = Ui.dp(a, 6);
            row.setLayoutParams(rlp);
            for (int c = 0; c < 4; c++) {
                final int vi = r * 4 + c;
                final TextView chip = Ui.chip(a, VOICE_NAMES[vi], voiceSel[0] == vi);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (c > 0) {
                    clp.leftMargin = Ui.dp(a, 6);
                }
                chip.setPadding(Ui.dp(a, 2), Ui.dp(a, 8), Ui.dp(a, 2), Ui.dp(a, 8));
                chip.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        voiceSel[0] = vi;
                        // repaint all sibling chips via parent row scan is complex: rebuild panel
                        dismissTracked();
                        applyPendingVoice(a, bid, index, vi);
                        showCharEdit(a, bid, index, cb);
                    }
                });
                row.addView(chip, clp);
            }
            box.addView(row);
        }

        // pitch 0.5 .. 2.0
        final TextView pitchVal = Ui.tnum(a, String.format(Locale.US, "%.2f", ci.pitch), 13, Ui.TEXT, true);
        LinearLayout pHead = Ui.row(a);
        LinearLayout.LayoutParams phlp = Ui.lpMatchWrap();
        phlp.topMargin = Ui.dp(a, 10);
        pHead.setLayoutParams(phlp);
        pHead.addView(Ui.label(a, "音高（0.5 – 2.0）"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        pHead.addView(pitchVal);
        box.addView(pHead);
        final int[] pitchTenth = {clampInt((int) Math.round(ci.pitch / 0.05), 10, 40)};
        SeekBar pSeek = Ui.seek(a, 30, pitchTenth[0] - 10);
        pSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                pitchTenth[0] = p + 10;
                pitchVal.setText(String.format(Locale.US, "%.2f", pitchTenth[0] * 0.05));
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
            }
        });
        box.addView(pSeek);

        // rate 0.5 .. 2.0
        final TextView rateVal = Ui.tnum(a, String.format(Locale.US, "%.2f", ci.rate), 13, Ui.TEXT, true);
        LinearLayout rHead = Ui.row(a);
        LinearLayout.LayoutParams rhlp = Ui.lpMatchWrap();
        rhlp.topMargin = Ui.dp(a, 8);
        rHead.setLayoutParams(rhlp);
        rHead.addView(Ui.label(a, "语速（0.5 – 2.0）"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        rHead.addView(rateVal);
        box.addView(rHead);
        final int[] rateTenth = {clampInt((int) Math.round(ci.rate / 0.05), 10, 40)};
        SeekBar rSeek = Ui.seek(a, 30, rateTenth[0] - 10);
        rSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                rateTenth[0] = p + 10;
                rateVal.setText(String.format(Locale.US, "%.2f", rateTenth[0] * 0.05));
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
            }
        });
        box.addView(rSeek);
        box.addView(Ui.spacer(a, 8));

        final TextView save = Ui.primaryBtn(a, "保存并重读当前段", 46);
        save.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                List<Characters.CharacterInfo> now = Characters.load(a, bid);
                if (index >= 0 && index < now.size()) {
                    Characters.CharacterInfo target = now.get(index);
                    if (voiceSel[0] >= 0) {
                        target.voice = String.valueOf(voiceSel[0]);
                    }
                    target.pitch = pitchTenth[0] * 0.05;
                    target.rate = rateTenth[0] * 0.05;
                    Characters.save(a, bid, now);
                    PlaybackService.applyAudioPrefs(a);
                    Ui.toast(a, "已保存，正在用新声线重读当前段");
                }
                dismissTracked();
                if (cb != null) {
                    cb.onChanged();
                }
            }
        });
        box.addView(save);
        box.addView(note(a, "保存后若正在播放，会立刻用新声线重读当前这一小段；角色声线只作用于「扮演读书」。"));
        show(a, null, box);
    }

    private static void applyPendingVoice(Activity a, String bid, int index, int vi) {
        List<Characters.CharacterInfo> now = Characters.load(a, bid);
        if (index >= 0 && index < now.size()) {
            now.get(index).voice = String.valueOf(vi);
            Characters.save(a, bid, now);
        }
    }

    private static int clampInt(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    // ================================================================ 音色与语速 (§5.13)

    public static void showVoiceSpeed(final Activity a, final Changed cb) {
        showVoiceSpeed(a, cb, 0);
    }

    public static void showVoiceSpeed(final Activity a, final Changed cb, final int cat) {
        final LinearLayout box = panelCol(a);
        // v5 屏 19 硬性规则：系统 TTS 下彻底隐藏内置声线分组、声线列表与 PRO 自定义入口，仅保留语速 / 音高。
        TtsProviders.Provider vp = Prefs.activeProvider(a);
        final boolean systemTts = vp != null && ("system".equals(vp.type) || "system".equals(vp.id));
        box.addView(header(a, systemTts ? "语速与音高" : "选择声线", systemTts ? "系统朗读" : "全部 " + VOICE_NAMES.length + " 个 · PRO", null));
        if (systemTts) {
            box.addView(note(a, "当前朗读引擎是系统 TTS：仅保留语速与音高调节，内置声线列表与扮演读书不可用。切换到「诺眠离线语音（内置）」或「nomi_tts（PRO专享）」后即可选择内置声线。"));
        }

        if (!systemTts) {
        // category chips
        LinearLayout cats = Ui.row(a);
        LinearLayout.LayoutParams catlp = Ui.lpMatchWrap();
        catlp.bottomMargin = Ui.dp(a, 10);
        cats.setLayoutParams(catlp);
        for (int i = 0; i < VOICE_CATS.length; i++) {
            final int ci = i;
            boolean on = i == cat;
            TextView chip = Ui.chip(a, VOICE_CATS[i], on);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) {
                clp.leftMargin = Ui.dp(a, 6);
            }
            chip.setPadding(Ui.dp(a, 2), Ui.dp(a, 8), Ui.dp(a, 2), Ui.dp(a, 8));
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (ci != cat) {
                        dismissTracked();
                        showVoiceSpeed(a, cb, ci);
                    }
                }
            });
            cats.addView(chip, clp);
        }
        box.addView(cats);

        final String curMode = currentMode(a, currentBookId(a));
        String modeSel = Prefs.modeVoice(a, curMode);
        int curIdx = parseInt(modeSel.length() > 0 ? modeSel : Prefs.narratorVoice(a), 0);
        for (int i = 0; i < VOICE_NAMES.length; i++) {
            if (cat == 1 && !"中文女声".equals(VOICE_CAT[i])) {
                continue;
            }
            if (cat == 2 && !"中文男声".equals(VOICE_CAT[i])) {
                continue;
            }
            if (cat >= 3 && !VOICE_CAT[i].startsWith("外文")) {
                continue;
            }
            final int vi = i;
            boolean using = curIdx == i;
            LinearLayout row = Ui.row(a);
            row.setBackground(using ? Ui.bgStroke(Ui.CARD, 12, Ui.BRAND, 1.5f, a) : Ui.bg(Ui.CARD, 12, a));
            row.setElevation(Ui.dp(a, 2));
            row.setPadding(Ui.dp(a, 12), Ui.dp(a, 10), Ui.dp(a, 12), Ui.dp(a, 10));
            LinearLayout.LayoutParams rlp = Ui.lpMatchWrap();
            rlp.bottomMargin = Ui.dp(a, 8);
            row.setLayoutParams(rlp);
            GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    new int[]{Ui.isNight() ? 0xFF8E8FF5 : 0xFF6464E0, Ui.BRAND});
            g.setShape(GradientDrawable.OVAL);
            TextView av = new TextView(a);
            av.setText(VOICE_NAMES[i].substring(0, 1));
            av.setTextSize(16);
            av.setTypeface(Ui.SANS_BOLD);
            av.setTextColor(Ui.isNight() ? Ui.BRAND_INK : 0xFFFFFFFF);
            av.setGravity(Gravity.CENTER);
            av.setBackground(g);
            row.addView(av, new LinearLayout.LayoutParams(Ui.dp(a, 42), Ui.dp(a, 42)));
            LinearLayout col = Ui.col(a);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            clp.leftMargin = Ui.dp(a, 12);
            col.setLayoutParams(clp);
            col.addView(Ui.tv(a, VOICE_NAMES[i] + " · " + VOICE_CAT[i] + (i >= 4 ? " · PRO" : "") + (i == curIdx ? " · 当前模式声线" : ""), 14, using ? Ui.BRAND : Ui.TEXT, true));
            col.addView(Ui.tv(a, VOICE_DESC[i], 11, Ui.TEXT3, false));
            row.addView(col);
            if (using) {
                row.addView(Ui.statePill(a, "使用中", 0));
            } else {
                row.addView(pillAction(a, "试听", Ui.BRAND_SOFT, Ui.BRAND, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (vi >= 4 && !MeTab.isProActive(a)) {
                            MeTab.showProLockDialog(a, "诺眠专属声线「" + VOICE_NAMES[vi] + "」", "云深 / 景行 / 清风 / 墨言这几条专属声线是单独调校和托管的，成本比内置声线高一些，所以放进了 NOMI PRO；不赞助也能照常阅读、听书、用内置声线和离线语音。");
                            return;
                        }
                        Prefs.setNarratorVoice(a, String.valueOf(vi));
                        Prefs.setModeVoice(a, curMode, String.valueOf(vi));
                        PlaybackService.applyAudioPrefs(a);
                        Ui.toast(a, "已切换为「" + VOICE_NAMES[vi] + "」，正在用新声线重读当前段");
                        dismissTracked();
                        if (cb != null) {
                            cb.onChanged();
                        }
                        showVoiceSpeed(a, cb, cat);
                    }
                }));
            }
            row.setClickable(true);
            row.setFocusable(true);
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (vi >= 4 && !MeTab.isProActive(a)) {
                        MeTab.showProLockDialog(a, "诺眠专属声线「" + VOICE_NAMES[vi] + "」", "云深 / 景行 / 清风 / 墨言这几条专属声线是单独调校和托管的，成本比内置声线高一些，所以放进了 NOMI PRO；不赞助也能照常阅读、听书、用内置声线和离线语音。");
                        return;
                    }
                    Prefs.setNarratorVoice(a, String.valueOf(vi));
                    Prefs.setModeVoice(a, curMode, String.valueOf(vi));
                    PlaybackService.applyAudioPrefs(a);
                    dismissTracked();
                    if (cb != null) {
                        cb.onChanged();
                    }
                    showVoiceSpeed(a, cb, cat);
                }
            });
            box.addView(row);
        }
        } // end !systemTts（内置声线分组与列表）

        // ---- speed slider card
        float speed = Math.max(0.5f, Math.min(3.0f, Prefs.playbackSpeed(a)));
        int speedStep = clampInt(Math.round((speed - 0.5f) / 0.05f), 0, 50);
        LinearLayout sCard = speedCard(a, "语速", "0.5× 缓慢", "3.0× 快速");
        final TextView sVal = Ui.tnum(a, String.format(Locale.US, "%.2f×", 0.5f + speedStep * 0.05f), 14, Ui.TEXT, true);
        ((LinearLayout) sCard.getChildAt(0)).addView(sVal);
        SeekBar sSeek = Ui.seek(a, 50, speedStep);
        sSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                sVal.setText(String.format(Locale.US, "%.2f×", 0.5f + p * 0.05f));
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                float v = 0.5f + s.getProgress() * 0.05f;
                PlaybackService.setSpeed(a, v);
                Ui.toast(a, "语速 " + String.format(Locale.US, "%.2f×", v));
                refreshAfterSlider(a, cb, false);
            }
        });
        sCard.addView(sSeek, Ui.lpMatchWrap());
        sCard.addView(quickRow(a, new String[]{"0.75×", "1.0×", "1.25×", "1.5×", "2.0×", "2.5×"},
                new float[]{0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 2.5f}, true, a, cb));
        box.addView(sCard);

        // ---- pitch slider card
        float pitch = Math.max(0.5f, Math.min(2.0f, Prefs.voicePitch(a)));
        int pitchStep = clampInt(Math.round((pitch - 0.5f) / 0.05f), 0, 30);
        LinearLayout pCard = speedCard(a, "音调", "低沉", "清亮");
        final TextView pVal = Ui.tnum(a, String.format(Locale.US, "%.2f", 0.5f + pitchStep * 0.05f), 14, Ui.TEXT, true);
        ((LinearLayout) pCard.getChildAt(0)).addView(pVal);
        SeekBar pSeek = Ui.seek(a, 30, pitchStep);
        pSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                pVal.setText(String.format(Locale.US, "%.2f", 0.5f + p * 0.05f));
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                float v = 0.5f + s.getProgress() * 0.05f;
                PlaybackService.setVoicePitch(a, v);
                Ui.toast(a, "音调 " + String.format(Locale.US, "%.2f", v));
                refreshAfterSlider(a, cb, false);
            }
        });
        pCard.addView(pSeek, Ui.lpMatchWrap());
        pCard.addView(quickRow(a, new String[]{"浑厚", "低沉", "自然", "明亮", "高亮"},
                new float[]{0.60f, 0.80f, 1.00f, 1.25f, 1.55f}, false, a, cb));
        box.addView(pCard);
        box.addView(note(a, "语速 0.5×–3.0×、音调 0.50–2.00 对所有朗读模式生效，修改后从当前小段重读；系统朗读的有效范围取决于系统引擎。"));

        // ---- v1.2 Pro 声线自定义模块：为后续 VIP 人声模拟打基础（系统 TTS 下隐藏，仅保留语速与音高）
        if (!systemTts) {
        LinearLayout cCard = Ui.col(a);
        cCard.setBackground(Ui.bg(Ui.CARD, 12, a));
        cCard.setPadding(Ui.dp(a, 14), Ui.dp(a, 12), Ui.dp(a, 14), Ui.dp(a, 12));
        LinearLayout.LayoutParams clp2 = Ui.lpMatchWrap();
        clp2.bottomMargin = Ui.dp(a, 10);
        cCard.setLayoutParams(clp2);
        LinearLayout cHead = Ui.row(a);
        cHead.addView(Ui.tv(a, "声线自定义", 13.5f, Ui.TEXT, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        cHead.addView(Ui.tv(a, "PRO", 11, Ui.GOLD, true));
        cCard.addView(cHead);
        cCard.addView(note(a, "在所选基础声线之上叠加专属的音高、语速与温暖度；可保存多套人设参数，为后续 VIP 人声模拟预留。"));
        // v5 屏 20：实时声色包络曲线预览（品牌紫基波 + 琥珀金暖度谐波），随三条滑块实时形变
        final float[] cp = {Prefs.voiceCustomPitch(a), Prefs.voiceCustomRate(a), Prefs.voiceCustomWarmth(a)};
        final EnvelopeView env = new EnvelopeView(a);
        env.setParams(cp[0], cp[1], cp[2]);
        env.setContentDescription("声色包络曲线实时预览");
        LinearLayout.LayoutParams envLp = Ui.lpMatchWrap();
        envLp.height = Ui.dp(a, 96);
        envLp.topMargin = Ui.dp(a, 10);
        envLp.bottomMargin = Ui.dp(a, 2);
        cCard.addView(env, envLp);
        if (!MeTab.isProActive(a)) {
            cCard.addView(pillAction(a, "开通 PRO 解锁声线自定义", Ui.BRAND_SOFT, Ui.GOLD, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    MeTab.showProLockDialog(a, "声线自定义（PRO）", "声线自定义可微调基础声线的音高、语速与温暖度，并保存为专属人设声线，是后续 VIP 人声模拟的基础能力。");
                }
            }));
        } else {
            cCard.addView(Ui.toggleRow(a, "启用声线自定义", "叠加到当前朗读声线（通读 / 说书 / 哄睡 / 扮演）", Prefs.voiceCustomEnabled(a), new Ui.OnToggle() {
                @Override
                public void onChange(boolean on) {
                    Prefs.setVoiceCustomEnabled(a, on);
                    PlaybackService.applyAudioPrefs(a);
                    if (cb != null) {
                        cb.onChanged();
                    }
                }
            }));
            addCustomSlider(a, cCard, "人设音高", 0.5f, 1.8f, 0.02f, cp[0], new CustomSet() {
                @Override
                public void set(float v) {
                    cp[0] = v;
                    env.setParams(cp[0], cp[1], cp[2]);
                    Prefs.setVoiceCustomPitch(a, v);
                    PlaybackService.applyAudioPrefs(a);
                }
            }, new CustomSet() {
                @Override
                public void set(float v) {
                    cp[0] = v;
                    env.setParams(cp[0], cp[1], cp[2]);
                }
            });
            addCustomSlider(a, cCard, "人设语速", 0.6f, 1.6f, 0.02f, cp[1], new CustomSet() {
                @Override
                public void set(float v) {
                    cp[1] = v;
                    env.setParams(cp[0], cp[1], cp[2]);
                    Prefs.setVoiceCustomRate(a, v);
                    PlaybackService.applyAudioPrefs(a);
                }
            }, new CustomSet() {
                @Override
                public void set(float v) {
                    cp[1] = v;
                    env.setParams(cp[0], cp[1], cp[2]);
                }
            });
            addCustomSlider(a, cCard, "人设温暖度", 0f, 1f, 0.05f, cp[2], new CustomSet() {
                @Override
                public void set(float v) {
                    cp[2] = v;
                    env.setParams(cp[0], cp[1], cp[2]);
                    Prefs.setVoiceCustomWarmth(a, v);
                    PlaybackService.applyAudioPrefs(a);
                }
            }, new CustomSet() {
                @Override
                public void set(float v) {
                    cp[2] = v;
                    env.setParams(cp[0], cp[1], cp[2]);
                }
            });
        }
        box.addView(cCard);
        } // end !systemTts（PRO 声线自定义）
        show(a, null, box);
    }

    private interface CustomSet {
        void set(float v);
    }

    private static void addCustomSlider(Activity a, LinearLayout parent, String label, final float min, final float max,
                                        final float step, float cur, final CustomSet setter, final CustomSet live) {
        int steps = Math.max(1, Math.round((max - min) / step));
        int val = clampInt(Math.round((cur - min) / step), 0, steps);
        LinearLayout row = Ui.row(a);
        LinearLayout.LayoutParams lp = Ui.lpMatchWrap();
        lp.topMargin = Ui.dp(a, 14);
        row.setLayoutParams(lp);
        row.addView(Ui.tv(a, label, 12.5f, Ui.TEXT2, false), new LinearLayout.LayoutParams(Ui.dp(a, 86), ViewGroup.LayoutParams.WRAP_CONTENT));
        final TextView valTv = Ui.tnum(a, String.format(Locale.US, "%.2f", min + val * step), 12, Ui.TEXT, true);
        SeekBar sb = Ui.seek(a, steps, val);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                float nv = min + p * step;
                valTv.setText(String.format(Locale.US, "%.2f", nv));
                if (live != null) {
                    live.set(nv);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                setter.set(min + s.getProgress() * step);
            }
        });
        row.addView(sb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(valTv);
        parent.addView(row);
    }

    private static LinearLayout speedCard(Activity a, String title, String left, String right) {
        LinearLayout card = Ui.col(a);
        card.setBackground(Ui.bg(Ui.CARD, 12, a));
        card.setElevation(Ui.dp(a, 2));
        card.setPadding(Ui.dp(a, 14), Ui.dp(a, 12), Ui.dp(a, 14), Ui.dp(a, 12));
        LinearLayout.LayoutParams lp = Ui.lpMatchWrap();
        lp.bottomMargin = Ui.dp(a, 10);
        card.setLayoutParams(lp);
        LinearLayout head = Ui.row(a);
        head.addView(Ui.tv(a, title, 13.5f, Ui.TEXT, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(head);
        LinearLayout ends = Ui.row(a);
        ends.setPadding(0, Ui.dp(a, 2), 0, 0);
        ends.addView(Ui.tv(a, left, 10.5f, Ui.TEXT3, false), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView r = Ui.tv(a, right, 10.5f, Ui.TEXT3, false);
        r.setGravity(Gravity.END);
        ends.addView(r);
        card.addView(ends);
        return card;
    }

    private static LinearLayout quickRow(Activity a, String[] labels, final float[] vals, final boolean speed, final Activity act, final Changed cb) {
        LinearLayout row = Ui.row(a);
        LinearLayout.LayoutParams lp = Ui.lpMatchWrap();
        lp.topMargin = Ui.dp(a, 8);
        row.setLayoutParams(lp);
        for (int i = 0; i < labels.length; i++) {
            final float v = vals[i];
            TextView chip = Ui.chip(a, labels[i], false);
            chip.setTextSize(11.5f);
            chip.setPadding(Ui.dp(a, 2), Ui.dp(a, 6), Ui.dp(a, 2), Ui.dp(a, 6));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) {
                clp.leftMargin = Ui.dp(a, 5);
            }
            chip.setBackground(Ui.bg(Ui.FILL, 999, a));
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    if (speed) {
                        PlaybackService.setSpeed(act, v);
                        Ui.toast(act, "语速 " + String.format(Locale.US, "%.2f×", v));
                    } else {
                        PlaybackService.setVoicePitch(act, v);
                        Ui.toast(act, "音调 " + String.format(Locale.US, "%.2f", v));
                    }
                    refreshAfterSlider(act, cb, true);
                }
            });
            row.addView(chip, clp);
        }
        return row;
    }

    private static void refreshAfterSlider(Activity a, Changed cb, boolean rebuildPanel) {
        if (cb != null) {
            cb.onChanged();
        }
        if (rebuildPanel) {
            final int cat = 0;
            dismissTracked();
            showVoiceSpeed(a, cb, cat);
        }
    }

    // ================================================================ 目录 · 书签

    public static void showToc(final Activity a, final Changed cb, final boolean bookmarksTab) {
        final String bid = currentBookId(a);
        if (bid.length() == 0 || Library.get(a, bid) == null) {
            Ui.toast(a, "先在「资产」里选一本书");
            return;
        }
        final Context app = a.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<String> titles = new ArrayList<>();
                try {
                    Library.Book b = Library.get(app, bid);
                    if (b != null) {
                        BookParser.BookContent content = Library.parseBook(app, b);
                        if (content != null) {
                            for (BookParser.Chapter c : content.chapters) {
                                String t = c.title == null ? "" : c.title.trim();
                                titles.add(t.length() == 0 ? "未命名章节" : t);
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
                a.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        showTocSheet(a, bid, titles, bookmarksTab, cb);
                    }
                });
            }
        }, "nomi-toc").start();
    }

    private static void showTocSheet(final Activity a, final String bid, final List<String> titles, boolean bookmarksTab, final Changed cb) {
        final LinearLayout box = panelCol(a);
        box.addView(header(a, "目录 · 书签", null, null));
        final Ui.Segmented[] seg = new Ui.Segmented[1];
        seg[0] = new Ui.Segmented(a, new String[]{"目录 " + titles.size(), "书签 " + Bookmarks.listForBook(a, bid).size()}, bookmarksTab ? 1 : 0, new Ui.Segmented.OnPick() {
            @Override
            public void onPick(int index) {
                showTocSheet(a, bid, titles, index == 1, cb);
            }
        });
        LinearLayout.LayoutParams seglp = Ui.lpMatchWrap();
        seglp.bottomMargin = Ui.dp(a, 10);
        seg[0].setLayoutParams(seglp);
        box.addView(seg[0]);

        if (!bookmarksTab) {
            if (titles.isEmpty()) {
                box.addView(note(a, "正在读取目录，请稍候重新打开；若书籍尚未导入正文则无法显示。"));
            }
            int cur = currentChapter(a, bid);
            for (int i = 0; i < titles.size(); i++) {
                final int ci = i;
                boolean on = i == cur;
                LinearLayout row = Ui.row(a);
                row.setBackground(on ? Ui.bg(Ui.BRAND_SOFT, 12, a) : Ui.bg(Ui.CARD, 12, a));
                row.setPadding(Ui.dp(a, 13), Ui.dp(a, 11), Ui.dp(a, 13), Ui.dp(a, 11));
                LinearLayout.LayoutParams rlp = Ui.lpMatchWrap();
                rlp.bottomMargin = Ui.dp(a, 6);
                row.setLayoutParams(rlp);
                row.addView(Ui.tnum(a, String.format(Locale.US, "%02d", i + 1), 11, on ? Ui.BRAND : Ui.TEXT3, true));
                TextView t = Ui.tv(a, titles.get(i), 13.5f, on ? Ui.BRAND : Ui.TEXT, on);
                t.setSingleLine(true);
                t.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                tlp.leftMargin = Ui.dp(a, 10);
                row.addView(t, tlp);
                if (on) {
                    row.addView(Ui.statePill(a, "当前", 1));
                }
                row.setClickable(true);
                row.setFocusable(true);
                row.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        dismissTracked();
                        String mode = currentMode(a, bid);
                        PlaybackService.play(a, bid, ci, mode, 0);
                        if (cb != null) {
                            cb.onChanged();
                        }
                    }
                });
                box.addView(row);
            }
        } else {
            final List<Bookmarks.Bookmark> bms = Bookmarks.listForBook(a, bid);
            // add current segment as bookmark
            final boolean loaded = sameAsLoaded(a, bid);
            final String curText = currentSegText(a, bid);
            if (loaded && curText != null && curText.length() > 0) {
                boolean exists = Bookmarks.has(a, bid, PlaybackService.stateChapter, PlaybackService.stateSeg);
                TextView add = Ui.ghostBtn(a, exists ? "当前段已在书签中" : "添加当前段为书签", 44);
                add.setEnabled(!exists);
                if (exists) {
                    add.setAlpha(0.55f);
                }
                add.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        Bookmarks.add(a, bid, Library.get(a, bid) == null ? "" : Library.get(a, bid).title,
                                PlaybackService.stateChapter, PlaybackService.stateSeg,
                                PlaybackService.stateChapterTitle, curText, "");
                        Ui.toast(a, "已添加书签");
                        dismissTracked();
                        showTocSheet(a, bid, titles, true, cb);
                    }
                });
                LinearLayout.LayoutParams alp = Ui.lpMatchWrap();
                alp.bottomMargin = Ui.dp(a, 10);
                add.setLayoutParams(alp);
                box.addView(add);
            }
            if (bms.isEmpty()) {
                box.addView(note(a, "还没有书签。朗读或阅读时把想记住的段落加为书签，它会一直保存在本机。"));
            }
            for (final Bookmarks.Bookmark bm : bms) {
                LinearLayout row = Ui.row(a);
                row.setGravity(Gravity.TOP);
                row.setBackground(Ui.bg(Ui.CARD, 12, a));
                row.setElevation(Ui.dp(a, 2));
                row.setPadding(Ui.dp(a, 12), Ui.dp(a, 11), Ui.dp(a, 12), Ui.dp(a, 11));
                LinearLayout.LayoutParams rlp = Ui.lpMatchWrap();
                rlp.bottomMargin = Ui.dp(a, 8);
                row.setLayoutParams(rlp);
                LinearLayout col = Ui.col(a);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                col.setLayoutParams(clp);
                String snippet = bm.text == null ? "" : bm.text.trim();
                if (snippet.length() > 70) {
                    snippet = snippet.substring(0, 70) + "…";
                }
                col.addView(Ui.tv(a, snippet.length() == 0 ? "（无原文）" : snippet, 12.5f, Ui.TEXT, false));
                col.addView(Ui.tv(a, "第 " + (bm.chapter + 1) + " 章 · 第 " + (bm.seg + 1) + " 段" + (bm.chapterTitle != null && bm.chapterTitle.length() > 0 ? " · " + bm.chapterTitle : ""), 10.5f, Ui.TEXT3, false));
                row.addView(col);
                row.addView(circleCtl(a, "✕", false, 28, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        Bookmarks.remove(a, bm.id);
                        dismissTracked();
                        showTocSheet(a, bid, titles, true, cb);
                    }
                }));
                row.setClickable(true);
                row.setFocusable(true);
                row.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        dismissTracked();
                        String mode = currentMode(a, bid);
                        PlaybackService.play(a, bid, bm.chapter, mode, Math.max(0, bm.seg));
                        if (cb != null) {
                            cb.onChanged();
                        }
                    }
                });
                box.addView(row);
            }
        }
        show(a, null, box);
    }

    // ================================================================ 集锦 / AI 改写 / 离线下载 helpers

    /** 把当前朗读段落加入集锦；返回是否新增。 */
    public static boolean addCurrentToCollection(Activity a) {
        String bid = currentBookId(a);
        if (bid.length() == 0 || !sameAsLoaded(a, bid)) {
            Ui.toast(a, "先在播放页开始朗读，再加入集锦");
            return false;
        }
        String text = currentSegText(a, bid);
        if (text == null || text.trim().length() == 0) {
            Ui.toast(a, "当前段没有可收进的文字");
            return false;
        }
        int ch = PlaybackService.stateChapter;
        int sg = PlaybackService.stateSeg;
        for (Community.CollectionItem it : Community.collections(a)) {
            if ("sentence".equals(it.kind) && bid.equals(it.bookId) && it.chapter == ch && it.seg == sg) {
                Ui.toast(a, "这一段已经在集锦里了");
                return false;
            }
        }
        Community.CollectionItem it = new Community.CollectionItem();
        it.kind = "sentence";
        it.text = text.trim();
        it.bookId = bid;
        Library.Book b = Library.get(a, bid);
        it.bookTitle = b == null ? "" : b.title;
        it.chapter = ch;
        it.seg = sg;
        it.album = "默认合集";
        it.colorKey = it.bookTitle;
        Community.addCollection(a, it);
        Ui.toast(a, "已加入集锦 · 共 " + Community.collections(a).size() + " 段");
        return true;
    }

    /** 把当前章整章文字加入集锦（kind = chapter）。 */
    public static boolean addChapterToCollection(Activity a) {
        String bid = currentBookId(a);
        if (bid.length() == 0 || !sameAsLoaded(a, bid)) {
            Ui.toast(a, "先在播放页开始朗读，再加入集锦");
            return false;
        }
        int ch = PlaybackService.stateChapter;
        for (Community.CollectionItem it : Community.collections(a)) {
            if ("chapter".equals(it.kind) && bid.equals(it.bookId) && it.chapter == ch) {
                Ui.toast(a, "这一章已经在集锦里了");
                return false;
            }
        }
        StringBuilder sb = new StringBuilder();
        try {
            String ct = PlaybackService.stateChapterTitle;
            if (ct != null && ct.length() > 0) {
                sb.append("【").append(ct).append("】\n");
            }
            Library.Book bb = Library.get(a, bid);
            if (bb != null) {
                BookParser.BookContent bc = Library.parseBook(a, bb);
                if (bc != null && bc.chapters != null && ch >= 0 && ch < bc.chapters.size()) {
                    sb.append(bc.chapters.get(ch).text == null ? "" : bc.chapters.get(ch).text.trim());
                }
            }
        } catch (Throwable ignored) {
        }
        String text = sb.toString().trim();
        if (text.length() == 0) {
            Ui.toast(a, "当前章没有可收进的文字");
            return false;
        }
        if (text.length() > 1200) {
            text = text.substring(0, 1200) + "…";
        }
        Community.CollectionItem it = new Community.CollectionItem();
        it.kind = "chapter";
        it.text = text;
        it.bookId = bid;
        Library.Book b = Library.get(a, bid);
        it.bookTitle = b == null ? "" : b.title;
        it.chapter = ch;
        it.seg = 0;
        it.album = "默认合集";
        it.colorKey = it.bookTitle;
        Community.addCollection(a, it);
        Ui.toast(a, "已把本章加入集锦 · 共 " + Community.collections(a).size() + " 段");
        return true;
    }

    /** 把当前三路混音配方加入集锦（kind = mix），可一键套用还原。 */
    public static boolean addMixToCollection(Activity a) {
        String music = Ambience.currentMusicName();
        if (music == null) {
            music = Prefs.musicTrack(a);
        }
        if (music == null) {
            music = "";
        }
        String noise = Ambience.currentId();
        if (noise == null || noise.length() == 0) {
            noise = Prefs.ambTrack(a);
        }
        boolean any = music.length() > 0 || (noise != null && noise.length() > 0);
        if (!any) {
            Ui.toast(a, "还没有可保存的混音：先在「混音」里播放音乐或白噪声");
            return false;
        }
        Community.CollectionItem it = new Community.CollectionItem();
        it.kind = "mix";
        String noiseName = Ambience.labelFor(a, noise);
        String musicName = music.length() == 0 ? "无音乐" : music;
        it.text = "细雨配方：" + noiseName + " + " + musicName + "（音乐 " + Prefs.musicVolume(a) + "% · 白噪声 "
                + Prefs.ambVolume(a) + "% · 朗读 " + Prefs.narrationVolume(a) + "%）";
        it.recipeMusic = music;
        it.musicVol = Prefs.musicVolume(a);
        it.recipeNoise = noise == null ? "" : noise;
        it.noiseVol = Prefs.ambVolume(a);
        it.narrVol = Prefs.narrationVolume(a);
        it.album = "默认合集";
        it.colorKey = "mix";
        Community.addCollection(a, it);
        Ui.toast(a, "已保存混音配方 · 共 " + Community.collections(a).size() + " 段");
        return true;
    }

    public static boolean isCurrentInCollection(Activity a) {
        String bid = currentBookId(a);
        if (bid.length() == 0 || !sameAsLoaded(a, bid)) {
            return false;
        }
        int ch = PlaybackService.stateChapter;
        int sg = PlaybackService.stateSeg;
        for (Community.CollectionItem it : Community.collections(a)) {
            if ("sentence".equals(it.kind) && bid.equals(it.bookId) && it.chapter == ch && it.seg == sg) {
                return true;
            }
        }
        return false;
    }

    /** AI 改写本段（PRO）：结果展示在面板中，可复制。 */
    public static void showAiRewrite(final Activity a) {
        final LlmClient.LlmConfig cfg = Prefs.llm(a);
        final LinearLayout box = panelCol(a);
        box.addView(header(a, "AI 改写本段", "PRO", null));
        final String bid = currentBookId(a);
        final String src = currentSegText(a, bid);
        if (src == null || src.trim().length() == 0) {
            box.addView(note(a, "先在播放页开始朗读，AI 才能取得当前段的原文。"));
            show(a, null, box);
            return;
        }
        box.addView(Ui.label(a, "原文"));
        TextView orig = Ui.tv(a, src, 12.5f, Ui.TEXT2, false);
        orig.setLineSpacing(Ui.dp(a, 2), 1.6f);
        box.addView(orig);
        final TextView out = Ui.tv(a, cfg.ok() ? "点击下方按钮，让 AI 把它改写成更柔和、更适合睡前聆听的版本。" : "尚未配置 AI 模型：请到「设置 → 高级与开发者 → AI 设置」填写 Base URL、API Key 与模型名。", 12.5f, Ui.TEXT2, false);
        out.setLineSpacing(Ui.dp(a, 2), 1.6f);
        out.setPadding(0, Ui.dp(a, 10), 0, Ui.dp(a, 8));
        box.addView(out);
        final TextView go = Ui.primaryBtn(a, cfg.ok() ? "重新改写本段" : "去配置 AI 设置", 46);
        go.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!cfg.ok()) {
                    dismissTracked();
                    a.startActivity(new android.content.Intent(a, AdvancedDeveloperActivity.class));
                    return;
                }
                out.setText("正在改写…");
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            final String r = LlmClient.chat(cfg, "你是一位温柔的中文睡前朗读编辑。把用户给出的段落改写成更柔和、更适合睡前聆听的文字，保留原意与人名，不要添加标题或解释，只输出改写后的正文。", src, 600, 0.6);
                            a.runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    final String txt = r == null ? "" : r.trim();
                                    out.setText(txt.length() == 0 ? "AI 没有返回内容，请重试。" : txt);
                                    out.setTextColor(Ui.TEXT);
                                    if (txt.length() > 0) {
                                        TextView copy = Ui.ghostBtn(a, "复制改写结果", 42);
                                        copy.setOnClickListener(new View.OnClickListener() {
                                            @Override
                                            public void onClick(View v) {
                                                android.content.ClipboardManager cm = (android.content.ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
                                                if (cm != null) {
                                                    cm.setPrimaryClip(android.content.ClipData.newPlainText("改写段落", txt));
                                                    Ui.toast(a, "已复制改写结果");
                                                }
                                            }
                                        });
                                        LinearLayout.LayoutParams clp = Ui.lpMatchWrap();
                                        clp.topMargin = Ui.dp(a, 6);
                                        box.addView(copy, clp);
                                    }
                                }
                            });
                        } catch (final Throwable t) {
                            a.runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    out.setText("改写失败：" + (t.getMessage() == null ? t.toString() : t.getMessage()));
                                }
                            });
                        }
                    }
                }, "nomi-ai-rewrite").start();
            }
        });
        box.addView(go);
        box.addView(note(a, "改写结果只用于试听或复制，不会自动写回原书；原文始终保留在本地。"));
        show(a, null, box);
    }

    /** 离线下载本篇：用当前云端朗读引擎把本章各段合成到本地缓存；内置离线语音本就可以离线使用。 */
    public static void downloadCurrentChapter(final Activity a, final Changed cb) {
        final String bid = currentBookId(a);
        if (bid.length() == 0 || !sameAsLoaded(a, bid)) {
            Ui.toast(a, "先在播放页开始朗读，再离线下载本篇");
            return;
        }
        final TtsProviders.Provider p = Prefs.activeProvider(a);
        if (p == null || "builtin".equals(p.type) || "system".equals(p.type)) {
            Ui.toast(a, "当前使用的离线语音 / 系统朗读本身可离线播放，无需额外下载");
            return;
        }
        final List<ScriptBuilder.Seg> segs = new ArrayList<>(PlaybackService.stateScript.segs);
        if (segs.isEmpty()) {
            Ui.toast(a, "当前章没有可缓存的段落");
            return;
        }
        Ui.toast(a, "开始离线下载本篇 · 共 " + segs.size() + " 段");
        final Context app = a.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                int ok = 0;
                int fail = 0;
                float speed = Prefs.playbackSpeed(app);
                for (ScriptBuilder.Seg s : segs) {
                    try {
                        String voice = (s.speaker == Characters.NARRATOR || Prefs.hasNarratorVoice(app))
                                ? (Prefs.hasNarratorVoice(app) ? Prefs.narratorVoice(app) : p.voice) : p.voice;
                        TtsProviders.synthesize(app, p, s.text, voice, speed, s.emotion, 1.0);
                        ok++;
                    } catch (Throwable t) {
                        fail++;
                    }
                }
                final int fok = ok;
                final int ffail = fail;
                a.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        Ui.toast(a, "离线下载完成：成功 " + fok + " 段" + (ffail > 0 ? "，失败 " + ffail + " 段（可稍后重试）" : ""));
                        if (cb != null) {
                            cb.onChanged();
                        }
                    }
                });
            }
        }, "nomi-offline-dl").start();
    }

    // ================================================================ 朗读方式切换（健壮版）

    /**
     * Switch the narration mode for a book from the mode cards / chips: persists the choice for the
     * book, (re)starts playback from the first segment of the current chapter and notifies the caller.
     * Unlike the old inline handler it never silently returns: switching to the mode that is already
     * loaded restarts it (useful after a failure), and it works even when the service was killed.
     */
    public static boolean switchMode(Activity a, String bid, String m, Changed cb) {
        if (a == null || m == null || m.length() == 0) {
            return false;
        }
        if (bid == null || bid.length() == 0 || Library.get(a, bid) == null) {
            Ui.toast(a, "先在「资产」里选一本书");
            return false;
        }
        if (Library.isChatBook(Library.get(a, bid)) && !ScriptBuilder.MODE_BEDTIME.equals(ScriptBuilder.normalizeMode(m))) {
            Ui.toast(a, "AI 哄睡对话资产仅支持「哄睡故事」模式");
            return false;
        }
        final String finalBid = bid;
        final String finalMode = m;
        final Activity act = a;
        final Changed finalCb = cb;
        gateMode(a, bid, m, new Runnable() {
            @Override
            public void run() {
                PlaybackService svc = PlaybackService.get();
                boolean sameBook = sameAsLoaded(act, finalBid);
                int ch = svc != null && sameBook ? PlaybackService.stateChapter : Prefs.lastPlayChapter(act);
                if (ch < 0) {
                    ch = 0;
                }
                Prefs.setLastMode(act, finalMode);
                Prefs.setLastPlay(act, finalBid, ch, 0, finalMode);
                PlaybackService.play(act, finalBid, ch, finalMode, 0);
                Ui.toast(act, "已切换为「" + ScriptBuilder.modeLabel(finalMode) + "」 · " + ScriptBuilder.modeHint(finalMode));
                dismissTracked();
                if (finalCb != null) {
                    finalCb.onChanged();
                }
            }
        });
        return true;
    }

    /** Small bottom-sheet notice used for mode gating (unsupported genre, missing AI, system TTS). */
    public static void showModeNotice(Activity a, String title, String msg) {
        if (a == null) {
            return;
        }
        LinearLayout box = panelCol(a);
        box.addView(header(a, title, null, null));
        TextView n = note(a, msg);
        n.setLineSpacing(Ui.dp(a, 2), 1.5f);
        box.addView(n);
        box.addView(pillAction(a, "知道了", Ui.BRAND_SOFT, Ui.BRAND, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissTracked();
            }
        }));
        show(a, null, box);
    }

    /** 严格门禁弹窗：未配置 AI API Key 时阻止切换至 AI 朗读模式，并提供一键直达「高级与开发者 → AI 模型」。 */
    public static void showAiKeyRequiredNotice(final Activity a, String modeName, String msg) {
        if (a == null) {
            return;
        }
        LinearLayout box = panelCol(a);
        box.addView(header(a, "「" + modeName + "」需配置 AI API Key", null, null));
        TextView n = note(a, msg);
        n.setLineSpacing(Ui.dp(a, 2), 1.5f);
        box.addView(n);
        TextView goCfg = Ui.primaryBtn(a, "前往配置 AI API Key", 44);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, 44));
        glp.topMargin = Ui.dp(a, 12);
        goCfg.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissTracked();
                try {
                    a.startActivity(new android.content.Intent(a, AdvancedDeveloperActivity.class));
                } catch (Throwable t) {
                    Ui.toast(a, "请前往「我的 → 设置 → 高级与开发者」配置 AI 模型");
                }
            }
        });
        box.addView(goCfg, glp);
        box.addView(pillAction(a, "先用通读模式", Ui.FILL, Ui.TEXT2, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissTracked();
            }
        }));
        show(a, null, box);
    }

    /**
     * v2.0 朗读模式严格前置校验：
     * <ul>
     *   <li>扮演读书 / 说书 / 哄睡故事 / 翻译听：必须已配置有效 AI API Key，否则弹窗拦截并引导前往配置；</li>
     *   <li>扮演读书：同时要求非系统 TTS，且题材需支持叙事对白；</li>
     *   <li>通读：纯离线免费可用，无需 API Key。</li>
     * </ul>
     */
    public static void gateMode(final Activity a, final String bid, String md, final Runnable onOk) {
        if (a == null || onOk == null) {
            return;
        }
        final String m = ScriptBuilder.normalizeMode(md);
        Library.Book gateBook = bid == null || bid.length() == 0 ? null : Library.get(a, bid);
        boolean isChat = Library.isChatBook(gateBook);
        if (isChat && !ScriptBuilder.MODE_BEDTIME.equals(m)) {
            showModeNotice(a, "哄睡对话仅支持「哄睡故事」", "这个资产由「发现 → AI 哄睡对话」生成，朗读时严格锁定「哄睡故事」模式，不能切换为其他模式。");
            return;
        }
        if (ScriptBuilder.MODE_TRANSLATE.equals(m) && !NarrationGenerator.aiAvailable(a)) {
            showAiKeyRequiredNotice(a, "翻译听", "「翻译听」会在朗读时按预读窗口把外文实时译为中文。请先配置至少一个可用的 AI API Key。");
            return;
        }
        if (ScriptBuilder.MODE_ROLE.equals(m)) {
            if (!NarrationGenerator.aiAvailable(a)) {
                showAiKeyRequiredNotice(a, "扮演读书", "「扮演读书」需要 AI 区分旁白与各人物声线。请先配置至少一个可用的 AI API Key，并使用内置离线语音或 PRO 引擎。");
                return;
            }
            TtsProviders.Provider vp = Prefs.activeProvider(a);
            if (vp != null && "system".equals(vp.type)) {
                showModeNotice(a, "系统 TTS 不支持扮演读书", "系统语音无法区分旁白与不同角色的声线。请先将朗读引擎切换为「诺眠离线语音（内置）」或「nomi_tts（PRO）」。");
                return;
            }
            new Thread(new Runnable() {
                @Override
                public void run() {
                    String genre = "";
                    try {
                        Library.Book b = Library.get(a, bid);
                        if (b != null) {
                            String cached = NarrationGenerator.cachedGenre(a, bid);
                            if (cached != null && cached.length() > 0) {
                                genre = cached;
                            } else {
                                BookParser.BookContent bc = Library.parseBook(a, b);
                                genre = NarrationGenerator.resolveGenre(a, b, bc);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    final String g = genre;
                    a.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (g.length() > 0 && !LlmClient.roleSupported(g)) {
                                showModeNotice(a, "本书不支持「扮演读书」", "AI 判定本书题材为「" + g + "」。扮演读书只适用于小说、史诗等有人物对白与情节的叙事作品，一般文献、史料、诗歌、教材、合同等不适用。请改用「通读」「说书」或「哄睡故事」。");
                                return;
                            }
                            onOk.run();
                        }
                    });
                }
            }, "nomi-genre-gate").start();
            return;
        }
        if (ScriptBuilder.MODE_THREE.equals(m)) {
            if (!NarrationGenerator.aiAvailable(a)) {
                showAiKeyRequiredNotice(a, "说书", "「说书」需要调用 AI 将原文实时改编为抑扬顿挫的说书风格。请先配置至少一个可用的 AI API Key。");
                return;
            }
        }
        if (ScriptBuilder.MODE_BEDTIME.equals(m) && !isChat) {
            if (!NarrationGenerator.aiAvailable(a)) {
                showAiKeyRequiredNotice(a, "哄睡故事", "「哄睡故事」需要调用 AI 将原文温柔改编并融入助眠引导。请先配置至少一个可用的 AI API Key。");
                return;
            }
        }
        onOk.run();
    }

    // ================================================================ AI 哄睡文稿（阅读 / 播放页）

    /**
     * Generate (or read the cached) bedtime-story script of a chapter and show it in a bottom sheet.
     * From there the user can copy it, or start 「哄睡故事」 playback right away.
     */
    public static void showBedtimeScript(final Activity a, final String bookId, final int chapterIdx, final Changed cb) {
        if (a == null) {
            return;
        }
        if (bookId == null || bookId.length() == 0 || Library.get(a, bookId) == null) {
            Ui.toast(a, "先在「资产」里选一本书");
            return;
        }
        final int chIdx = Math.max(0, chapterIdx);
        final LinearLayout box = panelCol(a);
        box.addView(header(a, "AI 哄睡文稿", "第 " + (chIdx + 1) + " 章", null));
        final TextView status = Ui.tv(a, "正在生成哄睡文稿…", 11.5f, Ui.TEXT3, false);
        status.setLineSpacing(Ui.dp(a, 2), 1.45f);
        box.addView(status);
        final TextView body = Ui.tv(a, "", 13.5f, Ui.TEXT, false);
        body.setLineSpacing(Ui.dp(a, 3), 1.65f);
        body.setPadding(Ui.dp(a, 2), Ui.dp(a, 10), Ui.dp(a, 2), Ui.dp(a, 10));
        body.setTextIsSelectable(true);
        box.addView(body);
        final TextView copyBtn = Ui.ghostBtn(a, "复制文稿", 42);
        final TextView playBtn = Ui.primaryBtn(a, "用哄睡故事朗读", 46);
        final TextView closeBtn = Ui.ghostBtn(a, "关闭", 42);
        copyBtn.setEnabled(false);
        copyBtn.setAlpha(0.45f);
        playBtn.setEnabled(false);
        playBtn.setAlpha(0.45f);
        LinearLayout.LayoutParams clp = Ui.lpMatchWrap();
        clp.topMargin = Ui.dp(a, 8);
        box.addView(copyBtn, clp);
        LinearLayout.LayoutParams plp = Ui.lpMatchWrap();
        plp.topMargin = Ui.dp(a, 8);
        box.addView(playBtn, plp);
        LinearLayout.LayoutParams xlp = Ui.lpMatchWrap();
        xlp.topMargin = Ui.dp(a, 8);
        box.addView(closeBtn, xlp);

        copyBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                CharSequence txt = body.getText();
                if (txt == null || txt.length() == 0) {
                    return;
                }
                try {
                    android.content.ClipboardManager cm = (android.content.ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("AI 哄睡文稿", txt));
                        Ui.toast(a, "已复制哄睡文稿");
                    }
                } catch (Throwable t) {
                    Ui.toast(a, "复制失败");
                }
            }
        });
        playBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissTracked();
                if (Library.get(a, bookId) == null) {
                    Ui.toast(a, "这本书可能已被删除");
                    return;
                }
                Prefs.setLastMode(a, ScriptBuilder.MODE_BEDTIME);
                Prefs.setLastPlay(a, bookId, chIdx, 0, ScriptBuilder.MODE_BEDTIME);
                PlaybackService.play(a, bookId, chIdx, ScriptBuilder.MODE_BEDTIME, 0);
                Ui.toast(a, "已切换为「哄睡故事」 · " + ScriptBuilder.modeHint(ScriptBuilder.MODE_BEDTIME));
                if (cb != null) {
                    cb.onChanged();
                }
            }
        });
        closeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissTracked();
            }
        });
        show(a, null, box);

        final Context app = a.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                String script = "";
                String err = "";
                String noteText = "";
                try {
                    Library.Book book = Library.get(app, bookId);
                    if (book == null) {
                        throw new IllegalStateException("找不到这本书，可能已被删除");
                    }
                    BookParser.BookContent bc = Library.parseBook(app, book);
                    if (bc == null || bc.chapters == null || chIdx >= bc.chapters.size()) {
                        throw new IllegalStateException("章节不存在（第 " + (chIdx + 1) + " 章）");
                    }
                    List<Characters.CharacterInfo> cs = Characters.load(app, bookId);
                    if (cs.isEmpty()) {
                        StringBuilder sb = new StringBuilder();
                        for (int i = 0; i < bc.chapters.size() && sb.length() < 80000; i++) {
                            sb.append(bc.chapters.get(i).text).append('\n');
                        }
                        cs = Characters.extract(sb.toString());
                    }
                    ScriptBuilder.ChapterScript sc = NarrationGenerator.generate(app, book, chIdx,
                            ScriptBuilder.MODE_BEDTIME, cs, Prefs.llm(app));
                    StringBuilder sb = new StringBuilder();
                    if (sc != null && sc.segs != null) {
                        for (ScriptBuilder.Seg s : sc.segs) {
                            String t = s.text == null ? "" : s.text.trim();
                            if (t.length() == 0) {
                                continue;
                            }
                            if (sb.length() > 0) {
                                sb.append(s.newPara ? "\n\n" : "");
                            }
                            sb.append(t);
                        }
                        noteText = sc.note == null ? "" : sc.note.trim();
                    }
                    script = sb.toString().trim();
                    if (script.length() == 0) {
                        err = "本章没有可生成哄睡文稿的内容";
                    }
                } catch (Throwable t) {
                    err = t.getMessage() == null ? t.toString() : t.getMessage();
                }
                final String fScript = script;
                final String fErr = err;
                final String fNote = noteText;
                a.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (fErr.length() > 0) {
                            status.setText("生成失败：" + fErr);
                            status.setTextColor(Ui.TEXT2);
                            return;
                        }
                        status.setText(fNote.length() > 0 ? fNote : "哄睡文稿已生成：可以复制，或直接用它开始慢速朗读。");
                        body.setText(fScript);
                        copyBtn.setEnabled(true);
                        copyBtn.setAlpha(1f);
                        playBtn.setEnabled(true);
                        playBtn.setAlpha(1f);
                    }
                });
            }
        }, "nomi-bedtime-script").start();
    }
}
