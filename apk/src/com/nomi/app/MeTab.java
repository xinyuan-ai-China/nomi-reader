package com.nomi.app;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * "我的" tab: server-backed account (login / register / profile / account management via a
 * user-configured 诺眠 account service), memory bookmarks, browsing history, sync & backup
 * (account cloud sync / WebDAV / custom HTTP) plus local backup files, settings, share, about.
 * Reading and playback never require an account; local data stays on the device unless the user
 * enables sync.
 */
public final class MeTab {

    /** Contact mailbox for feedback / sponsorship; also shown in the About sheet. */
    private static final String CONTACT_EMAIL = "xqinquan@126.com";
    private static final String PROJECT_URL = "https://github.com/xinyuan-ai-China/nomi-reader";
    /** Kept in sync with AccountStore's client-side validation for instant toasts without network. */
    private static final Pattern EMAIL_PATTERN = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final Pattern CODE_PATTERN = Pattern.compile("^\\d{6}$");

    public interface Host {
        void openSettings();

        void openReader(String bookId, int chapter, int seg);

        void startListening(String bookId, int chapter, int seg);

        void refreshMe();
    }

    private MeTab() {
    }

    public static View create(final Activity a, final Host host) {
        ScrollView sv = new ScrollView(a);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        sv.setBackground(Ui.pageBg(a));
        LinearLayout root = Ui.col(a);
        root.setPadding(Ui.dp(a, 20), Ui.dp(a, 14), Ui.dp(a, 20), Ui.dp(a, 30));

        final AccountStore.Profile p = AccountStore.current(a);
        final String name = p.loggedIn ? displayName(p) : "未登录";

        // ---------------- 1. 名片区：头像 60 + 昵称 19/700 + PRO 黑金小标签 + ID / 连续聆听
        LinearLayout profile = Ui.row(a);
        profile.setPadding(0, Ui.dp(a, 2), 0, Ui.dp(a, 6));
        profile.setClickable(true);
        profile.setFocusable(true);
        profile.setContentDescription(p.loggedIn ? "账号管理" : "登录或注册");
        profile.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (p.loggedIn) {
                    showAccountManage(a, host, p);
                } else {
                    openAuthUi(a, host);
                }
            }
        });
        profile.addView(UiKit.avatar(a, p.loggedIn ? name : "诺眠", 60));
        LinearLayout pcol = Ui.col(a);
        LinearLayout.LayoutParams pclp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        pclp.leftMargin = Ui.dp(a, 14);
        pcol.setLayoutParams(pclp);
        LinearLayout nameRow = Ui.row(a);
        nameRow.addView(Ui.tv(a, name, 19, Ui.TEXT, true));
        TextView proTag = new TextView(a);
        proTag.setText("PRO");
        proTag.setTextSize(9.5f);
        proTag.setTypeface(Ui.SANS_BOLD);
        proTag.setTextColor(0xFFE8C89B);
        proTag.setGravity(Gravity.CENTER);
        proTag.setPadding(Ui.dp(a, 6), Ui.dp(a, 2), Ui.dp(a, 6), Ui.dp(a, 2));
        proTag.setBackground(Ui.goldCard(a, 5));
        LinearLayout.LayoutParams ptlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ptlp.leftMargin = Ui.dp(a, 8);
        nameRow.addView(proTag, ptlp);
        pcol.addView(nameRow);

        String uid = p.uid == null || p.uid.length() == 0 ? "NOMI" : p.uid;
        String subline = p.loggedIn
                ? "ID " + uid + " · 已连续聆听 " + listenStreakDays(a) + " 天"
                : "本机体验 · 登录后可同步书签与进度";
        TextView subTv = Ui.tv(a, subline, 11, Ui.TEXT3, false);
        subTv.setPadding(0, Ui.dp(a, 4), 0, 0);
        pcol.addView(subTv);
        TextView act = Ui.tv(a, p.loggedIn ? "账号与同步" : "登录 / 注册", 12, Ui.BRAND, true);
        act.setPadding(0, Ui.dp(a, 6), 0, 0);
        pcol.addView(act);
        profile.addView(pcol);
        root.addView(profile, Ui.lpMatchWrap());

        // ---------------- 2. 三项数据（等宽 19px）：本月聆听时长 / 聆听次数 / 在读书籍
        LinearLayout stats = Ui.cardBox(a, 14, 10, 14);
        LinearLayout statsRow = Ui.row(a);
        long mins = Prefs.listenMsThisMonth(a) / 60000L;
        String durVal = mins <= 0 ? "0 分钟" : (mins < 600 ? mins + " 分钟" : (mins / 60) + " 小时");
        addStatCol(a, statsRow, durVal, "本月聆听时长");
        statsRow.addView(statDivider(a));
        addStatCol(a, statsRow, String.valueOf(countListenThisMonth(a)), "聆听次数");
        statsRow.addView(statDivider(a));
        addStatCol(a, statsRow, String.valueOf(Library.list(a).size()), "在读书籍");
        stats.addView(statsRow, Ui.lpMatchWrap());
        LinearLayout.LayoutParams stLp = Ui.lpMatchWrap();
        stLp.topMargin = Ui.dp(a, 14);
        root.addView(stats, stLp);

        // ---------------- 3. 黑金会员卡
        final long until = p.loggedIn ? p.proUntil : 0L;
        final boolean pro = p.loggedIn && p.proActive && until > System.currentTimeMillis();
        LinearLayout gold = Ui.col(a);
        gold.setBackground(Ui.goldCard(a, 18));
        gold.setElevation(Ui.dp(a, 4));
        gold.setPadding(Ui.dp(a, 16), Ui.dp(a, 16), Ui.dp(a, 16), Ui.dp(a, 16));
        LinearLayout gTop = Ui.row(a);
        TextView gLabel = Ui.tv(a, "NOMI PRO", 11, 0xFFE8C89B, true);
        gLabel.setLetterSpacing(0.12f);
        gTop.addView(gLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView gLeft = Ui.tv(a, pro ? ("PRO 剩余 " + remainingDays(until) + " 天") : "免费版照常好用 · 可自愿赞助", 11, 0xFFD9B274, false);
        gTop.addView(gLeft);
        gold.addView(gTop, Ui.lpMatchWrap());

        TextView gTitle = Ui.tv(a, "NOMI PRO · 一份自愿的小小赞助", 18, 0xFFFDF8EF, true);
        gTitle.setPadding(0, Ui.dp(a, 10), 0, 0);
        gold.addView(gTitle);
        TextView gDesc = Ui.tv(a, "不开 PRO，阅读、听书、书签、导入与离线语音照常使用。PRO 只是把云端同步、三方云盘、专属 TTS 与 AI 音乐这些有服务器成本的小功能，留给愿意搭把手的人：¥6.6 / 月 或 ¥60 / 年。", 11, 0xFFBFC3CE, false);
        gDesc.setPadding(0, Ui.dp(a, 4), 0, 0);
        gold.addView(gDesc);

        LinearLayout benefits = Ui.row(a);
        benefits.setPadding(0, Ui.dp(a, 14), 0, Ui.dp(a, 14));
        String[] bGlyph = {"heart", "cloud-nas", "sync", "music"};
        String[] bLabel = {"感谢资助", "云端同步", "三方云盘", "专属 TTS"};
        for (int i = 0; i < 4; i++) {
            LinearLayout b = Ui.col(a);
            b.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) {
                blp.leftMargin = Ui.dp(a, 4);
            }
            b.setLayoutParams(blp);
            FrameLayout icBox = new FrameLayout(a);
            icBox.setBackground(Ui.bg(0x22F3DFBE, 10, a));
            FrameLayout.LayoutParams iclp = new FrameLayout.LayoutParams(Ui.dp(a, 17), Ui.dp(a, 17));
            iclp.gravity = Gravity.CENTER;
            icBox.addView(Ui.icon(a, bGlyph[i], 0xFFF3DFBE, 17), iclp);
            b.addView(icBox, new LinearLayout.LayoutParams(Ui.dp(a, 34), Ui.dp(a, 34)));
            TextView lt = Ui.tv(a, bLabel[i], 10, 0xFFC9CDD8, false);
            lt.setGravity(Gravity.CENTER);
            lt.setPadding(0, Ui.dp(a, 4), 0, 0);
            b.addView(lt);
            benefits.addView(b);
        }
        gold.addView(benefits, Ui.lpMatchWrap());

        TextView cta = new TextView(a);
        cta.setText(pro ? "NOMI PRO 生效中 · 查看或续期" : "了解 NOMI PRO · 自愿赞助");
        cta.setTextSize(13.5f);
        cta.setTypeface(Ui.SANS_BOLD);
        cta.setTextColor(0xFF2A1E0C);
        cta.setGravity(Gravity.CENTER);
        cta.setSingleLine(true);
        cta.setBackground(Ui.goldBtn(a, 999));
        cta.setClickable(true);
        cta.setFocusable(true);
        cta.setContentDescription("了解 NOMI PRO：自愿赞助，60 元每年或 6.6 元每月");
        cta.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showProSheet(a, host);
            }
        });
        gold.addView(cta, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, 40)));

        TextView gNote = Ui.tv(a, "先说明：不开 PRO 也能正常使用绝大部分功能 · 到期自动回到免费版，不扣费", 9.5f, 0xA6C9CDD8, false);
        gNote.setGravity(Gravity.CENTER);
        gNote.setPadding(0, Ui.dp(a, 8), 0, 0);
        gold.addView(gNote, Ui.lpMatchWrap());

        LinearLayout.LayoutParams gLp = Ui.lpMatchWrap();
        gLp.topMargin = Ui.dp(a, 14);
        root.addView(gold, gLp);

        // ---------------- 4. 分组列表（我的）
        LinearLayout.LayoutParams secLp = Ui.lpMatchWrap();
        secLp.topMargin = Ui.dp(a, 8);
        TextView secTitle = Ui.sectionTitle(a, "我的");
        root.addView(secTitle);
        LinearLayout group = Ui.listGroup(a);
        final int nCol = Community.collections(a).size();
        final int nBm = Bookmarks.list(a).size();
        final int nHis = History.list(a).size();
        final int nFav = favoritesCount(a);

        group.addView(Ui.listRow(a, "❖", "我的集锦", "收藏的句子、章节与混音配方", nCol + " 段", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                a.startActivity(new Intent(a, CollectionsActivity.class));
            }
        }), Ui.lpMatchWrap());
        Ui.listDivider(a, group, 56);
        group.addView(Ui.listRow(a, "❑", "记忆书签", "定位收听、打开阅读或删除", nBm + " 条", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showBookmarks(a, host);
            }
        }), Ui.lpMatchWrap());
        Ui.listDivider(a, group, 56);
        group.addView(Ui.listRow(a, "◷", "聆听记录", "阅读与听书足迹", nHis + " 条", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showHistory(a, host);
            }
        }), Ui.lpMatchWrap());
        Ui.listDivider(a, group, 56);
        group.addView(Ui.listRow(a, "★", "我的收藏", "收藏的资源详情", nFav + " 个", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showFavorites(a);
            }
        }), Ui.lpMatchWrap());
        Ui.listDivider(a, group, 56);
        group.addView(Ui.listRow(a, "⚙", "设置", "外观 · 账号 · 存储", "外观 · 存储", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (host != null) {
                    host.openSettings();
                } else {
                    a.startActivity(new Intent(a, SettingsActivity.class));
                }
            }
        }), Ui.lpMatchWrap());
        root.addView(group, Ui.lpMatchWrap());

        // ---------------- 5. 分享诺眠 / 关于诺眠
        LinearLayout links = Ui.row(a);
        links.setPadding(0, Ui.dp(a, 12), 0, 0);
        links.setGravity(Gravity.CENTER);
        TextView share = Ui.textBtn(a, "分享诺眠", Ui.BRAND);
        share.setContentDescription("分享诺眠");
        share.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                shareApp(a);
            }
        });
        links.addView(share);
        TextView about = Ui.textBtn(a, "关于诺眠 · v" + BuildInfo.VERSION, Ui.TEXT3);
        about.setContentDescription("关于诺眠");
        about.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showAbout(a);
            }
        });
        links.addView(about);
        root.addView(links, Ui.lpMatchWrap());

        TextView foot = Ui.tv(a, "本地优先 · 书籍、进度与书签默认保存在本机", 10.5f, Ui.TEXT3, false);
        foot.setGravity(Gravity.CENTER);
        foot.setPadding(0, Ui.dp(a, 6), 0, 0);
        root.addView(foot, Ui.lpMatchWrap());

        sv.addView(root, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return sv;
    }

    // ================================================================== v2 个人主页 helpers / public wrappers

    private static final String UI_PREFS = "nomi_ui";
    private static final long DAY_MS = 24L * 60L * 60L * 1000L;

    private static void addStatCol(Activity a, LinearLayout parent, String value, String label) {
        LinearLayout box = Ui.col(a);
        box.setGravity(Gravity.CENTER);
        box.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView v = Ui.tnum(a, value, 19, Ui.TEXT, true);
        v.setGravity(Gravity.CENTER);
        box.addView(v, Ui.lpMatchWrap());
        TextView l = Ui.tv(a, label, 10.5f, Ui.TEXT3, false);
        l.setGravity(Gravity.CENTER);
        l.setPadding(0, Ui.dp(a, 4), 0, 0);
        box.addView(l, Ui.lpMatchWrap());
        parent.addView(box);
    }

    private static View statDivider(Activity a) {
        View v = new View(a);
        v.setBackgroundColor(Ui.LINE);
        v.setLayoutParams(new LinearLayout.LayoutParams(Math.max(1, Ui.dp(a, 1)), Ui.dp(a, 30)));
        return v;
    }

    /** True when the signed-in account has server-confirmed, unexpired NOMI PRO. */
    public static boolean isProActive(Context c) {
        if (c == null) {
            return false;
        }
        AccountStore.Profile p = AccountStore.current(c);
        return p.loggedIn && p.proActive && p.proUntil > System.currentTimeMillis();
    }

    /** Re-renders the "我的" tab after PRO state changed. */
    private static void afterProChanged(final Activity a, final MeTab.Host host) {
        if (host != null) {
            host.refreshMe();
            return;
        }
        try {
            a.recreate();
        } catch (Throwable ignored) {
        }
    }

    private static int remainingDays(long until) {
        long ms = until - System.currentTimeMillis();
        if (ms <= 0L) {
            return 0;
        }
        return Math.max(1, (int) Math.ceil(ms / (double) DAY_MS));
    }

    private static String formatDate(long ms) {
        try {
            return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(ms));
        } catch (Throwable t) {
            return "";
        }
    }

    private static void showProSheet(final Activity a, final MeTab.Host host) {
        if (a == null || a.isFinishing()) {
            return;
        }
        final Dialog[] holder = new Dialog[1];
        final AccountStore.Profile p = AccountStore.current(a);
        final boolean pro = p.loggedIn && p.proActive && p.proUntil > System.currentTimeMillis();

        // 可滚动内容容器 + 系统导航栏安全区
        ScrollView sv = new ScrollView(a);
        sv.setFillViewport(false);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout box = Ui.col(a);
        int navH = 0;
        try {
            int resId = a.getResources().getIdentifier("navigation_bar_height", "dimen", "android");
            if (resId > 0) {
                navH = a.getResources().getDimensionPixelSize(resId);
            }
        } catch (Throwable ignored) {
        }
        int safeBottom = Math.max(navH, Ui.dp(a, 20)) + Ui.dp(a, 22);
        box.setPadding(Ui.dp(a, 2), Ui.dp(a, 2), Ui.dp(a, 2), safeBottom);
        sv.addView(box, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ---- 唯一标题：金色 crown + 清晰单行标题
        LinearLayout head = Ui.row(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Ui.icon(a, "crown", Ui.GOLD, 20));
        TextView title = Ui.serif(a, pro ? ("NOMI PRO 生效中 · 剩余 " + remainingDays(p.proUntil) + " 天") : "NOMI PRO · 一份自愿的小小赞助", 18, Ui.TEXT, true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = Ui.dp(a, 8);
        head.addView(title, tlp);
        box.addView(head, Ui.lpMatchWrap());

        // ---- 真诚克制的说明（最多两行）
        String subText = pro
                ? "到期时间：" + formatDate(p.proUntil) + (p.proSource.length() > 0 ? " · " + p.proSource : "") + "，到期后自动回到免费版。"
                : "不开 PRO，阅读、听书、书签、导入与离线语音照常使用；PRO 只是给有持续成本的小功能续杯咖啡。";
        TextView exp = Ui.tv(a, subText, 12, Ui.TEXT2, false);
        exp.setLineSpacing(Ui.dp(a, 2), 1.4f);
        LinearLayout.LayoutParams elp = Ui.lpMatchWrap();
        elp.topMargin = Ui.dp(a, 8);
        elp.bottomMargin = Ui.dp(a, 12);
        box.addView(exp, elp);

        // ---- 紧凑黑金权益卡：4 项权益（2×2），金色双色图标 + 短标签
        LinearLayout benefitCard = Ui.col(a);
        benefitCard.setBackground(Ui.goldCard(a, 16));
        benefitCard.setElevation(Ui.dp(a, 3));
        benefitCard.setPadding(Ui.dp(a, 12), Ui.dp(a, 10), Ui.dp(a, 12), Ui.dp(a, 10));
        String[] bIcons = {"sync", "cloud-nas", "voice", "music"};
        String[] bTitles = {"账号云同步", "第三方云盘", "专属 TTS 声线", "AI 音乐"};
        String[] bSubs = {"进度 · 书签 · 历史", "WebDAV / HTTP", "云深 · 景行 · 清风 · 墨言", "创作 · 哄睡音乐"};
        for (int r = 0; r < 2; r++) {
            LinearLayout row = Ui.row(a);
            row.setGravity(Gravity.CENTER_VERTICAL);
            if (r > 0) {
                LinearLayout.LayoutParams rlp = Ui.lpMatchWrap();
                rlp.topMargin = Ui.dp(a, 10);
                row.setLayoutParams(rlp);
            }
            for (int c = 0; c < 2; c++) {
                int idx = r * 2 + c;
                LinearLayout item = Ui.row(a);
                item.setGravity(Gravity.CENTER_VERTICAL);
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (c > 0) {
                    ilp.leftMargin = Ui.dp(a, 10);
                }
                item.setLayoutParams(ilp);
                FrameLayout icBox = new FrameLayout(a);
                icBox.setBackground(Ui.bg(0x26F3DFBE, 10, a));
                FrameLayout.LayoutParams iclp = new FrameLayout.LayoutParams(Ui.dp(a, 15), Ui.dp(a, 15));
                iclp.gravity = Gravity.CENTER;
                icBox.addView(Ui.icon(a, bIcons[idx], 0xFFF3DFBE, 15), iclp);
                item.addView(icBox, new LinearLayout.LayoutParams(Ui.dp(a, 30), Ui.dp(a, 30)));
                LinearLayout col = Ui.col(a);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                clp.leftMargin = Ui.dp(a, 7);
                col.setLayoutParams(clp);
                col.addView(Ui.tv(a, bTitles[idx], 12, 0xFFFDF8EF, true));
                TextView bs = Ui.tv(a, bSubs[idx], 9.5f, 0xFFC9CDD8, false);
                bs.setSingleLine(true);
                bs.setEllipsize(TextUtils.TruncateAt.END);
                bs.setPadding(0, Ui.dp(a, 1), 0, 0);
                col.addView(bs);
                item.addView(col);
                row.addView(item);
            }
            benefitCard.addView(row, Ui.lpMatchWrap());
        }
        LinearLayout.LayoutParams bclp = Ui.lpMatchWrap();
        bclp.bottomMargin = Ui.dp(a, 12);
        box.addView(benefitCard, bclp);

        if (!p.loggedIn) {
            TextView loginTip = Ui.tv(a, "登录后即可赞助或兑换会员", 11.5f, Ui.ACCENT, true);
            loginTip.setPadding(0, 0, 0, Ui.dp(a, 8));
            box.addView(loginTip, Ui.lpMatchWrap());
        }

        // ---- 主推：¥60 / 年 琥珀金渐变主按钮（深棕字）
        TextView yearly = new TextView(a);
        yearly.setText("¥60 / 年（推荐 · 约 ¥5/月）");
        yearly.setTextSize(14.5f);
        yearly.setTypeface(Ui.SANS_BOLD);
        yearly.setTextColor(0xFF3B2608);
        yearly.setGravity(Gravity.CENTER);
        GradientDrawable yBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{Ui.GOLD, Ui.GOLD_BRIGHT});
        yBg.setCornerRadius(Ui.dp(a, 14));
        yearly.setBackground(yBg);
        yearly.setElevation(Ui.dp(a, 4));
        yearly.setClickable(true);
        yearly.setFocusable(true);
        yearly.setContentDescription("¥60 / 年，推荐，约 ¥5 / 月");
        yearly.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startProPurchase(a, host, "year", holder[0]);
            }
        });
        box.addView(yearly, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, 46)));

        // ---- 次级按钮：¥6.6 / 月
        TextView monthly = new TextView(a);
        monthly.setText("¥6.6 / 月");
        monthly.setTextSize(14f);
        monthly.setTypeface(Ui.SANS_MEDIUM);
        monthly.setTextColor(Ui.TEXT);
        monthly.setGravity(Gravity.CENTER);
        monthly.setBackground(Ui.bgStroke(Ui.CARD, 14, Ui.LINE, 0.8f, a));
        monthly.setElevation(Ui.dp(a, 1));
        monthly.setClickable(true);
        monthly.setFocusable(true);
        monthly.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startProPurchase(a, host, "month", holder[0]);
            }
        });
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, 44));
        mlp.topMargin = Ui.dp(a, 8);
        box.addView(monthly, mlp);

        // ---- 次级按钮：我有会员兑换码
        TextView redeem = new TextView(a);
        redeem.setText("我有会员兑换码");
        redeem.setTextSize(14f);
        redeem.setTypeface(Ui.SANS_MEDIUM);
        redeem.setTextColor(Ui.TEXT);
        redeem.setGravity(Gravity.CENTER);
        redeem.setBackground(Ui.bgStroke(Ui.CARD, 14, Ui.LINE, 0.8f, a));
        redeem.setElevation(Ui.dp(a, 1));
        redeem.setClickable(true);
        redeem.setFocusable(true);
        redeem.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissQuietly(holder[0]);
                showRedeemDialog(a, host);
            }
        });
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, 44));
        rlp.topMargin = Ui.dp(a, 8);
        box.addView(redeem, rlp);

        TextView note = Ui.tv(a, "在线开通暂未开放，已有会员兑换码仍可使用；不赞助同样能继续免费使用。", 10.5f, Ui.TEXT3, false);
        note.setLineSpacing(Ui.dp(a, 2), 1.4f);
        note.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams nlp = Ui.lpMatchWrap();
        nlp.topMargin = Ui.dp(a, 10);
        box.addView(note, nlp);

        // ---- 底部：极简无框文字按钮「先不赞助，继续用免费功能」
        TextView cancel = new TextView(a);
        cancel.setText("先不赞助，继续用免费功能");
        cancel.setTextSize(12.5f);
        cancel.setTypeface(Ui.SANS_MEDIUM);
        cancel.setTextColor(Ui.TEXT2);
        cancel.setGravity(Gravity.CENTER);
        cancel.setBackgroundColor(0x00000000);
        cancel.setClickable(true);
        cancel.setFocusable(true);
        cancel.setContentDescription("先不赞助，继续用免费功能");
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissQuietly(holder[0]);
            }
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, 42));
        clp.topMargin = Ui.dp(a, 6);
        box.addView(cancel, clp);

        holder[0] = Ui.bottomSheet(a, null, sv);
    }

    /** Starts a WeChat Pay order, opens the system browser and polls the server until PRO is active. */
    private static void startProPurchase(final Activity a, final MeTab.Host host, final String plan, final Dialog sheet) {
        if (!AccountStore.isLoggedIn(a)) {
            dismissQuietly(sheet);
            openAuthUi(a, host);
            return;
        }
        dismissQuietly(sheet);
        final Context app = a.getApplicationContext();
        final Dialog[] waiting = new Dialog[1];
        LinearLayout box = Ui.col(a);
        final TextView msg = Ui.tv(a, "正在创建订单…", 13, Ui.TEXT_SOFT, false);
        box.addView(msg, Ui.lpMatchWrap());
        TextView tip = Ui.tv(a, "接下来会打开微信支付页面；支付完成后回到诺眠即可，权益会自动到账。", 11.5f, Ui.TEXT3, false);
        tip.setPadding(0, Ui.dp(a, 8), 0, 0);
        box.addView(tip, Ui.lpMatchWrap());
        holderSet(waiting, Ui.bottomSheet(a, "NOMI PRO · 微信支付", box));
        runBg(a, new BgTask<AccountStore.Order>() {
            @Override
            public AccountStore.Order run() throws Exception {
                return AccountStore.createOrder(app, plan);
            }
        }, new UiDone<AccountStore.Order>() {
            @Override
            public void run(AccountStore.Order order, Throwable err) {
                if (err != null) {
                    dismissQuietly(waiting[0]);
                    if (err instanceof AccountStore.ApiException && "pay_not_configured".equals(((AccountStore.ApiException) err).code)) {
                        Ui.toast(a, "在线开通暂未开放：微信支付商户还在办理中；已有兑换码仍可使用");
                        return;
                    }
                    toastErr(a, err);
                    return;
                }
                if (order == null || order.orderId == null || order.orderId.length() == 0) {
                    dismissQuietly(waiting[0]);
                    Ui.toast(a, "创建订单失败，请稍后重试");
                    return;
                }
                final String orderId = order.orderId;
                if (order.mock) {
                    msg.setText("正在模拟支付成功…");
                    runBg(a, new BgTask<AccountStore.Profile>() {
                        @Override
                        public AccountStore.Profile run() throws Exception {
                            AccountStore.mockPay(app, orderId);
                            return AccountStore.refresh(app);
                        }
                    }, new UiDone<AccountStore.Profile>() {
                        @Override
                        public void run(AccountStore.Profile value, Throwable e2) {
                            dismissQuietly(waiting[0]);
                            if (e2 != null) {
                                if (isExpired(e2)) {
                                    Ui.toast(a, AccountStore.MSG_SESSION_EXPIRED);
                                } else {
                                    toastErr(a, e2);
                                }
                                return;
                            }
                            Ui.toast(a, "支付成功，NOMI PRO 已到账 🎉");
                            afterProChanged(a, host);
                        }
                    });
                    return;
                }
                dismissQuietly(waiting[0]);
                openPayUrl(a, order.payUrl);
                startOrderPolling(a, host, orderId);
            }
        });
    }

    private static void holderSet(Dialog[] holder, Dialog d) {
        holder[0] = d;
    }

    private static void openPayUrl(Activity a, String url) {
        if (url == null || !url.startsWith("https://")) {
            Ui.toast(a, "支付链接无效，请稍后重试");
            return;
        }
        try {
            Intent it = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            a.startActivity(it);
        } catch (Throwable t) {
            Ui.toast(a, "未找到可用的浏览器，请安装浏览器后重试");
        }
    }

    /** Polls order status every 2s for up to 3 minutes after returning from the browser. */
    private static void startOrderPolling(final Activity a, final MeTab.Host host, final String orderId) {
        final Handler handler = new Handler(Looper.getMainLooper());
        final long deadline = System.currentTimeMillis() + 180000L;
        final Context app = a.getApplicationContext();
        final Runnable[] poll = new Runnable[1];
        poll[0] = new Runnable() {
            @Override
            public void run() {
                if (a.isFinishing() || a.isDestroyed()) {
                    return;
                }
                runBg(a, new BgTask<AccountStore.Order>() {
                    @Override
                    public AccountStore.Order run() throws Exception {
                        return AccountStore.getOrder(app, orderId);
                    }
                }, new UiDone<AccountStore.Order>() {
                    @Override
                    public void run(AccountStore.Order order, Throwable err) {
                        if (a.isFinishing() || a.isDestroyed()) {
                            return;
                        }
                        if (err == null && order != null) {
                            if ("paid".equals(order.status)) {
                                runBg(a, new BgTask<AccountStore.Profile>() {
                                    @Override
                                    public AccountStore.Profile run() throws Exception {
                                        return AccountStore.refresh(app);
                                    }
                                }, new UiDone<AccountStore.Profile>() {
                                    @Override
                                    public void run(AccountStore.Profile value, Throwable e2) {
                                        if (e2 != null && isExpired(e2)) {
                                            Ui.toast(a, AccountStore.MSG_SESSION_EXPIRED);
                                            afterProChanged(a, host);
                                            return;
                                        }
                                        Ui.toast(a, "支付成功，NOMI PRO 已到账 🎉");
                                        afterProChanged(a, host);
                                    }
                                });
                                return;
                            }
                            if ("closed".equals(order.status)) {
                                Ui.toast(a, "订单已过期，请重新下单");
                                return;
                            }
                        }
                        if (isExpired(err)) {
                            Ui.toast(a, AccountStore.MSG_SESSION_EXPIRED);
                            afterProChanged(a, host);
                            return;
                        }
                        if (System.currentTimeMillis() >= deadline) {
                            Ui.toast(a, "暂未检测到支付结果；若已付款，稍后会自动到账");
                            return;
                        }
                        handler.postDelayed(poll[0], 2000L);
                    }
                });
            }
        };
        handler.postDelayed(poll[0], 2500L);
    }

    // ---------------------------------------------------------------- 个人收款码赞助（过渡方案）

    /** Views / state shared by the manual-QR sponsor sheet and its polling callbacks. */
    private static final class SponsorUi {
        Dialog dialog;
        AccountStore.SponsorClaim claim;
        TextView status;
        TextView submit;
        TextView cancel;
        TextView refresh;
        EditText payer;
        final long[] pollDeadline = new long[]{0L};
    }

    private static void copySponsorRemark(Activity a, String code) {
        try {
            ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("诺眠赞助备注码", code));
            }
        } catch (Throwable ignored) {
        }
        Ui.toast(a, "备注码已复制：" + code + "，付款时记得填在备注里");
    }

    /** Creates (or reopens) the active claim, then shows the QR + remark-code sheet. */
    private static void startSponsorClaim(final Activity a, final MeTab.Host host, final String plan) {
        if (a == null || a.isFinishing()) {
            return;
        }
        if (!AccountStore.isLoggedIn(a)) {
            openAuthUi(a, host);
            return;
        }
        final Context app = a.getApplicationContext();
        final Dialog[] waiting = new Dialog[1];
        LinearLayout box = Ui.col(a);
        TextView msg = Ui.tv(a, "正在准备收款码和专属备注码…", 13, Ui.TEXT_SOFT, false);
        box.addView(msg, Ui.lpMatchWrap());
        TextView tip = Ui.tv(a, "微信支付尚未配置时，会用个人收款码 + 人工核对的方式发放 PRO。", 11.5f, Ui.TEXT3, false);
        tip.setPadding(0, Ui.dp(a, 8), 0, 0);
        box.addView(tip, Ui.lpMatchWrap());
        holderSet(waiting, Ui.bottomSheet(a, "扫码赞助 NOMI PRO", box));
        runBg(a, new BgTask<AccountStore.SponsorClaim>() {
            @Override
            public AccountStore.SponsorClaim run() throws Exception {
                return AccountStore.createSponsorClaim(app, plan);
            }
        }, new UiDone<AccountStore.SponsorClaim>() {
            @Override
            public void run(AccountStore.SponsorClaim claim, Throwable err) {
                dismissQuietly(waiting[0]);
                if (err != null) {
                    if (isExpired(err)) {
                        Ui.toast(a, AccountStore.MSG_SESSION_EXPIRED);
                        afterProChanged(a, host);
                    } else {
                        toastErr(a, err);
                    }
                    return;
                }
                if (claim == null || claim.claimId.length() == 0 || claim.remarkCode.length() == 0) {
                    Ui.toast(a, "暂时拿不到收款信息，请稍后重试");
                    return;
                }
                showSponsorSheet(a, host, claim);
            }
        });
    }

    private static void showSponsorSheet(final Activity a, final MeTab.Host host, final AccountStore.SponsorClaim claim) {
        if (a == null || a.isFinishing()) {
            return;
        }
        final SponsorUi ui = new SponsorUi();
        ui.claim = claim;
        final Context app = a.getApplicationContext();
        LinearLayout box = Ui.col(a);

        String planName = claim.planLabel != null && claim.planLabel.length() > 0 ? claim.planLabel : claim.plan;
        String amount = String.format(Locale.US, "¥%.2f", claim.amountFen / 100.0);
        TextView planLine = Ui.tv(a, "本次赞助：" + planName + " · " + amount + "（对应 " + claim.days + " 天 NOMI PRO）", 13.5f, 0xFFE8C89B, true);
        box.addView(planLine, Ui.lpMatchWrap());

        TextView intro = Ui.tv(a, "这次用个人收款码，不走自动扣款，也不搞倒计时催单。按上面的金额扫码，在微信付款页面点「添加备注」，填上下面这串专属备注码——这是作者在收款记录里认出「这笔是哪个诺眠账号」的唯一线索。", 12.5f, Ui.TEXT2, false);
        intro.setLineSpacing(Ui.dp(a, 2), 1.45f);
        intro.setPadding(0, Ui.dp(a, 7), 0, Ui.dp(a, 10));
        box.addView(intro, Ui.lpMatchWrap());

        final ImageView qr = new ImageView(a);
        qr.setAdjustViewBounds(true);
        qr.setScaleType(ImageView.ScaleType.FIT_CENTER);
        qr.setBackground(Ui.bg(0xFFFFFFFF, 18, a));
        int qp = Ui.dp(a, 8);
        qr.setPadding(qp, qp, qp, qp);
        qr.setContentDescription("微信收款码");
        qr.setImageResource(R.drawable.sponsor_wechat_qr);
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, 228));
        box.addView(qr, qlp);
        // Prefer the server-hosted QR so the author can rotate it without shipping a new APK.
        runBg(a, new BgTask<Bitmap>() {
            @Override
            public Bitmap run() throws Exception {
                byte[] bytes = AccountStore.fetchSponsorQr(app);
                return BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            }
        }, new UiDone<Bitmap>() {
            @Override
            public void run(Bitmap value, Throwable err) {
                if (err == null && value != null) {
                    qr.setImageBitmap(value);
                }
            }
        });

        TextView remarkLabel = Ui.tv(a, "你的专属备注码（付款时填在备注里）", 12, Ui.TEXT2, false);
        remarkLabel.setPadding(0, Ui.dp(a, 12), 0, Ui.dp(a, 4));
        box.addView(remarkLabel, Ui.lpMatchWrap());
        TextView remark = Ui.tv(a, claim.remarkCode, 27, 0xFFE8C89B, true);
        remark.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        remark.setLetterSpacing(0.12f);
        remark.setGravity(Gravity.CENTER);
        remark.setTextIsSelectable(true);
        remark.setBackground(Ui.bg(0x14F3DFBE, 14, a));
        remark.setPadding(0, Ui.dp(a, 10), 0, Ui.dp(a, 10));
        box.addView(remark, Ui.lpMatchWrap());

        TextView copy = Ui.ghostBtn(a, "复制备注码", 42);
        LinearLayout.LayoutParams clp = Ui.lpMatchWrap();
        clp.topMargin = Ui.dp(a, 8);
        copy.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copySponsorRemark(a, ui.claim == null ? claim.remarkCode : ui.claim.remarkCode);
            }
        });
        box.addView(copy, clp);

        ui.status = Ui.tv(a, "", 12.5f, Ui.TEXT, false);
        ui.status.setLineSpacing(Ui.dp(a, 2), 1.45f);
        ui.status.setBackground(Ui.bg(Ui.ACCENT_SOFT, 12, a));
        int sp = Ui.dp(a, 10);
        ui.status.setPadding(sp, sp, sp, sp);
        LinearLayout.LayoutParams slp = Ui.lpMatchWrap();
        slp.topMargin = Ui.dp(a, 12);
        box.addView(ui.status, slp);

        ui.payer = Ui.edit(a, "付款人微信昵称 / 交易单号后 4 位（选填，方便核对）", "", false);
        LinearLayout.LayoutParams plp = Ui.lpMatchWrap();
        plp.topMargin = Ui.dp(a, 8);
        box.addView(ui.payer, plp);

        ui.submit = Ui.primaryBtn(a, "我已付款，提交核对");
        LinearLayout.LayoutParams subLp = Ui.lpMatchWrap();
        subLp.topMargin = Ui.dp(a, 10);
        ui.submit.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                submitSponsor(a, host, ui);
            }
        });
        box.addView(ui.submit, subLp);

        ui.refresh = Ui.ghostBtn(a, "刷新核对结果", 42);
        LinearLayout.LayoutParams rlp = Ui.lpMatchWrap();
        rlp.topMargin = Ui.dp(a, 8);
        ui.refresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (ui.claim == null) {
                    return;
                }
                ui.pollDeadline[0] = System.currentTimeMillis() + 10 * 60 * 1000L;
                setBusy(ui.refresh, true, "查询中…", "刷新核对结果");
                refreshSponsorOnce(a, host, ui, true);
            }
        });
        box.addView(ui.refresh, rlp);

        ui.cancel = Ui.ghostBtn(a, "换方案 / 取消这次赞助", 42);
        LinearLayout.LayoutParams calp = Ui.lpMatchWrap();
        calp.topMargin = Ui.dp(a, 8);
        ui.cancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                AccountStore.SponsorClaim c = ui.claim;
                if (c == null || (!"created".equals(c.status) && !"pending".equals(c.status))) {
                    dismissQuietly(ui.dialog);
                    return;
                }
                setBusy(ui.cancel, true, "取消中…", "换方案 / 取消这次赞助");
                runBg(a, new BgTask<AccountStore.SponsorClaim>() {
                    @Override
                    public AccountStore.SponsorClaim run() throws Exception {
                        return AccountStore.cancelSponsorClaim(app, ui.claim.claimId);
                    }
                }, new UiDone<AccountStore.SponsorClaim>() {
                    @Override
                    public void run(AccountStore.SponsorClaim value, Throwable err) {
                        setBusy(ui.cancel, false, "取消中…", "换方案 / 取消这次赞助");
                        if (err != null) {
                            if (isExpired(err)) {
                                dismissQuietly(ui.dialog);
                                Ui.toast(a, AccountStore.MSG_SESSION_EXPIRED);
                                afterProChanged(a, host);
                            } else {
                                applySponsorState(a, ui);
                                toastErr(a, err);
                            }
                            return;
                        }
                        dismissQuietly(ui.dialog);
                        Ui.toast(a, "已取消这次赞助，没有扣费也没有发放权益");
                        showProSheet(a, host);
                    }
                });
            }
        });
        box.addView(ui.cancel, calp);

        TextView note = Ui.tv(a, "不赞助也能正常用阅读、听书等绝大部分功能。这里只是给觉得诺眠还不错的人一个搭把手的方式，量力而行，别勉强 🤍", 11.5f, Ui.TEXT3, false);
        note.setLineSpacing(Ui.dp(a, 2), 1.45f);
        note.setPadding(0, Ui.dp(a, 10), 0, 0);
        box.addView(note, Ui.lpMatchWrap());

        applySponsorState(a, ui);
        ui.dialog = Ui.bottomSheet(a, "扫码赞助 NOMI PRO", box);
        if ("pending".equals(ui.claim.status)) {
            ui.pollDeadline[0] = System.currentTimeMillis() + 10 * 60 * 1000L;
            scheduleSponsorPoll(a, host, ui);
        }
    }

    private static void applySponsorState(Activity a, SponsorUi ui) {
        AccountStore.SponsorClaim c = ui.claim;
        if (c == null) {
            return;
        }
        String st = c.status == null ? "" : c.status;
        if ("created".equals(st)) {
            ui.payer.setVisibility(View.VISIBLE);
            ui.submit.setVisibility(View.VISIBLE);
            ui.submit.setEnabled(true);
            ui.submit.setAlpha(1f);
            ui.submit.setText("我已付款，提交核对");
            ui.refresh.setVisibility(View.GONE);
            ui.cancel.setVisibility(View.VISIBLE);
            ui.cancel.setText("换方案 / 取消这次赞助");
            ui.status.setText("第 3 步：付完后回到这里点「我已付款」，作者核对到账后就会自动开通。");
        } else if ("pending".equals(st)) {
            ui.payer.setVisibility(View.GONE);
            ui.submit.setVisibility(View.GONE);
            ui.refresh.setVisibility(View.VISIBLE);
            ui.cancel.setVisibility(View.VISIBLE);
            ui.cancel.setText("取消这次赞助");
            ui.status.setText("已提交，等作者核对。一般 24 小时内到账；通过后这里会自动更新，不用一直盯着。");
        } else if ("approved".equals(st)) {
            ui.payer.setVisibility(View.GONE);
            ui.submit.setVisibility(View.GONE);
            ui.refresh.setVisibility(View.GONE);
            ui.cancel.setVisibility(View.VISIBLE);
            ui.cancel.setText("好的，谢谢");
            ui.status.setText("已核对到账，NOMI PRO 已发放 🎉 谢谢你愿意搭把手，慢慢听书吧。");
        } else if ("rejected".equals(st)) {
            ui.payer.setVisibility(View.GONE);
            ui.submit.setVisibility(View.GONE);
            ui.refresh.setVisibility(View.GONE);
            ui.cancel.setVisibility(View.VISIBLE);
            ui.cancel.setText("关闭");
            String why = c.adminNote != null && c.adminNote.length() > 0 ? c.adminNote : "没有核对到对应款项";
            ui.status.setText("这次没核对上：" + why + "。可能是付款备注没写上备注码，或金额对不上；可以关闭后重新发起，或发邮件联系作者。");
        } else {
            ui.payer.setVisibility(View.GONE);
            ui.submit.setVisibility(View.GONE);
            ui.refresh.setVisibility(View.GONE);
            ui.cancel.setVisibility(View.VISIBLE);
            ui.cancel.setText("关闭");
            ui.status.setText("这次赞助已取消，没有扣费也没有发放权益。想支持的话可以重新选择方案。");
        }
    }

    private static void submitSponsor(final Activity a, final MeTab.Host host, final SponsorUi ui) {
        if (ui == null || ui.claim == null || !"created".equals(ui.claim.status) || ui.submit == null || !ui.submit.isEnabled()) {
            return;
        }
        final Context app = a.getApplicationContext();
        final String payer = ui.payer == null ? "" : ui.payer.getText().toString().trim();
        final String claimId = ui.claim.claimId;
        setBusy(ui.submit, true, "提交中…", "我已付款，提交核对");
        runBg(a, new BgTask<AccountStore.SponsorClaim>() {
            @Override
            public AccountStore.SponsorClaim run() throws Exception {
                return AccountStore.submitSponsorClaim(app, claimId, payer, "");
            }
        }, new UiDone<AccountStore.SponsorClaim>() {
            @Override
            public void run(AccountStore.SponsorClaim value, Throwable err) {
                if (err != null) {
                    setBusy(ui.submit, false, "提交中…", "我已付款，提交核对");
                    if (isExpired(err)) {
                        dismissQuietly(ui.dialog);
                        Ui.toast(a, AccountStore.MSG_SESSION_EXPIRED);
                        afterProChanged(a, host);
                    } else {
                        toastErr(a, err);
                    }
                    return;
                }
                if (value != null) {
                    ui.claim = value;
                }
                applySponsorState(a, ui);
                Ui.toast(a, "已提交，等作者核对到账");
                ui.pollDeadline[0] = System.currentTimeMillis() + 10 * 60 * 1000L;
                scheduleSponsorPoll(a, host, ui);
            }
        });
    }

    private static void scheduleSponsorPoll(final Activity a, final MeTab.Host host, final SponsorUi ui) {
        if (ui == null || ui.dialog == null || !ui.dialog.isShowing() || ui.claim == null || !"pending".equals(ui.claim.status)) {
            return;
        }
        final long now = System.currentTimeMillis();
        if (ui.pollDeadline[0] <= 0L) {
            ui.pollDeadline[0] = now + 10 * 60 * 1000L;
        }
        long remaining = ui.pollDeadline[0] - now;
        if (remaining <= 0L) {
            return;
        }
        final Handler handler = new Handler(Looper.getMainLooper());
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (ui.dialog == null || !ui.dialog.isShowing() || ui.claim == null || !"pending".equals(ui.claim.status)) {
                    return;
                }
                refreshSponsorOnce(a, host, ui, true);
            }
        }, Math.min(5000L, remaining));
    }

    /** Fetches the claim status once; when approved also refreshes the profile and the "我的" tab. */
    private static void refreshSponsorOnce(final Activity a, final MeTab.Host host, final SponsorUi ui, final boolean reschedule) {
        if (ui == null || ui.claim == null) {
            return;
        }
        final Context app = a.getApplicationContext();
        final String claimId = ui.claim.claimId;
        runBg(a, new BgTask<AccountStore.SponsorClaim>() {
            @Override
            public AccountStore.SponsorClaim run() throws Exception {
                List<AccountStore.SponsorClaim> all = AccountStore.listSponsorClaims(app);
                for (AccountStore.SponsorClaim c : all) {
                    if (c != null && claimId.equals(c.claimId)) {
                        return c;
                    }
                }
                return null;
            }
        }, new UiDone<AccountStore.SponsorClaim>() {
            @Override
            public void run(AccountStore.SponsorClaim value, Throwable err) {
                setBusy(ui.refresh, false, "查询中…", "刷新核对结果");
                if (err != null) {
                    if (isExpired(err)) {
                        dismissQuietly(ui.dialog);
                        Ui.toast(a, AccountStore.MSG_SESSION_EXPIRED);
                        afterProChanged(a, host);
                        return;
                    }
                    if (!reschedule) {
                        toastErr(a, err);
                    } else {
                        scheduleSponsorPoll(a, host, ui);
                    }
                    return;
                }
                if (value == null) {
                    if (reschedule) {
                        scheduleSponsorPoll(a, host, ui);
                    }
                    return;
                }
                String prev = ui.claim.status == null ? "" : ui.claim.status;
                ui.claim = value;
                applySponsorState(a, ui);
                if ("approved".equals(value.status) && !"approved".equals(prev)) {
                    runBg(a, new BgTask<AccountStore.Profile>() {
                        @Override
                        public AccountStore.Profile run() throws Exception {
                            return AccountStore.refresh(app);
                        }
                    }, new UiDone<AccountStore.Profile>() {
                        @Override
                        public void run(AccountStore.Profile profile, Throwable refreshErr) {
                            Ui.toast(a, "赞助已核对，NOMI PRO 已到账 🎉");
                            afterProChanged(a, host);
                        }
                    });
                } else if ("pending".equals(value.status) && reschedule) {
                    scheduleSponsorPoll(a, host, ui);
                }
            }
        });
    }

    private static void showRedeemDialog(final Activity a, final MeTab.Host host) {
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(a);
        TextView tip = Ui.tv(a, "输入会员兑换码，由服务器校验后把对应天数加到你的账号上（PRO 权益跟随账号，可在多设备生效）。", 12, Ui.TEXT2, false);
        tip.setLineSpacing(Ui.dp(a, 2), 1.45f);
        box.addView(tip, Ui.lpMatchWrap());
        final EditText eCode = Ui.edit(a, "兑换码（不区分大小写）", "", false);
        LinearLayout.LayoutParams elp = Ui.lpMatchWrap();
        elp.topMargin = Ui.dp(a, 10);
        box.addView(eCode, elp);
        final TextView status = Ui.tv(a, "", 11.5f, Ui.DANGER, false);
        status.setPadding(0, Ui.dp(a, 6), 0, 0);
        box.addView(status, Ui.lpMatchWrap());
        final TextView ok = Ui.primaryBtn(a, "兑换并开通");
        LinearLayout.LayoutParams olp = Ui.lpMatchWrap();
        olp.topMargin = Ui.dp(a, 12);
        box.addView(ok, olp);
        ok.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String code = eCode.getText().toString().trim();
                if (code.length() < 4) {
                    status.setText("请输入完整的兑换码");
                    return;
                }
                if (!AccountStore.isLoggedIn(a)) {
                    dismissQuietly(holder[0]);
                    openAuthUi(a, host);
                    return;
                }
                setBusy(ok, true, "兑换中…", "兑换并开通");
                status.setText("");
                final Context app = a.getApplicationContext();
                runBg(a, new BgTask<AccountStore.Profile>() {
                    @Override
                    public AccountStore.Profile run() throws Exception {
                        return AccountStore.redeem(app, code);
                    }
                }, new UiDone<AccountStore.Profile>() {
                    @Override
                    public void run(AccountStore.Profile value, Throwable err) {
                        if (err != null) {
                            setBusy(ok, false, "兑换中…", "兑换并开通");
                            if (isExpired(err)) {
                                dismissQuietly(holder[0]);
                                Ui.toast(a, AccountStore.MSG_SESSION_EXPIRED);
                                afterProChanged(a, host);
                            } else {
                                status.setText(errMsg(err));
                            }
                            return;
                        }
                        dismissQuietly(holder[0]);
                        Ui.toast(a, "兑换成功，NOMI PRO 已到账 🎉");
                        afterProChanged(a, host);
                    }
                });
            }
        });
        TextView close = Ui.ghostBtn(a, "关闭", 44);
        LinearLayout.LayoutParams clp = Ui.lpMatchWrap();
        clp.topMargin = Ui.dp(a, 8);
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissQuietly(holder[0]);
            }
        });
        box.addView(close, clp);
        holder[0] = Ui.bottomSheet(a, "会员兑换码", box);
    }

    /** Unified PRO lock / upsell dialog used by locked features. Gentle, never guilt-tripping. */
    public static void showProLockDialog(final Activity a, final String featureName, final String reason) {
        if (a == null || a.isFinishing()) {
            return;
        }
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(a);
        TextView emoji = Ui.tv(a, "🌙", 34, Ui.TEXT, false);
        emoji.setGravity(Gravity.CENTER);
        box.addView(emoji, Ui.lpMatchWrap());
        TextView title = Ui.tv(a, (featureName == null || featureName.length() == 0 ? "这个小功能" : featureName) + " 是 NOMI PRO 的一部分", 17, Ui.TEXT, true);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, Ui.dp(a, 4), 0, Ui.dp(a, 6));
        box.addView(title, Ui.lpMatchWrap());
        String why = reason != null && reason.length() > 0 ? reason : "这部分功能要养服务器、跑模型，一个人维护起来确实要花点钱，所以放进了 NOMI PRO。";
        TextView body = Ui.tv(a, "先把话说清楚：不开 PRO，阅读、听书、书签、导入和离线语音这些绝大部分功能都能照常使用，不会因为没赞助就变残废。\n\n" + why + "\n\nPRO 只是给愿意搭把手的人一点小回礼，觉得值再开，量力而行，别勉强 🤍", 12.5f, Ui.TEXT2, false);
        body.setLineSpacing(Ui.dp(a, 2), 1.45f);
        body.setPadding(0, Ui.dp(a, 4), 0, Ui.dp(a, 12));
        box.addView(body, Ui.lpMatchWrap());
        TextView go = Ui.primaryBtn(a, "看看 NOMI PRO（¥6.6/月 或 ¥60/年）");
        go.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissQuietly(holder[0]);
                showProSheet(a, null);
            }
        });
        LinearLayout.LayoutParams glp = Ui.lpMatchWrap();
        glp.topMargin = Ui.dp(a, 4);
        box.addView(go, glp);
        TextView later = Ui.ghostBtn(a, "先不用，继续用免费功能");
        LinearLayout.LayoutParams llp = Ui.lpMatchWrap();
        llp.topMargin = Ui.dp(a, 8);
        later.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissQuietly(holder[0]);
            }
        });
        box.addView(later, llp);
        holder[0] = Ui.bottomSheet(a, "NOMI PRO", box);
    }

    private static int listenStreakDays(Context c) {
        try {
            List<History.Entry> hs = History.list(c);
            java.util.Set<String> days = new java.util.HashSet<>();
            SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd", Locale.US);
            for (History.Entry e : hs) {
                if (e != null && "listen".equals(e.type) && e.at > 0L) {
                    days.add(f.format(new Date(e.at)));
                }
            }
            java.util.Calendar cal = java.util.Calendar.getInstance();
            if (!days.contains(f.format(cal.getTime()))) {
                cal.add(java.util.Calendar.DAY_OF_MONTH, -1);
            }
            int streak = 0;
            while (days.contains(f.format(cal.getTime())) && streak < 3660) {
                streak++;
                cal.add(java.util.Calendar.DAY_OF_MONTH, -1);
            }
            return streak;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static int countListenThisMonth(Context c) {
        try {
            java.util.Calendar start = java.util.Calendar.getInstance();
            start.set(java.util.Calendar.DAY_OF_MONTH, 1);
            start.set(java.util.Calendar.HOUR_OF_DAY, 0);
            start.set(java.util.Calendar.MINUTE, 0);
            start.set(java.util.Calendar.SECOND, 0);
            start.set(java.util.Calendar.MILLISECOND, 0);
            long from = start.getTimeInMillis();
            int n = 0;
            for (History.Entry e : History.list(c)) {
                if (e != null && "listen".equals(e.type) && e.at >= from) {
                    n++;
                }
            }
            return n;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 我的收藏数量（nomi_ui 中 fav_&lt;resourceId&gt; 为 true 的键）。 */
    public static int favoritesCount(Context c) {
        try {
            SharedPreferences sp = c.getApplicationContext().getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE);
            int n = 0;
            for (java.util.Map.Entry<String, ?> e : sp.getAll().entrySet()) {
                if (e.getKey() != null && e.getKey().startsWith("fav_") && Boolean.TRUE.equals(e.getValue())) {
                    n++;
                }
            }
            return n;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static void showFavorites(final Activity a) {
        final Dialog[] holder = new Dialog[1];
        final java.util.List<Community.Resource> found = new java.util.ArrayList<>();
        try {
            SharedPreferences sp = a.getApplicationContext().getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE);
            java.util.Map<String, ?> all = sp.getAll();
            for (String key : new java.util.ArrayList<String>(all.keySet())) {
                if (key == null || !key.startsWith("fav_") || !Boolean.TRUE.equals(all.get(key))) {
                    continue;
                }
                String id = key.substring(4);
                Community.Resource r = null;
                for (Community.Resource x : Community.curated()) {
                    if (x != null && id.equals(x.id)) {
                        r = x;
                        break;
                    }
                }
                if (r == null) {
                    r = new Community.Resource();
                    r.id = id;
                    r.title = id;
                    r.author = "";
                    r.type = "已收藏";
                    r.source = "未在本地目录中找到资源信息";
                }
                found.add(r);
            }
        } catch (Throwable ignored) {
        }
        LinearLayout box = Ui.col(a);
        if (found.isEmpty()) {
            TextView empty = Ui.tv(a, "还没有收藏。在资源详情页点「收藏」后，会出现在这里。", 13, Ui.TEXT2, false);
            empty.setLineSpacing(Ui.dp(a, 3), 1.45f);
            box.addView(empty);
        } else {
            TextView head = Ui.tv(a, "共收藏 " + found.size() + " 个资源，点击查看详情与评论。", 12, Ui.TEXT2, false);
            head.setPadding(0, 0, 0, Ui.dp(a, 10));
            box.addView(head);
            for (final Community.Resource r : found) {
                String src = r.source == null || r.source.length() == 0 ? "" : r.source;
                TextView opt = Ui.optionRow(a, r.title + (src.length() > 0 ? "\n" + src : ""), false, false);
                opt.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        try {
                            if (holder[0] != null) {
                                holder[0].dismiss();
                            }
                        } catch (Throwable ignored) {
                        }
                        ResourceDetailActivity.open(a, r);
                    }
                });
                box.addView(opt);
            }
        }
        TextView close = Ui.ghostBtn(a, "关闭", 46);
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
        clp.topMargin = Ui.dp(a, 10);
        box.addView(close, clp);
        holder[0] = Ui.bottomSheet(a, "我的收藏", box);
    }

    public static void openBookmarks(Activity a, Host host) {
        if (a != null) {
            showBookmarks(a, host);
        }
    }

    public static void openHistory(Activity a, Host host) {
        if (a != null) {
            showHistory(a, host);
        }
    }

    public static void openSync(Activity a, Host host) {
        if (a == null) {
            return;
        }
        if (!AccountStore.isLoggedIn(a)) {
            Ui.toast(a, "请先登录账号，再使用同步与备份");
            openAuthUi(a, host);
            return;
        }
        showSync(a, host);
    }

    public static void openAbout(Activity a) {
        if (a != null) {
            showAbout(a);
        }
    }

    public static void openAccount(Activity a, Host host, boolean registerMode) {
        if (a != null) {
            openAuthUi(a, host);
        }
    }

    private static void openAuthUi(final Activity a, final Host host) {
        if (a == null) {
            return;
        }
        AuthUi.show(a, new AuthUi.Done() {
            @Override
            public void onLoggedIn(AccountStore.Profile prof) {
                if (AccountStore.consumeAccountSwitched()) {
                    restartAfterAccountWipe(a, "已切换到新账号，已清除前一个账号的本机数据");
                    return;
                }
                if (host != null) {
                    host.refreshMe();
                }
            }
        });
    }

    /**
     * v1.1.0: after logout / account deletion / account switch the process is restarted so that every
     * in-memory cache (community data, covers, discover results, playback state) belonging to the
     * previous account is dropped as well. The persisted user data has already been wiped.
     */
    private static void restartAfterAccountWipe(final Activity a, String toastMsg) {
        try {
            Ui.toast(a, toastMsg);
        } catch (Throwable ignored) {
        }
        try {
            Intent i = new Intent(a, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            a.startActivity(i);
            a.finishAffinity();
        } catch (Throwable ignored) {
        }
        try {
            android.os.Process.killProcess(android.os.Process.myPid());
        } catch (Throwable ignored) {
        }
    }

    public static void openAccountManage(Activity a, Host host) {
        if (a == null) {
            return;
        }
        AccountStore.Profile p = AccountStore.current(a);
        if (p != null && p.loggedIn) {
            showAccountManage(a, host, p);
        } else {
            openAuthUi(a, host);
        }
    }

    private static LinearLayout stat(Activity a, String value, String label) {
        LinearLayout box = Ui.col(a);
        box.setGravity(Gravity.CENTER);
        box.setBackground(UiKit.grad(0xFF1E224A, 0xFF141633, 20, a, Ui.STROKE));
        box.setElevation(Ui.dp(a, 1));
        box.setPadding(0, Ui.dp(a, 12), 0, Ui.dp(a, 11));
        box.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView v = Ui.serif(a, value, 21, Ui.TEXT, true);
        v.setGravity(Gravity.CENTER);
        box.addView(v, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView l = Ui.tv(a, label, 11, Ui.MUTED, false);
        l.setGravity(Gravity.CENTER);
        l.setPadding(0, Ui.dp(a, 2), 0, 0);
        box.addView(l, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return box;
    }

    private static void addRow(Activity a, LinearLayout parent, String glyph, int iconBg, int iconFg, String title, String sub, boolean divider, View.OnClickListener click) {
        LinearLayout row = Ui.row(a);
        row.setPadding(Ui.dp(a, 10), Ui.dp(a, 11), Ui.dp(a, 8), Ui.dp(a, 11));
        row.setBackground(Ui.bg(0x00000000, 16, a));
        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(click);
        TextView ic = new TextView(a);
        ic.setText(glyph);
        ic.setTextSize(15);
        ic.setTextColor(iconFg);
        ic.setGravity(Gravity.CENTER);
        ic.setBackground(Ui.bg(iconBg, 12, a));
        ic.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(a, 36), Ui.dp(a, 36)));
        row.addView(ic);
        LinearLayout col = Ui.col(a);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.leftMargin = Ui.dp(a, 12);
        col.setLayoutParams(clp);
        col.addView(Ui.tv(a, title, 15, Ui.TEXT, true));
        TextView st = Ui.tv(a, sub, 11, Ui.MUTED, false);
        st.setSingleLine(true);
        st.setEllipsize(TextUtils.TruncateAt.END);
        st.setPadding(0, Ui.dp(a, 3), 0, 0);
        col.addView(st);
        row.addView(col);
        row.addView(Ui.icon(a, "chev", Ui.FAINT, 16));
        parent.addView(row, Ui.lpMatchWrap());
        if (divider) {
            View line = new View(a);
            line.setBackgroundColor(Ui.STROKE);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(a, 0.6f)));
            lp.leftMargin = Ui.dp(a, 58);
            parent.addView(line, lp);
        }
    }

    // ================================================================== account helpers

    private interface BgTask<T> {
        T run() throws Exception;
    }

    private interface UiDone<T> {
        void run(T value, Throwable error);
    }

    /** Runs a blocking account / sync task on a worker thread and delivers the outcome on the UI thread. */
    private static <T> void runBg(final Activity a, final BgTask<T> task, final UiDone<T> done) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                T value = null;
                Throwable error = null;
                try {
                    value = task.run();
                } catch (Throwable t) {
                    error = t;
                }
                final T fv = value;
                final Throwable fe = error;
                a.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (a.isFinishing() || a.isDestroyed()) {
                            return;
                        }
                        done.run(fv, fe);
                    }
                });
            }
        }, "nomi-account-net").start();
    }

    private static String errMsg(Throwable t) {
        if (t == null) {
            return "操作失败，请稍后重试";
        }
        String m = t.getMessage();
        if (m != null && m.trim().length() > 0) {
            return m;
        }
        return "操作失败，请稍后重试";
    }

    private static boolean isExpired(Throwable t) {
        return t instanceof AccountStore.ApiException && ((AccountStore.ApiException) t).status == 401;
    }

    private static void toastErr(Activity a, Throwable t) {
        Ui.toast(a, errMsg(t));
    }

    private static String displayName(AccountStore.Profile p) {
        if (p == null || p.nickname == null || p.nickname.trim().length() == 0) {
            return "账号用户";
        }
        return p.nickname.trim();
    }

    private static void setBusy(TextView btn, boolean busy, String busyText, String normalText) {
        if (btn == null) {
            return;
        }
        btn.setEnabled(!busy);
        btn.setAlpha(busy ? 0.55f : 1f);
        btn.setText(busy ? busyText : normalText);
    }

    private static void addNotice(Activity a, LinearLayout box, String notice) {
        if (notice == null || notice.length() == 0) {
            return;
        }
        TextView nt = Ui.tv(a, notice, 12, Ui.ACCENT, false);
        nt.setBackground(Ui.bg(Ui.ACCENT_SOFT, 12, a));
        nt.setPadding(Ui.dp(a, 12), Ui.dp(a, 9), Ui.dp(a, 12), Ui.dp(a, 9));
        LinearLayout.LayoutParams lp = Ui.lpMatchWrap();
        lp.topMargin = Ui.dp(a, 12);
        box.addView(nt, lp);
    }

    private static TextView badge(Activity a, String text, int fg, int bg) {
        TextView t = new TextView(a);
        t.setText(text);
        t.setTextSize(10);
        t.setTypeface(Ui.SANS_BOLD);
        t.setTextColor(fg);
        t.setBackground(Ui.bg(bg, 999, a));
        t.setPadding(Ui.dp(a, 7), Ui.dp(a, 2), Ui.dp(a, 7), Ui.dp(a, 2));
        return t;
    }

    /** Shows a small informational sheet above the current one (used for devMode verification codes). */
    private static void showInfoSheet(Activity a, String title, String big, String message) {
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(a);
        if (big != null && big.length() > 0) {
            TextView code = Ui.serif(a, big, 30, Ui.ACCENT, true);
            code.setGravity(Gravity.CENTER);
            code.setLetterSpacing(0.18f);
            code.setPadding(0, Ui.dp(a, 4), 0, Ui.dp(a, 10));
            box.addView(code, Ui.lpMatchWrap());
        }
        TextView msg = Ui.tv(a, message, 13, Ui.TEXT_SOFT, false);
        msg.setLineSpacing(Ui.dp(a, 2), 1.35f);
        msg.setPadding(Ui.dp(a, 2), 0, Ui.dp(a, 2), Ui.dp(a, 8));
        box.addView(msg, Ui.lpMatchWrap());
        TextView ok = Ui.primaryBtn(a, "知道了");
        ok.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissQuietly(holder[0]);
            }
        });
        LinearLayout.LayoutParams lp = Ui.lpMatchWrap();
        lp.topMargin = Ui.dp(a, 8);
        box.addView(ok, lp);
        holder[0] = Ui.bottomSheet(a, title, box);
    }

    /** "获取验证码" button with a 60-second resend cooldown, shared by register / reset / change email / delete. */
    private static final class CodeButton {
        final TextView btn;
        final Handler handler = new Handler(Looper.getMainLooper());
        int left = 0;
        boolean busy = false;
        final Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (left <= 0) {
                    return;
                }
                left--;
                refresh();
                if (left > 0) {
                    handler.postDelayed(this, 1000);
                }
            }
        };

        CodeButton(Activity a, String text) {
            btn = Ui.ghostBtn(a, text);
            btn.setTextSize(13);
            btn.setPadding(Ui.dp(a, 10), Ui.dp(a, 12), Ui.dp(a, 10), Ui.dp(a, 12));
            refresh();
        }

        void refresh() {
            if (busy) {
                btn.setText("发送中…");
                btn.setEnabled(false);
                btn.setAlpha(0.55f);
            } else if (left > 0) {
                btn.setText("重新获取(" + left + "s)");
                btn.setEnabled(false);
                btn.setAlpha(0.5f);
            } else {
                btn.setText("获取验证码");
                btn.setEnabled(true);
                btn.setAlpha(1f);
            }
        }

        void setBusy(boolean b) {
            busy = b;
            refresh();
        }

        void startCooldown() {
            busy = false;
            left = 60;
            refresh();
            handler.removeCallbacks(tick);
            handler.postDelayed(tick, 1000);
        }
    }

    private static LinearLayout codeField(Activity a, EditText eCode, CodeButton cb) {
        LinearLayout box = Ui.col(a);
        box.addView(Ui.label(a, "邮箱验证码"));
        LinearLayout row = Ui.row(a);
        row.addView(eCode, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.leftMargin = Ui.dp(a, 8);
        row.addView(cb.btn, blp);
        box.addView(row, Ui.lpMatchWrap());
        box.setPadding(0, 0, 0, Ui.dp(a, 12));
        return box;
    }

    private static void afterCodeSent(Activity a, CodeButton cb, EditText eCode, AccountStore.CodeResult res) {
        cb.startCooldown();
        String dev = res == null ? "" : res.devCode;
        if (dev != null && dev.length() > 0) {
            if (eCode != null) {
                eCode.setText(dev);
                eCode.setSelection(eCode.getText().length());
            }
            showInfoSheet(a, "开发模式验证码", dev, "已自动填入验证码输入框。仅未配置 SMTP 的开发模式服务会返回该验证码，正式环境会通过邮件发送。");
        } else {
            Ui.toast(a, "验证码已发送，请查收邮箱");
        }
    }

    private static boolean validateEmailForUi(Activity a, String mail) {
        if (mail == null || mail.trim().length() == 0) {
            Ui.toast(a, "请填写邮箱");
            return false;
        }
        if (!EMAIL_PATTERN.matcher(mail.trim()).matches()) {
            Ui.toast(a, "请填写正确的邮箱地址");
            return false;
        }
        return true;
    }

    // ================================================================== account card

    private static LinearLayout buildAccountCard(final Activity a, final Host host, final AccountStore.Profile p) {
        LinearLayout acc = Ui.col(a);
        acc.setBackground(UiKit.grad(0xFF2E3577, 0xFF181B3D, 26, a, 0x3DFFFFFF));
        acc.setElevation(Ui.dp(a, 2));
        acc.setPadding(Ui.dp(a, 18), Ui.dp(a, 16), Ui.dp(a, 18), Ui.dp(a, 16));
        LinearLayout.LayoutParams alps = Ui.lpMatchWrap();
        alps.topMargin = Ui.dp(a, 16);
        acc.setLayoutParams(alps);

        if (p.loggedIn) {
            String name = displayName(p);
            LinearLayout top = Ui.row(a);
            top.addView(UiKit.avatar(a, name, 58));
            LinearLayout col = Ui.col(a);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            clp.leftMargin = Ui.dp(a, 14);
            col.setLayoutParams(clp);
            col.addView(Ui.serif(a, name, 20, Ui.TEXT, true));

            LinearLayout mailRow = Ui.row(a);
            TextView mail = Ui.tv(a, p.email == null || p.email.length() == 0 ? "未缓存邮箱" : p.email, 12, Ui.TEXT_SOFT, false);
            mail.setSingleLine(true);
            mail.setEllipsize(TextUtils.TruncateAt.END);
            mailRow.addView(mail, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView verified = badge(a, p.emailVerified ? "已验证" : "未验证",
                    p.emailVerified ? Ui.ACCENT : Ui.DANGER, p.emailVerified ? Ui.ACCENT_SOFT : Ui.DANGER_SOFT);
            LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            vlp.leftMargin = Ui.dp(a, 6);
            mailRow.addView(verified, vlp);
            LinearLayout.LayoutParams mlp = Ui.lpMatchWrap();
            mlp.topMargin = Ui.dp(a, 3);
            col.addView(mailRow, mlp);

            String date = p.createdAt > 0 ? new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(new Date(p.createdAt)) : "";
            String subline = (date.length() > 0 ? "创建于 " + date : "云端账号") + " · 数据默认保存在本机";
            TextView subTv = Ui.tv(a, subline, 11, Ui.MUTED, false);
            subTv.setPadding(0, Ui.dp(a, 3), 0, 0);
            col.addView(subTv);
            if (p.signature != null && p.signature.length() > 0) {
                TextView sig = Ui.tv(a, "“" + p.signature + "”", 12, Ui.ACCENT, false);
                sig.setPadding(0, Ui.dp(a, 4), 0, 0);
                col.addView(sig);
            }
            top.addView(col);
            acc.addView(top);

            LinearLayout row1 = Ui.row(a);
            LinearLayout.LayoutParams r1lp = Ui.lpMatchWrap();
            r1lp.topMargin = Ui.dp(a, 14);
            row1.setLayoutParams(r1lp);
            TextView edit = Ui.ghostBtn(a, "编辑资料");
            edit.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            edit.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showEditProfile(a, host, p, null);
                }
            });
            row1.addView(edit);
            row1.addView(Ui.gap(a, 10));
            final TextView refresh = Ui.ghostBtn(a, "刷新资料");
            refresh.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            refresh.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    refreshProfile(a, host, refresh);
                }
            });
            row1.addView(refresh);
            acc.addView(row1);

            LinearLayout row2 = Ui.row(a);
            LinearLayout.LayoutParams r2lp = Ui.lpMatchWrap();
            r2lp.topMargin = Ui.dp(a, 10);
            row2.setLayoutParams(r2lp);
            TextView manage = Ui.primaryBtn(a, "账号管理");
            manage.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            manage.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showAccountManage(a, host, p);
                }
            });
            row2.addView(manage);
            row2.addView(Ui.gap(a, 10));
            TextView logout = Ui.dangerBtn(a, "退出登录");
            logout.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            logout.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    confirmLogout(a, host, p);
                }
            });
            row2.addView(logout);
            acc.addView(row2);
        } else {
            LinearLayout top = Ui.row(a);
            TextView av = new TextView(a);
            av.setText("眠");
            av.setTextSize(26);
            av.setTextColor(Ui.ON_ACCENT);
            av.setGravity(Gravity.CENTER);
            GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xFFF7E3BD, 0xFFC9B6FF});
            g.setShape(GradientDrawable.OVAL);
            av.setBackground(g);
            av.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(a, 58), Ui.dp(a, 58)));
            top.addView(av);
            LinearLayout col = Ui.col(a);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            clp.leftMargin = Ui.dp(a, 14);
            col.setLayoutParams(clp);
            col.addView(Ui.serif(a, "未登录", 20, Ui.TEXT, true));
            col.addView(Ui.tv(a, "使用邮箱验证码登录 / 注册（首次验证通过自动创建账号），登录后可开启账号云同步并使用发现功能；不登录也能使用本地阅读与听书。", 12, Ui.TEXT_SOFT, false));
            top.addView(col);
            acc.addView(top);
            TextView loginBtn = Ui.primaryBtn(a, "登录 / 注册");
            LinearLayout.LayoutParams llp = Ui.lpMatchWrap();
            llp.topMargin = Ui.dp(a, 14);
            loginBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    AuthUi.show(a, new AuthUi.Done() {
                        @Override
                        public void onLoggedIn(AccountStore.Profile prof) {
                            if (AccountStore.consumeAccountSwitched()) {
                                restartAfterAccountWipe(a, "已切换到新账号，已清除前一个账号的本机数据");
                                return;
                            }
                            if (host != null) {
                                host.refreshMe();
                            }
                        }
                    });
                }
            });
            acc.addView(loginBtn, llp);
            TextView accNote = Ui.tv(a, "账号服务由诺眠官方提供；仅使用邮箱验证码登录 / 注册，不再提供密码或免验证码登录。", 10.5f, Ui.MUTED, false);
            accNote.setPadding(0, Ui.dp(a, 6), 0, 0);
            acc.addView(accNote, Ui.lpMatchWrap());
        }
        return acc;
    }

    private static void refreshProfile(final Activity a, final Host host, final TextView btn) {
        setBusy(btn, true, "刷新中…", "刷新资料");
        final Context app = a.getApplicationContext();
        runBg(a, new BgTask<AccountStore.Profile>() {
            @Override
            public AccountStore.Profile run() throws Exception {
                return AccountStore.refresh(app);
            }
        }, new UiDone<AccountStore.Profile>() {
            @Override
            public void run(AccountStore.Profile value, Throwable err) {
                if (err != null) {
                    if (isExpired(err)) {
                        Ui.toast(a, AccountStore.MSG_SESSION_EXPIRED);
                        host.refreshMe();
                    } else {
                        setBusy(btn, false, "刷新中…", "刷新资料");
                        toastErr(a, err);
                    }
                    return;
                }
                Ui.toast(a, "资料已刷新");
                host.refreshMe();
            }
        });
    }

    private static void confirmLogout(final Activity a, final Host host, final AccountStore.Profile p) {
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(a);
        final boolean accountSync = "account".equals(SyncClient.config(a).type);
        TextView msg = Ui.tv(a, "退出登录会立即停止当前播放，并彻底清除本机上的全部个人数据，包括：书架与导入的书籍、音乐及歌单、阅读/收听进度、书签、评论与集锦、收藏、偏好设置、云盘账号与 AI API Key 等，清除后无法恢复。\n\n"
                + "清除后，其他账号在本机登录也无法查看前号主的任何信息。"
                + (accountSync ? "云端同步数据仍保留在你的账号云端，同一账号重新登录并开启同步后可恢复进度、书签、历史与偏好（本地导入的书籍和音频文件不在云同步范围内）。" : "如需继续跨设备同步，请重新登录并开启同步。"), 13, Ui.TEXT_SOFT, false);
        msg.setLineSpacing(Ui.dp(a, 2), 1.35f);
        msg.setPadding(Ui.dp(a, 2), 0, Ui.dp(a, 2), Ui.dp(a, 6));
        box.addView(msg, Ui.lpMatchWrap());
        final TextView cancel = Ui.ghostBtn(a, "取消");
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissQuietly(holder[0]);
            }
        });
        final TextView ok = Ui.dangerBtn(a, "确认退出");
        ok.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setBusy(ok, true, "退出中…", "确认退出");
                cancel.setEnabled(false);
                cancel.setAlpha(0.55f);
                final Context app = a.getApplicationContext();
                runBg(a, new BgTask<Boolean>() {
                    @Override
                    public Boolean run() throws Exception {
                        AccountStore.logout(app);
                        return Boolean.TRUE;
                    }
                }, new UiDone<Boolean>() {
                    @Override
                    public void run(Boolean value, Throwable err) {
                        dismissQuietly(holder[0]);
                        restartAfterAccountWipe(a, "已退出登录，本机个人数据已清除");
                    }
                });
            }
        });
        LinearLayout.LayoutParams alp = Ui.lpMatchWrap();
        alp.topMargin = Ui.dp(a, 10);
        box.addView(Ui.sheetActions(a, cancel, ok), alp);
        holder[0] = Ui.bottomSheet(a, "退出登录", box);
    }

    // ================================================================== login / register / forgot password

    private static void showAuth(final Activity a, final Host host, final boolean registerMode, final Dialog parent) {
        openAuthUi(a, host);
    }

    private static void showAuth(final Activity a, final Host host, final boolean registerMode, final Dialog parent,
                                 String serverOverride, String prefillEmail, String notice) {
        openAuthUi(a, host);
    }

    private static void showEditProfile(final Activity a, final Host host, final AccountStore.Profile p, final Dialog parent) {
        dismissQuietly(parent);
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(a);
        final EditText eNick = Ui.edit(a, "昵称（1-30 个字符）", p.nickname, false);
        eNick.setFilters(new InputFilter[]{new InputFilter.LengthFilter(30)});
        box.addView(Ui.field(a, "昵称", eNick));
        final EditText eSig = Ui.edit(a, "个性签名（可选，最多 100 个字符）", p.signature, false);
        eSig.setFilters(new InputFilter[]{new InputFilter.LengthFilter(100)});
        box.addView(Ui.field(a, "签名", eSig));
        final TextView save = Ui.primaryBtn(a, "保存");
        save.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String nick = eNick.getText().toString().trim();
                final String sig = eSig.getText().toString().trim();
                if (nick.length() == 0) {
                    Ui.toast(a, "昵称不能为空");
                    return;
                }
                if (nick.length() > 30) {
                    Ui.toast(a, "昵称不能超过 30 个字符");
                    return;
                }
                if (sig.length() > 100) {
                    Ui.toast(a, "个性签名最多 100 个字符");
                    return;
                }
                setBusy(save, true, "保存中…", "保存");
                final Context app = a.getApplicationContext();
                runBg(a, new BgTask<AccountStore.Profile>() {
                    @Override
                    public AccountStore.Profile run() throws Exception {
                        return AccountStore.updateProfile(app, nick, sig);
                    }
                }, new UiDone<AccountStore.Profile>() {
                    @Override
                    public void run(AccountStore.Profile value, Throwable err) {
                        if (err != null) {
                            if (isExpired(err)) {
                                dismissQuietly(holder[0]);
                                Ui.toast(a, AccountStore.MSG_SESSION_EXPIRED);
                                host.refreshMe();
                            } else {
                                setBusy(save, false, "保存中…", "保存");
                                toastErr(a, err);
                            }
                            return;
                        }
                        dismissQuietly(holder[0]);
                        Ui.toast(a, "资料已更新");
                        host.refreshMe();
                    }
                });
            }
        });
        LinearLayout.LayoutParams lp = Ui.lpMatchWrap();
        lp.topMargin = Ui.dp(a, 8);
        box.addView(save, lp);
        holder[0] = Ui.bottomSheet(a, "编辑资料", box);
    }

    /**
     * After a successful login/register, do one full account sync (GET remote -> merge -> PUT)
     * in the background. This prevents a debounced local push on the new device from overwriting
     * cloud progress/bookmarks before the existing cloud copy has been merged in.
     */
    private static void runPostLoginAccountSync(final Activity a, final Host host, final Context app) {
        if (!"account".equals(SyncClient.config(app).type) || !SyncClient.configured(app)) {
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                final SyncClient.Result r;
                try {
                    r = SyncClient.sync(app);
                } catch (Throwable t) {
                    final String msg = errMsg(t);
                    a.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (!a.isFinishing() && !a.isDestroyed()) {
                                Ui.toast(a, "账号云同步失败：" + msg);
                            }
                        }
                    });
                    return;
                }
                a.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (a.isFinishing() || a.isDestroyed()) {
                            return;
                        }
                        if (r.ok) {
                            if (r.count > 0) {
                                Ui.toast(a, "已从账号云端同步 " + r.count + " 项");
                            }
                            host.refreshMe();
                        } else {
                            Ui.toast(a, "账号云同步失败：" + r.message);
                        }
                    }
                });
            }
        }, "nomi-account-sync-login").start();
    }

    // ================================================================== account management

    private static void showAccountManage(final Activity a, final Host host, final AccountStore.Profile p) {
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(a);
        String email = p.email == null || p.email.length() == 0 ? "未缓存邮箱" : p.email;
        TextView who = Ui.tv(a, "当前账号：" + displayName(p) + " · " + email, 12, Ui.MUTED, false);
        who.setPadding(Ui.dp(a, 2), 0, Ui.dp(a, 2), Ui.dp(a, 4));
        box.addView(who, Ui.lpMatchWrap());
        TextView sv = Ui.tv(a, "账号服务：诺眠官方", 11, Ui.FAINT, false);
        sv.setPadding(Ui.dp(a, 2), 0, Ui.dp(a, 2), Ui.dp(a, 12));
        box.addView(sv, Ui.lpMatchWrap());

        TextView syncRow = Ui.optionRow(a, "同步与备份（云同步 / WebDAV / 导出恢复）", false, false);
        syncRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissQuietly(holder[0]);
                showSync(a, host);
            }
        });
        box.addView(syncRow);

        TextView dev = Ui.optionRow(a, "登录设备", false, false);
        dev.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showDevices(a, host, holder[0]);
            }
        });
        box.addView(dev);

        TextView pref = Ui.optionRow(a, "内容偏好", false, false);
        pref.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showPortrait(a, host, holder[0]);
            }
        });
        box.addView(pref);

        TextView mail = Ui.optionRow(a, "更换邮箱", false, false);
        mail.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showChangeEmail(a, host, p, holder[0]);
            }
        });
        box.addView(mail);

        TextView logoutRow = Ui.optionRow(a, "退出登录（清除本机个人数据）", false, true);
        logoutRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissQuietly(holder[0]);
                confirmLogout(a, host, p);
            }
        });
        box.addView(logoutRow);

        TextView del = Ui.optionRow(a, "注销账号（永久删除云端数据）", false, true);
        del.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showDeleteAccount(a, host, p, holder[0]);
            }
        });
        box.addView(del);

        TextView close = Ui.ghostBtn(a, "关闭");
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissQuietly(holder[0]);
            }
        });
        LinearLayout.LayoutParams clp = Ui.lpMatchWrap();
        clp.topMargin = Ui.dp(a, 6);
        box.addView(close, clp);
        holder[0] = Ui.bottomSheet(a, "账号管理", box);
    }

    private static void showDevices(final Activity a, final Host host, final Dialog parent) {
        dismissQuietly(parent);
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(a);
        TextView tip = Ui.tv(a, "一个账号最多同时登录 3 台设备。同一台手机重新登录或覆盖安装会识别为同一设备（设备 ID 由本机稳定生成）；额度已满时，新设备登录会自动下线最早登录的旧设备，也可在下方手动移除。", 12, Ui.MUTED, false);
        tip.setLineSpacing(Ui.dp(a, 2), 1.35f);
        tip.setPadding(Ui.dp(a, 2), 0, Ui.dp(a, 2), Ui.dp(a, 10));
        box.addView(tip, Ui.lpMatchWrap());
        final LinearLayout list = Ui.col(a);
        box.addView(list, Ui.lpMatchWrap());
        final TextView close = Ui.ghostBtn(a, "关闭");
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissQuietly(holder[0]);
            }
        });
        LinearLayout.LayoutParams clp = Ui.lpMatchWrap();
        clp.topMargin = Ui.dp(a, 8);
        box.addView(close, clp);
        final Runnable[] reload = new Runnable[1];
        reload[0] = new Runnable() {
            @Override
            public void run() {
                list.removeAllViews();
                list.addView(Ui.tv(a, "正在加载登录设备…", 12, Ui.MUTED, false));
                final Context app = a.getApplicationContext();
                runBg(a, new BgTask<List<AccountStore.Device>>() {
                    @Override
                    public List<AccountStore.Device> run() throws Exception {
                        return AccountStore.listDevices(app);
                    }
                }, new UiDone<List<AccountStore.Device>>() {
                    @Override
                    public void run(final List<AccountStore.Device> devs, Throwable err) {
                        list.removeAllViews();
                        if (err != null) {
                            if (isExpired(err)) {
                                dismissQuietly(holder[0]);
                                Ui.toast(a, AccountStore.MSG_SESSION_EXPIRED);
                                if (host != null) {
                                    host.refreshMe();
                                }
                                return;
                            }
                            list.addView(Ui.tv(a, errMsg(err), 12, Ui.DANGER, false));
                            return;
                        }
                        if (devs == null || devs.isEmpty()) {
                            list.addView(Ui.tv(a, "暂无设备记录", 12, Ui.MUTED, false));
                            return;
                        }
                        for (int i = 0; i < devs.size(); i++) {
                            final AccountStore.Device d = devs.get(i);
                            LinearLayout row = Ui.row(a);
                            row.setPadding(0, Ui.dp(a, 8), 0, Ui.dp(a, 8));
                            LinearLayout info = Ui.col(a);
                            info.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                            String dname = d.name == null || d.name.length() == 0 ? "未知设备" : d.name;
                            info.addView(Ui.tv(a, dname + (d.current ? " · 当前设备" : "") + (d.active ? "" : " · 已失效"), 13, Ui.TEXT, true));
                            String last = d.lastSeen > 0 ? new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(new Date(d.lastSeen)) : "—";
                            String devIdShort = AccountStore.shortDeviceId(d.deviceId);
                            info.addView(Ui.tv(a, (devIdShort.length() > 0 ? "设备 ID " + devIdShort + " · " : "") + "最近活跃 " + last, 11, Ui.MUTED, false));
                            row.addView(info);
                            if (!d.current && d.active) {
                                final TextView rm = Ui.ghostBtn(a, "移除");
                                rm.setTextSize(12);
                                rm.setPadding(Ui.dp(a, 12), Ui.dp(a, 6), Ui.dp(a, 12), Ui.dp(a, 6));
                                rm.setOnClickListener(new View.OnClickListener() {
                                    @Override
                                    public void onClick(View v) {
                                        rm.setEnabled(false);
                                        final Context app2 = a.getApplicationContext();
                                        runBg(a, new BgTask<Boolean>() {
                                            @Override
                                            public Boolean run() throws Exception {
                                                AccountStore.removeDevice(app2, d.deviceId);
                                                return Boolean.TRUE;
                                            }
                                        }, new UiDone<Boolean>() {
                                            @Override
                                            public void run(Boolean value, Throwable e2) {
                                                if (e2 != null) {
                                                    rm.setEnabled(true);
                                                    toastErr(a, e2);
                                                    if (isExpired(e2) && host != null) {
                                                        host.refreshMe();
                                                    }
                                                    return;
                                                }
                                                Ui.toast(a, "已移除该设备，它需要重新验证码登录");
                                                reload[0].run();
                                            }
                                        });
                                    }
                                });
                                row.addView(rm);
                            }
                            list.addView(row, Ui.lpMatchWrap());
                            if (i < devs.size() - 1) {
                                View line = new View(a);
                                line.setBackgroundColor(Ui.STROKE);
                                list.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(a, 0.6f))));
                            }
                        }
                    }
                });
            }
        };
        holder[0] = Ui.bottomSheet(a, "登录设备", box);
        reload[0].run();
    }

    // ------------------------------------------------------------ preference portrait

    private static JSONArray splitTags(String raw) {
        JSONArray arr = new JSONArray();
        if (raw == null) {
            return arr;
        }
        String[] parts = raw.split("[,，、;；\\n]+");
        for (int i = 0; i < parts.length && arr.length() < 16; i++) {
            String t = parts[i].trim();
            if (t.length() == 0) {
                continue;
            }
            if (t.length() > 24) {
                t = t.substring(0, 24);
            }
            arr.put(t);
        }
        return arr;
    }

    private static String joinTags(JSONObject o, String key) {
        if (o == null) {
            return "";
        }
        JSONArray arr = o.optJSONArray(key);
        if (arr == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length(); i++) {
            String t = arr.optString(i, "");
            if (t.length() == 0) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append("、");
            }
            sb.append(t);
        }
        return sb.toString();
    }

    private static void showPortrait(final Activity a, final Host host, final Dialog parent) {
        dismissQuietly(parent);
        final Context app = a.getApplicationContext();
        runBg(a, new BgTask<JSONObject>() {
            @Override
            public JSONObject run() throws Exception {
                return AccountStore.getPortrait(app);
            }
        }, new UiDone<JSONObject>() {
            @Override
            public void run(JSONObject value, Throwable err) {
                if (err != null) {
                    if (isExpired(err)) {
                        Ui.toast(a, AccountStore.MSG_SESSION_EXPIRED);
                        if (host != null) {
                            host.refreshMe();
                        }
                    } else {
                        toastErr(a, err);
                    }
                    return;
                }
                showPortraitEditor(a, host, value == null ? new JSONObject() : value);
            }
        });
    }

    private static void showPortraitEditor(final Activity a, final MeTab.Host host, final JSONObject cur) {
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(a);
        TextView tip = Ui.tv(a, "这些偏好只用于给 AI 推荐内容与改进服务：只收集标签和你的主动反馈，不包含书籍正文、书签内容或界面素材。可随时修改或清空。", 12, Ui.MUTED, false);
        tip.setLineSpacing(Ui.dp(a, 2), 1.35f);
        tip.setPadding(Ui.dp(a, 2), 0, Ui.dp(a, 2), Ui.dp(a, 10));
        box.addView(tip, Ui.lpMatchWrap());

        final EditText eGenres = Ui.edit(a, "如：悬疑、科幻、历史（用顿号或逗号分隔）", joinTags(cur, "genres"), false);
        box.addView(Ui.field(a, "喜欢的内容类型", eGenres));
        final EditText eThemes = Ui.edit(a, "如：成长、治愈、职场", joinTags(cur, "themes"), false);
        box.addView(Ui.field(a, "喜欢的主题", eThemes));
        final EditText eMoods = Ui.edit(a, "如：安静、放松、睡前", joinTags(cur, "moods"), false);
        box.addView(Ui.field(a, "偏好的情绪 / 氛围", eMoods));
        final EditText eTimes = Ui.edit(a, "如：睡前、通勤、午休", joinTags(cur, "listenTimes"), false);
        box.addView(Ui.field(a, "常听时段", eTimes));
        final EditText eOcc = Ui.edit(a, "如：学生、上班族（可选）", cur.optString("occupation", ""), false);
        eOcc.setFilters(new InputFilter[]{new InputFilter.LengthFilter(200)});
        box.addView(Ui.field(a, "职业 / 身份", eOcc));
        final EditText eVoice = Ui.edit(a, "如：云深、温柔的男声（可选）", cur.optString("aiVoicePref", ""), false);
        eVoice.setFilters(new InputFilter[]{new InputFilter.LengthFilter(200)});
        box.addView(Ui.field(a, "偏好的 AI / TTS 声线", eVoice));
        final EditText eFb = Ui.edit(a, "想对推荐说的话、希望改进的地方（可选）", cur.optString("feedback", ""), false);
        eFb.setFilters(new InputFilter[]{new InputFilter.LengthFilter(200)});
        box.addView(Ui.field(a, "反馈与期望", eFb));

        final android.widget.CheckBox cbRec = new android.widget.CheckBox(a);
        cbRec.setText("允许基于这些偏好为我做 AI 内容推荐");
        cbRec.setTextSize(12.5f);
        cbRec.setTextColor(Ui.TEXT_SOFT);
        cbRec.setChecked(cur.optBoolean("allowRecommendations", true));
        box.addView(cbRec, Ui.lpMatchWrap());

        final android.widget.CheckBox cbStats = new android.widget.CheckBox(a);
        cbStats.setText("允许收集匿名使用统计，用于改进服务");
        cbStats.setTextSize(12.5f);
        cbStats.setTextColor(Ui.TEXT_SOFT);
        cbStats.setChecked(cur.optBoolean("allowAnonymousAnalytics", true));
        box.addView(cbStats, Ui.lpMatchWrap());

        final TextView go = Ui.primaryBtn(a, "保存内容偏好");
        LinearLayout.LayoutParams glp = Ui.lpMatchWrap();
        glp.topMargin = Ui.dp(a, 8);
        go.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                JSONObject body = new JSONObject();
                try {
                    body.put("genres", splitTags(eGenres.getText().toString()));
                    body.put("themes", splitTags(eThemes.getText().toString()));
                    body.put("moods", splitTags(eMoods.getText().toString()));
                    body.put("listenTimes", splitTags(eTimes.getText().toString()));
                    body.put("occupation", eOcc.getText().toString().trim());
                    body.put("aiVoicePref", eVoice.getText().toString().trim());
                    body.put("feedback", eFb.getText().toString().trim());
                    body.put("allowRecommendations", cbRec.isChecked());
                    body.put("allowAnonymousAnalytics", cbStats.isChecked());
                } catch (Throwable t) {
                    Ui.toast(a, "保存失败，请重试");
                    return;
                }
                setBusy(go, true, "保存中…", "保存内容偏好");
                final Context app = a.getApplicationContext();
                runBg(a, new BgTask<JSONObject>() {
                    @Override
                    public JSONObject run() throws Exception {
                        return AccountStore.savePortrait(app, body);
                    }
                }, new UiDone<JSONObject>() {
                    @Override
                    public void run(JSONObject value, Throwable err) {
                        if (err != null) {
                            setBusy(go, false, "保存中…", "保存内容偏好");
                            if (isExpired(err)) {
                                dismissQuietly(holder[0]);
                                Ui.toast(a, AccountStore.MSG_SESSION_EXPIRED);
                                if (host != null) {
                                    host.refreshMe();
                                }
                            } else {
                                toastErr(a, err);
                            }
                            return;
                        }
                        dismissQuietly(holder[0]);
                        Ui.toast(a, "内容偏好已保存，感谢你帮助诺眠变得更好");
                    }
                });
            }
        });
        box.addView(go, glp);

        TextView close = Ui.ghostBtn(a, "取消");
        LinearLayout.LayoutParams clp = Ui.lpMatchWrap();
        clp.topMargin = Ui.dp(a, 8);
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissQuietly(holder[0]);
            }
        });
        box.addView(close, clp);
        holder[0] = Ui.bottomSheet(a, "内容偏好", box);
    }

    private static void showChangeEmail(final Activity a, final Host host, final AccountStore.Profile p, final Dialog parent) {
        dismissQuietly(parent);
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(a);
        String email = p.email == null || p.email.length() == 0 ? "未缓存邮箱" : p.email;
        TextView cur = Ui.tv(a, "当前邮箱：" + email, 12, Ui.MUTED, false);
        cur.setPadding(Ui.dp(a, 2), 0, Ui.dp(a, 2), Ui.dp(a, 12));
        box.addView(cur, Ui.lpMatchWrap());

        final EditText eMail = Ui.edit(a, "新邮箱地址", "", false);
        eMail.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        box.addView(Ui.field(a, "新邮箱", eMail));

        final EditText eCode = Ui.edit(a, "6 位数字验证码", "", false);
        eCode.setInputType(InputType.TYPE_CLASS_NUMBER);
        eCode.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
        final CodeButton cb = new CodeButton(a, "获取验证码");
        box.addView(codeField(a, eCode, cb));

        TextView note = Ui.tv(a, "验证码将发送至新邮箱；验证通过后，登录邮箱即更换为新邮箱。", 11, Ui.MUTED, false);
        note.setLineSpacing(Ui.dp(a, 2), 1.3f);
        note.setPadding(Ui.dp(a, 2), 0, Ui.dp(a, 2), Ui.dp(a, 8));
        box.addView(note, Ui.lpMatchWrap());

        cb.btn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String mail = eMail.getText().toString().trim();
                if (!validateEmailForUi(a, mail)) {
                    return;
                }
                if (mail.equalsIgnoreCase(p.email == null ? "" : p.email.trim())) {
                    Ui.toast(a, "新邮箱不能与当前邮箱相同");
                    return;
                }
                cb.setBusy(true);
                final Context app = a.getApplicationContext();
                runBg(a, new BgTask<AccountStore.CodeResult>() {
                    @Override
                    public AccountStore.CodeResult run() throws Exception {
                        return AccountStore.sendEmailCode(app, mail, AccountStore.PURPOSE_CHANGE_EMAIL);
                    }
                }, new UiDone<AccountStore.CodeResult>() {
                    @Override
                    public void run(AccountStore.CodeResult value, Throwable err) {
                        if (err != null) {
                            cb.setBusy(false);
                            if (isExpired(err)) {
                                dismissQuietly(holder[0]);
                                Ui.toast(a, AccountStore.MSG_SESSION_EXPIRED);
                                host.refreshMe();
                            } else {
                                toastErr(a, err);
                            }
                            return;
                        }
                        afterCodeSent(a, cb, eCode, value);
                    }
                });
            }
        });

        final TextView go = Ui.primaryBtn(a, "确认更换邮箱");
        LinearLayout.LayoutParams glp = Ui.lpMatchWrap();
        glp.topMargin = Ui.dp(a, 6);
        go.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String mail = eMail.getText().toString().trim();
                final String cd = eCode.getText().toString().trim();
                if (!validateEmailForUi(a, mail)) {
                    return;
                }
                if (mail.equalsIgnoreCase(p.email == null ? "" : p.email.trim())) {
                    Ui.toast(a, "新邮箱不能与当前邮箱相同");
                    return;
                }
                if (!CODE_PATTERN.matcher(cd).matches()) {
                    Ui.toast(a, "请输入 6 位数字验证码");
                    return;
                }
                setBusy(go, true, "提交中…", "确认更换邮箱");
                final Context app = a.getApplicationContext();
                runBg(a, new BgTask<AccountStore.Profile>() {
                    @Override
                    public AccountStore.Profile run() throws Exception {
                        return AccountStore.changeEmail(app, mail, cd);
                    }
                }, new UiDone<AccountStore.Profile>() {
                    @Override
                    public void run(AccountStore.Profile value, Throwable err) {
                        if (err != null) {
                            if (isExpired(err)) {
                                dismissQuietly(holder[0]);
                                Ui.toast(a, AccountStore.MSG_SESSION_EXPIRED);
                                host.refreshMe();
                            } else {
                                setBusy(go, false, "提交中…", "确认更换邮箱");
                                toastErr(a, err);
                            }
                            return;
                        }
                        dismissQuietly(holder[0]);
                        Ui.toast(a, "邮箱已更换为 " + (value == null || value.email == null || value.email.length() == 0 ? mail : value.email));
                        host.refreshMe();
                    }
                });
            }
        });
        box.addView(go, glp);
        holder[0] = Ui.bottomSheet(a, "更换邮箱", box);
    }

    private static void showDeleteAccount(final Activity a, final Host host, final AccountStore.Profile p, final Dialog parent) {
        dismissQuietly(parent);
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(a);

        TextView warn = Ui.tv(a, "注销账号后，云端账号、全部登录会话与云端同步数据将被永久删除，无法恢复。本机书架、阅读进度、书签与设置不受影响。", 12, Ui.DANGER, false);
        warn.setLineSpacing(Ui.dp(a, 2), 1.35f);
        warn.setBackground(Ui.bg(Ui.DANGER_SOFT, 12, a));
        warn.setPadding(Ui.dp(a, 12), Ui.dp(a, 10), Ui.dp(a, 12), Ui.dp(a, 10));
        box.addView(warn, Ui.lpMatchWrap());

        final EditText eCode = Ui.edit(a, "6 位数字验证码", "", false);
        eCode.setInputType(InputType.TYPE_CLASS_NUMBER);
        eCode.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
        final CodeButton cb = new CodeButton(a, "获取验证码");
        box.addView(codeField(a, eCode, cb));

        String email = p.email == null || p.email.length() == 0 ? "（未缓存）" : p.email;
        TextView note = Ui.tv(a, "验证码将发送至当前账号邮箱：" + email + "，10 分钟内有效。", 11, Ui.MUTED, false);
        note.setLineSpacing(Ui.dp(a, 2), 1.3f);
        note.setPadding(Ui.dp(a, 2), 0, Ui.dp(a, 2), Ui.dp(a, 8));
        box.addView(note, Ui.lpMatchWrap());

        cb.btn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String mail = p.email == null ? "" : p.email.trim();
                if (mail.length() == 0) {
                    Ui.toast(a, "未缓存当前邮箱，请先返回并刷新资料");
                    return;
                }
                cb.setBusy(true);
                final Context app = a.getApplicationContext();
                runBg(a, new BgTask<AccountStore.CodeResult>() {
                    @Override
                    public AccountStore.CodeResult run() throws Exception {
                        return AccountStore.sendEmailCode(app, mail, AccountStore.PURPOSE_DELETE);
                    }
                }, new UiDone<AccountStore.CodeResult>() {
                    @Override
                    public void run(AccountStore.CodeResult value, Throwable err) {
                        if (err != null) {
                            cb.setBusy(false);
                            if (isExpired(err)) {
                                dismissQuietly(holder[0]);
                                Ui.toast(a, AccountStore.MSG_SESSION_EXPIRED);
                                host.refreshMe();
                            } else {
                                toastErr(a, err);
                            }
                            return;
                        }
                        afterCodeSent(a, cb, eCode, value);
                    }
                });
            }
        });

        final TextView go = Ui.dangerBtn(a, "永久注销账号");
        LinearLayout.LayoutParams glp = Ui.lpMatchWrap();
        glp.topMargin = Ui.dp(a, 6);
        go.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String cd = eCode.getText().toString().trim();
                if (!CODE_PATTERN.matcher(cd).matches()) {
                    Ui.toast(a, "请输入 6 位数字验证码");
                    return;
                }
                // Final confirmation sheet layered above this one.
                final Dialog[] confirmHolder = new Dialog[1];
                LinearLayout cbox = Ui.col(a);
                String emailText = p.email == null || p.email.length() == 0 ? "当前账号" : p.email;
                TextView ct = Ui.tv(a, "此操作不可恢复。将永久删除账号 " + emailText + " 及其云端同步数据，并同时清除本机上的全部个人数据（书架、导入的书籍与音频、进度、书签、评论/集锦、偏好、云盘与 AI 配置等）。", 13, Ui.TEXT_SOFT, false);
                ct.setLineSpacing(Ui.dp(a, 2), 1.35f);
                ct.setPadding(Ui.dp(a, 2), 0, Ui.dp(a, 2), Ui.dp(a, 6));
                cbox.addView(ct, Ui.lpMatchWrap());
                final TextView confirm = Ui.dangerBtn(a, "确认永久删除");
                confirm.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v2) {
                        setBusy(go, true, "注销中…", "永久注销账号");
                        confirm.setEnabled(false);
                        confirm.setAlpha(0.55f);
                        final Context app = a.getApplicationContext();
                        runBg(a, new BgTask<Boolean>() {
                            @Override
                            public Boolean run() throws Exception {
                                AccountStore.deleteAccount(app, cd);
                                return Boolean.TRUE;
                            }
                        }, new UiDone<Boolean>() {
                            @Override
                            public void run(Boolean value, Throwable err) {
                                dismissQuietly(confirmHolder[0]);
                                if (err != null) {
                                    if (isExpired(err)) {
                                        dismissQuietly(holder[0]);
                                        Ui.toast(a, AccountStore.MSG_SESSION_EXPIRED);
                                        host.refreshMe();
                                    } else {
                                        setBusy(go, false, "注销中…", "永久注销账号");
                                        toastErr(a, err);
                                    }
                                    return;
                                }
                                dismissQuietly(holder[0]);
                                restartAfterAccountWipe(a, "账号已注销，云端与本机个人数据已删除");
                            }
                        });
                    }
                });
                TextView cancel = Ui.ghostBtn(a, "取消");
                cancel.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v2) {
                        dismissQuietly(confirmHolder[0]);
                    }
                });
                LinearLayout.LayoutParams calp = Ui.lpMatchWrap();
                calp.topMargin = Ui.dp(a, 8);
                cbox.addView(Ui.sheetActions(a, cancel, confirm), calp);
                confirmHolder[0] = Ui.bottomSheet(a, "再次确认注销账号", cbox);
            }
        });
        box.addView(go, glp);
        holder[0] = Ui.bottomSheet(a, "注销账号", box);
    }

    // ================================================================== bookmarks

    private static void showBookmarks(final Activity a, final Host host) {
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(a);
        List<Bookmarks.Bookmark> list = Bookmarks.list(a);
        if (list.isEmpty()) {
            TextView empty = Ui.tv(a, "还没有书签。\n阅读时点右上角「书签」或长按段落，播放时在播放控制台的「书签」里添加——之后可以在这里一键回到那一刻。", 13, Ui.MUTED, false);
            empty.setLineSpacing(Ui.dp(a, 3), 1.35f);
            empty.setPadding(Ui.dp(a, 2), Ui.dp(a, 4), Ui.dp(a, 2), Ui.dp(a, 8));
            box.addView(empty, Ui.lpMatchWrap());
        } else {
            SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA);
            for (int i = 0; i < list.size(); i++) {
                final Bookmarks.Bookmark bm = list.get(i);
                LinearLayout card = UiKit.card(a, Ui.SURFACE2, 16);
                card.setPadding(Ui.dp(a, 14), Ui.dp(a, 12), Ui.dp(a, 14), Ui.dp(a, 12));
                LinearLayout.LayoutParams clp = Ui.lpMatchWrap();
                clp.bottomMargin = Ui.dp(a, 8);
                card.setLayoutParams(clp);
                String bt = bm.bookTitle == null || bm.bookTitle.length() == 0 ? "未知书籍" : bm.bookTitle;
                card.addView(Ui.tv(a, "《" + bt + "》", 13, Ui.ACCENT, true));
                TextView snip = Ui.tv(a, bm.text == null || bm.text.length() == 0 ? "（无片段）" : bm.text, 13, Ui.TEXT, false);
                snip.setMaxLines(2);
                snip.setEllipsize(TextUtils.TruncateAt.END);
                snip.setPadding(0, Ui.dp(a, 5), 0, 0);
                card.addView(snip, Ui.lpMatchWrap());
                card.addView(Ui.tv(a, "第 " + (bm.chapter + 1) + " 章 · 第 " + (bm.seg + 1) + " 段 · " + fmt.format(new Date(bm.createdAt)), 11, Ui.MUTED, false));
                card.setClickable(true);
                card.setFocusable(true);
                card.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showBookmarkActions(a, host, bm, holder[0]);
                    }
                });
                box.addView(card);
            }
            TextView clear = Ui.dangerBtn(a, "清空全部书签");
            LinearLayout.LayoutParams xlp = Ui.lpMatchWrap();
            xlp.topMargin = Ui.dp(a, 8);
            clear.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Bookmarks.clear(a);
                    SyncClient.schedulePush(a);
                    if (holder[0] != null) {
                        holder[0].dismiss();
                    }
                    Ui.toast(a, "已清空书签");
                    host.refreshMe();
                }
            });
            box.addView(clear, xlp);
        }
        holder[0] = Ui.bottomSheet(a, "记忆书签 · " + list.size() + " 条", box);
    }

    private static void showBookmarkActions(final Activity a, final Host host, final Bookmarks.Bookmark bm, final Dialog parent) {
        if (parent != null) {
            try {
                parent.dismiss();
            } catch (Throwable ignored) {
            }
        }
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(a);
        String bt = bm.bookTitle == null || bm.bookTitle.length() == 0 ? "未知书籍" : bm.bookTitle;
        TextView head = Ui.serif(a, "《" + bt + "》", 17, Ui.TEXT, true);
        head.setPadding(Ui.dp(a, 2), 0, Ui.dp(a, 2), Ui.dp(a, 4));
        box.addView(head);
        TextView meta = Ui.tv(a, "第 " + (bm.chapter + 1) + " 章 · 第 " + (bm.seg + 1) + " 段", 12, Ui.MUTED, false);
        meta.setPadding(Ui.dp(a, 2), 0, Ui.dp(a, 2), Ui.dp(a, 12));
        box.addView(meta);

        TextView listen = Ui.optionRow(a, "定位收听（从这一段开始播放）", false, false);
        listen.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (holder[0] != null) {
                    holder[0].dismiss();
                }
                host.startListening(bm.bookId, bm.chapter, bm.seg);
            }
        });
        box.addView(listen);

        TextView read = Ui.optionRow(a, "打开阅读（跳到这一段）", false, false);
        read.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (holder[0] != null) {
                    holder[0].dismiss();
                }
                host.openReader(bm.bookId, bm.chapter, bm.seg);
            }
        });
        box.addView(read);

        TextView del = Ui.optionRow(a, "删除书签", false, true);
        del.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Bookmarks.remove(a, bm.id);
                SyncClient.schedulePush(a);
                if (holder[0] != null) {
                    holder[0].dismiss();
                }
                Ui.toast(a, "已删除书签");
                host.refreshMe();
            }
        });
        box.addView(del);
        holder[0] = Ui.bottomSheet(a, "书签操作", box);
    }

    // ================================================================== history

    private static void showHistory(final Activity a, final Host host) {
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(a);
        List<History.Entry> list = History.list(a);
        if (list.isEmpty()) {
            TextView empty = Ui.tv(a, "还没有阅读或收听记录。\n打开一本书阅读，或在播放控制台开始听书，足迹就会出现在这里。", 13, Ui.MUTED, false);
            empty.setLineSpacing(Ui.dp(a, 3), 1.35f);
            empty.setPadding(Ui.dp(a, 2), Ui.dp(a, 4), Ui.dp(a, 2), Ui.dp(a, 8));
            box.addView(empty, Ui.lpMatchWrap());
        } else {
            SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA);
            for (int i = 0; i < list.size(); i++) {
                final History.Entry e = list.get(i);
                LinearLayout card = UiKit.card(a, Ui.SURFACE2, 16);
                card.setPadding(Ui.dp(a, 14), Ui.dp(a, 11), Ui.dp(a, 14), Ui.dp(a, 11));
                LinearLayout.LayoutParams clp = Ui.lpMatchWrap();
                clp.bottomMargin = Ui.dp(a, 8);
                card.setLayoutParams(clp);
                LinearLayout top = Ui.row(a);
                boolean isListen = "listen".equals(e.type);
                TextView tag = new TextView(a);
                tag.setText(isListen ? "听书" : "阅读");
                tag.setTextSize(11);
                tag.setTypeface(Ui.SANS_BOLD);
                tag.setTextColor(isListen ? Ui.ACCENT : Ui.ACCENT2);
                tag.setBackground(Ui.bg(isListen ? Ui.ACCENT_SOFT : Ui.ACCENT2_SOFT, 999, a));
                tag.setPadding(Ui.dp(a, 9), Ui.dp(a, 3), Ui.dp(a, 9), Ui.dp(a, 3));
                top.addView(tag);
                TextView name = Ui.tv(a, "《" + (e.bookTitle == null || e.bookTitle.length() == 0 ? "未命名" : e.bookTitle) + "》", 14, Ui.TEXT, true);
                name.setSingleLine(true);
                name.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                nlp.leftMargin = Ui.dp(a, 8);
                top.addView(name, nlp);
                card.addView(top, Ui.lpMatchWrap());
                String ct = e.chapterTitle == null || e.chapterTitle.length() == 0 ? "" : e.chapterTitle + " · ";
                card.addView(Ui.tv(a, "第 " + (e.chapter + 1) + " 章 · " + ct + fmt.format(new Date(e.at)), 11, Ui.MUTED, false));
                card.setClickable(true);
                card.setFocusable(true);
                card.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (holder[0] != null) {
                            holder[0].dismiss();
                        }
                        if ("listen".equals(e.type)) {
                            host.startListening(e.bookId, e.chapter, e.seg);
                        } else {
                            host.openReader(e.bookId, e.chapter, e.seg);
                        }
                    }
                });
                box.addView(card);
            }
            TextView clear = Ui.dangerBtn(a, "清空浏览记录");
            LinearLayout.LayoutParams xlp = Ui.lpMatchWrap();
            xlp.topMargin = Ui.dp(a, 8);
            clear.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    History.clear(a);
                    SyncClient.schedulePush(a);
                    if (holder[0] != null) {
                        holder[0].dismiss();
                    }
                    Ui.toast(a, "已清空浏览记录");
                    host.refreshMe();
                }
            });
            box.addView(clear, xlp);
        }
        holder[0] = Ui.bottomSheet(a, "浏览记录 · " + list.size() + " 条", box);
    }

    // ================================================================== sync & backup

    private static SyncClient.Config readSyncConfig(Activity a, String type, EditText eDavUrl, EditText eUser, EditText ePass,
                                                    EditText ePath, EditText eHttpUrl, EditText eToken) {
        SyncClient.Config nc = SyncClient.config(a);
        nc.type = type;
        if ("webdav".equals(type)) {
            nc.url = eDavUrl.getText().toString();
            nc.username = eUser.getText().toString();
            nc.password = ePass.getText().toString();
            nc.remotePath = ePath.getText().toString();
        } else if ("http".equals(type)) {
            nc.url = eHttpUrl.getText().toString();
            nc.token = eToken.getText().toString();
        } else if ("off".equals(type)) {
            nc.url = "";
        }
        // "account" uses AccountStore's server URL + session token, so WebDAV/HTTP fields stay untouched.
        return nc;
    }

    private static void showSync(final Activity a, final Host host) {
        final Dialog[] holder = new Dialog[1];
        final SyncClient.Config cfg = SyncClient.config(a);
        LinearLayout box = Ui.col(a);

        TextView intro = Ui.tv(a, "账号云同步使用你在「我的」登录的账号服务；也可以自备 WebDAV（如坚果云）或自定义 HTTP 端点。同步内容为书籍进度、书签、浏览记录与阅读偏好（JSON）；无论是否开启同步，本机数据始终保留在本机。", 12, Ui.MUTED, false);
        intro.setLineSpacing(Ui.dp(a, 2), 1.35f);
        intro.setPadding(Ui.dp(a, 2), 0, Ui.dp(a, 2), Ui.dp(a, 12));
        box.addView(intro, Ui.lpMatchWrap());

        String initType = cfg.type == null ? "" : cfg.type;
        if (!"account".equals(initType) && !"webdav".equals(initType) && !"http".equals(initType) && !"off".equals(initType)) {
            initType = "off";
        }
        final String[] typeSel = {initType};
        final boolean[] busy = {false};
        final String[] types = {"account", "webdav", "http", "off"};
        final String[] typeNames = {"账号云同步", "WebDAV", "自定义 HTTP", "关闭"};
        final TextView[] chips = new TextView[4];
        LinearLayout rowA = Ui.row(a);
        LinearLayout rowB = Ui.row(a);
        for (int i = 0; i < 4; i++) {
            chips[i] = UiKit.chip(a, typeNames[i], types[i].equals(typeSel[0]));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i % 2 == 1) {
                lp.leftMargin = Ui.dp(a, 7);
            }
            if (i < 2) {
                rowA.addView(chips[i], lp);
            } else {
                rowB.addView(chips[i], lp);
            }
        }
        box.addView(rowA, Ui.lpMatchWrap());
        LinearLayout.LayoutParams rowBlp = Ui.lpMatchWrap();
        rowBlp.topMargin = Ui.dp(a, 7);
        box.addView(rowB, rowBlp);

        // ---- account cloud sync panel
        final LinearLayout accBox = Ui.col(a);
        accBox.setBackground(Ui.bgStroke(Ui.SURFACE2, 16, Ui.STROKE, 1, a));
        accBox.setPadding(Ui.dp(a, 14), Ui.dp(a, 12), Ui.dp(a, 14), Ui.dp(a, 12));
        final AccountStore.Profile ap = AccountStore.current(a);
        if (ap.loggedIn) {
            accBox.addView(Ui.tv(a, "已登录账号：" + displayName(ap) + "（" + (ap.email == null || ap.email.length() == 0 ? "未缓存邮箱" : ap.email) + "）", 13, Ui.TEXT, true), Ui.lpMatchWrap());
            TextView st = Ui.tv(a, "账号服务：诺眠官方", 12, Ui.ACCENT2, false);
            st.setPadding(0, Ui.dp(a, 4), 0, Ui.dp(a, 6));
            accBox.addView(st, Ui.lpMatchWrap());
            TextView ex = Ui.tv(a, "开启后，书籍阅读进度、书签、浏览记录与阅读偏好（JSON）会同步到该账号服务；登录令牌仅用于访问此服务。退出登录会清除本机上的全部个人数据，其他账号登录后无法查看。", 11, Ui.MUTED, false);
            ex.setLineSpacing(Ui.dp(a, 2), 1.3f);
            accBox.addView(ex, Ui.lpMatchWrap());
            // v1.1.0: 「账号与同步」内也提供退出登录入口（退出即清除本机个人数据）
            TextView logoutAcc = Ui.dangerBtn(a, "退出登录");
            logoutAcc.setTextSize(13);
            logoutAcc.setPadding(Ui.dp(a, 14), Ui.dp(a, 9), Ui.dp(a, 14), Ui.dp(a, 9));
            LinearLayout.LayoutParams lalp = Ui.lpMatchWrap();
            lalp.topMargin = Ui.dp(a, 10);
            logoutAcc.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dismissQuietly(holder[0]);
                    confirmLogout(a, host, ap);
                }
            });
            accBox.addView(logoutAcc, lalp);
        } else if (ap.loggedIn) {
            TextView st = Ui.tv(a, "请先登录账号", 13, Ui.ACCENT, true);
            accBox.addView(st, Ui.lpMatchWrap());
            TextView ex = Ui.tv(a, "登录后即可开启账号云同步。", 11, Ui.MUTED, false);
            ex.setLineSpacing(Ui.dp(a, 2), 1.3f);
            ex.setPadding(0, Ui.dp(a, 4), 0, 0);
            accBox.addView(ex, Ui.lpMatchWrap());
        } else {
            TextView st = Ui.tv(a, "请先在「我的」登录账号", 13, Ui.ACCENT, true);
            accBox.addView(st, Ui.lpMatchWrap());
            TextView ex = Ui.tv(a, "登录后即可把书籍进度、书签、浏览记录与阅读偏好同步到账号云端；不登录也可以继续使用 WebDAV 或自定义 HTTP。", 11, Ui.MUTED, false);
            ex.setLineSpacing(Ui.dp(a, 2), 1.3f);
            ex.setPadding(0, Ui.dp(a, 4), 0, Ui.dp(a, 8));
            accBox.addView(ex, Ui.lpMatchWrap());
            TextView goLogin = Ui.ghostBtn(a, "去登录");
            goLogin.setTextSize(13);
            goLogin.setPadding(Ui.dp(a, 14), Ui.dp(a, 9), Ui.dp(a, 14), Ui.dp(a, 9));
            goLogin.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dismissQuietly(holder[0]);
                    openAuthUi(a, host);
                }
            });
            accBox.addView(goLogin, Ui.lpWrap());
        }
        LinearLayout.LayoutParams accLp = Ui.lpMatchWrap();
        accLp.topMargin = Ui.dp(a, 12);
        box.addView(accBox, accLp);

        // ---- WebDAV panel
        final LinearLayout davBox = Ui.col(a);
        final EditText eDavUrl = Ui.edit(a, "https://dav.jianguoyun.com/dav/", "webdav".equals(typeSel[0]) ? cfg.url : "", false);
        davBox.addView(Ui.field(a, "WebDAV 地址（目录以 / 结尾，或填写完整文件地址）", eDavUrl));
        final EditText eUser = Ui.edit(a, "WebDAV 用户名", "webdav".equals(typeSel[0]) ? cfg.username : "", false);
        davBox.addView(Ui.field(a, "用户名", eUser));
        final EditText ePass = Ui.edit(a, "WebDAV 密码 / 应用密码", "webdav".equals(typeSel[0]) ? cfg.password : "", false);
        ePass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        davBox.addView(Ui.field(a, "密码", ePass));
        final EditText ePath = Ui.edit(a, "nomi/sync.json", "webdav".equals(typeSel[0]) && cfg.remotePath != null && cfg.remotePath.length() > 0 ? cfg.remotePath : "nomi/sync.json", false);
        davBox.addView(Ui.field(a, "远程路径（地址以 / 结尾时追加）", ePath));
        LinearLayout.LayoutParams davLp = Ui.lpMatchWrap();
        davLp.topMargin = Ui.dp(a, 12);
        box.addView(davBox, davLp);

        // ---- custom HTTP panel
        final LinearLayout httpBox = Ui.col(a);
        final EditText eHttpUrl = Ui.edit(a, "https://example.com/nomi/sync.json", "http".equals(typeSel[0]) ? cfg.url : "", false);
        httpBox.addView(Ui.field(a, "HTTP 端点（GET 拉取，PUT 上传 JSON）", eHttpUrl));
        final EditText eToken = Ui.edit(a, "Bearer Token（可选）", "http".equals(typeSel[0]) ? cfg.token : "", false);
        httpBox.addView(Ui.field(a, "访问令牌", eToken));
        LinearLayout.LayoutParams httpLp = Ui.lpMatchWrap();
        httpLp.topMargin = Ui.dp(a, 12);
        box.addView(httpBox, httpLp);

        final TextView status = Ui.tv(a, "", 12, Ui.MUTED, false);
        status.setLineSpacing(Ui.dp(a, 2), 1.3f);
        status.setPadding(Ui.dp(a, 2), Ui.dp(a, 6), Ui.dp(a, 2), Ui.dp(a, 8));
        final Runnable updateStatus = new Runnable() {
            @Override
            public void run() {
                SyncClient.Config c2 = SyncClient.config(a);
                if (c2.lastSyncAt > 0) {
                    String time = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(new Date(c2.lastSyncAt));
                    status.setText("最近同步：" + time + (c2.lastStatus != null && c2.lastStatus.length() > 0 ? " · " + c2.lastStatus : ""));
                } else {
                    status.setText(c2.lastStatus != null && c2.lastStatus.length() > 0 ? c2.lastStatus : "尚未同步");
                }
            }
        };
        updateStatus.run();
        box.addView(status, Ui.lpMatchWrap());

        final TextView saveBtn = Ui.ghostBtn(a, "保存配置");
        final TextView syncBtn = Ui.primaryBtn(a, "立即同步");

        final Runnable applyType = new Runnable() {
            @Override
            public void run() {
                for (int i = 0; i < 4; i++) {
                    boolean sel = types[i].equals(typeSel[0]);
                    chips[i].setTypeface(sel ? Ui.SANS_BOLD : Ui.SANS);
                    chips[i].setTextColor(sel ? Ui.ON_ACCENT : Ui.TEXT_SOFT);
                    if (sel) {
                        chips[i].setBackground(Ui.bg(Ui.ACCENT, 999, a));
                    } else {
                        chips[i].setBackground(Ui.bgStroke(Ui.SURFACE2, 999, Ui.STROKE, 1, a));
                    }
                }
                accBox.setVisibility("account".equals(typeSel[0]) ? View.VISIBLE : View.GONE);
                davBox.setVisibility("webdav".equals(typeSel[0]) ? View.VISIBLE : View.GONE);
                httpBox.setVisibility("http".equals(typeSel[0]) ? View.VISIBLE : View.GONE);
                boolean on = !"off".equals(typeSel[0]) && !busy[0];
                syncBtn.setAlpha(on ? 1f : 0.45f);
                syncBtn.setEnabled(on);
                boolean saveOn = !busy[0];
                saveBtn.setAlpha(saveOn ? 1f : 0.45f);
                saveBtn.setEnabled(saveOn);
            }
        };
        for (int i = 0; i < 4; i++) {
            final int which = i;
            chips[i].setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (busy[0]) {
                        return;
                    }
                    if (!"off".equals(types[which]) && !isProActive(a)) {
                        showProLockDialog(a, "云端同步 / 第三方云盘", "云端同步和第三方云盘要养服务器，所以放进了 NOMI PRO；不赞助也能继续用本地阅读、听书和离线语音。");
                        return;
                    }
                    typeSel[0] = types[which];
                    applyType.run();
                }
            });
        }
        applyType.run();

        saveBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (busy[0]) {
                    return;
                }
                if (!"off".equals(typeSel[0]) && !isProActive(a)) {
                    showProLockDialog(a, "云端同步 / 第三方云盘", "云端同步和第三方云盘要养服务器，所以放进了 NOMI PRO；不赞助也能继续用本地阅读、听书和离线语音。");
                    return;
                }
                SyncClient.Config nc = readSyncConfig(a, typeSel[0], eDavUrl, eUser, ePass, ePath, eHttpUrl, eToken);
                SyncClient.saveConfig(a, nc);
                String tip;
                if ("off".equals(nc.type)) {
                    tip = "已关闭同步（数据仍只保存在本机）";
                } else if ("account".equals(nc.type)) {
                    tip = "已切换为账号云同步";
                } else {
                    tip = "同步配置已保存";
                }
                Ui.toast(a, tip);
                host.refreshMe();
            }
        });

        syncBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (busy[0]) {
                    return;
                }
                final String type = typeSel[0];
                if ("off".equals(type)) {
                    Ui.toast(a, "请先选择账号云同步、WebDAV 或自定义 HTTP");
                    return;
                }
                if (!isProActive(a)) {
                    showProLockDialog(a, "云端同步 / 第三方云盘", "云端同步和第三方云盘要养服务器，所以放进了 NOMI PRO；不赞助也能继续用本地阅读、听书和离线语音。");
                    return;
                }
                if ("account".equals(type)) {
                    if (!AccountStore.current(a).loggedIn) {
                        Ui.toast(a, "请先在「我的」登录账号");
                        return;
                    }
                }
                if ("webdav".equals(type) || "http".equals(type)) {
                    String urlText = ("webdav".equals(type) ? eDavUrl.getText().toString() : eHttpUrl.getText().toString()).trim();
                    if (urlText.length() == 0) {
                        Ui.toast(a, "请填写同步地址");
                        return;
                    }
                }
                SyncClient.Config nc = readSyncConfig(a, type, eDavUrl, eUser, ePass, ePath, eHttpUrl, eToken);
                SyncClient.saveConfig(a, nc);
                busy[0] = true;
                applyType.run();
                syncBtn.setText("同步中…");
                final Context app = a.getApplicationContext();
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        final SyncClient.Result r;
                        String msg;
                        boolean ok;
                        try {
                            r = SyncClient.sync(app);
                            ok = r.ok;
                            msg = r.message;
                        } catch (Throwable t) {
                            ok = false;
                            msg = errMsg(t);
                        }
                        final boolean fok = ok;
                        final String fmsg = msg;
                        a.runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                busy[0] = false;
                                syncBtn.setText("立即同步");
                                applyType.run();
                                updateStatus.run();
                                Ui.toast(a, (fok ? "同步完成：" : "同步失败：") + fmsg);
                                host.refreshMe();
                            }
                        });
                    }
                }, "nomi-sync-now").start();
            }
        });
        box.addView(Ui.sheetActions(a, saveBtn, syncBtn), Ui.lpMatchWrap());

        // local backup
        TextView bhead = Ui.tv(a, "本地备份文件", 13, Ui.ACCENT, true);
        bhead.setPadding(0, Ui.dp(a, 18), 0, Ui.dp(a, 6));
        box.addView(bhead);
        TextView bnote = Ui.tv(a, "导出为 JSON 文件，保存在本机应用目录；拷到另一台设备后可用「导入备份」恢复进度、书签与阅读偏好。备份文件不包含账号密码或登录令牌。", 11, Ui.MUTED, false);
        bnote.setLineSpacing(Ui.dp(a, 2), 1.3f);
        box.addView(bnote, Ui.lpMatchWrap());
        TextView exportBtn = Ui.ghostBtn(a, "导出备份");
        exportBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final Context app = a.getApplicationContext();
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        final File f = SyncClient.exportToFile(app);
                        a.runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                Ui.toast(a, f == null ? "导出失败：无法写入应用目录" : "已导出：" + f.getAbsolutePath());
                            }
                        });
                    }
                }, "nomi-backup-export").start();
            }
        });
        TextView importBtn = Ui.ghostBtn(a, "导入备份");
        importBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showBackupPicker(a, host, holder[0]);
            }
        });
        box.addView(Ui.sheetActions(a, exportBtn, importBtn), Ui.lpMatchWrap());

        TextView close = Ui.tv(a, "关闭", 13, Ui.MUTED, false);
        close.setGravity(Gravity.CENTER);
        close.setPadding(0, Ui.dp(a, 14), 0, Ui.dp(a, 2));
        close.setClickable(true);
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissQuietly(holder[0]);
                host.refreshMe();
            }
        });
        box.addView(close, Ui.lpMatchWrap());

        holder[0] = Ui.bottomSheet(a, "同步与备份", box);
    }

    private static void showBackupPicker(final Activity a, final Host host, final Dialog parent) {
        if (parent != null) {
            try {
                parent.dismiss();
            } catch (Throwable ignored) {
            }
        }
        final Dialog[] holder = new Dialog[1];
        final List<File> files = SyncClient.listBackups(a);
        LinearLayout box = Ui.col(a);
        if (files.isEmpty()) {
            TextView empty = Ui.tv(a, "还没有备份文件。先点「导出备份」生成一份，再回来导入。", 13, Ui.MUTED, false);
            empty.setPadding(Ui.dp(a, 2), Ui.dp(a, 4), Ui.dp(a, 2), Ui.dp(a, 8));
            box.addView(empty);
        } else {
            SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA);
            for (int i = 0; i < files.size(); i++) {
                final File f = files.get(i);
                String label = f.getName() + "\n" + fmt.format(new Date(f.lastModified())) + " · " + Math.max(1, f.length() / 1024) + " KB";
                TextView row = Ui.optionRow(a, label, false, false);
                row.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        final Context app = a.getApplicationContext();
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                String msg;
                                boolean ok;
                                int n = 0;
                                try {
                                    String text = SyncClient.readFile(f);
                                    n = SyncClient.importAll(app, text);
                                    ok = true;
                                    msg = "已导入 " + n + " 项";
                                } catch (Throwable t) {
                                    ok = false;
                                    msg = "导入失败：" + (t.getMessage() == null ? t.toString() : t.getMessage());
                                }
                                final boolean fok = ok;
                                final String fmsg = msg;
                                a.runOnUiThread(new Runnable() {
                                    @Override
                                    public void run() {
                                        Ui.toast(a, fmsg);
                                        if (fok && holder[0] != null) {
                                            holder[0].dismiss();
                                        }
                                        host.refreshMe();
                                    }
                                });
                            }
                        }, "nomi-backup-import").start();
                    }
                });
                box.addView(row);
            }
        }
        holder[0] = Ui.bottomSheet(a, "选择备份文件", box);
    }

    // ================================================================== share / about

    private static void shareApp(Activity a) {
        try {
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_SUBJECT, "诺眠 Nomi");
            i.putExtra(Intent.EXTRA_TEXT, "我在用诺眠 Nomi 听书——把整本书轻轻读进梦里。\n离线可用、无广告、开源：https://github.com/xinyuan-ai-China/nomi-reader");
            a.startActivity(Intent.createChooser(i, "分享诺眠"));
        } catch (Throwable t) {
            Ui.toast(a, "无法打开分享：" + t.getMessage());
        }
    }

    private static void dismissQuietly(Dialog d) {
        if (d != null) {
            try {
                d.dismiss();
            } catch (Throwable ignored) {
            }
        }
    }

    /** Copy the contact mailbox to the system clipboard and confirm with a toast. */
    private static void copyContactEmail(Activity a) {
        try {
            ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("诺眠 Nomi 联系邮箱", CONTACT_EMAIL));
            }
        } catch (Throwable ignored) {
        }
        Ui.toast(a, "邮箱已复制：" + CONTACT_EMAIL);
    }

    /** Rounded card row used inside the About sheet (icon tile + title/subtitle + chevron). */
    private static void addAboutRow(Activity a, LinearLayout parent, int topMarginDp, String glyph, String title, String sub, View.OnClickListener click) {
        LinearLayout row = Ui.row(a);
        row.setBackground(Ui.bgStroke(Ui.SURFACE2, 16, Ui.STROKE, 1, a));
        row.setPadding(Ui.dp(a, 12), Ui.dp(a, 11), Ui.dp(a, 10), Ui.dp(a, 11));
        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(click);
        String icKey = "chapters";
        if ("♡".equals(glyph)) {
            icKey = "heart";
        } else if ("§".equals(glyph)) {
            icKey = "chapters";
        } else if ("◈".equals(glyph)) {
            icKey = "shield";
        } else if ("!".equals(glyph)) {
            icKey = "sparkle";
        }
        FrameLayout icBox = new FrameLayout(a);
        icBox.setBackground(Ui.bg(Ui.BRAND_SOFT, 12, a));
        FrameLayout.LayoutParams iclp = new FrameLayout.LayoutParams(Ui.dp(a, 18), Ui.dp(a, 18));
        iclp.gravity = Gravity.CENTER;
        icBox.addView(Ui.icon(a, icKey, Ui.BRAND, 18), iclp);
        row.addView(icBox, new LinearLayout.LayoutParams(Ui.dp(a, 38), Ui.dp(a, 38)));
        LinearLayout col = Ui.col(a);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.leftMargin = Ui.dp(a, 12);
        col.setLayoutParams(clp);
        col.addView(Ui.tv(a, title, 14, Ui.TEXT, true));
        TextView st = Ui.tv(a, sub, 11, Ui.MUTED, false);
        st.setSingleLine(true);
        st.setEllipsize(TextUtils.TruncateAt.END);
        st.setPadding(0, Ui.dp(a, 3), 0, 0);
        col.addView(st);
        row.addView(col);
        row.addView(Ui.icon(a, "chev", Ui.FAINT, 16));
        LinearLayout.LayoutParams lp = Ui.lpMatchWrap();
        lp.topMargin = Ui.dp(a, topMarginDp);
        parent.addView(row, lp);
    }

    private static void showAbout(final Activity a) {
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(a);

        // ---- v5 hero：真实 App PNG 图标（禁止重绘）镶嵌在渐变月晕光环容器内
        LinearLayout hero = Ui.col(a);
        hero.setGravity(Gravity.CENTER_HORIZONTAL);
        FrameLayout halo = new FrameLayout(a);
        halo.setBackground(Ui.bgGradient(Ui.alpha(Ui.BRAND, 0.26f), Ui.alpha(Ui.GOLD, 0.22f), 22, a));
        halo.setPadding(Ui.dp(a, 5), Ui.dp(a, 5), Ui.dp(a, 5), Ui.dp(a, 5));
        ImageView moon = new ImageView(a);
        moon.setImageResource(R.drawable.ic_launcher);
        moon.setScaleType(ImageView.ScaleType.CENTER_CROP);
        moon.setContentDescription("诺眠应用图标");
        GradientDrawable moonBg = new GradientDrawable();
        moonBg.setCornerRadius(Ui.dp(a, 17));
        moon.setBackground(moonBg);
        moon.setClipToOutline(true);
        halo.addView(moon, new FrameLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(Ui.dp(a, 72), Ui.dp(a, 72));
        mlp.topMargin = Ui.dp(a, 2);
        hero.addView(halo, mlp);
        TextView brand = Ui.serif(a, "诺眠 · NOMI", 20, Ui.TEXT, true);
        brand.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams blp = Ui.lpMatchWrap();
        blp.topMargin = Ui.dp(a, 10);
        hero.addView(brand, blp);
        TextView ver = Ui.tv(a, "v" + BuildInfo.VERSION + " · AGPL-3.0 开源", 12, Ui.ACCENT, false);
        ver.setGravity(Gravity.CENTER);
        ver.setPadding(0, Ui.dp(a, 3), 0, 0);
        hero.addView(ver, Ui.lpMatchWrap());
        box.addView(hero, Ui.lpMatchWrap());

        TextView desc = Ui.tv(a, "本地优先的助眠听书与阅读器：无广告，书籍与设置默认只保存在本机；账号与云同步为可选功能，连接诺眠官方账号服务。", 12, Ui.TEXT_SOFT, false);
        desc.setLineSpacing(Ui.dp(a, 2), 1.35f);
        desc.setGravity(Gravity.CENTER);
        desc.setPadding(Ui.dp(a, 6), Ui.dp(a, 12), Ui.dp(a, 6), Ui.dp(a, 4));
        box.addView(desc, Ui.lpMatchWrap());

        // ---- a) check for updates (sheet is handed over to UpdateUi after dismissing this one)
        addAboutRow(a, box, 10, "↻", "检查更新", "当前 v" + BuildInfo.VERSION + " · 内置下载并安装新版本", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissQuietly(holder[0]);
                UpdateUi.checkNow(a);
            }
        });

        // ---- a2) v1.3 官网与帮助文档合并入口（官网已承载完整帮助文档，统一跳转对应页面）
        addAboutRow(a, box, 10, "◎", "前往官网 / 帮助文档", "使用帮助 · 常见问题 FAQ · 隐私与项目介绍 · nomi-reader.duckdns.org", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://nomi-reader.duckdns.org/#faq")));
                } catch (Throwable t) {
                    Ui.toast(a, "无法打开浏览器，请访问 https://nomi-reader.duckdns.org/");
                }
            }
        });

        // ---- b) contact us by mail, falling back to clipboard
        addAboutRow(a, box, 10, "✉", "联系我们", CONTACT_EMAIL + " · 点击写邮件", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    Intent mail = new Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + CONTACT_EMAIL));
                    mail.putExtra(Intent.EXTRA_SUBJECT, "诺眠 Nomi 反馈（v" + BuildInfo.VERSION + "）");
                    a.startActivity(mail);
                } catch (Throwable t) {
                    copyContactEmail(a);
                }
            }
        });

        // ---- c) sponsorship placeholder
        addAboutRow(a, box, 10, "♡", "赞助支持", "¥60/年 或 ¥6.6/月 · 感谢资助 · 云端同步 / 三方云盘 / 专属 TTS", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissQuietly(holder[0]);
                showSponsor(a);
            }
        });
        addAboutRow(a, box, 10, "§", "用户协议", "使用本应用即表示同意 · 点击查看全文", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LegalDocs.show(a, LegalDocs.TITLE_AGREEMENT, LegalDocs.AGREEMENT);
            }
        });
        addAboutRow(a, box, 10, "◈", "隐私政策", "本地优先 · 数据保存、权限与第三方请求说明", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LegalDocs.show(a, LegalDocs.TITLE_PRIVACY, LegalDocs.PRIVACY);
            }
        });
        addAboutRow(a, box, 10, "!", "用户说明与免责声明", "内容来源、版权投诉、AI 功能、健康与赞助说明", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LegalDocs.show(a, LegalDocs.TITLE_GUIDE, LegalDocs.GUIDE);
            }
        });

        // ---- secondary project link, deliberately low-key
        TextView link = Ui.tv(a, "项目地址 · github.com/xinyuan-ai-China/nomi-reader", 12, Ui.ACCENT2, false);
        link.setGravity(Gravity.CENTER);
        link.setPadding(Ui.dp(a, 2), Ui.dp(a, 16), Ui.dp(a, 2), Ui.dp(a, 2));
        link.setClickable(true);
        link.setFocusable(true);
        link.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(PROJECT_URL)));
                } catch (Throwable t) {
                    Ui.toast(a, "无法打开浏览器");
                }
            }
        });
        box.addView(link, Ui.lpMatchWrap());

        TextView close = Ui.ghostBtn(a, "关闭");
        LinearLayout.LayoutParams clp = Ui.lpMatchWrap();
        clp.topMargin = Ui.dp(a, 10);
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissQuietly(holder[0]);
            }
        });
        box.addView(close, clp);
        holder[0] = Ui.bottomSheet(a, "关于诺眠", box);
    }

    /**
     * Sponsorship sheet: payment channels are reserved for a later release.
     * Extend {@link #showSponsor(Activity)} (replace the placeholder card with real QR / payment rows)
     * once a channel is ready; keep {@link #CONTACT_EMAIL} as the single contact source.
     */
    /** "赞助 / 关于" entry: opens the same NOMI PRO sheet (WeChat Pay). */
    private static void showSponsor(final Activity a) {
        showProSheet(a, null);
    }

}
