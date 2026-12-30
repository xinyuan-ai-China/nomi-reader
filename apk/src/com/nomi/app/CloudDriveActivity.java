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
 * v5 屏 35「云盘 · NAS 导入」（PRO）：
 * 支持 WebDAV / NAS、HTTP 文件目录 / JSON 索引；凭据仅保存在本机。
 * 浏览目录后把文件下载到本应用并导入：EPUB / TXT 入书库，音频入音乐库；
 * PDF / DOCX 使用用户自配的 AI API 提取文本并整理为阅读版后入书库（原始文件保留在本机）。
 */
public final class CloudDriveActivity extends Activity {

    private EditText eUrl, eUser, ePass, eToken;
    private TextView typeWebDav, typeHttp, status, aiTag;
    private LinearLayout tokenWrap, listBox;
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

        // ---- 顶栏：返回圆钮 + 「云盘 · NAS 导入」 + PRO 金色标签
        LinearLayout top = Ui.row(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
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
        TextView title = Ui.tv(this, "云盘 · NAS 导入", 15.5f, Ui.TEXT, true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = dp(10);
        top.addView(title, tlp);
        TextView pro = Ui.tv(this, "PRO", 9.5f, Ui.GOLD, true);
        pro.setLetterSpacing(0.08f);
        pro.setPadding(dp(8), dp(3), dp(8), dp(3));
        pro.setBackground(Ui.bg(Ui.GOLD_SOFT, 8, this));
        top.addView(pro);
        root.addView(top, Ui.lpMatchWrap());

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout page = Ui.col(this);
        page.setPadding(dp(20), dp(4), dp(20), dp(24));

        // ---- 数据源类型分段：WebDAV / NAS  ｜  HTTP 目录 / JSON
        LinearLayout seg = Ui.row(this);
        seg.setBackground(Ui.bg(Ui.FILL, 999, this));
        seg.setPadding(dp(3), dp(3), dp(3), dp(3));
        typeWebDav = new TextView(this);
        typeWebDav.setText("WebDAV / NAS");
        typeHttp = new TextView(this);
        typeHttp.setText("HTTP 目录 / JSON");
        TextView[] tabs = {typeWebDav, typeHttp};
        for (int i = 0; i < tabs.length; i++) {
            TextView t = tabs[i];
            t.setTextSize(12.5f);
            t.setGravity(Gravity.CENTER);
            t.setClickable(true);
            t.setFocusable(true);
            t.setContentDescription(t.getText().toString());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(34), 1f);
            seg.addView(t, lp);
        }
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
        LinearLayout.LayoutParams seglp = Ui.lpMatchWrap();
        seglp.bottomMargin = dp(10);
        page.addView(seg, seglp);

        // ---- 连接配置卡（凭据仅存本机）
        LinearLayout card = Ui.cardBox(this, 16, 13, 12);
        LinearLayout.LayoutParams clp = Ui.lpMatchWrap();
        clp.bottomMargin = dp(10);
        card.setLayoutParams(clp);

        LinearLayout cfgHead = Ui.row(this);
        cfgHead.setGravity(Gravity.CENTER_VERTICAL);
        cfgHead.addView(Ui.icon(this, "cloud-nas", Ui.BRAND, 15));
        TextView cfgTitle = Ui.tv(this, "连接配置（仅存本机）", 12.5f, Ui.TEXT, true);
        LinearLayout.LayoutParams ctlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ctlp.leftMargin = dp(6);
        cfgHead.addView(cfgTitle, ctlp);
        aiTag = Ui.tv(this, "AI 转阅读就绪", 9.5f, Ui.OK, true);
        aiTag.setPadding(dp(7), dp(2), dp(7), dp(2));
        aiTag.setBackground(Ui.bg(Ui.OK_SOFT, 999, this));
        cfgHead.addView(aiTag);
        card.addView(cfgHead, Ui.lpMatchWrap());

        card.addView(fieldLabel("目录地址"));
        eUrl = input("https://nas.example.com/dav/books/", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        eUrl.setTypeface(Ui.MONO);
        eUrl.setTextSize(11f);
        card.addView(eUrl, Ui.lpMatchWrap());

        // 用户名 + 密码 两列并排
        LinearLayout credRow = Ui.row(this);
        credRow.setGravity(Gravity.TOP);
        LinearLayout colUser = Ui.col(this);
        colUser.addView(fieldLabel("用户名"));
        eUser = input("NAS 账号", InputType.TYPE_CLASS_TEXT);
        colUser.addView(eUser, Ui.lpMatchWrap());
        LinearLayout colPass = Ui.col(this);
        LinearLayout.LayoutParams pclp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        pclp.leftMargin = dp(8);
        colPass.setLayoutParams(pclp);
        colPass.addView(fieldLabel("密码 / Token"));
        ePass = input("••••••••", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        colPass.addView(ePass, Ui.lpMatchWrap());
        credRow.addView(colUser, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        credRow.addView(colPass);
        card.addView(credRow, Ui.lpMatchWrap());

        // HTTP 目录可选访问令牌（仅 HTTP 模式显示，避免占满卡片）
        tokenWrap = Ui.col(this);
        tokenWrap.addView(fieldLabel("访问令牌 Token（可选）"));
        eToken = input("Bearer xxxxx", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        tokenWrap.addView(eToken, Ui.lpMatchWrap());
        card.addView(tokenWrap, Ui.lpMatchWrap());

        TextView browse = Ui.primaryBtn(this, "保存并浏览目录", 42);
        LinearLayout.LayoutParams blp = Ui.lpMatchWrap();
        blp.topMargin = dp(10);
        browse.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveAndList();
            }
        });
        card.addView(browse, blp);
        page.addView(card);

        // ---- 目录源条：路径 / 数量 统计 + 右侧操作提示
        LinearLayout srcbar = Ui.row(this);
        srcbar.setGravity(Gravity.CENTER_VERTICAL);
        srcbar.setPadding(dp(2), dp(2), dp(2), dp(6));
        status = Ui.tv(this, "", 11.5f, Ui.TEXT2, false);
        status.setLineSpacing(dp(2), 1.35f);
        srcbar.addView(status, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView hint = Ui.tv(this, "点击下载导入", 10.5f, Ui.TEXT3, false);
        LinearLayout.LayoutParams hlp = Ui.lpWrap();
        hlp.leftMargin = dp(8);
        srcbar.addView(hint, hlp);
        page.addView(srcbar, Ui.lpMatchWrap());

        listBox = Ui.col(this);
        page.addView(listBox, Ui.lpMatchWrap());

        TextView legal = Ui.tv(this, "合规提示：请仅下载你拥有权利或已获合法授权的内容。文件由你指定的第三方服务器提供，本应用不托管、不审核其内容；因下载、转换或使用产生的版权等责任由你自行承担。PDF / DOCX 转换会把提取的文本发送给你自己配置的 AI 接口，请勿处理你无权上传的保密内容。", 10.5f, Ui.TEXT3, false);
        legal.setLineSpacing(dp(2), 1.45f);
        legal.setPadding(0, dp(16), 0, 0);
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
        e.setPadding(dp(11), dp(9), dp(11), dp(9));
        e.setBackground(Ui.bg(Ui.FILL, 11, this));
        return e;
    }

    private void refreshTypeChips() {
        if (typeWebDav == null || typeHttp == null) {
            return;
        }
        styleChip(typeWebDav, "webdav".equals(type));
        styleChip(typeHttp, "http".equals(type));
        if (tokenWrap != null) {
            tokenWrap.setVisibility("http".equals(type) ? View.VISIBLE : View.GONE);
        }
    }

    private void styleChip(TextView chip, boolean on) {
        chip.setBackground(Ui.bg(on ? Ui.BRAND_SOFT : 0x00000000, 999, this));
        chip.setTextColor(on ? Ui.BRAND : Ui.TEXT2);
        chip.setTypeface(on ? Ui.SANS_BOLD : Ui.SANS_MEDIUM);
        chip.setSelected(on);
    }

    private void refreshLlmHint() {
        if (aiTag == null) {
            return;
        }
        LlmClient.LlmConfig cfg = Prefs.llm(this);
        boolean ok = cfg != null && cfg.ok();
        if (ok) {
            aiTag.setText("AI 转阅读就绪");
            aiTag.setTextColor(Ui.OK);
            aiTag.setBackground(Ui.bg(Ui.OK_SOFT, 999, this));
        } else {
            aiTag.setText("AI 未配置");
            aiTag.setTextColor(Ui.WARN);
            aiTag.setBackground(Ui.bg(Ui.WARN_SOFT, 999, this));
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
        // 源条：当前路径 · 共 N 项（M 个可用）
        String path = "/";
        try {
            path = new java.net.URL(currentUrl).getPath();
            if (path == null || path.length() == 0) {
                path = "/";
            }
        } catch (Throwable ignored) {
        }
        if (path.length() > 28) {
            path = "…" + path.substring(path.length() - 27);
        }
        status.setText(path + " · 共 " + entries.size() + " 项（" + fileCount + " 个可用）");

        if (canUp) {
            listBox.addView(entryRow("folder", "返回上级目录", "目录 · 点击返回", false, null, false, new View.OnClickListener() {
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
            empty.setLineSpacing(dp(2), 1.45f);
            empty.setPadding(dp(12), dp(26), dp(12), dp(26));
            empty.setBackground(Ui.bg(Ui.CARD, 12, this));
            listBox.addView(empty, Ui.lpMatchWrap());
            return;
        }
        for (final CloudDrive.Entry e : entries) {
            if (e.dir) {
                listBox.addView(entryRow("folder", e.name, "目录 · 点击进入", false, null, false, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        currentUrl = e.url;
                        loadList(CloudDrive.config(CloudDriveActivity.this), currentUrl);
                    }
                }));
            } else {
                final boolean needsAi = CloudDrive.needsAi(e.name);
                final boolean audio = CloudDrive.isAudio(e.name);
                String iconName = needsAi ? "pdf" : (audio ? "music" : "assets");
                String size = e.size > 0 ? humanSize(e.size) + " · " : "";
                String sub;
                if (needsAi) {
                    sub = size + "需自配 AI API 转阅读版";
                } else if (audio) {
                    sub = size + "音频 · 下载并导入";
                } else {
                    sub = size + "书籍 · 下载并导入";
                }
                String action = needsAi ? "转阅读版" : "导入";
                listBox.addView(entryRow(iconName, e.name, sub, needsAi, action, needsAi, new View.OnClickListener() {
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

    /**
     * v5 目录行：左侧双色图标盒按类型区分（folder / assets / pdf / music）+ 文件名 / 元信息 + 右侧「导入 / 转阅读版」胶囊或 chev。
     */
    private View entryRow(String iconName, String name, String sub, boolean warn, String action, boolean ghost, View.OnClickListener click) {
        boolean music = "music".equals(iconName);
        int fg = warn ? Ui.WARN : (music ? Ui.GOLD : Ui.BRAND);
        int boxBg = warn ? Ui.WARN_SOFT : (music ? Ui.GOLD_SOFT : Ui.BRAND_SOFT);

        LinearLayout row = Ui.row(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(Ui.bg(Ui.CARD, 12, this));
        row.setElevation(dp(1));
        row.setPadding(dp(10), dp(10), dp(10), dp(10));
        LinearLayout.LayoutParams lp = Ui.lpMatchWrap();
        lp.bottomMargin = dp(7);
        row.setLayoutParams(lp);

        FrameLayout icBox = new FrameLayout(this);
        icBox.setBackground(Ui.bg(boxBg, 10, this));
        FrameLayout.LayoutParams iclp = new FrameLayout.LayoutParams(dp(16), dp(16));
        iclp.gravity = Gravity.CENTER;
        icBox.addView(Ui.icon(this, iconName, fg, 16), iclp);
        row.addView(icBox, new LinearLayout.LayoutParams(dp(36), dp(36)));

        LinearLayout col = Ui.col(this);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.leftMargin = dp(10);
        col.setLayoutParams(clp);
        TextView nt = Ui.tv(this, name, 13, Ui.TEXT, true);
        nt.setSingleLine(true);
        nt.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        col.addView(nt);
        TextView st = Ui.tv(this, sub, 10.5f, warn ? Ui.WARN : Ui.TEXT3, false);
        st.setSingleLine(true);
        st.setEllipsize(TextUtils.TruncateAt.END);
        st.setPadding(0, dp(2), 0, 0);
        col.addView(st);
        row.addView(col);

        if (action != null && action.length() > 0) {
            TextView btn = Ui.tv(this, action, 11, ghost ? Ui.TEXT2 : Ui.BRAND, true);
            btn.setGravity(Gravity.CENTER);
            btn.setPadding(dp(10), dp(5), dp(10), dp(5));
            if (ghost) {
                btn.setBackground(Ui.bgStroke(0x00000000, 999, Ui.LINE, 0.7f, this));
            } else {
                btn.setBackground(Ui.bg(Ui.BRAND_SOFT, 999, this));
            }
            LinearLayout.LayoutParams blp = Ui.lpWrap();
            blp.leftMargin = dp(8);
            row.addView(btn, blp);
        } else {
            LinearLayout.LayoutParams cl = Ui.lpWrap();
            cl.leftMargin = dp(6);
            row.addView(Ui.icon(this, "chev", Ui.TEXT3, 15), cl);
        }
        row.setClickable(true);
        row.setFocusable(true);
        row.setContentDescription(name + (action == null ? "" : "，" + action));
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
