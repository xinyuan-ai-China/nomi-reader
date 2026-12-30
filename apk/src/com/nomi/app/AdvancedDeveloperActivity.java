package com.nomi.app;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.app.Dialog;
import android.app.ProgressDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Settings in the 诺眠 design language: fixed top bar, grouped cards, rounded bottom sheets
 * for adding / editing / deleting TTS providers, plus system TTS engine detection.
 */
public class AdvancedDeveloperActivity extends Activity {

    public static final String EXTRA_BOOK_ID = "book_id";

    private LinearLayout providerBox;
    private LinearLayout modulePage;
    private final TextView[] moduleTabs = new TextView[4];
    private int moduleTab = 0;
    private TextView providerNow;
    private TextView systemTtsSummary;
    private TextView systemTtsDetail;
    private TextView offlineTtsSummary;
    private EditText llmBase;
    private EditText llmKey;
    private EditText llmModel;
    private EditText llmPriceIn;
    private EditText llmPriceOut;
    private Dialog sheet;
    private boolean autoBookOpened = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Ui.init(this);
        super.onCreate(savedInstanceState);
        Ui.init(this);
        setContentView(buildRoot());
        Ui.syncBars(this);
        refreshSystemTts();
        refreshProviders();
        openBookFromIntent();
    }

    private void openBookFromIntent() {
        if (autoBookOpened || getIntent() == null) {
            return;
        }
        final String bid = getIntent().getStringExtra(EXTRA_BOOK_ID);
        if (bid == null || bid.length() == 0) {
            return;
        }
        autoBookOpened = true;
        getIntent().removeExtra(EXTRA_BOOK_ID);
        if (Library.get(this, bid) != null) {
            try {
                switchModule(3);
            } catch (Throwable ignored) {
            }
            openModePickForOrganize(bid);
        }
    }

    // ---- 进程级后台全书整理状态（退出本页继续运行，回来可见进度并可暂停 / 继续 / 停止）
    private static volatile boolean orgRunning = false;
    private static volatile boolean orgPaused = false;
    private static volatile boolean orgStopRequested = false;
    private static volatile String orgBookTitle = "";
    private static volatile String orgModeLabel = "";
    private static volatile String orgStageText = "";
    private static volatile int orgDone = 0;
    private static volatile int orgTotal = 0;
    /** 0 空闲 / 1 运行中 / 2 已暂停 / 3 已完成 / 4 已停止 / 5 失败 */
    private static volatile int orgState = 0;
    private static volatile String orgFinalMsg = "";

    private LinearLayout orgStatusCard;
    private final android.os.Handler orgUiHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable orgPoll = new Runnable() {
        @Override
        public void run() {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            refreshOrganizeCard();
            if (orgRunning || orgState == 1 || orgState == 2) {
                orgUiHandler.postDelayed(this, 500L);
            }
        }
    };

    @Override
    protected void onResume() {
        super.onResume();
        if (!Ui.ensureTheme(this)) {
            return;
        }
        refreshSystemTts();
        refreshProviders();
        refreshOrganizeCard();
        orgUiHandler.removeCallbacks(orgPoll);
        orgUiHandler.postDelayed(orgPoll, 500L);
    }

    @Override
    protected void onPause() {
        orgUiHandler.removeCallbacks(orgPoll);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        orgUiHandler.removeCallbacks(orgPoll);
        dismissSheet();
        super.onDestroy();
    }

    private void dismissSheet() {
        if (sheet != null) {
            try {
                sheet.dismiss();
            } catch (Throwable ignored) {
            }
            sheet = null;
        }
    }

    // ------------------------------------------------------------ root scaffold

    private View buildRoot() {
        LinearLayout root = Ui.col(this);
        root.setBackground(Ui.pageBg(this));
        root.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // v5 顶栏：返回圆钮 + 标题
        LinearLayout bar = Ui.row(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 16), Ui.dp(this, 8));
        FrameLayout back = new FrameLayout(this);
        back.setBackground(Ui.bgStroke(Ui.CARD, 999, Ui.LINE, 0.7f, this));
        back.setElevation(Ui.dp(this, 2));
        back.setContentDescription("返回");
        back.setClickable(true);
        back.setFocusable(true);
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(Ui.dp(this, 18), Ui.dp(this, 18));
        blp.gravity = Gravity.CENTER;
        back.addView(Ui.icon(this, "back", Ui.TEXT2, 18), blp);
        bar.addView(back, new LinearLayout.LayoutParams(Ui.dp(this, 36), Ui.dp(this, 36)));
        TextView title = Ui.tv(this, "高级与开发者", 15.5f, Ui.TEXT, true);
        title.setPadding(Ui.dp(this, 10), 0, 0, 0);
        bar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(bar, Ui.lpMatchWrap());

        // 4 项紧凑分段 Tab：每次只展示当前模块
        LinearLayout tabs = Ui.row(this);
        tabs.setGravity(Gravity.CENTER_VERTICAL);
        tabs.setPadding(Ui.dp(this, 20), Ui.dp(this, 2), Ui.dp(this, 20), Ui.dp(this, 10));
        String[] names = {"朗读引擎", "AI 模型", "在线曲库", "书稿整理"};
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            TextView t = new TextView(this);
            t.setText(names[i]);
            t.setTextSize(12f);
            t.setGravity(Gravity.CENTER);
            t.setSingleLine(true);
            t.setClickable(true);
            t.setFocusable(true);
            t.setContentDescription(names[i]);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, Ui.dp(this, 34), 1f);
            if (i > 0) {
                tlp.leftMargin = Ui.dp(this, 6);
            }
            t.setLayoutParams(tlp);
            t.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    switchModule(idx);
                }
            });
            moduleTabs[i] = t;
            tabs.addView(t);
        }
        root.addView(tabs, Ui.lpMatchWrap());

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        sv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        modulePage = Ui.col(this);
        modulePage.setPadding(Ui.dp(this, 20), Ui.dp(this, 4), Ui.dp(this, 20), Ui.dp(this, 32));
        sv.addView(modulePage, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(sv);

        switchModule(0);
        return root;
    }

    private void switchModule(int idx) {
        if (modulePage == null || idx < 0 || idx >= moduleTabs.length) {
            return;
        }
        moduleTab = idx;
        for (int i = 0; i < moduleTabs.length; i++) {
            TextView t = moduleTabs[i];
            if (t == null) {
                continue;
            }
            boolean on = i == idx;
            t.setTextColor(on ? Ui.BRAND : Ui.TEXT3);
            t.setTypeface(on ? Ui.SANS_BOLD : Ui.SANS);
            t.setBackground(on ? Ui.bg(Ui.BRAND_SOFT, 999, this) : Ui.bg(Ui.FILL, 999, this));
            t.setSelected(on);
        }
        modulePage.removeAllViews();
        if (idx == 0) {
            buildTtsSection(modulePage);
            refreshSystemTts();
            refreshProviders();
        } else if (idx == 1) {
            buildLlmSection(modulePage);
        } else if (idx == 2) {
            buildOnlineMusicSection(modulePage);
        } else {
            buildBookAiSection(modulePage);
        }
    }

    /** 每模块仅一行极简副标题（≤25 字）。 */
    private TextView moduleSub(String text) {
        TextView t = Ui.tv(this, text, 11, Ui.TEXT3, false);
        t.setSingleLine(true);
        LinearLayout.LayoutParams lp = Ui.lpMatchWrap();
        lp.bottomMargin = Ui.dp(this, 8);
        t.setLayoutParams(lp);
        return t;
    }

    private TextView sectionHeader(String title) {
        TextView t = Ui.tv(this, title, 11, Ui.TEXT3, false);
        t.setPadding(Ui.dp(this, 2), Ui.dp(this, 20), Ui.dp(this, 2), Ui.dp(this, 8));
        return t;
    }

    private LinearLayout cardBox() {
        LinearLayout c = Ui.col(this);
        c.setBackground(UiKit.panel(this, 22));
        c.setElevation(Ui.dp(this, 1));
        c.setPadding(Ui.dp(this, 16), Ui.dp(this, 15), Ui.dp(this, 16), Ui.dp(this, 15));
        return c;
    }

    private LinearLayout.LayoutParams cardLp() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    // ------------------------------------------------------------ TTS section

    private void buildTtsSection(LinearLayout page) {
        page.addView(moduleSub("系统 TTS 与离线 Kokoro 引擎"));

        // ---- system TTS detection card
        LinearLayout sysCard = cardBox();
        LinearLayout sysHead = Ui.row(this);
        TextView sysTitle = Ui.tv(this, "系统朗读（内置）", 15, Ui.TEXT, true);
        sysHead.addView(sysTitle);
        sysHead.addView(Ui.flex(this));
        TextView badge = Ui.tv(this, "离线可用", 11, Ui.ACCENT, true);
        badge.setPadding(Ui.dp(this, 9), Ui.dp(this, 3), Ui.dp(this, 9), Ui.dp(this, 3));
        badge.setBackground(Ui.bg(Ui.ACCENT_SOFT, 10, this));
        sysHead.addView(badge);
        sysCard.addView(sysHead);

        systemTtsSummary = Ui.tv(this, "正在检测系统 TTS 引擎…", 13, Ui.TEXT_SOFT, false);
        systemTtsSummary.setPadding(0, Ui.dp(this, 10), 0, 0);
        sysCard.addView(systemTtsSummary);

        systemTtsDetail = Ui.tv(this, "", 12, Ui.MUTED, false);
        systemTtsDetail.setLineSpacing(Ui.dp(this, 3), 1.4f);
        systemTtsDetail.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 4));
        sysCard.addView(systemTtsDetail);

        LinearLayout sysBtns = Ui.row(this);
        sysBtns.setPadding(0, Ui.dp(this, 10), 0, 0);
        TextView openSys = Ui.primaryBtn(this, "打开系统朗读设置");
        openSys.setTextSize(14);
        openSys.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openSystemTtsSettings();
            }
        });
        TextView retry = Ui.ghostBtn(this, "重新检测");
        retry.setTextSize(14);
        retry.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                refreshSystemTts();
                Ui.toast(AdvancedDeveloperActivity.this, systemTtsSummary.getText().toString());
            }
        });
        LinearLayout.LayoutParams w1 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f);
        LinearLayout.LayoutParams w2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        w2.leftMargin = Ui.dp(this, 10);
        sysBtns.addView(openSys, w1);
        sysBtns.addView(retry, w2);
        sysCard.addView(sysBtns);

        page.addView(sysCard, cardLp());

        // ---- built-in offline neural voice card
        LinearLayout offCard = cardBox();
        LinearLayout.LayoutParams oclp = cardLp();
        oclp.topMargin = Ui.dp(this, 12);
        LinearLayout offHead = Ui.row(this);
        offHead.addView(Ui.tv(this, "诺眠离线语音（内置）", 15, Ui.TEXT, true));
        offHead.addView(Ui.flex(this));
        TextView offBadge = Ui.tv(this, "无需联网", 11, Ui.ACCENT, true);
        offBadge.setPadding(Ui.dp(this, 9), Ui.dp(this, 3), Ui.dp(this, 9), Ui.dp(this, 3));
        offBadge.setBackground(Ui.bg(Ui.ACCENT_SOFT, 10, this));
        offHead.addView(offBadge);
        offCard.addView(offHead);

        offlineTtsSummary = Ui.tv(this, "正在检查内置语音包…", 13, Ui.TEXT_SOFT, false);
        offlineTtsSummary.setPadding(0, Ui.dp(this, 10), 0, 0);
        offCard.addView(offlineTtsSummary);

        // Compact capability strip replaces the old wall of text.
        TextView offSpecs = Ui.tv(this, "Kokoro v1.1  ·  24 kHz  ·  11 条声线（8 中文 + 3 英文）  ·  中英混读", 11, Ui.ACCENT2, true);
        offSpecs.setLineSpacing(Ui.dp(this, 2), 1.25f);
        offSpecs.setBackground(Ui.bg(Ui.ACCENT2_SOFT, 10, this));
        offSpecs.setPadding(Ui.dp(this, 10), Ui.dp(this, 7), Ui.dp(this, 10), Ui.dp(this, 7));
        LinearLayout.LayoutParams oslp = Ui.lpMatchWrap();
        oslp.topMargin = Ui.dp(this, 9);
        offCard.addView(offSpecs, oslp);

        page.addView(offCard, oclp);

        // ---- cloud / user providers card
        LinearLayout provCard = cardBox();
        LinearLayout.LayoutParams pclp = cardLp();
        pclp.topMargin = Ui.dp(this, 12);

        provCard.addView(Ui.tv(this, "全部朗读引擎", 15, Ui.TEXT, true));
        providerNow = Ui.tv(this, "", 13, Ui.ACCENT, true);
        providerNow.setPadding(Ui.dp(this, 2), Ui.dp(this, 14), 0, Ui.dp(this, 10));
        provCard.addView(providerNow);

        providerBox = Ui.col(this);
        provCard.addView(providerBox);

        TextView addProvider = Ui.ghostBtn(this, "添加朗读引擎");
        addProvider.setTextSize(14);
        addProvider.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                chooseProviderType();
            }
        });
        LinearLayout.LayoutParams aplp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aplp.topMargin = Ui.dp(this, 4);
        provCard.addView(addProvider, aplp);
        page.addView(provCard, pclp);
    }

    /** Detect installed system TTS engines via PackageManager (no engine binding needed). */
    private void refreshSystemTts() {
        if (systemTtsSummary == null || systemTtsDetail == null) {
            return;
        }
        StringBuilder names = new StringBuilder();
        int n = 0;
        Set<String> seen = new HashSet<>();
        try {
            PackageManager pm = getPackageManager();
            List<ResolveInfo> ris = pm.queryIntentServices(
                    new Intent("android.intent.action.TTS_SERVICE"), 0);
            if (ris != null) {
                for (ResolveInfo ri : ris) {
                    if (ri == null || ri.serviceInfo == null) {
                        continue;
                    }
                    String pkg = ri.serviceInfo.packageName;
                    if (pkg == null || pkg.length() == 0 || !seen.add(pkg)) {
                        continue;
                    }
                    String label = pkg;
                    try {
                        CharSequence cs = ri.serviceInfo.loadLabel(pm);
                        if (cs != null && cs.toString().trim().length() > 0) {
                            label = cs.toString().trim() + "（" + pkg + "）";
                        }
                    } catch (Throwable ignored) {
                    }
                    if (names.length() > 0) {
                        names.append("\n");
                    }
                    names.append("· ").append(label);
                    n++;
                    if (n >= 8) {
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        if (n == 0) {
            systemTtsSummary.setText("未检测到系统 TTS 引擎");
            systemTtsSummary.setTextColor(Ui.DANGER);
            systemTtsDetail.setText("这台设备没有安装系统「文字转语音」引擎（模拟器上很常见）。诺眠会自动改用内置离线语音，也可以在下方添加云端朗读。");
        } else {
            systemTtsSummary.setText("检测到 " + n + " 个系统 TTS 引擎");
            systemTtsSummary.setTextColor(Ui.TEXT);
            systemTtsDetail.setText(names.toString() + "\n\n若播放失败，请确认其中至少一个引擎已启用，并已下载中文语音数据；失败时也会自动改用诺眠离线语音。");
        }
        refreshOfflineTts();
    }

    /** Show whether the bundled offline voice model is present in this APK. */
    private void refreshOfflineTts() {
        if (offlineTtsSummary == null) {
            return;
        }
        if (LocalTts.modelAvailable(this)) {
            offlineTtsSummary.setText("离线语音包已内置 · 立即可用（" + LocalTts.SPEAKER_COUNT + " 条声线：8 中文 + 3 英文）");
            offlineTtsSummary.setTextColor(Ui.TEXT);
        } else {
            offlineTtsSummary.setText("未找到内置语音包");
            offlineTtsSummary.setTextColor(Ui.DANGER);
        }
    }

    private void openSystemTtsSettings() {
        try {
            startActivity(new Intent("com.android.settings.TTS_SETTINGS"));
            return;
        } catch (Throwable ignored) {
        }
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_SETTINGS));
            Ui.toast(this, "请进入：系统设置 → 更多设置 / 无障碍 → 文字转语音（TTS）");
        } catch (Throwable t) {
            Ui.toast(this, "无法打开系统设置，请手动进入：系统设置 → 文字转语音（TTS）");
        }
    }

    // ------------------------------------------------------------ LLM section

    private void buildLlmSection(LinearLayout page) {
        page.addView(moduleSub("OpenAI 兼容 · 最多 3 个槽位"));
        LinearLayout card = cardBox();

        final List<LlmClient.LlmConfig> models = Prefs.llmModels(this);
        while (models.size() < Prefs.LLM_MAX_MODELS) {
            models.add(new LlmClient.LlmConfig());
        }
        final int count = Prefs.LLM_MAX_MODELS;
        final boolean isProInit = MeTab.isProActive(this);
        final int[] activeIdx = {isProInit ? Math.max(0, Math.min(Prefs.llmActiveIndex(this), count - 1)) : 0};
        final int[] curTab = {activeIdx[0]};
        final String[] testStates = new String[count];

        // ---- 顶部：模型 1 / 2 / 3 分段标签（两行文字：槽位名 + 配置 / 自检状态）
        final TextView[] tabViews = new TextView[count];
        LinearLayout tabRow = Ui.row(this);
        LinearLayout.LayoutParams trlp = Ui.lpMatchWrap();
        trlp.topMargin = Ui.dp(this, 10);
        tabRow.setLayoutParams(trlp);
        for (int i = 0; i < count; i++) {
            final int idx = i;
            final TextView tb = new TextView(this);
            tb.setGravity(android.view.Gravity.CENTER);
            tb.setTextSize(11.5f);
            tb.setMaxLines(2);
            tb.setLineSpacing(Ui.dp(this, 1), 1.2f);
            tb.setPadding(Ui.dp(this, 4), Ui.dp(this, 6), Ui.dp(this, 4), Ui.dp(this, 6));
            tb.setClickable(true);
            tb.setFocusable(true);
            tb.setContentDescription("模型 " + (i + 1));
            LinearLayout.LayoutParams tplp = new LinearLayout.LayoutParams(0, Ui.dp(this, 48), 1f);
            if (i > 0) {
                tplp.leftMargin = Ui.dp(this, 6);
            }
            tb.setLayoutParams(tplp);
            tb.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (idx > 0 && !MeTab.isProActive(AdvancedDeveloperActivity.this)) {
                        Ui.toast(AdvancedDeveloperActivity.this, "非会员仅可配置 1 个模型槽位，开通 NOMI PRO 解锁 3 槽位切换");
                        return;
                    }
                    // 切换前先把当前表单写回当前槽位草稿
                    models.set(curTab[0], readModel(fieldsOf(card)));
                    curTab[0] = idx;
                    loadModelToForm(models.get(idx), fieldsOf(card));
                    refreshLlmUi(card, models, tabViews, activeIdx, curTab, testStates);
                }
            });
            tabViews[i] = tb;
            tabRow.addView(tb);
        }
        card.addView(tabRow, Ui.lpMatchWrap());

        // ---- 状态行：当前槽位配置 / 自检状态 + 当前使用按钮
        LinearLayout statusRow = Ui.row(this);
        statusRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams srlp = Ui.lpMatchWrap();
        srlp.topMargin = Ui.dp(this, 8);
        statusRow.setLayoutParams(srlp);
        final TextView slotStatus = Ui.tv(this, "", 11, Ui.TEXT2, false);
        slotStatus.setTag("slotStatus");
        slotStatus.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        statusRow.addView(slotStatus);
        final TextView activeBtn = Ui.chip(this, "", false);
        activeBtn.setTextSize(11f);
        activeBtn.setTag("activeBtn");
        activeBtn.setPadding(Ui.dp(this, 12), Ui.dp(this, 6), Ui.dp(this, 12), Ui.dp(this, 6));
        activeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                activeIdx[0] = curTab[0];
                refreshLlmUi(card, models, tabViews, activeIdx, curTab, testStates);
            }
        });
        statusRow.addView(activeBtn);
        card.addView(statusRow, Ui.lpMatchWrap());

        // ---- 单个模型表单（只显示当前槽位；切换标签时自动保存 / 载入草稿）
        final EditText name = Ui.edit(this, "显示名（可选），如 主力模型", "", false);
        final EditText base = Ui.edit(this, "Base URL，如 https://api.openai.com/v1", "", false);
        base.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        final EditText key = Ui.edit(this, "API Key（仅保存在本机）", "", false);
        final EditText model = Ui.edit(this, "模型名，如 gpt-4o-mini / deepseek-chat", "", false);
        final EditText pin = Ui.edit(this, "输入单价：元 / 百万 tokens（可选）", "", false);
        final EditText pout = Ui.edit(this, "输出单价：元 / 百万 tokens（可选）", "", false);
        card.addView(Ui.field(this, "显示名", name));
        card.addView(Ui.field(this, "Base URL", base));
        card.addView(Ui.field(this, "API Key", key));
        card.addView(Ui.field(this, "模型", model));
        card.addView(Ui.field(this, "输入费率（元 / 百万 tokens）", pin));
        card.addView(Ui.field(this, "输出费率（元 / 百万 tokens）", pout));
        // 用 view tag 把 6 个输入框挂到 card 上，供切换 / 保存 / 测试使用
        card.setTag(new EditText[]{name, base, key, model, pin, pout});
        loadModelToForm(models.get(curTab[0]), fieldsOf(card));

        TextView testBtn = Ui.ghostBtn(this, "测试当前槽位模型连通性");
        testBtn.setTextSize(13);
        testBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final int tab = curTab[0];
                final LlmClient.LlmConfig cfg = readModel(fieldsOf(card));
                models.set(tab, cfg);
                if (!cfg.ok()) {
                    Ui.toast(AdvancedDeveloperActivity.this, "模型 " + (tab + 1) + " 配置不完整");
                    return;
                }
                testStates[tab] = "测试中…";
                refreshLlmUi(card, models, tabViews, activeIdx, curTab, testStates);
                Ui.toast(AdvancedDeveloperActivity.this, "正在测试模型 " + (tab + 1) + "…");
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        final boolean ok = LlmClient.test(cfg);
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                if (tab == curTab[0]) {
                                    testStates[tab] = ok ? "可用" : "不可用";
                                }
                                refreshLlmUi(card, models, tabViews, activeIdx, curTab, testStates);
                                Ui.toast(AdvancedDeveloperActivity.this, ok ? "模型 " + (tab + 1) + " 可用" : "模型 " + (tab + 1) + " 当前不可用");
                            }
                        });
                    }
                }, "nomi-llm-test").start();
            }
        });
        LinearLayout.LayoutParams tlp = Ui.lpMatchWrap();
        tlp.topMargin = Ui.dp(this, 4);
        card.addView(testBtn, tlp);

        // ---- 自检与故障自动切换
        LinearLayout opts = Ui.col(this);
        opts.setPadding(0, Ui.dp(this, 6), 0, 0);
        opts.addView(Ui.toggleRow(this, "调用前自检", "首次使用某个模型前先发一条极短的连通性检查；失败自动尝试下一个备用模型", Prefs.llmSelfCheck(this), new Ui.OnToggle() {
            @Override
            public void onChange(boolean on) {
                Prefs.setLlmSelfCheck(AdvancedDeveloperActivity.this, on);
                refreshLlmUi(card, models, tabViews, activeIdx, curTab, testStates);
            }
        }));
        opts.addView(Ui.toggleRow(this, "API 故障自动切换", "当前 API 不可用 / 报错时自动切换到下一个备用模型继续播放", Prefs.llmAutoFailover(this), new Ui.OnToggle() {
            @Override
            public void onChange(boolean on) {
                Prefs.setLlmAutoFailover(AdvancedDeveloperActivity.this, on);
                refreshLlmUi(card, models, tabViews, activeIdx, curTab, testStates);
            }
        }));
        card.addView(opts, Ui.lpMatchWrap());

        // ---- 用量与预估花销（合计集中展示）
        LinearLayout usageBox = Ui.col(this);
        usageBox.setBackground(Ui.bg(Ui.FILL, 12, this));
        usageBox.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
        LinearLayout.LayoutParams ulp = Ui.lpMatchWrap();
        ulp.topMargin = Ui.dp(this, 10);
        usageBox.setLayoutParams(ulp);
        usageBox.addView(Ui.tv(this, "Token 消耗与预估花销合计", 12.5f, Ui.TEXT, true));
        final TextView usageTv = Ui.tv(this, LlmClient.usageSummary(this), 11.5f, Ui.TEXT2, false);
        usageTv.setLineSpacing(Ui.dp(this, 2), 1.4f);
        usageTv.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));
        usageBox.addView(usageTv);
        TextView resetUsage = Ui.textBtn(this, "清零用量统计", Ui.TEXT2);
        resetUsage.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs.resetLlmUsage(AdvancedDeveloperActivity.this);
                usageTv.setText(LlmClient.usageSummary(AdvancedDeveloperActivity.this));
                Ui.toast(AdvancedDeveloperActivity.this, "已清零本机用量统计");
            }
        });
        usageBox.addView(resetUsage);
        card.addView(usageBox, ulp);

        TextView saveLlm = Ui.primaryBtn(this, "保存全部 AI 模型");
        saveLlm.setTextSize(14);
        saveLlm.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean proNow = MeTab.isProActive(AdvancedDeveloperActivity.this);
                models.set(curTab[0], readModel(fieldsOf(card)));
                List<LlmClient.LlmConfig> out = new ArrayList<>();
                int maxAllowed = proNow ? count : 1;
                for (int i = 0; i < count; i++) {
                    out.add(i < maxAllowed ? models.get(i) : new LlmClient.LlmConfig());
                }
                int saveActive = proNow ? activeIdx[0] : 0;
                activeIdx[0] = saveActive;
                Prefs.saveLlmModels(AdvancedDeveloperActivity.this, out);
                Prefs.setLlmActiveIndex(AdvancedDeveloperActivity.this, saveActive);
                LlmClient.bind(AdvancedDeveloperActivity.this);
                refreshLlmUi(card, models, tabViews, activeIdx, curTab, testStates);
                Ui.toast(AdvancedDeveloperActivity.this, proNow
                        ? ("已保存 " + count + " 个模型位（当前使用模型 " + (saveActive + 1) + "）")
                        : "已保存模型 1（开通 PRO 解锁多槽位切换）");
            }
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = Ui.dp(this, 10);
        card.addView(saveLlm, slp);

        refreshLlmUi(card, models, tabViews, activeIdx, curTab, testStates);
        page.addView(card, cardLp());
    }

    /** 统一 AI 模型模块的视图刷新：顶部标签状态、当前槽位状态行与「当前使用」按钮。 */
    private void refreshLlmUi(LinearLayout card, List<LlmClient.LlmConfig> models, TextView[] tabViews,
                              int[] activeIdx, int[] curTab, String[] testStates) {
        if (card == null || tabViews == null) {
            return;
        }
        EditText[] fields = fieldsOf(card);
        boolean selfCheck = Prefs.llmSelfCheck(this);
        boolean failover = Prefs.llmAutoFailover(this);
        boolean isPro = MeTab.isProActive(this);
        for (int i = 0; i < tabViews.length; i++) {
            boolean locked = i > 0 && !isPro;
            LlmClient.LlmConfig cfg = i == curTab[0] ? readModel(fields) : models.get(i);
            boolean configured = !locked && cfg != null && cfg.ok();
            boolean active = activeIdx[0] == i;
            boolean sel = curTab[0] == i;
            // 两行极简：第一行「圆点 + 模型 N」，第二行「使用中 / 备用 / 未配置 / PRO 解锁」
            String title = "模型 " + (i + 1);
            String shortState = locked ? "PRO 解锁" : (active ? "使用中" : (configured ? "备用" : "未配置"));
            tabViews[i].setText(title + "\n" + shortState);
            int dotColor = locked ? Ui.GOLD : (configured ? (active ? Ui.OK : Ui.GOLD) : Ui.TEXT3);
            GradientDrawable dot = new GradientDrawable();
            dot.setShape(GradientDrawable.OVAL);
            dot.setColor(dotColor);
            int ds = Ui.dp(this, 8);
            dot.setBounds(0, 0, ds, ds);
            tabViews[i].setCompoundDrawables(dot, null, null, null);
            tabViews[i].setCompoundDrawablePadding(Ui.dp(this, 5));
            tabViews[i].setTextColor(locked ? Ui.TEXT3 : (sel ? Ui.BRAND : (configured ? Ui.TEXT2 : Ui.TEXT3)));
            tabViews[i].setAlpha(locked ? 0.72f : 1f);
            tabViews[i].setTypeface(sel ? Ui.SANS_BOLD : Ui.SANS);
            tabViews[i].setBackground(sel ? Ui.bgStroke(Ui.CARD, 12, Ui.BRAND, 1.5f, this) : Ui.bg(Ui.FILL, 12, this));
        }
        TextView slotStatus = card.findViewWithTag("slotStatus");
        TextView activeBtn = card.findViewWithTag("activeBtn");
        int tab = curTab[0];
        LlmClient.LlmConfig cur = readModel(fields);
        boolean configured = cur.ok();
        String test = testStates != null && testStates[tab] != null && testStates[tab].length() > 0 ? testStates[tab] : "未测试";
        if (slotStatus != null) {
            slotStatus.setText("槽位 " + (tab + 1) + " · " + (configured ? "已配置" : "未配置") + " · 自检 " + test);
        }
        if (activeBtn != null) {
            boolean on = activeIdx[0] == tab;
            activeBtn.setText(on ? "当前使用" : "设为当前");
            activeBtn.setTextColor(on ? Ui.BRAND_INK : Ui.TEXT2);
            activeBtn.setBackground(on ? Ui.bg(Ui.BRAND, 999, this) : Ui.bg(Ui.CARD, 999, this));
        }
    }

    private static EditText[] fieldsOf(LinearLayout card) {
        Object t = card == null ? null : card.getTag();
        return t instanceof EditText[] ? (EditText[]) t : new EditText[0];
    }

    private static void loadModelToForm(LlmClient.LlmConfig cfg, EditText[] es) {
        if (cfg == null || es == null || es.length < 6) {
            return;
        }
        es[0].setText(cfg.name == null ? "" : cfg.name);
        es[1].setText(cfg.baseUrl == null ? "" : cfg.baseUrl);
        es[2].setText(cfg.apiKey == null ? "" : cfg.apiKey);
        es[3].setText(cfg.model == null ? "" : cfg.model);
        es[4].setText(priceText(cfg.priceIn));
        es[5].setText(priceText(cfg.priceOut));
    }

    /** 在线曲库（Jamendo 官方 API v3）配置：Client ID 抽离为可选项；未配置时自动降级为内置 CC0 精选 + Internet Archive 古典公版曲库。 */
    private void buildOnlineMusicSection(LinearLayout page) {
        page.addView(moduleSub("Jamendo 官方 API · 留空自动降级"));
        LinearLayout card = cardBox();
        final EditText cid = Ui.edit(this, "Jamendo Client ID（可选）", Prefs.jamendoClientId(this), false);
        card.addView(Ui.field(this, "Client ID", cid));
        TextView save = Ui.primaryBtn(this, "保存在线曲库配置", 42);
        save.setTextSize(13.5f);
        LinearLayout.LayoutParams slp = Ui.lpMatchWrap();
        slp.topMargin = Ui.dp(this, 10);
        save.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs.setJamendoClientId(AdvancedDeveloperActivity.this, text(cid));
                Ui.toast(AdvancedDeveloperActivity.this, text(cid).length() > 0
                        ? "已保存 Jamendo Client ID：发现页在线曲库将接入 Jamendo 官方 API"
                        : "已清空 Jamendo Client ID：在线曲库将只使用内置 CC0 精选与 Internet Archive 古典公版");
            }
        });
        card.addView(save, slp);
        page.addView(card, cardLp());
    }

    private static LlmClient.LlmConfig readModel(EditText[] es) {
        LlmClient.LlmConfig cfg = new LlmClient.LlmConfig();
        cfg.name = text(es[0]);
        cfg.baseUrl = text(es[1]);
        cfg.apiKey = text(es[2]);
        cfg.model = text(es[3]);
        cfg.priceIn = parsePrice(es[4]);
        cfg.priceOut = parsePrice(es[5]);
        return cfg;
    }

    private static String priceText(float v) {
        if (v <= 0f) {
            return "";
        }
        return String.valueOf(v);
    }

    private static float parsePrice(EditText e) {
        try {
            String t = text(e).replace("¥", "").replace("￥", "").replace(",", "");
            if (t.length() == 0) {
                return 0f;
            }
            float v = Float.parseFloat(t);
            return Float.isNaN(v) || v < 0f ? 0f : v;
        } catch (Throwable t) {
            return 0f;
        }
    }

    // ------------------------------------------------------------ Book AI (cleanup + characters)

    private void buildBookAiSection(LinearLayout page) {
        page.addView(moduleSub("全书一次性 AI 整理 · 支持后台运行与随时暂停 / 停止"));

        // 1. 清晰的风险与耗时/Token 费用说明卡
        LinearLayout notice = Ui.col(this);
        notice.setBackground(Ui.bgStroke(Ui.WARN_SOFT, 14, Ui.alpha(Ui.WARN, 0.35f), 0.9f, this));
        notice.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12));
        notice.addView(Ui.tv(this, "使用前必读：日常听书可以不用全书整理", 13.5f, Ui.WARN, true));
        TextView desc = Ui.tv(this,
                "• 诺眠的朗读基本功能（通读 / 扮演读书 / 说书 / 哄睡故事 / 翻译听）均建立在「实时小范围预读整理」之上——直接播放就能边听边整理、省时又省 Token，完全可以不用全书整理；\n"
                        + "• 本功能仅用于把整本书一次性逐章调用 AI 提前预处理完，篇幅越长耗时越久，消耗的 AI Token 与费用也越多；\n"
                        + "• 整理结果只写入本机缓存，绝不覆盖原书；开始后可随时退出本页，任务会在后台继续运行，随时回来查看进度或暂停、继续、停止。",
                11.5f, Ui.TEXT2, false);
        desc.setLineSpacing(Ui.dp(this, 2), 1.45f);
        desc.setPadding(0, Ui.dp(this, 6), 0, 0);
        notice.addView(desc, Ui.lpMatchWrap());
        page.addView(notice, cardLp());

        // 2. 后台整理实时进度卡（空闲时自动隐藏，运行/暂停/完成/停止时显示）
        orgStatusCard = cardBox();
        page.addView(orgStatusCard, cardLp());
        refreshOrganizeCard();

        // 3. 选择书籍主按钮卡
        LinearLayout card = cardBox();
        TextView pick = Ui.primaryBtn(this, "选择书籍并整理全书", 44);
        pick.setTextSize(14);
        pick.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (orgRunning) {
                    Ui.toast(AdvancedDeveloperActivity.this, "已有全书整理任务在后台运行，请先停止后再选择新书");
                    return;
                }
                openBookAiPicker();
            }
        });
        card.addView(pick, Ui.lpMatchWrap());
        page.addView(card, cardLp());
    }

    private void refreshOrganizeCard() {
        if (orgStatusCard == null) {
            return;
        }
        if (orgState == 0) {
            orgStatusCard.setVisibility(View.GONE);
            return;
        }
        orgStatusCard.setVisibility(View.VISIBLE);
        orgStatusCard.removeAllViews();

        LinearLayout head = Ui.row(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView bt = Ui.tv(this, "《" + orgBookTitle + "》 · " + orgModeLabel, 14, Ui.TEXT, true);
        bt.setSingleLine(true);
        bt.setEllipsize(TextUtils.TruncateAt.END);
        head.addView(bt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        String pillTxt = orgState == 1 ? "后台整理中"
                : (orgState == 2 ? "已暂停" : (orgState == 3 ? "已完成" : (orgState == 4 ? "已停止" : "失败")));
        int pillFg = orgState == 1 || orgState == 3 ? Ui.OK : (orgState == 2 ? Ui.GOLD : Ui.WARN);
        int pillBg = orgState == 1 || orgState == 3 ? Ui.OK_SOFT : (orgState == 2 ? Ui.GOLD_SOFT : Ui.WARN_SOFT);
        TextView pill = Ui.tv(this, pillTxt, 10.5f, pillFg, true);
        pill.setPadding(Ui.dp(this, 8), Ui.dp(this, 3), Ui.dp(this, 8), Ui.dp(this, 3));
        pill.setBackground(Ui.bg(pillBg, 999, this));
        head.addView(pill);
        orgStatusCard.addView(head, Ui.lpMatchWrap());

        int pct = orgTotal > 0 ? Math.max(0, Math.min(100, Math.round(orgDone * 100f / orgTotal))) : (orgState == 3 ? 100 : 0);
        String line = orgState == 3 || orgState == 4 || orgState == 5
                ? orgFinalMsg
                : (orgStageText + (orgTotal > 0 ? "（" + pct + "%）" : ""));
        TextView st = Ui.tv(this, line, 12, Ui.TEXT2, false);
        st.setLineSpacing(Ui.dp(this, 2), 1.4f);
        st.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 8));
        orgStatusCard.addView(st, Ui.lpMatchWrap());

        View bar = UiKit.progress(this, pct / 100f, 4);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 4));
        blp.bottomMargin = Ui.dp(this, 10);
        orgStatusCard.addView(bar, blp);

        if (orgRunning) {
            TextView bgTip = Ui.tv(this, "可安全返回或退出本页，任务会在后台继续整理；已完成章节会自动保留在缓存中。", 11, Ui.TEXT3, false);
            bgTip.setPadding(0, 0, 0, Ui.dp(this, 10));
            orgStatusCard.addView(bgTip, Ui.lpMatchWrap());

            LinearLayout btns = Ui.row(this);
            TextView pauseBtn = orgPaused ? Ui.primaryBtn(this, "继续整理", 40) : Ui.ghostBtn(this, "暂停", 40);
            pauseBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    orgPaused = !orgPaused;
                    orgState = orgPaused ? 2 : 1;
                    Ui.toast(AdvancedDeveloperActivity.this, orgPaused ? "已暂停全书整理（当前块完成后生效）" : "已继续全书整理");
                    refreshOrganizeCard();
                }
            });
            btns.addView(pauseBtn, new LinearLayout.LayoutParams(0, Ui.dp(this, 40), 1f));

            TextView stopBtn = Ui.dangerBtn(this, "停止");
            stopBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    orgStopRequested = true;
                    orgPaused = false;
                    Ui.toast(AdvancedDeveloperActivity.this, "正在停止全书整理，已完成的章节会保留…");
                    refreshOrganizeCard();
                }
            });
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, Ui.dp(this, 40), 1f);
            slp.leftMargin = Ui.dp(this, 10);
            btns.addView(stopBtn, slp);
            orgStatusCard.addView(btns, Ui.lpMatchWrap());
        } else {
            TextView clearBtn = Ui.ghostBtn(this, "关闭此状态提示", 38);
            clearBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    orgState = 0;
                    refreshOrganizeCard();
                }
            });
            orgStatusCard.addView(clearBtn, Ui.lpMatchWrap());
        }
    }

    private void openBookAiPicker() {
        dismissSheet();
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(this);
        TextView head = Ui.tv(this, "选择要整理的书", 17, Ui.TEXT, true);
        head.setPadding(0, 0, 0, Ui.dp(this, 4));
        box.addView(head);
        TextView sub = Ui.tv(this, "支持 TXT / EPUB；整理后的派生稿不会覆盖原始上传文件。", 12, Ui.MUTED, false);
        sub.setPadding(0, 0, 0, Ui.dp(this, 10));
        box.addView(sub);
        List<Library.Book> books = Library.list(this);
        List<Library.Book> usable = new ArrayList<>();
        for (Library.Book b : books) {
            if ("epub".equalsIgnoreCase(b.format) || "txt".equalsIgnoreCase(b.format)) {
                usable.add(b);
            }
        }
        if (usable.isEmpty()) {
            box.addView(Ui.tv(this, "书架上还没有 TXT / EPUB 书籍。请先在「资产」导入书籍，或在「发现」加入公版书后再回来。", 13, Ui.TEXT2, false));
        } else {
            for (final Library.Book b : usable) {
                String label = "《" + b.title + "》\n" + BookAi.cleanSummary(this, b.id);
                TextView opt = Ui.optionRow(this, label, false, false);
                opt.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        try {
                            if (holder[0] != null) {
                                holder[0].dismiss();
                            }
                        } catch (Throwable ignored) {
                        }
                        openModePickForOrganize(b.id);
                    }
                });
                box.addView(opt);
            }
        }
        TextView close = Ui.ghostBtn(this, "关闭");
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = Ui.dp(this, 8);
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissSheet();
            }
        });
        box.addView(close, clp);
        holder[0] = Ui.bottomSheet(this, "书稿整理与人物识别", box);
        sheet = holder[0];
    }

    /**
     * 「选择书籍并整理全书」第二步：必须明确声明这是对全书进行整理，并先询问用户要按哪一种朗读模式整理。
     * 整理会遵循所选模式的规则（通读=整理排版/断句，扮演读书=分轨旁白与人物，说书=说书文，哄睡=哄睡故事）。
     */
    private void openModePickForOrganize(final String bookId) {
        dismissSheet();
        final Library.Book b = Library.get(this, bookId);
        if (b == null) {
            Ui.toast(this, "找不到这本书，可能已被移除");
            return;
        }
        LinearLayout box = Ui.col(this);
        TextView head = Ui.tv(this, "全书整理 · 选择朗读模式", 17, Ui.TEXT, true);
        head.setPadding(0, 0, 0, Ui.dp(this, 4));
        box.addView(head);
        TextView sub = Ui.tv(this, "注意：接下来将对《" + b.title + "》进行全书整理（不是只整理当前章）。请选择要按哪一种朗读模式整理全书，整理规则会与播放时的实时改编保持一致：", 12, Ui.MUTED, false);
        sub.setLineSpacing(Ui.dp(this, 2), 1.4f);
        sub.setPadding(0, 0, 0, Ui.dp(this, 10));
        box.addView(sub);
        final String[] labels = new String[ScriptBuilder.MODES.length];
        for (int i = 0; i < ScriptBuilder.MODES.length; i++) {
            labels[i] = ScriptBuilder.MODE_LABELS[i];
        }
        for (int i = 0; i < ScriptBuilder.MODES.length; i++) {
            final String mode = ScriptBuilder.MODES[i];
            String desc;
            if (ScriptBuilder.MODE_READ.equals(mode)) {
                desc = "全书统一声线通读：AI 整理乱码、语序与断句，不改变原文情节";
            } else if (ScriptBuilder.MODE_ROLE.equals(mode)) {
                desc = "仅限于小说 / 史诗等叙事作品：AI 分轨旁白与人物对白，按人物形象与故事阶段推断声音";
            } else if (ScriptBuilder.MODE_THREE.equals(mode)) {
                desc = "全书改编为说书文：单一说书人，节奏鲜明、抑扬顿挫";
            } else if (ScriptBuilder.MODE_TRANSLATE.equals(mode)) {
                desc = "全书实时翻译为自然流畅的中文：按预读窗口缓存译文，并自动匹配中文 TTS 声线朗读";
            } else {
                desc = "全书改编为哄睡故事：融入磨耳朵韵律与睡前心理引导";
            }
            String label = ScriptBuilder.MODE_LABELS[i] + "\n" + desc;
            TextView opt = Ui.optionRow(this, label, false, false);
            opt.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dismissSheet();
                    openBookAiConfirm(bookId, mode);
                }
            });
            box.addView(opt);
        }
        TextView close = Ui.ghostBtn(this, "取消");
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissSheet();
            }
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = Ui.dp(this, 8);
        box.addView(close, clp);
        sheet = Ui.bottomSheet(this, "全书整理（按朗读模式）", box);
    }

    private void openBookAiConfirm(final String bookId, final String mode) {
        final Library.Book b = Library.get(this, bookId);
        if (b == null) {
            Ui.toast(this, "找不到这本书，可能已被移除");
            return;
        }
        final ProgressDialog wait = new ProgressDialog(this);
        wait.setMessage("正在估算字数与费用…");
        wait.setCancelable(false);
        try {
            wait.show();
        } catch (Throwable ignored) {
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                BookAi.Estimate est = null;
                final String[] err = new String[]{""};
                try {
                    est = BookAi.estimate(AdvancedDeveloperActivity.this, b, Prefs.llmPriceIn(AdvancedDeveloperActivity.this), Prefs.llmPriceOut(AdvancedDeveloperActivity.this));
                } catch (Throwable t) {
                    err[0] = t.getMessage() == null ? t.toString() : t.getMessage();
                }
                if (est == null) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                wait.dismiss();
                            } catch (Throwable ignored) {
                            }
                            if (!isFinishing()) {
                                Ui.toast(AdvancedDeveloperActivity.this, "无法读取书稿：" + err[0]);
                            }
                        }
                    });
                    return;
                }
                final BookAi.Estimate fEst = est;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            wait.dismiss();
                        } catch (Throwable ignored) {
                        }
                        if (!isFinishing()) {
                            showBookAiConfirmSheet(b, fEst, mode);
                        }
                    }
                });
            }
        }, "nomi-bookai-estimate").start();
    }

    private void showBookAiConfirmSheet(final Library.Book b, final BookAi.Estimate est, final String mode) {
        dismissSheet();
        LinearLayout box = Ui.col(this);
        TextView msg = Ui.tv(this, "全书整理 · 朗读模式：「" + ScriptBuilder.modeLabel(mode) + "」\n" + ScriptBuilder.modeHint(mode) + "\n\n" + est.summary(b.title), 13, Ui.TEXT_SOFT, false);
        msg.setLineSpacing(Ui.dp(this, 3), 1.45f);
        box.addView(msg);
        if (!NarrationGenerator.aiAvailable(this)) {
            TextView warn = Ui.tv(this, "尚未配置可用的 AI 接口（Base URL / API Key / 模型）：本次只会执行本地规则排版与本地角色提取，不会产生 API 费用。配置 AI 后可重新整理（会覆盖当前整理稿）。", 12, Ui.WARN, false);
            warn.setLineSpacing(Ui.dp(this, 3), 1.4f);
            LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            wlp.topMargin = Ui.dp(this, 10);
            box.addView(warn, wlp);
        }
        TextView restore = Ui.textBtn(this, "清除整理稿，恢复使用原文", Ui.TEXT2);
        restore.setPadding(Ui.dp(this, 2), Ui.dp(this, 12), Ui.dp(this, 2), Ui.dp(this, 2));
        restore.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                BookAi.clear(AdvancedDeveloperActivity.this, b.id);
                dismissSheet();
                Ui.toast(AdvancedDeveloperActivity.this, "已清除《" + b.title + "》的整理稿，恢复使用原文");
            }
        });
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = Ui.dp(this, 6);
        box.addView(restore, rlp);
        TextView cancel = Ui.ghostBtn(this, "取消");
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissSheet();
            }
        });
        TextView go = Ui.primaryBtn(this, "确认并开始整理", 46);
        go.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissSheet();
                runBookAi(b.id, mode);
            }
        });
        box.addView(Ui.sheetActions(this, cancel, go));
        sheet = Ui.bottomSheet(this, "确认整理全书《" + b.title + "》", box);
    }

    private void runBookAi(final String bookId, final String mode) {
        final Library.Book b = Library.get(this, bookId);
        if (b == null) {
            Ui.toast(this, "找不到这本书，可能已被移除");
            return;
        }
        if (orgRunning) {
            Ui.toast(this, "已有全书整理任务正在后台运行");
            return;
        }
        final Context app = getApplicationContext();
        orgRunning = true;
        orgPaused = false;
        orgStopRequested = false;
        orgBookTitle = b.title == null ? "未命名" : b.title;
        orgModeLabel = ScriptBuilder.modeLabel(mode);
        orgStageText = "正在初始化书稿与人物识别…";
        orgDone = 0;
        orgTotal = Math.max(1, b.totalChapters);
        orgState = 1;
        orgFinalMsg = "";

        try {
            switchModule(3);
        } catch (Throwable ignored) {
        }
        refreshOrganizeCard();
        orgUiHandler.removeCallbacks(orgPoll);
        orgUiHandler.postDelayed(orgPoll, 500L);
        Ui.toast(this, "已开始后台整理《" + orgBookTitle + "》，可随时退出本页，任务会继续运行");

        final NarrationGenerator.OrganizeControl ctrl = new NarrationGenerator.OrganizeControl() {
            @Override
            public boolean isPaused() {
                return orgPaused;
            }

            @Override
            public boolean isStopped() {
                return orgStopRequested;
            }
        };

        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    LlmClient.bind(app);
                    LlmClient.LlmConfig primary = Prefs.llmPrimary(app);
                    BookAi.CleanResult res = BookAi.cleanAndRecognize(app, b, primary, primary.priceIn, primary.priceOut, new BookAi.Progress() {
                        @Override
                        public void onProgress(final String stage, final int done, final int total) {
                            orgTotal = Math.max(1, total);
                            orgDone = done;
                            if ("characters".equals(stage)) {
                                orgStageText = "正在识别书中角色与人物形象…";
                            } else if ("clean".equals(stage)) {
                                orgStageText = "正在整理排版与段落 · 第 " + done + " / " + total + " 章";
                            } else if ("done".equals(stage)) {
                                orgStageText = "角色识别完成，准备按「" + orgModeLabel + "」逐章整理…";
                            }
                        }
                    });
                    if (orgStopRequested) {
                        orgState = 4;
                        orgFinalMsg = "已手动停止；已完成的部分已保存在本机缓存。";
                        return;
                    }
                    final Library.Book b2 = Library.get(app, bookId);
                    if (b2 != null) {
                        BookParser.BookContent bc2 = Library.parseBook(app, b2);
                        final List<Characters.CharacterInfo> chars2 = Characters.load(app, bookId);
                        orgDone = 0;
                        orgTotal = Math.max(1, bc2.chapters.size());
                        orgStageText = "正在按「" + orgModeLabel + "」整理全书 · 第 0 / " + orgTotal + " 章";
                        NarrationGenerator.organizeBook(app, b2, bc2, mode, chars2, new NarrationGenerator.OrganizeProgress() {
                            @Override
                            public void onProgress(final int chapter, final int total) {
                                orgDone = chapter;
                                orgTotal = Math.max(1, total);
                                orgStageText = "正在按「" + orgModeLabel + "」整理全书 · 第 " + chapter + " / " + total + " 章";
                            }
                        }, ctrl);
                    }
                    if (orgStopRequested) {
                        orgState = 4;
                        orgFinalMsg = "已停止（已完成 " + orgDone + " / " + orgTotal + " 章，已生成缓存保留在本机）。";
                    } else {
                        orgDone = orgTotal;
                        orgState = 3;
                        orgFinalMsg = (res != null ? res.summary() : "整理完成")
                                + " · 已按「" + orgModeLabel + "」写入本机缓存，播放时直接命中。";
                    }
                } catch (Throwable err) {
                    orgState = 5;
                    orgFinalMsg = "整理失败：" + (err.getMessage() == null ? err.toString() : err.getMessage());
                } finally {
                    orgRunning = false;
                    orgPaused = false;
                }
            }
        }, "nomi-bookai-bg");
        t.setDaemon(true);
        t.start();
    }

    // ------------------------------------------------------------ helpers

    private static String text(EditText e) {
        return e.getText() == null ? "" : e.getText().toString().trim();
    }

    private static boolean hasInvalidProxyLine(String lines) {
        if (lines == null) {
            return false;
        }
        for (String row : lines.split("\\r?\\n")) {
            String t = row == null ? "" : row.trim();
            if (t.length() == 0 || t.startsWith("#")) {
                continue;
            }
            String[] parts = t.split("\\|", -1);
            String url = parts.length >= 2 ? parts[1].trim() : parts[0].trim();
            if (url.length() > 0 && !url.startsWith("http")) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------ provider list

    private void refreshProviders() {
        if (providerBox == null) {
            return;
        }
        List<TtsProviders.Provider> list = Prefs.providers(this);
        TtsProviders.Provider active = Prefs.activeProvider(this);
        providerNow.setText("当前使用：" + (active == null ? "系统朗读（内置）" : active.name + "（" + active.typeLabel() + "）"));
        providerBox.removeAllViews();
        for (final TtsProviders.Provider p : list) {
            final boolean isActive = p.id != null && p.id.equals(active == null ? "" : active.id);
            boolean isSystem = "system".equals(p.id);
            boolean isBuiltin = "builtin".equals(p.id);
            final boolean isNomi = "nomi".equals(p.type) || TtsProviders.NOMI_ID.equals(p.id);
            boolean locked = isSystem || isBuiltin;
            LinearLayout row = Ui.row(this);
            if (isActive) {
                row.setBackground(Ui.bgStroke(Ui.ACCENT_SOFT, 14, Ui.ACCENT, 1, this));
            } else {
                row.setBackground(Ui.bg(Ui.SURFACE2, 14, this));
            }
            row.setPadding(Ui.dp(this, 13), Ui.dp(this, 11), Ui.dp(this, 10), Ui.dp(this, 11));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = Ui.dp(this, 8);
            row.setLayoutParams(lp);
            row.setClickable(true);
            row.setFocusable(true);
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (isNomi && !MeTab.isProActive(AdvancedDeveloperActivity.this)) {
                        MeTab.showProLockDialog(AdvancedDeveloperActivity.this, "nomi_tts（PRO专享）",
                                "nomi_tts 的云端声线与多线路代理需要持续的服务器与模型成本，所以放进了 NOMI PRO；不赞助也能照常用系统朗读、离线语音和自己的云端接口。");
                        return;
                    }
                    Prefs.setActiveProviderId(AdvancedDeveloperActivity.this, p.id);
                    refreshProviders();
                    Ui.toast(AdvancedDeveloperActivity.this, "已切换朗读引擎：" + p.name);
                }
            });

            View mark = new View(this);
            GradientDrawable md = new GradientDrawable();
            md.setShape(GradientDrawable.OVAL);
            if (isActive) {
                md.setColor(Ui.ACCENT);
            } else {
                md.setColor(0x00000000);
                md.setStroke(Math.max(1, Ui.dp(this, 1.5f)), Ui.MUTED);
            }
            mark.setBackground(md);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(Ui.dp(this, 11), Ui.dp(this, 11));
            mlp.rightMargin = Ui.dp(this, 10);
            row.addView(mark, mlp);

            LinearLayout col = Ui.col(this);
            col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            col.addView(Ui.tv(this, p.name == null || p.name.length() == 0 ? "未命名引擎" : p.name, 14, Ui.TEXT, true));
            String sub = p.typeLabel();
            if (isBuiltin) {
                sub = "内置离线语音 · 无需联网";
            }
            if (isNomi) {
                sub = "PRO 专享 · " + TtsProviders.enabledProxyCount(p) + " 条已启用线路";
                if (!MeTab.isProActive(AdvancedDeveloperActivity.this)) {
                    sub += " · 需 PRO";
                }
                if ((p.apiKey == null || p.apiKey.trim().length() == 0) && TtsProviders.enabledProxyCount(p) == 0) {
                    sub += " · 待配置 API Key";
                }
            }
            if (!locked && !isNomi && p.model != null && p.model.trim().length() > 0) {
                sub += " · " + p.model.trim();
            }
            if (isActive) {
                sub += " · 使用中";
            }
            TextView subTv = Ui.tv(this, sub, 11, isActive ? Ui.ACCENT : Ui.MUTED, false);
            subTv.setPadding(0, Ui.dp(this, 2), 0, 0);
            col.addView(subTv);
            row.addView(col);

            if (!locked) {
                TextView edit = Ui.tv(this, "编辑", 13, Ui.ACCENT, true);
                edit.setPadding(Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 6), Ui.dp(this, 8));
                edit.setBackground(Ui.bg(0x00000000, 10, this));
                edit.setClickable(true);
                edit.setFocusable(true);
                edit.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openProviderEdit(p, false);
                    }
                });
                row.addView(edit);
                TextView del = Ui.tv(this, "删除", 13, Ui.DANGER, true);
                del.setPadding(Ui.dp(this, 6), Ui.dp(this, 8), Ui.dp(this, 4), Ui.dp(this, 8));
                del.setBackground(Ui.bg(0x00000000, 10, this));
                del.setClickable(true);
                del.setFocusable(true);
                del.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        confirmDeleteProvider(p);
                    }
                });
                row.addView(del);
            }
            providerBox.addView(row);
        }
    }

    // ------------------------------------------------------------ provider sheets

    private void confirmDeleteProvider(final TtsProviders.Provider p) {
        dismissSheet();
        LinearLayout box = Ui.col(this);
        TextView msg = Ui.tv(this, "删除朗读引擎「" + p.name + "」？\n其中保存的 API Key 也会一并移除，且无法恢复。", 14, Ui.TEXT_SOFT, false);
        msg.setLineSpacing(Ui.dp(this, 4), 1.3f);
        box.addView(msg);

        TextView cancel = Ui.ghostBtn(this, "取消");
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissSheet();
            }
        });
        TextView del = Ui.dangerBtn(this, "删除");
        del.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissSheet();
                List<TtsProviders.Provider> list = Prefs.providers(AdvancedDeveloperActivity.this);
                List<TtsProviders.Provider> keep = new ArrayList<>();
                for (TtsProviders.Provider x : list) {
                    boolean protectedProvider = "system".equals(x.id) || "builtin".equals(x.id)
                            || TtsProviders.NOMI_ID.equals(x.id) || "nomi".equals(x.type);
                    if (x.id == null || !x.id.equals(p.id) || protectedProvider) {
                        keep.add(x);
                    }
                }
                Prefs.saveProviders(AdvancedDeveloperActivity.this, keep);
                if (p.id != null && p.id.equals(Prefs.activeProviderId(AdvancedDeveloperActivity.this))) {
                    Prefs.setActiveProviderId(AdvancedDeveloperActivity.this, "system");
                }
                refreshProviders();
                Ui.toast(AdvancedDeveloperActivity.this, "已删除朗读引擎");
            }
        });
        box.addView(Ui.sheetActions(this, cancel, del));
        sheet = Ui.bottomSheet(this, "删除朗读引擎", box);
    }

    private void chooseProviderType() {
        dismissSheet();
        final String[] labels = {"OpenAI 兼容接口　·　OpenAI / 硅基流动 / 其他", "ElevenLabs", "自定义 HTTP 接口"};
        final String[] types = {"openai", "elevenlabs", "custom"};
        LinearLayout box = Ui.col(this);
        for (int i = 0; i < labels.length; i++) {
            final int which = i;
            TextView opt = Ui.optionRow(this, labels[i], false, false);
            opt.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dismissSheet();
                    TtsProviders.Provider p = new TtsProviders.Provider();
                    p.id = "p" + System.currentTimeMillis();
                    p.type = types[which];
                    if ("openai".equals(p.type)) {
                        p.name = "OpenAI 兼容 TTS";
                        p.baseUrl = "https://api.openai.com/v1";
                        p.model = "tts-1";
                        p.voice = "alloy";
                        p.voiceAnalyst = "onyx";
                        p.voiceCompanion = "nova";
                    } else if ("elevenlabs".equals(p.type)) {
                        p.name = "ElevenLabs";
                        p.baseUrl = "https://api.elevenlabs.io/v1";
                        p.model = "eleven_multilingual_v2";
                        p.voice = "21m00Tcm4TlvDq8ikWAM";
                        p.voiceAnalyst = "onwK4e9ZLuTAKqWW03F9";
                        p.voiceCompanion = "EXAVITQu4vr4xnSDxMaL";
                    } else {
                        p.name = "自定义朗读";
                        p.baseUrl = "";
                        p.bodyTemplate = "{\"text\":\"{{text}}\",\"voice\":\"{{voice}}\",\"speed\":{{speed}},\"emotion\":\"{{emotion}}\",\"pitch\":{{pitch}}}";
                        p.headersJson = "{\"Authorization\":\"Bearer {{apiKey}}\"}";
                    }
                    openProviderEdit(p, true);
                }
            });
            box.addView(opt);
        }
        sheet = Ui.bottomSheet(this, "添加朗读引擎", box);
    }

    /** Edit or create a provider. isNew=true means append to the list on save. */
    private void openProviderEdit(final TtsProviders.Provider p, final boolean isNew) {
        if ("system".equals(p.id)) {
            Ui.toast(this, "内置系统朗读使用手机自带的 TTS，可在系统设置中调整语音与语速");
            return;
        }
        if ("builtin".equals(p.id)) {
            Ui.toast(this, "诺眠离线语音已内置在应用中，无需配置；在列表中点选即可启用");
            return;
        }
        final boolean isNomi = "nomi".equals(p.type) || TtsProviders.NOMI_ID.equals(p.id);
        if (isNomi && !MeTab.isProActive(this)) {
            MeTab.showProLockDialog(this, "nomi_tts（PRO专享）",
                    "nomi_tts 的云端声线与多线路代理需要持续的服务器与模型成本，所以放进了 NOMI PRO；不订阅也可以继续使用系统朗读、离线语音和自定义接口。");
            return;
        }
        dismissSheet();
        LinearLayout box = Ui.col(this);
        final EditText eName = Ui.edit(this, "名称（显示在列表里）", p.name, false);
        final EditText eBase = Ui.edit(this, "Base URL / 请求地址", p.baseUrl, false);
        eBase.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        final EditText eKey = Ui.edit(this, "API Key（仅保存在本机）", p.apiKey, false);
        final EditText eModel = Ui.edit(this, "模型 / model", p.model, false);
        final EditText eVoice = Ui.edit(this, "默认音色（voice）", p.voice, false);
        final EditText eAnalyst = Ui.edit(this, "三人解说的「理性梳理」音色（可选）", p.voiceAnalyst, false);
        final EditText eCompanion = Ui.edit(this, "三人解说的「感性共鸣」音色（可选）", p.voiceCompanion, false);
        final EditText eBody = Ui.edit(this, "请求体模板 {{text}} {{voice}} {{speed}} {{emotion}} {{pitch}} {{model}} {{apiKey}}", p.bodyTemplate, true);
        final EditText eHeaders = Ui.edit(this, "请求头 JSON，如 {\"Authorization\":\"Bearer {{apiKey}}\"}", p.headersJson, true);
        final EditText eProxies = Ui.edit(this, "每行一条：名称 | Base URL | API Key | 启用(1/0)",
                TtsProviders.proxiesToLines(p.proxiesJson), true);

        box.addView(Ui.field(this, "名称", eName));
        box.addView(Ui.field(this, "Base URL / 请求地址", eBase));
        box.addView(Ui.field(this, "API Key", eKey));
        box.addView(Ui.field(this, "模型", eModel));
        box.addView(Ui.field(this, "默认音色", eVoice));

        boolean isOpenai = "openai".equals(p.type);
        boolean isEleven = "elevenlabs".equals(p.type);
        boolean isCustom = "custom".equals(p.type);
        if (isNomi) {
            box.addView(Ui.field(this, "多人/多代理线路（每行一条，可启用多条）", eProxies));
            TextView note = Ui.tv(this, "nomi_tts 预留接口：按 OpenAI 兼容 /audio/speech 调用。API Key 可稍后填写；线路格式「名称 | Base URL | API Key | 启用(1/0)」，也支持只写「Base URL」或「名称 | Base URL」。请求时按轮询选择已启用线路，失败会自动切换到下一条。", 12, Ui.MUTED, false);
            note.setLineSpacing(Ui.dp(this, 3), 1.4f);
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            nlp.bottomMargin = Ui.dp(this, 6);
            box.addView(note, nlp);
        }
        if (isOpenai || isEleven) {
            box.addView(Ui.field(this, "三人解说 · 理性梳理音色", eAnalyst));
            box.addView(Ui.field(this, "三人解说 · 感性共鸣音色", eCompanion));
            TextView note = Ui.tv(this, isOpenai
                    ? "按 OpenAI /audio/speech 规范调用（POST {Base URL}/audio/speech，model/input/voice/speed，返回 mp3）。普通朗读用默认音色；扮演读书时可在「角色」里为每个角色单独填写音色（voice）。"
                    : "按 ElevenLabs /v1/text-to-speech/{voice_id} 调用，返回 mp3。普通朗读用默认音色；扮演读书时可在「角色」里为每个角色填写 voice_id。",
                    12, Ui.MUTED, false);
            note.setLineSpacing(Ui.dp(this, 3), 1.4f);
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            nlp.bottomMargin = Ui.dp(this, 6);
            box.addView(note, nlp);
        }
        if (isCustom) {
            box.addView(Ui.field(this, "三人解说 · 理性梳理音色", eAnalyst));
            box.addView(Ui.field(this, "三人解说 · 感性共鸣音色", eCompanion));
            box.addView(Ui.field(this, "请求体模板（JSON，支持占位符）", eBody));
            box.addView(Ui.field(this, "请求头（JSON，值支持 {{apiKey}} / {{model}}）", eHeaders));
            TextView note = Ui.tv(this, "响应可以是音频二进制（audio/mpeg 等），也可以是 JSON：{\"audio_base64\":\"...\"} 或 {\"audio_url\":\"https://...\"}。语速、音高、情绪已通过模板占位符传入，由你的接口自行决定如何使用。", 12, Ui.MUTED, false);
            note.setLineSpacing(Ui.dp(this, 3), 1.4f);
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            nlp.bottomMargin = Ui.dp(this, 6);
            box.addView(note, nlp);
        }

        TextView cancel = Ui.ghostBtn(this, "取消");
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissSheet();
            }
        });
        TextView save = Ui.primaryBtn(this, isNew ? "添加并启用" : "保存");
        save.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean ok = saveProvider(p, isNew, eName, eBase, eKey, eModel, eVoice, eAnalyst, eCompanion, eBody, eHeaders, eProxies);
                if (ok) {
                    dismissSheet();
                }
            }
        });
        box.addView(Ui.sheetActions(this, cancel, save));
        sheet = Ui.bottomSheet(this, (isNew ? "添加" : "编辑") + "朗读引擎 · " + p.typeLabel(), box);
    }

    /** Returns true when saved; shows a toast and returns false when validation fails. */
    private boolean saveProvider(TtsProviders.Provider src, boolean isNew, EditText eName, EditText eBase, EditText eKey,
                                 EditText eModel, EditText eVoice, EditText eAnalyst, EditText eCompanion,
                                 EditText eBody, EditText eHeaders, EditText eProxies) {
        TtsProviders.Provider p = new TtsProviders.Provider();
        p.id = src.id;
        p.type = src.type;
        p.name = text(eName);
        p.baseUrl = text(eBase);
        p.apiKey = text(eKey);
        p.model = text(eModel);
        p.voice = text(eVoice);
        p.voiceAnalyst = text(eAnalyst);
        p.voiceCompanion = text(eCompanion);
        p.bodyTemplate = text(eBody);
        p.headersJson = text(eHeaders);
        String proxyLines = text(eProxies);
        p.proxiesJson = "nomi".equals(p.type) ? TtsProviders.linesToProxies(proxyLines) : "";
        if ("nomi".equals(p.type)) {
            p.id = TtsProviders.NOMI_ID;
            p.name = TtsProviders.NOMI_NAME;
            if ((p.baseUrl.length() > 0 && !p.baseUrl.startsWith("http")) || hasInvalidProxyLine(proxyLines)) {
                Ui.toast(this, "nomi_tts 的 Base URL / 线路地址需要以 http 开头");
                return false;
            }
            if (TtsProviders.enabledProxyCount(p) == 0) {
                Ui.toast(this, "请至少填写并启用一条 nomi_tts 线路（可先填写 Base URL，API Key 稍后补）");
                return false;
            }
            if (p.model.length() == 0) {
                p.model = "tts-1";
            }
            if (p.voice.length() == 0) {
                p.voice = "alloy";
            }
        }
        if (p.name.length() == 0) {
            p.name = p.typeLabel();
        }
        if ("custom".equals(p.type) && !p.baseUrl.startsWith("http")) {
            Ui.toast(this, "自定义接口需要填写以 http 开头的请求地址");
            return false;
        }
        if (("openai".equals(p.type) || "elevenlabs".equals(p.type)) && !p.baseUrl.startsWith("http")) {
            Ui.toast(this, "请填写以 http 开头的 Base URL");
            return false;
        }
        List<TtsProviders.Provider> list = Prefs.providers(this);
        boolean replaced = false;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).id != null && list.get(i).id.equals(p.id)) {
                list.set(i, p);
                replaced = true;
                break;
            }
        }
        if (!replaced) {
            list.add(p);
        }
        Prefs.saveProviders(this, list);
        if (isNew && !replaced) {
            Prefs.setActiveProviderId(this, p.id);
        }
        refreshProviders();
        Ui.toast(this, isNew ? "已添加并启用朗读引擎：" + p.name : "朗读引擎已保存");
        return true;
    }
}
