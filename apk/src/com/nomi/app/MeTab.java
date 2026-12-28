package com.nomi.app;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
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
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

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
        TextView act = Ui.tv(a, p.loggedIn ? "账号与同步 ›" : "登录 / 注册 ›", 12, Ui.BRAND, true);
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
        final long until = proUntil(a);
        final boolean pro = until > System.currentTimeMillis();
        LinearLayout gold = Ui.col(a);
        gold.setBackground(Ui.goldCard(a, 18));
        gold.setElevation(Ui.dp(a, 4));
        gold.setPadding(Ui.dp(a, 16), Ui.dp(a, 16), Ui.dp(a, 16), Ui.dp(a, 16));
        LinearLayout gTop = Ui.row(a);
        TextView gLabel = Ui.tv(a, "NOMI PRO", 11, 0xFFE8C89B, true);
        gLabel.setLetterSpacing(0.12f);
        gTop.addView(gLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView gLeft = Ui.tv(a, pro ? ("剩余 " + remainingDays(until) + " 天") : "未开通 · 可赞助开通", 11, 0xFFD9B274, false);
        gTop.addView(gLeft);
        gold.addView(gTop, Ui.lpMatchWrap());

        TextView gTitle = Ui.tv(a, "感谢资助 · 解锁云端同步与专属语音", 18, 0xFFFDF8EF, true);
        gTitle.setPadding(0, Ui.dp(a, 10), 0, 0);
        gold.addView(gTitle);
        TextView gDesc = Ui.tv(a, "赞助 ¥60 / 年 或 ¥6.6 / 月 · 支持作者持续更新 · 云端同步 · 三方云盘接口 · 诺眠专属 TTS 声线", 11, 0xFFBFC3CE, false);
        gDesc.setPadding(0, Ui.dp(a, 4), 0, 0);
        gold.addView(gDesc);

        LinearLayout benefits = Ui.row(a);
        benefits.setPadding(0, Ui.dp(a, 14), 0, Ui.dp(a, 14));
        String[] bGlyph = {"♡", "☁", "⇄", "♪"};
        String[] bLabel = {"感谢资助", "云端同步", "三方云盘", "专属 TTS"};
        for (int i = 0; i < 4; i++) {
            LinearLayout b = Ui.col(a);
            b.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) {
                blp.leftMargin = Ui.dp(a, 4);
            }
            b.setLayoutParams(blp);
            TextView ic = Ui.tv(a, bGlyph[i], 15, 0xFFF3DFBE, true);
            ic.setGravity(Gravity.CENTER);
            ic.setBackground(Ui.bg(0x22F3DFBE, 10, a));
            b.addView(ic, new LinearLayout.LayoutParams(Ui.dp(a, 34), Ui.dp(a, 34)));
            TextView lt = Ui.tv(a, bLabel[i], 10, 0xFFC9CDD8, false);
            lt.setGravity(Gravity.CENTER);
            lt.setPadding(0, Ui.dp(a, 4), 0, 0);
            b.addView(lt);
            benefits.addView(b);
        }
        gold.addView(benefits, Ui.lpMatchWrap());

        TextView cta = new TextView(a);
        cta.setText("赞助 ¥60 / 年 或 ¥6.6 / 月 · 享全部功能");
        cta.setTextSize(13.5f);
        cta.setTypeface(Ui.SANS_BOLD);
        cta.setTextColor(0xFF2A1E0C);
        cta.setGravity(Gravity.CENTER);
        cta.setSingleLine(true);
        cta.setBackground(Ui.goldBtn(a, 999));
        cta.setClickable(true);
        cta.setFocusable(true);
        cta.setContentDescription("NOMI PRO 赞助：60 元每年或 6.6 元每月");
        cta.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showProSheet(a, host);
            }
        });
        gold.addView(cta, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(a, 40)));

        TextView gNote = Ui.tv(a, "微信扫码赞助 · 本机记录权益到期日 · 到期后保留基础功能", 9.5f, 0xA6C9CDD8, false);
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
        final int nPub = Community.publications(a).size();
        final int nCol = Community.collections(a).size();
        final int nBm = Bookmarks.list(a).size();
        final int nHis = History.list(a).size();
        final int nFav = favoritesCount(a);

        group.addView(Ui.listRow(a, "⇧", "我的发布", "已提交或草稿状态的资源", nPub + " 个资源", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                a.startActivity(new Intent(a, MyPublishActivity.class));
            }
        }), Ui.lpMatchWrap());
        Ui.listDivider(a, group, 56);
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
    private static final String KEY_PRO_UNTIL = "pro_until";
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

    /** True while NOMI PRO (sponsor / redeemed days) is active on this device. */
    public static boolean isProActive(Context c) {
        return c != null && proUntil(c) > System.currentTimeMillis();
    }

    private static long proUntil(Context c) {
        try {
            return c.getApplicationContext().getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).getLong(KEY_PRO_UNTIL, 0L);
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static long addProDays(Context c, int days) {
        SharedPreferences sp = c.getApplicationContext().getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        long cur = sp.getLong(KEY_PRO_UNTIL, 0L);
        long next = Math.max(now, cur) + (long) days * DAY_MS;
        sp.edit().putLong(KEY_PRO_UNTIL, next).apply();
        return next;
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
        final long until = proUntil(a);
        final boolean pro = until > System.currentTimeMillis();
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(a);
        TextView big = Ui.tv(a, pro ? "当前剩余 " + remainingDays(until) + " 天" : "当前未开通 NOMI PRO", 16, Ui.TEXT, true);
        box.addView(big);
        TextView exp = Ui.tv(a, "到期日期：" + (pro ? formatDate(until) : "—"), 12, Ui.TEXT2, false);
        exp.setPadding(0, Ui.dp(a, 4), 0, Ui.dp(a, 8));
        box.addView(exp);

        // 赞助价格
        TextView plans = Ui.tv(a, "赞助 ¥60 / 年（推荐，约 ¥5/月）或 ¥6.6 / 月，主要用于感谢与资助作者持续更新，同时解锁 NOMI PRO 权益：\n1. 云端同步服务：账号同步进度 / 书签 / 历史 / 偏好；\n2. 解锁资产三方云盘接口：WebDAV / 自定义 HTTP 云盘备份；\n3. 诺眠专属 TTS 声线：云深 / 景行 / 清风 / 墨言 4 个大师男声（PRO 专属）。", 12.5f, Ui.TEXT2, false);
        plans.setLineSpacing(Ui.dp(a, 3), 1.45f);
        plans.setPadding(0, 0, 0, Ui.dp(a, 10));
        box.addView(plans);

        // 微信赞赏码
        LinearLayout qrWrap = Ui.col(a);
        qrWrap.setGravity(Gravity.CENTER_HORIZONTAL);
        qrWrap.setBackground(Ui.bg(Ui.CARD2, 14, a));
        qrWrap.setPadding(Ui.dp(a, 12), Ui.dp(a, 12), Ui.dp(a, 12), Ui.dp(a, 10));
        android.widget.ImageView qr = new android.widget.ImageView(a);
        qr.setImageResource(R.drawable.sponsor_wechat_qr);
        qr.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        qr.setAdjustViewBounds(true);
        qr.setContentDescription("微信赞助收款码");
        int qrW = Math.min(Ui.dp(a, 220), (int) (a.getResources().getDisplayMetrics().widthPixels * 0.58f));
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(qrW, ViewGroup.LayoutParams.WRAP_CONTENT);
        qrWrap.addView(qr, qlp);
        TextView qrTip = Ui.tv(a, "微信扫码赞助 · milkfrog_infj_bro(**泉)", 11.5f, Ui.TEXT2, false);
        qrTip.setGravity(Gravity.CENTER);
        qrTip.setPadding(0, Ui.dp(a, 6), 0, 0);
        qrWrap.addView(qrTip);
        LinearLayout.LayoutParams qwlp = Ui.lpMatchWrap();
        qwlp.bottomMargin = Ui.dp(a, 12);
        box.addView(qrWrap, qwlp);

        TextView note = Ui.tv(a, "请使用微信扫一扫完成赞助（年费 60 元 / 月费 6.6 元）。本应用暂未接入自动扣费与支付回调，赞助完成后请点击下方对应按钮在本机记录权益；到期后自动回到基础功能，书签、进度与资产永久保留。", 11.5f, Ui.TEXT3, false);
        note.setLineSpacing(Ui.dp(a, 2), 1.45f);
        note.setPadding(0, 0, 0, Ui.dp(a, 8));
        box.addView(note);

        TextView yearly = Ui.optionRow(a, "我已赞助 ¥60 / 年 · 解锁 365 天（本机记录）", true, false);
        yearly.setGravity(Gravity.CENTER);
        yearly.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    if (holder[0] != null) {
                        holder[0].dismiss();
                    }
                } catch (Throwable ignored) {
                }
                grantLocalPro(a, host, 365, "年费赞助");
            }
        });
        box.addView(yearly);

        TextView monthly = Ui.optionRow(a, "我已赞助 ¥6.6 / 月 · 解锁 30 天（本机记录）", false, false);
        monthly.setGravity(Gravity.CENTER);
        monthly.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    if (holder[0] != null) {
                        holder[0].dismiss();
                    }
                } catch (Throwable ignored) {
                }
                grantLocalPro(a, host, 30, "月费赞助");
            }
        });
        box.addView(monthly);

        TextView trial = Ui.optionRow(a, pro ? "再体验 7 天（本机）" : "先开启 7 天试用（本机体验）", false, false);
        trial.setGravity(Gravity.CENTER);
        trial.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    if (holder[0] != null) {
                        holder[0].dismiss();
                    }
                } catch (Throwable ignored) {
                }
                grantLocalPro(a, host, 7, "本机体验");
            }
        });
        box.addView(trial);

        TextView redeem = Ui.optionRow(a, "使用临时会员兑换码", false, false);
        redeem.setGravity(Gravity.CENTER);
        redeem.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    if (holder[0] != null) {
                        holder[0].dismiss();
                    }
                } catch (Throwable ignored) {
                }
                showRedeemDialog(a, host);
            }
        });
        box.addView(redeem);

        TextView cancel = Ui.optionRow(a, "暂不开启", false, false);
        cancel.setGravity(Gravity.CENTER);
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
        holder[0] = Ui.bottomSheet(a, "NOMI PRO · 赞助与全部功能", box);
    }

    private static void showRedeemDialog(final Activity a, final MeTab.Host host) {
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(a);
        TextView tip = Ui.tv(a, "输入临时会员兑换码，兑换后在本机立即解锁对应天数的全部 NOMI PRO 功能（每个兑换码每台设备限用一次，离线有效）。", 12, Ui.TEXT2, false);
        tip.setLineSpacing(Ui.dp(a, 2), 1.45f);
        box.addView(tip, Ui.lpMatchWrap());
        final EditText eCode = Ui.edit(a, "兑换码（不区分大小写）", "", false);
        LinearLayout.LayoutParams elp = Ui.lpMatchWrap();
        elp.topMargin = Ui.dp(a, 10);
        box.addView(eCode, elp);
        final TextView status = Ui.tv(a, "", 11.5f, Ui.DANGER, false);
        status.setPadding(0, Ui.dp(a, 6), 0, 0);
        box.addView(status, Ui.lpMatchWrap());
        TextView ok = Ui.primaryBtn(a, "兑换并解锁");
        LinearLayout.LayoutParams olp = Ui.lpMatchWrap();
        olp.topMargin = Ui.dp(a, 12);
        box.addView(ok, olp);
        ok.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String code = eCode.getText().toString().trim();
                int res = RedeemCodes.redeem(a, code);
                if (res > 0) {
                    try {
                        if (holder[0] != null) {
                            holder[0].dismiss();
                        }
                    } catch (Throwable ignored) {
                    }
                    grantLocalPro(a, host, res, "兑换码");
                } else if (res == -2) {
                    status.setText("该兑换码已在本机使用过");
                } else {
                    status.setText("兑换码无效，请检查后重试");
                }
            }
        });
        TextView close = Ui.ghostBtn(a, "关闭", 44);
        LinearLayout.LayoutParams clp = Ui.lpMatchWrap();
        clp.topMargin = Ui.dp(a, 8);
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
        holder[0] = Ui.bottomSheet(a, "临时会员码兑换", box);
    }

    private static void grantLocalPro(final Activity a, final MeTab.Host host, int days, String label) {
        long next = addProDays(a, days);
        Ui.toast(a, "已记录" + label + " · NOMI PRO 到期日 " + formatDate(next));
        if (host != null) {
            host.refreshMe();
        } else {
            try {
                a.recreate();
            } catch (Throwable ignored) {
            }
        }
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

    private static Community.Resource publicationResource(Context c, Community.Publication p) {
        Community.Resource r = new Community.Resource();
        r.id = "pub-" + p.id;
        r.title = p.title == null ? "" : p.title;
        r.author = p.author == null ? "" : p.author;
        r.type = "音频".equals(p.type) ? "音频" : "公版书";
        r.source = "诺眠用户发布";
        r.license = "用户声明合法授权";
        r.desc = p.desc == null ? "" : p.desc;
        r.rating = 4.8;
        r.ratingsCount = Math.max(1, Community.comments(c, r.id).size());
        r.localPublish = true;
        r.mine = true;
        return r;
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
                    for (Community.Publication pb : Community.publications(a)) {
                        if (pb != null && id.equals("pub-" + pb.id)) {
                            r = publicationResource(a, pb);
                            break;
                        }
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
        if (a != null) {
            showSync(a, host);
        }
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
                if (host != null) {
                    host.refreshMe();
                }
            }
        });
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
        TextView arrow = Ui.tv(a, "›", 20, Ui.FAINT, false);
        row.addView(arrow);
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

    /** Adds the account server address field (with a "保存" button) at the top of an account sheet. */
    private static EditText serverField(final Activity a, LinearLayout box, String initial) {
        box.addView(Ui.label(a, "账号服务地址"));
        LinearLayout row = Ui.row(a);
        final EditText eServer = Ui.edit(a, "https://你的账号服务地址", initial == null ? "" : initial, false);
        eServer.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        row.addView(eServer, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView save = Ui.ghostBtn(a, "保存");
        save.setTextSize(13);
        save.setPadding(Ui.dp(a, 12), Ui.dp(a, 11), Ui.dp(a, 12), Ui.dp(a, 11));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.leftMargin = Ui.dp(a, 8);
        save.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (persistServer(a, eServer)) {
                    Ui.toast(a, "账号服务地址已保存");
                }
            }
        });
        row.addView(save, slp);
        box.addView(row, Ui.lpMatchWrap());
        TextView hint = Ui.tv(a, "填写你自行部署的诺眠账号服务地址（本地调试可用 http://10.0.2.2:8787），保存后用于登录、注册与账号云同步。", 11, Ui.MUTED, false);
        hint.setLineSpacing(Ui.dp(a, 2), 1.3f);
        hint.setPadding(Ui.dp(a, 2), Ui.dp(a, 6), Ui.dp(a, 2), Ui.dp(a, 12));
        box.addView(hint, Ui.lpMatchWrap());
        return eServer;
    }

    private static boolean persistServer(Activity a, EditText eServer) {
        try {
            AccountStore.setServerUrl(a, eServer.getText().toString());
            String norm = AccountStore.serverUrl(a);
            if (!norm.equals(eServer.getText().toString())) {
                eServer.setText(norm);
                eServer.setSelection(eServer.getText().length());
            }
            return true;
        } catch (IllegalArgumentException ex) {
            Ui.toast(a, ex.getMessage() == null ? "账号服务地址无效" : ex.getMessage());
            return false;
        }
    }

    private static void persistServerQuietly(Activity a, EditText eServer) {
        try {
            String raw = eServer.getText().toString();
            if (raw.trim().length() > 0) {
                AccountStore.setServerUrl(a, raw);
            }
        } catch (Throwable ignored) {
        }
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
            av.setText("☾");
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
            col.addView(Ui.tv(a, "使用邮箱验证码登录 / 注册（首次验证通过自动创建账号），登录后可开启账号云同步；不登录也能正常使用。", 12, Ui.TEXT_SOFT, false));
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
                            if (host != null) {
                                host.refreshMe();
                            }
                        }
                    });
                }
            });
            acc.addView(loginBtn, llp);
            TextView accNote = Ui.tv(a, "账号服务地址由运营方提供；仅使用邮箱验证码登录 / 注册，不再提供密码或免验证码登录。", 10.5f, Ui.MUTED, false);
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
        TextView msg = Ui.tv(a, "退出后本机书架、阅读进度、书签与设置仍保留在本机。"
                + (accountSync ? "账号云同步将暂停，云端已同步的数据不会被删除，下次登录后可继续同步。" : "如需继续跨设备同步，请重新登录。"), 13, Ui.TEXT_SOFT, false);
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
                        Ui.toast(a, accountSync ? "已退出登录；云端数据仍保留，本机数据不受影响" : "已退出登录，本机数据不受影响");
                        host.refreshMe();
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

    private static void showForgotPassword(final Activity a, final Host host, final Dialog parent, final String serverOverride, final String prefillEmail) {
        dismissQuietly(parent);
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(a);

        final EditText eServer = serverField(a, box, serverOverride != null ? serverOverride : AccountStore.serverUrl(a));
        TextView intro = Ui.tv(a, "输入注册邮箱并获取验证码，验证通过后即可设置新密码。重置成功后需要重新登录。", 12, Ui.MUTED, false);
        intro.setLineSpacing(Ui.dp(a, 2), 1.35f);
        intro.setPadding(Ui.dp(a, 2), 0, Ui.dp(a, 2), Ui.dp(a, 10));
        box.addView(intro, Ui.lpMatchWrap());

        final EditText eMail = Ui.edit(a, "注册邮箱", prefillEmail == null ? "" : prefillEmail, false);
        eMail.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        box.addView(Ui.field(a, "邮箱", eMail));

        final EditText eCode = Ui.edit(a, "6 位数字验证码", "", false);
        eCode.setInputType(InputType.TYPE_CLASS_NUMBER);
        eCode.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
        final CodeButton cb = new CodeButton(a, "获取验证码");
        box.addView(codeField(a, eCode, cb));

        final EditText ePass = Ui.edit(a, "新密码（至少 6 位）", "", false);
        ePass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(Ui.field(a, "新密码", ePass));

        final EditText ePass2 = Ui.edit(a, "再次输入新密码", "", false);
        ePass2.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(Ui.field(a, "确认新密码", ePass2));

        cb.btn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String mail = eMail.getText().toString().trim();
                if (!validateEmailForUi(a, mail)) {
                    return;
                }
                if (!persistServer(a, eServer)) {
                    return;
                }
                cb.setBusy(true);
                final Context app = a.getApplicationContext();
                runBg(a, new BgTask<AccountStore.CodeResult>() {
                    @Override
                    public AccountStore.CodeResult run() throws Exception {
                        return AccountStore.sendEmailCode(app, mail, AccountStore.PURPOSE_RESET);
                    }
                }, new UiDone<AccountStore.CodeResult>() {
                    @Override
                    public void run(AccountStore.CodeResult value, Throwable err) {
                        if (err != null) {
                            cb.setBusy(false);
                            toastErr(a, err);
                            return;
                        }
                        afterCodeSent(a, cb, eCode, value);
                    }
                });
            }
        });

        final TextView go = Ui.primaryBtn(a, "重置密码");
        LinearLayout.LayoutParams glp = Ui.lpMatchWrap();
        glp.topMargin = Ui.dp(a, 6);
        go.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String mail = eMail.getText().toString().trim();
                final String cd = eCode.getText().toString().trim();
                final String pw = ePass.getText().toString();
                String pw2 = ePass2.getText().toString();
                if (!validateEmailForUi(a, mail)) {
                    return;
                }
                if (!CODE_PATTERN.matcher(cd).matches()) {
                    Ui.toast(a, "请输入 6 位数字验证码");
                    return;
                }
                if (pw.length() < 6) {
                    Ui.toast(a, "新密码至少需要 6 位");
                    return;
                }
                if (!pw.equals(pw2)) {
                    Ui.toast(a, "两次输入的新密码不一致");
                    return;
                }
                if (!persistServer(a, eServer)) {
                    return;
                }
                setBusy(go, true, "重置中…", "重置密码");
                final Context app = a.getApplicationContext();
                final String serverText = eServer.getText().toString();
                runBg(a, new BgTask<Boolean>() {
                    @Override
                    public Boolean run() throws Exception {
                        AccountStore.resetPassword(app, mail, cd, pw);
                        return Boolean.TRUE;
                    }
                }, new UiDone<Boolean>() {
                    @Override
                    public void run(Boolean value, Throwable err) {
                        if (err != null) {
                            setBusy(go, false, "重置中…", "重置密码");
                            toastErr(a, err);
                            return;
                        }
                        dismissQuietly(holder[0]);
                        Ui.toast(a, "密码已重置，请使用新密码登录");
                        showAuth(a, host, false, holder[0], serverText, mail, "密码已重置，请使用新密码登录。");
                    }
                });
            }
        });
        box.addView(go, glp);
        holder[0] = Ui.bottomSheet(a, "忘记密码", box);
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
        String srv = AccountStore.serverUrl(a);
        TextView sv = Ui.tv(a, "账号服务：" + (srv.length() > 0 ? srv : "未填写"), 11, Ui.FAINT, false);
        sv.setPadding(Ui.dp(a, 2), 0, Ui.dp(a, 2), Ui.dp(a, 12));
        box.addView(sv, Ui.lpMatchWrap());

        TextView pwd = Ui.optionRow(a, "修改密码", false, false);
        pwd.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showChangePassword(a, host, holder[0]);
            }
        });
        box.addView(pwd);

        TextView mail = Ui.optionRow(a, "更换邮箱", false, false);
        mail.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showChangeEmail(a, host, p, holder[0]);
            }
        });
        box.addView(mail);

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

    private static void showChangePassword(final Activity a, final Host host, final Dialog parent) {
        dismissQuietly(parent);
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(a);
        final EditText eCur = Ui.edit(a, "当前密码", "", false);
        eCur.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(Ui.field(a, "当前密码", eCur));
        final EditText eNew = Ui.edit(a, "新密码（至少 6 位）", "", false);
        eNew.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(Ui.field(a, "新密码", eNew));
        final EditText eNew2 = Ui.edit(a, "再次输入新密码", "", false);
        eNew2.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(Ui.field(a, "确认新密码", eNew2));
        TextView note = Ui.tv(a, "修改密码后，当前设备保持登录，其他设备上的登录会话将失效。", 11, Ui.MUTED, false);
        note.setLineSpacing(Ui.dp(a, 2), 1.3f);
        note.setPadding(Ui.dp(a, 2), 0, Ui.dp(a, 2), Ui.dp(a, 8));
        box.addView(note, Ui.lpMatchWrap());

        final TextView go = Ui.primaryBtn(a, "确认修改");
        LinearLayout.LayoutParams glp = Ui.lpMatchWrap();
        glp.topMargin = Ui.dp(a, 6);
        go.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String cur = eCur.getText().toString();
                final String nw = eNew.getText().toString();
                String nw2 = eNew2.getText().toString();
                if (cur.length() == 0) {
                    Ui.toast(a, "请输入当前密码");
                    return;
                }
                if (nw.length() < 6) {
                    Ui.toast(a, "新密码至少需要 6 位");
                    return;
                }
                if (!nw.equals(nw2)) {
                    Ui.toast(a, "两次输入的新密码不一致");
                    return;
                }
                setBusy(go, true, "提交中…", "确认修改");
                final Context app = a.getApplicationContext();
                runBg(a, new BgTask<Boolean>() {
                    @Override
                    public Boolean run() throws Exception {
                        AccountStore.changePassword(app, cur, nw);
                        return Boolean.TRUE;
                    }
                }, new UiDone<Boolean>() {
                    @Override
                    public void run(Boolean value, Throwable err) {
                        if (err != null) {
                            if (isExpired(err)) {
                                dismissQuietly(holder[0]);
                                Ui.toast(a, AccountStore.MSG_SESSION_EXPIRED);
                                host.refreshMe();
                            } else {
                                setBusy(go, false, "提交中…", "确认修改");
                                toastErr(a, err);
                            }
                            return;
                        }
                        dismissQuietly(holder[0]);
                        Ui.toast(a, "密码修改成功，其他设备上的登录已失效");
                        host.refreshMe();
                    }
                });
            }
        });
        box.addView(go, glp);
        holder[0] = Ui.bottomSheet(a, "修改密码", box);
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

        final EditText ePass = Ui.edit(a, "当前密码", "", false);
        ePass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        LinearLayout.LayoutParams plp = Ui.lpMatchWrap();
        plp.topMargin = Ui.dp(a, 12);
        box.addView(Ui.field(a, "当前密码", ePass), plp);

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
                final String pw = ePass.getText().toString();
                final String cd = eCode.getText().toString().trim();
                if (pw.length() == 0) {
                    Ui.toast(a, "请输入当前密码");
                    return;
                }
                if (!CODE_PATTERN.matcher(cd).matches()) {
                    Ui.toast(a, "请输入 6 位数字验证码");
                    return;
                }
                // Final confirmation sheet layered above this one.
                final Dialog[] confirmHolder = new Dialog[1];
                LinearLayout cbox = Ui.col(a);
                String emailText = p.email == null || p.email.length() == 0 ? "当前账号" : p.email;
                TextView ct = Ui.tv(a, "此操作不可恢复。将永久删除账号 " + emailText + " 及其云端同步数据；本机书架、进度与书签不会被删除。", 13, Ui.TEXT_SOFT, false);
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
                                AccountStore.deleteAccount(app, pw, cd);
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
                                Ui.toast(a, "账号已注销，云端数据已删除");
                                host.refreshMe();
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

        TextView listen = Ui.optionRow(a, "▶  定位收听（从这一段开始播放）", false, false);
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

        TextView read = Ui.optionRow(a, "❑  打开阅读（跳到这一段）", false, false);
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
        final String srvUrl = AccountStore.serverUrl(a);
        if (ap.loggedIn && srvUrl.length() > 0) {
            accBox.addView(Ui.tv(a, "已登录账号：" + displayName(ap) + "（" + (ap.email == null || ap.email.length() == 0 ? "未缓存邮箱" : ap.email) + "）", 13, Ui.TEXT, true), Ui.lpMatchWrap());
            TextView st = Ui.tv(a, "账号服务：" + srvUrl, 12, Ui.ACCENT2, false);
            st.setPadding(0, Ui.dp(a, 4), 0, Ui.dp(a, 6));
            accBox.addView(st, Ui.lpMatchWrap());
            TextView ex = Ui.tv(a, "开启后，书籍阅读进度、书签、浏览记录与阅读偏好（JSON）会同步到该账号服务；登录令牌仅用于访问此服务。", 11, Ui.MUTED, false);
            ex.setLineSpacing(Ui.dp(a, 2), 1.3f);
            accBox.addView(ex, Ui.lpMatchWrap());
        } else if (ap.loggedIn) {
            TextView st = Ui.tv(a, "请先在「我的」填写账号服务地址并重新登录", 13, Ui.ACCENT, true);
            accBox.addView(st, Ui.lpMatchWrap());
            TextView ex = Ui.tv(a, "当前登录缺少账号服务地址，无法进行账号云同步。", 11, Ui.MUTED, false);
            ex.setLineSpacing(Ui.dp(a, 2), 1.3f);
            ex.setPadding(0, Ui.dp(a, 4), 0, 0);
            accBox.addView(ex, Ui.lpMatchWrap());
        } else {
            TextView st = Ui.tv(a, "请先在「我的」登录账号", 13, Ui.ACCENT, true);
            accBox.addView(st, Ui.lpMatchWrap());
            TextView ex = Ui.tv(a, "登录并填写账号服务地址后，即可把书籍进度、书签、浏览记录与阅读偏好同步到账号云端；不登录也可以继续使用 WebDAV 或自定义 HTTP。", 11, Ui.MUTED, false);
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
                if ("account".equals(type)) {
                    if (!AccountStore.current(a).loggedIn) {
                        Ui.toast(a, "请先在「我的」登录账号");
                        return;
                    }
                    if (AccountStore.serverUrl(a).length() == 0) {
                        Ui.toast(a, "请先填写账号服务地址并登录账号");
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
        TextView ic = new TextView(a);
        ic.setText(glyph);
        ic.setTextSize(16);
        ic.setTextColor(Ui.ACCENT);
        ic.setGravity(Gravity.CENTER);
        ic.setBackground(Ui.bg(Ui.ACCENT_SOFT, 12, a));
        ic.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(a, 38), Ui.dp(a, 38)));
        row.addView(ic);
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
        row.addView(Ui.tv(a, "›", 20, Ui.FAINT, false));
        LinearLayout.LayoutParams lp = Ui.lpMatchWrap();
        lp.topMargin = Ui.dp(a, topMarginDp);
        parent.addView(row, lp);
    }

    private static void showAbout(final Activity a) {
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(a);

        // ---- hero: gradient moon badge + brand + version
        LinearLayout hero = Ui.col(a);
        hero.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView moon = new TextView(a);
        moon.setText("☾");
        moon.setTextSize(24);
        moon.setTextColor(Ui.TEXT);
        moon.setGravity(Gravity.CENTER);
        moon.setBackground(Ui.bgGradient(0xFF272C62, 0xFF181B3E, 999, a));
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(Ui.dp(a, 52), Ui.dp(a, 52));
        mlp.topMargin = Ui.dp(a, 2);
        hero.addView(moon, mlp);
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

        TextView desc = Ui.tv(a, "本地优先的助眠听书与阅读器：无广告，书籍与设置默认只保存在本机；账号与云同步连接你自行部署的服务。", 12, Ui.TEXT_SOFT, false);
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
    private static void showSponsor(final Activity a) {
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(a);
        TextView prices = Ui.tv(a, "赞助 ¥60 / 年（约 ¥5/月）或 ¥6.6 / 月：感谢你资助作者持续更新，同时解锁云端同步服务、WebDAV / 自定义 HTTP 三方云盘接口，以及诺眠专属 TTS 大师声线（云深 / 景行 / 清风 / 墨言）。", 12.5f, Ui.TEXT_SOFT, false);
        prices.setLineSpacing(Ui.dp(a, 2), 1.4f);
        prices.setPadding(Ui.dp(a, 2), 0, Ui.dp(a, 2), Ui.dp(a, 10));
        box.addView(prices, Ui.lpMatchWrap());

        LinearLayout qrWrap = Ui.col(a);
        qrWrap.setGravity(Gravity.CENTER_HORIZONTAL);
        qrWrap.setBackground(Ui.bgStroke(Ui.SURFACE2, 16, Ui.STROKE, 1, a));
        qrWrap.setPadding(Ui.dp(a, 12), Ui.dp(a, 12), Ui.dp(a, 12), Ui.dp(a, 10));
        android.widget.ImageView qr = new android.widget.ImageView(a);
        qr.setImageResource(R.drawable.sponsor_wechat_qr);
        qr.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        qr.setAdjustViewBounds(true);
        qr.setContentDescription("微信赞助收款码");
        int qrW = Math.min(Ui.dp(a, 220), (int) (a.getResources().getDisplayMetrics().widthPixels * 0.58f));
        qrWrap.addView(qr, new LinearLayout.LayoutParams(qrW, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView who = Ui.tv(a, "微信扫码赞助 · milkfrog_infj_bro(**泉)", 11.5f, Ui.TEXT_SOFT, false);
        who.setGravity(Gravity.CENTER);
        who.setPadding(0, Ui.dp(a, 6), 0, 0);
        qrWrap.addView(who);
        LinearLayout.LayoutParams qlp = Ui.lpMatchWrap();
        qlp.bottomMargin = Ui.dp(a, 10);
        box.addView(qrWrap, qlp);

        TextView note = Ui.tv(a, "当前版本未接入自动扣费与支付回调：赞助完成后请点击下方对应按钮在本机记录权益，到期后保留基础功能。", 11, Ui.TEXT3, false);
        note.setLineSpacing(Ui.dp(a, 2), 1.45f);
        note.setPadding(Ui.dp(a, 2), 0, Ui.dp(a, 2), Ui.dp(a, 8));
        box.addView(note, Ui.lpMatchWrap());

        TextView yearBtn = Ui.optionRow(a, "我已赞助 ¥60 / 年 · 解锁 365 天（本机记录）", true, false);
        yearBtn.setGravity(Gravity.CENTER);
        yearBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissQuietly(holder[0]);
                long next = addProDays(a, 365);
                Ui.toast(a, "已记录年费赞助 · 到期日 " + formatDate(next));
                try {
                    a.recreate();
                } catch (Throwable ignored) {
                }
            }
        });
        box.addView(yearBtn);
        TextView monthBtn = Ui.optionRow(a, "我已赞助 ¥6.6 / 月 · 解锁 30 天（本机记录）", false, false);
        monthBtn.setGravity(Gravity.CENTER);
        monthBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissQuietly(holder[0]);
                long next = addProDays(a, 30);
                Ui.toast(a, "已记录月费赞助 · 到期日 " + formatDate(next));
                try {
                    a.recreate();
                } catch (Throwable ignored) {
                }
            }
        });
        box.addView(monthBtn);

        TextView closeBtn = Ui.ghostBtn(a, "关闭");
        closeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissQuietly(holder[0]);
            }
        });
        box.addView(closeBtn, Ui.lpMatchWrap());
        holder[0] = Ui.bottomSheet(a, "赞助支持", box);
    }

}
