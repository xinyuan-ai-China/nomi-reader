package com.nomi.app;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Built-in update check against this project's public GitHub Releases (no 诺眠 server involved).
 * Tries, in order:
 *   1. GitHub REST API  https://api.github.com/repos/xinyuan-ai-China/nomi-reader/releases/latest
 *   2. github.com releases/latest redirect (no API quota; works where the API is blocked/limited)
 *   3. a few public GitHub release mirrors (for networks where github.com itself is slow/unreachable)
 * Only public release metadata is fetched; nothing about the user is uploaded.
 */
public final class UpdateChecker {

    public static final String API_URL = "https://api.github.com/repos/xinyuan-ai-China/nomi-reader/releases/latest";
    public static final String RELEASES_LATEST = "https://github.com/xinyuan-ai-China/nomi-reader/releases/latest";
    public static final String RELEASES_PAGE = "https://github.com/xinyuan-ai-China/nomi-reader/releases/latest";
    /** Public release mirrors tried in order for the releases/latest page and for APK downloads. */
    public static final String[] MIRROR_PREFIXES = {
            "https://ghfast.top/",
            "https://gh-proxy.com/",
            "https://ghproxy.net/"
    };

    private static final Pattern TAG_IN_URL = Pattern.compile("releases/tag/([^/?#\"&\\s]+)");
    private static final Pattern TAG_IN_HTML = Pattern.compile("releases/tag/([A-Za-z0-9._-]+)");
    private static final Pattern APK_IN_HTML = Pattern.compile("releases/download/([A-Za-z0-9._-]+)/nomi\\.apk");

    public static class Info {
        public boolean hasUpdate = false;
        public String latestVersion = "";
        public String tag = "";
        public String notes = "";
        public String apkUrl = "";
        public String htmlUrl = "";
        public long size = 0L;
        /** Which route produced the result: "api" | "github" | "mirror". */
        public String source = "";
    }

    public interface Callback {
        /** Called on the main thread. Either info != null, or error != null. */
        void onResult(Info info, String error);
    }

    private UpdateChecker() {
    }

    /** Compare dotted numeric versions ("0.10.0" > "0.9.1"); non-numeric suffixes are ignored. */
    public static int compareVersion(String a, String b) {
        int[] x = parse(a);
        int[] y = parse(b);
        int n = Math.max(x.length, y.length);
        for (int i = 0; i < n; i++) {
            int vx = i < x.length ? x[i] : 0;
            int vy = i < y.length ? y[i] : 0;
            if (vx != vy) {
                return vx < vy ? -1 : 1;
            }
        }
        return 0;
    }

    private static int[] parse(String v) {
        if (v == null) {
            return new int[]{0};
        }
        String s = v.trim();
        if (s.startsWith("v") || s.startsWith("V")) {
            s = s.substring(1);
        }
        StringBuilder cur = new StringBuilder();
        java.util.List<Integer> nums = new java.util.ArrayList<>();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch >= '0' && ch <= '9') {
                cur.append(ch);
            } else if (cur.length() > 0) {
                try {
                    nums.add(Integer.parseInt(cur.toString()));
                } catch (Throwable ignored) {
                    nums.add(0);
                }
                cur.setLength(0);
                if (ch == '-') {
                    break;
                }
            }
        }
        if (cur.length() > 0) {
            try {
                nums.add(Integer.parseInt(cur.toString()));
            } catch (Throwable ignored) {
                nums.add(0);
            }
        }
        if (nums.isEmpty()) {
            return new int[]{0};
        }
        int[] out = new int[nums.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = nums.get(i);
        }
        return out;
    }

    private static String stripV(String v) {
        if (v == null) {
            return "";
        }
        String s = v.trim();
        if (s.startsWith("v") || s.startsWith("V")) {
            s = s.substring(1);
        }
        return s;
    }

    private static byte[] readAll(InputStream in, int max) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        int total = 0;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > max) {
                break;
            }
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    private static String friendly(String m) {
        if (m == null) {
            return "未知错误";
        }
        if (m.contains("Unable to resolve host") || m.contains("Failed to connect") || m.contains("timeout")
                || m.contains("Timeout") || m.contains("timed out") || m.contains("ENETUNREACH")) {
            return "网络不可用或连接超时";
        }
        return m;
    }

    // ------------------------------------------------------------------ route 1: GitHub API (JSON, with release notes + size)

    private static Info checkApi() throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(API_URL).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(12000);
            conn.setRequestMethod("GET");
            conn.setUseCaches(false);
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("User-Agent", "NomiReader/" + BuildInfo.VERSION);
            conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            int code = conn.getResponseCode();
            if (code == 404) {
                throw new IOException("仓库还没有发布版本");
            }
            if (code == 403 || code == 429) {
                throw new IOException("GitHub API 请求过于频繁");
            }
            if (code != 200) {
                throw new IOException("GitHub API 返回 HTTP " + code);
            }
            InputStream in = conn.getInputStream();
            String body;
            try {
                body = new String(readAll(in, 512 * 1024), "UTF-8");
            } finally {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
            JSONObject o = new JSONObject(body);
            Info info = new Info();
            info.source = "api";
            info.tag = o.optString("tag_name", "").trim();
            String name = o.optString("name", "").trim();
            String latest = info.tag.length() > 0 ? info.tag : name;
            info.latestVersion = stripV(latest);
            info.notes = o.optString("body", "");
            info.htmlUrl = o.optString("html_url", RELEASES_PAGE);
            JSONArray assets = o.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.optJSONObject(i);
                    if (a == null) {
                        continue;
                    }
                    String an = a.optString("name", "");
                    String url = a.optString("browser_download_url", "");
                    if ("nomi.apk".equalsIgnoreCase(an)) {
                        info.apkUrl = url;
                        info.size = a.optLong("size", 0L);
                        break;
                    }
                    if (info.apkUrl.length() == 0 && an.toLowerCase(Locale.ROOT).endsWith(".apk")) {
                        info.apkUrl = url;
                        info.size = a.optLong("size", 0L);
                    }
                }
            }
            fillApkDefaults(info);
            info.hasUpdate = info.latestVersion.length() > 0 && compareVersion(info.latestVersion, BuildInfo.VERSION) > 0;
            return info;
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void fillApkDefaults(Info info) {
        if (info.tag == null || info.tag.length() == 0) {
            info.tag = "v" + info.latestVersion;
        }
        if (info.apkUrl == null || info.apkUrl.length() == 0) {
            info.apkUrl = "https://github.com/xinyuan-ai-China/nomi-reader/releases/download/" + info.tag + "/nomi.apk";
        }
        if (info.htmlUrl == null || info.htmlUrl.length() == 0) {
            info.htmlUrl = "https://github.com/xinyuan-ai-China/nomi-reader/releases/tag/" + info.tag;
        }
    }

    // ------------------------------------------------------------------ route 2/3: releases/latest redirect (direct or via mirror)

    private static Info checkViaPage(String prefix, String source) throws Exception {
        HttpURLConnection conn = null;
        try {
            String target = prefix + RELEASES_LATEST;
            conn = (HttpURLConnection) new URL(target).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(12000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) NomiReader/" + BuildInfo.VERSION);
            conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*");
            int code = conn.getResponseCode();
            if (code != 200) {
                throw new IOException("HTTP " + code);
            }
            String finalUrl = conn.getURL() == null ? "" : conn.getURL().toString();
            String tagRaw = null;
            Matcher m = TAG_IN_URL.matcher(finalUrl);
            if (m.find()) {
                tagRaw = m.group(1);
            }
            if (tagRaw == null || !looksLikeVersion(stripV(tagRaw))) {
                // read a limited amount of the page and look for the latest tag / apk link
                InputStream in = conn.getInputStream();
                String html;
                try {
                    html = new String(readAll(in, 300 * 1024), "UTF-8");
                } finally {
                    try {
                        in.close();
                    } catch (IOException ignored) {
                    }
                }
                Matcher m2 = APK_IN_HTML.matcher(html);
                if (m2.find()) {
                    tagRaw = m2.group(1);
                }
                if (tagRaw == null || !looksLikeVersion(stripV(tagRaw))) {
                    Matcher m3 = TAG_IN_HTML.matcher(html);
                    String best = null;
                    while (m3.find()) {
                        String t = m3.group(1);
                        if (looksLikeVersion(stripV(t)) && (best == null || compareVersion(stripV(t), stripV(best)) > 0)) {
                            best = t;
                        }
                    }
                    tagRaw = best;
                }
            }
            if (tagRaw == null || !looksLikeVersion(stripV(tagRaw))) {
                throw new IOException("未能在页面中识别版本号");
            }
            Info info = new Info();
            info.source = source;
            info.tag = tagRaw.startsWith("v") || tagRaw.startsWith("V") ? tagRaw : "v" + tagRaw;
            info.latestVersion = stripV(tagRaw);
            info.notes = "";
            info.size = 0L;
            fillApkDefaults(info);
            info.hasUpdate = compareVersion(info.latestVersion, BuildInfo.VERSION) > 0;
            return info;
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static boolean looksLikeVersion(String v) {
        if (v == null || v.length() == 0 || v.length() > 20) {
            return false;
        }
        return Character.isDigit(v.charAt(0));
    }

    /** Blocking network call: run off the main thread (see {@link #checkAsync}). */
    public static Info check(Context c) throws Exception {
        String apiErr = "";
        try {
            return checkApi();
        } catch (Throwable t) {
            apiErr = friendly(t.getMessage() == null ? t.toString() : t.getMessage());
        }
        // Fallback 1: github.com releases/latest (no API involved)
        try {
            return checkViaPage("", "github");
        } catch (Throwable ignored) {
        }
        // Fallback 2: public mirrors
        for (String m : MIRROR_PREFIXES) {
            try {
                return checkViaPage(m, "mirror");
            } catch (Throwable ignored) {
            }
        }
        throw new IOException("无法连接 GitHub：" + apiErr);
    }

    public static void checkAsync(Context c, final Callback cb) {
        final Context app = c.getApplicationContext();
        final Handler main = new Handler(Looper.getMainLooper());
        new Thread(new Runnable() {
            @Override
            public void run() {
                Info info = null;
                String err = null;
                try {
                    info = check(app);
                } catch (Throwable t) {
                    err = friendly(t.getMessage() == null ? t.toString() : t.getMessage());
                }
                final Info finfo = info;
                final String ferr = err;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (cb != null) {
                            cb.onResult(finfo, ferr);
                        }
                    }
                });
            }
        }, "nomi-update-check").start();
    }
}
