package com.nomi.app;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.File;
import java.util.Locale;

/**
 * UI glue for the built-in updater (v0.7.0):
 *  - throttled auto check on launch + manual "检查更新";
 *  - in-app download (GitHub + mirrors, progress bar) and in-app install via FileProvider + system installer;
 *  - guides the user to allow "install unknown apps" when needed, and offers browser download as fallback.
 */
public final class UpdateUi {

    /** v1.2.0+: 每天自动检测一次更新（24 小时节流，按上次成功检测时间计算）。 */
    private static final long AUTO_INTERVAL_MS = 24L * 60L * 60L * 1000L;
    /** 网络失败后的内存级重试间隔：避免离线时每次 onResume 都请求，又不占用「每天一次」的额度。 */
    private static final long AUTO_RETRY_MS = 30L * 60L * 1000L;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static android.app.Dialog current;
    private static UpdateChecker.Info pendingAllowInfo;
    private static UpdateChecker.Info pendingAutoInfo;
    private static boolean downloading = false;
    private static boolean autoChecking = false;
    private static long lastFailedAttempt = 0L;

    private UpdateUi() {
    }

    /**
     * 每天自动检测一次更新：启动与每次回到前台时检查，距上次成功检测满 24 小时才发起请求。
     * 发现新版本时弹出可更新提示与「主要更新内容」；点「稍后」只关闭本次弹窗，下次每日检测仍会再次提示。
     */
    public static void autoCheck(final Activity a) {
        if (a == null || a.isFinishing() || downloading || autoChecking) {
            return;
        }
        long now = System.currentTimeMillis();
        long last = Prefs.updateLastCheck(a);
        if (last > 0 && now - last < AUTO_INTERVAL_MS && now >= last) {
            return;
        }
        if (lastFailedAttempt > 0 && now - lastFailedAttempt < AUTO_RETRY_MS && now >= lastFailedAttempt) {
            return;
        }
        autoChecking = true;
        UpdateChecker.checkAsync(a, new UpdateChecker.Callback() {
            @Override
            public void onResult(UpdateChecker.Info info, String error) {
                autoChecking = false;
                if (info == null) {
                    lastFailedAttempt = System.currentTimeMillis();
                    return;
                }
                lastFailedAttempt = 0L;
                // 仅在拿到有效结果后记录每日检测时间（网络失败不会吃掉当天额度）
                Prefs.setUpdateLastCheck(a, System.currentTimeMillis());
                if (!info.hasUpdate) {
                    return;
                }
                if (a.isFinishing() || a.isDestroyed() || downloading) {
                    pendingAutoInfo = info;
                    return;
                }
                showUpdateSheet(a, info, true);
            }
        });
    }

    /** Called from Activity.onResume: continues an update after the user returns from "allow install" settings. */
    public static void onResume(Activity a) {
        if (a == null) {
            return;
        }
        if (pendingAutoInfo != null && !downloading && !a.isFinishing() && !a.isDestroyed()) {
            UpdateChecker.Info pi = pendingAutoInfo;
            pendingAutoInfo = null;
            if (pi.hasUpdate) {
                showUpdateSheet(a, pi, true);
            }
        }
        if (pendingAllowInfo == null) {
            return;
        }
        UpdateChecker.Info info = pendingAllowInfo;
        pendingAllowInfo = null;
        if (canInstall(a)) {
            startDownload(a, info);
        } else {
            showUpdateSheet(a, info, false);
        }
    }

    /** Manual "检查更新": always reports a result (update, up-to-date, or failure). */
    public static void checkNow(final Activity a) {
        if (a == null || a.isFinishing()) {
            return;
        }
        if (downloading) {
            Ui.toast(a, "正在下载更新，请稍候…");
            return;
        }
        Ui.toast(a, "正在检查更新…");
        UpdateChecker.checkAsync(a, new UpdateChecker.Callback() {
            @Override
            public void onResult(UpdateChecker.Info info, String error) {
                if (a.isFinishing() || a.isDestroyed()) {
                    return;
                }
                if (info == null) {
                    Ui.toast(a, "检查更新失败：" + (error == null ? "未知错误" : error));
                    return;
                }
                if (info.hasUpdate) {
                    showUpdateSheet(a, info, false);
                } else {
                    showLatestSheet(a, info);
                }
            }
        });
    }

    private static boolean canInstall(Context c) {
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                return c.getPackageManager().canRequestPackageInstalls();
            } catch (Throwable ignored) {
                return true;
            }
        }
        return true;
    }

    /**
     * 把 GitHub Release 正文整理成「主要更新内容」要点列表：
     * 去掉 Markdown 标题 / 列表符 / 链接与强调符号，最多保留 6 条，每条不超过 90 字。
     * 页面兜底路线（无 Release 正文）时给出通用更新要点，保证弹窗始终有主要更新内容提示。
     */
    private static String notesText(UpdateChecker.Info info) {
        String n = info == null || info.notes == null ? "" : info.notes.trim();
        if (n.length() > 0) {
            StringBuilder sb = new StringBuilder();
            String[] lines = n.split("\\r?\\n");
            int count = 0;
            for (String raw : lines) {
                String t = raw == null ? "" : raw.trim();
                if (t.length() == 0) {
                    continue;
                }
                if (t.startsWith("```")) {
                    continue;
                }
                // markdown 链接 [文字](url) → 文字；再清理标题 / 列表 / 引用符号与强调标记
                t = t.replaceAll("\\[([^\\]]+)\\]\\([^)]*\\)", "$1");
                t = t.replaceAll("^#{1,6}\\s*", "");
                t = t.replaceAll("^[-*+•]\\s*", "");
                t = t.replaceAll("^>\\s*", "");
                t = t.replace("**", "").replace("__", "").replace("`", "");
                t = t.replaceAll("\\s+", " ").trim();
                if (t.length() == 0) {
                    continue;
                }
                if (t.length() > 90) {
                    t = t.substring(0, 90) + "…";
                }
                sb.append("• ").append(t).append("\n");
                count++;
                if (count >= 6) {
                    break;
                }
            }
            if (sb.length() > 0) {
                return sb.toString().trim();
            }
        }
        return "• 修复已知问题，提升稳定性与流畅度\n• 优化听书、播放与界面体验\n• 建议更新到最新版本";
    }

    private static String mb(long bytes) {
        return String.format(Locale.CHINA, "%.1f MB", bytes / 1048576.0);
    }

    // ------------------------------------------------------------------ sheets

    private static void dismissCurrent() {
        if (current != null) {
            try {
                current.dismiss();
            } catch (Throwable ignored) {
            }
            current = null;
        }
    }

    private static void showUpdateSheet(final Activity a, final UpdateChecker.Info info, final boolean auto) {
        dismissCurrent();
        LinearLayout box = Ui.col(a);
        TextView head = Ui.serif(a, "发现新版本 v" + info.latestVersion, 21, Ui.TEXT, true);
        head.setPadding(0, 0, 0, Ui.dp(a, 4));
        box.addView(head);

        String meta = "当前版本 v" + BuildInfo.VERSION;
        if (info.size > 0) {
            meta += "  ·  安装包 " + mb(info.size);
        }
        meta += "\n来源：GitHub Releases（每天自动检测一次；仅获取公开版本信息，不上传个人数据）";
        TextView mt = Ui.tv(a, meta, 12, Ui.MUTED, false);
        mt.setLineSpacing(Ui.dp(a, 2), 1.25f);
        box.addView(mt, Ui.lpMatchWrap());

        // v1.2.0+: 明确的「主要更新内容」提示
        TextView notesTitle = Ui.tv(a, "主要更新内容", 12.5f, Ui.TEXT, true);
        notesTitle.setPadding(0, Ui.dp(a, 12), 0, Ui.dp(a, 6));
        box.addView(notesTitle, Ui.lpMatchWrap());

        TextView notes = Ui.tv(a, notesText(info), 13, Ui.TEXT_SOFT, false);
        notes.setLineSpacing(Ui.dp(a, 3), 1.45f);
        notes.setBackground(Ui.bgStroke(Ui.SURFACE2, 16, Ui.STROKE, 1, a));
        notes.setPadding(Ui.dp(a, 14), Ui.dp(a, 12), Ui.dp(a, 14), Ui.dp(a, 12));
        box.addView(notes, Ui.lpMatchWrap());

        TextView later = Ui.ghostBtn(a, "稍后");
        later.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // 不再永久跳过该版本：每天自动检测到新版本仍会再次提示（可在设置/关于里手动检查更新）
                dismissCurrent();
            }
        });
        TextView go = Ui.primaryBtn(a, "立即更新");
        go.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissCurrent();
                if (!canInstall(a)) {
                    showAllowSheet(a, info);
                } else {
                    startDownload(a, info);
                }
            }
        });
        LinearLayout.LayoutParams blp = Ui.lpMatchWrap();
        blp.topMargin = Ui.dp(a, 14);
        box.addView(Ui.sheetActions(a, later, go), blp);

        TextView browser = Ui.tv(a, "下载遇到问题？改用浏览器下载", 12, Ui.ACCENT2, false);
        browser.setGravity(Gravity.CENTER);
        browser.setPadding(0, Ui.dp(a, 12), 0, Ui.dp(a, 2));
        browser.setClickable(true);
        browser.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissCurrent();
                openDownload(a, info);
            }
        });
        box.addView(browser, Ui.lpMatchWrap());

        TextView tip = Ui.tv(a, "每天自动检测一次更新；下载在诺眠内完成（GitHub 直连失败会自动尝试镜像），完成后打开系统安装界面确认即可覆盖升级；书架、进度、账号与设置保留。", 11, Ui.FAINT, false);
        tip.setLineSpacing(Ui.dp(a, 2), 1.25f);
        tip.setPadding(0, Ui.dp(a, 8), 0, 0);
        box.addView(tip, Ui.lpMatchWrap());

        current = Ui.bottomSheet(a, "软件更新", box);
    }

    private static void showAllowSheet(final Activity a, final UpdateChecker.Info info) {
        dismissCurrent();
        LinearLayout box = Ui.col(a);
        TextView head = Ui.serif(a, "允许诺眠安装更新", 20, Ui.TEXT, true);
        head.setPadding(0, 0, 0, Ui.dp(a, 6));
        box.addView(head);
        TextView msg = Ui.tv(a, "系统要求先允许「安装未知应用」，才能由诺眠内部下载并拉起安装。\n\n点「去允许」后，在系统页面打开「允许来自此来源的应用」，再返回诺眠即可自动开始下载。", 13, Ui.TEXT_SOFT, false);
        msg.setLineSpacing(Ui.dp(a, 3), 1.35f);
        box.addView(msg, Ui.lpMatchWrap());

        TextView later = Ui.ghostBtn(a, "稍后");
        later.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissCurrent();
            }
        });
        TextView go = Ui.primaryBtn(a, "去允许");
        go.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissCurrent();
                pendingAllowInfo = info;
                try {
                    Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.getPackageName()));
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    a.startActivity(i);
                    Ui.toast(a, "打开「允许来自此来源的应用」后返回诺眠");
                } catch (Throwable t) {
                    pendingAllowInfo = null;
                    Ui.toast(a, "无法打开系统设置：" + t.getMessage());
                    openDownload(a, info);
                }
            }
        });
        LinearLayout.LayoutParams blp = Ui.lpMatchWrap();
        blp.topMargin = Ui.dp(a, 14);
        box.addView(Ui.sheetActions(a, later, go), blp);

        TextView browser = Ui.tv(a, "或者直接用浏览器下载安装", 12, Ui.ACCENT2, false);
        browser.setGravity(Gravity.CENTER);
        browser.setPadding(0, Ui.dp(a, 12), 0, Ui.dp(a, 2));
        browser.setClickable(true);
        browser.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissCurrent();
                pendingAllowInfo = null;
                openDownload(a, info);
            }
        });
        box.addView(browser, Ui.lpMatchWrap());

        current = Ui.bottomSheet(a, "软件更新", box);
    }

    private static void startDownload(final Activity a, final UpdateChecker.Info info) {
        if (downloading) {
            Ui.toast(a, "正在下载更新，请稍候…");
            return;
        }
        dismissCurrent();
        downloading = true;
        final Context app = a.getApplicationContext();
        LinearLayout box = Ui.col(a);
        TextView head = Ui.serif(a, "正在下载 v" + info.latestVersion, 20, Ui.TEXT, true);
        head.setPadding(0, 0, 0, Ui.dp(a, 6));
        box.addView(head);

        final ProgressBar pb = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
        pb.setMax(100);
        pb.setProgress(0);
        pb.setProgressTintList(android.content.res.ColorStateList.valueOf(Ui.ACCENT));
        pb.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(Ui.SURFACE3));
        LinearLayout.LayoutParams plp = Ui.lpMatchWrap();
        plp.topMargin = Ui.dp(a, 8);
        plp.bottomMargin = Ui.dp(a, 8);
        box.addView(pb, plp);

        final TextView status = Ui.tv(a, "正在连接服务器…", 13, Ui.TEXT_SOFT, false);
        status.setLineSpacing(Ui.dp(a, 2), 1.3f);
        box.addView(status, Ui.lpMatchWrap());

        TextView tip = Ui.tv(a, "下载在后台线程进行，请保持诺眠在前台。GitHub 直连较慢时会自动切换公共镜像；下载完成后会校验安装包并打开系统安装界面。", 11, Ui.FAINT, false);
        tip.setLineSpacing(Ui.dp(a, 2), 1.25f);
        tip.setPadding(0, Ui.dp(a, 10), 0, 0);
        box.addView(tip, Ui.lpMatchWrap());

        current = Ui.bottomSheet(a, "软件更新", box);

        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final File f = UpdateDownloader.download(app, info, new UpdateDownloader.Progress() {
                        @Override
                        public void onProgress(final long done, final long total) {
                            MAIN.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (!downloading) {
                                        return;
                                    }
                                    int pct = 0;
                                    if (total > 0) {
                                        pct = (int) Math.max(0, Math.min(100, done * 100 / total));
                                        pb.setProgress(pct);
                                        status.setText("正在下载… " + mb(done) + " / " + mb(total) + "（" + pct + "%）");
                                    } else {
                                        status.setText("正在下载… 已下载 " + mb(done));
                                    }
                                }
                            });
                        }
                    });
                    MAIN.post(new Runnable() {
                        @Override
                        public void run() {
                            downloading = false;
                            if (a.isFinishing() || a.isDestroyed()) {
                                return;
                            }
                            if (!canInstall(a)) {
                                pendingAllowInfo = info;
                                showAllowSheet(a, info);
                                return;
                            }
                            showInstallReady(a, info, f);
                        }
                    });
                } catch (final Throwable t) {
                    MAIN.post(new Runnable() {
                        @Override
                        public void run() {
                            downloading = false;
                            if (a.isFinishing() || a.isDestroyed()) {
                                return;
                            }
                            String msg = t.getMessage() == null ? t.toString() : t.getMessage();
                            showDownloadError(a, info, msg);
                        }
                    });
                }
            }
        }, "nomi-update-download").start();
    }

    private static void showDownloadError(final Activity a, final UpdateChecker.Info info, String msg) {
        dismissCurrent();
        LinearLayout box = Ui.col(a);
        TextView head = Ui.serif(a, "下载失败", 20, Ui.TEXT, true);
        head.setPadding(0, 0, 0, Ui.dp(a, 6));
        box.addView(head);
        TextView tv = Ui.tv(a, "已在诺眠内尝试 GitHub 直连与公共镜像，均未成功：\n" + msg + "\n\n可以点击「重试」，或改用浏览器下载（会打开 GitHub Release 页面）。", 13, Ui.TEXT_SOFT, false);
        tv.setLineSpacing(Ui.dp(a, 3), 1.35f);
        box.addView(tv, Ui.lpMatchWrap());

        TextView close = Ui.ghostBtn(a, "关闭");
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissCurrent();
            }
        });
        TextView browser = Ui.ghostBtn(a, "用浏览器");
        browser.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissCurrent();
                openDownload(a, info);
            }
        });
        TextView retry = Ui.primaryBtn(a, "重试");
        retry.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startDownload(a, info);
            }
        });
        LinearLayout.LayoutParams blp = Ui.lpMatchWrap();
        blp.topMargin = Ui.dp(a, 14);
        box.addView(Ui.sheetActions(a, close, browser, retry), blp);
        current = Ui.bottomSheet(a, "软件更新", box);
    }

    private static void showInstallReady(final Activity a, final UpdateChecker.Info info, final File file) {
        dismissCurrent();
        boolean launched = launchInstaller(a, file);
        LinearLayout box = Ui.col(a);
        TextView head = Ui.serif(a, "下载完成 · v" + info.latestVersion, 20, Ui.TEXT, true);
        head.setPadding(0, 0, 0, Ui.dp(a, 6));
        box.addView(head);
        String size = "";
        try {
            size = "（" + mb(file.length()) + "）";
        } catch (Throwable ignored) {
        }
        TextView tv = Ui.tv(a, (launched ? "已下载安装包" + size + "，并已打开系统安装界面。\n请在系统界面点击「更新 / 安装」完成覆盖升级（同签名，书架、进度、账号与设置保留）。\n\n如果没有看到安装界面，点下面的「打开安装界面」。"
                : "已下载安装包" + size + "，但自动打开系统安装界面失败。请点下面的「打开安装界面」重试。"), 13, Ui.TEXT_SOFT, false);
        tv.setLineSpacing(Ui.dp(a, 3), 1.35f);
        box.addView(tv, Ui.lpMatchWrap());

        TextView later = Ui.ghostBtn(a, "关闭");
        later.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissCurrent();
            }
        });
        TextView install = Ui.primaryBtn(a, "打开安装界面");
        install.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!launchInstaller(a, file)) {
                    openDownload(a, info);
                }
            }
        });
        LinearLayout.LayoutParams blp = Ui.lpMatchWrap();
        blp.topMargin = Ui.dp(a, 14);
        box.addView(Ui.sheetActions(a, later, install), blp);
        current = Ui.bottomSheet(a, "软件更新", box);
    }

    private static boolean launchInstaller(Activity a, File file) {
        try {
            Uri uri = UpdateFileProvider.uriFor(a, file);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, UpdateFileProvider.APK_MIME);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            a.startActivity(i);
            return true;
        } catch (Throwable t) {
            Ui.toast(a, "无法打开系统安装界面：" + (t.getMessage() == null ? t.toString() : t.getMessage()));
            return false;
        }
    }

    private static void showLatestSheet(final Activity a, final UpdateChecker.Info info) {
        dismissCurrent();
        LinearLayout box = Ui.col(a);
        TextView head = Ui.serif(a, "已是最新版本", 20, Ui.TEXT, true);
        head.setGravity(Gravity.CENTER);
        head.setPadding(0, Ui.dp(a, 4), 0, Ui.dp(a, 6));
        box.addView(head, Ui.lpMatchWrap());
        TextView msg = Ui.tv(a, "当前版本 v" + BuildInfo.VERSION + "，GitHub 最新发布为 v" + info.latestVersion + "。", 13, Ui.MUTED, false);
        msg.setGravity(Gravity.CENTER);
        msg.setLineSpacing(Ui.dp(a, 2), 1.3f);
        box.addView(msg, Ui.lpMatchWrap());
        TextView ok = Ui.primaryBtn(a, "好的");
        LinearLayout.LayoutParams lp = Ui.lpMatchWrap();
        lp.topMargin = Ui.dp(a, 14);
        ok.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissCurrent();
            }
        });
        box.addView(ok, lp);
        current = Ui.bottomSheet(a, "检查更新", box);
    }

    private static void openDownload(Activity a, UpdateChecker.Info info) {
        String url = info.apkUrl != null && info.apkUrl.length() > 0 ? info.apkUrl
                : (info.htmlUrl != null && info.htmlUrl.length() > 0 ? info.htmlUrl : UpdateChecker.RELEASES_PAGE);
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            a.startActivity(i);
        } catch (ActivityNotFoundException e) {
            Ui.toast(a, "没有可用的浏览器，请手动访问：" + url);
        } catch (Throwable t) {
            Ui.toast(a, "无法打开下载页面：" + t.getMessage());
        }
    }
}
