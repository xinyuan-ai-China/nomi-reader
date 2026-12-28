package com.nomi.app;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * §5.6 我的发布：四项统计、按状态筛选、编辑 / 下架 / 删除草稿 / 查看评论 / 新建发布。
 * 下架仅从发现页移除，不影响本地资产。
 */
public final class MyPublishActivity extends Activity {

    private static final String[] FILTERS = {"全部", "已发布", "审核中", "草稿"};

    private int filter = 0;
    private boolean built = false;

    private LinearLayout statsRow;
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
        TextView back = Ui.iconCircle(this, "‹");
        back.setTextSize(22);
        back.setContentDescription("返回");
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        top.addView(back);
        TextView title = Ui.tv(this, "我的发布", 15, Ui.TEXT, true);
        title.setPadding(dp(10), 0, 0, 0);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView add = Ui.iconCircle(this, "＋");
        add.setTextSize(19);
        add.setContentDescription("新建发布");
        add.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openNew();
            }
        });
        top.addView(add);
        root.addView(top, Ui.lpMatchWrap());

        // 2. 四项数据
        statsRow = Ui.row(this);
        statsRow.setPadding(dp(20), dp(8), dp(20), dp(12));
        root.addView(statsRow, Ui.lpMatchWrap());

        // 3. 状态分段
        Ui.Segmented seg = new Ui.Segmented(this, FILTERS, filter, new Ui.Segmented.OnPick() {
            @Override
            public void onPick(int index) {
                filter = index;
                refreshList();
            }
        });
        LinearLayout.LayoutParams slp = Ui.lpMatchWrap();
        slp.leftMargin = dp(20);
        slp.rightMargin = dp(20);
        slp.bottomMargin = dp(10);
        seg.setLayoutParams(slp);
        root.addView(seg);

        // 4. list
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        sv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        listBox = Ui.col(this);
        listBox.setPadding(dp(20), dp(4), dp(20), dp(16));
        emptyView = Ui.tv(this, "", 12.5f, Ui.TEXT3, false);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(dp(12), dp(40), dp(12), dp(20));
        emptyView.setVisibility(View.GONE);
        listBox.addView(emptyView, Ui.lpMatchWrap());
        sv.addView(listBox, new android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(sv);

        // 5. 底部次按钮
        LinearLayout foot = Ui.col(this);
        foot.setPadding(dp(20), dp(6), dp(20), dp(14));
        TextView newBtn = Ui.ghostBtn(this, "新建发布", 46);
        newBtn.setContentDescription("新建发布");
        newBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openNew();
            }
        });
        foot.addView(newBtn, Ui.lpMatchWrap());
        root.addView(foot, Ui.lpMatchWrap());
        return root;
    }

    private void openNew() {
        startActivity(new Intent(this, PublishActivity.class));
    }

    private void refresh() {
        List<Community.Publication> all = Community.publications(this);
        int published = 0, review = 0, draft = 0, plays = 0;
        for (Community.Publication p : all) {
            if ("published".equals(p.status)) {
                published++;
            } else if ("review".equals(p.status)) {
                review++;
            } else if ("draft".equals(p.status)) {
                draft++;
            }
            plays += p.plays;
        }
        statsRow.removeAllViews();
        String[] vals = {String.valueOf(published), String.valueOf(review), String.valueOf(draft), String.valueOf(plays)};
        String[] labels = {"已发布", "审核中", "草稿", "总播放"};
        for (int i = 0; i < 4; i++) {
            LinearLayout col = Ui.col(this);
            col.setGravity(Gravity.CENTER);
            TextView v = Ui.tnum(this, vals[i], 16, Ui.TEXT, true);
            v.setGravity(Gravity.CENTER);
            col.addView(v);
            TextView l = Ui.tv(this, labels[i], 10.5f, Ui.TEXT3, false);
            l.setGravity(Gravity.CENTER);
            l.setPadding(0, dp(3), 0, 0);
            col.addView(l);
            statsRow.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        refreshList();
    }

    private void refreshList() {
        if (listBox == null) {
            return;
        }
        List<Community.Publication> all = Community.publications(this);
        List<Community.Publication> items = new ArrayList<>();
        for (Community.Publication p : all) {
            boolean ok;
            if (filter == 0) {
                ok = true;
            } else if (filter == 1) {
                ok = "published".equals(p.status);
            } else if (filter == 2) {
                ok = "review".equals(p.status);
            } else {
                ok = "draft".equals(p.status);
            }
            if (ok) {
                items.add(p);
            }
        }
        // remove everything after emptyView
        while (listBox.getChildCount() > 1) {
            listBox.removeViewAt(1);
        }
        if (items.isEmpty()) {
            emptyView.setVisibility(View.VISIBLE);
            String msg;
            if (all.isEmpty()) {
                msg = "还没有发布记录。\n点击底部「新建发布」，把公版 / 自有内容提交审核。";
            } else if (filter == 0) {
                msg = "暂无发布记录。";
            } else {
                msg = "没有「" + FILTERS[filter] + "」状态的发布。";
            }
            emptyView.setText(msg);
            return;
        }
        emptyView.setVisibility(View.GONE);
        for (Community.Publication p : items) {
            listBox.addView(buildRow(p), Ui.lpMatchWrap());
        }
    }

    private LinearLayout buildRow(final Community.Publication p) {
        LinearLayout row = Ui.row(this);
        row.setBackground(Ui.card(this, 12));
        row.setElevation(dp(2));
        row.setPadding(dp(10), dp(9), dp(10), dp(9));
        LinearLayout.LayoutParams rlp = Ui.lpMatchWrap();
        rlp.bottomMargin = dp(9);
        row.setLayoutParams(rlp);
        row.setClickable(true);
        row.setFocusable(true);
        row.setContentDescription(p.title + "，" + statusLabel(p.status));

        row.addView(Ui.bookCover(this, p.title == null || p.title.length() == 0 ? "未命名" : p.title,
                p.author == null ? "" : p.author, 44, 58, 8));

        LinearLayout col = Ui.col(this);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.leftMargin = dp(11);
        clp.rightMargin = dp(8);
        col.setLayoutParams(clp);
        TextView t = Ui.tv(this, p.title == null || p.title.length() == 0 ? "未命名" : p.title, 13.5f, Ui.TEXT, true);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(t);
        int comments = Community.comments(this, "pub-" + p.id).size();
        String info = (p.type == null || p.type.length() == 0 ? "书籍" : p.type) + " · 播放 " + p.plays
                + " · 评论 " + comments;
        TextView i1 = Ui.tv(this, info, 10.5f, Ui.TEXT3, false);
        i1.setSingleLine(true);
        i1.setEllipsize(TextUtils.TruncateAt.END);
        i1.setPadding(0, dp(4), 0, 0);
        col.addView(i1);
        String when = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(new Date(p.updatedAt > 0 ? p.updatedAt : p.createdAt));
        TextView i2 = Ui.tv(this, "提交时间 " + when, 10.5f, Ui.TEXT3, false);
        i2.setPadding(0, dp(2), 0, 0);
        col.addView(i2);
        row.addView(col);

        row.addView(Ui.statePill(this, statusLabel(p.status), statusKind(p.status)));
        TextView chev = Ui.tv(this, "›", 18, Ui.TEXT3, false);
        chev.setPadding(dp(6), 0, 0, 0);
        row.addView(chev);

        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showActions(p);
            }
        });
        return row;
    }

    private static String statusLabel(String s) {
        if ("published".equals(s)) {
            return "已发布";
        }
        if ("review".equals(s)) {
            return "审核中";
        }
        if ("draft".equals(s)) {
            return "草稿";
        }
        if ("offline".equals(s)) {
            return "已下架";
        }
        return "草稿";
    }

    private static int statusKind(String s) {
        if ("published".equals(s)) {
            return 1;
        }
        if ("review".equals(s)) {
            return 2;
        }
        return 0;
    }

    private void showActions(final Community.Publication p) {
        LinearLayout box = Ui.col(this);
        // header
        LinearLayout head = Ui.row(this);
        head.addView(Ui.bookCover(this, p.title, p.author, 40, 52, 8));
        LinearLayout hc = Ui.col(this);
        LinearLayout.LayoutParams hclp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        hclp.leftMargin = dp(10);
        hc.setLayoutParams(hclp);
        hc.addView(Ui.tv(this, p.title == null ? "未命名" : p.title, 14, Ui.TEXT, true));
        hc.addView(Ui.tv(this, (p.type == null ? "书籍" : p.type) + " · " + statusLabel(p.status), 11, Ui.TEXT3, false));
        head.addView(hc);
        LinearLayout.LayoutParams hlp = Ui.lpMatchWrap();
        hlp.bottomMargin = dp(12);
        box.addView(head, hlp);

        box.addView(actionRow("✎", "编辑", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent i = new Intent(MyPublishActivity.this, PublishActivity.class);
                i.putExtra("publication_id", p.id);
                startActivity(i);
            }
        }));
        box.addView(actionRow("◉", "查看评论", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ResourceDetailActivity.open(MyPublishActivity.this, toResource(p));
            }
        }));
        if ("published".equals(p.status)) {
            box.addView(actionRow("⤓", "下架（仅从发现页移除，本地资产保留）", false, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Community.setPublicationStatus(MyPublishActivity.this, p.id, "offline");
                    DiscoverTab.reset();
                    Ui.toast(MyPublishActivity.this, "已下架：不再出现在发现页，本地资产不受影响");
                    refresh();
                }
            }));
        }
        if ("review".equals(p.status)) {
            box.addView(actionRow("↩", "撤回为草稿", false, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Community.setPublicationStatus(MyPublishActivity.this, p.id, "draft");
                    DiscoverTab.reset();
                    Ui.toast(MyPublishActivity.this, "已撤回为草稿");
                    refresh();
                }
            }));
        }
        box.addView(actionRow("✕", "删除发布", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmDelete(p);
            }
        }));
        Ui.bottomSheet(this, "管理发布", box);
    }

    private LinearLayout actionRow(String glyph, String title, boolean danger, View.OnClickListener l) {
        LinearLayout row = Ui.row(this);
        row.setBackground(Ui.bg(Ui.FILL, 12, this));
        row.setPadding(dp(12), dp(12), dp(12), dp(12));
        LinearLayout.LayoutParams lp = Ui.lpMatchWrap();
        lp.bottomMargin = dp(8);
        row.setLayoutParams(lp);
        TextView ic = Ui.tv(this, glyph, 15, danger ? Ui.WARN : Ui.BRAND, true);
        ic.setGravity(Gravity.CENTER);
        row.addView(ic, new LinearLayout.LayoutParams(dp(26), dp(26)));
        TextView t = Ui.tv(this, title, 14, danger ? (Ui.isNight() ? Ui.WARN : 0xFFC0562A) : Ui.TEXT, false);
        t.setPadding(dp(8), 0, 0, 0);
        row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(Ui.tv(this, "›", 18, Ui.TEXT3, false));
        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(l);
        return row;
    }

    private void confirmDelete(final Community.Publication p) {
        LinearLayout box = Ui.col(this);
        TextView msg = Ui.tv(this, "删除这条发布记录？\n本地副本文件会一并清理，已加入资产的书籍 / 音频不受影响。", 13.5f, Ui.TEXT2, false);
        msg.setLineSpacing(dp(3), 1.4f);
        box.addView(msg);
        TextView cancel = Ui.ghostBtn(this, "取消");
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeSheets();
            }
        });
        TextView ok = Ui.dangerBtn(this, "删除");
        ok.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeSheets();
                try {
                    if (p.filePath != null && p.filePath.length() > 0) {
                        File f = new File(p.filePath);
                        if (f.exists() && f.getAbsolutePath().startsWith(new File(getFilesDir(), "publish").getAbsolutePath())) {
                            //noinspection ResultOfMethodCallIgnored
                            f.delete();
                        }
                    }
                } catch (Throwable ignored) {
                }
                Community.deletePublication(MyPublishActivity.this, p.id);
                DiscoverTab.reset();
                Ui.toast(MyPublishActivity.this, "已删除发布记录");
                refresh();
            }
        });
        box.addView(Ui.sheetActions(this, cancel, ok));
        Ui.bottomSheet(this, "删除发布", box);
    }

    private void closeSheets() {
        PlaybackSheets.dismissTracked();
    }

    private Community.Resource toResource(Community.Publication p) {
        Community.Resource r = new Community.Resource();
        r.id = "pub-" + p.id;
        r.title = p.title == null ? "" : p.title;
        r.author = p.author == null ? "" : p.author;
        r.type = "音频".equals(p.type) ? "音频" : "公版书";
        r.source = "诺眠用户发布";
        r.license = "用户声明合法授权";
        r.desc = p.desc == null ? "" : p.desc;
        r.rating = 4.8;
        r.ratingsCount = Math.max(1, Community.comments(this, r.id).size());
        r.localPublish = true;
        r.mine = true;
        return r;
    }
}
