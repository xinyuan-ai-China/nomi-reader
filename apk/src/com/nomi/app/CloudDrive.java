package com.nomi.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * v1.1.0 云盘 / NAS 导入（PRO）：直接从 WebDAV 或 HTTP 目录 / JSON 索引下载文件到本应用。
 * <ul>
 *   <li>EPUB / TXT 直接导入书库，音频（MP3 / M4A / FLAC / WAV / OGG / AAC）导入本地音乐库；</li>
 *   <li>PDF / DOCX 必须先配置用户自己的 OpenAI 兼容 AI 接口：下载后在本地提取文本，再经该 API
 *       整理成章节清晰的阅读版写入书库；原始文件保留在 filesDir/cloud_downloads；</li>
 *   <li>不采用云端阅读，所有转换结果与文件均保存在本机；账号与密码只保存在本机 SharedPreferences。</li>
 * </ul>
 */
public final class CloudDrive {

    private static final String PREFS = "nomi_cloud";
    private static final String DOWNLOAD_DIR = "cloud_downloads";

    private CloudDrive() {
    }

    public static class Config {
        public String type = "webdav"; // webdav | http
        public String url = "";
        public String username = "";
        public String password = "";
        public String token = "";
    }

    public static class Entry {
        public String name = "";
        public String url = "";
        public long size = -1;
        public boolean dir = false;
    }

    public interface Progress {
        void onProgress(String stage, int percent);
    }

    public static Config config(Context c) {
        SharedPreferences sp = c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Config cfg = new Config();
        cfg.type = sp.getString("type", "webdav");
        cfg.url = sp.getString("url", "");
        cfg.username = sp.getString("username", "");
        cfg.password = sp.getString("password", "");
        cfg.token = sp.getString("token", "");
        return cfg;
    }

    public static void saveConfig(Context c, Config cfg) {
        if (c == null || cfg == null) {
            return;
        }
        c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("type", cfg.type == null || cfg.type.length() == 0 ? "webdav" : cfg.type)
                .putString("url", cfg.url == null ? "" : cfg.url.trim())
                .putString("username", cfg.username == null ? "" : cfg.username.trim())
                .putString("password", cfg.password == null ? "" : cfg.password)
                .putString("token", cfg.token == null ? "" : cfg.token.trim())
                .apply();
    }

    public static String extOf(String name) {
        if (name == null) {
            return "";
        }
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    public static boolean isDirectBook(String name) {
        String e = extOf(name);
        return "epub".equals(e) || "txt".equals(e);
    }

    public static boolean isAudio(String name) {
        String e = extOf(name);
        return "mp3".equals(e) || "m4a".equals(e) || "flac".equals(e) || "wav".equals(e)
                || "ogg".equals(e) || "aac".equals(e) || "opus".equals(e);
    }

    public static boolean needsAi(String name) {
        String e = extOf(name);
        return "pdf".equals(e) || "docx".equals(e);
    }

    public static boolean isSupported(String name) {
        return isDirectBook(name) || isAudio(name) || needsAi(name);
    }

    public static String supportedHint() {
        return "支持格式：EPUB / TXT / MP3 / M4A / FLAC / WAV / OGG / AAC；PDF / DOCX 需先配置 AI API（整理为阅读版）。不支持的格式（如旧版 .doc、图片、视频）会被忽略。";
    }

    // ------------------------------------------------------------------ network

    private static HttpURLConnection open(Config cfg, String targetUrl, String method) throws IOException {
        URL u = new URL(targetUrl);
        HttpURLConnection conn = (HttpURLConnection) u.openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(60000);
        conn.setRequestMethod(method);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "NomiReader/" + BuildInfo.VERSION);
        String token = cfg.token == null ? "" : cfg.token.trim();
        if (token.length() > 0) {
            conn.setRequestProperty("Authorization", token.contains(" ") ? token : "Bearer " + token);
        } else if (cfg.username != null && cfg.username.length() > 0) {
            String raw = cfg.username + ":" + (cfg.password == null ? "" : cfg.password);
            conn.setRequestProperty("Authorization", "Basic " + Base64.encodeToString(raw.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP));
        }
        return conn;
    }

    private static String readString(InputStream in, int max) throws IOException {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
                if (bos.size() > max) {
                    break;
                }
            }
            return bos.toString("UTF-8");
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static String xmlUnescape(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
                .replace("&apos;", "'").replace("&#39;", "'").replace("&amp;", "&");
    }

    private static String stripTags(String s) {
        return xmlUnescape(s == null ? "" : s.replaceAll("(?s)<[^>]+>", "")).replaceAll("\\s+", " ").trim();
    }

    private static String decodeHref(String href) {
        try {
            return URLDecoder.decode(href, "UTF-8");
        } catch (Throwable t) {
            return href;
        }
    }

    private static String baseForResolve(String base) {
        String b = base == null ? "" : base.trim();
        int q = b.indexOf('?');
        if (q >= 0) {
            b = b.substring(0, q);
        }
        int hash = b.indexOf('#');
        if (hash >= 0) {
            b = b.substring(0, hash);
        }
        if (!b.endsWith("/")) {
            b = b + "/";
        }
        return b;
    }

    private static String resolve(String base, String href) {
        try {
            String h = href.trim();
            if (h.startsWith("/")) {
                URL b = new URL(base);
                return new URL(b.getProtocol(), b.getHost(), b.getPort(), h).toString();
            }
            return new URL(new URL(baseForResolve(base)), h).toString();
        } catch (Throwable t) {
            return href;
        }
    }

    private static String nameFromUrl(String url) {
        try {
            String p = new URL(url).getPath();
            while (p.endsWith("/") && p.length() > 1) {
                p = p.substring(0, p.length() - 1);
            }
            int slash = p.lastIndexOf('/');
            String n = slash >= 0 ? p.substring(slash + 1) : p;
            n = decodeHref(n);
            return n.length() == 0 ? "未命名" : n;
        } catch (Throwable t) {
            return "未命名";
        }
    }

    /** List a WebDAV directory, HTTP directory index, JSON index, or a single direct file URL. */
    public static List<Entry> list(Context c, Config cfg) throws Exception {
        List<Entry> out = new ArrayList<>();
        if (cfg == null || cfg.url == null || !cfg.url.trim().startsWith("http")) {
            throw new IOException("请填写以 http:// 或 https:// 开头的地址（WebDAV 目录或 HTTP 文件目录）");
        }
        String url = cfg.url.trim();
        if ("webdav".equalsIgnoreCase(cfg.type)) {
            listWebDav(cfg, url, out);
        } else {
            listHttp(cfg, url, out);
        }
        // Dedupe by URL.
        Set<String> seen = new LinkedHashSet<>();
        List<Entry> uniq = new ArrayList<>();
        for (Entry e : out) {
            if (e.url != null && e.url.length() > 0 && seen.add(e.url)) {
                uniq.add(e);
            }
        }
        return uniq;
    }

    private static void listWebDav(Config cfg, String url, List<Entry> out) throws Exception {
        HttpURLConnection conn = open(cfg, url, "PROPFIND");
        conn.setRequestProperty("Depth", "1");
        conn.setRequestProperty("Content-Type", "application/xml; charset=utf-8");
        String body = "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                + "<d:propfind xmlns:d=\"DAV:\"><d:prop><d:displayname/><d:getcontentlength/>"
                + "<d:resourcetype/><d:getlastmodified/></d:prop></d:propfind>";
        conn.setDoOutput(true);
        OutputStream os = conn.getOutputStream();
        try {
            os.write(body.getBytes(StandardCharsets.UTF_8));
        } finally {
            os.close();
        }
        int code = conn.getResponseCode();
        if (code == 401 || code == 403) {
            throw new IOException("WebDAV 认证失败（HTTP " + code + "），请检查用户名与密码 / Token");
        }
        if (code == 404) {
            throw new IOException("WebDAV 路径不存在（HTTP 404），请检查目录地址");
        }
        if (code < 200 || code >= 300) {
            throw new IOException("WebDAV 返回 HTTP " + code + "（需要服务器支持 PROPFIND）");
        }
        String xml = readString(conn.getInputStream(), 4 * 1024 * 1024);
        Pattern resp = Pattern.compile("(?is)<(?:[a-z0-9]+:)?response(?:\\s[^>]*)?>(.*?)</(?:[a-z0-9]+:)?response>");
        Matcher rm = resp.matcher(xml);
        String basePath = new URL(url).getPath();
        while (rm.find()) {
            String block = rm.group(1);
            String href = firstTag(block, "href");
            if (href == null || href.length() == 0) {
                continue;
            }
            href = xmlUnescape(href.trim());
            String display = firstTag(block, "displayname");
            String typeBlock = firstBlock(block, "resourcetype");
            boolean dir = typeBlock != null && Pattern.compile("(?i)<(?:[a-z0-9]+:)?collection").matcher(typeBlock).find();
            String target = resolve(url, href);
            String hrefPath;
            try {
                hrefPath = new URL(target).getPath();
            } catch (Throwable t) {
                hrefPath = href;
            }
            if (samePath(decodeHref(hrefPath), decodeHref(basePath))) {
                continue; // the listed directory itself
            }
            Entry e = new Entry();
            e.dir = dir;
            e.url = target;
            String n = display == null ? "" : xmlUnescape(display.trim());
            if (n.length() == 0) {
                n = nameFromUrl(target);
            }
            e.name = n;
            String len = firstTag(block, "getcontentlength");
            if (len != null) {
                try {
                    e.size = Long.parseLong(len.trim());
                } catch (Throwable ignored) {
                }
            }
            if (dir || isSupported(n)) {
                out.add(e);
            }
        }
        if (out.isEmpty() && xml != null && xml.toLowerCase(Locale.ROOT).contains("<html")) {
            // Some NAS boxes return an HTML directory page even for PROPFIND fallbacks.
            parseHtml(url, xml, out);
        }
    }

    private static boolean samePath(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        String x = a.endsWith("/") && a.length() > 1 ? a.substring(0, a.length() - 1) : a;
        String y = b.endsWith("/") && b.length() > 1 ? b.substring(0, b.length() - 1) : b;
        return x.equals(y);
    }

    private static String firstTag(String block, String tag) {
        Matcher m = Pattern.compile("(?is)<(?:[a-z0-9]+:)?" + tag + "(?:\\s[^>]*)?>(.*?)</(?:[a-z0-9]+:)?" + tag + ">").matcher(block);
        return m.find() ? m.group(1).trim() : null;
    }

    private static String firstBlock(String block, String tag) {
        Matcher m = Pattern.compile("(?is)<(?:[a-z0-9]+:)?" + tag + "(?:\\s[^>]*)?>.*?</(?:[a-z0-9]+:)?" + tag + ">").matcher(block);
        return m.find() ? m.group(0) : null;
    }

    private static void listHttp(Config cfg, String url, List<Entry> out) throws Exception {
        HttpURLConnection conn = open(cfg, url, "GET");
        int code = conn.getResponseCode();
        if (code == 401 || code == 403) {
            throw new IOException("HTTP 目录认证失败（HTTP " + code + "），请检查 Token 或账号");
        }
        if (code == 404) {
            throw new IOException("地址不存在（HTTP 404）");
        }
        if (code < 200 || code >= 300) {
            throw new IOException("服务器返回 HTTP " + code);
        }
        String ct = conn.getContentType() == null ? "" : conn.getContentType().toLowerCase(Locale.ROOT);
        String cd = conn.getHeaderField("Content-Disposition");
        boolean looksFile = ct.startsWith("application/epub") || ct.startsWith("audio/") || ct.startsWith("application/pdf")
                || ct.startsWith("application/octet-stream") || ct.startsWith("application/zip")
                || ct.startsWith("text/plain");
        if (looksFile) {
            Entry e = new Entry();
            e.url = url;
            e.name = nameFromUrl(url);
            if (cd != null && cd.contains("filename=")) {
                String fn = cd.substring(cd.indexOf("filename=") + 9).replace("\"", "").trim();
                if (fn.length() > 0) {
                    e.name = decodeHref(fn);
                }
            }
            long len = conn.getContentLengthLong();
            e.size = len >= 0 ? len : -1;
            out.add(e);
            try {
                conn.disconnect();
            } catch (Throwable ignored) {
            }
            return;
        }
        String body = readString(conn.getInputStream(), 2 * 1024 * 1024);
        String trimmed = body.trim();
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            parseJsonIndex(url, trimmed, out);
            return;
        }
        if (trimmed.toLowerCase(Locale.ROOT).contains("<a ")) {
            parseHtml(url, body, out);
            return;
        }
        // Unknown page: treat the URL itself as a direct file.
        Entry e = new Entry();
        e.url = url;
        e.name = nameFromUrl(url);
        out.add(e);
    }

    private static void parseJsonIndex(String base, String body, List<Entry> out) {
        try {
            JSONArray arr = null;
            if (body.trim().startsWith("[")) {
                arr = new JSONArray(body);
            } else {
                JSONObject root = new JSONObject(body);
                for (String key : new String[]{"files", "items", "list", "entries"}) {
                    if (root.optJSONArray(key) != null) {
                        arr = root.optJSONArray(key);
                        break;
                    }
                }
            }
            if (arr == null) {
                return;
            }
            for (int i = 0; i < arr.length(); i++) {
                Object v = arr.opt(i);
                Entry e = new Entry();
                if (v instanceof String) {
                    String p = (String) v;
                    if (p == null || p.length() == 0) {
                        continue;
                    }
                    e.name = nameFromUrl(p);
                    e.url = p.startsWith("http") ? p : resolve(base, p);
                } else if (v instanceof JSONObject) {
                    JSONObject o = (JSONObject) v;
                    String p = o.optString("url", o.optString("href", o.optString("path", o.optString("name", ""))));
                    if (p.length() == 0) {
                        continue;
                    }
                    e.url = p.startsWith("http") ? p : resolve(base, p);
                    e.name = o.optString("name", nameFromUrl(e.url));
                    e.size = o.optLong("size", o.optLong("length", -1));
                    String t = o.optString("type", "");
                    e.dir = "dir".equalsIgnoreCase(t) || "folder".equalsIgnoreCase(t) || o.optBoolean("dir", false);
                } else {
                    continue;
                }
                if (e.dir || isSupported(e.name)) {
                    out.add(e);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void parseHtml(String base, String html, List<Entry> out) {
        boolean baseIsDir = base.endsWith("/");
        String host = "";
        try {
            host = new URL(base).getHost();
        } catch (Throwable ignored) {
        }
        Matcher m = Pattern.compile("(?is)<a\\s+[^>]*href\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>(.*?)</a>").matcher(html);
        while (m.find()) {
            String href = xmlUnescape(m.group(1).trim());
            String lower = href.toLowerCase(Locale.ROOT);
            if (href.length() == 0 || lower.startsWith("#") || lower.startsWith("javascript:") || lower.startsWith("mailto:")
                    || lower.startsWith("?")) {
                continue;
            }
            if (href.equals("../") || href.equals("..") || href.equals("/") || lower.startsWith("/../")) {
                continue;
            }
            if (lower.startsWith("http") || lower.startsWith("//")) {
                // Keep external links only when they are files on the same host.
                try {
                    URL u = new URL(href.startsWith("//") ? "https:" + href : href);
                    if (host.length() > 0 && !u.getHost().equalsIgnoreCase(host)) {
                        continue;
                    }
                } catch (Throwable t) {
                    continue;
                }
            }
            String target = resolve(base, href);
            Entry e = new Entry();
            e.url = target;
            String text = stripTags(m.group(2));
            String fromUrl = nameFromUrl(target);
            e.name = text.length() > 0 && text.length() <= 120 ? text : fromUrl;
            if (!fromUrl.contains(".") && e.name.contains(".")) {
                // anchor text may omit extension; prefer URL basename when it has one
            } else if (fromUrl.contains(".") && isSupported(fromUrl)) {
                e.name = fromUrl;
            }
            boolean looksDir = href.endsWith("/") || (!isSupported(e.name) && !isSupported(fromUrl) && !fromUrl.contains("."));
            e.dir = looksDir;
            if (e.dir && href.endsWith("/")) {
                e.name = (fromUrl.length() > 0 && !"未命名".equals(fromUrl)) ? fromUrl : text;
            }
            if (e.dir || isSupported(e.name) || isSupported(fromUrl)) {
                out.add(e);
            }
        }
    }

    // ------------------------------------------------------------------ download

    public static File download(Context c, Config cfg, Entry e, Progress cb) throws Exception {
        if (cb != null) {
            cb.onProgress("正在下载 " + e.name + "…", 5);
        }
        HttpURLConnection conn = open(cfg, e.url, "GET");
        int code = conn.getResponseCode();
        if (code < 200 || code >= 300) {
            throw new IOException("下载失败（HTTP " + code + "）");
        }
        File dir = new File(c.getApplicationContext().getFilesDir(), DOWNLOAD_DIR);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("无法创建下载目录");
        }
        String safe = e.name.replaceAll("[\\\\/:*?\"<>|]", "_");
        if (safe.length() == 0) {
            safe = "download";
        }
        File out = new File(dir, safe);
        int i = 1;
        while (out.exists()) {
            out = new File(dir, i + "_" + safe);
            i++;
        }
        File part = new File(dir, out.getName() + ".part");
        long total = conn.getContentLengthLong();
        InputStream in = conn.getInputStream();
        try {
            OutputStream os = new FileOutputStream(part);
            try {
                byte[] buf = new byte[32768];
                long done = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    os.write(buf, 0, n);
                    done += n;
                    if (cb != null && total > 0) {
                        int pct = 5 + (int) Math.min(75, done * 75 / total);
                        cb.onProgress("正在下载 " + e.name + "… " + (done * 100 / total) + "%", pct);
                    }
                }
            } finally {
                os.close();
            }
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
        if (part.length() == 0) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            throw new IOException("下载到的文件为空");
        }
        if (!part.renameTo(out)) {
            Library.copyFile(part, out);
            //noinspection ResultOfMethodCallIgnored
            part.delete();
        }
        if (cb != null) {
            cb.onProgress("下载完成", 80);
        }
        return out;
    }

    // ------------------------------------------------------------------ extraction & AI conversion

    /** Extract plain text from DOCX locally (ZIP + word/document.xml). */
    public static String extractDocx(File f) throws Exception {
        ZipInputStream zis = new ZipInputStream(new java.io.FileInputStream(f));
        try {
            ZipEntry ze;
            while ((ze = zis.getNextEntry()) != null) {
                if ("word/document.xml".equals(ze.getName())) {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = zis.read(buf)) > 0) {
                        bos.write(buf, 0, n);
                        if (bos.size() > 32 * 1024 * 1024) {
                            throw new IOException("Word 文档过大");
                        }
                    }
                    String xml = bos.toString("UTF-8");
                    xml = xml.replaceAll("(?i)</w:p>", "\n");
                    xml = xml.replaceAll("(?i)<w:br[^>]*/>", "\n");
                    xml = xml.replaceAll("(?i)<w:tab[^>]*/>", "\t");
                    String text = stripTags(xml).replace("\u00A0", " ");
                    text = text.replaceAll("[ \\t]+\\n", "\n").replaceAll("\\n{3,}", "\n\n").trim();
                    if (text.length() < 10) {
                        throw new IOException("Word 文档没有可读取的文本");
                    }
                    return text;
                }
            }
        } finally {
            try {
                zis.close();
            } catch (IOException ignored) {
            }
        }
        throw new IOException("不是有效的 DOCX 文档（缺少 word/document.xml）");
    }

    /** Best-effort PDF text extraction with FlateDecode + Tj/TJ literal & hex strings. */
    public static String extractPdf(File f) throws Exception {
        byte[] all = Library.readAll(new java.io.FileInputStream(f));
        String latin = new String(all, StandardCharsets.ISO_8859_1);
        StringBuilder out = new StringBuilder();
        int from = 0;
        while (true) {
            int s = latin.indexOf("stream", from);
            if (s < 0) {
                break;
            }
            // "endstream" also contains "stream": skip that occurrence.
            if (s >= 3 && latin.substring(s - 3, s).equals("end")) {
                from = s + 6;
                continue;
            }
            int dictStart = Math.max(0, s - 500);
            String dict = latin.substring(dictStart, s);
            int dataStart = s + 6;
            if (dataStart < all.length && all[dataStart] == '\r') {
                dataStart++;
            }
            if (dataStart < all.length && all[dataStart] == '\n') {
                dataStart++;
            }
            int e = latin.indexOf("endstream", dataStart);
            if (e < 0) {
                break;
            }
            int dataEnd = e;
            while (dataEnd > dataStart && (all[dataEnd - 1] == '\n' || all[dataEnd - 1] == '\r')) {
                dataEnd--;
            }
            from = e + 9;
            if (dataEnd <= dataStart) {
                continue;
            }
            byte[] raw = new byte[dataEnd - dataStart];
            System.arraycopy(all, dataStart, raw, 0, raw.length);
            String decoded = null;
            if (dict.contains("FlateDecode")) {
                try {
                    Inflater inflater = new Inflater();
                    inflater.setInput(raw);
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[16384];
                    while (!inflater.finished()) {
                        int n = inflater.inflate(buf);
                        if (n == 0) {
                            if (inflater.needsInput() || inflater.needsDictionary()) {
                                break;
                            }
                        } else {
                            bos.write(buf, 0, n);
                        }
                        if (bos.size() > 8 * 1024 * 1024) {
                            break;
                        }
                    }
                    inflater.end();
                    decoded = bos.toString("ISO-8859-1");
                } catch (Throwable ignored) {
                }
            } else if (!dict.contains("DCTDecode") && !dict.contains("JPXDecode") && !dict.contains("Image")) {
                decoded = new String(raw, StandardCharsets.ISO_8859_1);
            }
            if (decoded == null || !(decoded.contains("Tj") || decoded.contains("TJ"))) {
                continue;
            }
            extractPdfTextOperators(decoded, out);
            if (out.length() > 4 * 1024 * 1024) {
                break;
            }
        }
        String text = out.toString()
                .replaceAll("[ \\t]+\\n", "\n")
                .replaceAll("\\n{3,}", "\n\n")
                .trim();
        int printable = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch >= 0x20 || ch == '\n' || ch == '\r' || ch == '\t') {
                printable++;
            }
        }
        if (text.length() < 40 || printable < text.length() * 0.8) {
            throw new IOException("未能从该 PDF 提取到可读文本（可能是扫描图片、加密文档或特殊中文字体编码）。请改用带文本层的 PDF，或先在其他工具中转为 TXT / DOCX 后再导入。");
        }
        return text;
    }

    private static void extractPdfTextOperators(String content, StringBuilder out) {
        // (...) Tj and [...] TJ
        Matcher m = Pattern.compile("(?s)(\\[(?:[^\\[\\]\\\\]|\\\\.)*\\]|\\((?:[^()\\\\]|\\\\.)*\\))\\s*(Tj|TJ|'|\")").matcher(content);
        while (m.find()) {
            String token = m.group(1);
            if (token.startsWith("[")) {
                Matcher sm = Pattern.compile("(?s)\\((?:[^()\\\\]|\\\\.)*\\)|<[0-9A-Fa-f\\s]+>").matcher(token);
                while (sm.find()) {
                    out.append(decodePdfToken(sm.group()));
                }
            } else {
                out.append(decodePdfToken(token));
            }
        }
        // Line/paragraph hints: keep paragraphs reasonable.
        out.append('\n');
    }

    private static String decodePdfToken(String token) {
        if (token == null || token.length() < 2) {
            return "";
        }
        try {
            if (token.startsWith("<")) {
                String hex = token.substring(1, token.length() - 1).replaceAll("[^0-9A-Fa-f]", "");
                if (hex.length() % 2 != 0) {
                    hex = hex + "0";
                }
                byte[] bs = new byte[hex.length() / 2];
                for (int i = 0; i < bs.length; i++) {
                    bs[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
                }
                if (bs.length >= 2 && (bs[0] & 0xFF) == 0xFE && (bs[1] & 0xFF) == 0xFF) {
                    return new String(bs, 2, bs.length - 2, StandardCharsets.UTF_16BE);
                }
                // Treat as Latin-1 for simple single-byte fonts; drop control bytes.
                return new String(bs, StandardCharsets.ISO_8859_1).replaceAll("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F]", "");
            }
            String body = token.substring(1, token.length() - 1);
            StringBuilder sb = new StringBuilder();
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            for (int i = 0; i < body.length(); i++) {
                char ch = body.charAt(i);
                if (ch != '\\' || i + 1 >= body.length()) {
                    if (ch == '\n' || ch == '\r') {
                        sb.append(' ');
                    } else {
                        bytes.write((byte) ch);
                    }
                    continue;
                }
                char n = body.charAt(++i);
                switch (n) {
                    case 'n': bytes.write('\n'); break;
                    case 'r': bytes.write('\r'); break;
                    case 't': bytes.write('\t'); break;
                    case 'b': bytes.write('\b'); break;
                    case 'f': bytes.write('\f'); break;
                    case '(': bytes.write('('); break;
                    case ')': bytes.write(')'); break;
                    case '\\': bytes.write('\\'); break;
                    default:
                        if (n >= '0' && n <= '7') {
                            int val = n - '0';
                            int cnt = 1;
                            while (cnt < 3 && i + 1 < body.length() && body.charAt(i + 1) >= '0' && body.charAt(i + 1) <= '7') {
                                val = val * 8 + (body.charAt(++i) - '0');
                                cnt++;
                            }
                            bytes.write(val & 0xFF);
                        } else {
                            bytes.write((byte) n);
                        }
                }
            }
            byte[] bs = bytes.toByteArray();
            // UTF-16BE literal (with BOM) is produced by some generators.
            if (bs.length >= 2 && (bs[0] & 0xFF) == 0xFE && (bs[1] & 0xFF) == 0xFF) {
                return new String(bs, 2, bs.length - 2, StandardCharsets.UTF_16BE);
            }
            String s = new String(bs, StandardCharsets.ISO_8859_1);
            for (int i = 0; i < s.length(); i++) {
                char ch = s.charAt(i);
                if (ch >= 0x20 || ch == '\n' || ch == '\t') {
                    sb.append(ch);
                }
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    public static String extractRawText(File f, String name) throws Exception {
        String ext = extOf(name);
        if ("docx".equals(ext)) {
            return extractDocx(f);
        }
        if ("pdf".equals(ext)) {
            return extractPdf(f);
        }
        throw new IOException("不支持的转换格式：" + name);
    }

    /**
     * Requires a configured user LLM API (Prefs.llm().ok()) and turns extracted PDF/DOCX text into a clean,
     * paragraph/chapter-formatted reading version, chunk by chunk. Throws when no API is configured or the
     * API fails, so the user is never silently given an unformatted dump.
     */
    public static String convertWithAi(Context c, String title, String rawText, Progress cb) throws Exception {
        LlmClient.LlmConfig cfg = Prefs.llm(c);
        if (cfg == null || !cfg.ok()) {
            throw new IOException("导入 PDF / Word 必须先配置 AI API：请到「我的 → 高级与开发者」填写 Base URL、API Key 与模型后重试。");
        }
        if (rawText == null) {
            rawText = "";
        }
        rawText = rawText.replace("\r\n", "\n").replace('\r', '\n').trim();
        if (rawText.length() < 10) {
            throw new IOException("提取到的文本为空，无法转换");
        }
        List<String> parts = splitChunks(rawText, 5000);
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (cb != null) {
                cb.onProgress("AI 正在整理阅读版（" + (i + 1) + "/" + parts.size() + "）…", 82 + (i * 17 / Math.max(1, parts.size())));
            }
            String sys = "你是电子书排版整理助手。把从 " + ("DOCX".equalsIgnoreCase(extOf(title)) ? "Word" : "PDF")
                    + " 提取的原始文本整理成清晰可读的中文章节正文：按原文顺序合并被错误断开的句子与段落，"
                    + "保留全部事实、对白与章节标题，不删减、不改写情节、不添加原文没有的内容；"
                    + "输出纯文本，可用“第X章”等原文已有标题分段。直接输出整理后的正文，不要解释。";
            int maxTokens = Math.max(1500, Math.min(7000, parts.get(i).length() * 2 + 300));
            String reply = LlmClient.chat(cfg, sys, "请整理以下片段：\n\n" + parts.get(i), maxTokens, 0.15);
            String cleaned = reply == null ? "" : reply.trim();
            if (cleaned.startsWith("```")) {
                int nl = cleaned.indexOf('\n');
                if (nl >= 0) {
                    cleaned = cleaned.substring(nl + 1);
                }
                if (cleaned.endsWith("```")) {
                    cleaned = cleaned.substring(0, cleaned.length() - 3);
                }
                cleaned = cleaned.trim();
            }
            if (cleaned.length() == 0) {
                throw new IOException("AI 返回了空内容，已中止转换（第 " + (i + 1) + " 段）");
            }
            if (result.length() > 0) {
                result.append("\n\n");
            }
            result.append(cleaned);
        }
        if (cb != null) {
            cb.onProgress("正在生成阅读版书籍…", 99);
        }
        return result.toString();
    }

    private static List<String> splitChunks(String text, int max) {
        List<String> out = new ArrayList<>();
        if (text.length() <= max) {
            out.add(text);
            return out;
        }
        int pos = 0;
        while (pos < text.length()) {
            int end = Math.min(text.length(), pos + max);
            if (end < text.length()) {
                int nl = text.lastIndexOf('\n', end);
                if (nl > pos + max / 2) {
                    end = nl + 1;
                }
            }
            out.add(text.substring(pos, end));
            pos = end;
        }
        return out;
    }

    /** Import a downloaded local file according to its format; returns a human-readable result message. */
    public static String importDownloaded(Context c, File file, String displayName, Progress cb) throws Exception {
        String name = displayName == null || displayName.length() == 0 ? file.getName() : displayName;
        if (isAudio(name)) {
            File out = Library.importMusicFile(c, file, name);
            MusicStore.allTracks(c); // refresh/validate playlists (new files auto-append to 全部音乐)
            return "已导入音频：" + out.getName();
        }
        if (isDirectBook(name)) {
            // Library.importStream detects format by extension, so import the original name.
            File named = file;
            if (!file.getName().equalsIgnoreCase(name)) {
                File dir = new File(c.getApplicationContext().getFilesDir(), DOWNLOAD_DIR);
                named = new File(dir, name.replaceAll("[\\\\/:*?\"<>|]", "_"));
                if (!named.exists()) {
                    Library.copyFile(file, named);
                } else if (!named.getAbsolutePath().equals(file.getAbsolutePath())) {
                    String ext = extOf(name);
                    int dot = ext.length() > 0 ? name.length() - ext.length() - 1 : name.length();
                    named = new File(dir, name.substring(0, dot) + "_" + System.currentTimeMillis() + "." + ext);
                    Library.copyFile(file, named);
                }
            }
            Library.Book b = Library.importFile(c, named);
            return "已导入书籍：《" + b.title + "》";
        }
        if (needsAi(name)) {
            LlmClient.LlmConfig cfg = Prefs.llm(c);
            if (cfg == null || !cfg.ok()) {
                throw new IOException("导入 PDF / Word 必须先配置 AI API：请到「我的 → 高级与开发者」填写 Base URL、API Key 与模型后重试。");
            }
            if (cb != null) {
                cb.onProgress("正在提取 " + extOf(name).toUpperCase(Locale.ROOT) + " 文本…", 81);
            }
            String raw = extractRawText(file, name);
            String base = name.replaceAll("\\.[^.]+$", "");
            String converted = convertWithAi(c, name, raw, cb);
            Library.Book b = Library.importText(c, base, "", converted);
            return "已生成阅读版：" + b.title + "（" + b.totalChapters + " 章，原始文件保留在本机 cloud_downloads）";
        }
        throw new IOException("不支持的格式：" + name);
    }
}
