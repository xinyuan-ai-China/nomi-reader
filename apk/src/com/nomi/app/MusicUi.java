package com.nomi.app;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.media.MediaMetadataRetriever;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * §5.14 音乐播放列表面板：播放方式胶囊（列表循环 / 单曲循环 / 顺序播放 / 随机播放，持久化）、
 * 带编号的完整播放列表、当前曲高亮、单曲移除、导入音乐。播放行为仍由 {@link Ambience} 负责。
 */
public final class MusicUi {

    public interface Host {
        void importMusic();
    }

    private static Dialog sheet;
    private static final Map<String, String> DURATION_CACHE = new HashMap<>();

    private MusicUi() {
    }

    public static void dismiss() {
        if (sheet != null) {
            try {
                sheet.dismiss();
            } catch (Throwable ignored) {
            }
            sheet = null;
        }
    }

    public static String summary(Context c) {
        List<String> names = Ambience.musicNames(c);
        if (names.isEmpty()) {
            return "尚未导入音乐 · 点此打开播放列表";
        }
        String mode = Ambience.musicPlayModeLabel(c);
        if (Ambience.musicPlaying() || Ambience.isMusicPaused()) {
            String cur = Ambience.currentMusicName();
            return (cur == null || cur.length() == 0 ? "纯音乐" : cur) + " · " + mode;
        }
        return names.size() + " 首音乐 · " + mode;
    }

    private static void show(final Activity a, final Host host, final View.OnClickListener onRefreshRefresh) {
        final LinearLayout box = Ui.col(a);
        LinearLayout head = Ui.row(a);
        head.addView(Ui.tv(a, "播放列表", 18, Ui.TEXT, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView imp = Ui.tv(a, "导入音乐", 13, Ui.BRAND, true);
        imp.setPadding(Ui.dp(a, 10), Ui.dp(a, 6), Ui.dp(a, 2), Ui.dp(a, 6));
        imp.setClickable(true);
        imp.setFocusable(true);
        imp.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismiss();
                if (host != null) {
                    host.importMusic();
                }
            }
        });
        head.addView(imp);
        LinearLayout.LayoutParams hlp = Ui.lpMatchWrap();
        hlp.bottomMargin = Ui.dp(a, 10);
        head.setLayoutParams(hlp);
        box.addView(head);

        // ---- v1.1.0: playlist selector (activity playlist drives playback order) + manage entry
        final String activeId = MusicStore.activeId(a);
        HorizontalScrollView pHsv = new HorizontalScrollView(a);
        pHsv.setHorizontalScrollBarEnabled(false);
        LinearLayout pRow = Ui.row(a);
        pRow.setPadding(0, 0, 0, Ui.dp(a, 8));
        for (final MusicStore.Playlist pl : MusicStore.playlists(a)) {
            boolean on = pl.id.equals(activeId);
            TextView chip = Ui.chip(a, pl.name, on);
            chip.setTextSize(11.5f);
            chip.setPadding(Ui.dp(a, 12), Ui.dp(a, 6), Ui.dp(a, 12), Ui.dp(a, 6));
            LinearLayout.LayoutParams lp = Ui.lpWrap();
            lp.rightMargin = Ui.dp(a, 6);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Ambience.switchPlaylist(a, pl.id);
                    MusicService.send(a, MusicService.ACTION_SYNC);
                    dismiss();
                    new Handler(Looper.getMainLooper()).post(new Runnable() {
                        @Override
                        public void run() {
                            show(a, host, null);
                        }
                    });
                }
            });
            pRow.addView(chip, lp);
        }
        TextView manage = Ui.tv(a, "管理 / 排序 ›", 12, Ui.BRAND, true);
        manage.setPadding(Ui.dp(a, 8), Ui.dp(a, 4), Ui.dp(a, 2), Ui.dp(a, 4));
        manage.setClickable(true);
        manage.setFocusable(true);
        manage.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismiss();
                Intent i = new Intent(a, PlaylistActivity.class);
                a.startActivity(i);
            }
        });
        pRow.addView(manage);
        pHsv.addView(pRow);
        box.addView(pHsv, Ui.lpMatchWrap());

        // ---- play mode chips (persisted)
        LinearLayout modes = Ui.row(a);
        LinearLayout.LayoutParams mlp = Ui.lpMatchWrap();
        mlp.bottomMargin = Ui.dp(a, 12);
        modes.setLayoutParams(mlp);
        final String curMode = Prefs.musicPlayMode(a);
        for (int i = 0; i < Ambience.MUSIC_MODES.length; i++) {
            final String mode = Ambience.MUSIC_MODES[i];
            boolean on = mode.equals(curMode);
            TextView chip = Ui.chip(a, Ambience.MUSIC_MODE_LABELS[i], on);
            chip.setTextSize(11.5f);
            chip.setPadding(Ui.dp(a, 2), Ui.dp(a, 7), Ui.dp(a, 2), Ui.dp(a, 7));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) {
                clp.leftMargin = Ui.dp(a, 5);
            }
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Prefs.setMusicPlayMode(a, mode);
                    Ambience.applyMusicPlayMode(a);
                    final Handler h = new Handler(Looper.getMainLooper());
                    dismiss();
                    h.post(new Runnable() {
                        @Override
                        public void run() {
                            show(a, host, null);
                        }
                    });
                }
            });
            modes.addView(chip, clp);
        }
        box.addView(modes);

        // ---- playlist rows (active playlist order)
        final List<String> names = Ambience.playQueue(a);
        if (names.isEmpty()) {
            LinearLayout empty = Ui.col(a);
            empty.setBackground(Ui.bg(Ui.CARD, 12, a));
            empty.setElevation(Ui.dp(a, 2));
            empty.setPadding(Ui.dp(a, 16), Ui.dp(a, 18), Ui.dp(a, 16), Ui.dp(a, 18));
            empty.setGravity(Gravity.CENTER_HORIZONTAL);
            TextView ic = Ui.tv(a, "♪", 24, Ui.BRAND, true);
            ic.setGravity(Gravity.CENTER);
            empty.addView(ic);
            TextView t = Ui.tv(a, "播放列表还是空的", 14, Ui.TEXT, true);
            LinearLayout.LayoutParams tlp = Ui.lpWrap();
            tlp.topMargin = Ui.dp(a, 8);
            empty.addView(t, tlp);
            TextView d = Ui.tv(a, "点右上角「导入音乐」添加本地 mp3 / m4a / wav / flac；\n也可以把 AI 生成并加入混音的曲目收进这里。", 11.5f, Ui.TEXT3, false);
            d.setGravity(Gravity.CENTER);
            d.setLineSpacing(Ui.dp(a, 2), 1.4f);
            LinearLayout.LayoutParams dlp = Ui.lpWrap();
            dlp.topMargin = Ui.dp(a, 6);
            empty.addView(d, dlp);
            box.addView(empty);
        } else {
            final String curName = Ambience.currentMusicName();
            final boolean curActive = Ambience.musicPlaying() || Ambience.isMusicPaused();
            for (int i = 0; i < names.size(); i++) {
                final String nm = names.get(i);
                final int number = i + 1;
                boolean isCur = curActive && nm.equals(curName);
                LinearLayout row = Ui.row(a);
                row.setBackground(isCur ? Ui.bgStroke(Ui.CARD, 12, Ui.BRAND, 1.5f, a) : Ui.bg(Ui.CARD, 12, a));
                row.setElevation(Ui.dp(a, 2));
                row.setPadding(Ui.dp(a, 12), Ui.dp(a, 9), Ui.dp(a, 10), Ui.dp(a, 9));
                LinearLayout.LayoutParams rlp = Ui.lpMatchWrap();
                rlp.bottomMargin = Ui.dp(a, 7);
                row.setLayoutParams(rlp);

                row.addView(Ui.tnum(a, String.format(Locale.US, "%02d", number), 11, isCur ? Ui.BRAND : Ui.TEXT3, true));
                LinearLayout col = Ui.col(a);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                clp.leftMargin = Ui.dp(a, 10);
                col.setLayoutParams(clp);
                TextView nt = Ui.tv(a, nm, 13, isCur ? Ui.BRAND : Ui.TEXT, isCur);
                nt.setSingleLine(true);
                nt.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                col.addView(nt);
                String sub = isCur && Ambience.musicPlaying() ? "正在播放 · 本地音频"
                        : (isCur && Ambience.isMusicPaused() ? "已暂停 · 本地音频" : "本地音频");
                col.addView(Ui.tv(a, sub, 10, Ui.TEXT3, false));
                row.addView(col);
                TextView dur = Ui.tnum(a, durationOf(a, nm), 10.5f, Ui.TEXT3, false);
                dur.setPadding(Ui.dp(a, 8), 0, Ui.dp(a, 4), 0);
                row.addView(dur);
                TextView rm = new TextView(a);
                rm.setText("✕");
                rm.setTextSize(10);
                rm.setTextColor(Ui.TEXT3);
                rm.setGravity(Gravity.CENTER);
                rm.setBackground(Ui.bg(Ui.FILL, 999, a));
                rm.setContentDescription("移除 " + nm);
                rm.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(a, 24), Ui.dp(a, 24)));
                rm.setClickable(true);
                rm.setFocusable(true);
                rm.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        boolean wasCur = nm.equals(Ambience.currentMusicName());
                        if (MusicStore.DEFAULT_ID.equals(activeId)) {
                            File f = new File(Library.musicDir(a), nm);
                            if (f.exists()) {
                                //noinspection ResultOfMethodCallIgnored
                                f.delete();
                            }
                            MusicStore.forgetTrack(a, nm);
                            DURATION_CACHE.remove(nm);
                            if (wasCur) {
                                Ambience.stopMusic();
                                MusicService.send(a, MusicService.ACTION_SYNC);
                            }
                            Ui.toast(a, "已从播放列表移除：" + nm);
                        } else {
                            MusicStore.removeTrack(a, activeId, nm);
                            if (wasCur) {
                                Ambience.stopMusic();
                                MusicService.send(a, MusicService.ACTION_SYNC);
                            }
                            Ui.toast(a, "已从歌单移除：" + nm);
                        }
                        final Handler h = new Handler(Looper.getMainLooper());
                        dismiss();
                        h.post(new Runnable() {
                            @Override
                            public void run() {
                                show(a, host, null);
                            }
                        });
                    }
                });
                row.addView(rm);
                row.setClickable(true);
                row.setFocusable(true);
                row.setContentDescription("播放 " + nm);
                row.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        Ambience.playMusicFile(a, nm, Prefs.musicVolume(a));
                        Prefs.setMusicTrack(a, nm);
                        MusicService.send(a, MusicService.ACTION_SYNC);
                        Ui.toast(a, "正在播放：" + nm);
                        final Handler h = new Handler(Looper.getMainLooper());
                        dismiss();
                        h.post(new Runnable() {
                            @Override
                            public void run() {
                                show(a, host, null);
                            }
                        });
                    }
                });
                box.addView(row);
            }
        }

        TextView note = Ui.tv(a, "当前歌单：" + MusicStore.playlistName(a, activeId) + "。点「管理 / 排序」可新建歌单、把歌曲加入歌单并按住 ≡ 自定义顺序；顺序播放到最后一首自动停止，随机播放结束后随机切歌。播放方式与歌单保存在本机。", 11, Ui.TEXT3, false);
        note.setLineSpacing(Ui.dp(a, 2), 1.45f);
        note.setPadding(Ui.dp(a, 2), Ui.dp(a, 8), Ui.dp(a, 2), 0);
        box.addView(note);

        dismiss();
        sheet = Ui.bottomSheet(a, null, box);
    }

    public static void show(final Activity a, final Host host) {
        show(a, host, null);
    }

    private static String durationOf(Context c, String name) {
        String key = name;
        String cached = DURATION_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        String out = "--:--";
        MediaMetadataRetriever mmr = null;
        try {
            File f = new File(Library.musicDir(c), name);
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
        DURATION_CACHE.put(key, out);
        return out;
    }
}
