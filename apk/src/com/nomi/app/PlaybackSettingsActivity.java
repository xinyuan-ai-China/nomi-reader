package com.nomi.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;
import java.util.Locale;

/**
 * §5.8 播放设置页（全屏）：承载全部与当前在听内容相关的能力（朗读模式 / 角色声线 / 音色与语速 /
 * 朗读引擎 / AI 改写 / 目录书签 / 跟随朗读 / 显示原文 / 纯阅读 / 离线下载 / 加入集锦 / 睡眠定时 /
 * 自动渐弱 / 计时退出），修改后立即作用于当前播放，不改写全局默认（朗读引擎除外，由高级页切换）。
 */
public final class PlaybackSettingsActivity extends Activity {

    private FrameLayout coverBox;
    private TextView infoTitle;
    private TextView infoSub;
    private TextView valMode;
    private TextView valRoles;
    private TextView valVoice;
    private TextView valEngine;
    private TextView valToc;
    private TextView valCollection;
    private TextView valTimer;
    private TextView valKeep;
    private String coverKey = "";
    private boolean built = false;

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
        built = true;
        refreshInfo();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!Ui.ensureTheme(this)) {
            return;
        }
        if (built) {
            refreshInfo();
            updateKeepRow();
        }
    }

    private boolean ignoringBatteryOptimizations() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Throwable t) {
            return false;
        }
    }

    private void updateKeepRow() {
        if (valKeep == null) {
            return;
        }
        boolean ok = ignoringBatteryOptimizations();
        valKeep.setText(ok ? "已开启" : "去开启");
        valKeep.setTextColor(ok ? Ui.BRAND : Ui.TEXT3);
    }

    private void requestBackgroundExemption() {
        if (ignoringBatteryOptimizations()) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Throwable t) {
                Ui.toast(this, "系统未提供电池优化设置入口");
            }
            return;
        }
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Throwable t) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Throwable t2) {
                Ui.toast(this, "请到系统设置 → 电池 → 电池优化中允许诺眠后台运行");
            }
        }
    }

    private final PlaybackSheets.Changed changed = new PlaybackSheets.Changed() {
        @Override
        public void onChanged() {
            refreshInfo();
        }
    };

    private View build() {
        LinearLayout root = Ui.col(this);
        root.setBackground(Ui.pageBg(this));
        root.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // ---------------- 顶部栏：返回 36 + 标题 15/600 + 新建 36
        LinearLayout top = Ui.row(this);
        top.setPadding(dp(16), dp(10), dp(16), dp(8));
        TextView back = Ui.iconCircle(this, "‹");
        back.setTextSize(22);
        back.setContentDescription("返回");
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        top.addView(back);
        TextView title = Ui.tv(this, "播放设置", 15, Ui.TEXT, true);
        title.setPadding(dp(10), 0, 0, 0);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView add = Ui.iconCircle(this, "＋");
        add.setTextSize(19);
        add.setContentDescription("音乐");
        add.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(PlaybackSettingsActivity.this, MusicActivity.class));
            }
        });
        top.addView(add);
        root.addView(top, Ui.lpMatchWrap());

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        sv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout page = Ui.col(this);
        page.setPadding(dp(20), dp(4), dp(20), dp(24));
        sv.addView(page, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(sv);

        // ---------------- 当前播放信息卡
        LinearLayout info = Ui.cardBox(this, 14, 14, 14);
        LinearLayout infoRow = Ui.row(this);
        coverBox = new FrameLayout(this);
        coverBox.setLayoutParams(new LinearLayout.LayoutParams(dp(46), dp(60)));
        infoRow.addView(coverBox);
        LinearLayout infoCol = Ui.col(this);
        LinearLayout.LayoutParams iclp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        iclp.leftMargin = dp(12);
        infoCol.setLayoutParams(iclp);
        infoTitle = Ui.tv(this, "尚未开始朗读", 13.5f, Ui.TEXT, true);
        infoTitle.setSingleLine(true);
        infoTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        infoCol.addView(infoTitle);
        infoSub = Ui.tv(this, "从资产或发现页挑一本书开始", 10.5f, Ui.TEXT3, false);
        infoSub.setPadding(0, dp(4), 0, 0);
        infoSub.setLineSpacing(dp(2), 1.3f);
        infoCol.addView(infoSub);
        infoRow.addView(infoCol);
        info.addView(infoRow, Ui.lpMatchWrap());
        page.addView(info, Ui.lpMatchWrap());

        // ---------------- 分组「朗读」
        page.addView(Ui.sectionTitle(this, "朗读"));
        LinearLayout gRead = Ui.listGroup(this);
        valMode = rowItem(gRead, "☰", "朗读模式", "通读 / 扮演读书 / 三人解说 / 哄睡故事", "", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PlaybackSheets.showModes(PlaybackSettingsActivity.this, changed);
            }
        });
        Ui.listDivider(this, gRead, 56);
        valRoles = rowItem(gRead, "◉", "角色声线", "编辑每个角色的音色 / 音高 / 语速", "", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PlaybackSheets.showModes(PlaybackSettingsActivity.this, changed);
            }
        });
        Ui.listDivider(this, gRead, 56);
        valVoice = rowItem(gRead, "≋", "音色与语速", "全局语速 0.5×–3.0× · 音调 0.50–2.00", "", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PlaybackSheets.showVoiceSpeed(PlaybackSettingsActivity.this, changed);
            }
        });
        Ui.listDivider(this, gRead, 56);
        valEngine = rowItem(gRead, "⌁", "朗读引擎", "系统朗读 / 离线语音 / 自定义云端", "", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(PlaybackSettingsActivity.this, AdvancedDeveloperActivity.class));
            }
        });
        Ui.listDivider(this, gRead, 56);
        rowItem(gRead, "✦", "AI 改写本段", "PRO · 让 AI 把当前段落改写成更适合入睡的版本", "PRO", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PlaybackSheets.showAiRewrite(PlaybackSettingsActivity.this);
            }
        });
        Ui.listDivider(this, gRead, 56);
        rowItem(gRead, "✦", "AI 哄睡文稿", "生成本章的哄睡故事文稿，可复制或一键用哄睡故事朗读", "本章", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String bid = PlaybackSheets.currentBookId(PlaybackSettingsActivity.this);
                int ch = PlaybackSheets.currentChapter(PlaybackSettingsActivity.this, bid);
                PlaybackSheets.showBedtimeScript(PlaybackSettingsActivity.this, bid, ch, changed);
            }
        });
        page.addView(gRead, Ui.lpMatchWrap());

        // ---------------- 分组「本篇」
        page.addView(Ui.sectionTitle(this, "本篇"));
        LinearLayout gBook = Ui.listGroup(this);
        valToc = rowItem(gBook, "☰", "目录 · 书签", "跳章、添加或定位本书记忆书签", "", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PlaybackSheets.showToc(PlaybackSettingsActivity.this, changed, false);
            }
        });
        Ui.listDivider(this, gBook, 56);
        gBook.addView(Ui.toggleRow(this, "跟随朗读", "打开阅读器并实时高亮当前朗读段落", false, new Ui.OnToggle() {
            @Override
            public void onChange(boolean checked) {
                if (checked) {
                    openReader(true);
                }
            }
        }), Ui.lpMatchWrap());
        Ui.listDivider(this, gBook, 56);
        gBook.addView(Ui.toggleRow(this, "朗读时显示原文", "在播放页歌词层显示正在朗读的原文句子", Prefs.showOriginalText(this), new Ui.OnToggle() {
            @Override
            public void onChange(boolean checked) {
                Prefs.setShowOriginalText(PlaybackSettingsActivity.this, checked);
                Ui.toast(PlaybackSettingsActivity.this, checked ? "播放页将显示原文" : "播放页已隐藏原文");
                refreshInfo();
            }
        }), Ui.lpMatchWrap());
        Ui.listDivider(this, gBook, 56);
        rowItem(gBook, "▤", "纯阅读", "无播放条的独立阅读器，只保留阅读本身", "打开阅读器", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openReader(false);
            }
        });
        Ui.listDivider(this, gBook, 56);
        rowItem(gBook, "⇩", "离线下载本篇", "用当前云端引擎缓存本章语音，断网也能听", "缓存本章语音", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PlaybackSheets.downloadCurrentChapter(PlaybackSettingsActivity.this, changed);
            }
        });
        Ui.listDivider(this, gBook, 56);
        valCollection = rowItem(gBook, "❖", "加入集锦", "把当前段落收进集锦，稍后回听或生成卡片", "", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (PlaybackSheets.addCurrentToCollection(PlaybackSettingsActivity.this)) {
                    refreshInfo();
                }
            }
        });
        page.addView(gBook, Ui.lpMatchWrap());

        // ---------------- 分组「睡前」
        page.addView(Ui.sectionTitle(this, "睡前"));
        LinearLayout gSleep = Ui.listGroup(this);
        valTimer = rowItem(gSleep, "◷", "睡眠定时", "到点停止全部音频（朗读与音乐）或退出，可随时调整", "", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PlaybackSheets.showTimer(PlaybackSettingsActivity.this, changed);
            }
        });
        Ui.listDivider(this, gSleep, 56);
        gSleep.addView(Ui.toggleRow(this, "入睡自动渐弱", "定时到点前 8 秒把朗读、音乐与白噪声音量淡出至静音", Prefs.sleepFade(this), new Ui.OnToggle() {
            @Override
            public void onChange(boolean checked) {
                Prefs.setSleepFade(PlaybackSettingsActivity.this, checked);
            }
        }), Ui.lpMatchWrap());
        Ui.listDivider(this, gSleep, 56);
        gSleep.addView(Ui.toggleRow(this, "计时结束退出软件", "定时到点后直接退出应用，而不是暂停后询问", Prefs.timerExit(this), new Ui.OnToggle() {
            @Override
            public void onChange(boolean checked) {
                Prefs.setTimerExit(PlaybackSettingsActivity.this, checked);
            }
        }), Ui.lpMatchWrap());
        page.addView(gSleep, Ui.lpMatchWrap());

        // ---------------- 分组「后台保活」
        page.addView(Ui.sectionTitle(this, "后台保活"));
        LinearLayout gKeep = Ui.listGroup(this);
        valKeep = rowItem(gKeep, "⛨", "忽略电池优化", "允许本应用在息屏与深度休眠时继续朗读 / 播放音乐（系统设置 → 电池优化）", "", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                requestBackgroundExemption();
            }
        });
        page.addView(gKeep, Ui.lpMatchWrap());
        TextView keepNote = Ui.tv(this, "息屏后播放中断通常由系统省电策略清理后台造成。开启「忽略电池优化」并在最近任务中锁定本应用可显著减少卡顿；不同品牌手机还可在系统管家中允许自启动与后台运行。", 11, Ui.TEXT3, false);
        keepNote.setLineSpacing(dp(2), 1.4f);
        keepNote.setPadding(dp(2), dp(10), dp(2), 0);
        page.addView(keepNote, Ui.lpMatchWrap());

        TextView note = Ui.tv(this, "以上设置只作用于当前播放，不会改写全局默认；全部播放相关选项都集中在这里。", 11, Ui.TEXT3, false);
        note.setLineSpacing(dp(2), 1.4f);
        note.setPadding(dp(2), dp(14), dp(2), 0);
        page.addView(note, Ui.lpMatchWrap());

        // ---------------- 底部双按钮：分享本段 / 停止朗读
        LinearLayout foot = Ui.row(this);
        foot.setPadding(dp(20), dp(8), dp(20), dp(16));
        TextView share = Ui.ghostBtn(this, "分享本段", 44);
        share.setContentDescription("分享本段");
        share.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                shareSegment();
            }
        });
        TextView stop = Ui.ghostBtn(this, "停止朗读", 44);
        stop.setTextColor(Ui.isNight() ? Ui.WARN : 0xFFC0562A);
        stop.setBackground(Ui.bg(Ui.bgSoft(Ui.WARN), 14, PlaybackSettingsActivity.this));
        stop.setContentDescription("停止朗读");
        stop.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PlaybackService svc = PlaybackService.get();
                if (svc != null) {
                    svc.stopAll();
                } else {
                    Ambience.stopNoise();
                }
                Ui.toast(PlaybackSettingsActivity.this, "已停止朗读");
                refreshInfo();
            }
        });
        LinearLayout.LayoutParams s1 = new LinearLayout.LayoutParams(0, dp(44), 1f);
        LinearLayout.LayoutParams s2 = new LinearLayout.LayoutParams(0, dp(44), 1f);
        s2.leftMargin = dp(10);
        foot.addView(share, s1);
        foot.addView(stop, s2);
        root.addView(foot, Ui.lpMatchWrap());

        return root;
    }

    private TextView rowItem(LinearLayout group, String glyph, String title, String sub, String initialValue, View.OnClickListener click) {
        LinearLayout row = Ui.row(this);
        row.setPadding(dp(14), dp(12), dp(14), dp(12));
        row.setMinimumHeight(dp(56));
        row.setClickable(true);
        row.setFocusable(true);
        row.setContentDescription(title);
        row.setOnClickListener(click);
        TextView ic = new TextView(this);
        ic.setText(glyph);
        ic.setTextSize(15);
        ic.setTextColor(Ui.BRAND);
        ic.setGravity(Gravity.CENTER);
        ic.setBackground(Ui.bg(Ui.BRAND_SOFT, 9, this));
        row.addView(ic, new LinearLayout.LayoutParams(dp(30), dp(30)));
        LinearLayout col = Ui.col(this);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.leftMargin = dp(12);
        col.setLayoutParams(clp);
        col.addView(Ui.tv(this, title, 14, Ui.TEXT, false));
        if (sub != null && sub.length() > 0) {
            TextView st = Ui.tv(this, sub, 11, Ui.TEXT3, false);
            st.setPadding(0, dp(2), 0, 0);
            col.addView(st);
        }
        row.addView(col);
        TextView vt = Ui.tnum(this, initialValue == null ? "" : initialValue, 12.5f, Ui.TEXT3, false);
        vt.setPadding(dp(8), 0, 0, 0);
        row.addView(vt);
        TextView ch = Ui.tv(this, "›", 18, Ui.TEXT3, false);
        ch.setPadding(dp(6), 0, 0, 0);
        row.addView(ch);
        group.addView(row, Ui.lpMatchWrap());
        return vt;
    }

    private String engineLabel() {
        TtsProviders.Provider p = Prefs.activeProvider(this);
        if (p == null) {
            return "系统朗读";
        }
        if ("builtin".equals(p.id) || "builtin".equals(p.type)) {
            return "离线语音";
        }
        if ("system".equals(p.id) || "system".equals(p.type)) {
            return "系统朗读";
        }
        String n = p.name == null ? "" : p.name.trim();
        return n.length() == 0 ? "自定义引擎" : n;
    }

    private void refreshInfo() {
        if (infoTitle == null || infoSub == null) {
            return;
        }
        final String bookId = PlaybackSheets.currentBookId(this);
        Library.Book book = bookId == null || bookId.length() == 0 ? null : Library.get(this, bookId);
        final boolean loaded = PlaybackSheets.sameAsLoaded(this, bookId);
        final boolean hasBook = book != null;
        String title;
        String sub;
        if (hasBook && loaded) {
            title = PlaybackService.stateBookTitle == null || PlaybackService.stateBookTitle.length() == 0 ? book.title : PlaybackService.stateBookTitle;
            String mode = ScriptBuilder.modeLabel(PlaybackSheets.currentMode(this, bookId));
            sub = "第 " + (PlaybackService.stateChapter + 1) + " 章 · 第 " + (PlaybackService.stateSeg + 1) + " 段 · "
                    + PlaybackSheets.currentVoiceLabel(this) + " · 语速 " + String.format(Locale.US, "%.2f", Prefs.playbackSpeed(this)) + "× · " + mode;
        } else if (hasBook) {
            title = book.title;
            int ch = PlaybackSheets.currentChapter(this, bookId);
            int sg = PlaybackSheets.currentSeg(this, bookId);
            String mode = ScriptBuilder.modeLabel(PlaybackSheets.currentMode(this, bookId));
            sub = "上次听到 第 " + (ch + 1) + " 章 · 第 " + (sg + 1) + " 段 · "
                    + PlaybackSheets.currentVoiceLabel(this) + " · 语速 " + String.format(Locale.US, "%.2f", Prefs.playbackSpeed(this)) + "× · " + mode
                    + (PlaybackService.statePreparing ? " · 正在准备…" : " · 未在播放");
        } else {
            title = "尚未开始朗读";
            sub = "从资产或发现页挑一本书开始";
        }
        infoTitle.setText(title);
        infoSub.setText(sub);
        infoTitle.setContentDescription(title);
        infoSub.setContentDescription(sub);

        String author = hasBook && book.author != null ? book.author : "";
        String newCoverKey = title + "|" + author + "|" + Ui.isNight();
        if (coverBox != null && !newCoverKey.equals(coverKey)) {
            coverKey = newCoverKey;
            coverBox.removeAllViews();
            View cover = Ui.bookCover(this, hasBook ? title : "诺眠", author, 46, 60, 10);
            coverBox.addView(cover, new FrameLayout.LayoutParams(dp(46), dp(60)));
        }

        if (valMode != null) {
            valMode.setText(ScriptBuilder.modeLabel(PlaybackSheets.currentMode(this, bookId)));
        }
        if (valRoles != null) {
            int n = 0;
            if (hasBook) {
                try {
                    List<Characters.CharacterInfo> cs = Characters.load(this, bookId);
                    n = cs == null ? 0 : cs.size();
                } catch (Throwable ignored) {
                }
            }
            valRoles.setText(n + " 个角色");
        }
        if (valVoice != null) {
            valVoice.setText(String.format(Locale.US, "%.2f× · %.2f", Prefs.playbackSpeed(this), Prefs.voicePitch(this)));
        }
        if (valEngine != null) {
            valEngine.setText(engineLabel());
        }
        if (valToc != null) {
            int bm = 0;
            if (hasBook) {
                try {
                    List<Bookmarks.Bookmark> bs = Bookmarks.listForBook(this, bookId);
                    bm = bs == null ? 0 : bs.size();
                } catch (Throwable ignored) {
                }
            }
            valToc.setText(bm + " 条");
        }
        if (valCollection != null) {
            int nc = 0;
            try {
                nc = Community.collections(this).size();
            } catch (Throwable ignored) {
            }
            valCollection.setText(nc + " 段");
        }
        if (valTimer != null) {
            try {
                if (SleepTimer.active()) {
                    valTimer.setText(SleepTimer.format(SleepTimer.remainingMs()));
                    valTimer.setTextColor(Ui.BRAND);
                } else {
                    valTimer.setText("未设定");
                    valTimer.setTextColor(Ui.TEXT3);
                }
            } catch (Throwable ignored) {
                valTimer.setText("未设定");
            }
        }
    }

    private void openReader(boolean follow) {
        String bookId = PlaybackSheets.currentBookId(this);
        if (bookId == null || bookId.length() == 0 || Library.get(this, bookId) == null) {
            Ui.toast(this, "先在「资产」或「发现」里选一本书");
            return;
        }
        Intent i = new Intent(this, ReaderActivity.class);
        i.putExtra("bookId", bookId);
        if (follow) {
            i.putExtra("follow", true);
            if (PlaybackSheets.sameAsLoaded(this, bookId) && PlaybackService.stateScript != null) {
                i.putExtra("chapter", PlaybackService.stateChapter);
                i.putExtra("seg", 0);
            }
        }
        startActivity(i);
    }

    private void shareSegment() {
        String bookId = PlaybackSheets.currentBookId(this);
        String text = PlaybackSheets.currentSegText(this, bookId);
        if (text == null || text.trim().length() == 0) {
            Ui.toast(this, "先在播放页开始朗读，再分享当前段落");
            return;
        }
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("诺眠 · 当前段落", text.trim()));
            }
            Ui.toast(this, "已复制当前段落到剪贴板");
        } catch (Throwable t) {
            Ui.toast(this, "复制失败：" + t.getMessage());
        }
    }
}
