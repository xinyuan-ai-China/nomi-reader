package com.nomi.app;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * §5.15 AI 音乐玩法页：描述 + 情绪标签 + 三项参数 → 本地占位生成 → 试听 / 加入混音音乐层 / 删除 / 历史。
 * 只依赖 AiMusicService 抽象，生成结果保存在本机 filesDir/ai_music。
 */
public final class AiMusicActivity extends Activity {

    /** v0.9.3: optional purpose extra so the same page serves 「AI 哄睡音乐」 and 「AI 创作歌曲」. */
    public static final String EXTRA_PURPOSE = "purpose";
    public static final String PURPOSE_SLEEP = "sleep";
    public static final String PURPOSE_SONG = "song";
    private boolean songMode = false;

    private static final String[] MOOD_TAGS = {"雨夜", "深海", "壁炉", "怀旧", "空灵", "森林"};
    private static final int[] DURATIONS = {60, 120, 180, 240, 300};
    private static final String[] DURATION_LABELS = {"60 秒", "2 分钟", "3 分钟", "4 分钟", "5 分钟"};
    private static final String[] INSTRUMENTS = {"钢琴", "吉他", "竖琴", "长笛", "八音盒", "环境氛围"};
    private static final int[] BPMS = {48, 60, 72, 84};
    private static final String[] BPM_LABELS = {"慢 48", "舒缓 60", "中速 72", "略快 84"};

    private final Set<String> tags = new LinkedHashSet<>();
    private int durationIdx = 1;
    private int instrumentIdx = 0;
    private int bpmIdx = 1;

    private EditText promptE;
    private LinearLayout tagsBox;
    private TextView durValue, insValue, bpmValue;
    private TextView genBtn, quotaNote;
    private LinearLayout genList;
    private TextView emptyGen;
    private ScrollView sv;
    private View genHead;

    private boolean generating = false;
    private String errorNote = "";
    private MediaPlayer previewPlayer;
    private String previewPath = "";

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    private boolean proLocked = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Ui.init(this);
        super.onCreate(savedInstanceState);
        Ui.init(this);
        Intent it = getIntent();
        songMode = it != null && PURPOSE_SONG.equals(it.getStringExtra(EXTRA_PURPOSE));
        if (!MeTab.isProActive(this)) {
            proLocked = true;
            setContentView(buildLocked());
            Ui.syncBars(this);
            MeTab.showProLockDialog(this, songMode ? "AI 创作歌曲" : "AI 哄睡音乐", "AI 写歌和哄睡音乐要调用生成模型，每次生成都有费用，所以放进了 NOMI PRO；不赞助也能照常阅读、听书、用离线语音。");
            return;
        }
        setContentView(build());
        Ui.syncBars(this);
        refreshTags();
        refreshParams();
        refreshGenerated();
        updateGenerateBtn();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!Ui.ensureTheme(this)) {
            return;
        }
        if (proLocked) {
            return;
        }
        if (!MeTab.isProActive(this)) {
            proLocked = true;
            stopPreview();
            setContentView(buildLocked());
            Ui.syncBars(this);
            MeTab.showProLockDialog(this, songMode ? "AI 创作歌曲" : "AI 哄睡音乐", "AI 写歌和哄睡音乐要调用生成模型，每次生成都有费用，所以放进了 NOMI PRO；不赞助也能照常阅读、听书、用离线语音。");
            return;
        }
        refreshGenerated();
        updateGenerateBtn();
        try {
            VolumeGuard.check(this);
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onPause() {
        stopPreview();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        stopPreview();
        super.onDestroy();
    }

    /** v5 通用返回圆钮：36dp 圆形 card 底 + ic_nomi_back 双色图标。 */
    private View backButton() {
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
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(18), dp(18));
        lp.gravity = Gravity.CENTER;
        back.addView(Ui.icon(this, "back", Ui.TEXT2, 18), lp);
        return back;
    }

    /** Shown when the signed-in account does not have an active NOMI PRO entitlement. */
    private View buildLocked() {
        LinearLayout root = Ui.col(this);
        root.setBackground(Ui.pageBg(this));
        root.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout top = Ui.row(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(16), dp(10), dp(16), dp(8));
        top.addView(backButton(), new LinearLayout.LayoutParams(dp(36), dp(36)));
        TextView title = Ui.tv(this, songMode ? "AI 创作歌曲" : "AI 哄睡音乐", 15.5f, Ui.TEXT, true);
        title.setPadding(dp(10), 0, 0, 0);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(top, Ui.lpMatchWrap());

        LinearLayout card = Ui.col(this);
        card.setBackground(Ui.bg(Ui.FILL, 18, this));
        card.setPadding(dp(18), dp(22), dp(18), dp(22));
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams clp = Ui.lpMatchWrap();
        clp.topMargin = dp(28);
        clp.leftMargin = dp(18);
        clp.rightMargin = dp(18);
        card.addView(Ui.icon(this, "music", Ui.GOLD, 42));
        TextView msg = Ui.tv(this, "AI 创作歌曲 / AI 哄睡音乐 是 NOMI PRO 的小礼物", 15.5f, Ui.TEXT, true);
        msg.setGravity(Gravity.CENTER);
        msg.setPadding(0, dp(8), 0, dp(6));
        card.addView(msg, Ui.lpMatchWrap());
        TextView sub = Ui.tv(this, "不开 PRO，阅读、听书、书签、导入和离线语音这些绝大部分功能都能照常使用；AI 音乐要按次调用模型，所以放在这里。觉得值再搭把手，量力而行。", 12.5f, Ui.TEXT2, false);
        sub.setGravity(Gravity.CENTER);
        sub.setLineSpacing(dp(2), 1.45f);
        card.addView(sub, Ui.lpMatchWrap());
        TextView cta = Ui.primaryBtn(this, "看看 NOMI PRO（¥6.6/月 或 ¥60/年）");
        LinearLayout.LayoutParams ctaLp = Ui.lpMatchWrap();
        ctaLp.topMargin = dp(14);
        cta.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                MeTab.showProLockDialog(AiMusicActivity.this, songMode ? "AI 创作歌曲" : "AI 哄睡音乐", "AI 写歌和哄睡音乐要调用生成模型，每次生成都有费用，所以放进了 NOMI PRO；不赞助也能照常阅读、听书、用离线语音。");
            }
        });
        card.addView(cta, ctaLp);
        root.addView(card, clp);
        return root;
    }

    private View build() {
        LinearLayout root = Ui.col(this);
        root.setBackground(Ui.pageBg(this));
        root.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 1. 顶部栏：返回 + 标题 + 历史
        LinearLayout top = Ui.row(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(16), dp(10), dp(16), dp(8));
        top.addView(backButton(), new LinearLayout.LayoutParams(dp(36), dp(36)));
        TextView title = Ui.tv(this, songMode ? "AI 创作歌曲" : "AI 音乐", 15.5f, Ui.TEXT, true);
        title.setPadding(dp(10), 0, 0, 0);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView history = Ui.iconCircle(this, "◷");
        history.setTextSize(16);
        history.setContentDescription("查看生成历史");
        history.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (sv != null && genHead != null) {
                    sv.post(new Runnable() {
                        @Override
                        public void run() {
                            sv.smoothScrollTo(0, genHead.getTop());
                        }
                    });
                }
            }
        });
        top.addView(history);
        root.addView(top, Ui.lpMatchWrap());

        sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        sv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout c = Ui.col(this);
        c.setPadding(dp(20), dp(4), dp(20), dp(26));

        // 2. 品牌渐变头卡
        LinearLayout hero = Ui.col(this);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xFF3C41B8, 0xFF262066, 0xFF5B3E2B});
        g.setCornerRadius(dp(16));
        hero.setBackground(g);
        hero.setPadding(dp(16), dp(16), dp(16), dp(16));
        TextView over = Ui.tv(this, "AI MUSIC · PRO", 10.5f, 0xCCFFFFFF, true);
        over.setLetterSpacing(0.08f);
        hero.addView(over);
        TextView ht = Ui.tv(this, songMode ? "把此刻的心情，写成一首歌" : "把今晚的心情，谱成一首助眠曲", 17, 0xFFFFFFFF, true);
        ht.setPadding(0, dp(7), 0, 0);
        ht.setLineSpacing(dp(2), 1.25f);
        hero.addView(ht);
        TextView hd = Ui.tv(this, songMode
                ? "写下一段心情、主题或画面，生成一首专属歌曲；当前为本地占位作曲，接入云端编曲与人声演唱后自动升级。"
                : "写下此刻的画面、情绪或乐器，生成专属助眠背景音乐，可一键加入混音的音乐层。", 11.5f, 0xB3FFFFFF, false);
        hd.setLineSpacing(dp(2), 1.5f);
        hd.setPadding(0, dp(6), 0, 0);
        hero.addView(hd);
        c.addView(hero, Ui.lpMatchWrap());

        // 3. 描述输入区
        LinearLayout promptCard = Ui.cardBox(this, 14, 14, 12);
        LinearLayout.LayoutParams pclp = Ui.lpMatchWrap();
        pclp.topMargin = dp(14);
        promptCard.setLayoutParams(pclp);
        promptCard.addView(Ui.label(this, "描述"));
        promptE = Ui.edit(this, songMode
                ? "例如：写给夏夜的一首民谣，关于晚风、旧车站和没说出口的再见"
                : "例如：像雨夜窗边的旧钢琴，慢一点，像有人轻轻拍着背", "", true);
        promptE.setBackgroundColor(0x00000000);
        promptE.setPadding(0, dp(2), 0, dp(2));
        promptE.setMinLines(2);
        promptE.setMaxLines(4);
        promptE.setElevation(0);
        promptE.setContentDescription("音乐描述");
        promptCard.addView(promptE);
        TextView sample = Ui.textBtn(this, "换一个示例", Ui.BRAND);
        sample.setTextSize(12);
        sample.setPadding(0, dp(4), 0, 0);
        sample.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        sample.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                promptE.setText(nextSample());
                promptE.setSelection(promptE.getText().length());
            }
        });
        promptCard.addView(sample, Ui.lpWrap());
        c.addView(promptCard);

        // 4. 情绪标签胶囊（多选）
        TextView tl = Ui.label(this, "情绪标签（可多选）");
        tl.setPadding(dp(2), dp(14), 0, dp(6));
        c.addView(tl);
        android.widget.HorizontalScrollView ths = new android.widget.HorizontalScrollView(this);
        ths.setHorizontalScrollBarEnabled(false);
        tagsBox = Ui.row(this);
        tagsBox.setLayoutParams(new android.widget.HorizontalScrollView.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        ths.addView(tagsBox);
        c.addView(ths);

        // 5. 三项参数卡
        LinearLayout params = Ui.row(this);
        LinearLayout.LayoutParams plp = Ui.lpMatchWrap();
        plp.topMargin = dp(14);
        params.setLayoutParams(plp);
        LinearLayout pc1 = paramCard("时长");
        durValue = (TextView) pc1.getChildAt(1);
        pc1.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                chooseOption("时长", DURATION_LABELS, durationIdx, new OnPickIdx() {
                    @Override
                    public void onPick(int idx) {
                        durationIdx = idx;
                        refreshParams();
                    }
                });
            }
        });
        LinearLayout pc2 = paramCard("乐器");
        insValue = (TextView) pc2.getChildAt(1);
        pc2.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                chooseOption("乐器", INSTRUMENTS, instrumentIdx, new OnPickIdx() {
                    @Override
                    public void onPick(int idx) {
                        instrumentIdx = idx;
                        refreshParams();
                    }
                });
            }
        });
        LinearLayout pc3 = paramCard("速度");
        bpmValue = (TextView) pc3.getChildAt(1);
        pc3.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                chooseOption("速度", BPM_LABELS, bpmIdx, new OnPickIdx() {
                    @Override
                    public void onPick(int idx) {
                        bpmIdx = idx;
                        refreshParams();
                    }
                });
            }
        });
        params.addView(pc1, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        p2.leftMargin = dp(8);
        params.addView(pc2, p2);
        LinearLayout.LayoutParams p3 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        p3.leftMargin = dp(8);
        params.addView(pc3, p3);
        c.addView(params);

        // 6. 主按钮
        genBtn = Ui.primaryBtn(this, songMode ? "生成歌曲" : "生成助眠音乐", 48);
        LinearLayout.LayoutParams glp = Ui.lpMatchWrap();
        glp.topMargin = dp(16);
        genBtn.setLayoutParams(glp);
        genBtn.setContentDescription(songMode ? "生成歌曲" : "生成助眠音乐");
        genBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startGenerate();
            }
        });
        c.addView(genBtn);
        quotaNote = Ui.tv(this, "", 11, Ui.TEXT3, false);
        quotaNote.setPadding(dp(2), dp(7), 0, 0);
        c.addView(quotaNote, Ui.lpMatchWrap());

        // 7. 我的生成
        genHead = Ui.sectionHead(this, "我的生成", null, null);
        c.addView(genHead);
        emptyGen = Ui.tv(this, songMode ? "还没有生成记录。写一段心情或主题，生成第一首原创歌曲吧。" : "还没有生成记录。写一段描述，生成第一首专属助眠曲吧。", 12, Ui.TEXT3, false);
        emptyGen.setLineSpacing(dp(2), 1.5f);
        c.addView(emptyGen, Ui.lpMatchWrap());
        genList = Ui.col(this);
        c.addView(genList, Ui.lpMatchWrap());

        // 8. 说明
        TextView note = Ui.tv(this, "生成结果保存在本机，可随时试听、加入混音或删除；生成需联网，PRO 权益内含每月额度。当前为本地占位合成（不联网），当月已生成数量达到额度后按钮会置灰。", 11, Ui.TEXT3, false);
        note.setLineSpacing(dp(2), 1.6f);
        note.setPadding(0, dp(14), 0, 0);
        c.addView(note);

        sv.addView(c, new android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(sv);
        return root;
    }

    private LinearLayout paramCard(String label) {
        LinearLayout card = Ui.col(this);
        card.setBackground(Ui.card(this, 12));
        card.setElevation(dp(2));
        card.setPadding(dp(10), dp(11), dp(10), dp(11));
        card.setGravity(Gravity.CENTER);
        card.setClickable(true);
        card.setFocusable(true);
        TextView l = Ui.tv(this, label, 10, Ui.TEXT3, false);
        l.setGravity(Gravity.CENTER);
        card.addView(l);
        TextView v = Ui.tv(this, "", 13, Ui.TEXT, true);
        v.setGravity(Gravity.CENTER);
        v.setSingleLine(true);
        v.setPadding(0, dp(4), 0, 0);
        card.addView(v);
        return card;
    }

    private void refreshTags() {
        if (tagsBox == null) {
            return;
        }
        tagsBox.removeAllViews();
        for (final String t : MOOD_TAGS) {
            final boolean on = tags.contains(t);
            TextView chip = Ui.chip(this, t, on);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(6);
            chip.setLayoutParams(lp);
            chip.setContentDescription("情绪标签 " + t + (on ? "，已选" : ""));
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (tags.contains(t)) {
                        tags.remove(t);
                    } else {
                        if (tags.size() >= 3) {
                            Ui.toast(AiMusicActivity.this, "最多选 3 个情绪标签");
                            return;
                        }
                        tags.add(t);
                    }
                    refreshTags();
                }
            });
            tagsBox.addView(chip);
        }
    }

    private void refreshParams() {
        if (durValue == null) {
            return;
        }
        durValue.setText(DURATION_LABELS[durationIdx]);
        insValue.setText(INSTRUMENTS[instrumentIdx]);
        int bpm = BPMS[bpmIdx];
        bpmValue.setText(bpm + " BPM");
    }

    private void chooseOption(String title, final String[] labels, int current, final OnPickIdx cb) {
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(this);
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            TextView opt = Ui.optionRow(this, labels[i], i == current, false);
            opt.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (holder[0] != null) {
                        holder[0].dismiss();
                    }
                    cb.onPick(idx);
                }
            });
            box.addView(opt);
        }
        holder[0] = Ui.bottomSheet(this, title, box);
    }

    private interface OnPickIdx {
        void onPick(int idx);
    }

    private static final String[] SAMPLES = {
            "像雨夜窗边的旧钢琴，慢一点，像有人轻轻拍着背",
            "深海里的长笛与缓缓的气泡，很轻、很远、很安全",
            "壁炉边的木吉他，火光忽明忽暗，让人慢慢沉下去",
            "旧照片里的小镇傍晚，八音盒的旋律有一点怀旧",
            "高山云海之上的空灵铺底，没有节奏，只有呼吸"
    };
    private static final String[] SONG_SAMPLES = {
            "写给夏夜的一首民谣，关于晚风、旧车站和没说出口的再见",
            "一首温柔的城市情歌，钢琴加弦乐，副歌有一点想哭",
            "古风小调，唱给江南三月的雨和撑伞走过石桥的人",
            "轻快的青春摇滚，操场的黄昏、单车和没寄出的信",
            "治愈系摇篮曲，唱给还没睡着的小朋友"
    };
    private int sampleIdx = 0;

    private String nextSample() {
        String[] pool = songMode ? SONG_SAMPLES : SAMPLES;
        sampleIdx = (sampleIdx + 1) % pool.length;
        return pool[sampleIdx];
    }

    private void updateGenerateBtn() {
        if (genBtn == null) {
            return;
        }
        int used = Community.aiGeneratedThisMonth(this);
        int quota = Community.AI_MONTHLY_QUOTA;
        int left = Math.max(0, quota - used);
        boolean can = !generating && left > 0;
        if (generating) {
            genBtn.setText("生成中…");
        } else if (left <= 0) {
            genBtn.setText("本月额度已用尽（" + used + "/" + quota + "）");
        } else {
            genBtn.setText(songMode ? "生成歌曲" : "生成助眠音乐");
        }
        genBtn.setEnabled(can);
        genBtn.setAlpha(can ? 1f : 0.45f);
        String note = "本月已生成 " + used + " / " + quota + " 首（PRO 额度，仅本机统计）";
        if (errorNote.length() > 0) {
            note = errorNote + " · 点按钮可重试";
        }
        quotaNote.setText(note);
        quotaNote.setTextColor(errorNote.length() > 0 ? Ui.WARN : Ui.TEXT3);
    }

    private void startGenerate() {
        int used = Community.aiGeneratedThisMonth(this);
        if (used >= Community.AI_MONTHLY_QUOTA) {
            Ui.toast(this, "本月额度已用尽，下个月再来吧");
            return;
        }
        if (generating) {
            return;
        }
        final String prompt = promptE.getText().toString().trim();
        if (prompt.length() == 0) {
            Ui.toast(this, "先写一句描述，告诉 AI 你想要的感觉");
            return;
        }
        generating = true;
        errorNote = "";
        updateGenerateBtn();
        final AiMusicService.Request req = new AiMusicService.Request();
        req.prompt = prompt;
        req.tags = joinTags();
        req.durationSec = DURATIONS[durationIdx];
        req.instrument = INSTRUMENTS[instrumentIdx];
        req.bpm = BPMS[bpmIdx];
        req.count = 1;
        final String[] taskId = new String[]{""};
        final AiMusicService.Task task = AiMusicService.generate(getApplicationContext(), req, new AiMusicService.Callback() {
            @Override
            public void onUpdate(AiMusicService.Task t) {
                if (isFinishing()) {
                    return;
                }
                if ("queued".equals(t.status) || "generating".equals(t.status)) {
                    if (genBtn != null) {
                        genBtn.setText("queued".equals(t.status) ? "排队中…" : "生成中…");
                    }
                    return;
                }
                generating = false;
                if (t.isDone()) {
                    saveGenerated(t, req);
                    Ui.toast(AiMusicActivity.this, songMode
                            ? "歌曲已生成，可在「我的生成」里试听或加入混音"
                            : "助眠曲已生成，可在「我的生成」里试听或加入混音");
                } else {
                    errorNote = "生成失败：" + (t.error.length() == 0 ? "未知错误" : t.error);
                    Ui.toast(AiMusicActivity.this, errorNote);
                }
                refreshGenerated();
                updateGenerateBtn();
            }
        });
        taskId[0] = task.id;
    }

    private String joinTags() {
        StringBuilder sb = new StringBuilder();
        for (String t : tags) {
            if (sb.length() > 0) {
                sb.append(",");
            }
            sb.append(t);
        }
        return sb.toString();
    }

    private void saveGenerated(AiMusicService.Task t, AiMusicService.Request req) {
        Community.AiTrack tr = new Community.AiTrack();
        tr.name = makeName(req);
        tr.prompt = req.prompt;
        tr.tags = req.tags;
        tr.instrument = req.instrument;
        tr.bpm = t.bpm;
        tr.durationSec = t.durationSec;
        tr.filePath = t.audioPath;
        tr.createdAt = t.createdAt;
        tr.inMix = false;
        Community.saveAiTrack(this, tr);
    }

    private String makeName(AiMusicService.Request req) {
        StringBuilder sb = new StringBuilder();
        if (tags.size() > 0) {
            int i = 0;
            for (String t : tags) {
                if (i >= 2) {
                    break;
                }
                if (sb.length() > 0) {
                    sb.append(" · ");
                }
                sb.append(t);
                i++;
            }
            sb.append(songMode ? " · 原创歌曲" : " · 助眠曲");
        } else {
            String p = req.prompt.trim();
            if (p.length() > 12) {
                p = p.substring(0, 12) + "…";
            }
            sb.append(p.length() == 0 ? (req.instrument + (songMode ? "原创歌曲" : "助眠曲")) : p);
        }
        return sb.toString();
    }

    private void refreshGenerated() {
        if (genList == null) {
            return;
        }
        genList.removeAllViews();
        List<Community.AiTrack> tracks = Community.aiTracks(this);
        if (emptyGen != null) {
            emptyGen.setVisibility(tracks.isEmpty() ? View.VISIBLE : View.GONE);
        }
        for (final Community.AiTrack tr : tracks) {
            genList.addView(buildTrackRow(tr), Ui.lpMatchWrap());
        }
    }

    private LinearLayout buildTrackRow(final Community.AiTrack tr) {
        LinearLayout card = Ui.cardBox(this, 12, 12, 10);
        LinearLayout.LayoutParams clp = Ui.lpMatchWrap();
        clp.bottomMargin = dp(9);
        card.setLayoutParams(clp);

        LinearLayout top = Ui.row(this);
        FrameLayout icBox = new FrameLayout(this);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{Ui.BRAND, Ui.BRAND2});
        g.setCornerRadius(dp(10));
        icBox.setBackground(g);
        FrameLayout.LayoutParams iclp = new FrameLayout.LayoutParams(dp(18), dp(18));
        iclp.gravity = Gravity.CENTER;
        icBox.addView(Ui.icon(this, "music", 0xFFFFFFFF, 18), iclp);
        top.addView(icBox, new LinearLayout.LayoutParams(dp(36), dp(36)));
        LinearLayout col = Ui.col(this);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cl.leftMargin = dp(10);
        cl.rightMargin = dp(6);
        col.setLayoutParams(cl);
        TextView name = Ui.tv(this, tr.name == null || tr.name.length() == 0 ? (songMode ? "AI 原创歌曲" : "AI 助眠曲") : tr.name, 13, Ui.TEXT, true);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(name);
        String sub = "时长 " + fmtDur(tr.durationSec) + " · " + tr.bpm + " BPM · " + (tr.inMix ? "已加入音乐层" : "仅保存在本机");
        TextView st = Ui.tv(this, sub, 10.5f, tr.inMix ? Ui.OK : Ui.TEXT3, false);
        st.setSingleLine(true);
        st.setEllipsize(TextUtils.TruncateAt.END);
        st.setPadding(0, dp(3), 0, 0);
        col.addView(st);
        top.addView(col);
        FrameLayout del = new FrameLayout(this);
        del.setBackground(Ui.bg(Ui.FILL, 999, this));
        del.setContentDescription("删除 " + tr.name);
        del.setClickable(true);
        del.setFocusable(true);
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(dp(12), dp(12));
        dlp.gravity = Gravity.CENTER;
        del.addView(Ui.icon(this, "close", Ui.TEXT3, 12), dlp);
        del.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmDelete(tr);
            }
        });
        top.addView(del, new LinearLayout.LayoutParams(dp(26), dp(26)));
        card.addView(top, Ui.lpMatchWrap());

        LinearLayout acts = Ui.row(this);
        LinearLayout.LayoutParams alp = Ui.lpMatchWrap();
        alp.topMargin = dp(8);
        acts.setLayoutParams(alp);
        boolean playingThis = previewPlayer != null && previewPath.length() > 0 && previewPath.equals(tr.filePath) && previewPlayer.isPlaying();
        TextView listen = Ui.tv(this, playingThis ? "停止" : "试听", 12, Ui.BRAND, true);
        listen.setBackground(Ui.bg(Ui.BRAND_SOFT, 999, this));
        listen.setPadding(dp(12), dp(6), dp(12), dp(6));
        listen.setClickable(true);
        listen.setFocusable(true);
        listen.setContentDescription("试听 " + tr.name);
        listen.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePreview(tr);
            }
        });
        acts.addView(listen);

        if (tr.inMix) {
            acts.addView(Ui.statePill(this, "已加入混音音乐层", 1));
        } else {
            TextView mix = Ui.tv(this, "加入混音", 12, Ui.TEXT, true);
            mix.setBackground(Ui.bg(Ui.FILL, 999, this));
            mix.setPadding(dp(12), dp(6), dp(12), dp(6));
            mix.setClickable(true);
            mix.setFocusable(true);
            mix.setContentDescription("把 " + tr.name + " 加入混音音乐层");
            mix.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    addToMix(tr);
                }
            });
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mlp.leftMargin = dp(8);
            acts.addView(mix, mlp);
        }
        card.addView(acts);
        return card;
    }

    private static String fmtDur(int sec) {
        int s = Math.max(0, sec);
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    private void togglePreview(Community.AiTrack tr) {
        if (tr.filePath == null || tr.filePath.length() == 0 || !new File(tr.filePath).exists()) {
            Ui.toast(this, "音频文件已丢失，请删除后重新生成");
            return;
        }
        if (previewPlayer != null && previewPath.equals(tr.filePath) && previewPlayer.isPlaying()) {
            stopPreview();
            refreshGenerated();
            return;
        }
        stopPreview();
        try {
            MediaPlayer mp = new MediaPlayer();
            mp.setDataSource(tr.filePath);
            mp.prepare();
            mp.setLooping(false);
            mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer m) {
                    stopPreview();
                    refreshGenerated();
                }
            });
            mp.start();
            previewPlayer = mp;
            previewPath = tr.filePath;
            refreshGenerated();
        } catch (Throwable t) {
            stopPreview();
            Ui.toast(this, "试听失败：" + (t.getMessage() == null ? t.toString() : t.getMessage()));
        }
    }

    private void stopPreview() {
        if (previewPlayer != null) {
            try {
                previewPlayer.stop();
            } catch (Throwable ignored) {
            }
            try {
                previewPlayer.release();
            } catch (Throwable ignored) {
            }
            previewPlayer = null;
        }
        previewPath = "";
    }

    private void addToMix(Community.AiTrack tr) {
        File src = new File(tr.filePath == null ? "" : tr.filePath);
        if (!src.exists()) {
            Ui.toast(this, "音频文件已丢失，请删除后重新生成");
            return;
        }
        try {
            stopPreview();
            String fileName = "AI_" + tr.id + ".wav";
            File dst = new File(Library.musicDir(this), fileName);
            Library.copyFile(src, dst);
            if (!dst.exists()) {
                throw new Exception("无法写入音乐目录");
            }
            tr.inMix = true;
            Community.saveAiTrack(this, tr);
            Prefs.setMusicEnabled(this, true);
            Prefs.setMusicTrack(this, fileName);
            Ambience.playMusicFile(this, fileName, Prefs.musicVolume(this));
            MusicService.send(this, MusicService.ACTION_SYNC);
            Ui.toast(this, "已加入混音音乐层并开始播放：" + tr.name);
            refreshGenerated();
        } catch (Throwable t) {
            Ui.toast(this, "加入混音失败：" + (t.getMessage() == null ? t.toString() : t.getMessage()));
        }
    }

    private void confirmDelete(final Community.AiTrack tr) {
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(this);
        TextView msg = Ui.tv(this, "删除生成记录「" + tr.name + "」？\n音频文件会一并从本机删除，若已加入混音，音乐层中的副本也会移除。", 13, Ui.TEXT2, false);
        msg.setLineSpacing(dp(3), 1.45f);
        box.addView(msg);
        TextView cancel = Ui.ghostBtn(this, "取消");
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (holder[0] != null) {
                    holder[0].dismiss();
                }
            }
        });
        TextView ok = Ui.dangerBtn(this, "删除");
        ok.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (holder[0] != null) {
                    holder[0].dismiss();
                }
                if (previewPlayer != null && previewPath.equals(tr.filePath)) {
                    stopPreview();
                }
                try {
                    String fileName = "AI_" + tr.id + ".wav";
                    if (fileName.equals(Ambience.currentMusicName())) {
                        Ambience.stopMusic();
                        MusicService.send(AiMusicActivity.this, MusicService.ACTION_SYNC);
                    }
                    File copy = new File(Library.musicDir(AiMusicActivity.this), fileName);
                    if (copy.exists()) {
                        //noinspection ResultOfMethodCallIgnored
                        copy.delete();
                    }
                } catch (Throwable ignored) {
                }
                Community.deleteAiTrack(AiMusicActivity.this, tr.id);
                Ui.toast(AiMusicActivity.this, "已删除");
                refreshGenerated();
            }
        });
        box.addView(Ui.sheetActions(this, cancel, ok));
        holder[0] = Ui.bottomSheet(this, "删除生成记录", box);
    }
}
