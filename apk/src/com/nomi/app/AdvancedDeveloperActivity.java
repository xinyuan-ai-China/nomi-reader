package com.nomi.app;

import android.app.Activity;
import android.app.Dialog;
import android.app.ProgressDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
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
            openBookAiConfirm(bid);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!Ui.ensureTheme(this)) {
            return;
        }
        refreshSystemTts();
        refreshProviders();
    }

    @Override
    protected void onDestroy() {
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

        // 顶部栏：返回 36 + 标题 15/600
        LinearLayout bar = Ui.row(this);
        bar.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 16), Ui.dp(this, 8));
        TextView back = Ui.iconCircle(this, "‹");
        back.setTextSize(22);
        back.setContentDescription("返回");
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        bar.addView(back);
        LinearLayout titles = Ui.col(this);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = Ui.dp(this, 10);
        titles.setLayoutParams(tlp);
        titles.addView(Ui.tv(this, "高级与开发者", 15, Ui.TEXT, true));
        TextView sub = Ui.tv(this, "工程参数 · 仅保存在本机 · 不会上传", 11, Ui.TEXT3, false);
        sub.setPadding(0, Ui.dp(this, 2), 0, 0);
        titles.addView(sub);
        bar.addView(titles);
        root.addView(bar, Ui.lpMatchWrap());

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        sv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout page = Ui.col(this);
        page.setPadding(Ui.dp(this, 20), Ui.dp(this, 4), Ui.dp(this, 20), Ui.dp(this, 40));
        sv.addView(page, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        buildTtsSection(page);
        buildLlmSection(page);
        buildBookAiSection(page);

        TextView foot = Ui.tv(this, "播放相关设置（朗读模式、声线、语速、混音、定时等）都在播放页右上角「⋯」的播放设置里；这里保留朗读引擎、AI 接口与书稿整理等工程参数。", 11, Ui.TEXT3, false);
        foot.setLineSpacing(Ui.dp(this, 2), 1.45f);
        foot.setPadding(Ui.dp(this, 2), Ui.dp(this, 18), Ui.dp(this, 2), 0);
        page.addView(foot, Ui.lpMatchWrap());

        root.addView(sv);
        return root;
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
        page.addView(sectionHeader("朗读引擎"));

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

        TextView sysNote = Ui.tv(this, "v1.1.0 起默认使用系统朗读（内置）：播放时会自动尝试所有系统 TTS 引擎并优先中文；不可用时自动改用下方「诺眠离线语音」，无需额外设置。", 12, Ui.MUTED, false);
        sysNote.setLineSpacing(Ui.dp(this, 3), 1.4f);
        LinearLayout.LayoutParams snlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        snlp.topMargin = Ui.dp(this, 12);
        sysCard.addView(sysNote, snlp);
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
        TextView offSpecs = Ui.tv(this, "Kokoro v1.1-zh  ·  24 kHz  ·  8 个中文音色  ·  中英混读", 11, Ui.ACCENT2, true);
        offSpecs.setLineSpacing(Ui.dp(this, 2), 1.25f);
        offSpecs.setBackground(Ui.bg(Ui.ACCENT2_SOFT, 10, this));
        offSpecs.setPadding(Ui.dp(this, 10), Ui.dp(this, 7), Ui.dp(this, 10), Ui.dp(this, 7));
        LinearLayout.LayoutParams oslp = Ui.lpMatchWrap();
        oslp.topMargin = Ui.dp(this, 9);
        offCard.addView(offSpecs, oslp);

        TextView offDetail = Ui.tv(this, "随安装包内置的离线神经网络语音（sherpa-onnx + Kokoro-82M-v1.1-zh int8，Apache-2.0），不依赖系统 TTS、无需联网或下载。v1.1-zh 的 100 个专业中文说话人中精选 8 个（4 女声 + 4 男声，编号 0–7，可在角色声线里选用）；系统朗读不可用时自动接管。", 12, Ui.MUTED, false);
        offDetail.setLineSpacing(Ui.dp(this, 3), 1.4f);
        offDetail.setPadding(0, Ui.dp(this, 9), 0, 0);
        offCard.addView(offDetail);
        page.addView(offCard, oclp);

        // ---- cloud / user providers card
        LinearLayout provCard = cardBox();
        LinearLayout.LayoutParams pclp = cardLp();
        pclp.topMargin = Ui.dp(this, 12);

        provCard.addView(Ui.tv(this, "全部朗读引擎", 15, Ui.TEXT, true));
        TextView hint = Ui.tv(this, "点选即可切换当前使用的引擎（默认「系统朗读（内置）」）。「nomi_tts（PRO专享）」预留 API Key 与多线路代理，可一次启用多条线路并自动轮换/故障转移；也可以添加自己的云端朗读接口。未配置或调用失败时会自动退回本地朗读。API Key 只保存在本机。", 12, Ui.MUTED, false);
        hint.setLineSpacing(Ui.dp(this, 3), 1.4f);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.topMargin = Ui.dp(this, 6);
        provCard.addView(hint, hlp);

        providerNow = Ui.tv(this, "", 13, Ui.ACCENT, true);
        providerNow.setPadding(Ui.dp(this, 2), Ui.dp(this, 14), 0, Ui.dp(this, 10));
        provCard.addView(providerNow);

        providerBox = Ui.col(this);
        provCard.addView(providerBox);

        TextView addProvider = Ui.ghostBtn(this, "＋ 添加朗读引擎");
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
            offlineTtsSummary.setText("离线语音包已内置 · 立即可用（" + LocalTts.SPEAKER_COUNT + " 个中文音色）");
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
        page.addView(sectionHeader("AI 设置（可选）"));
        LinearLayout card = cardBox();

        TextView hint = Ui.tv(this, "用于书稿一键排版/段落整理、人物识别与形象提取、「三人视角解说」「哄睡故事」的改编与「AI 识别角色」。支持 OpenAI 兼容的 Chat Completions 接口（如 OpenAI、DeepSeek、通义、硅基流动等，按其文档填写 Base URL）。不配置时相关模式使用离线模板，书稿整理只走本地规则。", 12, Ui.MUTED, false);
        hint.setLineSpacing(Ui.dp(this, 3), 1.4f);
        card.addView(hint);

        LinearLayout llmBox = Ui.col(this);
        llmBox.setPadding(0, Ui.dp(this, 12), 0, 0);
        llmBase = Ui.edit(this, "Base URL，如 https://api.openai.com/v1", Prefs.llmBase(this), false);
        llmBase.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        llmKey = Ui.edit(this, "API Key（仅保存在本机）", Prefs.llmKey(this), false);
        llmModel = Ui.edit(this, "模型名，如 gpt-4o-mini / deepseek-chat", Prefs.llmModel(this), false);
        llmPriceIn = Ui.edit(this, "输入单价：元 / 百万 tokens（可选）", priceText(Prefs.llmPriceIn(this)), false);
        llmPriceOut = Ui.edit(this, "输出单价：元 / 百万 tokens（可选）", priceText(Prefs.llmPriceOut(this)), false);
        llmBox.addView(Ui.field(this, "Base URL", llmBase));
        llmBox.addView(Ui.field(this, "API Key", llmKey));
        llmBox.addView(Ui.field(this, "模型", llmModel));
        llmBox.addView(Ui.field(this, "输入费率（元 / 百万 tokens，用于书稿整理预估）", llmPriceIn));
        llmBox.addView(Ui.field(this, "输出费率（元 / 百万 tokens，用于书稿整理预估）", llmPriceOut));

        TextView saveLlm = Ui.primaryBtn(this, "保存 AI 设置");
        saveLlm.setTextSize(14);
        saveLlm.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs.setLlm(AdvancedDeveloperActivity.this, text(llmBase), text(llmKey), text(llmModel));
                Prefs.setLlmPrices(AdvancedDeveloperActivity.this, parsePrice(llmPriceIn), parsePrice(llmPriceOut));
                Ui.toast(AdvancedDeveloperActivity.this, "AI 设置已保存到本机");
            }
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = Ui.dp(this, 4);
        llmBox.addView(saveLlm, slp);
        card.addView(llmBox);
        page.addView(card, cardLp());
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
        page.addView(sectionHeader("书稿整理与人物识别（AI）"));
        LinearLayout card = cardBox();
        TextView hint = Ui.tv(this, "自己上传的 TXT / EPUB 与发现页下载的书，都可以在这里一键做排版/段落整理与人物识别。排版清洗是人物识别、人物形象、扮演读书与三人解说能用起来的前提：整理稿单独保存为 ai_clean.json（不改原文件），播放/阅读/角色识别会自动优先使用它；识别出的角色写入角色表。执行前会先按字数预估 token 与费用，确认后再调用上面配置的 AI 接口；也可随时恢复原文。", 12, Ui.MUTED, false);
        hint.setLineSpacing(Ui.dp(this, 3), 1.4f);
        card.addView(hint);

        TextView pick = Ui.primaryBtn(this, "选择书籍并一键整理");
        pick.setTextSize(14);
        pick.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openBookAiPicker();
            }
        });
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.topMargin = Ui.dp(this, 12);
        card.addView(pick, plp);

        TextView note = Ui.tv(this, "费用说明：按你填写的「输入/输出费率」估算，实际以你的 API 账单为准；不填费率时只显示 token 估算。整理过程中的分块结果会保存断点，可继续；单块失败自动回退本地排版规则。", 11, Ui.TEXT3, false);
        note.setLineSpacing(Ui.dp(this, 2), 1.4f);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.topMargin = Ui.dp(this, 8);
        card.addView(note, nlp);
        page.addView(card, cardLp());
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
                        openBookAiConfirm(b.id);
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

    private void openBookAiConfirm(final String bookId) {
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
                            showBookAiConfirmSheet(b, fEst);
                        }
                    }
                });
            }
        }, "nomi-bookai-estimate").start();
    }

    private void showBookAiConfirmSheet(final Library.Book b, final BookAi.Estimate est) {
        dismissSheet();
        LinearLayout box = Ui.col(this);
        TextView msg = Ui.tv(this, est.summary(b.title), 13, Ui.TEXT_SOFT, false);
        msg.setLineSpacing(Ui.dp(this, 3), 1.45f);
        box.addView(msg);
        if (!Prefs.llm(this).ok()) {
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
                runBookAi(b.id);
            }
        });
        box.addView(Ui.sheetActions(this, cancel, go));
        sheet = Ui.bottomSheet(this, "确认整理《" + b.title + "》", box);
    }

    private void runBookAi(final String bookId) {
        final Library.Book b = Library.get(this, bookId);
        if (b == null) {
            Ui.toast(this, "找不到这本书，可能已被移除");
            return;
        }
        final Context app = getApplicationContext();
        final ProgressDialog pd = new ProgressDialog(this);
        pd.setMessage("正在整理书稿…");
        pd.setCancelable(false);
        try {
            pd.show();
        } catch (Throwable ignored) {
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                final BookAi.CleanResult[] resBox = new BookAi.CleanResult[1];
                final String[] errBox = new String[]{""};
                try {
                    resBox[0] = BookAi.cleanAndRecognize(app, b, Prefs.llm(app), Prefs.llmPriceIn(app), Prefs.llmPriceOut(app), new BookAi.Progress() {
                        @Override
                        public void onProgress(final String stage, final int done, final int total) {
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    if (isFinishing() || !pd.isShowing()) {
                                        return;
                                    }
                                    if ("characters".equals(stage)) {
                                        pd.setMessage("正在识别角色与人物形象…");
                                    } else if ("clean".equals(stage)) {
                                        pd.setMessage("正在整理排版与段落… " + done + " / " + total + " 章");
                                    } else if ("done".equals(stage)) {
                                        pd.setMessage("整理完成，正在写入…");
                                    }
                                }
                            });
                        }
                    });
                } catch (Throwable t) {
                    errBox[0] = t.getMessage() == null ? t.toString() : t.getMessage();
                }
                final BookAi.CleanResult res = resBox[0];
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            pd.dismiss();
                        } catch (Throwable ignored) {
                        }
                        if (isFinishing()) {
                            return;
                        }
                        if (res == null) {
                            Ui.toast(AdvancedDeveloperActivity.this, "整理失败：" + errBox[0]);
                            return;
                        }
                        Ui.toast(AdvancedDeveloperActivity.this, res.summary());
                        final Dialog[] holder = new Dialog[1];
                        LinearLayout box = Ui.col(AdvancedDeveloperActivity.this);
                        TextView msg = Ui.tv(AdvancedDeveloperActivity.this, "《" + b.title + "》\n" + res.summary()
                                + "\n\n之后在阅读器、播放页和角色识别中会自动优先使用整理稿；重新整理会覆盖当前整理稿。", 13, Ui.TEXT_SOFT, false);
                        msg.setLineSpacing(Ui.dp(AdvancedDeveloperActivity.this, 3), 1.45f);
                        box.addView(msg);
                        TextView ok = Ui.primaryBtn(AdvancedDeveloperActivity.this, "知道了", 46);
                        ok.setOnClickListener(new View.OnClickListener() {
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
                        LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                        okLp.topMargin = Ui.dp(AdvancedDeveloperActivity.this, 12);
                        box.addView(ok, okLp);
                        holder[0] = Ui.bottomSheet(AdvancedDeveloperActivity.this, "书稿整理完成", box);
                        sheet = holder[0];
                    }
                });
            }
        }, "nomi-bookai-run").start();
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

            TextView mark = Ui.tv(this, isActive ? "●" : "○", 16, isActive ? Ui.ACCENT : Ui.MUTED, false);
            mark.setPadding(0, 0, Ui.dp(this, 10), 0);
            row.addView(mark);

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
