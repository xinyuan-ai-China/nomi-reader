package com.nomi.app;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

/**
 * v1.1.0 书稿整理（AI）：用户上传的书、发现页下载的书都可以在「设置 → 高级与开发者」里用一键整理。
 * <ul>
 *   <li>排版 / 段落整理：按章节分块调用用户自己的 OpenAI 兼容 LLM，保留全文、清理乱码与换行、重建自然段。</li>
 *   <li>人物识别与形象：在整理稿上调用 LLM 提取角色、别名、性别、年龄、性格/形象描述与推荐声线，写入 characters.json。</li>
 *   <li>费用透明：执行前按字数与分块数预估 token 与费用（元/百万 tokens 由用户在设置里按自己的 API 费率填写），确认后才发起请求。</li>
 *   <li>安全可恢复：按源文件内容哈希缓存；每章完成后写断点，可续跑；单块 AI 失败时回退本地规则，不阻塞整本书。</li>
 * </ul>
 * 只保存派生整理稿 ai_clean.json，不覆盖原始上传文件；原始书稿与 API Key 不会离开设备（除用户配置的 LLM 接口）。
 */
public final class BookAi {

    public static final String CLEAN_FILE = "ai_clean.json";
    public static final String PROGRESS_FILE = "ai_clean.part.json";

    private static final int CHUNK_CHARS = 2800;

    private BookAi() {
    }

    public interface Progress {
        void onProgress(String stage, int done, int total);
    }

    public static class Estimate {
        public int chars = 0;
        public int chapters = 0;
        public int chunks = 0;
        public long inTokens = 0;
        public long outTokens = 0;
        public float priceIn = 0f;
        public float priceOut = 0f;

        public double costYuan() {
            return inTokens / 1000000.0 * priceIn + outTokens / 1000000.0 * priceOut;
        }

        public boolean priceKnown() {
            return priceIn > 0f || priceOut > 0f;
        }

        public String summary(String bookTitle) {
            StringBuilder sb = new StringBuilder();
            sb.append("《").append(bookTitle).append("》").append("\n");
            sb.append("正文约 ").append(chars).append(" 字 · ").append(chapters).append(" 章 · 约 ").append(chunks).append(" 个 AI 分块\n");
            sb.append("预计输入 ").append(fmtTokens(inTokens)).append(" tokens，输出 ").append(fmtTokens(outTokens)).append(" tokens\n");
            if (priceKnown()) {
                sb.append("按你填写的费率（输入 ¥").append(fmtPrice(priceIn)).append(" / 输出 ¥").append(fmtPrice(priceOut))
                        .append(" 每百万 tokens），本次约 ¥").append(String.format(java.util.Locale.US, "%.3f", costYuan())).append("\n");
            } else {
                sb.append("尚未填写 API 费率（设置里可选填，元 / 百万 tokens），此处只估算 token；实际扣费以你的 API 账单为准。\n");
            }
            sb.append("整理只生成派生稿，不改原始文件；单块失败会回退本地规则，可断点续跑。");
            return sb.toString();
        }
    }

    public static class CleanResult {
        public boolean reused = false;
        public int chapters = 0;
        public int chunks = 0;
        public int fallbackChunks = 0;
        public int characters = 0;
        public boolean charactersAi = false;
        public String model = "";
        public int cleanedChars = 0;

        public String summary() {
            if (reused) {
                return "已复用同内容的整理稿：" + chapters + " 章 · " + cleanedChars + " 字 · 角色 " + characters + " 个";
            }
            return "整理完成：" + chapters + " 章 · " + cleanedChars + " 字 · AI 分块 " + chunks
                    + (fallbackChunks > 0 ? "（其中 " + fallbackChunks + " 块回退本地规则）" : "")
                    + " · 角色 " + characters + " 个" + (charactersAi ? "（AI 识别）" : "（本地规则）");
        }
    }

    // ---------------------------------------------------------------- paths & metadata

    public static File cleanFile(Context c, String bookId) {
        if (c == null || bookId == null || bookId.length() == 0) {
            return null;
        }
        return new File(Library.bookDir(c, bookId), CLEAN_FILE);
    }

    private static File progressFile(Context c, String bookId) {
        return new File(Library.bookDir(c, bookId), PROGRESS_FILE);
    }

    public static boolean hasCleaned(Context c, String bookId) {
        File f = cleanFile(c, bookId);
        return f != null && f.isFile() && f.length() > 0;
    }

    public static String cleanSummary(Context c, String bookId) {
        if (!hasCleaned(c, bookId)) {
            return "未整理 · 使用原始书稿";
        }
        try {
            JSONObject o = new JSONObject(Library.readText(cleanFile(c, bookId)));
            int ch = o.optInt("chaptersCount", 0);
            int chars = o.optInt("chars", 0);
            long at = o.optLong("createdAt", 0L);
            int fallback = o.optInt("fallbackChunks", 0);
            String model = o.optString("model", "");
            return "已整理 · " + ch + " 章 · " + chars + " 字" + (fallback > 0 ? " · 回退 " + fallback + " 块" : "")
                    + (model.length() > 0 ? " · " + model : "") + (at > 0 ? " · " + fmtTime(at) : "");
        } catch (Throwable t) {
            return "已整理";
        }
    }

    public static void clear(Context c, String bookId) {
        try {
            File f = cleanFile(c, bookId);
            if (f != null && f.exists()) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
            File p = progressFile(c, bookId);
            if (p.exists()) {
                //noinspection ResultOfMethodCallIgnored
                p.delete();
            }
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------------- estimate

    private static BookParser.BookContent loadSource(Context c, Library.Book b) throws Exception {
        File src = Library.sourceFile(c, b);
        if (src == null || !src.isFile()) {
            throw new Exception("找不到原始书稿文件，可能已被移除");
        }
        return BookParser.parse(src, b.format);
    }

    public static String sourceHash(BookParser.BookContent bc) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            if (bc != null && bc.chapters != null) {
                for (BookParser.Chapter ch : bc.chapters) {
                    md.update((ch.title == null ? "" : ch.title).getBytes(StandardCharsets.UTF_8));
                    md.update((byte) '\n');
                    md.update((ch.text == null ? "" : ch.text).getBytes(StandardCharsets.UTF_8));
                    md.update((byte) '\n');
                }
            }
            byte[] d = md.digest();
            StringBuilder sb = new StringBuilder();
            for (byte x : d) {
                sb.append(String.format(java.util.Locale.US, "%02x", x & 0xff));
            }
            return sb.toString();
        } catch (Throwable t) {
            return Integer.toHexString(bc == null ? 0 : bc.chapters.hashCode());
        }
    }

    public static Estimate estimate(Context c, Library.Book b, float priceIn, float priceOut) throws Exception {
        BookParser.BookContent bc = loadSource(c, b);
        Estimate e = new Estimate();
        e.chapters = bc.chapters.size();
        e.priceIn = priceIn;
        e.priceOut = priceOut;
        for (BookParser.Chapter ch : bc.chapters) {
            int len = ch.text == null ? 0 : ch.text.length();
            e.chars += len;
            e.chunks += Math.max(1, (int) Math.ceil(len / (double) CHUNK_CHARS));
        }
        if (e.chunks <= 0) {
            e.chunks = 1;
        }
        // 中文约 0.8 token/字（保守），再计入每块 system/user 提示开销。
        e.inTokens = Math.round(e.chars * 0.8 + e.chunks * 160.0);
        e.outTokens = Math.round(e.chars * 0.85 + e.chunks * 60.0);
        return e;
    }

    // ---------------------------------------------------------------- main pipeline

    /**
     * One-click manuscript cleanup + character recognition. Blocking; call on a background thread.
     * Throws only when the source cannot be read at all; individual LLM failures fall back to local rules.
     */
    public static CleanResult cleanAndRecognize(Context c, Library.Book b, LlmClient.LlmConfig cfg,
                                                float priceIn, float priceOut, Progress progress) throws Exception {
        if (c == null || b == null) {
            throw new Exception("书籍不存在");
        }
        LlmClient.bind(c);
        Context app = c.getApplicationContext();
        BookParser.BookContent src = loadSource(app, b);
        String hash = sourceHash(src);
        CleanResult res = new CleanResult();
        res.chapters = src.chapters.size();
        res.model = cfg == null ? "" : (cfg.model == null ? "" : cfg.model.trim());

        // Reuse a matching clean manuscript (content hash unchanged).
        File clean = cleanFile(app, b.id);
        if (clean != null && clean.isFile() && clean.length() > 0) {
            try {
                JSONObject old = new JSONObject(Library.readText(clean));
                if (hash.equals(old.optString("sourceHash", ""))) {
                    res.reused = true;
                    res.chunks = old.optInt("chunks", 0);
                    res.fallbackChunks = old.optInt("fallbackChunks", 0);
                    res.cleanedChars = old.optInt("chars", 0);
                    List<Characters.CharacterInfo> cs = Characters.load(app, b.id);
                    res.characters = cs == null ? 0 : cs.size();
                    res.charactersAi = old.optBoolean("charactersAi", false);
                    if (progress != null) {
                        progress.onProgress("done", res.chapters, res.chapters);
                    }
                    return res;
                }
            } catch (Throwable ignored) {
            }
        }

        boolean llmOk = cfg != null && cfg.ok();
        List<BookParser.Chapter> done = loadProgress(app, b.id, hash);
        int startChapter = done.size();
        int totalChapters = src.chapters.size();
        List<BookParser.Chapter> out = new ArrayList<>(done);
        int chunks = 0;
        int fallbackChunks = 0;

        for (int ci = 0; ci < totalChapters; ci++) {
            BookParser.Chapter ch = src.chapters.get(ci);
            if (ci < startChapter) {
                // already restored from progress file; count its chunks conservatively
                chunks += Math.max(1, (int) Math.ceil((ch.text == null ? 0 : ch.text.length()) / (double) CHUNK_CHARS));
                continue;
            }
            String raw = ch.text == null ? "" : ch.text;
            List<String> parts = splitChunks(raw, CHUNK_CHARS);
            StringBuilder sb = new StringBuilder();
            for (int pi = 0; pi < parts.size(); pi++) {
                String part = parts.get(pi);
                String polished = null;
                if (llmOk && part.trim().length() > 0) {
                    try {
                        polished = polishChunk(cfg, part);
                    } catch (Throwable ignored) {
                        polished = null;
                    }
                }
                if (polished == null || polished.trim().length() == 0
                        || polished.trim().length() < Math.max(24, part.trim().length() * 0.45)) {
                    // local rule fallback: keep all content, normalise spacing & add paragraph breaks
                    polished = localPolish(part);
                    fallbackChunks++;
                }
                chunks++;
                if (sb.length() > 0) {
                    sb.append("\n\n");
                }
                sb.append(polished.trim());
            }
            BookParser.Chapter nc = new BookParser.Chapter();
            nc.title = ch.title == null ? "" : ch.title;
            nc.text = sb.toString().trim();
            out.add(nc);
            saveProgress(app, b.id, hash, out);
            if (progress != null) {
                progress.onProgress("clean", ci + 1, totalChapters);
            }
        }

        // Character recognition on the cleaned manuscript (first ~60k chars, spread over chapters if needed).
        if (progress != null) {
            progress.onProgress("characters", totalChapters, totalChapters);
        }
        String sample = sampleForCharacters(out, 60000);
        List<Characters.CharacterInfo> cs = null;
        boolean csAi = false;
        if (llmOk) {
            try {
                cs = LlmClient.extractCharacters(cfg, sample);
                csAi = cs != null && !cs.isEmpty();
            } catch (Throwable ignored) {
                cs = null;
            }
        }
        if (cs == null || cs.isEmpty()) {
            cs = Characters.extract(sample);
            csAi = false;
        }
        if (cs != null && !cs.isEmpty()) {
            Characters.fillGenders(cs, sample);
            Characters.save(app, b.id, cs);
        }
        res.characters = cs == null ? 0 : cs.size();
        res.charactersAi = csAi;

        int chars = 0;
        for (BookParser.Chapter ch : out) {
            chars += ch.text == null ? 0 : ch.text.length();
        }
        res.chunks = chunks;
        res.fallbackChunks = fallbackChunks;
        res.cleanedChars = chars;

        JSONObject root = new JSONObject();
        root.put("version", 1);
        root.put("sourceHash", hash);
        root.put("title", b.title == null ? "" : b.title);
        root.put("author", b.author == null ? "" : b.author);
        root.put("model", res.model);
        root.put("createdAt", System.currentTimeMillis());
        root.put("chaptersCount", out.size());
        root.put("chars", chars);
        root.put("chunks", chunks);
        root.put("fallbackChunks", fallbackChunks);
        root.put("charactersAi", csAi);
        JSONArray arr = new JSONArray();
        for (BookParser.Chapter ch : out) {
            JSONObject o = new JSONObject();
            o.put("title", ch.title == null ? "" : ch.title);
            o.put("text", ch.text == null ? "" : ch.text);
            arr.put(o);
        }
        root.put("chapters", arr);

        File dir = Library.bookDir(app, b.id);
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        File tmp = new File(dir, CLEAN_FILE + ".tmp");
        Library.writeText(tmp, root.toString());
        if (clean == null) {
            clean = cleanFile(app, b.id);
        }
        if (clean.exists()) {
            //noinspection ResultOfMethodCallIgnored
            clean.delete();
        }
        if (!tmp.renameTo(clean)) {
            Library.writeText(clean, root.toString());
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
        File pf = progressFile(app, b.id);
        if (pf.exists()) {
            //noinspection ResultOfMethodCallIgnored
            pf.delete();
        }
        if (progress != null) {
            progress.onProgress("done", totalChapters, totalChapters);
        }
        return res;
    }

    private static String polishChunk(LlmClient.LlmConfig cfg, String part) throws Exception {
        String sys = "你是中文出版级书稿排版编辑。只输出整理后的正文，不要解释、不要 Markdown、不要标题、不要输出任何前后缀。";
        String user = "请对下面这段书稿做排版与段落整理：\n"
                + "1. 删除乱码、页码、OCR 噪声、重复空行、多余空格和网页残留符号；\n"
                + "2. 按语义把挤在一起的长段拆成自然段，每个自然段独立换行；对话尽量独立成段；\n"
                + "3. 保留全部原文内容、人名、对话和标点，不缩写、不改写、不翻译、不总结、不补充；\n"
                + "4. 只输出整理后的正文，不要添加标题或说明。\n\n书稿片段：\n" + part;
        int maxTokens = Math.max(1200, Math.min(6500, part.length() * 2 + 200));
        String reply = LlmClient.chat(cfg, sys, user, maxTokens, 0.15);
        String s = reply == null ? "" : reply.trim();
        if (s.startsWith("```")) {
            int nl = s.indexOf('\n');
            if (nl >= 0) {
                s = s.substring(nl + 1);
            }
            if (s.endsWith("```")) {
                s = s.substring(0, s.length() - 3);
            }
        }
        s = s.replace("\r\n", "\n").replace('\r', '\n').trim();
        return s;
    }

    /** Local fallback: normalise whitespace and break very long single-line paragraphs at sentence boundaries. */
    public static String localPolish(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.replace("\r\n", "\n").replace('\r', '\n')
                .replace('\u00A0', ' ').replace('\u3000', ' ')
                .replaceAll("[ \\t]+", " ");
        String[] lines = s.split("\n", -1);
        StringBuilder out = new StringBuilder();
        for (String line : lines) {
            String t = line.trim();
            if (t.length() == 0) {
                if (out.length() > 0 && !out.toString().endsWith("\n\n")) {
                    out.append('\n');
                }
                continue;
            }
            if (t.length() > 180 && t.contains("。")) {
                // break long run-on lines into readable paragraphs (keeps every character)
                StringBuilder seg = new StringBuilder();
                int count = 0;
                for (int i = 0; i < t.length(); i++) {
                    char ch = t.charAt(i);
                    seg.append(ch);
                    if (ch == '。' || ch == '！' || ch == '？' || ch == '；' || ch == '”' || ch == '…') {
                        count++;
                        if (count >= 2 || seg.length() >= 110) {
                            if (i + 1 < t.length()) {
                                seg.append('\n');
                            }
                            count = 0;
                        }
                    }
                }
                out.append(seg);
            } else {
                out.append(t);
            }
            out.append('\n');
        }
        String r = out.toString().replaceAll("\\n{3,}", "\n\n").trim();
        return r;
    }

    private static List<String> splitChunks(String text, int size) {
        List<String> out = new ArrayList<>();
        if (text == null || text.length() == 0) {
            out.add("");
            return out;
        }
        String remaining = text;
        while (remaining.length() > size) {
            int cut = remaining.lastIndexOf('\n', size);
            if (cut < size * 3 / 5) {
                cut = -1;
                for (int i = size; i > size * 3 / 5; i--) {
                    char ch = remaining.charAt(i - 1);
                    if (ch == '。' || ch == '！' || ch == '？' || ch == '\n' || ch == '.' || ch == '!' || ch == '?') {
                        cut = i;
                        break;
                    }
                }
            }
            if (cut <= 0) {
                cut = size;
            }
            out.add(remaining.substring(0, cut));
            remaining = remaining.substring(cut);
        }
        if (remaining.length() > 0) {
            out.add(remaining);
        }
        if (out.isEmpty()) {
            out.add("");
        }
        return out;
    }

    private static String sampleForCharacters(List<BookParser.Chapter> chapters, int maxChars) {
        StringBuilder sb = new StringBuilder();
        for (BookParser.Chapter ch : chapters) {
            if (sb.length() >= maxChars) {
                break;
            }
            if (sb.length() > 0) {
                sb.append('\n');
            }
            String t = ch.text == null ? "" : ch.text;
            int room = maxChars - sb.length();
            sb.append(t.length() > room ? t.substring(0, room) : t);
        }
        return sb.toString();
    }

    // ---------------------------------------------------------------- progress (resume)

    private static List<BookParser.Chapter> loadProgress(Context c, String bookId, String hash) {
        List<BookParser.Chapter> out = new ArrayList<>();
        try {
            File f = progressFile(c, bookId);
            if (!f.isFile()) {
                return out;
            }
            JSONObject o = new JSONObject(Library.readText(f));
            if (!hash.equals(o.optString("sourceHash", ""))) {
                return out;
            }
            JSONArray arr = o.optJSONArray("chapters");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject x = arr.optJSONObject(i);
                    if (x == null) {
                        continue;
                    }
                    BookParser.Chapter ch = new BookParser.Chapter();
                    ch.title = x.optString("title", "");
                    ch.text = x.optString("text", "");
                    out.add(ch);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static void saveProgress(Context c, String bookId, String hash, List<BookParser.Chapter> chapters) {
        try {
            JSONObject root = new JSONObject();
            root.put("sourceHash", hash);
            JSONArray arr = new JSONArray();
            for (BookParser.Chapter ch : chapters) {
                JSONObject x = new JSONObject();
                x.put("title", ch.title == null ? "" : ch.title);
                x.put("text", ch.text == null ? "" : ch.text);
                arr.put(x);
            }
            root.put("chapters", arr);
            Library.writeText(progressFile(c, bookId), root.toString());
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------------- single-purpose character recognition

    /** Re-run only character recognition (uses the cleaned manuscript when present, else the source). */
    public static CleanResult recognizeOnly(Context c, Library.Book b, LlmClient.LlmConfig cfg) throws Exception {
        LlmClient.bind(c);
        Context app = c.getApplicationContext();
        BookParser.BookContent bc = Library.parseBook(app, b);
        String sample = sampleForCharacters(bc.chapters, 60000);
        CleanResult res = new CleanResult();
        res.chapters = bc.chapters.size();
        List<Characters.CharacterInfo> cs = null;
        boolean ai = false;
        if (cfg != null && cfg.ok()) {
            try {
                cs = LlmClient.extractCharacters(cfg, sample);
                ai = cs != null && !cs.isEmpty();
            } catch (Throwable ignored) {
                cs = null;
            }
        }
        if (cs == null || cs.isEmpty()) {
            cs = Characters.extract(sample);
            ai = false;
        }
        if (cs != null && !cs.isEmpty()) {
            Characters.fillGenders(cs, sample);
            Characters.save(app, b.id, cs);
        }
        res.characters = cs == null ? 0 : cs.size();
        res.charactersAi = ai;
        res.cleanedChars = hasCleaned(app, b.id) ? 0 : sample.length();
        return res;
    }

    // ---------------------------------------------------------------- small helpers

    private static String fmtTokens(long n) {
        if (n >= 10000) {
            return String.format(java.util.Locale.US, "%.1f 万", n / 10000.0);
        }
        return String.valueOf(n);
    }

    private static String fmtPrice(float v) {
        if (Math.abs(v - Math.round(v)) < 0.0001f) {
            return String.valueOf(Math.round(v));
        }
        return String.format(java.util.Locale.US, "%.2f", v);
    }

    private static String fmtTime(long ms) {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.setTimeInMillis(ms);
        return String.format(java.util.Locale.US, "%04d-%02d-%02d %02d:%02d",
                cal.get(java.util.Calendar.YEAR), cal.get(java.util.Calendar.MONTH) + 1,
                cal.get(java.util.Calendar.DAY_OF_MONTH), cal.get(java.util.Calendar.HOUR_OF_DAY),
                cal.get(java.util.Calendar.MINUTE));
    }
}
