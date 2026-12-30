package com.nomi.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * §5.4 资源详情与评论：来源 / 授权标注、评分互动、评论 · 点赞 · 回复、底部常驻写评论栏。
 */
public final class ResourceDetailActivity extends Activity {

    private static final String PREFS = "nomi_ui";
    private static final String FAV_PREFIX = "fav_";

    private Community.Resource r;
    private boolean hotSort = true;
    private String replyToId = "";
    private String replyToName = "";

    private ScrollView sv;
    private LinearLayout content;
    private LinearLayout commentsBox;
    private TextView ratingSummary;
    private TextView likeCount;
    private TextView commentCount;
    private EditText input;
    private TextView replyHint;
    private FrameLayout favBtn;
    private ImageView favIcon;
    private TextView listenBtn;
    private TextView previewBtn;

    private static int dp(Context c, float v) {
        return Ui.dp(c, v);
    }

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    public static void open(Activity a, Community.Resource res) {
        if (a == null || res == null) {
            return;
        }
        Intent i = new Intent(a, ResourceDetailActivity.class);
        i.putExtra("id", res.id);
        i.putExtra("title", res.title);
        i.putExtra("author", res.author);
        i.putExtra("type", res.type);
        i.putExtra("source", res.source);
        i.putExtra("license", res.license);
        i.putExtra("desc", res.desc);
        i.putExtra("downloadUrl", res.downloadUrl);
        i.putExtra("previewUrl", res.previewUrl);
        i.putExtra("coverUrl", res.coverUrl);
        i.putExtra("metaLine", res.metaLine);
        i.putExtra("rating", res.rating);
        i.putExtra("ratingsCount", res.ratingsCount);
        i.putExtra("mine", res.mine);
        i.putExtra("aiNote", res.aiNote);
        i.putExtra("aiRecommended", res.aiRecommended);
        try {
            a.startActivity(i);
        } catch (Throwable t) {
            Ui.toast(a, "无法打开资源详情：" + t.getMessage());
        }
    }

    private Community.Resource readResource() {
        Community.Resource x = new Community.Resource();
        Intent i = getIntent();
        if (i == null) {
            return x;
        }
        x.id = nvl(i.getStringExtra("id"));
        x.title = nvl(i.getStringExtra("title"));
        x.author = nvl(i.getStringExtra("author"));
        x.type = i.getStringExtra("type") == null ? "公版书" : i.getStringExtra("type");
        x.source = nvl(i.getStringExtra("source"));
        x.license = nvl(i.getStringExtra("license"));
        x.desc = nvl(i.getStringExtra("desc"));
        x.downloadUrl = nvl(i.getStringExtra("downloadUrl"));
        x.previewUrl = nvl(i.getStringExtra("previewUrl"));
        x.coverUrl = nvl(i.getStringExtra("coverUrl"));
        x.metaLine = nvl(i.getStringExtra("metaLine"));
        x.rating = i.getDoubleExtra("rating", 0);
        x.ratingsCount = i.getIntExtra("ratingsCount", 0);
        x.mine = i.getBooleanExtra("mine", false);
        x.aiNote = nvl(i.getStringExtra("aiNote"));
        x.aiRecommended = i.getBooleanExtra("aiRecommended", false);
        return x;
    }

    private static String nvl(String s) {
        return s == null ? "" : s;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Ui.init(this);
        super.onCreate(savedInstanceState);
        Ui.init(this);
        r = readResource();
        if (r.id.length() == 0) {
            Ui.toast(this, "资源不存在");
            finish();
            return;
        }
        setContentView(build());
        Ui.syncBars(this);
        try {
            getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        } catch (Throwable ignored) {
        }
        refreshComments();
        refreshRating();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!Ui.ensureTheme(this)) {
            return;
        }
        refreshComments();
        refreshRating();
    }

    private View build() {
        LinearLayout root = Ui.col(this);
        root.setBackground(Ui.pageBg(this));
        root.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // ---- 1. 顶部栏：返回 36 + 标题 + 收藏 36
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
        TextView title = Ui.tv(this, "资源详情", 15.5f, Ui.TEXT, true);
        title.setPadding(dp(10), 0, dp(10), 0);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        favBtn = new FrameLayout(this);
        favBtn.setBackground(Ui.bgStroke(Ui.CARD, 999, Ui.LINE, 0.7f, this));
        favBtn.setElevation(dp(2));
        favBtn.setContentDescription("收藏");
        favBtn.setClickable(true);
        favBtn.setFocusable(true);
        favIcon = Ui.icon(this, "star", Ui.TEXT2, 17);
        FrameLayout.LayoutParams fvic = new FrameLayout.LayoutParams(dp(17), dp(17));
        fvic.gravity = Gravity.CENTER;
        favBtn.addView(favIcon, fvic);
        top.addView(favBtn, new LinearLayout.LayoutParams(dp(36), dp(36)));
        favBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean now = !isFav();
                SharedPreferences.Editor ed = getSharedPreferences(PREFS, MODE_PRIVATE).edit();
                if (now) {
                    ed.putBoolean(FAV_PREFIX + r.id, true);
                } else {
                    ed.remove(FAV_PREFIX + r.id);
                }
                ed.apply();
                paintFav();
                Ui.toast(ResourceDetailActivity.this, now ? "已收藏，可在「我的 → 我的收藏」查看" : "已取消收藏");
            }
        });
        root.addView(top, Ui.lpMatchWrap());

        // ---- scroll body
        sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        sv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        content = Ui.col(this);
        content.setPadding(dp(20), dp(6), dp(20), dp(20));
        sv.addView(content, FrameLayoutParams());
        root.addView(sv);

        // ---- 2. v5 氛围渐变头卡（dt-hero）：76×102 书脊封面 + 衬线书名 + 作者/来源 + 授权徽章 + 评分
        LinearLayout hero = Ui.col(this);
        hero.setBackground(Ui.tintCard(this, 18));
        hero.setElevation(dp(2));
        hero.setPadding(dp(14), dp(14), dp(14), dp(14));
        LinearLayout head = Ui.row(this);
        head.setGravity(Gravity.TOP);
        head.addView(RemoteCover.cover(this, r.title, r.author, 76, 102, 12, "音频".equals(r.type), Community.coverCandidates(r)));
        LinearLayout hcol = Ui.col(this);
        LinearLayout.LayoutParams hclp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        hclp.leftMargin = dp(14);
        hcol.setLayoutParams(hclp);
        TextView t = Ui.serif(this, r.title.length() == 0 ? "未命名资源" : r.title, 18, Ui.TEXT, true);
        t.setMaxLines(2);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setLineSpacing(dp(1), 1.25f);
        hcol.addView(t);
        String meta = r.author.length() == 0 ? "佚名" : r.author;
        meta = meta + " · " + (r.source.length() == 0 ? "来源未标注" : r.source)
                + " · " + (r.license.length() == 0 ? "授权未标注" : r.license);
        TextView mt = Ui.tv(this, meta, 11.5f, Ui.TEXT3, false);
        mt.setPadding(0, dp(5), 0, 0);
        mt.setMaxLines(2);
        mt.setEllipsize(TextUtils.TruncateAt.END);
        hcol.addView(mt);
        // 授权 / 支持翻译听徽章
        boolean openLicHero = Community.isOpenLicense(r);
        LinearLayout tagsRow = Ui.row(this);
        tagsRow.setPadding(0, dp(7), 0, 0);
        LinearLayout licBadge = Ui.row(this);
        licBadge.setGravity(Gravity.CENTER_VERTICAL);
        licBadge.setBackground(Ui.bg(openLicHero ? Ui.OK_SOFT : Ui.WARN_SOFT, 999, this));
        licBadge.setPadding(dp(8), dp(3), dp(9), dp(3));
        licBadge.addView(Ui.icon(this, "shield", openLicHero ? Ui.OK : Ui.WARN, 10));
        TextView licT = Ui.tv(this, openLicHero ? "开放授权" : "授权待核实", 10, openLicHero ? Ui.OK : Ui.WARN, true);
        licT.setPadding(dp(4), 0, 0, 0);
        licBadge.addView(licT);
        tagsRow.addView(licBadge);
        if ("公版书".equals(r.type)) {
            LinearLayout trBadge = Ui.row(this);
            trBadge.setGravity(Gravity.CENTER_VERTICAL);
            trBadge.setBackground(Ui.bg(Ui.GOLD_SOFT, 999, this));
            trBadge.setPadding(dp(8), dp(3), dp(9), dp(3));
            trBadge.addView(Ui.icon(this, "translate", Ui.GOLD, 10));
            TextView trT = Ui.tv(this, "支持翻译听", 10, Ui.GOLD, true);
            trT.setPadding(dp(4), 0, 0, 0);
            trBadge.addView(trT);
            LinearLayout.LayoutParams trlp = Ui.lpWrap();
            trlp.leftMargin = dp(5);
            tagsRow.addView(trBadge, trlp);
        }
        hcol.addView(tagsRow);
        ratingSummary = Ui.tv(this, "", 11, Ui.TEXT2, false);
        ratingSummary.setPadding(0, dp(7), 0, 0);
        hcol.addView(ratingSummary);
        // 互动评分星行（star 双色图标，可点 1–5 星）
        LinearLayout stars = Ui.row(this);
        stars.setPadding(0, dp(4), 0, 0);
        final int mine = Community.myRating(this, r.id);
        for (int i = 1; i <= 5; i++) {
            final int star = i;
            ImageView st = Ui.icon(this, "star", mine >= i ? Ui.GOLD : Ui.TEXT3, 18);
            st.setContentDescription("评 " + i + " 星");
            st.setClickable(true);
            st.setFocusable(true);
            st.setPadding(dp(1), dp(2), dp(5), dp(2));
            st.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Community.setMyRating(ResourceDetailActivity.this, r.id, star);
                    refreshRating();
                }
            });
            stars.addView(st);
        }
        hcol.addView(stars);
        head.addView(hcol);
        hero.addView(head, Ui.lpMatchWrap());
        LinearLayout.LayoutParams herlp = Ui.lpMatchWrap();
        herlp.bottomMargin = dp(4);
        content.addView(hero, herlp);

        // ---- 3. 动作行：加入资产并朗读（brand 实心高 44）+ 试听（card 高 44）
        LinearLayout actions = Ui.row(this);
        LinearLayout.LayoutParams alp = Ui.lpMatchWrap();
        alp.topMargin = dp(16);
        alp.bottomMargin = dp(14);
        actions.setLayoutParams(alp);
        listenBtn = new TextView(this);
        boolean isAudio = "音频".equals(r.type);
        listenBtn.setText(isAudio ? "加入音频资产" : "加入资产并朗读");
        listenBtn.setTextSize(14.5f);
        listenBtn.setTypeface(Ui.SANS_BOLD);
        listenBtn.setTextColor(Ui.BRAND_INK);
        listenBtn.setGravity(Gravity.CENTER);
        listenBtn.setBackground(Ui.creamGrad(this, 12));
        listenBtn.setElevation(dp(3));
        listenBtn.setContentDescription(isAudio ? "加入音频资产" : "加入资产并朗读");
        LinearLayout.LayoutParams l1 = new LinearLayout.LayoutParams(0, dp(44), 1f);
        listenBtn.setLayoutParams(l1);
        listenBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startAdd(true);
            }
        });
        actions.addView(listenBtn);
        previewBtn = new TextView(this);
        previewBtn.setText("试听");
        previewBtn.setTextSize(14.5f);
        previewBtn.setTypeface(Ui.SANS_MEDIUM);
        previewBtn.setTextColor(Ui.TEXT);
        previewBtn.setGravity(Gravity.CENTER);
        previewBtn.setBackground(Ui.card(this, 12));
        previewBtn.setElevation(dp(2));
        previewBtn.setContentDescription("试听片段");
        LinearLayout.LayoutParams l2 = new LinearLayout.LayoutParams(0, dp(44), 1f);
        l2.leftMargin = dp(10);
        previewBtn.setLayoutParams(l2);
        previewBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startPreview();
            }
        });
        actions.addView(previewBtn);
        content.addView(actions);

        // ---- 4. 简介 12/1.75 最多 2 行
        String desc = r.desc.length() == 0 ? "暂无简介。" : r.desc;
        if (desc.length() > 72) {
            desc = desc.substring(0, 72) + "…";
        }
        TextView de = Ui.tv(this, desc, 12, Ui.TEXT2, false);
        de.setLineSpacing(dp(3), 1.5f);
        de.setMaxLines(2);
        de.setEllipsize(TextUtils.TruncateAt.END);
        content.addView(de, Ui.lpMatchWrap());

        if (r.metaLine != null && r.metaLine.trim().length() > 0) {
            TextView ml = Ui.tv(this, r.metaLine.trim(), 11.5f, Ui.TEXT2, false);
            ml.setLineSpacing(dp(2), 1.4f);
            ml.setPadding(0, dp(8), 0, 0);
            content.addView(ml, Ui.lpMatchWrap());
        }

        // ---- 4.5 v1.1.0: AI 推荐理由 + 授权状态提示
        if (r.aiNote != null && r.aiNote.trim().length() > 0) {
            String aiTxt = (r.aiRecommended ? "AI 推荐：" : "") + r.aiNote.trim();
            TextView aiTv = Ui.tv(this, aiTxt, 11.5f, r.aiRecommended ? Ui.BRAND : Ui.TEXT3, r.aiRecommended);
            aiTv.setLineSpacing(dp(2), 1.4f);
            aiTv.setPadding(0, dp(8), 0, 0);
            content.addView(aiTv, Ui.lpMatchWrap());
        }
        boolean openLic = Community.isOpenLicense(r);
        if (!openLic) {
            TextView licTv = Ui.tv(this, "授权待核实：该资源未标注明确开放授权（" + (r.license.length() == 0 ? "未标注" : r.license)
                            + "），可能受著作权保护，请确认你有权使用后再加入。",
                    11, Ui.WARN, false);
            licTv.setLineSpacing(dp(2), 1.45f);
            licTv.setPadding(0, dp(8), 0, 0);
            content.addView(licTv, Ui.lpMatchWrap());
        }

        // ---- 5. 评论头部
        LinearLayout chead = Ui.row(this);
        LinearLayout.LayoutParams chlp = Ui.lpMatchWrap();
        chlp.topMargin = dp(20);
        chlp.bottomMargin = dp(4);
        chead.setLayoutParams(chlp);
        chead.addView(Ui.tv(this, "听友评论", 16, Ui.TEXT, true));
        commentCount = Ui.tv(this, " 0 条", 11.5f, Ui.TEXT3, false);
        commentCount.setPadding(dp(8), 0, 0, 0);
        chead.addView(commentCount);
        chead.addView(Ui.flex(this));
        final TextView sortBtn = Ui.tv(this, "最热 ▾", 12, Ui.BRAND, true);
        sortBtn.setPadding(dp(8), dp(4), 0, dp(4));
        sortBtn.setClickable(true);
        sortBtn.setFocusable(true);
        sortBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hotSort = !hotSort;
                sortBtn.setText(hotSort ? "最热 ▾" : "最新 ▾");
                refreshComments();
            }
        });
        chead.addView(sortBtn);
        content.addView(chead);

        commentsBox = Ui.col(this);
        content.addView(commentsBox, Ui.lpMatchWrap());

        // ---- 7. 底部常驻写评论栏
        LinearLayout bottom = Ui.col(this);
        bottom.setPadding(dp(12), dp(6), dp(12), dp(8));
        bottom.setBackgroundColor(Ui.BG);
        replyHint = Ui.tv(this, "", 11, Ui.BRAND, true);
        replyHint.setPadding(dp(8), 0, 0, dp(4));
        replyHint.setVisibility(View.GONE);
        replyHint.setClickable(true);
        replyHint.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                clearReply();
            }
        });
        bottom.addView(replyHint, Ui.lpMatchWrap());

        LinearLayout bar = Ui.row(this);
        bar.setBackground(Ui.glass(this, 24));
        bar.setElevation(dp(8));
        bar.setPadding(dp(14), 0, dp(6), 0);
        bar.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        input = new EditText(this);
        input.setBackgroundColor(Color.TRANSPARENT);
        input.setHint("写下你的听感…");
        input.setHintTextColor(Ui.TEXT3);
        input.setTextColor(Ui.TEXT);
        input.setTextSize(13);
        input.setSingleLine(true);
        input.setPadding(0, 0, 0, 0);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setImeOptions(EditorInfo.IME_ACTION_SEND);
        input.setContentDescription("写评论");
        input.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, android.view.KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_SEND
                        || (event != null && event.getKeyCode() == android.view.KeyEvent.KEYCODE_ENTER)) {
                    sendComment();
                    return true;
                }
                return false;
            }
        });
        bar.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        FrameLayout send = new FrameLayout(this);
        send.setBackground(Ui.brandGrad(this, 999));
        send.setElevation(dp(2));
        send.setLayoutParams(new LinearLayout.LayoutParams(dp(36), dp(36)));
        send.setContentDescription("发表评论");
        send.setClickable(true);
        send.setFocusable(true);
        FrameLayout.LayoutParams sendIc = new FrameLayout.LayoutParams(dp(15), dp(15));
        sendIc.gravity = Gravity.CENTER;
        send.addView(Ui.icon(this, "send", Ui.isNight() ? 0xFF090B14 : 0xFFFFFFFF, 15), sendIc);
        send.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sendComment();
            }
        });
        bar.addView(send);
        bottom.addView(bar);
        root.addView(bottom, Ui.lpMatchWrap());
        return root;
    }

    /** FrameLayout.LayoutParams 避免额外 import。 */
    private static ViewGroup.LayoutParams FrameLayoutParams() {
        return new android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private boolean isFav() {
        return getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(FAV_PREFIX + r.id, false);
    }

    private void paintFav() {
        if (favBtn == null) {
            return;
        }
        boolean on = isFav();
        if (favIcon != null) {
            Ui.tintIcon(favIcon, on ? Ui.GOLD : Ui.TEXT2);
        }
        favBtn.setBackground(Ui.bgStroke(on ? Ui.GOLD_SOFT : Ui.CARD, 999, on ? Ui.alpha(Ui.GOLD, 0.4f) : Ui.LINE, 0.7f, this));
        favBtn.setContentDescription(on ? "取消收藏" : "收藏");
    }

    private void refreshRating() {
        List<Community.Comment> cs = Community.comments(this, r.id);
        double avg = Community.ratingOf(this, r.id);
        if (avg <= 0) {
            avg = r.rating;
        }
        int count = Math.max(r.ratingsCount, cs.size());
        String txt = avg > 0 ? String.format(Locale.US, "%.1f 分", avg) : "暂无评分";
        ratingSummary.setText(txt + " · " + count + " 人评价");
        paintFav();
    }

    private void refreshComments() {
        if (commentsBox == null) {
            return;
        }
        List<Community.Comment> all = new ArrayList<>(Community.comments(this, r.id));
        if (hotSort) {
            Collections.sort(all, new Comparator<Community.Comment>() {
                @Override
                public int compare(Community.Comment a, Community.Comment b) {
                    if (a.likes != b.likes) {
                        return b.likes - a.likes;
                    }
                    return Long.compare(b.time, a.time);
                }
            });
        } else {
            Collections.sort(all, new Comparator<Community.Comment>() {
                @Override
                public int compare(Community.Comment a, Community.Comment b) {
                    return Long.compare(b.time, a.time);
                }
            });
        }
        commentsBox.removeAllViews();
        commentCount.setText(" " + all.size() + " 条");
        if (all.isEmpty()) {
            LinearLayout empty = Ui.cardBox(this, 12, 14, 16);
            TextView e = Ui.tv(this, "还没有听友评论，来写下第一条听感吧。", 12, Ui.TEXT3, false);
            e.setGravity(Gravity.CENTER);
            empty.addView(e);
            commentsBox.addView(empty, Ui.lpMatchWrap());
            return;
        }
        for (final Community.Comment cm : all) {
            commentsBox.addView(buildComment(cm, all), Ui.lpMatchWrap());
        }
    }

    private LinearLayout buildComment(final Community.Comment cm, List<Community.Comment> all) {
        LinearLayout card = Ui.cardBox(this, 12, 12, 12);
        LinearLayout.LayoutParams clp = Ui.lpMatchWrap();
        clp.bottomMargin = dp(9);
        card.setLayoutParams(clp);

        LinearLayout top = Ui.row(this);
        top.setGravity(Gravity.TOP);
        TextView av = new TextView(this);
        String initial = cm.author == null || cm.author.length() == 0 ? "听" : cm.author.substring(0, 1);
        av.setText(initial.toUpperCase(Locale.ROOT));
        av.setTextSize(11.5f);
        av.setTypeface(Ui.SANS_BOLD);
        av.setTextColor(Ui.BRAND);
        av.setGravity(Gravity.CENTER);
        av.setBackground(Ui.bg(Ui.BRAND_SOFT, 999, this));
        top.addView(av, new LinearLayout.LayoutParams(dp(26), dp(26)));
        LinearLayout tcol = Ui.col(this);
        LinearLayout.LayoutParams tclp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tclp.leftMargin = dp(8);
        tcol.setLayoutParams(tclp);
        String name = cm.author == null || cm.author.length() == 0 ? "听友" : cm.author;
        if (cm.mine) {
            name = name + "（我）";
        }
        tcol.addView(Ui.tv(this, name, 12.5f, Ui.TEXT, true));
        LinearLayout sr = Ui.row(this);
        sr.setPadding(0, dp(2), 0, 0);
        for (int i = 0; i < 5; i++) {
            ImageView star = Ui.icon(this, "star", i < cm.rating ? Ui.GOLD : Ui.TEXT3, 10);
            LinearLayout.LayoutParams slp = Ui.lpWrap();
            if (i > 0) {
                slp.leftMargin = dp(1.5f);
            }
            sr.addView(star, slp);
        }
        tcol.addView(sr);
        top.addView(tcol);
        top.addView(Ui.tv(this, fmtTime(cm.time), 10, Ui.TEXT3, false));
        card.addView(top, Ui.lpMatchWrap());

        TextView body = Ui.tv(this, cm.text, 12.5f, Ui.TEXT, false);
        body.setLineSpacing(dp(3), 1.6f);
        body.setPadding(0, dp(8), 0, dp(6));
        card.addView(body);

        int replies = 0;
        for (Community.Comment x : all) {
            if (cm.id.equals(x.replyTo)) {
                replies++;
            }
        }
        LinearLayout foot = Ui.row(this);
        foot.setGravity(Gravity.CENTER_VERTICAL);
        final LinearLayout likeBtn = Ui.row(this);
        likeBtn.setGravity(Gravity.CENTER_VERTICAL);
        likeBtn.setPadding(0, dp(4), dp(16), dp(4));
        likeBtn.addView(Ui.icon(this, "heart", cm.liked ? Ui.BRAND : Ui.TEXT3, 12));
        TextView likeT = Ui.tv(this, " " + cm.likes, 10.5f, cm.liked ? Ui.BRAND : Ui.TEXT3, false);
        likeBtn.addView(likeT);
        likeBtn.setClickable(true);
        likeBtn.setFocusable(true);
        likeBtn.setContentDescription("点赞评论");
        likeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Community.likeComment(ResourceDetailActivity.this, r.id, cm.id);
                refreshComments();
            }
        });
        foot.addView(likeBtn);
        LinearLayout replyBtn = Ui.row(this);
        replyBtn.setGravity(Gravity.CENTER_VERTICAL);
        replyBtn.setPadding(0, dp(4), dp(12), dp(4));
        replyBtn.addView(Ui.icon(this, "comment", Ui.TEXT3, 12));
        TextView replyT = Ui.tv(this, " 回复" + (replies > 0 ? " " + replies : ""), 10.5f, Ui.TEXT3, false);
        replyBtn.addView(replyT);
        replyBtn.setClickable(true);
        replyBtn.setFocusable(true);
        replyBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                replyToId = cm.id;
                replyToName = cm.author;
                replyHint.setText("正在回复 @" + cm.author + " · 点此取消");
                replyHint.setVisibility(View.VISIBLE);
                input.setHint("回复 @" + cm.author + "…");
                input.requestFocus();
                showKeyboard(input);
            }
        });
        foot.addView(replyBtn);
        card.addView(foot, Ui.lpMatchWrap());
        return card;
    }

    private static String fmtTime(long ms) {
        if (ms <= 0) {
            return "";
        }
        long diff = System.currentTimeMillis() - ms;
        if (diff < 60000L) {
            return "刚刚";
        }
        if (diff < 3600000L) {
            return (diff / 60000L) + " 分钟前";
        }
        if (diff < 86400000L) {
            return (diff / 3600000L) + " 小时前";
        }
        return new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(new Date(ms));
    }

    private void clearReply() {
        replyToId = "";
        replyToName = "";
        if (replyHint != null) {
            replyHint.setVisibility(View.GONE);
        }
        if (input != null) {
            input.setHint("写下你的听感…");
        }
    }

    private void sendComment() {
        if (input == null) {
            return;
        }
        String text = input.getText().toString().trim();
        if (text.length() == 0) {
            Ui.toast(this, "先写点听感再发送");
            return;
        }
        int rating = Community.myRating(this, r.id);
        if (rating <= 0) {
            rating = 5;
        }
        Community.addComment(this, r.id, text, rating, replyToId);
        input.setText("");
        clearReply();
        hideKeyboard(input);
        refreshRating();
        refreshComments();
        if (sv != null) {
            sv.post(new Runnable() {
                @Override
                public void run() {
                    sv.fullScroll(View.FOCUS_DOWN);
                }
            });
        }
        Ui.toast(this, "评论已发布");
    }

    /** v1.1.0: 加入资产前必须确认来源 / 授权 / 用途；未核实授权时给出醒目风险提示。 */
    private void startAdd(final boolean thenListen) {
        if (listenBtn == null || "busy".equals(listenBtn.getTag())) {
            return;
        }
        boolean openLic = Community.isOpenLicense(r);
        new AlertDialog.Builder(this)
                .setTitle(openLic ? "确认加入资产" : "授权待核实 · 请谨慎确认")
                .setMessage(Community.importConfirmText(r))
                .setNegativeButton("取消", null)
                .setPositiveButton(openLic ? "同意并加入" : "我已确认有权使用并加入", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        doStartAdd(thenListen);
                    }
                })
                .show();
    }

    private void doStartAdd(final boolean thenListen) {
        if (listenBtn == null || "busy".equals(listenBtn.getTag())) {
            return;
        }
        listenBtn.setTag("busy");
        listenBtn.setText("正在加入…");
        listenBtn.setAlpha(0.75f);
        final Context app = getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final Library.Book b = Community.addToLibrary(app, r, null);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            resetListenBtn();
                            if (b == null) {
                                Ui.toast(ResourceDetailActivity.this, "已加入资产");
                                return;
                            }
                            Ui.toast(ResourceDetailActivity.this, "已加入资产：《" + b.title + "》");
                            if (thenListen && !"audio".equals(b.format) && Library.get(ResourceDetailActivity.this, b.id) != null) {
                                PlaybackService.play(ResourceDetailActivity.this, b.id, 0, Prefs.lastMode(ResourceDetailActivity.this), 0);
                                Intent m = new Intent(ResourceDetailActivity.this, MainActivity.class);
                                m.putExtra("tab", "listen");
                                m.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                                startActivity(m);
                                finish();
                            } else if ("audio".equals(b.format)) {
                                Intent m = new Intent(ResourceDetailActivity.this, MainActivity.class);
                                m.putExtra("tab", "assets");
                                m.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                                startActivity(m);
                                finish();
                            }
                        }
                    });
                } catch (final Throwable t) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            resetListenBtn();
                            String msg = t.getMessage() == null ? t.toString() : t.getMessage();
                            Ui.toast(ResourceDetailActivity.this, "加入失败：" + msg);
                        }
                    });
                }
            }
        }, "nomi-resource-add").start();
    }

    private void resetListenBtn() {
        if (listenBtn != null) {
            listenBtn.setTag(null);
            listenBtn.setText("音频".equals(r.type) ? "加入音频资产" : "加入资产并朗读");
            listenBtn.setAlpha(1f);
        }
    }

    private void startPreview() {
        if (previewBtn == null || "busy".equals(previewBtn.getTag())) {
            return;
        }
        previewBtn.setTag("busy");
        previewBtn.setText("准备中…");
        previewBtn.setAlpha(0.75f);
        final Context app = getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final String preview = Community.previewText(app, r);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            resetPreviewBtn();
                            showPreviewSheet(preview);
                        }
                    });
                } catch (final Throwable t) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            resetPreviewBtn();
                            String msg = t.getMessage() == null ? t.toString() : t.getMessage();
                            Ui.toast(ResourceDetailActivity.this, "试听失败：" + msg);
                        }
                    });
                }
            }
        }, "nomi-resource-preview").start();
    }

    private void resetPreviewBtn() {
        if (previewBtn != null) {
            previewBtn.setTag(null);
            previewBtn.setText("试听");
            previewBtn.setAlpha(1f);
        }
    }

    private void showPreviewSheet(String preview) {
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(this);
        TextView t = Ui.tv(this, r.title, 15, Ui.TEXT, true);
        t.setLineSpacing(dp(2), 1.3f);
        box.addView(t);
        TextView m = Ui.tv(this, (r.author.length() == 0 ? "佚名" : r.author) + " · " + (r.license.length() == 0 ? "授权未标注" : r.license), 11, Ui.TEXT3, false);
        m.setPadding(0, dp(4), 0, dp(10));
        box.addView(m);
        TextView body = Ui.tv(this, preview == null ? "（暂无内容）" : preview, 13.5f, Ui.TEXT2, false);
        body.setLineSpacing(dp(4), 1.6f);
        box.addView(body);
        TextView close = Ui.ghostBtn(this, "关闭");
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (holder[0] != null) {
                    holder[0].dismiss();
                }
            }
        });
        box.addView(Ui.sheetActions(this, close));
        holder[0] = Ui.bottomSheet(this, "试听片段", box);
    }

    private static void showKeyboard(View v) {
        try {
            InputMethodManager imm = (InputMethodManager) v.getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showSoftInput(v, InputMethodManager.SHOW_IMPLICIT);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void hideKeyboard(View v) {
        try {
            InputMethodManager imm = (InputMethodManager) v.getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
            }
        } catch (Throwable ignored) {
        }
    }
}
