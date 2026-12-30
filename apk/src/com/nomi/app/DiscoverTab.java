package com.nomi.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * §5.3 发现页：联网检索公开来源（古腾堡 / Gutendex / 维基文库 / Jamendo 官方 API / Internet Archive 古典公版 / Openverse / 维基共享）
 * + 内置 CC0 / 公版精选助眠歌单，明确标注来源站点、作者署名与许可协议；v1.3 移除 30 秒试听源、增加分页「加载更多」、
 * 保留搜索状态与滚动位置，并在页面最下方提供「AI 哄睡对话」长条入口。
 */
public final class DiscoverTab {

    public interface Host {
        void openMe();
    }

    private static final String[] FILTERS = {"全部", "公版书", "网页文章", "音频"};
    private static final String[] HOT_TAGS = {"睡前短篇", "公版名著", "童话", "悬疑", "诗歌", "英文原版", "古典音乐", "钢琴", "轻音乐", "助眠", "Lo-fi 伴读", "自然白噪音"};

    private static List<Community.Resource> cached;
    private static String cachedNote = "";
    private static boolean cachedOnline = false;
    private static String activeQuery = "";
    private static int filter = 0;
    private static boolean loading = false;
    private static int seqCounter = 0;
    private static int activeSeq = 0;
    private static Runnable pendingPaint;
    private static Runnable pendingRecent;
    private static ScrollView scrollHost;
    private static final Set<String> addedIds = new HashSet<>();

    // ---- v2.0.0 短期搜索记录（最多保留 8 条，本机持久化）
    private static final String RECENT_PREF = "nomi_discover";
    private static final String RECENT_KEY = "recent_queries";
    private static final int RECENT_MAX = 8;

    private static List<String> loadRecentQueries(Context c) {
        List<String> out = new ArrayList<>();
        try {
            String raw = c.getSharedPreferences(RECENT_PREF, Context.MODE_PRIVATE).getString(RECENT_KEY, "");
            if (raw != null && raw.length() > 0) {
                for (String s : raw.split("\n")) {
                    String t = s.trim();
                    if (t.length() > 0 && !out.contains(t)) {
                        out.add(t);
                    }
                    if (out.size() >= RECENT_MAX) {
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static void saveRecentQuery(Context c, String q) {
        String t = q == null ? "" : q.trim();
        if (t.length() == 0) {
            return;
        }
        List<String> cur = loadRecentQueries(c);
        cur.remove(t);
        cur.add(0, t);
        while (cur.size() > RECENT_MAX) {
            cur.remove(cur.size() - 1);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < cur.size(); i++) {
            if (i > 0) {
                sb.append('\n');
            }
            sb.append(cur.get(i));
        }
        try {
            c.getSharedPreferences(RECENT_PREF, Context.MODE_PRIVATE).edit().putString(RECENT_KEY, sb.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    private static void clearRecentQueries(Context c) {
        try {
            c.getSharedPreferences(RECENT_PREF, Context.MODE_PRIVATE).edit().remove(RECENT_KEY).apply();
        } catch (Throwable ignored) {
        }
    }

    // ---- v1.3 分页「加载更多」与滚动位置持久化（返回详情页时不刷新、不跳回顶部）
    private static final int PAGE_SIZE = 8;
    private static int loadedCount = PAGE_SIZE;
    /** 0 可加载更多 / 1 加载中 / 2 已加载全部 / 3 加载失败，点击重试 */
    private static int loadState = 0;
    private static int loadSeq = 0;
    private static int cachedScrollY = 0;
    private static boolean pendingScrollRestore = false;

    // ---- v1.1.0 高级搜索选项（跨 Tab 重建保留）
    private static final String[][] TYPE_OPTS = {{"all", "全部类型"}, {"book", "公版书"}, {"article", "网页文章"}, {"audio", "音频"}};
    private static final String[][] SOURCE_OPTS = {
            {"", "全部来源"}, {"古腾堡", "古腾堡"}, {"维基文库", "维基文库"}, {"Jamendo", "Jamendo 曲库"},
            {"Internet Archive", "Archive 古典"}, {"Openverse", "Openverse"}, {"维基共享", "维基共享"}, {"CC0", "CC0 精选"}
    };
    private static String optType = "all";
    private static String optSource = "";
    private static boolean optOpenOnly = false;
    private static boolean optAi = true;
    private static boolean advExpanded = false;

    private DiscoverTab() {
    }

    /** Called when the user asks for a fresh search; keeps the last query. */
    public static void reset() {
        cached = null;
        activeQuery = "";
        filter = 0;
        pendingPaint = null;
        optType = "all";
        optSource = "";
        optOpenOnly = false;
        optAi = true;
        loadedCount = PAGE_SIZE;
        loadState = 0;
        loadSeq++;
        cachedScrollY = 0;
        pendingScrollRestore = false;
    }

    private static String typeLabel() {
        for (String[] t : TYPE_OPTS) {
            if (t[0].equals(optType)) {
                return t[1];
            }
        }
        return "全部类型";
    }

    private static String sourceLabel() {
        for (String[] t : SOURCE_OPTS) {
            if (t[0].equals(optSource)) {
                return t[1];
            }
        }
        return "全部来源";
    }

    private static String optionsSummary() {
        StringBuilder sb = new StringBuilder();
        sb.append(typeLabel()).append(" · ").append(sourceLabel());
        sb.append(optOpenOnly ? " · 仅开放授权" : " · 含未核实授权");
        sb.append(optAi ? " · AI 增强" : " · 关闭 AI");
        return sb.toString();
    }

    private static int dp(Context c, float v) {
        return Ui.dp(c, v);
    }

    public static View create(final Activity a, final Host host) {
        final Context app = a.getApplicationContext();
        // v2.0.0: 外层用纵向 LinearLayout：上方列表独立滚动（weight=1），下方固定「AI 哄睡对话」长条（常驻可见且绝不遮挡列表）
        final LinearLayout discoverRoot = Ui.col(a);
        discoverRoot.setBackground(Ui.pageBg(a));
        ScrollView sv = new ScrollView(a);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        sv.setClipToPadding(false);
        final LinearLayout content = Ui.col(a);
        content.setPadding(dp(a, 20), dp(a, 14), dp(a, 20), dp(a, 16));

        // ---- 1. v5 眉题 + 大标题「发现」 + 头像 36
        LinearLayout head = Ui.row(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Ui.titleStack(a, "DISCOVER · MOONLIT LIBRARY", "发现"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(avatarButton(a, host));
        content.addView(head, Ui.lpMatchWrap());

        // ---- 2. 搜索框：高 40 圆角 12 fill 底 + 右侧「联网」徽章
        final LinearLayout searchBox = Ui.row(a);
        searchBox.setBackground(Ui.bg(Ui.FILL, 12, a));
        searchBox.setPadding(dp(a, 12), 0, dp(a, 6), 0);
        LinearLayout searchRow = Ui.row(a);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams srlp = Ui.lpMatchWrap();
        srlp.topMargin = dp(a, 12);
        searchRow.setLayoutParams(srlp);
        searchBox.setLayoutParams(new LinearLayout.LayoutParams(0, dp(a, 40), 1f));

        // 搜索框左侧 search 双色图标
        LinearLayout.LayoutParams sIconLp = new LinearLayout.LayoutParams(dp(a, 15), dp(a, 15));
        sIconLp.rightMargin = dp(a, 7);
        searchBox.addView(Ui.icon(a, "search", Ui.TEXT3, 15), sIconLp);
        final EditText e = new EditText(a);
        e.setBackgroundColor(Color.TRANSPARENT);
        e.setHint("搜索助眠 / 轻音乐 / 古典乐库、公版书…");
        e.setHintTextColor(Ui.TEXT3);
        e.setTextColor(Ui.TEXT);
        e.setTextSize(13);
        e.setSingleLine(true);
        e.setPadding(0, 0, 0, 0);
        e.setInputType(InputType.TYPE_CLASS_TEXT);
        e.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        e.setText(activeQuery);
        e.setContentDescription("搜索资源");
        searchBox.addView(e, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        // 右侧「联网」轻胶囊：globe 双色图标 + 文案
        LinearLayout badge = Ui.row(a);
        badge.setGravity(Gravity.CENTER_VERTICAL);
        badge.setBackground(Ui.bg(Ui.BRAND_SOFT, 999, a));
        badge.setPadding(dp(a, 8), dp(a, 5), dp(a, 9), dp(a, 5));
        badge.setClickable(true);
        badge.setFocusable(true);
        badge.setContentDescription("联网检索");
        badge.addView(Ui.icon(a, "globe", Ui.BRAND, 11));
        TextView badgeT = Ui.tv(a, "联网", 11.5f, Ui.BRAND, true);
        badgeT.setPadding(dp(a, 4), 0, 0, 0);
        badge.addView(badgeT);
        badge.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        searchBox.addView(badge);
        searchRow.addView(searchBox);

        // 唯一筛选入口：搜索框右侧 40dp filter 圆钮（合并类型/来源/授权/AI 增强到统一底部面板）
        final FrameLayout filterEntry = new FrameLayout(a);
        filterEntry.setBackground(Ui.bg(Ui.CARD, 12, a));
        filterEntry.setElevation(dp(a, 2));
        filterEntry.setContentDescription("高级搜索与筛选");
        filterEntry.setClickable(true);
        filterEntry.setFocusable(true);
        FrameLayout.LayoutParams filp = new FrameLayout.LayoutParams(dp(a, 18), dp(a, 18));
        filp.gravity = Gravity.CENTER;
        filterEntry.addView(Ui.icon(a, "filter", Ui.BRAND, 18), filp);
        LinearLayout.LayoutParams fbtnLp = new LinearLayout.LayoutParams(dp(a, 40), dp(a, 40));
        fbtnLp.leftMargin = dp(a, 8);
        searchRow.addView(filterEntry, fbtnLp);
        content.addView(searchRow, Ui.lpMatchWrap());

        // ---- 2.5 v2.0.0 短期搜索记录条（有记录时显示，点击即搜，支持一键清空）
        final LinearLayout recentWrap = Ui.col(a);
        LinearLayout.LayoutParams rwLp = Ui.lpMatchWrap();
        rwLp.topMargin = dp(a, 8);
        content.addView(recentWrap, rwLp);
        final Runnable renderRecent = new Runnable() {
            @Override
            public void run() {
                recentWrap.removeAllViews();
                List<String> rec = loadRecentQueries(app);
                if (rec.isEmpty()) {
                    recentWrap.setVisibility(View.GONE);
                    return;
                }
                recentWrap.setVisibility(View.VISIBLE);
                LinearLayout rHead = Ui.row(a);
                rHead.setGravity(Gravity.CENTER_VERTICAL);
                rHead.addView(Ui.tv(a, "最近搜索", 11, Ui.TEXT3, true),
                        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                TextView clr = Ui.tv(a, "清空", 11, Ui.TEXT3, false);
                clr.setPadding(dp(a, 6), dp(a, 2), dp(a, 2), dp(a, 2));
                clr.setClickable(true);
                clr.setFocusable(true);
                clr.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        clearRecentQueries(app);
                        if (pendingRecent != null) {
                            pendingRecent.run();
                        }
                    }
                });
                rHead.addView(clr);
                recentWrap.addView(rHead, Ui.lpMatchWrap());

                HorizontalScrollView rHsv = new HorizontalScrollView(a);
                rHsv.setHorizontalScrollBarEnabled(false);
                LinearLayout rRow = Ui.row(a);
                for (final String rq : rec) {
                    TextView chip = Ui.tv(a, rq, 11.5f, Ui.TEXT2, false);
                    chip.setSingleLine(true);
                    chip.setMaxWidth(dp(a, 140));
                    chip.setEllipsize(TextUtils.TruncateAt.END);
                    chip.setBackground(Ui.bg(Ui.FILL, 999, a));
                    chip.setPadding(dp(a, 11), dp(a, 5), dp(a, 11), dp(a, 5));
                    chip.setClickable(true);
                    chip.setFocusable(true);
                    LinearLayout.LayoutParams clp = Ui.lpWrap();
                    clp.rightMargin = dp(a, 6);
                    chip.setLayoutParams(clp);
                    chip.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            e.setText(rq);
                            e.setSelection(e.getText().length());
                            hideKeyboard(a, e);
                            startSearch(app, rq);
                        }
                    });
                    rRow.addView(chip);
                }
                rHsv.addView(rRow);
                LinearLayout.LayoutParams rhlp = Ui.lpMatchWrap();
                rhlp.topMargin = dp(a, 6);
                recentWrap.addView(rHsv, rhlp);
            }
        };
        pendingRecent = renderRecent;
        renderRecent.run();

        // ---- 2.8 v5 屏 08 内联展开式「高级搜索」卡片（点击搜索框右侧筛选钮原地展开/收起，非弹窗）
        final LinearLayout advHost = Ui.col(a);
        LinearLayout.LayoutParams ahlp = Ui.lpMatchWrap();
        ahlp.topMargin = dp(a, 10);
        content.addView(advHost, ahlp);
        final Runnable renderAdvInline = buildInlineAdvCard(a, e, app, advHost);
        renderAdvInline.run();

        // ---- 3.5 v1.3 在线曲库（助眠 / 轻音乐 / 古典乐库）：场景标签 + 推荐歌单（完整播放，无试听片段）
        LinearLayout libHead = Ui.row(a);
        libHead.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lhlp = Ui.lpMatchWrap();
        lhlp.topMargin = dp(a, 16);
        libHead.setLayoutParams(lhlp);
        libHead.addView(Ui.tv(a, "助眠 · 轻音乐 · 古典乐库", 15, Ui.TEXT, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView libTag = Ui.tv(a, "完整播放 · 无试听片段", 10.5f, Ui.OK, true);
        libHead.addView(libTag);
        content.addView(libHead, Ui.lpMatchWrap());

        HorizontalScrollView sceneHsv = new HorizontalScrollView(a);
        sceneHsv.setHorizontalScrollBarEnabled(false);
        LinearLayout sceneRow = Ui.row(a);
        for (final String scene : OnlineMusic.SCENES) {
            TextView chip = Ui.tv(a, scene, 12, Ui.TEXT, true);
            chip.setSingleLine(true);
            chip.setIncludeFontPadding(false);
            chip.setBackground(Ui.bg(Ui.CARD, 999, a));
            chip.setElevation(dp(a, 1));
            chip.setPadding(dp(a, 14), dp(a, 8), dp(a, 14), dp(a, 8));
            chip.setClickable(true);
            chip.setFocusable(true);
            chip.setContentDescription("场景分类 " + scene);
            LinearLayout.LayoutParams clp = Ui.lpWrap();
            clp.rightMargin = dp(a, 8);
            chip.setLayoutParams(clp);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    e.setText(scene);
                    e.setSelection(e.getText().length());
                    hideKeyboard(a, e);
                    optType = "audio";
                    filter = 0;
                    startSearch(app, scene);
                }
            });
            sceneRow.addView(chip);
        }
        sceneHsv.addView(sceneRow);
        LinearLayout.LayoutParams shlp = Ui.lpMatchWrap();
        shlp.topMargin = dp(a, 8);
        content.addView(sceneHsv, shlp);

        // 推荐歌单：内置 CC0 / 公版精选（打开即播，不依赖外网搜索）
        HorizontalScrollView plHsv = new HorizontalScrollView(a);
        plHsv.setHorizontalScrollBarEnabled(false);
        LinearLayout plRow = Ui.row(a);
        plRow.setGravity(Gravity.TOP);
        final List<Community.Resource> featured = OnlineMusic.curated(app);
        int showCount = Math.min(5, featured.size());
        for (int i = 0; i < showCount; i++) {
            final Community.Resource fr = featured.get(i);
            LinearLayout pc = Ui.col(a);
            pc.setBackground(Ui.card(a, 14));
            pc.setElevation(dp(a, 2));
            pc.setPadding(dp(a, 12), dp(a, 10), dp(a, 12), dp(a, 10));
            LinearLayout.LayoutParams pclp = Ui.lpWrap();
            pclp.width = dp(a, 168);
            pclp.rightMargin = dp(a, 8);
            pc.setLayoutParams(pclp);
            boolean rain = fr.id != null && fr.id.startsWith("om-rain");
            TextView tag = Ui.tv(a, rain ? "自然白噪音 · CC0/公版" : "助眠 · 钢琴 · CC0", 10, Ui.BRAND, true);
            pc.addView(tag);
            TextView tt = Ui.tv(a, fr.title, 12.5f, Ui.TEXT, true);
            tt.setMaxLines(2);
            tt.setEllipsize(TextUtils.TruncateAt.END);
            tt.setPadding(0, dp(a, 4), 0, 0);
            tt.setLineSpacing(dp(a, 1), 1.3f);
            pc.addView(tt);
            TextView au = Ui.tv(a, fr.author, 10.5f, Ui.TEXT3, false);
            au.setSingleLine(true);
            au.setEllipsize(TextUtils.TruncateAt.END);
            au.setPadding(0, dp(a, 3), 0, 0);
            pc.addView(au);
            LinearLayout goRow = Ui.row(a);
            goRow.setGravity(Gravity.CENTER_VERTICAL);
            goRow.setPadding(0, dp(a, 8), 0, 0);
            goRow.addView(Ui.icon(a, "play", rain ? Ui.GOLD : Ui.BRAND, 11));
            TextView go = Ui.tv(a, "打开即播", 11.5f, rain ? Ui.GOLD : Ui.BRAND, true);
            go.setPadding(dp(a, 3), 0, 0, 0);
            goRow.addView(go);
            pc.addView(goRow);
            pc.setClickable(true);
            pc.setFocusable(true);
            pc.setContentDescription("播放 " + fr.title);
            pc.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Ui.toast(app, "正在准备完整曲目：" + fr.title);
                    new Thread(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                final Library.Book b = Community.addToLibrary(app, fr, null);
                                a.runOnUiThread(new Runnable() {
                                    @Override
                                    public void run() {
                                        try {
                                            Ambience.switchPlaylist(app, MusicStore.DEFAULT_ID);
                                            Ambience.playMusicFile(app, b.id, Prefs.musicVolume(app));
                                            MusicService.send(app, MusicService.ACTION_SYNC);
                                            Ui.toast(a, "正在播放：" + fr.title);
                                        } catch (Throwable t) {
                                            Ui.toast(a, "已加入音频资产：" + fr.title);
                                        }
                                    }
                                });
                            } catch (final Throwable t) {
                                a.runOnUiThread(new Runnable() {
                                    @Override
                                    public void run() {
                                        String msg = t.getMessage() == null ? t.toString() : t.getMessage();
                                        Ui.toast(a, "打开失败：" + msg);
                                    }
                                });
                            }
                        }
                    }, "nomi-curated-play").start();
                }
            });
            plRow.addView(pc);
        }
        plHsv.addView(plRow);
        LinearLayout.LayoutParams phlp = Ui.lpMatchWrap();
        phlp.topMargin = dp(a, 8);
        content.addView(plHsv, phlp);
        // ---- 4. 结果统计：只保留一行极简摘要
        final TextView stats = Ui.tv(a, "", 11.5f, Ui.TEXT3, false);
        LinearLayout.LayoutParams stlp = Ui.lpMatchWrap();
        stlp.topMargin = dp(a, 14);
        stlp.bottomMargin = dp(a, 8);
        content.addView(stats, stlp);

        // ---- 5. 结果列表
        final LinearLayout listBox = Ui.col(a);
        content.addView(listBox, Ui.lpMatchWrap());

        // ---- 6. v1.2.0+：AI 哄睡对话长条入口固定在发现页底部（悬浮于底部导航上方，不随列表滚动）
        // 1 个对话 = 资产库 1 个独立资产；朗读锁定「哄睡故事」
        final LinearLayout chatBar = Ui.row(a);
        chatBar.setGravity(Gravity.CENTER_VERTICAL);
        chatBar.setBackground(Ui.bgStroke(Ui.CARD, 16, Ui.BRAND, 1f, a));
        chatBar.setElevation(dp(a, 6));
        chatBar.setPadding(dp(a, 14), dp(a, 12), dp(a, 12), dp(a, 12));
        chatBar.setClickable(true);
        chatBar.setFocusable(true);
        chatBar.setContentDescription("AI 哄睡对话");
        FrameLayout chatIcBox = new FrameLayout(a);
        chatIcBox.setBackground(Ui.bgStroke(Ui.GOLD_SOFT, 12, Ui.alpha(Ui.GOLD, 0.30f), 1f, a));
        FrameLayout.LayoutParams chatIclp = new FrameLayout.LayoutParams(dp(a, 20), dp(a, 20));
        chatIclp.gravity = Gravity.CENTER;
        chatIcBox.addView(Ui.icon(a, "chat-moon", Ui.GOLD, 20), chatIclp);
        chatBar.addView(chatIcBox, new LinearLayout.LayoutParams(dp(a, 38), dp(a, 38)));
        LinearLayout chatCol = Ui.col(a);
        LinearLayout.LayoutParams chatClp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        chatClp.leftMargin = dp(a, 12);
        chatCol.setLayoutParams(chatClp);
        chatCol.addView(Ui.tv(a, "AI 哄睡对话", 14, Ui.TEXT, true));
        TextView chatSub = Ui.tv(a, "睡前聊聊，生成专属哄睡故事", 10.5f, Ui.TEXT3, false);
        chatSub.setSingleLine(true);
        chatSub.setEllipsize(TextUtils.TruncateAt.END);
        chatSub.setPadding(0, dp(a, 3), 0, 0);
        chatCol.addView(chatSub);
        chatBar.addView(chatCol);
        TextView chatGo = Ui.tv(a, "开始", 12.5f, Ui.BRAND, true);
        chatGo.setPadding(dp(a, 6), dp(a, 4), 0, dp(a, 4));
        chatBar.addView(chatGo);
        chatBar.addView(Ui.icon(a, "chev", Ui.BRAND, 14));
        chatBar.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                SleepChat.open(a, new Runnable() {
                    @Override
                    public void run() {
                        if (host != null) {
                            host.openMe();
                        }
                    }
                });
            }
        });
        sv.addView(content, FrameLayoutLayoutParams());
        discoverRoot.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout.LayoutParams chatLp = Ui.lpMatchWrap();
        chatLp.leftMargin = dp(a, 16);
        chatLp.rightMargin = dp(a, 16);
        chatLp.topMargin = dp(a, 8);
        chatLp.bottomMargin = dp(a, 8);
        discoverRoot.addView(chatBar, chatLp);

        // ---- paint (reads static cache)
        final Runnable paint = new Runnable() {
            @Override
            public void run() {
                paintAll(a, listBox, stats);
            }
        };

        // ---- search triggers
        View.OnClickListener doSearch = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String q = e.getText().toString().trim();
                hideKeyboard(a, e);
                filter = 0;
                startSearch(app, q);
            }
        };
        badge.setOnClickListener(doSearch);
        filterEntry.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                advExpanded = !advExpanded;
                renderAdvInline.run();
                if (advExpanded) {
                    hideKeyboard(a, e);
                }
            }
        });
        e.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, android.view.KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_SEARCH
                        || (event != null && event.getKeyCode() == android.view.KeyEvent.KEYCODE_ENTER)) {
                    String q = e.getText().toString().trim();
                    hideKeyboard(a, e);
                    filter = 0;
                    startSearch(app, q);
                    return true;
                }
                return false;
            }
        });
        // keep a simple text watcher unused for search (search on IME action / 联网 badge) — reserved for future live filtering

        pendingPaint = paint;
        scrollHost = sv;
        sv.setOnScrollChangeListener(new View.OnScrollChangeListener() {
            @Override
            public void onScrollChange(View v, int scrollX, int scrollY, int oldScrollX, int oldScrollY) {
                cachedScrollY = scrollY;
            }
        });
        if (cached == null) {
            loading = true;
            paint.run();
            startSearch(app, activeQuery);
        } else {
            // 返回列表：直接复用已加载的数据与页码，不重新请求、不跳回顶部
            paint.run();
            final int restoreY = cachedScrollY;
            if (restoreY > 0) {
                sv.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        sv.scrollTo(0, restoreY);
                    }
                }, 60);
            }
        }
        return discoverRoot;
    }

    /** FrameLayout.LayoutParams equivalent without importing FrameLayout twice in signature. */
    private static ViewGroup.LayoutParams FrameLayoutLayoutParams() {
        return new android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private static void hideKeyboard(Activity a, View v) {
        try {
            InputMethodManager imm = (InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
            }
        } catch (Throwable ignored) {
        }
    }

    private static TextView avatarButton(Activity a, final Host host) {
        AccountStore.Profile p = AccountStore.current(a);
        String name = "访";
        if (p != null && p.loggedIn) {
            if (p.nickname != null && p.nickname.trim().length() > 0) {
                name = p.nickname.trim();
            } else if (p.email != null && p.email.trim().length() > 0) {
                name = p.email.trim();
            }
        }
        String ch = new String(Character.toChars(name.codePointAt(0)));
        TextView av = new TextView(a);
        av.setText(ch.toUpperCase(Locale.ROOT));
        av.setTextSize(14);
        av.setTypeface(Ui.SANS_BOLD);
        av.setTextColor(Ui.BRAND);
        av.setGravity(Gravity.CENTER);
        av.setBackground(Ui.bg(Ui.BRAND_SOFT, 999, a));
        av.setLayoutParams(new LinearLayout.LayoutParams(dp(a, 36), dp(a, 36)));
        av.setClickable(true);
        av.setFocusable(true);
        av.setContentDescription("个人主页");
        av.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (host != null) {
                    host.openMe();
                }
            }
        });
        return av;
    }

    private static void startSearch(final Context app, final String q) {
        activeQuery = q == null ? "" : q.trim();
        if (activeQuery.length() > 0) {
            saveRecentQuery(app, activeQuery);
            if (pendingRecent != null) {
                pendingRecent.run();
            }
        }
        loading = true;
        cached = null;
        loadedCount = PAGE_SIZE;
        loadState = 0;
        loadSeq++;
        cachedScrollY = 0;
        final int mySeq = ++seqCounter;
        activeSeq = mySeq;
        final ScrollView sh = scrollHost;
        if (sh != null) {
            sh.post(new Runnable() {
                @Override
                public void run() {
                    sh.scrollTo(0, 0);
                }
            });
        }
        if (pendingPaint != null) {
            pendingPaint.run();
        }
        Community.SearchOptions opts = new Community.SearchOptions();
        opts.query = activeQuery;
        opts.type = optType;
        opts.source = optSource;
        opts.openOnly = optOpenOnly;
        opts.ai = optAi;
        Community.search(app, opts, new Community.SearchDone() {
            @Override
            public void onDone(List<Community.Resource> items, boolean online, String note) {
                if (mySeq != activeSeq) {
                    return;
                }
                cached = items;
                cachedOnline = online;
                cachedNote = note == null ? "" : note;
                loading = false;
                loadedCount = PAGE_SIZE;
                loadSeq++;
                if (items == null || items.isEmpty()) {
                    loadState = online ? 2 : 3;
                } else {
                    loadState = 0;
                }
                if (pendingPaint != null) {
                    pendingPaint.run();
                }
            }
        });
    }

    private static void styleAdvChip(TextView chip, boolean on) {
        styleAdvChip(chip, on, false);
    }

    private static void styleAdvChip(TextView chip, boolean on, boolean gold) {
        if (chip == null) {
            return;
        }
        Context c = chip.getContext();
        if (on && gold) {
            chip.setBackground(Ui.bgStroke(Ui.GOLD_SOFT, 999, Ui.alpha(Ui.GOLD, 0.45f), 0.9f, c));
            chip.setTextColor(Ui.GOLD);
            chip.setTypeface(Ui.SANS_BOLD);
        } else if (on) {
            chip.setBackground(Ui.bg(Ui.BRAND, 999, c));
            chip.setTextColor(Ui.BRAND_INK);
            chip.setTypeface(Ui.SANS_BOLD);
        } else {
            chip.setBackground(Ui.bg(Ui.FILL, 999, c));
            chip.setTextColor(Ui.TEXT2);
            chip.setTypeface(Ui.SANS);
        }
    }

    private static void paintAll(final Activity a, final LinearLayout listBox, final TextView stats) {
        listBox.removeAllViews();
        if (cached == null) {
            stats.setText(loading ? "正在联网检索公开来源…" : "还没有检索结果");
            if (loading) {
                listBox.addView(infoCard(a, "正在检索…", "正在获取公开读物与助眠乐库"));
            }
            return;
        }
        List<Community.Resource> items = new ArrayList<>();
        for (Community.Resource r : cached) {
            if (filter == 0 || FILTERS[filter].equals(r.type)) {
                items.add(r);
            }
        }
        if (items.isEmpty()) {
            stats.setText("公开读物 · 共 0 条");
            String msg = filter == 0 ? "没有找到相关资源，换个关键词再试试。"
                    : "当前结果里没有「" + FILTERS[filter] + "」类型的资源，换个筛选或关键词试试。";
            listBox.addView(infoCard(a, "暂无资源", msg));
            return;
        }
        final int total = items.size();
        stats.setText("公开读物 · 共 " + total + " 条");
        int start = Math.max(0, Math.min(loadedCount, total));
        if (start == 0) {
            start = Math.min(PAGE_SIZE, total);
            loadedCount = start;
        }
        final int visible = start;
        final List<Community.Resource> snapshot = items;
        final Runnable repaint = new Runnable() {
            @Override
            public void run() {
                paintAll(a, listBox, stats);
            }
        };
        for (int i = 0; i < visible; i++) {
            final Community.Resource r = items.get(i);
            listBox.addView(buildRow(a, r, repaint), Ui.lpMatchWrap());
        }

        // ---- v5 极简分页四态（P3 公共组件）：36dp 无描边轻胶囊 / 轻文字，禁止厚重卡片与彩色标签
        final boolean allLoaded = visible >= total;
        if (allLoaded) {
            loadState = 2;
        }
        final boolean endState = allLoaded || loadState == 2;
        final Handler h = new Handler(Looper.getMainLooper());
        final TextView foot = new TextView(a);
        foot.setGravity(Gravity.CENTER);
        foot.setTextSize(12f);
        foot.setTypeface(endState ? Ui.SANS : Ui.SANS_MEDIUM);
        foot.setSingleLine(true);
        String label;
        boolean clickable = false;
        int fg = Ui.TEXT2;
        if (endState) {
            label = "— 没有更多了 —";
            fg = Ui.TEXT3;
        } else if (loadState == 1) {
            label = "加载中…";
            fg = Ui.TEXT2;
        } else if (loadState == 3) {
            label = "加载失败，点击重试";
            fg = Ui.WARN;
            clickable = true;
        } else {
            label = "加载更多";
            fg = Ui.TEXT2;
            clickable = true;
        }
        foot.setText(label);
        foot.setTextColor(fg);
        foot.setContentDescription(label);
        if (!endState) {
            foot.setBackground(Ui.bg(Ui.FILL, 999, a));
            foot.setElevation(0f);
            foot.setPadding(dp(a, 20), 0, dp(a, 20), 0);
        } else {
            foot.setBackground(null);
            foot.setPadding(dp(a, 12), dp(a, 8), dp(a, 12), dp(a, 8));
        }
        if (clickable) {
            final boolean wasFailed = loadState == 3;
            foot.setClickable(true);
            foot.setFocusable(true);
            foot.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    loadState = 1;
                    final int tok = ++loadSeq;
                    paintAll(a, listBox, stats);
                    h.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            if (tok != loadSeq) {
                                return;
                            }
                            if (wasFailed) {
                                loadState = 0;
                                startSearch(a.getApplicationContext(), activeQuery);
                                return;
                            }
                            if (cached == null) {
                                loadState = 3;
                                paintAll(a, listBox, stats);
                                return;
                            }
                            loadedCount = Math.min(total, visible + PAGE_SIZE);
                            loadState = loadedCount >= total ? 2 : 0;
                            paintAll(a, listBox, stats);
                        }
                    }, 350);
                }
            });
        }
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                endState ? ViewGroup.LayoutParams.WRAP_CONTENT : dp(a, 36));
        flp.gravity = Gravity.CENTER_HORIZONTAL;
        flp.topMargin = dp(a, 8);
        flp.bottomMargin = dp(a, 6);
        listBox.addView(foot, flp);
    }

    private static LinearLayout infoCard(Activity a, String title, String message) {
        LinearLayout card = Ui.cardBox(a, 14, 16, 20);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.addView(Ui.tv(a, title, 14, Ui.TEXT, true));
        TextView d = Ui.tv(a, message, 11.5f, Ui.TEXT3, false);
        d.setGravity(Gravity.CENTER);
        d.setLineSpacing(dp(a, 2), 1.5f);
        LinearLayout.LayoutParams dlp = Ui.lpMatchWrap();
        dlp.topMargin = dp(a, 4);
        card.addView(d, dlp);
        return card;
    }

    private static LinearLayout buildRow(final Activity a, final Community.Resource r, final Runnable repaint) {
        LinearLayout card = Ui.col(a);
        card.setBackground(Ui.bgStroke(Ui.CARD, 15, Ui.alpha(Ui.LINE == 0 ? Ui.TEXT3 : Ui.LINE, 0.75f), 0.7f, a));
        card.setElevation(dp(a, 2));
        card.setPadding(dp(a, 10), dp(a, 10), dp(a, 10), dp(a, 9));
        LinearLayout.LayoutParams clp = Ui.lpMatchWrap();
        clp.bottomMargin = dp(a, 7);
        card.setLayoutParams(clp);
        card.setClickable(true);
        card.setFocusable(true);
        card.setContentDescription(r.title + "，" + r.type + "，来源 " + r.source);

        LinearLayout top = Ui.row(a);
        top.setGravity(Gravity.TOP);
        // v1.1.0: real remote cover (book cover / album artwork) with placeholder fallback.
        boolean isMusic = "音频".equals(r.type);
        top.addView(RemoteCover.cover(a, r.title, r.author, 56, 74, 8, isMusic, Community.coverCandidates(r)));
        LinearLayout col = Ui.col(a);
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        colLp.leftMargin = dp(a, 11);
        col.setLayoutParams(colLp);

        // title + type badge
        LinearLayout tr = Ui.row(a);
        TextView title = Ui.tv(a, r.title == null || r.title.length() == 0 ? "未命名资源" : r.title, 14, Ui.TEXT, true);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        tr.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tr.addView(typeBadge(a, r.type));
        boolean openLic = Community.isOpenLicense(r);
        tr.addView(smallBadge(a, openLic ? "开放授权" : "授权待核实", openLic ? Ui.OK : Ui.WARN));
        col.addView(tr);

        // source · author · license
        String src = r.source == null || r.source.length() == 0 ? "来源未标注" : r.source;
        if (r.author != null && r.author.trim().length() > 0) {
            src = src + " · " + r.author.trim();
        }
        if (r.license != null && r.license.trim().length() > 0) {
            src = src + " · " + r.license.trim();
        }
        TextView st = Ui.tv(a, src, 10.5f, Ui.TEXT3, false);
        st.setSingleLine(true);
        st.setEllipsize(TextUtils.TruncateAt.END);
        st.setPadding(0, dp(a, 4), 0, 0);
        col.addView(st);

        // single-line description
        String desc = r.desc == null ? "" : r.desc.trim();
        if (desc.length() == 0) {
            desc = "暂无简介";
        }
        TextView de = Ui.tv(a, desc, 11.5f, Ui.TEXT2, false);
        de.setSingleLine(true);
        de.setEllipsize(TextUtils.TruncateAt.END);
        de.setPadding(0, dp(a, 3), 0, 0);
        col.addView(de);

        // v1.1.0: richer metadata fetched from the source (album / genre / duration / tags...)
        if (r.metaLine != null && r.metaLine.trim().length() > 0) {
            TextView ml = Ui.tv(a, r.metaLine.trim(), 10.5f, Ui.TEXT2, false);
            ml.setSingleLine(true);
            ml.setEllipsize(TextUtils.TruncateAt.END);
            ml.setPadding(0, dp(a, 3), 0, 0);
            col.addView(ml);
        }

        // v1.1.0: AI 推荐理由 / 扩展关键词标注
        if (r.aiNote != null && r.aiNote.trim().length() > 0) {
            String aiTxt = (r.aiRecommended ? "AI 推荐：" : "") + r.aiNote.trim();
            TextView an = Ui.tv(a, aiTxt, 10.5f, r.aiRecommended ? Ui.BRAND : Ui.TEXT3, r.aiRecommended);
            an.setSingleLine(true);
            an.setEllipsize(TextUtils.TruncateAt.END);
            an.setPadding(0, dp(a, 3), 0, 0);
            col.addView(an);
        }
        top.addView(col);
        card.addView(top, Ui.lpMatchWrap());

        // rating · comments + single action
        LinearLayout bot = Ui.row(a);
        LinearLayout.LayoutParams blp = Ui.lpMatchWrap();
        blp.topMargin = dp(a, 9);
        bot.setLayoutParams(blp);
        double rating = Community.ratingOf(a, r.id);
        if (rating <= 0) {
            rating = r.rating;
        }
        int cc = Community.comments(a, r.id).size();
        LinearLayout rateRow = Ui.row(a);
        rateRow.setGravity(Gravity.CENTER_VERTICAL);
        rateRow.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        rateRow.addView(Ui.icon(a, "star", Ui.GOLD, 12));
        String rateTxt = (rating > 0 ? String.format(Locale.US, "%.1f", rating) : "暂无评分")
                + " · " + (cc > 0 ? cc + " 条评论" : "暂无评论");
        TextView rate = Ui.tv(a, rateTxt, 10.5f, Ui.TEXT3, false);
        rate.setPadding(dp(a, 4), 0, 0, 0);
        rateRow.addView(rate);
        bot.addView(rateRow);

        boolean addable = r.downloadUrl != null && r.downloadUrl.length() > 0;
        if (addable) {
            if (addedIds.contains(r.id)) {
                bot.addView(Ui.statePill(a, "已加入资产", 1));
            } else {
                final TextView act = new TextView(a);
                act.setText("加入资产");
                act.setTextSize(12);
                act.setTypeface(Ui.SANS_BOLD);
                act.setTextColor(Ui.isNight() ? 0xFF090B14 : 0xFFFFFFFF);
                act.setGravity(Gravity.CENTER);
                act.setPadding(dp(a, 12), dp(a, 6), dp(a, 12), dp(a, 6));
                act.setBackground(Ui.brandGrad(a, 999));
                act.setContentDescription("把 " + r.title + " 加入资产");
                act.setClickable(true);
                act.setFocusable(true);
                act.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        addResource(a, r, act, repaint);
                    }
                });
                bot.addView(act);
            }
        } else {
            TextView act = new TextView(a);
            act.setText("试听");
            act.setTextSize(12);
            act.setTypeface(Ui.SANS_BOLD);
            act.setTextColor(Ui.BRAND);
            act.setGravity(Gravity.CENTER);
            act.setPadding(dp(a, 14), dp(a, 7), dp(a, 14), dp(a, 7));
            act.setBackground(Ui.bg(Ui.BRAND_SOFT, 999, a));
            act.setContentDescription("试听并查看 " + r.title);
            act.setClickable(true);
            act.setFocusable(true);
            act.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    ResourceDetailActivity.open(a, r);
                }
            });
            bot.addView(act);
        }
        card.addView(bot, blp);

        card.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ResourceDetailActivity.open(a, r);
            }
        });
        return card;
    }

    private static TextView typeBadge(Activity a, String type) {
        TextView t = new TextView(a);
        t.setText(type == null || type.length() == 0 ? "资源" : type);
        t.setTextSize(9.5f);
        t.setTypeface(Ui.SANS_BOLD);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(a, 7), dp(a, 3), dp(a, 7), dp(a, 3));
        int bg;
        int fg;
        if ("公版书".equals(type)) {
            bg = Ui.BRAND_SOFT;
            fg = Ui.BRAND;
        } else if ("音频".equals(type)) {
            bg = Ui.bgSoft(Ui.OK);
            fg = Ui.OK;
        } else if ("网页文章".equals(type)) {
            bg = Ui.bgSoft(Ui.OK);
            fg = Ui.OK;
        } else {
            bg = Ui.FILL;
            fg = Ui.TEXT2;
        }
        t.setBackground(Ui.bg(bg, 5, a));
        t.setTextColor(fg);
        LinearLayout.LayoutParams lp = Ui.lpWrap();
        lp.leftMargin = dp(a, 6);
        t.setLayoutParams(lp);
        return t;
    }

    /** Small status badge (license verified / needs verification). */
    private static TextView smallBadge(Activity a, String text, int color) {
        TextView t = new TextView(a);
        t.setText(text);
        t.setTextSize(9f);
        t.setTypeface(Ui.SANS_BOLD);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(a, 6), dp(a, 3), dp(a, 6), dp(a, 3));
        t.setBackground(Ui.bg(Ui.bgSoft(color), 5, a));
        t.setTextColor(color);
        LinearLayout.LayoutParams lp = Ui.lpWrap();
        lp.leftMargin = dp(a, 4);
        t.setLayoutParams(lp);
        return t;
    }

    /** v1.1.0: 加入资产前必须确认来源 / 授权 / 用途，未核实授权的资源给出醒目风险提示。 */
    private static void addResource(final Activity a, final Community.Resource r, final TextView btn, final Runnable repaint) {
        if ("busy".equals(btn.getTag()) || "done".equals(btn.getTag())) {
            return;
        }
        boolean openLic = Community.isOpenLicense(r);
        new AlertDialog.Builder(a)
                .setTitle(openLic ? "确认加入资产" : "授权待核实 · 请谨慎确认")
                .setMessage(Community.importConfirmText(r))
                .setNegativeButton("取消", null)
                .setPositiveButton(openLic ? "同意并加入" : "我已确认有权使用并加入", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        doAddResource(a, r, btn, repaint);
                    }
                })
                .show();
    }

    private static void doAddResource(final Activity a, final Community.Resource r, final TextView btn, final Runnable repaint) {
        if ("busy".equals(btn.getTag()) || "done".equals(btn.getTag())) {
            return;
        }
        btn.setTag("busy");
        btn.setText("正在加入…");
        btn.setAlpha(0.7f);
        final Context app = a.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final Library.Book b = Community.addToLibrary(app, r, null);
                    a.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            addedIds.add(r.id);
                            btn.setTag("done");
                            if ("audio".equals(b.format)) {
                                Ui.toast(a, "已加入音频资产：" + b.title + "（可在资产页音频中找到）");
                            } else {
                                Ui.toast(a, "已加入资产：《" + b.title + "》");
                            }
                            if (repaint != null) {
                                repaint.run();
                            }
                        }
                    });
                } catch (final Throwable t) {
                    a.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            btn.setTag(null);
                            btn.setText("加入资产");
                            btn.setAlpha(1f);
                            String msg = t.getMessage() == null ? t.toString() : t.getMessage();
                            Ui.toast(a, "加入失败：" + msg);
                        }
                    });
                }
            }
        }, "nomi-discover-add").start();
    }

    private static int activeFilterCount() {
        int n = 0;
        if (!"all".equals(optType)) {
            n++;
        }
        if (optSource != null && optSource.length() > 0) {
            n++;
        }
        if (optOpenOnly) {
            n++;
        }
        if (optAi) {
            n++;
        }
        return n;
    }

    /** v5 屏 08「高级搜索」：发现页搜索框下方原地展开/收起的内联筛选卡片（非弹窗、非跳页）。 */
    private static Runnable buildInlineAdvCard(final Activity a, final EditText e, final Context app, final LinearLayout host) {
        final Runnable[] renderRef = new Runnable[1];
        renderRef[0] = new Runnable() {
            @Override
            public void run() {
                host.removeAllViews();
                if (!advExpanded) {
                    host.setVisibility(View.GONE);
                    return;
                }
                host.setVisibility(View.VISIBLE);

                LinearLayout card = Ui.col(a);
                card.setBackground(Ui.bgStroke(Ui.CARD, 18, Ui.LINE, 0.8f, a));
                card.setElevation(dp(a, 3));
                card.setPadding(dp(a, 15), dp(a, 13), dp(a, 15), dp(a, 14));

                // 顶行：filter 图标 + 高级搜索 + 收起
                LinearLayout head = Ui.row(a);
                head.setGravity(Gravity.CENTER_VERTICAL);
                head.addView(Ui.icon(a, "filter", Ui.BRAND, 15));
                TextView title = Ui.tv(a, "高级搜索", 14.5f, Ui.TEXT, true);
                title.setPadding(dp(a, 6), 0, 0, 0);
                head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                TextView collapse = Ui.tv(a, "收起 ▴", 12, Ui.BRAND, true);
                collapse.setPadding(dp(a, 8), dp(a, 4), dp(a, 2), dp(a, 4));
                collapse.setClickable(true);
                collapse.setFocusable(true);
                collapse.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        advExpanded = false;
                        renderRef[0].run();
                    }
                });
                head.addView(collapse);
                card.addView(head, Ui.lpMatchWrap());

                // 1. 内容类型
                TextView typeLbl = Ui.tv(a, "内容类型", 11.5f, Ui.TEXT3, false);
                typeLbl.setPadding(0, dp(a, 10), 0, dp(a, 6));
                card.addView(typeLbl);
                LinearLayout tRow = Ui.row(a);
                for (final String[] t : TYPE_OPTS) {
                    TextView chip = Ui.chip(a, "all".equals(t[0]) ? "全部" : t[1], false);
                    chip.setTextSize(11.5f);
                    chip.setSingleLine(true);
                    chip.setPadding(dp(a, 12), dp(a, 6), dp(a, 12), dp(a, 6));
                    styleAdvChip(chip, t[0].equals(optType));
                    chip.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            optType = t[0];
                            renderRef[0].run();
                        }
                    });
                    LinearLayout.LayoutParams clp = Ui.lpWrap();
                    clp.rightMargin = dp(a, 6);
                    tRow.addView(chip, clp);
                }
                card.addView(tRow, Ui.lpMatchWrap());

                // 2. 来源
                TextView srcLbl = Ui.tv(a, "来源", 11.5f, Ui.TEXT3, false);
                srcLbl.setPadding(0, dp(a, 10), 0, dp(a, 6));
                card.addView(srcLbl);
                int[] rowSizes = {3, 3, 2};
                int cursor = 0;
                for (int r = 0; r < rowSizes.length && cursor < SOURCE_OPTS.length; r++) {
                    LinearLayout sRow = Ui.row(a);
                    LinearLayout.LayoutParams srlp = Ui.lpMatchWrap();
                    if (r > 0) {
                        srlp.topMargin = dp(a, 6);
                    }
                    sRow.setLayoutParams(srlp);
                    for (int j = 0; j < rowSizes[r] && cursor < SOURCE_OPTS.length; j++, cursor++) {
                        final String[] opt = SOURCE_OPTS[cursor];
                        TextView chip = Ui.chip(a, opt[1], false);
                        chip.setTextSize(11.5f);
                        chip.setSingleLine(true);
                        chip.setPadding(dp(a, 12), dp(a, 6), dp(a, 12), dp(a, 6));
                        styleAdvChip(chip, opt[0].equals(optSource));
                        chip.setOnClickListener(new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                optSource = opt[0];
                                renderRef[0].run();
                            }
                        });
                        LinearLayout.LayoutParams clp = Ui.lpWrap();
                        clp.rightMargin = dp(a, 6);
                        sRow.addView(chip, clp);
                    }
                    card.addView(sRow);
                }

                // 3. 两个带图标开关胶囊：仅开放授权 / 公版 + AI 增强摘要
                LinearLayout togRow = Ui.row(a);
                LinearLayout.LayoutParams trlp = Ui.lpMatchWrap();
                trlp.topMargin = dp(a, 12);
                togRow.setLayoutParams(trlp);

                LinearLayout openPill = Ui.row(a);
                openPill.setGravity(Gravity.CENTER_VERTICAL);
                openPill.setPadding(dp(a, 11), dp(a, 7), dp(a, 12), dp(a, 7));
                openPill.setBackground(optOpenOnly ? Ui.bg(Ui.BRAND, 999, a) : Ui.bg(Ui.FILL, 999, a));
                openPill.setClickable(true);
                openPill.setFocusable(true);
                openPill.addView(Ui.icon(a, "shield", optOpenOnly ? Ui.BRAND_INK : Ui.TEXT2, 13));
                TextView openT = Ui.tv(a, "仅开放授权 / 公版", 11.5f, optOpenOnly ? Ui.BRAND_INK : Ui.TEXT2, optOpenOnly);
                openT.setPadding(dp(a, 5), 0, 0, 0);
                openPill.addView(openT);
                openPill.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        optOpenOnly = !optOpenOnly;
                        renderRef[0].run();
                    }
                });
                togRow.addView(openPill, Ui.lpWrap());

                LinearLayout aiPill = Ui.row(a);
                aiPill.setGravity(Gravity.CENTER_VERTICAL);
                aiPill.setPadding(dp(a, 11), dp(a, 7), dp(a, 12), dp(a, 7));
                aiPill.setBackground(optAi ? Ui.bgStroke(Ui.GOLD_SOFT, 999, Ui.alpha(Ui.GOLD, 0.45f), 0.9f, a) : Ui.bg(Ui.FILL, 999, a));
                aiPill.setClickable(true);
                aiPill.setFocusable(true);
                aiPill.addView(Ui.icon(a, "sparkle", optAi ? Ui.GOLD : Ui.TEXT2, 13));
                TextView aiT = Ui.tv(a, "AI 增强摘要", 11.5f, optAi ? Ui.GOLD : Ui.TEXT2, optAi);
                aiT.setPadding(dp(a, 5), 0, 0, 0);
                aiPill.addView(aiT);
                aiPill.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        optAi = !optAi;
                        renderRef[0].run();
                    }
                });
                LinearLayout.LayoutParams aplp = Ui.lpWrap();
                aplp.leftMargin = dp(a, 8);
                togRow.addView(aiPill, aplp);
                card.addView(togRow, trlp);

                boolean aiReady = NarrationGenerator.aiAvailable(a);
                TextView aiNote = Ui.tv(a, "AI 增强使用你自己配置的模型（" + (aiReady ? "已配置" : "未配置") + "），用于来源摘要与授权辅助判断；关闭后仅做普通检索。", 10.5f, Ui.TEXT3, false);
                aiNote.setLineSpacing(dp(a, 2), 1.4f);
                aiNote.setPadding(dp(a, 2), dp(a, 8), dp(a, 2), 0);
                card.addView(aiNote, Ui.lpMatchWrap());

                // 4. 底部操作按钮：重置 + 应用并搜索
                LinearLayout btns = Ui.row(a);
                LinearLayout.LayoutParams blp = Ui.lpMatchWrap();
                blp.topMargin = dp(a, 12);
                btns.setLayoutParams(blp);
                TextView resetBtn = Ui.ghostBtn(a, "重置", 40);
                resetBtn.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        optType = "all";
                        optSource = "";
                        optOpenOnly = false;
                        optAi = true;
                        filter = 0;
                        renderRef[0].run();
                        hideKeyboard(a, e);
                        startSearch(app, e.getText().toString().trim());
                    }
                });
                btns.addView(resetBtn, new LinearLayout.LayoutParams(0, dp(a, 40), 1f));

                TextView applyBtn = Ui.primaryBtn(a, "应用并搜索", 40);
                applyBtn.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        advExpanded = false;
                        renderRef[0].run();
                        hideKeyboard(a, e);
                        filter = 0;
                        startSearch(app, e.getText().toString().trim());
                    }
                });
                LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(0, dp(a, 40), 1.4f);
                alp.leftMargin = dp(a, 8);
                btns.addView(applyBtn, alp);
                card.addView(btns, blp);

                host.addView(card, Ui.lpMatchWrap());

                // 卡片下方摘要条：筛选 · 已选 N 个条件 | 收起 ▴
                LinearLayout foot = Ui.row(a);
                foot.setGravity(Gravity.CENTER_VERTICAL);
                foot.setPadding(dp(a, 4), dp(a, 8), dp(a, 4), dp(a, 2));
                foot.addView(Ui.tv(a, "筛选 · 已选 " + activeFilterCount() + " 个条件", 11.5f, Ui.TEXT3, false),
                        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                TextView footCol = Ui.tv(a, "收起 ▴", 11.5f, Ui.BRAND, true);
                footCol.setClickable(true);
                footCol.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        advExpanded = false;
                        renderRef[0].run();
                    }
                });
                foot.addView(footCol);
                host.addView(foot, Ui.lpMatchWrap());
            }
        };
        return renderRef[0];
    }

    /** v5 屏 08「高级搜索」：全屏独立页面（保留方法签名兼容，主入口已切换为内联展开卡片）。 */
    private static void showAdvancedSheet(final Activity a, final EditText e, final Context app) {
        final android.app.Dialog d = new android.app.Dialog(a, android.R.style.Theme_DeviceDefault_NoActionBar);
        LinearLayout root = Ui.col(a);
        root.setBackground(Ui.pageBg(a));
        root.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        int navH = 0;
        try {
            int rid = a.getResources().getIdentifier("navigation_bar_height", "dimen", "android");
            if (rid > 0) {
                navH = a.getResources().getDimensionPixelSize(rid);
            }
        } catch (Throwable ignored) {
        }

        final List<TextView> typeChips = new ArrayList<>();
        final List<TextView> sourceChips = new ArrayList<>();
        final Runnable[] refresh = new Runnable[1];

        // ---- 顶栏：返回圆钮 + 「高级搜索」 + 右侧「重置」
        LinearLayout top = Ui.row(a);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(a, 16), dp(a, 14), dp(a, 16), dp(a, 10));
        FrameLayout back = new FrameLayout(a);
        back.setBackground(Ui.bgStroke(Ui.CARD, 999, Ui.LINE, 0.7f, a));
        back.setElevation(dp(a, 2));
        back.setClickable(true);
        back.setFocusable(true);
        back.setContentDescription("返回发现页");
        FrameLayout.LayoutParams blpic = new FrameLayout.LayoutParams(dp(a, 18), dp(a, 18));
        blpic.gravity = Gravity.CENTER;
        back.addView(Ui.icon(a, "back", Ui.TEXT2, 18), blpic);
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    d.dismiss();
                } catch (Throwable ignored) {
                }
            }
        });
        top.addView(back, new LinearLayout.LayoutParams(dp(a, 36), dp(a, 36)));

        TextView title = Ui.tv(a, "高级搜索", 16, Ui.TEXT, true);
        title.setGravity(Gravity.CENTER);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final EditText advInput = new EditText(a);
        TextView resetBtn = Ui.tv(a, "重置", 13, Ui.BRAND, true);
        resetBtn.setPadding(dp(a, 8), dp(a, 6), dp(a, 4), dp(a, 6));
        resetBtn.setClickable(true);
        resetBtn.setFocusable(true);
        resetBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                optType = "all";
                optSource = "";
                optOpenOnly = false;
                optAi = true;
                filter = 0;
                advInput.setText("");
                if (refresh[0] != null) {
                    refresh[0].run();
                }
                Ui.toast(a, "已重置筛选条件");
            }
        });
        top.addView(resetBtn);
        root.addView(top, Ui.lpMatchWrap());

        // ---- 滚动内容区
        ScrollView sv = new ScrollView(a);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout page = Ui.col(a);
        page.setPadding(dp(a, 20), dp(a, 6), dp(a, 20), dp(a, 24));

        // 1. 关键词输入卡
        LinearLayout kwBox = Ui.row(a);
        kwBox.setGravity(Gravity.CENTER_VERTICAL);
        kwBox.setBackground(Ui.bgStroke(Ui.CARD, 14, Ui.LINE, 0.8f, a));
        kwBox.setPadding(dp(a, 14), 0, dp(a, 12), 0);
        kwBox.addView(Ui.icon(a, "search", Ui.TEXT3, 16));
        advInput.setBackgroundColor(Color.TRANSPARENT);
        advInput.setHint("输入书名、作者、乐曲或风格关键词…");
        advInput.setHintTextColor(Ui.TEXT3);
        advInput.setTextColor(Ui.TEXT);
        advInput.setTextSize(13.5f);
        advInput.setSingleLine(true);
        advInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        advInput.setPadding(dp(a, 10), 0, dp(a, 6), 0);
        advInput.setText(e.getText() == null ? "" : e.getText().toString().trim());
        kwBox.addView(advInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        page.addView(kwBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(a, 46)));

        // 2. 内容类型卡
        page.addView(Ui.sectionTitle(a, "内容类型"));
        LinearLayout typeCard = Ui.cardBox(a, 16, 14, 12);
        LinearLayout tRow = Ui.row(a);
        for (final String[] t : TYPE_OPTS) {
            final TextView chip = Ui.chip(a, t[1], false);
            chip.setTextSize(12f);
            chip.setPadding(dp(a, 13), dp(a, 7), dp(a, 13), dp(a, 7));
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    optType = t[0];
                    if (refresh[0] != null) {
                        refresh[0].run();
                    }
                }
            });
            LinearLayout.LayoutParams clp = Ui.lpWrap();
            clp.rightMargin = dp(a, 8);
            tRow.addView(chip, clp);
            typeChips.add(chip);
        }
        typeCard.addView(tRow, Ui.lpMatchWrap());
        page.addView(typeCard, Ui.lpMatchWrap());

        // 3. 公开来源卡
        page.addView(Ui.sectionTitle(a, "公开来源"));
        LinearLayout srcCard = Ui.cardBox(a, 16, 14, 10);
        int[] rowSizes = {3, 3, 2};
        int cursor = 0;
        for (int r = 0; r < rowSizes.length && cursor < SOURCE_OPTS.length; r++) {
            LinearLayout sRow = Ui.row(a);
            LinearLayout.LayoutParams srlp = Ui.lpMatchWrap();
            if (r > 0) {
                srlp.topMargin = dp(a, 8);
            }
            sRow.setLayoutParams(srlp);
            for (int j = 0; j < rowSizes[r] && cursor < SOURCE_OPTS.length; j++, cursor++) {
                final String[] opt = SOURCE_OPTS[cursor];
                final TextView chip = Ui.chip(a, opt[1], false);
                chip.setTextSize(12f);
                chip.setSingleLine(true);
                chip.setPadding(dp(a, 13), dp(a, 7), dp(a, 13), dp(a, 7));
                chip.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        optSource = opt[0];
                        if (refresh[0] != null) {
                            refresh[0].run();
                        }
                    }
                });
                LinearLayout.LayoutParams clp = Ui.lpWrap();
                clp.rightMargin = dp(a, 8);
                sRow.addView(chip, clp);
                sourceChips.add(chip);
            }
            srcCard.addView(sRow);
        }
        page.addView(srcCard, Ui.lpMatchWrap());

        // 4. 筛选开关组（标准 listGroup + toggleRow）
        page.addView(Ui.sectionTitle(a, "筛选与增强"));
        final LinearLayout swGroup = Ui.listGroup(a);
        final Runnable renderSwitches = new Runnable() {
            @Override
            public void run() {
                swGroup.removeAllViews();
                swGroup.addView(Ui.toggleRow(a, "仅看开放授权 / 公版", "仅展示 Public Domain、CC0、CC BY 等明确可免费使用的资源", optOpenOnly, new Ui.OnToggle() {
                    @Override
                    public void onChange(boolean checked) {
                        optOpenOnly = checked;
                    }
                }), Ui.lpMatchWrap());
                Ui.listDivider(a, swGroup, 16);
                swGroup.addView(Ui.toggleRow(a, "AI 增强检索与摘要", "结合已配置的 AI 模型扩展搜索词并生成推荐理由", optAi, new Ui.OnToggle() {
                    @Override
                    public void onChange(boolean checked) {
                        optAi = checked;
                    }
                }), Ui.lpMatchWrap());
            }
        };
        page.addView(swGroup, Ui.lpMatchWrap());

        sv.addView(page, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // ---- 底部主操作区（带导航栏安全区）
        LinearLayout bot = Ui.col(a);
        bot.setPadding(dp(a, 20), dp(a, 10), dp(a, 20), dp(a, 16) + navH);
        final Runnable doApply = new Runnable() {
            @Override
            public void run() {
                String q = advInput.getText() == null ? "" : advInput.getText().toString().trim();
                e.setText(q);
                e.setSelection(e.getText().length());
                hideKeyboard(a, advInput);
                try {
                    d.dismiss();
                } catch (Throwable ignored) {
                }
                filter = 0;
                startSearch(app, q);
            }
        };
        advInput.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, android.view.KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                    doApply.run();
                    return true;
                }
                return false;
            }
        });
        TextView applyBtn = Ui.primaryBtn(a, "应用并搜索", 46);
        applyBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                doApply.run();
            }
        });
        bot.addView(applyBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(a, 46)));
        root.addView(bot, Ui.lpMatchWrap());

        refresh[0] = new Runnable() {
            @Override
            public void run() {
                for (int i = 0; i < TYPE_OPTS.length; i++) {
                    styleAdvChip(typeChips.get(i), TYPE_OPTS[i][0].equals(optType));
                }
                for (int i = 0; i < SOURCE_OPTS.length; i++) {
                    styleAdvChip(sourceChips.get(i), SOURCE_OPTS[i][0].equals(optSource));
                }
                renderSwitches.run();
            }
        };
        refresh[0].run();

        d.setContentView(root);
        if (d.getWindow() != null) {
            d.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }
        d.show();
    }
}
