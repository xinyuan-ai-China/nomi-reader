package com.nomi.app;

import android.text.Html;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** EPUB / TXT parsing. No third-party libraries: ZIP + regex + Html.fromHtml. */
public final class BookParser {

    public static class Chapter {
        public String title = "";
        public String text = "";
    }

    public static class BookContent {
        public String title = "";
        public String author = "";
        public List<Chapter> chapters = new ArrayList<>();
    }

    private static final Pattern CHAPTER_LINE = Pattern.compile(
            "^\\s*(第[0-9零一二三四五六七八九十百千万两〇]+[章节回卷集部篇][^\\n]{0,24}|序章[^\\n]{0,20}|楔子[^\\n]{0,20}|引子[^\\n]{0,20}|尾声[^\\n]{0,20}|后记[^\\n]{0,20}|番外[^\\n]{0,20})\\s*$");
    private static final Pattern AUTHOR_PATTERN = Pattern.compile("作者\\s*[:：]\\s*([^\\s\\n]{1,20})");
    private static final Pattern BOOK_TITLE = Pattern.compile("《([^》]{1,40})》");

    private BookParser() {
    }

    public static BookContent parse(File file, String format) throws IOException {
        if ("epub".equalsIgnoreCase(format)) {
            return parseEpub(file);
        }
        return parseTxt(file);
    }

    /**
     * Parse a cleaned manuscript produced by {@link BookAi} (ai_clean.json): keeps the exact
     * chapter structure (title + cleaned text) instead of re-guessing headings from plain text.
     */
    public static BookContent parseClean(File file) throws IOException {
        String raw = decode(readBytes(new FileInputStream(file)));
        try {
            org.json.JSONObject root = new org.json.JSONObject(raw);
            org.json.JSONArray arr = root.optJSONArray("chapters");
            if (arr == null || arr.length() == 0) {
                throw new IOException("整理稿没有章节");
            }
            BookContent bc = new BookContent();
            bc.title = root.optString("title", "");
            bc.author = root.optString("author", "");
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                Chapter c = new Chapter();
                c.title = o.optString("title", "");
                c.text = cleanText(o.optString("text", ""));
                if (c.text.length() > 0) {
                    if (c.title.length() == 0) {
                        c.title = "第 " + (bc.chapters.size() + 1) + " 章";
                    }
                    bc.chapters.add(c);
                }
            }
            if (bc.chapters.isEmpty()) {
                throw new IOException("整理稿没有可读章节");
            }
            return bc;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("整理稿格式无效：" + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ TXT

    private static BookContent parseTxt(File file) throws IOException {
        byte[] bytes = readBytes(new FileInputStream(file));
        String raw = decode(bytes);
        raw = raw.replace("\r\n", "\n").replace('\r', '\n').replace("\uFEFF", "");
        BookContent bc = new BookContent();
        String fname = file.getName().replaceFirst("\\.[^.]+$", "");
        String sample = raw.length() > 4000 ? raw.substring(0, 4000) : raw;
        Matcher tm = BOOK_TITLE.matcher(fname);
        if (tm.find()) {
            bc.title = tm.group(1).trim();
        } else {
            bc.title = fname.trim();
        }
        Matcher am = AUTHOR_PATTERN.matcher(sample);
        if (am.find()) {
            bc.author = am.group(1).trim();
        }

        String[] lines = raw.split("\n", -1);
        List<Chapter> chapters = new ArrayList<>();
        Chapter cur = null;
        StringBuilder buf = new StringBuilder();
        for (String line : lines) {
            String t = line.trim();
            if (t.length() > 0 && t.length() <= 30 && CHAPTER_LINE.matcher(t).matches()) {
                if (cur != null) {
                    cur.text = cleanText(buf.toString());
                    if (cur.text.length() > 0) {
                        chapters.add(cur);
                    }
                } else {
                    // Text before the first chapter heading (preface, synopsis, copyright, ...) is still content:
                    // keep it as a leading chapter instead of discarding the buffer when the first heading arrives.
                    String preface = cleanText(buf.toString());
                    if (preface.length() > 0) {
                        Chapter lead = new Chapter();
                        lead.title = "前言";
                        lead.text = preface;
                        chapters.add(lead);
                    }
                }
                cur = new Chapter();
                cur.title = t;
                buf.setLength(0);
            } else {
                buf.append(line).append('\n');
            }
        }
        if (cur != null) {
            cur.text = cleanText(buf.toString());
            if (cur.text.length() > 0) {
                chapters.add(cur);
            }
        } else {
            String all = cleanText(buf.toString());
            if (all.length() > 0) {
                chapters.addAll(chunkPlain(all, 3200));
            }
        }
        if (chapters.isEmpty()) {
            Chapter c = new Chapter();
            c.title = "正文";
            c.text = cleanText(raw);
            chapters.add(c);
        }
        bc.chapters = chapters;
        return bc;
    }

    private static List<Chapter> chunkPlain(String text, int size) {
        List<Chapter> out = new ArrayList<>();
        String[] paras = text.split("\n+");
        StringBuilder cur = new StringBuilder();
        int idx = 1;
        for (String p : paras) {
            if (cur.length() > 0 && cur.length() + p.length() > size) {
                Chapter c = new Chapter();
                c.title = "第 " + idx + " 节";
                c.text = cur.toString().trim();
                out.add(c);
                idx++;
                cur.setLength(0);
            }
            if (cur.length() > 0) {
                cur.append('\n');
            }
            cur.append(p);
        }
        if (cur.length() > 0) {
            Chapter c = new Chapter();
            c.title = "第 " + idx + " 节";
            c.text = cur.toString().trim();
            out.add(c);
        }
        return out;
    }

    public static String decode(byte[] data) {
        if (data.length >= 3 && (data[0] & 0xFF) == 0xEF && (data[1] & 0xFF) == 0xBB && (data[2] & 0xFF) == 0xBF) {
            return new String(data, 3, data.length - 3, StandardCharsets.UTF_8);
        }
        if (data.length >= 2 && (data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xFE) {
            return new String(data, 2, data.length - 2, StandardCharsets.UTF_16LE);
        }
        if (data.length >= 2 && (data[0] & 0xFF) == 0xFE && (data[1] & 0xFF) == 0xFF) {
            return new String(data, 2, data.length - 2, StandardCharsets.UTF_16BE);
        }
        try {
            CharsetDecoder dec = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            return dec.decode(ByteBuffer.wrap(data)).toString();
        } catch (CharacterCodingException ignored) {
        }
        try {
            return new String(data, Charset.forName("GB18030"));
        } catch (Exception ignored) {
        }
        return new String(data, StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------ EPUB

    private static BookContent parseEpub(File file) throws IOException {
        BookContent bc = new BookContent();
        ZipFile zip = new ZipFile(file);
        try {
            String opfPath = null;
            ZipEntry container = zip.getEntry("META-INF/container.xml");
            if (container != null) {
                String xml = new String(readBytes(zip.getInputStream(container)), StandardCharsets.UTF_8);
                Matcher m = Pattern.compile("<rootfile\\b[^>]*>", Pattern.CASE_INSENSITIVE).matcher(xml);
                if (m.find()) {
                    opfPath = attr(m.group(), "full-path");
                }
            }
            if (opfPath == null) {
                Enumeration<? extends ZipEntry> en = zip.entries();
                while (en.hasMoreElements()) {
                    String n = en.nextElement().getName();
                    if (n.toLowerCase().endsWith(".opf")) {
                        opfPath = n;
                        break;
                    }
                }
            }
            if (opfPath == null) {
                throw new IOException("EPUB 缺少 OPF 文件");
            }
            String opfDir = opfPath.contains("/") ? opfPath.substring(0, opfPath.lastIndexOf('/') + 1) : "";
            ZipEntry opfEntry = zip.getEntry(opfPath);
            if (opfEntry == null) {
                throw new IOException("EPUB OPF 不存在：" + opfPath);
            }
            String opf = new String(readBytes(zip.getInputStream(opfEntry)), StandardCharsets.UTF_8);
            bc.title = firstTagText(opf, "dc:title");
            bc.author = firstTagText(opf, "dc:creator");

            Map<String, String[]> manifest = new HashMap<>(); // id -> {href, media-type}
            Matcher im = Pattern.compile("<item\\b[^>]*>").matcher(opf);
            while (im.find()) {
                String tag = im.group();
                String id = attr(tag, "id");
                String href = attr(tag, "href");
                String mt = attr(tag, "media-type");
                if (id != null && href != null) {
                    manifest.put(id, new String[]{href, mt == null ? "" : mt});
                }
            }
            List<String> spine = new ArrayList<>();
            Matcher sm = Pattern.compile("<itemref\\b[^>]*>").matcher(opf);
            while (sm.find()) {
                String idref = attr(sm.group(), "idref");
                if (idref != null) {
                    spine.add(idref);
                }
            }
            if (spine.isEmpty()) {
                for (Map.Entry<String, String[]> e : manifest.entrySet()) {
                    if (e.getValue()[1].contains("html")) {
                        spine.add(e.getKey());
                    }
                }
            }
            int num = 0;
            for (String id : spine) {
                String[] item = manifest.get(id);
                if (item == null) {
                    continue;
                }
                String path = joinPath(opfDir, item[0]);
                ZipEntry xe = zip.getEntry(path);
                if (xe == null) {
                    continue;
                }
                String html = new String(readBytes(zip.getInputStream(xe)), StandardCharsets.UTF_8);
                String text = htmlToText(html);
                if (text.length() < 10) {
                    continue;
                }
                num++;
                Chapter c = new Chapter();
                String heading = firstHeading(html);
                c.title = heading.length() > 0 ? heading : "第 " + num + " 章";
                c.text = text;
                bc.chapters.add(c);
            }
            if (bc.chapters.isEmpty()) {
                throw new IOException("EPUB 没有可读的正文");
            }
            if (bc.title == null || bc.title.length() == 0) {
                bc.title = file.getName().replaceFirst("\\.[^.]+$", "");
            }
            return bc;
        } finally {
            try {
                zip.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static String joinPath(String dir, String href) {
        String h = href;
        int hash = h.indexOf('#');
        if (hash >= 0) {
            h = h.substring(0, hash);
        }
        try {
            // URLDecoder treats '+' as a space (form encoding), but '+' is a literal character in file paths.
            h = java.net.URLDecoder.decode(h.replace("+", "%2B"), "UTF-8");
        } catch (Exception ignored) {
        }
        String full = h.startsWith("/") ? h.substring(1) : dir + h;
        String[] parts = full.split("/");
        List<String> out = new ArrayList<>();
        for (String p : parts) {
            if (p.length() == 0 || ".".equals(p)) {
                continue;
            }
            if ("..".equals(p)) {
                if (!out.isEmpty()) {
                    out.remove(out.size() - 1);
                }
            } else {
                out.add(p);
            }
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < out.size(); i++) {
            if (i > 0) {
                sb.append('/');
            }
            sb.append(out.get(i));
        }
        return sb.toString();
    }

    private static String firstTagText(String xml, String tag) {
        Matcher m = Pattern.compile("<" + Pattern.quote(tag) + "[^>]*>(.*?)</" + Pattern.quote(tag) + ">", Pattern.DOTALL).matcher(xml);
        if (m.find()) {
            String s = m.group(1).replaceAll("<[^>]+>", "").trim();
            try {
                return Html.fromHtml(s, Html.FROM_HTML_MODE_LEGACY).toString().trim();
            } catch (Throwable t) {
                return s;
            }
        }
        return "";
    }

    private static String attr(String tag, String name) {
        Matcher m = Pattern.compile("\\b" + Pattern.quote(name) + "\\s*=\\s*\"([^\"]*)\"").matcher(tag);
        if (m.find()) {
            return xmlUnescape(m.group(1));
        }
        m = Pattern.compile("\\b" + Pattern.quote(name) + "\\s*=\\s*'([^']*)'").matcher(tag);
        if (m.find()) {
            return xmlUnescape(m.group(1));
        }
        return null;
    }

    /** Decode the five predefined XML entities found in attribute values (e.g. OPF href="a&amp;b.xhtml"). */
    private static String xmlUnescape(String s) {
        if (s == null || s.indexOf('&') < 0) {
            return s;
        }
        return s.replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&amp;", "&");
    }

    private static String firstHeading(String html) {
        Matcher m = Pattern.compile("<h([1-4])[^>]*>(.*?)</h\\1>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE).matcher(html);
        if (m.find()) {
            String s = m.group(2).replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").trim();
            if (s.length() > 0 && s.length() <= 60) {
                try {
                    return Html.fromHtml(s, Html.FROM_HTML_MODE_LEGACY).toString().trim();
                } catch (Throwable t) {
                    return s;
                }
            }
        }
        return "";
    }

    public static String htmlToText(String html) {
        String s = html;
        s = s.replaceAll("(?is)<head[^>]*>.*?</head>", " ");
        s = s.replaceAll("(?is)<script[^>]*>.*?</script>", " ");
        s = s.replaceAll("(?is)<style[^>]*>.*?</style>", " ");
        s = s.replaceAll("(?is)<rt[^>]*>.*?</rt>", " ");
        s = s.replaceAll("(?is)<rp[^>]*>.*?</rp>", " ");
        s = s.replaceAll("(?i)<br\\s*/?>", "\n");
        s = s.replaceAll("(?i)</(p|div|h[1-6]|li|blockquote|tr|section|article|header|footer|title)>", "\n");
        s = s.replaceAll("(?i)<hr[^>]*>", "\n");
        s = s.replaceAll("(?s)<[^>]+>", "");
        try {
            s = Html.fromHtml(s, Html.FROM_HTML_MODE_LEGACY).toString();
        } catch (Throwable ignored) {
        }
        s = s.replace('\u00A0', ' ').replace('\u3000', ' ');
        return cleanText(s);
    }

    public static String cleanText(String text) {
        if (text == null) {
            return "";
        }
        String s = text.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = s.split("\n", -1);
        StringBuilder sb = new StringBuilder();
        boolean blank = false;
        for (String line : lines) {
            String t = line.replace('\u00A0', ' ').replace('\u3000', ' ').trim();
            if (t.length() == 0) {
                if (sb.length() > 0 && !blank) {
                    sb.append('\n');
                    blank = true;
                }
            } else {
                sb.append(t).append('\n');
                blank = false;
            }
        }
        return sb.toString().trim();
    }

    // ------------------------------------------------------------------ io

    private static byte[] readBytes(InputStream in) throws IOException {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
    }

    /** Quick metadata for a newly imported file (parses once). */
    public static BookContent peek(File file, String format) {
        try {
            return parse(file, format);
        } catch (Throwable t) {
            BookContent bc = new BookContent();
            bc.title = file.getName().replaceFirst("\\.[^.]+$", "");
            return bc;
        }
    }
}
