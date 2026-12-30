package com.nomi.app;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.Locale;

/**
 * §5.17 设置页（精简）：仅「账户与数据 / 通用 / 关于」三组。
 * 所有播放相关设置（声线、混音、定时、朗读方式等）已迁移到播放页右上角「⋯」的播放设置；
 * 全部工程参数（引擎、模型、API Key、Base URL 等）只在「高级与开发者」里出现。
 */
public final class SettingsActivity extends Activity implements MeTab.Host {

    private TextView valAccount;
    private TextView valSync;
    private TextView valOffline;
    private TextView valBookmarks;
    private TextView valComments;
    private TextView valAdvanced;
    private TextView valLevels;
    private TextView valCache;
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
        refreshRows();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!Ui.ensureTheme(this)) {
            return;
        }
        if (built) {
            refreshRows();
        }
    }

    private View build() {
        LinearLayout root = Ui.col(this);
        root.setBackground(Ui.pageBg(this));
        root.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // ---------------- 顶部栏：返回 36 + 标题
        LinearLayout top = Ui.row(this);
        top.setPadding(dp(16), dp(10), dp(16), dp(8));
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
        TextView title = Ui.tv(this, "设置", 15, Ui.TEXT, true);
        title.setPadding(dp(10), 0, 0, 0);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        // 右侧占位保持标题左对齐节奏
        View spacer = new View(this);
        top.addView(spacer, new LinearLayout.LayoutParams(dp(36), dp(36)));
        root.addView(top, Ui.lpMatchWrap());

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        sv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout page = Ui.col(this);
        page.setPadding(dp(20), dp(2), dp(20), dp(24));
        sv.addView(page, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(sv);

        // ======================================================== 组 1：账户与数据
        page.addView(Ui.sectionTitle(this, "账户与数据"));
        LinearLayout gAccount = Ui.listGroup(this);
        valAccount = rowItem(gAccount, "me", "账号与同步", "登录、资料、云同步与备份恢复", "", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                MeTab.openAccountManage(SettingsActivity.this, SettingsActivity.this);
            }
        });
        Ui.listDivider(this, gAccount, 56);
        valOffline = rowItem(gAccount, "⇩", "离线下载", "云端朗读语音缓存与内置离线语音", "", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showOfflineSheet();
            }
        });
        Ui.listDivider(this, gAccount, 56);
        valCache = rowItem(gAccount, "cache", "缓存管理", "AI 改编与翻译听译文缓存 · 云端语音缓存 · 清理不影响原书与本地音频", "", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showCacheSheet();
            }
        });
        page.addView(gAccount, Ui.lpMatchWrap());

        // ======================================================== 组 2：通用
        page.addView(Ui.sectionTitle(this, "通用"));
        LinearLayout gCommon = Ui.listGroup(this);
        final TextView appearance = rowItem(gCommon, "◐", "外观", "日间 / 夜间 / 新年 / 圣诞", Ui.themeModeLabel(this), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showThemeSheet();
            }
        });
        Ui.listDivider(this, gCommon, 56);
        SharedPreferences ui = getSharedPreferences(Ui.PREFS, MODE_PRIVATE);
        boolean notifyOn = ui.getBoolean(Ui.KEY_NOTIFY, true);
        gCommon.addView(Ui.toggleRow(this, "评论与互动通知", "有人回复或点赞时提醒（本机开关，不联网推送）", notifyOn, new Ui.OnToggle() {
            @Override
            public void onChange(boolean checked) {
                getSharedPreferences(Ui.PREFS, MODE_PRIVATE).edit().putBoolean(Ui.KEY_NOTIFY, checked).apply();
                Ui.toast(SettingsActivity.this, checked ? "已开启评论与互动通知" : "已关闭评论与互动通知");
            }
        }), Ui.lpMatchWrap());
        Ui.listDivider(this, gCommon, 56);
        boolean reduceOn = ui.getBoolean(Ui.KEY_REDUCE_MOTION, false) || Ui.isReducedMotion(this);
        gCommon.addView(Ui.toggleRow(this, "减少动态效果", "关闭过渡与缩放动画，页面直接切换；系统已开启时始终生效", reduceOn, new Ui.OnToggle() {
            @Override
            public void onChange(boolean checked) {
                Ui.setReducedMotion(SettingsActivity.this, checked);
                if (!checked && Ui.isReducedMotion(SettingsActivity.this)) {
                    Ui.toast(SettingsActivity.this, "系统已开启减少动态效果，应用将继续遵循系统设置");
                } else {
                    Ui.toast(SettingsActivity.this, checked ? "已减少动态效果" : "已恢复默认动态效果");
                }
            }
        }), Ui.lpMatchWrap());
        page.addView(gCommon, Ui.lpMatchWrap());

        // ======================================================== 组 3：关于
        page.addView(Ui.sectionTitle(this, "关于"));
        LinearLayout gAbout = Ui.listGroup(this);
        valAdvanced = rowItem(gAbout, "⌘", "高级与开发者", "朗读引擎、系统 TTS 检测、AI 接口（工程参数）", "", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(SettingsActivity.this, AdvancedDeveloperActivity.class));
            }
        });
        Ui.listDivider(this, gAbout, 56);
        rowItem(gAbout, "lullaby", "关于诺眠", "前往官网 / 帮助文档", "v" + BuildInfo.VERSION, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                MeTab.openAbout(SettingsActivity.this);
            }
        });
        page.addView(gAbout, Ui.lpMatchWrap());

        // ---------------- 页底迁移说明
        TextView foot = Ui.tv(this, "播放相关设置已收进播放页。", 11, Ui.TEXT3, false);
        foot.setGravity(Gravity.CENTER);
        foot.setLineSpacing(dp(2), 1.45f);
        foot.setPadding(dp(8), dp(18), dp(8), dp(10));
        page.addView(foot, Ui.lpMatchWrap());

        // appearance 仅用于初始化显示，后续通过 refreshRows 重建本页
        if (appearance != null) {
            appearance.setContentDescription("外观：" + Ui.themeModeLabel(this));
        }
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
        String key = Ui.iconKeyFor(glyph);
        if (key == null) {
            key = "more";
        }
        FrameLayout icBox = new FrameLayout(this);
        icBox.setBackground(Ui.bg(Ui.BRAND_SOFT, 9, this));
        FrameLayout.LayoutParams iclp = new FrameLayout.LayoutParams(dp(15), dp(15));
        iclp.gravity = Gravity.CENTER;
        icBox.addView(Ui.icon(this, key, Ui.BRAND, 15), iclp);
        row.addView(icBox, new LinearLayout.LayoutParams(dp(30), dp(30)));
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
        LinearLayout.LayoutParams chlp = Ui.lpWrap();
        chlp.leftMargin = dp(6);
        row.addView(Ui.icon(this, "chev", Ui.TEXT3, 15), chlp);
        group.addView(row, Ui.lpMatchWrap());
        return vt;
    }

    private String accountLabel() {
        AccountStore.Profile p = AccountStore.current(this);
        if (p == null || !p.loggedIn) {
            return "未登录";
        }
        String n = p.nickname != null && p.nickname.trim().length() > 0 ? p.nickname.trim()
                : (p.email != null && p.email.trim().length() > 0 ? p.email.trim() : "已登录");
        String sl = syncLabel();
        return "未开启".equals(sl) ? ("已登录 · " + n) : (n + " · " + sl);
    }

    private String syncLabel() {
        try {
            SyncClient.Config cfg = SyncClient.config(this);
            if (cfg == null || !SyncClient.configured(this)) {
                return "未开启";
            }
            if ("account".equals(cfg.type)) {
                return "账号云同步";
            }
            if ("webdav".equals(cfg.type)) {
                return "WebDAV";
            }
            return "自定义 HTTP";
        } catch (Throwable t) {
            return "未开启";
        }
    }

    private String engineShortLabel() {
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

    private void refreshRows() {
        if (valAccount != null) {
            valAccount.setText(accountLabel());
        }
        if (valSync != null) {
            valSync.setText(syncLabel());
        }
        if (valOffline != null) {
            valOffline.setText("缓存 " + cachedTtsCount() + " 段");
        }
        if (valBookmarks != null) {
            int n = 0;
            try {
                n = Bookmarks.list(this).size();
            } catch (Throwable ignored) {
            }
            valBookmarks.setText(n + " 条");
        }
        if (valComments != null) {
            int n = 0;
            try {
                n = Community.totalComments(this) + Community.totalCommentReplies(this);
            } catch (Throwable ignored) {
            }
            valComments.setText(n + " 条");
        }
        if (valAdvanced != null) {
            String ai = Prefs.llmKey(this) != null && Prefs.llmKey(this).trim().length() > 0 ? "AI 已配置" : "AI 未配置";
            valAdvanced.setText(engineShortLabel() + " · " + ai);
        }
        if (valLevels != null) {
            valLevels.setText(VolumeGuard.compactLevels(this));
        }
        if (valCache != null) {
            valCache.setText("译文 " + CacheManager.sizeLabel(CacheManager.aiBytes(this))
                    + " · 共 " + CacheManager.sizeLabel(CacheManager.totalBytes(this)));
        }
    }

    /** v1.2 缓存管理：AI 改编缓存 / 云端语音缓存统计、定期清理天数、容量上限、立即清理。 */
    private void showCacheSheet() {
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(this);
        box.addView(Ui.tv(this, "缓存管理", 16, Ui.TEXT, true));
        TextView sum = Ui.tv(this, CacheManager.summary(this), 12.5f, Ui.TEXT2, false);
        sum.setLineSpacing(dp(3), 1.4f);
        sum.setPadding(0, dp(8), 0, dp(4));
        box.addView(sum);
        TextView privacy = Ui.tv(this, "除通读外的 AI 整理朗读文本属于隐私内容，仅保存在本机缓存中，不会写回原书；任何模式界面都只显示当前正在朗读的那一句。清理缓存只删除 AI 整理结果与云端语音文件，不影响书籍、角色、书签与进度。", 11, Ui.TEXT3, false);
        privacy.setLineSpacing(dp(2), 1.4f);
        privacy.setPadding(0, 0, 0, dp(10));
        box.addView(privacy);

        box.addView(Ui.tv(this, "定期清理（自动清理早于所选天数的缓存）", 12, Ui.TEXT, true));
        int curDays = Prefs.cacheAutoCleanDays(this);
        int[] dayOpts = {0, 3, 7, 14, 30};
        String[] dayLabels = {"关闭定期清理", "保留 3 天", "保留 7 天（默认）", "保留 14 天", "保留 30 天"};
        for (int i = 0; i < dayOpts.length; i++) {
            final int d = dayOpts[i];
            TextView opt = Ui.optionRow(this, dayLabels[i], curDays == d, false);
            opt.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Prefs.setCacheAutoCleanDays(SettingsActivity.this, d);
                    try {
                        if (holder[0] != null) {
                            holder[0].dismiss();
                        }
                    } catch (Throwable ignored) {
                    }
                    refreshRows();
                    Ui.toast(SettingsActivity.this, d <= 0 ? "已关闭定期清理" : "将自动清理超过 " + d + " 天的缓存");
                    showCacheSheet();
                }
            });
            box.addView(opt);
        }

        box.addView(Ui.tv(this, "单书 AI 缓存容量上限", 12, Ui.TEXT, true));
        int curMb = Prefs.cacheMaxMb(this);
        int[] mbOpts = {0, 60, 120, 300};
        String[] mbLabels = {"不限制", "60 MB", "120 MB（默认）", "300 MB"};
        for (int i = 0; i < mbOpts.length; i++) {
            final int mb = mbOpts[i];
            TextView opt = Ui.optionRow(this, mbLabels[i], curMb == mb, false);
            opt.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Prefs.setCacheMaxMb(SettingsActivity.this, mb);
                    try {
                        if (holder[0] != null) {
                            holder[0].dismiss();
                        }
                    } catch (Throwable ignored) {
                    }
                    refreshRows();
                    Ui.toast(SettingsActivity.this, mb <= 0 ? "已取消单书缓存上限" : "单书 AI 缓存上限设为 " + mb + " MB");
                    showCacheSheet();
                }
            });
            box.addView(opt);
        }

        TextView cleanOld = Ui.ghostBtn(this, "立即清理过期缓存", 44);
        cleanOld.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int d = Prefs.cacheAutoCleanDays(SettingsActivity.this);
                if (d <= 0) {
                    d = 7;
                }
                long freed = CacheManager.cleanOlderThan(SettingsActivity.this, d);
                refreshRows();
                Ui.toast(SettingsActivity.this, "已清理超过 " + d + " 天的缓存，释放 " + CacheManager.sizeLabel(freed));
                try {
                    if (holder[0] != null) {
                        holder[0].dismiss();
                    }
                } catch (Throwable ignored) {
                }
                showCacheSheet();
            }
        });
        LinearLayout.LayoutParams clp = Ui.lpMatchWrap();
        clp.topMargin = dp(10);
        box.addView(cleanOld, clp);

        TextView clear = Ui.dangerBtn(this, "清空全部缓存");
        clear.setTextSize(14);
        clear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                long freed = CacheManager.clearAll(SettingsActivity.this);
                refreshRows();
                Ui.toast(SettingsActivity.this, "已清空缓存，释放 " + CacheManager.sizeLabel(freed));
                try {
                    if (holder[0] != null) {
                        holder[0].dismiss();
                    }
                } catch (Throwable ignored) {
                }
                showCacheSheet();
            }
        });
        LinearLayout.LayoutParams xlp = Ui.lpMatchWrap();
        xlp.topMargin = dp(8);
        box.addView(clear, xlp);

        TextView close = Ui.ghostBtn(this, "关闭", 44);
        LinearLayout.LayoutParams zlp = Ui.lpMatchWrap();
        zlp.topMargin = dp(8);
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
        box.addView(close, zlp);
        holder[0] = Ui.bottomSheet(this, "缓存管理", box);
    }

    private void showLevelsSheet() {
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(this);
        box.addView(Ui.tv(this, Prefs.balanceVolume(this) ? "平衡音量已开启 · 正在检测" : "平衡音量未开启", 15, Ui.TEXT, true));
        TextView note = Ui.tv(this, VolumeGuard.detailText(this), 12.5f, Ui.TEXT2, false);
        note.setLineSpacing(dp(3), 1.45f);
        note.setPadding(0, dp(8), 0, dp(12));
        box.addView(note);
        TextView refresh = Ui.ghostBtn(this, "重新检测", 44);
        refresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    if (holder[0] != null) {
                        holder[0].dismiss();
                    }
                } catch (Throwable ignored) {
                }
                refreshRows();
                showLevelsSheet();
            }
        });
        box.addView(refresh);
        TextView close = Ui.ghostBtn(this, "关闭", 44);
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
        holder[0] = Ui.bottomSheet(this, "当前音频音量", box);
    }

    // ================================================================ sheets

    private void showThemeSheet() {
        final Dialog[] holder = new Dialog[1];
        final String cur = Ui.themeMode();
        LinearLayout box = Ui.col(this);
        final String[] labels = {
                "跟随系统",
                "暖纸日间",
                "深夜枕书",
                "中国新年 · 岁朝朱金",
                "圣诞冬夜 · 松杉壁炉"
        };
        final String[] modes = {
                Ui.THEME_SYSTEM,
                Ui.THEME_LIGHT,
                Ui.THEME_DARK,
                Ui.THEME_CNY,
                Ui.THEME_XMAS
        };
        final int[] swBg = {0xFF595D6F, 0xFFF7F4EC, 0xFF0B0D16, 0xFF2A1216, 0xFF142620};
        final int[] swAccent = {0xFF8A8EFF, 0xFF4E52E6, 0xFFE6B86E, 0xFFE54D42, 0xFFD94A52};
        for (int i = 0; i < labels.length; i++) {
            final String m = modes[i];
            boolean selected = m.equals(cur);
            LinearLayout row = Ui.row(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(selected ? Ui.bgStroke(Ui.BRAND_SOFT, 14, Ui.BRAND, 1.2f, this) : Ui.bg(Ui.CARD, 14, this));
            row.setPadding(dp(12), dp(12), dp(14), dp(12));
            LinearLayout.LayoutParams rlp = Ui.lpMatchWrap();
            rlp.bottomMargin = dp(8);
            row.setLayoutParams(rlp);
            // 双色主题预览圆点（底色 + 强调色环）
            View dot = new View(this);
            dot.setBackground(Ui.bgStroke(swBg[i], 999, swAccent[i], 2.5f, this));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(20), dp(20));
            dlp.rightMargin = dp(10);
            row.addView(dot, dlp);
            TextView tv = Ui.tv(this, labels[i], 14, selected ? Ui.BRAND : Ui.TEXT, selected);
            row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (selected) {
                row.addView(Ui.icon(this, "check", Ui.BRAND, 16));
            }
            row.setClickable(true);
            row.setFocusable(true);
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    try {
                        if (holder[0] != null) {
                            holder[0].dismiss();
                        }
                    } catch (Throwable ignored) {
                    }
                    Ui.setThemeMode(SettingsActivity.this, m);
                    Ui.syncBars(SettingsActivity.this);
                    recreate();
                }
            });
            box.addView(row);
        }
        TextView note = Ui.tv(this, "外观会同时作用于全部页面、播放控制与底部玻璃 Tab。", 11, Ui.TEXT3, false);
        note.setPadding(dp(2), dp(4), dp(2), 0);
        box.addView(note);
        holder[0] = Ui.bottomSheet(this, "外观", box);
    }

    private File ttsCacheDir() {
        return new File(getCacheDir(), "tts");
    }

    private int cachedTtsCount() {
        File[] fs = ttsCacheDir().listFiles();
        if (fs == null) {
            return 0;
        }
        int n = 0;
        for (File f : fs) {
            if (f != null && f.isFile() && f.getName().endsWith(".audio") && f.length() > 0) {
                n++;
            }
        }
        return n;
    }

    private long cachedTtsBytes() {
        File[] fs = ttsCacheDir().listFiles();
        if (fs == null) {
            return 0L;
        }
        long n = 0L;
        for (File f : fs) {
            if (f != null && f.isFile() && f.getName().endsWith(".audio")) {
                n += f.length();
            }
        }
        return n;
    }

    private void clearTtsCache() {
        File[] fs = ttsCacheDir().listFiles();
        if (fs == null) {
            return;
        }
        for (File f : fs) {
            if (f != null && f.isFile()) {
                try {
                    f.delete();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static String formatBytes(long b) {
        if (b < 1024L) {
            return b + " B";
        }
        if (b < 1024L * 1024L) {
            return String.format(Locale.US, "%.1f KB", b / 1024.0);
        }
        return String.format(Locale.US, "%.1f MB", b / (1024.0 * 1024.0));
    }

    private void showOfflineSheet() {
        final Dialog[] holder = new Dialog[1];
        final int n = cachedTtsCount();
        final long bytes = cachedTtsBytes();
        LinearLayout box = Ui.col(this);
        box.addView(Ui.tv(this, "云端朗读缓存 " + n + " 段 · " + formatBytes(bytes), 15, Ui.TEXT, true));
        TextView note = Ui.tv(this, "内置离线语音与系统朗读本身无需下载；使用自定义云端引擎时，已合成的段落会缓存成语音文件，断网后仍可重播。清空缓存不影响书籍、书签与进度。", 12.5f, Ui.TEXT2, false);
        note.setLineSpacing(dp(3), 1.45f);
        note.setPadding(0, dp(8), 0, dp(12));
        box.addView(note);
        TextView clear = Ui.dangerBtn(this, n > 0 ? "清空语音缓存" : "没有可清理的缓存");
        clear.setEnabled(n > 0);
        if (n <= 0) {
            clear.setAlpha(0.5f);
        }
        clear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                clearTtsCache();
                try {
                    if (holder[0] != null) {
                        holder[0].dismiss();
                    }
                } catch (Throwable ignored) {
                }
                Ui.toast(SettingsActivity.this, "已清空云端朗读语音缓存");
                refreshRows();
            }
        });
        box.addView(clear);
        TextView close = Ui.ghostBtn(this, "关闭", 44);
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
        LinearLayout.LayoutParams clp = Ui.lpMatchWrap();
        clp.topMargin = dp(10);
        box.addView(close, clp);
        holder[0] = Ui.bottomSheet(this, "离线下载", box);
    }

    private void showCommentsSheet() {
        final Dialog[] holder = new Dialog[1];
        int c = 0;
        int r = 0;
        try {
            c = Community.totalComments(this);
            r = Community.totalCommentReplies(this);
        } catch (Throwable ignored) {
        }
        LinearLayout box = Ui.col(this);
        box.addView(Ui.tv(this, "共 " + (c + r) + " 条评论与回复", 15, Ui.TEXT, true));
        TextView note = Ui.tv(this, "评论、回复与点赞保存在本机；在资源详情页写下的内容都会计入这里。", 12.5f, Ui.TEXT2, false);
        note.setLineSpacing(dp(3), 1.45f);
        note.setPadding(0, dp(8), 0, dp(12));
        box.addView(note);
        TextView cancel = Ui.optionRow(this, "关闭", false, false);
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
        box.addView(cancel);
        holder[0] = Ui.bottomSheet(this, "评论与回复", box);
    }

    // ================================================================ MeTab.Host

    @Override
    public void openSettings() {
        // 已经在设置页：返回上一级即可
        finish();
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
        Intent i = new Intent(this, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        i.putExtra("tab", "listen");
        startActivity(i);
        finish();
    }

    @Override
    public void refreshMe() {
        Ui.init(this);
        refreshRows();
    }
}
