package com.nomi.app;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.media.MediaPlayer;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;

/**
 * v0.9.3 播放页「✦ AI 音乐」弹出面板（由播放页音乐页底部工具行打开）：
 * <ul>
 *   <li>第一行：「音乐改编」+「AI 识谱」，只作用于当前正在播放 / 已加载的音乐，不再选择文件。</li>
 *   <li>第二行：「其他 AI 音乐功能」独占一行，点开后是「AI 创作歌曲」「AI 哄睡音乐」。</li>
 * </ul>
 * 识谱 / 改编在本机完成，生成结果写入 Community.aiTracks（filesDir/ai_music），
 * 在资产页「AI 音乐」分组中可以找到，并支持加入曲库播放 / 删除。
 */
public final class AiMusicSheet {

    private AiMusicSheet() {
    }

    private static int dp(Context c, float v) {
        return Ui.dp(c, v);
    }

    // ================================================================ 面板：AI 音乐

    public static void showMenu(final Activity a, final PlaybackSheets.Changed cb) {
        if (a == null || a.isFinishing()) {
            return;
        }
        final LinearLayout box = Ui.col(a);

        final File cur = currentTrackFile(a);
        // v5 深蓝琥珀极光头卡（对齐 tpl-aimusic .ai-hero）
        LinearLayout hero = Ui.col(a);
        android.graphics.drawable.GradientDrawable heroBg = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF3C41B8, 0xFF262066, 0xFF5B3E2B});
        heroBg.setCornerRadius(dp(a, 18));
        hero.setBackground(heroBg);
        hero.setElevation(dp(a, 4));
        hero.setPadding(dp(a, 16), dp(a, 14), dp(a, 16), dp(a, 14));
        TextView ey = Ui.tnum(a, "AI MUSIC · STUDIO", 10, 0xFFFADDA8, true);
        ey.setLetterSpacing(0.14f);
        hero.addView(ey);
        TextView hTitle = Ui.serif(a, "把此刻的旋律，谱成一首助眠曲", 16.5f, 0xFFFFFBF2, true);
        hTitle.setPadding(0, dp(a, 5), 0, 0);
        hero.addView(hTitle);
        String curLine = cur != null ? ("当前曲目：《" + cur.getName() + "》· 本地增强 + AI 乐理校正") : "先播放一首曲目，即可体验改编与识谱";
        TextView hSub = Ui.tv(a, curLine, 11, 0xD9FFFBF2, false);
        hSub.setPadding(0, dp(a, 4), 0, 0);
        hero.addView(hSub);
        LinearLayout.LayoutParams hlp = Ui.lpMatchWrap();
        hlp.bottomMargin = dp(a, 12);
        box.addView(hero, hlp);

        // ---- 第一行：音乐改编 + AI 识谱（同一行）
        LinearLayout row = Ui.row(a);
        LinearLayout.LayoutParams rlp = Ui.lpMatchWrap();
        rlp.bottomMargin = dp(a, 10);
        row.setLayoutParams(rlp);
        LinearLayout arrangeTile = tile(a, "⇄", "音乐改编", "5 帧滤波 + 音阶吸附，重奏为钢琴 / 八音盒纯音乐", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                File f = requireCurrentTrack(a);
                if (f != null) {
                    chooseInstrument(a, f);
                }
            }
        });
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        row.addView(arrangeTile, lp1);
        LinearLayout scoreTile = tile(a, "♫", "AI 识谱", "本地抑八度识谱 + 自配 AI 乐理和弦校正", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                File f = requireCurrentTrack(a);
                if (f != null) {
                    runScore(a, f);
                }
            }
        });
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp2.leftMargin = dp(a, 10);
        row.addView(scoreTile, lp2);
        box.addView(row);

        // ---- 第二行：其他 AI 音乐功能（独占一行）
        LinearLayout other = Ui.row(a);
        other.setBackground(Ui.bg(Ui.FILL, 14, a));
        other.setPadding(dp(a, 12), dp(a, 12), dp(a, 12), dp(a, 12));
        other.setClickable(true);
        other.setFocusable(true);
        other.setContentDescription("其他 AI 音乐功能");
        FrameLayout oiBox = new FrameLayout(a);
        oiBox.setBackground(Ui.bg(Ui.GOLD_SOFT, 10, a));
        FrameLayout.LayoutParams oilp = new FrameLayout.LayoutParams(dp(a, 16), dp(a, 16));
        oilp.gravity = Gravity.CENTER;
        oiBox.addView(Ui.icon(a, "sparkle", Ui.GOLD, 16), oilp);
        other.addView(oiBox, new LinearLayout.LayoutParams(dp(a, 34), dp(a, 34)));
        LinearLayout ocol = Ui.col(a);
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        olp.leftMargin = dp(a, 11);
        ocol.setLayoutParams(olp);
        ocol.addView(Ui.tv(a, "其他 AI 音乐功能", 14, Ui.TEXT, true));
        TextView osub = Ui.tv(a, "AI 创作歌曲 · AI 哄睡音乐 · PRO", 11, Ui.TEXT3, false);
        osub.setPadding(0, dp(a, 2), 0, 0);
        ocol.addView(osub);
        other.addView(ocol);
        other.addView(Ui.icon(a, "chev", Ui.TEXT3, 15));
        other.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!MeTab.isProActive(a)) {
                    MeTab.showProLockDialog(a, "AI 创作歌曲 / AI 哄睡音乐", "AI 写歌和哄睡音乐要调用生成模型，每次生成都有费用，所以放进了 NOMI PRO；不赞助也能照常阅读、听书、用离线语音。");
                    return;
                }
                showOther(a);
            }
        });
        box.addView(other, Ui.lpMatchWrap());

        TextView note = Ui.tv(a, "识谱为本地算法自动估计调性、速度、拍号与音符时值并绘制简谱 / 五线谱；改编为本地增强版（主旋律 + 三和弦伴奏 + 延迟回声）。两者都适合快速抓取与练习，不能替代专业扒谱或商业级编曲；生成结果保存在「资产 → AI 音乐」中。", 11, Ui.TEXT3, false);
        note.setLineSpacing(dp(a, 2), 1.45f);
        note.setPadding(dp(a, 2), dp(a, 10), dp(a, 2), 0);
        box.addView(note, Ui.lpMatchWrap());

        PlaybackSheets.showPanel(a, "AI 音乐", box);
    }

    private static LinearLayout tile(Activity a, String glyph, String title, String sub, View.OnClickListener l) {
        LinearLayout col = Ui.col(a);
        col.setBackground(Ui.bg(Ui.FILL, 14, a));
        col.setPadding(dp(a, 12), dp(a, 12), dp(a, 12), dp(a, 12));
        col.setClickable(true);
        col.setFocusable(true);
        col.setContentDescription(title);
        String iconKey = Ui.iconKeyFor(glyph);
        if (iconKey == null) {
            iconKey = "sparkle";
        }
        FrameLayout icBox = new FrameLayout(a);
        icBox.setBackground(Ui.bg(Ui.GOLD, 12, a));
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(dp(a, 20), dp(a, 20));
        ilp.gravity = Gravity.CENTER;
        icBox.addView(Ui.icon(a, iconKey, Ui.GOLD_INK, 20), ilp);
        col.addView(icBox, new LinearLayout.LayoutParams(dp(a, 38), dp(a, 38)));
        TextView t = Ui.tv(a, title, 14, Ui.TEXT, true);
        LinearLayout.LayoutParams tlp = Ui.lpWrap();
        tlp.topMargin = dp(a, 8);
        col.addView(t, tlp);
        TextView s = Ui.tv(a, sub, 10.5f, Ui.TEXT3, false);
        s.setLineSpacing(dp(a, 2), 1.35f);
        LinearLayout.LayoutParams slp = Ui.lpMatchWrap();
        slp.topMargin = dp(a, 3);
        col.addView(s, slp);
        col.setOnClickListener(l);
        return col;
    }

    /** 「其他 AI 音乐功能」：剩下哪些 AI 音乐功能 —— 原 AI 创作歌曲、AI 哄睡音乐。 */
    public static void showOther(final Activity a) {
        if (a == null || a.isFinishing()) {
            return;
        }
        if (!MeTab.isProActive(a)) {
            MeTab.showProLockDialog(a, "AI 创作歌曲 / AI 哄睡音乐", "AI 写歌和哄睡音乐要调用生成模型，每次生成都有费用，所以放进了 NOMI PRO；不赞助也能照常阅读、听书、用离线语音。");
            return;
        }
        LinearLayout box = Ui.col(a);
        LinearLayout g = Ui.listGroup(a);
        g.addView(Ui.listRow(a, "♪", "AI 创作歌曲", "写一段心情或主题，生成一首原创歌曲", "创作", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openAiMusic(a, AiMusicActivity.PURPOSE_SONG);
            }
        }), Ui.lpMatchWrap());
        Ui.listDivider(a, g, 56);
        g.addView(Ui.listRow(a, "✦", "AI 哄睡音乐", "描述今晚的画面与情绪，生成专属助眠曲", "创作", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openAiMusic(a, AiMusicActivity.PURPOSE_SLEEP);
            }
        }), Ui.lpMatchWrap());
        box.addView(g, Ui.lpMatchWrap());
        TextView note = Ui.tv(a, "生成的 AI 音乐可以在「资产 → AI 音乐」里找到，支持加入曲库播放或删除。", 11, Ui.TEXT3, false);
        note.setLineSpacing(dp(a, 2), 1.45f);
        note.setPadding(dp(a, 2), dp(a, 10), dp(a, 2), 0);
        box.addView(note, Ui.lpMatchWrap());
        PlaybackSheets.showPanel(a, "其他 AI 音乐功能", box);
    }

    private static void openAiMusic(Activity a, String purpose) {
        if (a == null || a.isFinishing()) {
            return;
        }
        if (!MeTab.isProActive(a)) {
            MeTab.showProLockDialog(a, "AI 创作歌曲 / AI 哄睡音乐", "AI 写歌和哄睡音乐要调用生成模型，每次生成都有费用，所以放进了 NOMI PRO；不赞助也能照常阅读、听书、用离线语音。");
            return;
        }
        PlaybackSheets.dismissTracked();
        try {
            Intent i = new Intent(a, AiMusicActivity.class);
            i.putExtra(AiMusicActivity.EXTRA_PURPOSE, purpose);
            a.startActivity(i);
        } catch (Throwable t) {
            Ui.toast(a, "AI 音乐暂时无法打开");
        }
    }

    // ================================================================ 当前正在播放的音乐

    private static File currentTrackFile(Context c) {
        String nm = Ambience.currentMusicName();
        if (nm == null || nm.length() == 0) {
            return null;
        }
        File f = new File(Library.musicDir(c), nm);
        return f.isFile() && f.length() > 0 ? f : null;
    }

    private static File requireCurrentTrack(Activity a) {
        File f = currentTrackFile(a);
        if (f == null) {
            Ui.toast(a, "当前没有正在播放的音乐，请先在音乐页播放一首音乐");
        }
        return f;
    }

    // ================================================================ 识谱 / 改编

    private static void runScore(final Activity a, final File f) {
        final TaskSheet sheet = new TaskSheet(a, "AI 识谱",
                "正在分析《" + f.getName() + "》的音高、节奏与调性（本机计算，约需数秒）…");
        MusicAi.transcribeScore(a, f, new MusicAi.Callback<MusicAi.ScoreResult>() {
            @Override
            public void onDone(MusicAi.ScoreResult result) {
                if (a.isFinishing()) {
                    return;
                }
                sheet.dismissQuietly();
                showScoreResult(a, result);
            }

            @Override
            public void onError(String message) {
                if (a.isFinishing()) {
                    return;
                }
                sheet.fail(message);
            }
        });
    }

    /** 识谱结果：常见简谱 + 五线谱可视化（ScoreView 绘制），附可复制的文本版。 */
    private static void showScoreResult(final Activity a, final MusicAi.ScoreResult result) {
        if (a == null || a.isFinishing()) {
            return;
        }
        LinearLayout box = Ui.col(a);
        TextView sum = Ui.tv(a, result.summary, 12, Ui.TEXT2, false);
        sum.setLineSpacing(dp(a, 2), 1.45f);
        box.addView(sum, Ui.lpMatchWrap());

        final ScoreView score = new ScoreView(a, result.midis, result.startMs, result.durationsMs, result.bpm,
                result.beatsPerBar, result.tonicPc, result.minorKey, result.keyLabel);
        LinearLayout.LayoutParams slp = Ui.lpMatchWrap();
        slp.topMargin = dp(a, 10);
        box.addView(score, slp);

        TextView note = Ui.tv(a, "简谱：按估计调性定调（" + result.keyLabel + "），1–7 = do re mi fa sol la si，数字上 / 下方的圆点表示高 / 低八度，# 表示升半音；数字下方一条 / 两条横线为八分 / 十六分音符，右侧圆点为附点，后面的短横线为延长线。\n"
                        + "五线谱：高音谱表，带调号（# / b）、小节线、符头（实心四分及更短、空心二分及更长）、符干、符尾（八分 / 十六分）、附点、临时升降号与加线。\n"
                        + "节拍（约 " + result.bpm + " BPM）、拍号（" + result.timeSigNum + "/" + result.timeSigDen + "，默认推定）、时值与调性均为本地算法对音频的估计，仅供参考，不能替代专业扒谱。",
                11, Ui.TEXT3, false);
        note.setLineSpacing(dp(a, 2), 1.45f);
        LinearLayout.LayoutParams nlp = Ui.lpMatchWrap();
        nlp.topMargin = dp(a, 10);
        box.addView(note, nlp);

        final TextView exportPdf = Ui.primaryBtn(a, "导出 PDF 乐谱（A4 白底打印版）", 44);
        exportPdf.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exportPdf.setEnabled(false);
                exportPdf.setText("正在生成 PDF 乐谱…");
                final Context app = a.getApplicationContext();
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            ScoreView off = new ScoreView(app, result.midis, result.startMs, result.durationsMs,
                                    result.bpm, result.beatsPerBar, result.tonicPc, result.minorKey, result.keyLabel);
                            final File pdf = off.exportPdf(app, result.title);
                            a.runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    exportPdf.setEnabled(true);
                                    exportPdf.setText("导出 PDF 乐谱（A4 白底打印版）");
                                    Ui.toast(a, "已导出 PDF 乐谱：" + pdf.getAbsolutePath());
                                }
                            });
                        } catch (final Throwable t) {
                            a.runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    exportPdf.setEnabled(true);
                                    exportPdf.setText("导出 PDF 乐谱（A4 白底打印版）");
                                    Ui.toast(a, "导出 PDF 失败：" + (t.getMessage() == null ? t.toString() : t.getMessage()));
                                }
                            });
                        }
                    }
                }, "nomi-score-pdf").start();
            }
        });
        LinearLayout.LayoutParams plp = Ui.lpMatchWrap();
        plp.topMargin = dp(a, 12);
        box.addView(exportPdf, plp);

        final TextView exportPng = Ui.ghostBtn(a, "导出高清乐谱长图（PNG）", 44);
        exportPng.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exportPng.setEnabled(false);
                exportPng.setText("正在生成高清长图…");
                final Context app = a.getApplicationContext();
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            ScoreView off = new ScoreView(app, result.midis, result.startMs, result.durationsMs,
                                    result.bpm, result.beatsPerBar, result.tonicPc, result.minorKey, result.keyLabel);
                            final File png = off.exportPng(app, result.title);
                            a.runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    exportPng.setEnabled(true);
                                    exportPng.setText("导出高清乐谱长图（PNG）");
                                    Ui.toast(a, "已导出乐谱长图：" + png.getAbsolutePath());
                                }
                            });
                        } catch (final Throwable t) {
                            a.runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    exportPng.setEnabled(true);
                                    exportPng.setText("导出高清乐谱长图（PNG）");
                                    Ui.toast(a, "导出图片失败：" + (t.getMessage() == null ? t.toString() : t.getMessage()));
                                }
                            });
                        }
                    }
                }, "nomi-score-png").start();
            }
        });
        LinearLayout.LayoutParams clp = Ui.lpMatchWrap();
        clp.topMargin = dp(a, 8);
        box.addView(exportPng, clp);

        TextView copy = Ui.textBtn(a, "复制纯文本简谱", Ui.TEXT3);
        copy.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copyText(a, result.toText());
            }
        });
        LinearLayout.LayoutParams tlp = Ui.lpWrap();
        tlp.gravity = Gravity.CENTER_HORIZONTAL;
        tlp.topMargin = dp(a, 4);
        box.addView(copy, tlp);

        TextView close = Ui.ghostBtn(a, "关闭", 44);
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PlaybackSheets.dismissTracked();
            }
        });
        LinearLayout.LayoutParams xlp = Ui.lpMatchWrap();
        xlp.topMargin = dp(a, 8);
        box.addView(close, xlp);
        PlaybackSheets.showPanel(a, "AI 识谱", box);
    }

    private static void copyText(Activity a, CharSequence txt) {
        if (a == null || txt == null || txt.length() == 0) {
            return;
        }
        try {
            ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("AI 识谱", txt));
                Ui.toast(a, "已复制简谱文本");
            }
        } catch (Throwable t) {
            Ui.toast(a, "复制失败");
        }
    }

    private static void chooseInstrument(final Activity a, final File f) {
        if (f == null || !f.isFile()) {
            Ui.toast(a, "当前播放的音乐文件不存在");
            return;
        }
        LinearLayout box = Ui.col(a);
        TextView tip = Ui.tv(a, "选择改编后的演奏乐器（纯音乐）\n当前音乐：《" + f.getName() + "》", 12, Ui.TEXT2, false);
        tip.setLineSpacing(dp(a, 2), 1.4f);
        tip.setPadding(dp(a, 2), 0, dp(a, 2), dp(a, 8));
        box.addView(tip, Ui.lpMatchWrap());
        for (int i = 0; i < MusicAi.ARRANGE_INSTRUMENTS.length; i++) {
            final String ins = MusicAi.ARRANGE_INSTRUMENTS[i];
            TextView opt = Ui.optionRow(a, ins, false, false);
            opt.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    runArrange(a, f, ins);
                }
            });
            box.addView(opt, Ui.lpMatchWrap());
        }
        PlaybackSheets.showPanel(a, "音乐改编", box);
    }

    private static void runArrange(final Activity a, final File f, final String instrument) {
        if (f == null || !f.isFile()) {
            Ui.toast(a, "当前播放的音乐文件不存在");
            return;
        }
        final TaskSheet sheet = new TaskSheet(a, "音乐改编",
                "正在提取《" + f.getName() + "》的主旋律，配上和弦伴奏与回声并用「" + instrument + "」重新演奏（本机合成，约需数秒）…");
        MusicAi.arrange(a, f, instrument, new MusicAi.Callback<MusicAi.ArrangeResult>() {
            @Override
            public void onDone(final MusicAi.ArrangeResult result) {
                if (a.isFinishing()) {
                    return;
                }
                sheet.done(result.toText(), "改编完成 · 已保存到「资产 → AI 音乐」");
                sheet.onExtra("试听改编结果", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        sheet.togglePreview(result.file);
                    }
                });
            }

            @Override
            public void onError(String message) {
                if (a.isFinishing()) {
                    return;
                }
                sheet.fail(message);
            }
        });
    }

    /** Bottom-sheet result panel shared by 识谱 / 改编：status + selectable body + copy + optional extra action + close. */
    private static final class TaskSheet {
        final Activity a;
        final Dialog dialog;
        final TextView status;
        final TextView body;
        final TextView copy;
        final TextView extra;
        final LinearLayout box;
        private MediaPlayer preview;
        private String previewPath = "";

        TaskSheet(final Activity a, String title, String progress) {
            this.a = a;
            box = Ui.col(a);
            status = Ui.tv(a, progress, 12, Ui.TEXT2, false);
            status.setLineSpacing(dp(a, 2), 1.45f);
            box.addView(status, Ui.lpMatchWrap());
            body = Ui.tv(a, "", 13, Ui.TEXT, false);
            body.setLineSpacing(dp(a, 3), 1.6f);
            body.setTextIsSelectable(true);
            body.setPadding(dp(a, 2), dp(a, 10), dp(a, 2), dp(a, 10));
            box.addView(body, Ui.lpMatchWrap());
            copy = Ui.ghostBtn(a, "复制结果", 42);
            copy.setEnabled(false);
            copy.setAlpha(0.45f);
            LinearLayout.LayoutParams clp = Ui.lpMatchWrap();
            clp.topMargin = dp(a, 8);
            box.addView(copy, clp);
            extra = Ui.ghostBtn(a, "", 42);
            extra.setVisibility(View.GONE);
            LinearLayout.LayoutParams elp = Ui.lpMatchWrap();
            elp.topMargin = dp(a, 8);
            box.addView(extra, elp);
            TextView close = Ui.ghostBtn(a, "关闭", 42);
            LinearLayout.LayoutParams xlp = Ui.lpMatchWrap();
            xlp.topMargin = dp(a, 8);
            box.addView(close, xlp);
            copy.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    CharSequence txt = body.getText();
                    if (txt == null || txt.length() == 0) {
                        return;
                    }
                    try {
                        ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) {
                            cm.setPrimaryClip(ClipData.newPlainText("AI 音乐", txt));
                            Ui.toast(a, "已复制");
                        }
                    } catch (Throwable t) {
                        Ui.toast(a, "复制失败");
                    }
                }
            });
            close.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    try {
                        dialog.dismiss();
                    } catch (Throwable ignored) {
                    }
                }
            });
            dialog = PlaybackSheets.showPanel(a, title, box);
            try {
                dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override
                    public void onDismiss(DialogInterface d) {
                        stopPreview();
                    }
                });
            } catch (Throwable ignored) {
            }
        }

        void dismissQuietly() {
            try {
                dialog.dismiss();
            } catch (Throwable ignored) {
            }
        }

        void done(String text, String statusText) {
            status.setText(statusText);
            status.setTextColor(Ui.TEXT2);
            body.setText(text);
            copy.setEnabled(true);
            copy.setAlpha(1f);
        }

        void fail(String message) {
            status.setText("失败：" + message);
            status.setTextColor(Ui.WARN);
        }

        void onExtra(String label, View.OnClickListener l) {
            extra.setText(label);
            extra.setVisibility(View.VISIBLE);
            extra.setOnClickListener(l);
        }

        void togglePreview(File f) {
            if (f == null || !f.isFile()) {
                Ui.toast(a, "音频文件不存在，无法试听");
                return;
            }
            String p = f.getAbsolutePath();
            if (preview != null && p.equals(previewPath) && preview.isPlaying()) {
                stopPreview();
                extra.setText("试听改编结果");
                return;
            }
            stopPreview();
            try {
                MediaPlayer mp = new MediaPlayer();
                mp.setDataSource(p);
                mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                    @Override
                    public void onCompletion(MediaPlayer m) {
                        stopPreview();
                        extra.setText("试听改编结果");
                    }
                });
                mp.prepare();
                mp.start();
                preview = mp;
                previewPath = p;
                extra.setText("停止试听");
            } catch (Throwable t) {
                stopPreview();
                Ui.toast(a, "试听失败：" + (t.getMessage() == null ? t.toString() : t.getMessage()));
            }
        }

        void stopPreview() {
            if (preview != null) {
                try {
                    if (preview.isPlaying()) {
                        preview.stop();
                    }
                } catch (Throwable ignored) {
                }
                try {
                    preview.release();
                } catch (Throwable ignored) {
                }
                preview = null;
            }
            previewPath = "";
        }
    }

    // ================================================================ 资产页 AI 音乐：加入曲库 / 播放 / 删除

    public static File trackFile(Community.AiTrack tr) {
        if (tr == null || tr.filePath == null || tr.filePath.length() == 0) {
            return null;
        }
        File f = new File(tr.filePath);
        return f.isFile() ? f : null;
    }

    /** Deterministic library copy name for an AI track, e.g. {@code AI_ai123.wav}. */
    public static String libraryCopyName(Community.AiTrack tr) {
        String id = tr == null || tr.id == null ? "" : tr.id.trim();
        if (id.length() == 0) {
            id = String.valueOf(System.currentTimeMillis());
        }
        String ext = "wav";
        if (tr != null && tr.filePath != null) {
            int dot = tr.filePath.lastIndexOf('.');
            if (dot > 0 && dot < tr.filePath.length() - 1) {
                ext = tr.filePath.substring(dot + 1);
            }
        }
        return "AI_" + id + "." + ext;
    }

    /** Copy an AI track into the local music library if needed; returns the library file name, or "" on failure. */
    public static String ensureInLibrary(Context c, Community.AiTrack tr) {
        File src = trackFile(tr);
        if (c == null || src == null) {
            return "";
        }
        String fileName = libraryCopyName(tr);
        File dst = new File(Library.musicDir(c), fileName);
        try {
            if (!dst.isFile() || dst.length() <= 0) {
                Library.copyFile(src, dst);
            }
            if (!dst.isFile() || dst.length() <= 0) {
                return "";
            }
            if (!tr.inMix) {
                tr.inMix = true;
                Community.saveAiTrack(c, tr);
            }
            return fileName;
        } catch (Throwable t) {
            return "";
        }
    }

    /** Copy (if needed) into the music library and play it through the normal music layer. */
    public static boolean playAiTrack(Context c, Community.AiTrack tr) {
        if (c == null || tr == null) {
            return false;
        }
        String fileName = ensureInLibrary(c, tr);
        if (fileName.length() == 0) {
            return false;
        }
        Prefs.setMusicTrack(c, fileName);
        Ambience.playMusicFile(c, fileName, Prefs.musicVolume(c));
        MusicService.send(c, MusicService.ACTION_SYNC);
        return true;
    }

    /** Delete the AI track record, generated file and its library copy; stops music if that copy is playing. */
    public static void deleteAiTrack(Context c, Community.AiTrack tr) {
        if (c == null || tr == null) {
            return;
        }
        try {
            String fileName = libraryCopyName(tr);
            if (fileName.equals(Ambience.currentMusicName())) {
                Ambience.stopMusic();
                MusicService.send(c, MusicService.ACTION_SYNC);
            }
            File copy = new File(Library.musicDir(c), fileName);
            if (copy.exists()) {
                //noinspection ResultOfMethodCallIgnored
                copy.delete();
            }
        } catch (Throwable ignored) {
        }
        Community.deleteAiTrack(c, tr.id);
    }
}
