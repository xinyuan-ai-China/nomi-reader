package com.nomi.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * v5 屏 09「AI 哄睡对话」：
 * - 调用用户自己配置的 AI API 进行睡前对话；
 * - 1 个对话对应「资产库」中的 1 个独立资产（id 以 chat- 开头）；
 * - 非会员最多只能创建 1 个对话资产，超过时引导开通 PRO；
 * - 对话资产朗读时严格锁定为「哄睡故事」模式（Library.isChatBook + PlaybackService / PlaybackSheets 双重约束）。
 */
public final class SleepChat {

    private static final String SYS_PROMPT = "你是一位温柔、耐心的睡前陪伴者，用简体中文和用户聊天。"
            + "你的目标是帮助用户放松、缓解焦虑、慢慢入睡：语气轻柔、句子简短、有画面感，可以引导缓慢呼吸或想象安静的场景。"
            + "不要提供医疗诊断或药物建议；如用户提到严重不适，请温和建议其寻求专业帮助。只输出回复正文，不要标题、不要 Markdown。";

    private SleepChat() {
    }

    /** 发现页底部入口：打开最近一个对话资产，没有则按会员额度新建。 */
    public static void open(final Activity a, final Runnable openPro) {
        if (a == null || a.isFinishing()) {
            return;
        }
        List<Library.Book> chats = Library.chatBooks(a);
        final Dialog[] holder = new Dialog[1];
        if (!chats.isEmpty()) {
            openConversation(a, chats.get(0).id, holder, openPro);
        } else {
            startNewChat(a, holder, openPro);
        }
    }

    private static boolean canCreateNew(Activity a) {
        int count = Library.chatBooks(a).size();
        return count < 1 || MeTab.isProActive(a);
    }

    private static void showProGate(final Activity a, final Dialog parentDialog, final Runnable openPro) {
        try {
            final Dialog[] sheet = new Dialog[1];
            LinearLayout box = Ui.col(a);
            TextView title = Ui.tv(a, "多组 AI 哄睡对话需要 NOMI PRO", 16.5f, Ui.TEXT, true);
            title.setPadding(0, 0, 0, Ui.dp(a, 6));
            box.addView(title, Ui.lpMatchWrap());
            TextView msg = Ui.tv(a, "1 个 AI 哄睡对话对应资产库中的 1 个独立资产。\n\n非会员最多只能保留 1 个免费对话资产（当前对话已占用免费名额）；开通 NOMI PRO 后可同时创建多组对话资产，并解锁云同步、专属声线等权益。\n\n当前对话仍可继续聊天，并按「哄睡故事」模式朗读。", 12.5f, Ui.TEXT2, false);
            msg.setLineSpacing(Ui.dp(a, 2), 1.45f);
            msg.setPadding(0, 0, 0, Ui.dp(a, 14));
            box.addView(msg, Ui.lpMatchWrap());
            TextView goPro = Ui.primaryBtn(a, "去了解 NOMI PRO", 44);
            goPro.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    try {
                        if (sheet[0] != null) {
                            sheet[0].dismiss();
                        }
                    } catch (Throwable ignored) {
                    }
                    try {
                        if (parentDialog != null) {
                            parentDialog.dismiss();
                        }
                    } catch (Throwable ignored) {
                    }
                    if (openPro != null) {
                        openPro.run();
                    } else {
                        MeTab.showProLockDialog(a, "多组 AI 哄睡对话", "非会员最多创建 1 个对话资产，开通 PRO 可同时创建多组对话。");
                    }
                }
            });
            box.addView(goPro, Ui.lpMatchWrap());
            TextView later = Ui.ghostBtn(a, "继续用当前对话", 42);
            LinearLayout.LayoutParams llp = Ui.lpMatchWrap();
            llp.topMargin = Ui.dp(a, 8);
            later.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    try {
                        if (sheet[0] != null) {
                            sheet[0].dismiss();
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            box.addView(later, llp);
            sheet[0] = Ui.bottomSheet(a, "NOMI PRO 权益", box);
        } catch (Throwable t) {
            Ui.toast(a, "非会员最多创建 1 个 AI 对话资产，开通 PRO 可创建更多");
        }
    }

    private static void startNewChat(final Activity a, final Dialog[] holder, final Runnable openPro) {
        if (!canCreateNew(a)) {
            showProGate(a, holder != null && holder.length > 0 ? holder[0] : null, openPro);
            return;
        }
        openConversation(a, "", holder, openPro);
    }

    private static void openConversation(final Activity a, final String existingBookId, final Dialog[] holder, final Runnable openPro) {
        final Context app = a.getApplicationContext();
        final String[] bookId = {existingBookId == null ? "" : existingBookId};
        final List<String[]> msgs = loadMessages(app, bookId[0]);
        if (msgs.isEmpty()) {
            msgs.add(new String[]{"ai", "晚上好，我是诺眠的哄睡陪伴者。今天过得怎么样？可以把心事慢慢说给我听，我们一起把这一晚过得轻一点。"});
        }
        final boolean pro = MeTab.isProActive(a);

        // ---- v5 屏 09：全屏页面级 Dialog（页底色 + 顶栏 + 金色状态条 + 柔气泡流 + 玻璃输入条）
        final Dialog d = new Dialog(a);
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout page = Ui.col(a);
        page.setBackground(Ui.pageBg(a));
        page.setPadding(Ui.dp(a, 20), Ui.dp(a, 14), Ui.dp(a, 20), Ui.dp(a, 16));

        // 顶栏：返回圆钮 + chat-moon 金色图标 + 标题 + 「＋ 新建」金色胶囊
        LinearLayout top = Ui.row(a);
        top.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout back = new FrameLayout(a);
        back.setBackground(Ui.bgStroke(Ui.CARD, 999, Ui.LINE, 0.7f, a));
        back.setElevation(Ui.dp(a, 2));
        back.setContentDescription("返回");
        back.setClickable(true);
        back.setFocusable(true);
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                d.dismiss();
            }
        });
        FrameLayout.LayoutParams blpic = new FrameLayout.LayoutParams(Ui.dp(a, 18), Ui.dp(a, 18));
        blpic.gravity = Gravity.CENTER;
        back.addView(Ui.icon(a, "back", Ui.TEXT2, 18), blpic);
        top.addView(back, new LinearLayout.LayoutParams(Ui.dp(a, 36), Ui.dp(a, 36)));
        LinearLayout titleRow = Ui.row(a);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams trlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        trlp.leftMargin = Ui.dp(a, 10);
        titleRow.setLayoutParams(trlp);
        titleRow.addView(Ui.icon(a, "chat-moon", Ui.GOLD, 18));
        TextView titleT = Ui.tv(a, "AI 哄睡对话", 15.5f, Ui.TEXT, true);
        titleT.setPadding(Ui.dp(a, 6), 0, 0, 0);
        titleRow.addView(titleT);
        top.addView(titleRow);
        final TextView newBtn = Ui.tv(a, "＋ 新建", 11.5f, Ui.GOLD, true);
        newBtn.setPadding(Ui.dp(a, 10), Ui.dp(a, 5), Ui.dp(a, 10), Ui.dp(a, 5));
        newBtn.setBackground(Ui.bg(Ui.GOLD_SOFT, 999, a));
        newBtn.setClickable(true);
        newBtn.setFocusable(true);
        newBtn.setContentDescription("新建哄睡对话");
        newBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!MeTab.isProActive(a)) {
                    showProGate(a, d, openPro);
                    return;
                }
                if (bookId[0].length() == 0) {
                    Ui.toast(a, "当前已是新的对话，直接发消息即可开始");
                    return;
                }
                try {
                    d.dismiss();
                } catch (Throwable ignored) {
                }
                openConversation(a, "", new Dialog[1], openPro);
            }
        });
        top.addView(newBtn);
        LinearLayout.LayoutParams tlp = Ui.lpMatchWrap();
        tlp.bottomMargin = Ui.dp(a, 10);
        page.addView(top, tlp);

        // 金色状态条卡：锁定「哄睡故事」朗读 + 免费额度胶囊 + 一句话说明
        GradientDrawable statusBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{Ui.BRAND_SOFT, Ui.GOLD_SOFT});
        statusBg.setCornerRadius(Ui.dp(a, 14));
        LinearLayout statusCard = Ui.col(a);
        statusCard.setBackground(statusBg);
        statusCard.setPadding(Ui.dp(a, 12), Ui.dp(a, 10), Ui.dp(a, 12), Ui.dp(a, 10));
        LinearLayout statusTop = Ui.row(a);
        statusTop.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout lockTag = Ui.row(a);
        lockTag.setGravity(Gravity.CENTER_VERTICAL);
        lockTag.setBackground(Ui.bg(Ui.CARD, 999, a));
        lockTag.setPadding(Ui.dp(a, 8), Ui.dp(a, 4), Ui.dp(a, 9), Ui.dp(a, 4));
        lockTag.addView(Ui.icon(a, "lullaby", Ui.GOLD, 11));
        TextView lockT = Ui.tv(a, "锁定「哄睡故事」朗读", 10.5f, Ui.TEXT2, true);
        lockT.setPadding(Ui.dp(a, 4), 0, 0, 0);
        lockTag.addView(lockT);
        statusTop.addView(lockTag, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        int usedChats = Library.chatBooks(a).size();
        String quotaText = pro ? "PRO · 不限对话" : ("免费额度 " + Math.min(usedChats, 1) + " / 1");
        TextView quota = Ui.tv(a, quotaText, 10, Ui.GOLD, true);
        quota.setPadding(Ui.dp(a, 8), Ui.dp(a, 3), Ui.dp(a, 8), Ui.dp(a, 3));
        quota.setBackground(Ui.bg(Ui.GOLD_SOFT, 999, a));
        statusTop.addView(quota);
        statusCard.addView(statusTop, Ui.lpMatchWrap());
        TextView statusRule = Ui.tv(a, "1 个对话 = 资产库 1 个独立资产；非会员最多创建 1 个（超出引导开通 PRO）。", 10.5f, Ui.TEXT2, false);
        statusRule.setLineSpacing(Ui.dp(a, 2), 1.45f);
        statusRule.setPadding(0, Ui.dp(a, 5), 0, 0);
        statusCard.addView(statusRule, Ui.lpMatchWrap());
        LinearLayout.LayoutParams sclp = Ui.lpMatchWrap();
        sclp.bottomMargin = Ui.dp(a, 8);
        page.addView(statusCard, sclp);

        // ---- 对话气泡流（自适应占满剩余高度）
        final LinearLayout listBox = Ui.col(a);
        final ScrollView sv = new ScrollView(a);
        sv.setVerticalScrollBarEnabled(false);
        sv.setFillViewport(false);
        sv.addView(listBox, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final Runnable[] render = new Runnable[1];
        render[0] = new Runnable() {
            @Override
            public void run() {
                listBox.removeAllViews();
                for (int mi = 0; mi < msgs.size(); mi++) {
                    String[] m = msgs.get(mi);
                    boolean mine = "user".equals(m[0]);
                    LinearLayout row = Ui.row(a);
                    row.setGravity(mine ? Gravity.END : Gravity.START);
                    row.setPadding(0, Ui.dp(a, 4), 0, Ui.dp(a, 4));
                    if (!mine) {
                        // AI 头像：28dp 品牌渐变圆 + 「眠」
                        TextView av = new TextView(a);
                        av.setText("眠");
                        av.setTextSize(11);
                        av.setTypeface(Ui.SANS_BOLD);
                        av.setTextColor(0xFFFFFFFF);
                        av.setGravity(Gravity.CENTER);
                        av.setBackground(Ui.brandGrad(a, 999));
                        LinearLayout.LayoutParams avlp = new LinearLayout.LayoutParams(Ui.dp(a, 28), Ui.dp(a, 28));
                        avlp.topMargin = Ui.dp(a, 2);
                        avlp.rightMargin = Ui.dp(a, 7);
                        row.addView(av, avlp);
                    }
                    TextView bubble = Ui.tv(a, m[1], 13, mine ? 0xFFFFFFFF : Ui.TEXT, false);
                    bubble.setLineSpacing(Ui.dp(a, 2), 1.5f);
                    bubble.setBackground(mine ? Ui.brandGrad(a, 15) : Ui.card(a, 15));
                    bubble.setElevation(Ui.dp(a, 1));
                    bubble.setPadding(Ui.dp(a, 12), Ui.dp(a, 9), Ui.dp(a, 12), Ui.dp(a, 9));
                    bubble.setMaxWidth(Ui.dp(a, 248));
                    row.addView(bubble, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                    listBox.addView(row, Ui.lpMatchWrap());
                    // 最后一条 AI 回复下方：一键「放入枕边朗读」（已存为资产后可用）
                    if (!mine && mi == msgs.size() - 1 && bookId[0].length() > 0) {
                        LinearLayout listen = Ui.row(a);
                        listen.setGravity(Gravity.CENTER_VERTICAL);
                        listen.setBackground(Ui.bg(Ui.GOLD_SOFT, 999, a));
                        listen.setPadding(Ui.dp(a, 10), Ui.dp(a, 5), Ui.dp(a, 11), Ui.dp(a, 5));
                        listen.addView(Ui.icon(a, "listen", Ui.GOLD, 12));
                        TextView lt = Ui.tv(a, "放入枕边朗读", 11.5f, Ui.GOLD, true);
                        lt.setPadding(Ui.dp(a, 5), 0, 0, 0);
                        listen.addView(lt);
                        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                        llp.leftMargin = Ui.dp(a, 42);
                        llp.topMargin = Ui.dp(a, 2);
                        llp.bottomMargin = Ui.dp(a, 4);
                        listen.setClickable(true);
                        listen.setFocusable(true);
                        listen.setContentDescription("放入枕边朗读");
                        listen.setOnClickListener(new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                final String bid = bookId[0];
                                if (bid == null || bid.length() == 0) {
                                    return;
                                }
                                try {
                                    d.dismiss();
                                } catch (Throwable ignored) {
                                }
                                PlaybackService.play(a, bid, 0, ScriptBuilder.MODE_BEDTIME, 0);
                                Intent i = new Intent(a, MainActivity.class);
                                i.putExtra("tab", "listen");
                                i.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                                try {
                                    a.startActivity(i);
                                } catch (Throwable ignored) {
                                }
                            }
                        });
                        listBox.addView(listen, llp);
                    }
                }
                // 已保存资产状态卡（v5 up-file 卡）
                if (bookId[0].length() > 0) {
                    LinearLayout saved = Ui.row(a);
                    saved.setGravity(Gravity.CENTER_VERTICAL);
                    saved.setBackground(Ui.bg(Ui.CARD, 12, a));
                    saved.setElevation(Ui.dp(a, 1));
                    saved.setPadding(Ui.dp(a, 10), Ui.dp(a, 9), Ui.dp(a, 10), Ui.dp(a, 9));
                    LinearLayout.LayoutParams svlp = Ui.lpMatchWrap();
                    svlp.topMargin = Ui.dp(a, 8);
                    FrameLayout fic = new FrameLayout(a);
                    fic.setBackground(Ui.bg(Ui.GOLD_SOFT, 10, a));
                    FrameLayout.LayoutParams filp = new FrameLayout.LayoutParams(Ui.dp(a, 16), Ui.dp(a, 16));
                    filp.gravity = Gravity.CENTER;
                    fic.addView(Ui.icon(a, "lullaby", Ui.GOLD, 16), filp);
                    saved.addView(fic, new LinearLayout.LayoutParams(Ui.dp(a, 36), Ui.dp(a, 36)));
                    LinearLayout tx = Ui.col(a);
                    LinearLayout.LayoutParams txlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    txlp.leftMargin = Ui.dp(a, 10);
                    tx.setLayoutParams(txlp);
                    tx.addView(Ui.tv(a, "AI 哄睡对话 · 已存入资产库", 12.5f, Ui.TEXT, true));
                    TextView sub = Ui.tv(a, "朗读模式严格锁定「哄睡故事」", 10.5f, Ui.TEXT3, false);
                    sub.setPadding(0, Ui.dp(a, 2), 0, 0);
                    tx.addView(sub);
                    saved.addView(tx);
                    TextView pill = Ui.tv(a, "已保存", 10.5f, Ui.OK, true);
                    pill.setPadding(Ui.dp(a, 8), Ui.dp(a, 3), Ui.dp(a, 8), Ui.dp(a, 3));
                    pill.setBackground(Ui.bg(Ui.OK_SOFT, 999, a));
                    saved.addView(pill);
                    listBox.addView(saved, svlp);
                }
                sv.post(new Runnable() {
                    @Override
                    public void run() {
                        sv.fullScroll(View.FOCUS_DOWN);
                    }
                });
            }
        };
        render[0].run();
        page.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // 轻状态行（正在思考 / 已保存 / 失败原因）
        final TextView status = Ui.tv(a, bookId[0].length() > 0 ? "已载入你的对话资产，可继续聊" : "说句话吧，新的内容会自动存为 1 个对话资产", 10.5f, Ui.TEXT3, false);
        status.setGravity(Gravity.CENTER);
        status.setPadding(0, Ui.dp(a, 5), 0, Ui.dp(a, 5));
        page.addView(status, Ui.lpMatchWrap());

        // 底部液态玻璃输入条：多行输入 + 圆形渐变发送钮（send 图标）
        LinearLayout glassBar = new LinearLayout(a);
        glassBar.setOrientation(LinearLayout.HORIZONTAL);
        glassBar.setGravity(Gravity.CENTER_VERTICAL);
        glassBar.setBackground(Ui.glass(a, 22));
        glassBar.setElevation(Ui.dp(a, 6));
        glassBar.setPadding(Ui.dp(a, 14), Ui.dp(a, 5), Ui.dp(a, 6), Ui.dp(a, 5));
        final EditText input = new EditText(a);
        input.setBackgroundColor(0x00000000);
        input.setHint("把今晚的心事说给我听…");
        input.setHintTextColor(Ui.TEXT3);
        input.setTextColor(Ui.TEXT);
        input.setTextSize(13f);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setMaxLines(3);
        input.setPadding(0, Ui.dp(a, 8), 0, Ui.dp(a, 8));
        glassBar.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final FrameLayout send = new FrameLayout(a);
        send.setBackground(Ui.brandGrad(a, 999));
        send.setElevation(Ui.dp(a, 3));
        send.setContentDescription("发送给 AI");
        send.setClickable(true);
        send.setFocusable(true);
        FrameLayout.LayoutParams sendIc = new FrameLayout.LayoutParams(Ui.dp(a, 16), Ui.dp(a, 16));
        sendIc.gravity = Gravity.CENTER;
        send.addView(Ui.icon(a, "send", Ui.isNight() ? 0xFF090B14 : 0xFFFFFFFF, 16), sendIc);
        LinearLayout.LayoutParams sndlp = new LinearLayout.LayoutParams(Ui.dp(a, 38), Ui.dp(a, 38));
        sndlp.leftMargin = Ui.dp(a, 8);
        glassBar.addView(send, sndlp);
        page.addView(glassBar, Ui.lpMatchWrap());

        TextView note = Ui.tv(a, "AI 回复仅供睡前陪伴与放松参考，不构成医疗或心理诊疗建议。", 9.8f, Ui.TEXT3, false);
        note.setGravity(Gravity.CENTER);
        note.setPadding(0, Ui.dp(a, 8), 0, 0);
        page.addView(note, Ui.lpMatchWrap());

        send.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String text = input.getText().toString().trim();
                if (text.length() == 0) {
                    Ui.toast(a, "先写一句想说的话");
                    return;
                }
                LlmClient.LlmConfig cfg = Prefs.llmPrimary(app);
                if (cfg == null || !cfg.ok()) {
                    status.setText("请先在「我的 → 高级与开发者」配置 AI 模型");
                    Ui.toast(a, "请先配置 AI 模型");
                    return;
                }
                msgs.add(new String[]{"user", text});
                input.setText("");
                render[0].run();
                send.setEnabled(false);
                send.setAlpha(0.55f);
                status.setText("AI 正在想怎么哄你入睡…");
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        final String reply;
                        try {
                            LlmClient.bind(app);
                            StringBuilder convo = new StringBuilder();
                            int from = Math.max(0, msgs.size() - 14);
                            for (int i = from; i < msgs.size(); i++) {
                                String[] m = msgs.get(i);
                                convo.append("user".equals(m[0]) ? "用户：" : "哄睡陪伴者：").append(m[1]).append("\n\n");
                            }
                            convo.append("请以哄睡陪伴者的身份，用温柔简短的中文回复用户的最后一条消息。");
                            reply = LlmClient.chatAuto(app, SYS_PROMPT, convo.toString(), 700, 0.75);
                        } catch (Throwable t) {
                            a.runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    // 移除未发送成功的用户消息，避免重复
                                    if (!msgs.isEmpty()) {
                                        msgs.remove(msgs.size() - 1);
                                    }
                                    render[0].run();
                                    send.setEnabled(true);
                                    send.setAlpha(1f);
                                    status.setText("AI 暂时没有回应，请稍后再试");
                                }
                            });
                            return;
                        }
                        msgs.add(new String[]{"ai", reply == null ? "" : reply.trim()});
                        String savedId = bookId[0];
                        try {
                            if (savedId.length() == 0) {
                                Library.Book nb = Library.importChat(app, "AI 哄睡对话 · " + new SimpleDateFormat("MM-dd HH:mm", Locale.US).format(new Date()), transcript(msgs));
                                savedId = nb.id;
                                bookId[0] = savedId;
                            } else {
                                Library.Book b = Library.get(app, savedId);
                                if (b != null) {
                                    File src = Library.sourceFile(app, b);
                                    Library.writeText(src, transcript(msgs));
                                }
                            }
                            saveMessages(app, savedId, msgs);
                        } catch (Throwable ignored) {
                        }
                        final String fid = savedId;
                        a.runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                render[0].run();
                                send.setEnabled(true);
                                send.setAlpha(1f);
                                status.setText(fid.length() > 0
                                        ? "已保存到资产库，点上方「放入枕边朗读」即可哄睡"
                                        : "AI 已回复，但保存对话资产失败，请稍后重试");
                            }
                        });
                    }
                }, "nomi-sleep-chat").start();
            }
        });

        d.setContentView(page);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Ui.BG));
            w.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        holder[0] = d;
        d.show();
        if (w != null) {
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }
    }

    /** 资产中朗读的正文：只取 AI 的哄睡回复，作为一篇可直接按「哄睡故事」模式朗读的短文。 */
    private static String transcript(List<String[]> msgs) {
        StringBuilder sb = new StringBuilder();
        for (String[] m : msgs) {
            if (!"ai".equals(m[0])) {
                continue;
            }
            String t = m[1] == null ? "" : m[1].trim();
            if (t.length() == 0) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append("\n\n");
            }
            sb.append(t);
        }
        return sb.length() == 0 ? "今晚，先好好睡一觉吧。" : sb.toString();
    }

    private static File chatFile(Context c, String bookId) {
        return new File(Library.bookDir(c, bookId), "chat.json");
    }

    private static List<String[]> loadMessages(Context c, String bookId) {
        List<String[]> out = new ArrayList<>();
        if (bookId == null || bookId.length() == 0) {
            return out;
        }
        try {
            File f = chatFile(c, bookId);
            if (f.isFile()) {
                JSONArray arr = new JSONArray(Library.readText(f));
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) {
                        continue;
                    }
                    String t = o.optString("text", "");
                    if (t.length() > 0) {
                        out.add(new String[]{o.optString("role", "ai"), t});
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static void saveMessages(Context c, String bookId, List<String[]> msgs) {
        if (bookId == null || bookId.length() == 0) {
            return;
        }
        try {
            JSONArray arr = new JSONArray();
            for (String[] m : msgs) {
                JSONObject o = new JSONObject();
                o.put("role", m[0]);
                o.put("text", m[1]);
                arr.put(o);
            }
            Library.writeText(chatFile(c, bookId), arr.toString());
        } catch (Throwable ignored) {
        }
    }
}
