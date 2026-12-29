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
 * §5.3 发现页：联网检索 7 个免费公开来源（古腾堡 / Gutendex / 维基文库 / iTunes 试听 / Openverse / 维基共享 / Internet Archive），明确标注来源站点与授权类型；
 * 每条资源可直接「加入资产」或进入资源详情页参与评论、评分。
 */
public final class DiscoverTab {

    public interface Host {
        void openMe();
    }

    private static final String[] FILTERS = {"全部", "公版书", "网页文章", "音频"};
    private static final String[] HOT_TAGS = {"睡前短篇", "公版名著", "童话", "悬疑", "诗歌", "英文原版", "古典音乐", "钢琴", "轻音乐", "助眠音乐"};

    private static List<Community.Resource> cached;
    private static String cachedNote = "";
    private static boolean cachedOnline = false;
    private static String activeQuery = "";
    private static int filter = 0;
    private static boolean loading = false;
    private static int seqCounter = 0;
    private static int activeSeq = 0;
    private static Runnable pendingPaint;
    private static final Set<String> addedIds = new HashSet<>();

    // ---- v1.1.0 高级搜索选项（跨 Tab 重建保留）
    private static final String[][] TYPE_OPTS = {{"all", "全部类型"}, {"book", "公版书"}, {"article", "网页文章"}, {"audio", "音频"}};
    private static final String[][] SOURCE_OPTS = {
            {"", "全部来源"}, {"古腾堡", "古腾堡 / Gutendex"}, {"维基文库", "维基文库"}, {"Openverse", "Openverse"},
            {"维基共享", "维基共享"}, {"iTunes", "iTunes 试听"}, {"Internet Archive", "Internet Archive"}
    };
    private static String optType = "all";
    private static String optSource = "";
    private static boolean optOpenOnly = false;
    private static boolean optAi = true;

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
        ScrollView sv = new ScrollView(a);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        sv.setBackground(Ui.pageBg(a));
        final LinearLayout content = Ui.col(a);
        content.setPadding(dp(a, 20), dp(a, 14), dp(a, 20), dp(a, 14));

        // ---- 1. 大标题「发现」 + 头像 36
        LinearLayout head = Ui.row(a);
        head.addView(Ui.h1(a, "发现"));
        head.addView(Ui.flex(a));
        head.addView(avatarButton(a, host));
        content.addView(head, Ui.lpMatchWrap());

        // ---- 2. 搜索框：高 40 圆角 12 fill 底 + 右侧「联网」徽章
        final LinearLayout searchBox = Ui.row(a);
        searchBox.setBackground(Ui.bg(Ui.FILL, 12, a));
        searchBox.setPadding(dp(a, 12), 0, dp(a, 6), 0);
        LinearLayout.LayoutParams sblp = Ui.lpMatchWrap();
        sblp.topMargin = dp(a, 12);
        sblp.height = dp(a, 40);
        searchBox.setLayoutParams(sblp);

        final EditText e = new EditText(a);
        e.setBackgroundColor(Color.TRANSPARENT);
        e.setHint("搜索书名、作者、免费音乐、网页文章");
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

        final TextView badge = new TextView(a);
        badge.setText("◎ 联网");
        badge.setTextSize(11.5f);
        badge.setTypeface(Ui.SANS_BOLD);
        badge.setTextColor(Ui.BRAND);
        badge.setGravity(Gravity.CENTER);
        badge.setIncludeFontPadding(false);
        badge.setBackground(Ui.bg(Ui.BRAND_SOFT, 999, a));
        badge.setPadding(dp(a, 8), dp(a, 5), dp(a, 8), dp(a, 5));
        badge.setClickable(true);
        badge.setFocusable(true);
        badge.setContentDescription("联网检索");
        badge.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        searchBox.addView(badge);
        content.addView(searchBox);

        // ---- 2.5 v1.1.0 高级搜索：类型 / 来源 / 仅开放授权 / AI 增强（用户自己的 API Key）
        final LinearLayout advPanel = Ui.col(a);
        advPanel.setBackground(Ui.bg(Ui.FILL, 12, a));
        advPanel.setPadding(dp(a, 12), dp(a, 10), dp(a, 12), dp(a, 12));
        advPanel.setVisibility(View.GONE);
        LinearLayout.LayoutParams aplp = Ui.lpMatchWrap();
        aplp.topMargin = dp(a, 8);
        advPanel.setLayoutParams(aplp);

        final List<TextView> typeChips = new ArrayList<>();
        final List<TextView> sourceChips = new ArrayList<>();
        final TextView[] openChip = new TextView[1];
        final TextView[] aiChip = new TextView[1];
        final Runnable[] refreshAdv = new Runnable[1];

        TextView tLabel = Ui.tv(a, "类型", 11, Ui.TEXT2, true);
        tLabel.setPadding(0, 0, 0, dp(a, 5));
        advPanel.addView(tLabel);
        LinearLayout tRow = Ui.row(a);
        for (final String[] t : TYPE_OPTS) {
            TextView chip = Ui.chip(a, t[1], false);
            chip.setTextSize(11.5f);
            chip.setPadding(dp(a, 12), dp(a, 6), dp(a, 12), dp(a, 6));
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    optType = t[0];
                    refreshAdv[0].run();
                }
            });
            LinearLayout.LayoutParams clp = Ui.lpWrap();
            clp.rightMargin = dp(a, 6);
            clp.bottomMargin = dp(a, 4);
            tRow.addView(chip, clp);
            typeChips.add(chip);
        }
        advPanel.addView(tRow, Ui.lpMatchWrap());

        TextView sLabel = Ui.tv(a, "来源", 11, Ui.TEXT2, true);
        sLabel.setPadding(0, dp(a, 6), 0, dp(a, 5));
        advPanel.addView(sLabel);
        HorizontalScrollView sHsv = new HorizontalScrollView(a);
        sHsv.setHorizontalScrollBarEnabled(false);
        LinearLayout sRow = Ui.row(a);
        for (final String[] s : SOURCE_OPTS) {
            TextView chip = Ui.chip(a, s[1], false);
            chip.setTextSize(11.5f);
            chip.setPadding(dp(a, 12), dp(a, 6), dp(a, 12), dp(a, 6));
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    optSource = s[0];
                    refreshAdv[0].run();
                }
            });
            LinearLayout.LayoutParams clp = Ui.lpWrap();
            clp.rightMargin = dp(a, 6);
            sRow.addView(chip, clp);
            sourceChips.add(chip);
        }
        sHsv.addView(sRow);
        advPanel.addView(sHsv, Ui.lpMatchWrap());

        LinearLayout toggleRow = Ui.row(a);
        LinearLayout.LayoutParams trlp = Ui.lpMatchWrap();
        trlp.topMargin = dp(a, 8);
        toggleRow.setLayoutParams(trlp);
        final TextView openC = Ui.chip(a, "仅开放授权 / 公版", false);
        openC.setTextSize(11.5f);
        openC.setPadding(dp(a, 12), dp(a, 6), dp(a, 12), dp(a, 6));
        openC.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                optOpenOnly = !optOpenOnly;
                refreshAdv[0].run();
            }
        });
        openChip[0] = openC;
        toggleRow.addView(openC, Ui.lpWrap());
        final TextView aiC = Ui.chip(a, "✦ AI 增强", false);
        aiC.setTextSize(11.5f);
        aiC.setPadding(dp(a, 12), dp(a, 6), dp(a, 12), dp(a, 6));
        aiC.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                optAi = !optAi;
                refreshAdv[0].run();
            }
        });
        aiChip[0] = aiC;
        LinearLayout.LayoutParams ailp = Ui.lpWrap();
        ailp.leftMargin = dp(a, 8);
        toggleRow.addView(aiC, ailp);
        advPanel.addView(toggleRow, Ui.lpMatchWrap());

        LlmClient.LlmConfig llmCfg = Prefs.llm(app);
        boolean llmOk = llmCfg != null && llmCfg.ok();
        String aiHintText = llmOk
                ? "AI 增强使用你自己配置的模型（" + (llmCfg.model == null ? "" : llmCfg.model) + "，费用由你的 API 账户承担）：仅用于扩展检索关键词，并对候选资源做保守筛选排序，不会编造不存在的资源。"
                : "尚未配置 AI API：AI 增强会自动跳过并只做基础检索；要启用请到「我的 → 高级与开发者」填写 Base URL、API Key 与模型（费用由你的 API 账户承担）。";
        TextView aiHint = Ui.tv(a, aiHintText, 10.5f, llmOk ? Ui.TEXT3 : Ui.WARN, false);
        aiHint.setLineSpacing(dp(a, 2), 1.4f);
        aiHint.setPadding(0, dp(a, 8), 0, 0);
        advPanel.addView(aiHint, Ui.lpMatchWrap());

        TextView advLegal = Ui.tv(a, "检索结果均来自第三方公开站点，授权状态以其来源页为准；未标注开放授权的资源会标记「授权待核实」，加入资产前必须再次确认你有权使用。", 10.5f, Ui.TEXT3, false);
        advLegal.setLineSpacing(dp(a, 2), 1.4f);
        advLegal.setPadding(0, dp(a, 6), 0, 0);
        advPanel.addView(advLegal, Ui.lpMatchWrap());

        LinearLayout advBtns = Ui.row(a);
        LinearLayout.LayoutParams blp2 = Ui.lpMatchWrap();
        blp2.topMargin = dp(a, 10);
        advBtns.setLayoutParams(blp2);
        TextView resetAdv = Ui.ghostBtn(a, "重置");
        LinearLayout.LayoutParams rlp2 = new LinearLayout.LayoutParams(0, dp(a, 40), 1f);
        resetAdv.setLayoutParams(rlp2);
        resetAdv.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                optType = "all";
                optSource = "";
                optOpenOnly = false;
                optAi = true;
                refreshAdv[0].run();
                hideKeyboard(a, e);
                filter = 0;
                startSearch(app, e.getText().toString().trim());
            }
        });
        advBtns.addView(resetAdv);
        TextView applyAdv = Ui.primaryBtn(a, "应用并搜索", 40);
        LinearLayout.LayoutParams alp2 = new LinearLayout.LayoutParams(0, dp(a, 40), 1.4f);
        alp2.leftMargin = dp(a, 8);
        applyAdv.setLayoutParams(alp2);
        applyAdv.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                advPanel.setVisibility(View.GONE);
                hideKeyboard(a, e);
                filter = 0;
                startSearch(app, e.getText().toString().trim());
            }
        });
        advBtns.addView(applyAdv);
        advPanel.addView(advBtns, Ui.lpMatchWrap());

        final LinearLayout advRow = Ui.row(a);
        advRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams arlp = Ui.lpMatchWrap();
        arlp.topMargin = dp(a, 8);
        arlp.bottomMargin = dp(a, 2);
        advRow.setLayoutParams(arlp);
        advRow.setClickable(true);
        advRow.setFocusable(true);
        final TextView advSummary = Ui.tv(a, optionsSummary(), 11, Ui.BRAND, true);
        advSummary.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        advRow.addView(advSummary);
        final TextView advToggle = Ui.tv(a, "高级搜索 ▾", 11, Ui.TEXT3, true);
        advToggle.setPadding(dp(a, 8), dp(a, 4), dp(a, 2), dp(a, 4));
        advRow.addView(advToggle);
        final Runnable refresh = new Runnable() {
            @Override
            public void run() {
                for (int i = 0; i < TYPE_OPTS.length; i++) {
                    styleAdvChip(typeChips.get(i), TYPE_OPTS[i][0].equals(optType));
                }
                for (int i = 0; i < SOURCE_OPTS.length; i++) {
                    styleAdvChip(sourceChips.get(i), SOURCE_OPTS[i][0].equals(optSource));
                }
                styleAdvChip(openChip[0], optOpenOnly);
                styleAdvChip(aiChip[0], optAi);
                advSummary.setText(optionsSummary());
                boolean open = advPanel.getVisibility() == View.VISIBLE;
                advToggle.setText(open ? "收起 ▴" : "高级搜索 ▾");
            }
        };
        refreshAdv[0] = refresh;
        refresh.run();
        advRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                advPanel.setVisibility(advPanel.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
                refresh.run();
            }
        });
        content.addView(advRow);
        content.addView(advPanel);

        // ---- 3. 热搜标签行
        HorizontalScrollView hsv = new HorizontalScrollView(a);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout tags = Ui.row(a);
        tags.setLayoutParams(new HorizontalScrollView.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        for (final String tag : HOT_TAGS) {
            TextView chip = Ui.tv(a, "#" + tag, 11.5f, Ui.TEXT2, false);
            chip.setBackground(Ui.bg(Ui.CARD, 999, a));
            chip.setElevation(dp(a, 1));
            chip.setPadding(dp(a, 10), dp(a, 6), dp(a, 10), dp(a, 6));
            chip.setClickable(true);
            chip.setFocusable(true);
            chip.setContentDescription("热搜 " + tag);
            LinearLayout.LayoutParams clp = Ui.lpWrap();
            clp.rightMargin = dp(a, 6);
            chip.setLayoutParams(clp);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    e.setText(tag);
                    e.setSelection(tag.length());
                    filter = 0;
                    startSearch(app, tag);
                }
            });
            tags.addView(chip);
        }
        hsv.addView(tags);
        LinearLayout.LayoutParams hslp = Ui.lpMatchWrap();
        hslp.topMargin = dp(a, 10);
        content.addView(hsv, hslp);

        // ---- 4. 结果统计条 + 筛选
        LinearLayout bar = Ui.row(a);
        LinearLayout.LayoutParams blp = Ui.lpMatchWrap();
        blp.topMargin = dp(a, 10);
        blp.bottomMargin = dp(a, 8);
        bar.setLayoutParams(blp);
        final TextView stats = Ui.tv(a, "", 11.5f, Ui.TEXT3, false);
        stats.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(stats);
        final TextView filterBtn = Ui.tv(a, "筛选", 12, Ui.BRAND, true);
        filterBtn.setPadding(dp(a, 10), dp(a, 4), dp(a, 2), dp(a, 4));
        filterBtn.setClickable(true);
        filterBtn.setFocusable(true);
        filterBtn.setContentDescription("筛选资源类型");
        filterBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showFilter(a, filterBtn);
            }
        });
        bar.addView(filterBtn);
        content.addView(bar);

        // ---- 5. 结果列表
        final LinearLayout listBox = Ui.col(a);
        content.addView(listBox, Ui.lpMatchWrap());
        content.addView(Ui.spacer(a, 8));
        sv.addView(content, FrameLayoutLayoutParams());

        // ---- paint (reads static cache)
        final Runnable paint = new Runnable() {
            @Override
            public void run() {
                paintAll(a, listBox, stats, filterBtn);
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
        if (cached == null) {
            loading = true;
            paint.run();
            startSearch(app, activeQuery);
        } else {
            paint.run();
        }
        return sv;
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
        activeQuery = q == null ? "" : q;
        loading = true;
        cached = null;
        final int mySeq = ++seqCounter;
        activeSeq = mySeq;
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
                if (pendingPaint != null) {
                    pendingPaint.run();
                }
            }
        });
    }

    private static void styleAdvChip(TextView chip, boolean on) {
        if (chip == null) {
            return;
        }
        Context c = chip.getContext();
        chip.setBackground(Ui.bg(on ? Ui.BRAND_SOFT : Ui.CARD, 999, c));
        chip.setTextColor(on ? Ui.BRAND : Ui.TEXT2);
    }

    private static void paintAll(final Activity a, final LinearLayout listBox, final TextView stats, final TextView filterBtn) {
        filterBtn.setText(filter == 0 ? "筛选" : "筛选 · " + FILTERS[filter]);
        listBox.removeAllViews();
        if (cached == null) {
            stats.setText(loading ? "正在联网检索公开来源…" : "还没有检索结果");
            if (loading) {
                listBox.addView(infoCard(a, "正在联网检索…", "正在并行查询 7 个免费公开来源：古腾堡计划、Gutendex 镜像、维基文库（公版书）、iTunes 试听、Openverse、维基共享资源、Internet Archive（免费音乐 / 试听）。"
                        + (optOpenOnly ? "当前已开启「仅开放授权」，未标注开放授权的来源会被过滤。" : "")
                        + (optAi ? "如已配置 AI API，会在检索后做一次扩展与筛选排序。" : "")));
            }
            return;
        }
        stats.setText(cachedNote);
        List<Community.Resource> items = new ArrayList<>();
        for (Community.Resource r : cached) {
            if (filter == 0 || FILTERS[filter].equals(r.type)) {
                items.add(r);
            }
        }
        if (items.isEmpty()) {
            String msg = filter == 0 ? "没有找到相关资源，换个关键词再试试。"
                    : "当前结果里没有「" + FILTERS[filter] + "」类型的资源，换个筛选或关键词试试。";
            listBox.addView(infoCard(a, "暂无资源", msg));
            return;
        }
        for (final Community.Resource r : items) {
            final android.widget.TextView[] holder = new android.widget.TextView[1];
            final List<Community.Resource> snapshot = items;
            final Runnable repaint = new Runnable() {
                @Override
                public void run() {
                    paintAll(a, listBox, stats, filterBtn);
                }
            };
            listBox.addView(buildRow(a, r, repaint), Ui.lpMatchWrap());
        }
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
        card.setBackground(Ui.card(a, 12));
        card.setElevation(dp(a, 2));
        card.setPadding(dp(a, 12), dp(a, 12), dp(a, 12), dp(a, 10));
        LinearLayout.LayoutParams clp = Ui.lpMatchWrap();
        clp.bottomMargin = dp(a, 10);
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
        tr.addView(smallBadge(a, openLic ? "✓开放授权" : "⚠授权待核实", openLic ? Ui.OK : Ui.WARN));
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
            String aiTxt = (r.aiRecommended ? "✦ AI 推荐：" : "✦ ") + r.aiNote.trim();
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
        String rateTxt = (rating > 0 ? String.format(Locale.US, "★ %.1f", rating) : "★ 暂无评分")
                + " · " + (cc > 0 ? cc + " 条评论" : "暂无评论");
        TextView rate = Ui.tv(a, rateTxt, 10.5f, Ui.TEXT3, false);
        rate.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bot.addView(rate);

        boolean addable = r.downloadUrl != null && r.downloadUrl.length() > 0;
        if (addable) {
            if (addedIds.contains(r.id)) {
                bot.addView(Ui.statePill(a, "已加入资产", 1));
            } else {
                final TextView act = new TextView(a);
                act.setText("加入资产");
                act.setTextSize(12);
                act.setTypeface(Ui.SANS_BOLD);
                act.setTextColor(Ui.BRAND_INK);
                act.setGravity(Gravity.CENTER);
                act.setPadding(dp(a, 12), dp(a, 7), dp(a, 12), dp(a, 7));
                act.setBackground(Ui.bg(Ui.BRAND, 999, a));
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
        card.addView(bot, Ui.lpMatchWrap());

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

    private static void showFilter(final Activity a, final TextView filterBtn) {
        LinearLayout box = Ui.col(a);
        LinearLayout head = Ui.row(a);
        head.addView(Ui.tv(a, "筛选资源类型", 18, Ui.TEXT, true));
        LinearLayout.LayoutParams hlp = Ui.lpMatchWrap();
        hlp.bottomMargin = dp(a, 12);
        head.setLayoutParams(hlp);
        box.addView(head);
        final android.app.Dialog[] holder = new android.app.Dialog[1];
        for (int i = 0; i < FILTERS.length; i++) {
            final int idx = i;
            TextView opt = Ui.optionRow(a, FILTERS[i] + (i == 0 ? "（全部类型）" : ""), filter == i, false);
            opt.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    filter = idx;
                    if (holder[0] != null) {
                        holder[0].dismiss();
                    }
                    if (pendingPaint != null) {
                        pendingPaint.run();
                    }
                }
            });
            box.addView(opt);
        }
        holder[0] = Ui.bottomSheet(a, null, box);
    }
}
