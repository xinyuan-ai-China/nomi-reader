package com.nomi.app;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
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

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * §5.9 集锦页：句子 / 章节 / 混音配方，保留来源定位，可试听、点赞、归入合集、
 * 生成分享卡片；混音配方可一键套用到三路混音。
 */
public final class CollectionsActivity extends Activity {

    private static final String[] FILTERS = {"全部", "句子", "章节", "音乐"};
    private static final String[] KINDS = {"sentence", "sentence", "chapter", "mix"};

    private int filter = 0;
    private boolean built = false;
    private LinearLayout listBox;
    private TextView emptyView;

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
        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!Ui.ensureTheme(this)) {
            return;
        }
        if (built) {
            refresh();
        }
    }

    private View build() {
        LinearLayout root = Ui.col(this);
        root.setBackground(Ui.pageBg(this));
        root.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 1. 顶部栏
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
        TextView title = Ui.tv(this, "集锦", 15, Ui.TEXT, true);
        title.setPadding(dp(10), 0, 0, 0);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        FrameLayout add = new FrameLayout(this);
        add.setBackground(Ui.bgStroke(Ui.CARD, 999, Ui.LINE, 0.7f, this));
        add.setElevation(dp(2));
        add.setContentDescription("新建集锦");
        add.setClickable(true);
        add.setFocusable(true);
        add.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showNew();
            }
        });
        FrameLayout.LayoutParams alpic = new FrameLayout.LayoutParams(dp(18), dp(18));
        alpic.gravity = Gravity.CENTER;
        add.addView(Ui.icon(this, "plus", Ui.BRAND, 18), alpic);
        top.addView(add, new LinearLayout.LayoutParams(dp(36), dp(36)));
        root.addView(top, Ui.lpMatchWrap());

        // 2. 类型分段
        Ui.Segmented seg = new Ui.Segmented(this, FILTERS, filter, new Ui.Segmented.OnPick() {
            @Override
            public void onPick(int index) {
                filter = index;
                refresh();
            }
        });
        LinearLayout.LayoutParams slp = Ui.lpMatchWrap();
        slp.leftMargin = dp(20);
        slp.rightMargin = dp(20);
        slp.bottomMargin = dp(10);
        seg.setLayoutParams(slp);
        root.addView(seg);

        // 3. list
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        sv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        listBox = Ui.col(this);
        listBox.setPadding(dp(20), dp(4), dp(20), dp(14));
        emptyView = Ui.tv(this, "", 12.5f, Ui.TEXT3, false);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(dp(12), dp(40), dp(12), dp(20));
        emptyView.setVisibility(View.GONE);
        listBox.addView(emptyView, Ui.lpMatchWrap());
        sv.addView(listBox, new android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(sv);

        // 4. 底部次按钮
        LinearLayout foot = Ui.col(this);
        foot.setPadding(dp(20), dp(6), dp(20), dp(14));
        TextView bottom = Ui.ghostBtn(this, "把当前段落加入集锦", 46);
        bottom.setContentDescription("把当前段落加入集锦");
        bottom.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (PlaybackSheets.addCurrentToCollection(CollectionsActivity.this)) {
                    refresh();
                }
            }
        });
        foot.addView(bottom, Ui.lpMatchWrap());
        root.addView(foot, Ui.lpMatchWrap());
        return root;
    }

    private void refresh() {
        if (listBox == null) {
            return;
        }
        while (listBox.getChildCount() > 1) {
            listBox.removeViewAt(1);
        }
        List<Community.CollectionItem> all = Community.collections(this);
        List<Community.CollectionItem> items = new ArrayList<>();
        for (Community.CollectionItem it : all) {
            if (filter == 0 || KINDS[filter].equals(it.kind)) {
                items.add(it);
            }
        }
        if (items.isEmpty()) {
            emptyView.setVisibility(View.VISIBLE);
            emptyView.setText(all.isEmpty()
                    ? "集锦还是空的。\n在播放页打开「更多 → 播放设置 → 加入集锦」，或点下方按钮把当前段落收进来；也可以保存当前三路混音配方。"
                    : "还没有「" + FILTERS[filter] + "」类型的集锦。");
            return;
        }
        emptyView.setVisibility(View.GONE);
        for (final Community.CollectionItem it : items) {
            listBox.addView(buildCard(it), Ui.lpMatchWrap());
        }
    }

    private LinearLayout buildCard(final Community.CollectionItem it) {
        LinearLayout card = Ui.cardBox(this, 14, 14, 14);
        LinearLayout.LayoutParams clp = Ui.lpMatchWrap();
        clp.bottomMargin = dp(10);
        card.setLayoutParams(clp);
        card.setContentDescription("集锦，" + kindLabel(it.kind));
        boolean isMix = "mix".equals(it.kind);

        // 引用文字 13.5 / 1.75
        String body = it.text == null ? "" : it.text.trim();
        if (isMix && body.length() == 0) {
            body = "混音配方";
        }
        TextView quote = Ui.tv(this, body, 13.5f, Ui.TEXT, false);
        quote.setLineSpacing(dp(4), 1.6f);
        quote.setMaxLines(isMix ? 3 : 5);
        quote.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(quote, Ui.lpMatchWrap());

        // 来源行
        LinearLayout src = Ui.row(this);
        LinearLayout.LayoutParams slp = Ui.lpMatchWrap();
        slp.topMargin = dp(10);
        src.setLayoutParams(slp);
        int[] grad = Ui.COVER_GRADS[Ui.coverIndex(it.colorKey == null || it.colorKey.length() == 0 ? (isMix ? "mix" : it.bookTitle) : it.colorKey)];
        View dot = new View(this);
        dot.setBackground(Ui.bg(grad[0], 5, this));
        src.addView(dot, new LinearLayout.LayoutParams(dp(16), dp(16)));
        String srcText;
        if (isMix) {
            String noiseName = Ambience.labelFor(this, it.recipeNoise == null ? "" : it.recipeNoise);
            String music = it.recipeMusic == null || it.recipeMusic.length() == 0 ? "无音乐" : it.recipeMusic;
            srcText = "混音配方 · " + noiseName + " + " + music + " + " + PlaybackSheets.currentVoiceLabel(this);
        } else {
            String bt = it.bookTitle == null || it.bookTitle.length() == 0 ? "未知来源" : it.bookTitle;
            srcText = bt + " · 第 " + (it.chapter + 1) + " 章 · 第 " + (it.seg + 1) + " 段";
        }
        TextView st = Ui.tv(this, srcText, 10.5f, Ui.TEXT3, false);
        st.setSingleLine(true);
        st.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        stlp.leftMargin = dp(7);
        src.addView(st, stlp);
        card.addView(src);

        // 分隔线
        View div = new View(this);
        div.setBackgroundColor(Ui.LINE);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.7f)));
        dlp.topMargin = dp(11);
        dlp.bottomMargin = dp(8);
        card.addView(div, dlp);

        // 动作行
        LinearLayout actions = Ui.row(this);
        TextView listen = Ui.tv(this, "试听", 11.5f, Ui.BRAND, true);
        listen.setPadding(dp(2), dp(8), dp(10), dp(8));
        listen.setClickable(true);
        listen.setFocusable(true);
        listen.setContentDescription("试听集锦片段");
        listen.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!"mix".equals(it.kind)) {
                    previewItem(it);
                }
            }
        });
        if (isMix) {
            listen.setVisibility(View.GONE);
        }
        actions.addView(listen);
        final TextView like = Ui.tv(this, (it.liked ? "已赞 " : "赞 ") + it.likes, 11.5f, it.liked ? Ui.BRAND : Ui.TEXT3, false);
        like.setPadding(dp(6), dp(8), dp(12), dp(8));
        like.setClickable(true);
        like.setFocusable(true);
        like.setContentDescription("点赞集锦");
        like.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                it.liked = !it.liked;
                it.likes = Math.max(0, it.likes + (it.liked ? 1 : -1));
                Community.updateCollection(CollectionsActivity.this, it);
                refresh();
            }
        });
        actions.addView(like);
        TextView album = Ui.tv(this, "◫ " + (it.album == null || it.album.length() == 0 ? "默认合集" : it.album), 11.5f, Ui.TEXT2, false);
        album.setSingleLine(true);
        album.setEllipsize(TextUtils.TruncateAt.END);
        album.setPadding(dp(6), dp(8), dp(8), dp(8));
        album.setClickable(true);
        album.setFocusable(true);
        album.setContentDescription("修改所属合集");
        album.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                editAlbum(it);
            }
        });
        actions.addView(album, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView main = new TextView(this);
        main.setText(isMix ? "一键套用" : "生成卡片");
        main.setTextSize(11.5f);
        main.setTypeface(Ui.SANS_BOLD);
        main.setTextColor(Ui.BRAND_INK);
        main.setGravity(Gravity.CENTER);
        main.setPadding(dp(12), dp(7), dp(12), dp(7));
        main.setBackground(Ui.bg(Ui.BRAND, 999, this));
        main.setContentDescription(isMix ? "一键套用混音配方" : "生成分享卡片");
        main.setClickable(true);
        main.setFocusable(true);
        main.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if ("mix".equals(it.kind)) {
                    applyMix(it);
                } else {
                    showShareCard(it);
                }
            }
        });
        actions.addView(main);
        card.addView(actions, Ui.lpMatchWrap());

        card.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                confirmDelete(it);
                return true;
            }
        });
        return card;
    }

    private static String kindLabel(String kind) {
        if ("chapter".equals(kind)) {
            return "章节";
        }
        if ("mix".equals(kind)) {
            return "混音配方";
        }
        return "句子";
    }

    private void previewItem(Community.CollectionItem it) {
        String bid = it.bookId == null ? "" : it.bookId;
        if (bid.length() == 0 || Library.get(this, bid) == null) {
            Ui.toast(this, "原书已不在资产里，无法试听；可以长按删除这条集锦");
            return;
        }
        String mode = Prefs.lastMode(this);
        if (mode == null || mode.length() == 0) {
            mode = ScriptBuilder.MODE_READ;
        }
        PlaybackService.play(this, bid, Math.max(0, it.chapter), mode, Math.max(0, it.seg));
        Ui.toast(this, "从原段落开始试听：《" + (it.bookTitle == null ? "" : it.bookTitle) + "》");
    }

    private void applyMix(Community.CollectionItem it) {
        try {
            int mv = Math.max(0, Math.min(100, it.musicVol));
            int nv = Math.max(0, Math.min(100, it.noiseVol));
            int rv = Math.max(0, Math.min(100, it.narrVol));
            Prefs.setMusicVolume(this, mv);
            Prefs.setAmbVolume(this, nv);
            Prefs.setNarrationVolume(this, rv);
            String music = it.recipeMusic == null ? "" : it.recipeMusic;
            if (music.length() > 0 && Ambience.musicNames(this).contains(music)) {
                Prefs.setMusicEnabled(this, true);
                Prefs.setMusicTrack(this, music);
                Ambience.playMusicFile(this, music, mv);
            }
            String noise = it.recipeNoise == null ? "" : it.recipeNoise;
            boolean builtin = false;
            for (String id : Ambience.BUILTIN_IDS) {
                if (id.equals(noise)) {
                    builtin = true;
                    break;
                }
            }
            if (builtin) {
                Prefs.setAmbEnabled(this, true);
                Prefs.setAmbTrack(this, noise);
                Ambience.playNoise(this, noise, nv);
            }
            PlaybackService.setNarrationVolume(this, rv);
            MusicService.send(this, MusicService.ACTION_SYNC);
            Ui.toast(this, "已套用混音配方：音乐 " + mv + "% · 白噪声 " + nv + "% · 朗读 " + rv + "%");
        } catch (Throwable t) {
            Ui.toast(this, "套用失败：" + (t.getMessage() == null ? t.toString() : t.getMessage()));
        }
    }

    private void showShareCard(final Community.CollectionItem it) {
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(this);
        LinearLayout previewCard = Ui.cardBox(this, 14, 16, 16);
        previewCard.setBackground(Ui.bg(Ui.BRAND_SOFT, 14, this));
        TextView q = Ui.tv(this, "「" + (it.text == null ? "" : it.text.trim()) + "」", 13.5f, Ui.TEXT, true);
        q.setLineSpacing(dp(4), 1.65f);
        q.setMaxLines(6);
        q.setEllipsize(TextUtils.TruncateAt.END);
        previewCard.addView(q);
        String bt = it.bookTitle == null || it.bookTitle.length() == 0 ? "未知来源" : it.bookTitle;
        TextView from = Ui.tv(this, "——《" + bt + "》第 " + (it.chapter + 1) + " 章 · 第 " + (it.seg + 1) + " 段\n来自 诺眠 NOMI", 11, Ui.TEXT3, false);
        from.setPadding(0, dp(8), 0, 0);
        from.setLineSpacing(dp(2), 1.5f);
        previewCard.addView(from);
        box.addView(previewCard, Ui.lpMatchWrap());
        final String share = "「" + (it.text == null ? "" : it.text.trim()) + "」\n——《" + bt + "》第 " + (it.chapter + 1) + " 章 · 第 " + (it.seg + 1) + " 段\n来自 诺眠 NOMI";
        TextView copy = Ui.primaryBtn(this, "复制分享卡片", 44);
        LinearLayout.LayoutParams clp = Ui.lpMatchWrap();
        clp.topMargin = dp(12);
        copy.setLayoutParams(clp);
        copy.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("集锦卡片", share));
                        Ui.toast(CollectionsActivity.this, "分享卡片已复制，可粘贴给朋友");
                    }
                } catch (Throwable t) {
                    Ui.toast(CollectionsActivity.this, "复制失败：" + t.getMessage());
                }
            }
        });
        box.addView(copy);
        TextView close = Ui.ghostBtn(this, "关闭", 44);
        LinearLayout.LayoutParams cl2 = Ui.lpMatchWrap();
        cl2.topMargin = dp(8);
        close.setLayoutParams(cl2);
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (holder[0] != null) {
                    holder[0].dismiss();
                }
            }
        });
        box.addView(close);
        holder[0] = Ui.bottomSheet(this, "分享卡片", box);
    }

    private void editAlbum(final Community.CollectionItem it) {
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(this);
        final EditText e = Ui.edit(this, "合集名称，如：睡前必听", it.album == null ? "" : it.album, false);
        e.setSingleLine(true);
        box.addView(e);
        LinearLayout quick = Ui.row(this);
        LinearLayout.LayoutParams qlp = Ui.lpMatchWrap();
        qlp.topMargin = dp(10);
        quick.setLayoutParams(qlp);
        final String[] albums = {"默认合集", "睡前必听", "雨夜私藏", "通勤路上"};
        for (final String al : albums) {
            TextView chip = Ui.chip(this, al, al.equals(it.album));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(6);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    e.setText(al);
                }
            });
            quick.addView(chip, lp);
        }
        android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.addView(quick);
        box.addView(hs);
        TextView cancel = Ui.ghostBtn(this, "取消");
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (holder[0] != null) {
                    holder[0].dismiss();
                }
            }
        });
        TextView ok = Ui.ghostBtn(this, "保存合集");
        ok.setTextColor(Ui.BRAND);
        ok.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String al = e.getText().toString().trim();
                if (al.length() == 0) {
                    al = "默认合集";
                }
                it.album = al;
                Community.updateCollection(CollectionsActivity.this, it);
                if (holder[0] != null) {
                    holder[0].dismiss();
                }
                Ui.toast(CollectionsActivity.this, "已归入合集「" + al + "」");
                refresh();
            }
        });
        box.addView(Ui.sheetActions(this, cancel, ok));
        holder[0] = Ui.bottomSheet(this, "所属合集", box);
    }

    private void showNew() {
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(this);
        TextView hint = Ui.tv(this, "把正在朗读的段落、整章，或当前三路混音保存为一条集锦。", 11.5f, Ui.TEXT3, false);
        hint.setPadding(0, 0, 0, dp(10));
        hint.setLineSpacing(dp(2), 1.45f);
        box.addView(hint);
        box.addView(newOption("把当前段落加入集锦", "句子 · 保留书名 / 章 / 段定位", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (holder[0] != null) {
                    holder[0].dismiss();
                }
                if (PlaybackSheets.addCurrentToCollection(CollectionsActivity.this)) {
                    refresh();
                }
            }
        }));
        box.addView(newOption("把当前整章加入集锦", "章节 · 截取整章正文", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (holder[0] != null) {
                    holder[0].dismiss();
                }
                if (PlaybackSheets.addChapterToCollection(CollectionsActivity.this)) {
                    refresh();
                }
            }
        }));
        box.addView(newOption("保存当前混音配方", "音乐 + 白噪声 + 朗读三路音量", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (holder[0] != null) {
                    holder[0].dismiss();
                }
                if (PlaybackSheets.addMixToCollection(CollectionsActivity.this)) {
                    refresh();
                }
            }
        }));
        holder[0] = Ui.bottomSheet(this, "新建集锦", box);
    }

    private LinearLayout newOption(String title, String sub, View.OnClickListener l) {
        LinearLayout row = Ui.col(this);
        row.setBackground(Ui.bg(Ui.FILL, 12, this));
        row.setPadding(dp(14), dp(11), dp(14), dp(11));
        LinearLayout.LayoutParams lp = Ui.lpMatchWrap();
        lp.bottomMargin = dp(8);
        row.setLayoutParams(lp);
        row.addView(Ui.tv(this, title, 14, Ui.TEXT, true));
        row.addView(Ui.tv(this, sub, 11, Ui.TEXT3, false));
        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(l);
        return row;
    }

    private void confirmDelete(final Community.CollectionItem it) {
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(this);
        TextView msg = Ui.tv(this, "删除这条" + kindLabel(it.kind) + "？\n只会从集锦移除，不影响原书与资产。", 13.5f, Ui.TEXT2, false);
        msg.setLineSpacing(dp(3), 1.4f);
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
                Community.deleteCollection(CollectionsActivity.this, it.id);
                Ui.toast(CollectionsActivity.this, "已从集锦移除");
                refresh();
            }
        });
        box.addView(Ui.sheetActions(this, cancel, ok));
        holder[0] = Ui.bottomSheet(this, "删除集锦", box);
    }
}
