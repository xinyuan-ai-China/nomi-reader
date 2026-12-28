package com.nomi.app;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * In-app APK downloader for the built-in updater (v0.7.0). Tries the GitHub release asset first and then
 * the public mirrors (same order as UpdateChecker). Blocking: call from a background thread.
 */
public final class UpdateDownloader {

    public interface Progress {
        /** Called on the downloading thread; total is -1 when unknown. */
        void onProgress(long done, long total);
    }

    private UpdateDownloader() {
    }

    public static File updatesDir(Context c) {
        Context app = c.getApplicationContext();
        File d = null;
        try {
            File ext = app.getExternalFilesDir(null);
            if (ext != null) {
                d = new File(ext, "updates");
            }
        } catch (Throwable ignored) {
        }
        if (d == null) {
            d = new File(app.getFilesDir(), "updates");
        }
        if (!d.exists()) {
            d.mkdirs();
        }
        return d;
    }

    private static String safeName(String v) {
        if (v == null || v.length() == 0) {
            return "latest";
        }
        return v.replaceAll("[^0-9A-Za-z._-]", "_");
    }

    public static List<String> candidateUrls(UpdateChecker.Info info) {
        List<String> out = new ArrayList<>();
        String apk = info.apkUrl == null ? "" : info.apkUrl.trim();
        if (apk.length() == 0) {
            String tag = info.tag == null || info.tag.length() == 0 ? "v" + info.latestVersion : info.tag;
            apk = "https://github.com/xinyuan-ai-China/nomi-reader/releases/download/" + tag + "/nomi.apk";
        }
        out.add(apk);
        if (apk.startsWith("https://github.com/")) {
            for (String m : UpdateChecker.MIRROR_PREFIXES) {
                out.add(m + apk);
            }
        }
        return out;
    }

    public static File download(Context c, UpdateChecker.Info info, Progress p) throws IOException {
        final Context app = c.getApplicationContext();
        File dir = updatesDir(app);
        File out = new File(dir, "nomi-" + safeName(info.latestVersion) + ".apk");
        File tmp = new File(dir, out.getName() + ".part");
        String lastErr = "";
        for (String url : candidateUrls(info)) {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(url).openConnection();
                conn.setConnectTimeout(12000);
                conn.setReadTimeout(30000);
                conn.setInstanceFollowRedirects(true);
                conn.setRequestProperty("User-Agent", "NomiReader/" + BuildInfo.VERSION);
                conn.setRequestProperty("Accept", "*/*");
                int code = conn.getResponseCode();
                if (code != 200) {
                    throw new IOException("HTTP " + code);
                }
                long total = -1L;
                try {
                    total = conn.getContentLengthLong();
                } catch (Throwable ignored) {
                }
                InputStream in = conn.getInputStream();
                FileOutputStream fos = new FileOutputStream(tmp);
                long done = 0L;
                long lastReport = 0L;
                byte[] buf = new byte[32768];
                try {
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        fos.write(buf, 0, n);
                        done += n;
                        if (p != null && done - lastReport >= 65536) {
                            lastReport = done;
                            p.onProgress(done, total);
                        }
                    }
                } finally {
                    try {
                        fos.close();
                    } catch (IOException ignored) {
                    }
                    try {
                        in.close();
                    } catch (IOException ignored) {
                    }
                }
                if (done < 1024L * 1024L) {
                    throw new IOException("安装包不完整（仅 " + done + " 字节）");
                }
                // 1) zip magic
                FileInputStream fis = new FileInputStream(tmp);
                byte[] head = new byte[2];
                int r;
                try {
                    r = fis.read(head);
                } finally {
                    try {
                        fis.close();
                    } catch (IOException ignored) {
                    }
                }
                if (r < 2 || head[0] != 'P' || head[1] != 'K') {
                    throw new IOException("下载内容不是有效的 APK");
                }
                // 2) package name sanity (when the platform can parse the archive)
                try {
                    PackageManager pm = app.getPackageManager();
                    PackageInfo pi = pm.getPackageArchiveInfo(tmp.getAbsolutePath(), 0);
                    if (pi != null && pi.packageName != null && !pi.packageName.equals(app.getPackageName())) {
                        throw new IOException("安装包包名不匹配（" + pi.packageName + "）");
                    }
                } catch (IOException e) {
                    throw e;
                } catch (Throwable ignored) {
                }
                if (out.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    out.delete();
                }
                if (!tmp.renameTo(out)) {
                    FileInputStream in2 = new FileInputStream(tmp);
                    FileOutputStream out2 = new FileOutputStream(out);
                    try {
                        int n;
                        byte[] b2 = new byte[32768];
                        while ((n = in2.read(b2)) > 0) {
                            out2.write(b2, 0, n);
                        }
                    } finally {
                        try {
                            in2.close();
                        } catch (IOException ignored) {
                        }
                        try {
                            out2.close();
                        } catch (IOException ignored) {
                        }
                    }
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                }
                if (p != null) {
                    p.onProgress(done, total > 0 ? total : done);
                }
                return out;
            } catch (Throwable t) {
                String m = t.getMessage() == null ? t.toString() : t.getMessage();
                lastErr = m;
                try {
                    if (tmp.exists()) {
                        //noinspection ResultOfMethodCallIgnored
                        tmp.delete();
                    }
                } catch (Throwable ignored) {
                }
            } finally {
                if (conn != null) {
                    try {
                        conn.disconnect();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        throw new IOException(lastErr.length() > 0 ? lastErr : "下载失败");
    }
}
