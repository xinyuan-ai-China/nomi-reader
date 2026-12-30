package com.nomi.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.graphics.Color;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * v1.1.0 歌单与排序页：新建 / 重命名 / 删除歌单，向歌单添加 / 移除曲目，
 * 并支持按住歌曲右侧「≡」拖动手柄自定义播放顺序（立即持久化到 music_playlists.json）。
 */
public final class PlaylistActivity extends Activity {

    private LinearLayout chipRow;
    private LinearLayout listBox;
    private TextView titleSub;
    private TextView actionRename;
    private TextView actionDelete;
    private TextView actionAdd;
    private TextView hint;
    private String activeId = MusicStore.DEFAULT_ID;

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.init(this);
        setContentView(build());
        Ui.syncBars(this);
        activeId = MusicStore.activeId(this);
        rebuild();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!Ui.ensureTheme(this)) {
            return;
        }
        if (listBox != null) {
            rebuild();
        }
    }

    private View build() {
        LinearLayout root = Ui.col(this);
        root.setBackground(Ui.pageBg(this));
        root.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout top = Ui.row(this);
        top.setPadding(dp(16), dp(10), dp(16), dp(8));
        TextView back = Ui.iconCircle(this, "back");
        back.setTextSize(22);
        back.setContentDescription("返回");
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        top.addView(back);
        TextView title = Ui.tv(this, "歌单选择", 15, Ui.TEXT, true);
        title.setPadding(dp(10), 0, 0, 0);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(top, Ui.lpMatchWrap());

        LinearLayout body = Ui.col(this);
        body.setPadding(dp(20), dp(4), dp(20), dp(20));

        titleSub = Ui.tv(this, "切换播放歌单，或按住右侧句柄拖拽调整顺序。", 11.5f, Ui.TEXT3, false);
        titleSub.setLineSpacing(dp(2), 1.4f);
        body.addView(titleSub, Ui.lpMatchWrap());

        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout.LayoutParams hlp = Ui.lpMatchWrap();
        hlp.topMargin = dp(12);
        hlp.bottomMargin = dp(10);
        hsv.setLayoutParams(hlp);
        chipRow = Ui.row(this);
        hsv.addView(chipRow);
        body.addView(hsv);

        LinearLayout actions = Ui.row(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actionRename = pill("重命名");
        actionDelete = pill("删除歌单");
        actionAdd = pill("添加歌曲");
        actions.addView(actionRename, Ui.lpWrap());
        LinearLayout.LayoutParams gap1 = Ui.lpWrap();
        gap1.leftMargin = dp(8);
        actions.addView(actionDelete, gap1);
        LinearLayout.LayoutParams gap2 = Ui.lpWrap();
        gap2.leftMargin = dp(8);
        actions.addView(actionAdd, gap2);
        LinearLayout.LayoutParams alp = Ui.lpMatchWrap();
        alp.bottomMargin = dp(8);
        body.addView(actions, alp);

        hint = Ui.tv(this, "", 11, Ui.TEXT3, false);
        hint.setPadding(0, dp(4), 0, dp(6));
        body.addView(hint, Ui.lpMatchWrap());

        listBox = Ui.col(this);
        body.addView(listBox, Ui.lpMatchWrap());

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(body, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return root;
    }

    private TextView pill(String label) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(12);
        t.setTextColor(Ui.BRAND);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(12), dp(7), dp(12), dp(7));
        t.setBackground(Ui.bg(Ui.BRAND_SOFT, 18, this));
        t.setClickable(true);
        t.setFocusable(true);
        return t;
    }

    private void rebuild() {
        if (chipRow == null) {
            return;
        }
        if (!MusicStore.exists(this, activeId)) {
            activeId = MusicStore.DEFAULT_ID;
        }
        Prefs.setMusicPlaylist(this, activeId);

        chipRow.removeAllViews();
        for (final MusicStore.Playlist p : MusicStore.playlists(this)) {
            boolean on = p.id.equals(activeId);
            TextView chip = Ui.chip(this, p.name, on);
            chip.setTextSize(12);
            chip.setPadding(dp(12), dp(7), dp(12), dp(7));
            LinearLayout.LayoutParams lp = Ui.lpWrap();
            lp.rightMargin = dp(6);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    activeId = p.id;
                    Ambience.switchPlaylist(PlaylistActivity.this, activeId);
                    MusicService.send(PlaylistActivity.this, MusicService.ACTION_SYNC);
                    rebuild();
                }
            });
            chipRow.addView(chip, lp);
        }
        TextView addPl = Ui.tv(this, "新建歌单", 12, Ui.BRAND, true);
        addPl.setPadding(dp(12), dp(7), dp(8), dp(7));
        addPl.setClickable(true);
        addPl.setFocusable(true);
        addPl.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                promptNewPlaylist();
            }
        });
        chipRow.addView(addPl);

        boolean builtin = MusicStore.DEFAULT_ID.equals(activeId);
        actionRename.setVisibility(builtin ? View.GONE : View.VISIBLE);
        actionDelete.setVisibility(builtin ? View.GONE : View.VISIBLE);
        actionAdd.setVisibility(builtin ? View.GONE : View.VISIBLE);
        actionRename.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                promptRename();
            }
        });
        actionDelete.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmDelete();
            }
        });
        actionAdd.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                promptAddTracks();
            }
        });
        hint.setText(builtin
                ? "「全部音乐」包含本地音频目录中的所有歌曲，拖动可自定义全局顺序；新导入的歌曲自动排在末尾。"
                : "当前歌单「" + MusicStore.playlistName(this, activeId) + "」：按住右侧手柄拖动排序，点移除仅从歌单移出（不删除本地文件）。");

        listBox.removeAllViews();
        final List<String> names = MusicStore.tracks(this, activeId);
        if (names.isEmpty()) {
            TextView empty = Ui.tv(this, builtin ? "还没有本地音频，请先到资产页导入音乐。" : "这个歌单还没有歌曲，点「添加歌曲」从本地曲库选择。", 12.5f, Ui.TEXT3, false);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(8), dp(28), dp(8), dp(28));
            listBox.addView(empty, Ui.lpMatchWrap());
            return;
        }
        for (int i = 0; i < names.size(); i++) {
            final String nm = names.get(i);
            listBox.addView(buildRow(nm, i, names));
        }
    }

    private View buildRow(String nm, int index, List<String> names) {
        final boolean builtin = MusicStore.DEFAULT_ID.equals(activeId);
        LinearLayout row = Ui.row(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(Ui.bg(Ui.CARD, 12, this));
        row.setElevation(dp(2));
        row.setPadding(dp(12), dp(10), dp(8), dp(10));
        LinearLayout.LayoutParams lp = Ui.lpMatchWrap();
        lp.bottomMargin = dp(7);
        row.setLayoutParams(lp);
        row.setTag(nm);

        final TextView idx = Ui.tnum(this, String.format(java.util.Locale.US, "%02d", index + 1), 11, Ui.TEXT3, true);
        row.addView(idx);
        LinearLayout col = Ui.col(this);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.leftMargin = dp(10);
        col.setLayoutParams(clp);
        TextView nt = Ui.tv(this, nm, 13, Ui.TEXT, false);
        nt.setSingleLine(true);
        nt.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        col.addView(nt);
        String extra = nm + (nm.equals(Ambience.currentMusicName()) && (Ambience.musicPlaying() || Ambience.isMusicPaused())
                ? (Ambience.musicPlaying() ? " · 正在播放" : " · 已暂停") : "");
        col.addView(Ui.tv(this, extra, 10, Ui.TEXT3, false));
        row.addView(col);

        if (!builtin) {
            TextView rm = new TextView(this);
            rm.setTextColor(Ui.TEXT3);
            rm.setGravity(Gravity.CENTER);
            rm.setBackground(Ui.bg(Ui.FILL, 999, this));
            android.graphics.drawable.Drawable rmd = getDrawable(NomiRes.id("close"));
            if (rmd != null) {
                rmd = rmd.mutate();
                rmd.setTint(Ui.TEXT3);
                rmd.setBounds(0, 0, dp(13), dp(13));
                rm.setCompoundDrawables(rmd, null, null, null);
            }
            rm.setContentDescription("从歌单移除 " + nm);
            rm.setLayoutParams(new LinearLayout.LayoutParams(dp(24), dp(24)));
            rm.setClickable(true);
            rm.setFocusable(true);
            rm.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    MusicStore.removeTrack(PlaylistActivity.this, activeId, nm);
                    if (nm.equals(Ambience.currentMusicName()) && Ambience.musicPlaying()) {
                        // Keep playing the current song; it just leaves the playlist for future next/prev.
                    }
                    rebuild();
                }
            });
            row.addView(rm);
        }

        TextView handle = new TextView(this);
        handle.setGravity(Gravity.CENTER);
        android.graphics.drawable.Drawable hd = getDrawable(NomiRes.id("drag"));
        if (hd != null) {
            hd = hd.mutate();
            hd.setTint(Ui.TEXT2);
            hd.setBounds(0, 0, dp(20), dp(20));
            handle.setCompoundDrawables(hd, null, null, null);
        }
        handle.setContentDescription("按住拖动排序 " + nm);
        handle.setLayoutParams(new LinearLayout.LayoutParams(dp(34), dp(40)));
        attachDrag(handle, row, names);
        row.addView(handle);

        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Ambience.switchPlaylist(PlaylistActivity.this, activeId);
                Ambience.playMusicFile(PlaylistActivity.this, nm, Prefs.musicVolume(PlaylistActivity.this));
                MusicService.send(PlaylistActivity.this, MusicService.ACTION_SYNC);
                Ui.toast(PlaylistActivity.this, "正在播放：" + nm);
                rebuild();
            }
        });
        return row;
    }

    /** Long-press / drag the ≡ handle to move the row and persist the new order on release. */
    private void attachDrag(final TextView handle, final View row, final List<String> originalOrder) {
        handle.setOnTouchListener(new View.OnTouchListener() {
            private int startIndex = -1;
            private float downRawY = 0f;
            private boolean dragging = false;
            private boolean orderChanged = false;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN: {
                        startIndex = listBox.indexOfChild(row);
                        if (startIndex < 0) {
                            return false;
                        }
                        downRawY = event.getRawY();
                        dragging = true;
                        orderChanged = false;
                        v.getParent().requestDisallowInterceptTouchEvent(true);
                        row.setAlpha(0.75f);
                        row.setElevation(dp(10));
                        return true;
                    }
                    case MotionEvent.ACTION_MOVE: {
                        if (!dragging) {
                            return false;
                        }
                        float rawY = event.getRawY();
                        int cur = listBox.indexOfChild(row);
                        if (cur < 0) {
                            return true;
                        }
                        int target = cur;
                        for (int i = 0; i < listBox.getChildCount(); i++) {
                            View ch = listBox.getChildAt(i);
                            int[] loc = new int[2];
                            ch.getLocationOnScreen(loc);
                            if (rawY < loc[1] + ch.getHeight() / 2f) {
                                target = i;
                                break;
                            }
                            target = i;
                        }
                        if (target != cur) {
                            listBox.removeViewAt(cur);
                            listBox.addView(row, target);
                            orderChanged = true;
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL: {
                        if (!dragging) {
                            return false;
                        }
                        dragging = false;
                        row.setAlpha(1f);
                        row.setElevation(dp(2));
                        v.getParent().requestDisallowInterceptTouchEvent(false);
                        if (orderChanged) {
                            List<String> ordered = new ArrayList<>();
                            for (int i = 0; i < listBox.getChildCount(); i++) {
                                View ch = listBox.getChildAt(i);
                                Object tag = ch.getTag();
                                if (tag != null) {
                                    ordered.add(tag.toString());
                                }
                            }
                            // Keep any track not represented in the container (e.g. filtered out) at its original spot.
                            for (String n : originalOrder) {
                                if (!ordered.contains(n)) {
                                    ordered.add(n);
                                }
                            }
                            MusicStore.setOrder(PlaylistActivity.this, activeId, ordered);
                            Ui.toast(PlaylistActivity.this, "已保存新的播放顺序");
                            rebuild();
                        }
                        return true;
                    }
                    default:
                        return false;
                }
            }
        });
    }

    private void promptNewPlaylist() {
        final EditText et = new EditText(this);
        et.setHint("歌单名称");
        et.setSingleLine(true);
        et.setInputType(InputType.TYPE_CLASS_TEXT);
        et.setPadding(dp(16), dp(10), dp(16), dp(10));
        new AlertDialog.Builder(this)
                .setTitle("新建歌单")
                .setView(et)
                .setNegativeButton("取消", null)
                .setPositiveButton("创建", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        String name = et.getText().toString().trim();
                        if (name.length() == 0) {
                            Ui.toast(PlaylistActivity.this, "请输入歌单名称");
                            return;
                        }
                        activeId = MusicStore.createPlaylist(PlaylistActivity.this, name);
                        Ambience.switchPlaylist(PlaylistActivity.this, activeId);
                        rebuild();
                    }
                })
                .show();
    }

    private void promptRename() {
        if (MusicStore.DEFAULT_ID.equals(activeId)) {
            return;
        }
        final EditText et = new EditText(this);
        et.setText(MusicStore.playlistName(this, activeId));
        et.setSingleLine(true);
        et.setPadding(dp(16), dp(10), dp(16), dp(10));
        new AlertDialog.Builder(this)
                .setTitle("重命名歌单")
                .setView(et)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        MusicStore.renamePlaylist(PlaylistActivity.this, activeId, et.getText().toString().trim());
                        rebuild();
                    }
                })
                .show();
    }

    private void confirmDelete() {
        if (MusicStore.DEFAULT_ID.equals(activeId)) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("删除歌单")
                .setMessage("删除歌单「" + MusicStore.playlistName(this, activeId) + "」？只删除歌单，不会删除本地音频文件。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        MusicStore.deletePlaylist(PlaylistActivity.this, activeId);
                        activeId = MusicStore.DEFAULT_ID;
                        Ambience.switchPlaylist(PlaylistActivity.this, activeId);
                        rebuild();
                    }
                })
                .show();
    }

    private void promptAddTracks() {
        if (MusicStore.DEFAULT_ID.equals(activeId)) {
            return;
        }
        final List<String> all = MusicStore.allTracks(this);
        final List<String> inList = MusicStore.tracks(this, activeId);
        final List<String> candidates = new ArrayList<>();
        for (String n : all) {
            if (!inList.contains(n)) {
                candidates.add(n);
            }
        }
        if (candidates.isEmpty()) {
            Ui.toast(this, all.isEmpty() ? "曲库还没有音频，请先在资产页导入" : "曲库中的歌曲都已在这个歌单里");
            return;
        }
        final boolean[] checked = new boolean[candidates.size()];
        new AlertDialog.Builder(this)
                .setTitle("添加歌曲到歌单")
                .setMultiChoiceItems(candidates.toArray(new String[0]), checked, new DialogInterface.OnMultiChoiceClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which, boolean isChecked) {
                        checked[which] = isChecked;
                    }
                })
                .setNegativeButton("取消", null)
                .setPositiveButton("添加", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        for (int i = 0; i < candidates.size(); i++) {
                            if (checked[i]) {
                                MusicStore.addTrack(PlaylistActivity.this, activeId, candidates.get(i));
                            }
                        }
                        rebuild();
                    }
                })
                .show();
    }
}
