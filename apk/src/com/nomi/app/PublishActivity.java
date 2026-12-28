package com.nomi.app;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * §5.5 发布资源页：上传区（虚线）、格式与体积校验、解析反馈、表单、标签、双层版权声明、
 * 草稿自动保存、提交后进入审核态（不直接公开）。
 */
public final class PublishActivity extends Activity {

    private static final int REQ_FILE = 201;
    private static final long MAX_SIZE = 200L * 1024L * 1024L;
    private static final String[] TYPES = {"书籍", "音频", "歌单"};
    private static final String[] TAG_SUGGEST = {"睡前", "短篇", "治愈", "悬疑", "公版", "英文", "童话", "诗歌"};

    private int typeIdx = 0;
    private String pubId = "";
    private String existingStatus = "";

    private EditText titleE, authorE, sourceE, descE;
    private LinearLayout uploadArea, tagsBox, fileRow;
    private TextView uploadTitle, uploadSub, statusPill, submitBtn;
    private boolean c1, c2;
    private TextView box1, box2;

    private String fileName = "";
    private String filePath = "";
    private long fileSize = 0L;
    private int chapters = -1; // -1 未选择
    private final List<String> tags = new ArrayList<>();
    private boolean hydrating = false;
    private boolean busy = false;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable autoSave = new Runnable() {
        @Override
        public void run() {
            saveDraft();
        }
    };

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Ui.init(this);
        super.onCreate(savedInstanceState);
        Ui.init(this);
        String editId = getIntent() == null ? null : getIntent().getStringExtra("publication_id");
        setContentView(build());
        Ui.syncBars(this);
        try {
            getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        } catch (Throwable ignored) {
        }
        if (editId != null && editId.length() > 0) {
            loadExisting(editId);
        }
        updateSubmit();
        renderFile();
        renderTags();
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(autoSave);
        saveDraft();
        super.onPause();
    }

    private View build() {
        LinearLayout root = Ui.col(this);
        root.setBackground(Ui.pageBg(this));
        root.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // ---- 1. 顶部栏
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
        TextView t = Ui.tv(this, "发布资源", 15, Ui.TEXT, true);
        t.setPadding(dp(10), 0, 0, 0);
        top.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(top, Ui.lpMatchWrap());

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout c = Ui.col(this);
        c.setPadding(dp(20), dp(4), dp(20), dp(24));

        // ---- 2. 类型分段
        Ui.Segmented seg = new Ui.Segmented(this, TYPES, typeIdx, new Ui.Segmented.OnPick() {
            @Override
            public void onPick(int index) {
                typeIdx = index;
                uploadTitle.setText("点击选择文件，或拖入此处");
                if (index == 1 || index == 2) {
                    uploadSub.setText("MP3 / M4A / WAV / FLAC · 单文件 ≤ 200 MB");
                } else {
                    uploadSub.setText("EPUB / TXT · 单文件 ≤ 200 MB");
                }
                scheduleAutoSave();
            }
        });
        LinearLayout.LayoutParams segLp = Ui.lpMatchWrap();
        segLp.bottomMargin = dp(12);
        c.addView(seg, segLp);

        // ---- 3. 上传区（1.5px 虚线 line 圆角 16）
        uploadArea = Ui.col(this);
        GradientDrawable dash = Ui.bg(Ui.CARD, 16, this);
        dash.setStroke(Math.max(1, dp(1.5f)), Ui.LINE, dp(5), dp(4));
        uploadArea.setBackground(dash);
        uploadArea.setPadding(dp(16), dp(16), dp(16), dp(16));
        uploadArea.setGravity(Gravity.CENTER_HORIZONTAL);
        uploadArea.setClickable(true);
        uploadArea.setFocusable(true);
        uploadArea.setContentDescription("选择要发布的文件");
        uploadArea.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickFile();
            }
        });
        TextView upIcon = new TextView(this);
        upIcon.setText("↥");
        upIcon.setTextSize(18);
        upIcon.setTypeface(Ui.SANS_BOLD);
        upIcon.setTextColor(Ui.BRAND);
        upIcon.setGravity(Gravity.CENTER);
        upIcon.setBackground(Ui.bg(Ui.BRAND_SOFT, 12, this));
        uploadArea.addView(upIcon, new LinearLayout.LayoutParams(dp(40), dp(40)));
        uploadTitle = Ui.tv(this, "点击选择文件，或拖入此处", 14, Ui.TEXT, true);
        uploadTitle.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams utlp = Ui.lpWrap();
        utlp.topMargin = dp(9);
        uploadArea.addView(uploadTitle, utlp);
        uploadSub = Ui.tv(this, "EPUB / TXT · 单文件 ≤ 200 MB", 11, Ui.TEXT3, false);
        uploadSub.setGravity(Gravity.CENTER);
        uploadSub.setPadding(0, dp(4), 0, 0);
        uploadArea.addView(uploadSub);
        c.addView(uploadArea, Ui.lpMatchWrap());

        // ---- 4. 已上传文件行
        fileRow = Ui.row(this);
        fileRow.setBackground(Ui.card(this, 12));
        fileRow.setElevation(dp(2));
        fileRow.setPadding(dp(10), dp(9), dp(10), dp(9));
        LinearLayout.LayoutParams flp = Ui.lpMatchWrap();
        flp.topMargin = dp(10);
        fileRow.setLayoutParams(flp);
        TextView fIcon = new TextView(this);
        fIcon.setText("▤");
        fIcon.setTextSize(14);
        fIcon.setTypeface(Ui.SANS_BOLD);
        fIcon.setTextColor(Ui.BRAND);
        fIcon.setGravity(Gravity.CENTER);
        fIcon.setBackground(Ui.bg(Ui.BRAND_SOFT, 9, this));
        fileRow.addView(fIcon, new LinearLayout.LayoutParams(dp(34), dp(34)));
        LinearLayout fcol = Ui.col(this);
        LinearLayout.LayoutParams fclp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        fclp.leftMargin = dp(10);
        fcol.setLayoutParams(fclp);
        TextView fn = Ui.tv(this, "", 13, Ui.TEXT, true);
        fn.setSingleLine(true);
        fn.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        fn.setTag("name");
        fcol.addView(fn);
        TextView fs = Ui.tv(this, "", 10.5f, Ui.TEXT3, false);
        fs.setTag("sub");
        fcol.addView(fs);
        fileRow.addView(fcol);
        statusPill = new TextView(this);
        statusPill.setTag("pill");
        fileRow.addView(statusPill);
        c.addView(fileRow);

        // ---- 5. 表单
        TextView sec = Ui.sectionTitle(this, "资源信息");
        c.addView(sec);
        titleE = Ui.edit(this, "书名 / 资源标题", "", false);
        titleE.setSingleLine(true);
        titleE.setFilters(new InputFilter[]{new InputFilter.LengthFilter(60)});
        c.addView(Ui.formField(this, "标题", titleE));
        authorE = Ui.edit(this, "作者 / 上传者", "", false);
        authorE.setSingleLine(true);
        c.addView(Ui.formField(this, "作者 / 来源", authorE));
        sourceE = Ui.edit(this, "来源站点或原创说明（选填）", "", false);
        sourceE.setSingleLine(true);
        c.addView(Ui.formField(this, "来源", sourceE));
        descE = Ui.edit(this, "一两句话介绍这段内容（选填）", "", true);
        descE.setMinLines(2);
        descE.setMaxLines(4);
        c.addView(Ui.formField(this, "简介", descE));

        // tags
        LinearLayout tagField = Ui.col(this);
        tagField.addView(Ui.label(this, "标签"));
        tagsBox = Ui.row(this);
        tagsBox.setOrientation(LinearLayout.HORIZONTAL);
        TextView addTag = new TextView(this);
        addTag.setText("＋ 添加");
        addTag.setTextSize(12);
        addTag.setTypeface(Ui.SANS_BOLD);
        addTag.setTextColor(Ui.BRAND);
        addTag.setGravity(Gravity.CENTER);
        addTag.setPadding(dp(12), dp(7), dp(12), dp(7));
        addTag.setBackground(Ui.bg(Ui.BRAND_SOFT, 999, this));
        addTag.setClickable(true);
        addTag.setFocusable(true);
        addTag.setContentDescription("添加标签");
        addTag.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showAddTag();
            }
        });
        tagsBox.addView(addTag, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout tagScrollWrap = Ui.row(this);
        tagScrollWrap.setOrientation(LinearLayout.HORIZONTAL);
        // 简化：标签直接在 tagsBox 中排布（最多 6 个，允许自动换行由行内横向滚动）
        android.widget.HorizontalScrollView thsv = new android.widget.HorizontalScrollView(this);
        thsv.setHorizontalScrollBarEnabled(false);
        tagsBox.setLayoutParams(new android.widget.HorizontalScrollView.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        thsv.addView(tagsBox);
        tagField.addView(thsv);
        tagField.setPadding(0, 0, 0, dp(12));
        c.addView(tagField);

        // ---- 6. 双层版权声明
        LinearLayout copy = Ui.cardBox(this, 12, 14, 14);
        TextView ct = Ui.tv(this, "版权声明", 14, Ui.TEXT, true);
        copy.addView(ct);
        box1 = checkRow(copy, "我确认发布内容为公版内容、CC0 授权或本人自有版权，并有权在本应用分享。", false, 0);
        box2 = checkRow(copy, "我确认文件不含 DRM 加密与第三方受版权保护内容，且愿意承担由此产生的责任。", false, 1);
        c.addView(copy, Ui.lpMatchWrap());

        // ---- 7. 主按钮 + 说明
        submitBtn = Ui.primaryBtn(this, "提交发布", 48);
        LinearLayout.LayoutParams slp = Ui.lpMatchWrap();
        slp.topMargin = dp(16);
        submitBtn.setLayoutParams(slp);
        submitBtn.setContentDescription("提交发布");
        submitBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                submit();
            }
        });
        c.addView(submitBtn);
        TextView note = Ui.tv(this, "提交后进入审核，通过后出现在「发现」页；可在「我的 → 我的发布」随时下架或编辑。草稿会自动保存在本机。", 11, Ui.TEXT3, false);
        note.setLineSpacing(dp(2), 1.55f);
        note.setPadding(0, dp(10), 0, 0);
        c.addView(note);

        // watchers for autosave
        TextWatcher tw = new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (!hydrating) {
                    scheduleAutoSave();
                }
            }
        };
        titleE.addTextChangedListener(tw);
        authorE.addTextChangedListener(tw);
        sourceE.addTextChangedListener(tw);
        descE.addTextChangedListener(tw);

        sv.addView(c, new android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return root;
    }

    private TextView checkRow(LinearLayout parent, final String text, boolean checked, final int which) {
        final LinearLayout row = Ui.row(this);
        row.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams rlp = Ui.lpMatchWrap();
        rlp.topMargin = dp(10);
        row.setLayoutParams(rlp);
        final TextView box = new TextView(this);
        box.setGravity(Gravity.CENTER);
        box.setContentDescription(which == 0 ? "确认公版或自有版权" : "确认无 DRM 与第三方版权内容");
        box.setClickable(true);
        box.setFocusable(true);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(18), dp(18));
        blp.topMargin = dp(2);
        row.addView(box, blp);
        TextView desc = Ui.tv(this, text, 11.5f, Ui.TEXT2, false);
        desc.setLineSpacing(dp(2), 1.6f);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        dlp.leftMargin = dp(9);
        row.addView(desc, dlp);
        final TextView[] holder = new TextView[]{box};
        final boolean[] state = new boolean[]{checked};
        final Runnable paint = new Runnable() {
            @Override
            public void run() {
                holder[0].setText(state[0] ? "✓" : "");
                holder[0].setTextSize(11);
                holder[0].setTypeface(Ui.SANS_BOLD);
                holder[0].setTextColor(Ui.BRAND_INK);
                GradientDrawable g = new GradientDrawable();
                g.setCornerRadius(dp(6));
                if (state[0]) {
                    g.setColor(Ui.BRAND);
                } else {
                    g.setColor(Color.TRANSPARENT);
                    g.setStroke(Math.max(1, dp(1.5f)), Ui.TEXT3);
                }
                holder[0].setBackground(g);
            }
        };
        paint.run();
        if (which == 0) {
            box1 = box;
        } else {
            box2 = box;
        }
        View.OnClickListener click = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                state[0] = !state[0];
                if (which == 0) {
                    c1 = state[0];
                } else {
                    c2 = state[0];
                }
                paint.run();
                updateSubmit();
            }
        };
        row.setOnClickListener(click);
        box.setOnClickListener(click);
        parent.addView(row);
        return box;
    }

    private void setChecked(TextView box, boolean on) {
        if (box == null) {
            return;
        }
        box.setText(on ? "✓" : "");
        box.setTextSize(11);
        box.setTypeface(Ui.SANS_BOLD);
        box.setTextColor(Ui.BRAND_INK);
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(6));
        if (on) {
            g.setColor(Ui.BRAND);
        } else {
            g.setColor(Color.TRANSPARENT);
            g.setStroke(Math.max(1, dp(1.5f)), Ui.TEXT3);
        }
        box.setBackground(g);
    }

    private void updateSubmit() {
        if (submitBtn == null) {
            return;
        }
        boolean editing = "published".equals(existingStatus);
        submitBtn.setText(editing ? "保存修改" : "提交发布");
        boolean ready = !busy && titleE.getText().toString().trim().length() > 0
                && filePath.length() > 0 && new File(filePath).exists() && c1 && c2;
        submitBtn.setEnabled(ready);
        submitBtn.setAlpha(ready ? 1f : 0.45f);
    }

    private void scheduleAutoSave() {
        handler.removeCallbacks(autoSave);
        handler.postDelayed(autoSave, 700);
    }

    private void saveDraft() {
        if (hydrating) {
            return;
        }
        String title = titleE.getText().toString().trim();
        if (title.length() == 0 && filePath.length() == 0) {
            return;
        }
        Community.Publication p = pubId.length() == 0 ? new Community.Publication() : Community.getPublication(this, pubId);
        if (p == null) {
            p = new Community.Publication();
            pubId = "";
        }
        if (pubId.length() == 0) {
            p.id = "";
        }
        p.type = TYPES[typeIdx];
        p.title = title;
        p.author = authorE.getText().toString().trim();
        p.source = sourceE.getText().toString().trim();
        p.desc = descE.getText().toString().trim();
        p.tags = joinTags();
        p.fileName = fileName;
        p.filePath = filePath;
        p.fileSize = fileSize;
        if (pubId.length() == 0) {
            p.status = "draft";
        } else if (existingStatus.length() == 0) {
            p.status = p.status == null || p.status.length() == 0 ? "draft" : p.status;
        }
        Community.Publication saved = Community.savePublication(this, p);
        if (saved != null && saved.id != null) {
            pubId = saved.id;
        }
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

    private void loadExisting(String id) {
        Community.Publication p = Community.getPublication(this, id);
        if (p == null) {
            Ui.toast(this, "发布记录不存在");
            return;
        }
        hydrating = true;
        pubId = p.id;
        existingStatus = p.status == null ? "" : p.status;
        for (int i = 0; i < TYPES.length; i++) {
            if (TYPES[i].equals(p.type)) {
                typeIdx = i;
            }
        }
        titleE.setText(p.title == null ? "" : p.title);
        authorE.setText(p.author == null ? "" : p.author);
        sourceE.setText(p.source == null ? "" : p.source);
        descE.setText(p.desc == null ? "" : p.desc);
        tags.clear();
        if (p.tags != null) {
            for (String t : p.tags.split("[,，]")) {
                if (t.trim().length() > 0 && tags.size() < 8) {
                    tags.add(t.trim());
                }
            }
        }
        if (p.filePath != null && p.filePath.length() > 0 && new File(p.filePath).exists()) {
            fileName = p.fileName == null ? new File(p.filePath).getName() : p.fileName;
            filePath = p.filePath;
            fileSize = new File(p.filePath).length();
            if ("书籍".equals(p.type)) {
                String ext = fileName.toLowerCase(Locale.ROOT).endsWith(".epub") ? "epub" : "txt";
                try {
                    chapters = BookParser.parse(new File(filePath), ext).chapters.size();
                } catch (Throwable t) {
                    chapters = 0;
                }
            } else {
                chapters = 0;
            }
        }
        hydrating = false;
        if (typeIdx == 1 || typeIdx == 2) {
            uploadSub.setText("MP3 / M4A / WAV / FLAC · 单文件 ≤ 200 MB");
        }
    }

    private void pickFile() {
        if (busy) {
            return;
        }
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        if (typeIdx == 1 || typeIdx == 2) {
            i.setType("audio/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/*", "application/octet-stream"});
        } else {
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/epub+zip", "text/plain", "text/*", "application/octet-stream"});
        }
        try {
            startActivityForResult(i, REQ_FILE);
        } catch (Throwable t) {
            Ui.toast(this, "无法打开文件选择器：" + t.getMessage());
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_FILE || resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        final Uri uri = data.getData();
        busy = true;
        uploadTitle.setText("正在读取并解析文件…");
        uploadSub.setText("格式与体积校验中");
        updateSubmit();
        final int typeAtPick = typeIdx;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final String name = Library.displayName(getApplicationContext(), uri).replaceAll("[\\\\/:*?\"<>|]", "_");
                    String lower = name.toLowerCase(Locale.ROOT);
                    boolean audio = typeAtPick == 1 || typeAtPick == 2;
                    if (audio) {
                        if (!(lower.endsWith(".mp3") || lower.endsWith(".m4a") || lower.endsWith(".wav") || lower.endsWith(".flac"))) {
                            throw new Exception("音频仅支持 MP3 / M4A / WAV / FLAC");
                        }
                    } else if (!(lower.endsWith(".epub") || lower.endsWith(".txt"))) {
                        throw new Exception("书籍仅支持 EPUB / TXT");
                    }
                    File dir = new File(getFilesDir(), "publish");
                    if (!dir.exists()) {
                        dir.mkdirs();
                    }
                    final File out = new File(dir, System.currentTimeMillis() + "_" + name);
                    InputStream in = getContentResolver().openInputStream(uri);
                    if (in == null) {
                        throw new Exception("无法读取所选文件");
                    }
                    long total = 0L;
                    try {
                        OutputStream os = new FileOutputStream(out);
                        try {
                            byte[] buf = new byte[32768];
                            int n;
                            while ((n = in.read(buf)) > 0) {
                                total += n;
                                if (total > MAX_SIZE) {
                                    throw new Exception("文件超过 200 MB 上限");
                                }
                                os.write(buf, 0, n);
                            }
                        } finally {
                            os.close();
                        }
                    } finally {
                        try {
                            in.close();
                        } catch (Throwable ignored) {
                        }
                    }
                    int ch = 0;
                    if (!audio) {
                        String ext = lower.endsWith(".epub") ? "epub" : "txt";
                        BookParser.BookContent bc = BookParser.parse(out, ext);
                        ch = bc.chapters == null ? 0 : bc.chapters.size();
                        if (ch <= 0) {
                            throw new Exception("未能解析出任何章节，请检查文件内容");
                        }
                    }
                    final int fch = ch;
                    final long fsize = total;
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            busy = false;
                            fileName = name;
                            filePath = out.getAbsolutePath();
                            fileSize = fsize;
                            chapters = fch;
                            if (titleE.getText().toString().trim().length() == 0) {
                                int dot = name.lastIndexOf('.');
                                titleE.setText(dot > 0 ? name.substring(0, dot) : name);
                            }
                            uploadTitle.setText("点击选择文件，或拖入此处");
                            uploadSub.setText(typeAtPick == 0 ? "EPUB / TXT · 单文件 ≤ 200 MB" : "MP3 / M4A / WAV / FLAC · 单文件 ≤ 200 MB");
                            renderFile();
                            updateSubmit();
                            scheduleAutoSave();
                            Ui.toast(PublishActivity.this, "文件已就绪：" + name);
                        }
                    });
                } catch (final Throwable t) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            busy = false;
                            uploadTitle.setText("点击选择文件，或拖入此处");
                            uploadSub.setText(typeAtPick == 0 ? "EPUB / TXT · 单文件 ≤ 200 MB" : "MP3 / M4A / WAV / FLAC · 单文件 ≤ 200 MB");
                            updateSubmit();
                            String msg = t.getMessage() == null ? t.toString() : t.getMessage();
                            Ui.toast(PublishActivity.this, "文件校验失败：" + msg);
                        }
                    });
                }
            }
        }, "nomi-publish-file").start();
    }

    private void renderFile() {
        if (fileRow == null) {
            return;
        }
        if (filePath.length() == 0 || !new File(filePath).exists()) {
            fileRow.setVisibility(View.GONE);
            return;
        }
        fileRow.setVisibility(View.VISIBLE);
        TextView name = fileRow.findViewWithTag("name");
        TextView sub = fileRow.findViewWithTag("sub");
        name.setText(fileName);
        String info = formatSize(fileSize);
        if (typeIdx == 0) {
            info = info + " · 已解析 " + Math.max(0, chapters) + " 章";
        } else {
            info = info + " · 音频文件已就绪";
        }
        sub.setText(info);
        TextView pill = fileRow.findViewWithTag("pill");
        pill.setText("已就绪");
        pill.setTextSize(9.5f);
        pill.setTypeface(Ui.SANS_BOLD);
        pill.setTextColor(Ui.OK);
        pill.setBackground(Ui.bg(Ui.bgSoft(Ui.OK), 5, this));
        pill.setPadding(dp(7), dp(3), dp(7), dp(3));
    }

    private static String formatSize(long bytes) {
        if (bytes >= 1024L * 1024L) {
            return String.format(Locale.US, "%.1f MB", bytes / 1024.0 / 1024.0);
        }
        return String.format(Locale.US, "%.0f KB", Math.max(1.0, bytes / 1024.0));
    }

    private void renderTags() {
        if (tagsBox == null) {
            return;
        }
        View add = tagsBox.getChildCount() > 0 ? tagsBox.getChildAt(tagsBox.getChildCount() - 1) : null;
        tagsBox.removeAllViews();
        for (final String tag : tags) {
            TextView chip = Ui.chip(this, "#" + tag, false);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(6);
            chip.setLayoutParams(lp);
            chip.setContentDescription("标签 " + tag + "，长按移除");
            chip.setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View v) {
                    tags.remove(tag);
                    renderTags();
                    scheduleAutoSave();
                    return true;
                }
            });
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    tags.remove(tag);
                    renderTags();
                    scheduleAutoSave();
                }
            });
            tagsBox.addView(chip);
        }
        if (add != null) {
            if (add.getParent() instanceof ViewGroup) {
                ((ViewGroup) add.getParent()).removeView(add);
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.leftMargin = dp(2);
            tagsBox.addView(add, lp);
        }
    }

    private void showAddTag() {
        final Dialog[] holder = new Dialog[1];
        LinearLayout box = Ui.col(this);
        final EditText e = Ui.edit(this, "输入标签，如：雨夜、公版、短篇", "", false);
        e.setSingleLine(true);
        box.addView(e);
        LinearLayout sugg = Ui.row(this);
        LinearLayout.LayoutParams slp = Ui.lpMatchWrap();
        slp.topMargin = dp(10);
        sugg.setLayoutParams(slp);
        for (final String s : TAG_SUGGEST) {
            TextView chip = Ui.chip(this, s, tags.contains(s));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(6);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (!tags.contains(s) && tags.size() < 8) {
                        tags.add(s);
                    }
                    if (holder[0] != null) {
                        holder[0].dismiss();
                    }
                    renderTags();
                    scheduleAutoSave();
                }
            });
            sugg.addView(chip, lp);
        }
        android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.addView(sugg);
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
        TextView ok = Ui.primaryBtn(this, "添加");
        ok.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String t = e.getText().toString().trim().replace("#", "");
                if (t.length() > 0 && !tags.contains(t) && tags.size() < 8) {
                    tags.add(t);
                }
                if (holder[0] != null) {
                    holder[0].dismiss();
                }
                renderTags();
                scheduleAutoSave();
            }
        });
        box.addView(Ui.sheetActions(this, cancel, ok));
        holder[0] = Ui.bottomSheet(this, "添加标签", box);
    }

    private void submit() {
        if (busy) {
            return;
        }
        String title = titleE.getText().toString().trim();
        if (title.length() == 0) {
            Ui.toast(this, "请填写资源标题");
            return;
        }
        if (filePath.length() == 0 || !new File(filePath).exists()) {
            Ui.toast(this, "请先选择要发布的文件");
            return;
        }
        if (!c1 || !c2) {
            Ui.toast(this, "请先勾选两项版权声明");
            return;
        }
        String status = "published".equals(existingStatus) ? "published" : "review";
        Community.Publication p = pubId.length() == 0 ? new Community.Publication() : Community.getPublication(this, pubId);
        if (p == null) {
            p = new Community.Publication();
        }
        p.type = TYPES[typeIdx];
        p.title = title;
        p.author = authorE.getText().toString().trim();
        p.source = sourceE.getText().toString().trim();
        p.desc = descE.getText().toString().trim();
        p.tags = joinTags();
        p.fileName = fileName;
        p.filePath = filePath;
        p.fileSize = fileSize;
        p.status = status;
        Community.Publication saved = Community.savePublication(this, p);
        if (saved != null) {
            pubId = saved.id;
        }
        DiscoverTab.reset();
        Ui.toast(this, "published".equals(status) ? "修改已保存" : "已提交，正在审核；可在「我的发布」查看状态");
        finish();
    }
}
