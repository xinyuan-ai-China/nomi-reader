package com.nomi.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.DialogInterface;
import android.content.Intent;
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
import android.widget.TextView;

import java.io.File;
import java.util.List;
import java.util.Locale;

/**
 * v1.1.0 云盘 / NAS 导入页（PRO）：配置 WebDAV 或 HTTP 文件目录 / JSON 索引，浏览目录并把文件直接下载到本应用：
 * EPUB / TXT 导入书库，音频导入音乐库；PDF / DOCX 必须已配置用户的 AI API，提取文本后整理为阅读版再入书库。
 * 说明：本应用只做文件下载与本地导入，不提供云阅读；账号密码只保存在本机。
 */
public final class CloudDriveActivity extends Activity {

    private EditText eUrl, eUser, ePass, eToken;
    private TextView typeWebDav, typeHttp, status, llmHint;
    private LinearLayout listBox;
    private String type = "webdav";
    private String baseUrl = "";
    private String currentUrl = "";
    private List<CloudDrive.Entry> entries;
    private ProgressDialog progress;

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.init(this);
        setContentView(build());
        Ui.syncBars(this);
        CloudDrive.Config cfg = CloudDrive.config(this);
        type = "http".equalsIgnoreCase(cfg.type) ? "http" : "webdav";
        eUrl.setText(cfg.url);
        eUser.setText(cfg.username);
        ePass.setText(cfg.password);
        eToken.setText(cfg.token);
        refreshTypeChips();
        refreshLlmHint();
    }

    @Override
    protected void onResume() {
        super.onResume();
        Ui.ensureTheme(this);
        refreshLlmHint();
    }

    private View build() {
        LinearLayout root = Ui.col(this);
        root.setBackground(Ui.pageBg(this));
        root.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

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
        TextView title = Ui.tv(this, "云盘 · NAS 导入", 15, Ui.TEXT, true);
        title.setPadding(dp(10), 0, 0, 0);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView pro = Ui.tv(this, "PRO", 10, 0xFFB8863B, true);
        pro.setPadding(dp(8), dp(3), dp(8), dp(3));
        pro.setBackground(Ui.bg(Ui.BRAND_SOFT, 8, this));
        top.addView(pro);
        root.addView(top, Ui.lpMatchWrap());

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout page = Ui.col(this);
        page.setPadding(dp(20), dp(4), dp(20), dp(24));

        TextView intro = Ui.tv(this, "直接连接你的第三方云盘 / NAS（WebDAV 或 HTTP 文件目录 / JSON 索引），把文件下载到本应用后本地查看或收听，不采用云端在线阅读。支持格式：EPUB、TXT、MP3、M4A、FLAC、WAV、OGG、AAC；PDF / DOCX 必须先配置你自己的 AI API，提取文本并整理成阅读版后加入书库（原始文件保留在本机）。", 11.5f, Ui.TEXT3, false);
        intro.setLineSpacing(dp(2), 1.45f);
        page.addView(intro, Ui.lpMatchWrap());

        LinearLayout card = Ui.cardBox(this, 14, 14, 14);
        LinearLayout.LayoutParams clp = Ui.lpMatchWrap();
        clp.topMargin = dp(12);
        clp.bottomMargin = dp(10);
        card.setLayoutParams(clp);

        LinearLayout typeRow = Ui.row(this);
        typeWebDav = Ui.chip(this, "WebDAV / NAS", true);
        typeWebDav.setTextSize(12);
        typeWebDav.setPadding(dp(14), dp(7), dp(14), dp(7));
        typeHttp = Ui.chip(this, "HTTP 目录 / JSON", false);
        typeHttp.setTextSize(12);
        typeHttp.setPadding(dp(14), dp(7), dp(14), dp(7));
        typeWebDav.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                type = "webdav";
                refreshTypeChips();
            }
        });
        typeHttp.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                type = "http";
                refreshTypeChips();
            }
        });
        typeRow.addView(typeWebDav, Ui.lpWrap());
        LinearLayout.LayoutParams gap = Ui.lpWrap();
        gap.leftMargin = dp(8);
        typeRow.addView(typeHttp, gap);
        card.addView(typeRow, Ui.lpMatchWrap());

        card.addView(fieldLabel("地址（WebDAV 目录 / HTTP 目录页 / 单文件直链）"));
        eUrl = input("https://nas.example.com/dav/books/ 或 https://example.com/files/", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        card.addView(eUrl, Ui.lpMatchWrap());
        card.addView(fieldLabel("用户名（WebDAV 账号，可留空）"));
        eUser = input("NAS / 云盘用户名", InputType.TYPE_CLASS_TEXT);
        card.addView(eUser, Ui.lpMatchWrap());
        card.addView(fieldLabel("密码 / 应用专用密码（WebDAV，可留空）"));
        ePass = input("密码（仅保存在本机）", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        card.addView(ePass, Ui.lpMatchWrap());
        card.addView(fieldLabel("访问令牌 Token（HTTP 目录可选，格式：Bearer xxx）"));
        eToken = input("可选：Bearer xxxxx", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        card.addView(eToken, Ui.lpMatchWrap());

        llmHint = Ui.tv(this, "", 11, Ui.TEXT3, false);
        llmHint.setLineSpacing(dp(2), 1.4f);
        LinearLayout.LayoutParams llp = Ui.lpMatchWrap();
        llp.topMargin = dp(8);
        card.addView(llmHint, llp);

        TextView browse = Ui.primaryBtn(this, "保存并浏览目录", 44);
        LinearLayout.LayoutParams blp = Ui.lpMatchWrap();
        blp.topMargin = dp(12);
        browse.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveAndList();
            }
        });
        card.addView(browse, blp);
        page.addView(card, Ui.lpMatchWrap());

        status = Ui.tv(this, "", 11.5f, Ui.TEXT3, false);
        status.setLineSpacing(dp(2), 1.4f);
        page.addView(status, Ui.lpMatchWrap());

        listBox = Ui.col(this);
        LinearLayout.LayoutParams lbp = Ui.lpMatchWrap();
        lbp.topMargin = dp(8);
        page.addView(listBox, lbp);

        TextView legal = Ui.tv(this, "合规提示：请仅下载你拥有权利或已获合法授权的内容。文件由你指定的第三方服务器提供，本应用不托管、不审核其内容；因下载、转换或使用产生的版权等责任由你自行承担。PDF / DOCX 转换会把提取的文本发送给你自己配置的 AI 接口，请勿处理你无权上传的保密内容。", 11, Ui.TEXT3, false);
        legal.setLineSpacing(dp(2), 1.45f);
        legal.setPadding(0, dp(14), 0, 0);
        page.addView(legal, Ui.lpMatchWrap());

        sv.addView(page, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return root;
    }

    private TextView fieldLabel(String text) {
        TextView t = Ui.tv(this, text, 11, Ui.TEXT2, true);
        t.setPadding(0, dp(9), 0, dp(4));
        return t;
    }

    private EditText input(String hint, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setTextSize(12.5f);
        e.setTextColor(Ui.TEXT);
        e.setHintTextColor(Ui.TEXT3);
        e.setSingleLine(true);
        e.setInputType(type);
        e.setPadding(dp(10), dp(9), dp(10), dp(9));
        e.setBackground(Ui.bg(Ui.FILL, 10, this));
        return e;
    }

    private void refreshTypeChips() {
        if (typeWebDav == null || typeHttp == null) {
            return;
        }
        styleChip(typeWebDav, "webdav".equals(type));
        styleChip(typeHttp, "http".equals(type));
    }

    private void styleChip(TextView chip, boolean on) {
        chip.setBackground(Ui.bg(on ? Ui.BRAND_SOFT : Ui.FILL, 999, this));
        chip.setTextColor(on ? Ui.BRAND : Ui.TEXT2);
    }

    private void refreshLlmHint() {
        if (llmHint == null) {
            return;
        }
        LlmClient.LlmConfig cfg = Prefs.llm(this);
        boolean ok = cfg != null && cfg.ok();
        if (ok) {
            llmHint.setText("AI API 已配置（" + (cfg.model == null ? "" : cfg.model) + "）：PDF / DOCX 可下载后提取文本，经你的 API 转为阅读版；费用由你的 API 账户承担。");
            llmHint.setTextColor(Ui.TEXT3);
        } else {
            llmHint.setText("尚未配置 AI API：PDF / DOCX 必须先在「我的 → 高级与开发者」填写 Base URL、API Key 与模型，才能转为阅读版；EPUB / TXT / 音频不受影响。");
            llmHint.setTextColor(Ui.WARN);
        }
    }

    private void saveAndList() {
        CloudDrive.Config cfg = new CloudDrive.Config();
        cfg.type = type;
        cfg.url = eUrl.getText().toString().trim();
        cfg.username = eUser.getText().toString().trim();
        cfg.password = ePass.getText().toString();
        cfg.token = eToken.getText().toString().trim();
        if (!cfg.url.startsWith("http://") && !cfg.url.startsWith("https://")) {
            Ui.toast(this, "请填写以 http:// 或 https:// 开头的地址");
            return;
        }
        CloudDrive.saveConfig(this, cfg);
        baseUrl = cfg.url;
        currentUrl = cfg.url;
        loadList(cfg, currentUrl);
    }

    private void loadList(final CloudDrive.Config cfg, final String url) {
        status.setText("正在读取目录…");
        listBox.removeAllViews();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    CloudDrive.Config c2 = new CloudDrive.Config();
                    c2.type = cfg.type;
                    c2.url = url;
                    c2.username = cfg.username;
                    c2.password = cfg.password;
                    c2.token = cfg.token;
                    final List<CloudDrive.Entry> got = CloudDrive.list(CloudDriveActivity.this, c2);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            entries = got;
                            renderList();
                        }
                    });
                } catch (final Throwable t) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            status.setText("读取失败：" + (t.getMessage() == null ? t.toString() : t.getMessage()));
                        }
                    });
                }
            }
        }).start();
    }

    private void renderList() {
        listBox.removeAllViews();
        if (entries == null) {
            return;
        }
        boolean canUp = currentUrl != null && baseUrl != null && !currentUrl.equals(baseUrl);
        int fileCount = 0;
        for (CloudDrive.Entry e : entries) {
            if (!e.dir) {
                fileCount++;
            }
        }
        status.setText("共 " + entries.size() + " 项（含 " + fileCount + " 个可用文件）。点击文件下载并导入；仅显示可导入格式与目录。\n当前目录：" + currentUrl);
        if (canUp) {
            listBox.addView(entryRow("↑", "返回上级目录", parentUrl(currentUrl), false, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    currentUrl = parentUrl(currentUrl);
                    if (currentUrl == null || !currentUrl.startsWith(baseUrl)) {
                        currentUrl = baseUrl;
                    }
                    loadList(CloudDrive.config(CloudDriveActivity.this), currentUrl);
                }
            }));
        }
        if (entries.isEmpty()) {
            TextView empty = Ui.tv(this, "该目录下没有找到支持的书籍 / 音频 / PDF / Word 文件，或服务器未返回可解析的目录列表。", 12, Ui.TEXT3, false);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(8), dp(24), dp(8), dp(24));
            listBox.addView(empty, Ui.lpMatchWrap());
            return;
        }
        for (final CloudDrive.Entry e : entries) {
            if (e.dir) {
                String sub = "目录";
                try {
                    sub = "目录 · " + new java.net.URL(e.url).getPath();
                } catch (Throwable ignored) {
                }
                if (sub.length() > 70) {
                    sub = sub.substring(0, 70) + "…";
                }
                listBox.addView(entryRow("▸", e.name, sub, false, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        currentUrl = e.url;
                        loadList(CloudDrive.config(CloudDriveActivity.this), currentUrl);
                    }
                }));
            } else {
                String ext = CloudDrive.extOf(e.name).toUpperCase(Locale.ROOT);
                String tag = CloudDrive.needsAi(e.name) ? (ext + " · 需 AI API 转阅读版") : (CloudDrive.isAudio(e.name) ? ext + " · 音频" : ext + " · 书籍");
                if (e.size > 0) {
                    tag += " · " + humanSize(e.size);
                }
                listBox.addView(entryRow(CloudDrive.isAudio(e.name) ? "♪" : "▤", e.name, tag, CloudDrive.needsAi(e.name), new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        confirmDownload(e);
                    }
                }));
            }
        }
    }

    private String parentUrl(String url) {
        if (url == null) {
            return null;
        }
        String u = url;
        int q = u.indexOf('?');
        if (q >= 0) {
            u = u.substring(0, q);
        }
        if (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        int slash = u.lastIndexOf('/');
        if (slash < 0) {
            return null;
        }
        return u.substring(0, slash + 1);
    }

    private String humanSize(long b) {
        if (b < 1024) {
            return b + " B";
        }
        if (b < 1024 * 1024) {
            return String.format(Locale.US, "%.1f KB", b / 1024.0);
        }
        return String.format(Locale.US, "%.1f MB", b / (1024.0 * 1024.0));
    }

    private View entryRow(String glyph, String name, String sub, boolean warn, View.OnClickListener click) {
        LinearLayout row = Ui.row(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(Ui.bg(Ui.CARD, 12, this));
        row.setElevation(dp(2));
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams lp = Ui.lpMatchWrap();
        lp.bottomMargin = dp(7);
        row.setLayoutParams(lp);
        TextView ic = Ui.tv(this, glyph, 15, warn ? Ui.WARN : Ui.BRAND, true);
        ic.setGravity(Gravity.CENTER);
        ic.setBackground(Ui.bg(warn ? Ui.bgSoft(Ui.WARN) : Ui.BRAND_SOFT, 10, this));
        row.addView(ic, new LinearLayout.LayoutParams(dp(34), dp(34)));
        LinearLayout col = Ui.col(this);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.leftMargin = dp(11);
        col.setLayoutParams(clp);
        TextView nt = Ui.tv(this, name, 13, Ui.TEXT, false);
        nt.setSingleLine(true);
        nt.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        col.addView(nt);
        TextView st = Ui.tv(this, sub, 10.5f, warn ? Ui.WARN : Ui.TEXT3, false);
        st.setSingleLine(true);
        st.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        col.addView(st);
        row.addView(col);
        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(click);
        return row;
    }

    private void confirmDownload(final CloudDrive.Entry e) {
        if (CloudDrive.needsAi(e.name)) {
            LlmClient.LlmConfig cfg = Prefs.llm(this);
            if (cfg == null || !cfg.ok()) {
                new AlertDialog.Builder(this)
                        .setTitle("需要先配置 AI API")
                        .setMessage("导入 PDF / Word 必须使用你自己的 AI API 把文件内容转成阅读版。请先到「我的 → 高级与开发者」配置 Base URL、API Key 与模型，再回来下载。\n\n也可以改用 EPUB / TXT 格式，无需 API 即可直接导入。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("去配置", new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int which) {
                                startActivity(new Intent(CloudDriveActivity.this, AdvancedDeveloperActivity.class));
                            }
                        })
                        .show();
                return;
            }
        }
        String msg = "文件：" + e.name + "\n来源：" + e.url + "\n\n"
                + (CloudDrive.needsAi(e.name)
                ? "将先下载原始文件到本机，再提取文本并发送给你配置的 AI 接口整理为阅读版（API 费用由你的账户承担），完成后加入书库。\n\n"
                : "文件将下载到本机后导入" + (CloudDrive.isAudio(e.name) ? "音乐库。" : "书库。") + "\n\n")
                + "请确认你拥有该文件的合法使用权或已获授权；下载与使用产生的版权责任由你自行承担。";
        new AlertDialog.Builder(this)
                .setTitle(CloudDrive.needsAi(e.name) ? "下载并转为阅读版" : "下载并导入")
                .setMessage(msg)
                .setNegativeButton("取消", null)
                .setPositiveButton("同意并下载", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        startDownload(e);
                    }
                })
                .show();
    }

    private void startDownload(final CloudDrive.Entry e) {
        final CloudDrive.Config cfg = CloudDrive.config(this);
        final ProgressDialog pd = new ProgressDialog(this);
        pd.setTitle("正在下载");
        pd.setMessage("准备中…");
        pd.setCancelable(false);
        try {
            pd.show();
            progress = pd;
        } catch (Throwable ignored) {
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final String[] msg = new String[1];
                    File f = CloudDrive.download(CloudDriveActivity.this, cfg, e, new CloudDrive.Progress() {
                        @Override
                        public void onProgress(final String stage, final int percent) {
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    if (progress != null && progress.isShowing()) {
                                        progress.setMessage(stage);
                                    }
                                }
                            });
                        }
                    });
                    String result = CloudDrive.importDownloaded(CloudDriveActivity.this, f, e.name, new CloudDrive.Progress() {
                        @Override
                        public void onProgress(final String stage, final int percent) {
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    if (progress != null && progress.isShowing()) {
                                        progress.setMessage(stage);
                                    }
                                }
                            });
                        }
                    });
                    msg[0] = result;
                    if (CloudDrive.isAudio(e.name)) {
                        MusicService.send(CloudDriveActivity.this, MusicService.ACTION_SYNC);
                    }
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            dismissProgress();
                            status.setText("完成：" + msg[0]);
                            Ui.toast(CloudDriveActivity.this, msg[0]);
                        }
                    });
                } catch (final Throwable t) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            dismissProgress();
                            String m = t.getMessage() == null ? t.toString() : t.getMessage();
                            status.setText("导入失败：" + m);
                            new AlertDialog.Builder(CloudDriveActivity.this)
                                    .setTitle("导入失败")
                                    .setMessage(m + "\n\n原始下载文件（如已下载）保留在本机 cloud_downloads 目录，不会自动加入资产。")
                                    .setPositiveButton("知道了", null)
                                    .show();
                        }
                    });
                }
            }
        }).start();
    }

    private void dismissProgress() {
        if (progress != null) {
            try {
                progress.dismiss();
            } catch (Throwable ignored) {
            }
            progress = null;
        }
    }

    @Override
    protected void onDestroy() {
        dismissProgress();
        super.onDestroy();
    }
}
