package com.nomi.app;

import android.content.Context;

import com.nomi.app.Characters.CharacterInfo;
import com.nomi.app.ScriptBuilder.ChapterScript;

import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * v1.2 实时 AI 改编：
 * <ul>
 *   <li>不再一次性把整本书 / 整章交给大模型改造；改为把当前章拆成约 400 字左右的小块，播放到哪就实时改编到哪。</li>
 *   <li>每块结果按「模式 + 内容 + 模型配置」写入本机缓存目录 cache/ai，切回同一段或重播时直接命中缓存。</li>
 *   <li>播放线程只需等到第一块生成完成即可开播，其余块在后台预取；角色 / 声线切换会在开播前重新预取对应缓存。</li>
 *   <li>整理后的朗读文本属于隐私内容，只保存在本机缓存中，播放界面只展示当前正在朗读的句子。</li>
 * </ul>
 */
public final class NarrationGenerator {

    /** 扮演读书不支持的题材（一般文献 / 史料等）。 */
    public static class UnsupportedGenreException extends IOException {
        public final String genre;

        public UnsupportedGenreException(String genre) {
            super("「扮演读书」只适用于小说、史诗等有角色对白的叙事作品；本书被识别为「" + genre
                    + "」，不支持扮演读书模式。请改用「通读」「说书」或「哄睡故事」。");
            this.genre = genre;
        }
    }

    private static final int UNIT_CHARS = 420;
    private static final String PROMPT_VERSION = "v5";

    private NarrationGenerator() {
    }

    /** Returns true when at least one usable AI model is configured (multi-model list or legacy single). */
    public static boolean aiAvailable(Context c) {
        List<LlmClient.LlmConfig> models = Prefs.llmModels(c);
        if (models != null) {
            for (LlmClient.LlmConfig m : models) {
                if (m != null && m.ok()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String modelsSignature(Context c) {
        StringBuilder sb = new StringBuilder();
        List<LlmClient.LlmConfig> models = Prefs.llmModels(c);
        if (models != null) {
            for (LlmClient.LlmConfig m : models) {
                if (m != null && m.ok()) {
                    sb.append(m.baseUrl).append('|').append(m.model).append(';');
                }
            }
        }
        if (sb.length() == 0) {
            sb.append("offline");
        }
        return sb.toString();
    }

    private static File genreCacheFile(Context c, String bookId) {
        return new File(CacheManager.aiDir(c, bookId), "genre_" + bookId + ".json");
    }

    /** Cached genre of the book (used by playback voice casting and 扮演读书 gating). */
    public static String cachedGenre(Context c, String bookId) {
        try {
            File f = genreCacheFile(c, bookId);
            if (f.isFile()) {
                JSONObject o = new JSONObject(Library.readText(f));
                String g = o.optString("genre", "");
                if (g.length() > 0) {
                    return g;
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    /** Resolve the genre: cached value first, then AI classification (when configured), then local heuristic. */
    public static String resolveGenre(Context c, Library.Book book, BookParser.BookContent bc) {
        String g = cachedGenre(c, book.id);
        if (g.length() > 0) {
            return g;
        }
        StringBuilder sample = new StringBuilder();
        for (int i = 0; i < bc.chapters.size() && sample.length() < 2600; i++) {
            BookParser.Chapter ch = bc.chapters.get(i);
            if (ch != null && ch.text != null) {
                sample.append(ch.text).append('\n');
            }
        }
        String text = sample.toString();
        if (aiAvailable(c)) {
            try {
                LlmClient.bind(c);
                g = LlmClient.classifyGenre(c, text);
            } catch (Throwable ignored) {
                g = "";
            }
        }
        if (g == null || g.length() == 0) {
            g = LlmClient.guessGenre(text);
        }
        try {
            JSONObject o = new JSONObject();
            o.put("genre", g);
            Library.writeText(genreCacheFile(c, book.id), o.toString());
        } catch (Throwable ignored) {
        }
        return g;
    }

    /** Streaming chapter generator: appends real-time adapted segments while playback is running. */
    public static final class Stream {
        public final ChapterScript script = new ChapterScript();
        public final String mode;
        public final String genre;
        final Context app;
        final String bookId;
        final int chapterIdx;
        final List<CharacterInfo> chars;
        final List<String> units = new ArrayList<>();
        final List<Integer> unitParas = new ArrayList<>();
        final boolean ai;
        /** v1.2.0+: 「翻译听」小开关（对原文 AI 朗读时生效，不是独立朗读模式）。 */
        final boolean translate;
        final String cacheSig;
        int nextUnit = 0;
        String lastNote = "";
        String lastTail = "";

        Stream(Context c, String bookId, int chapterIdx, String mode, List<CharacterInfo> chars, String genre) {
            this.app = c.getApplicationContext();
            this.bookId = bookId;
            this.chapterIdx = chapterIdx;
            this.mode = mode;
            this.chars = chars == null ? new ArrayList<CharacterInfo>() : chars;
            this.genre = genre == null ? "" : genre;
            this.ai = aiAvailable(c);
            Library.Book tb = Library.get(this.app, bookId);
            // AI 哄睡对话资产已锁定哄睡故事且本身为中文对话，不叠加翻译听
            this.translate = this.ai && Prefs.translateListen(c) && !Library.isChatBook(tb);
            // 翻译开关纳入缓存签名：同一模式开启 / 关闭翻译听分别缓存，互不覆盖。
            this.cacheSig = TtsProviders.md5(PROMPT_VERSION + "|" + mode + "|tl=" + (this.translate ? "1" : "0") + "|" + modelsSignature(c));
            this.script.mode = mode;
        }

        public synchronized boolean hasMore() {
            return nextUnit < units.size();
        }

        public synchronized int totalUnits() {
            return units.size();
        }

        public synchronized int generatedUnits() {
            return nextUnit;
        }

        public synchronized String lastNote() {
            return lastNote == null ? "" : lastNote;
        }

        private File unitCache(int idx) {
            String key = TtsProviders.md5(mode + "|" + cacheSig + "|" + units.get(idx));
            return new File(new File(CacheManager.aiDir(app, bookId), mode), "u_" + chapterIdx + "_" + key + ".json");
        }

        /**
         * Generate up to {@code maxUnits} next units, appending their segments to {@link #script}.
         * Blocking — call on a background thread. Returns number of newly appended segments.
         */
        public synchronized int generateNext(int maxUnits) {
            int added = 0;
            for (int k = 0; k < maxUnits && nextUnit < units.size(); k++) {
                int u = nextUnit;
                String unit = units.get(u);
                int paraBase = unitParas.get(u);
                List<ScriptBuilder.Seg> segs = null;
                File cache = unitCache(u);
                if (cache.isFile()) {
                    ChapterScript cached = ScriptBuilder.fromJson(Library.readText(cache));
                    if (cached != null && !cached.segs.isEmpty()) {
                        segs = cached.segs;
                    }
                }
                if (segs == null) {
                    segs = produceUnit(unit, paraBase);
                    try {
                        ChapterScript wrap = new ChapterScript();
                        wrap.mode = mode;
                        wrap.segs = new java.util.concurrent.CopyOnWriteArrayList<>(segs);
                        Library.writeText(cache, ScriptBuilder.toJson(wrap));
                    } catch (Throwable ignored) {
                    }
                    CacheManager.enforceCap(app, bookId, Prefs.cacheMaxMb(app));
                } else {
                    try {
                        cache.setLastModified(System.currentTimeMillis());
                    } catch (Throwable ignored) {
                    }
                }
                for (int i = 0; i < segs.size(); i++) {
                    ScriptBuilder.Seg s = segs.get(i);
                    if (s == null || s.text == null || s.text.trim().length() == 0) {
                        continue;
                    }
                    if (s.para == 0) {
                        s.para = paraBase;
                    }
                    if (i == 0) {
                        s.newPara = true;
                    }
                    script.segs.add(s);
                    added++;
                }
                nextUnit = u + 1;
            }
            return added;
        }

        private List<ScriptBuilder.Seg> produceUnit(String unit, int paraBase) {
            BookParser.Chapter ch = new BookParser.Chapter();
            ch.title = script.title == null ? "" : script.title;
            ch.text = unit;
            if (!ai) {
                return offlineUnit(ch, paraBase);
            }
            try {
                LlmClient.bind(app);
                // 「翻译听」小开关：在原文 AI 朗读 / 改编前先按预读窗口把外文翻译成自然中文；
                // 之后的通读整理、扮演读书分轨、说书、哄睡故事都基于译文处理，失败则本段回退原文。
                if (translate) {
                    try {
                        String zh = LlmClient.translateChunk(app, unit);
                        if (zh != null && zh.trim().length() > 0) {
                            ch.text = zh.trim();
                        }
                    } catch (Throwable tt) {
                        String em = tt.getMessage() == null ? tt.toString() : tt.getMessage();
                        if (em.length() > 60) {
                            em = em.substring(0, 60) + "…";
                        }
                        lastNote = "AI 实时翻译暂时失败（" + em + "），当前段按原文处理，下一段会继续尝试翻译";
                    }
                }
                String src = ch.text == null ? unit : ch.text;
                if (ScriptBuilder.MODE_READ.equals(mode)) {
                    if (translate) {
                        // 译文已是通顺中文：直接按句切分为朗读段，避免二次改写改变专名 / 语气
                        List<ScriptBuilder.Seg> segs = splitTranslated(src, paraBase);
                        if (!segs.isEmpty()) {
                            return segs;
                        }
                    }
                    String clean = LlmClient.cleanChunk(app, src);
                    ch.text = clean;
                    List<ScriptBuilder.Seg> segs = ScriptBuilder.buildStandard(ch, chars, mode).segs;
                    for (ScriptBuilder.Seg s : segs) {
                        s.para = paraBase;
                    }
                    if (segs.isEmpty()) {
                        throw new IOException("空整理结果");
                    }
                    return segs;
                }
                if (ScriptBuilder.MODE_ROLE.equals(mode)) {
                    List<ScriptBuilder.Seg> segs = LlmClient.roleChunk(app, src, chars, paraBase);
                    return segs;
                }
                if (ScriptBuilder.MODE_THREE.equals(mode)) {
                    return LlmClient.shuokeChunk(app, src, chars, paraBase);
                }
                if (ScriptBuilder.MODE_BEDTIME.equals(mode)) {
                    String rewritten = LlmClient.bedtimeChunk(app, src, lastTail);
                    lastTail = rewritten.length() > 60 ? rewritten.substring(rewritten.length() - 60) : rewritten;
                    return splitBedtime(rewritten, paraBase);
                }
                if (ScriptBuilder.MODE_TRANSLATE.equals(mode)) {
                    // 兼容旧缓存 / 旧调用：内部值直接按翻译处理
                    String translated = translate ? src : LlmClient.translateChunk(app, unit);
                    List<ScriptBuilder.Seg> segs = splitTranslated(translated, paraBase);
                    if (segs.isEmpty()) {
                        throw new IOException("空翻译结果");
                    }
                    return segs;
                }
            } catch (Throwable t) {
                String msg = t.getMessage() == null ? t.toString() : t.getMessage();
                if (msg.length() > 80) {
                    msg = msg.substring(0, 80) + "…";
                }
                lastNote = "AI 实时处理暂时失败（" + msg + "），当前段已自动使用离线版本，下一段会继续尝试 AI";
            }
            return offlineUnit(ch, paraBase);
        }

        private List<ScriptBuilder.Seg> offlineUnit(BookParser.Chapter ch, int paraBase) {
            List<ScriptBuilder.Seg> segs;
            if (ScriptBuilder.MODE_THREE.equals(mode)) {
                segs = ScriptBuilder.buildThreeOffline(ch, chars).segs;
            } else if (ScriptBuilder.MODE_BEDTIME.equals(mode)) {
                segs = ScriptBuilder.buildBedtimeOffline(ch, chars).segs;
            } else {
                segs = ScriptBuilder.buildStandard(ch, chars, mode).segs;
            }
            for (ScriptBuilder.Seg s : segs) {
                s.para = paraBase;
            }
            return segs;
        }
    }

    /** 把整段译文按段落与句末标点切成朗读小段；声线走通读/中文旁白。 */
    private static List<ScriptBuilder.Seg> splitTranslated(String text, int paraBase) {
        List<ScriptBuilder.Seg> out = new ArrayList<>();
        if (text == null) {
            return out;
        }
        String[] paras = text.split("\\n+");
        int p = paraBase;
        for (String para : paras) {
            String t = para.trim();
            if (t.length() == 0) {
                continue;
            }
            StringBuilder cur = new StringBuilder();
            boolean first = true;
            for (int i = 0; i < t.length(); i++) {
                char ch = t.charAt(i);
                cur.append(ch);
                boolean end = ch == '。' || ch == '！' || ch == '？' || ch == '!' || ch == '?' || ch == '…' || ch == '；';
                if (end && cur.length() >= 14) {
                    out.add(new ScriptBuilder.Seg(Characters.NARRATOR, p, cur.toString().trim(), "neutral", first));
                    first = false;
                    cur.setLength(0);
                }
            }
            if (cur.length() > 0) {
                String tail = cur.toString().trim();
                if (tail.length() > 0) {
                    out.add(new ScriptBuilder.Seg(Characters.NARRATOR, p, tail, "neutral", first));
                }
            }
            p++;
        }
        return out;
    }

    private static List<ScriptBuilder.Seg> splitBedtime(String text, int paraBase) {
        List<ScriptBuilder.Seg> out = new ArrayList<>();
        String[] paras = text.split("\\n+");
        int p = paraBase;
        for (String para : paras) {
            String t = para.trim();
            if (t.length() == 0) {
                continue;
            }
            StringBuilder cur = new StringBuilder();
            boolean first = true;
            for (int i = 0; i < t.length(); i++) {
                char ch = t.charAt(i);
                cur.append(ch);
                boolean end = ch == '。' || ch == '！' || ch == '？' || ch == '!' || ch == '?' || ch == '…';
                if (end && cur.length() >= 14) {
                    out.add(new ScriptBuilder.Seg(Characters.NARRATOR, p, cur.toString().trim(), "warm", first));
                    first = false;
                    cur.setLength(0);
                }
            }
            if (cur.length() > 0) {
                String tail = cur.toString().trim();
                if (tail.length() > 0) {
                    out.add(new ScriptBuilder.Seg(Characters.NARRATOR, p, tail, "warm", first));
                }
            }
            p++;
        }
        return out;
    }

    /**
     * Open a realtime stream for one chapter. For offline modes the whole script is produced immediately
     * (instant); for AI modes only the plan is built here, and callers pull units via {@link Stream#generateNext}.
     * In 扮演读书 mode, unsupported genres throw {@link UnsupportedGenreException} before any AI rewrite.
     */
    public static Stream open(Context c, Library.Book book, BookParser.BookContent bc, int chapterIdx,
                              String mode, List<CharacterInfo> chars) throws Exception {
        if (chapterIdx < 0 || chapterIdx >= bc.chapters.size()) {
            throw new IllegalArgumentException("章节不存在：" + chapterIdx);
        }
        mode = ScriptBuilder.normalizeMode(mode);
        BookParser.Chapter ch = bc.chapters.get(chapterIdx);
        String genre = resolveGenre(c, book, bc);
        if (ScriptBuilder.MODE_ROLE.equals(mode) && !LlmClient.roleSupported(genre)) {
            throw new UnsupportedGenreException(genre);
        }
        Stream st = new Stream(c, book.id, chapterIdx, mode, chars, genre);
        st.script.title = ch.title == null ? "" : ch.title;
        String text = ch.text == null ? "" : ch.text;

        // Role mode legally requires AI-organized manuscript (乱码整理 + 人物/旁白分轨).
        if (ScriptBuilder.MODE_ROLE.equals(mode) && !st.ai) {
            throw new IOException("「扮演读书」需要通过 AI 整理角色与旁白，请先在「设置 → 高级与开发者」配置可用的 AI 模型");
        }

        if (!st.ai) {
            // Offline: produce the complete fallback script immediately (no AI, no blocking network).
            List<ScriptBuilder.Seg> all;
            if (ScriptBuilder.MODE_THREE.equals(mode)) {
                all = ScriptBuilder.buildThreeOffline(ch, chars).segs;
            } else if (ScriptBuilder.MODE_BEDTIME.equals(mode)) {
                all = ScriptBuilder.buildBedtimeOffline(ch, chars).segs;
            } else {
                all = ScriptBuilder.buildStandard(ch, chars, mode).segs;
            }
            st.script.segs.addAll(all);
            if (ScriptBuilder.MODE_TRANSLATE.equals(mode)) {
                st.script.note = "未配置 AI 时无法翻译外文，当前回退为原文朗读；配置 AI 后请重新选择「翻译听」";
            } else {
                st.script.note = ScriptBuilder.MODE_READ.equals(mode) || ScriptBuilder.MODE_ROLE.equals(mode)
                        ? "" : "未配置 AI 时使用离线模板；配置 AI 后将在播放时按当前段实时改编";
            }
            return st;
        }

        // AI available: plan paragraph-aligned small units for realtime adaptation / caching.
        List<String> parts = splitUnits(text, UNIT_CHARS);
        int paraBase = 1;
        for (String part : parts) {
            st.units.add(part);
            st.unitParas.add(paraBase);
            paraBase += 1 + countNewlines(part);
        }
        if (st.units.isEmpty()) {
            st.units.add(text);
            st.unitParas.add(1);
        }
        return st;
    }

    private static int countNewlines(String s) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == '\n') {
                n++;
            }
        }
        return Math.max(1, n);
    }

    /** Split chapter into paragraph-aligned units around maxLen chars. */
    static List<String> splitUnits(String text, int maxLen) {
        List<String> out = new ArrayList<>();
        if (text == null) {
            return out;
        }
        String[] paras = text.split("\\n+");
        StringBuilder cur = new StringBuilder();
        for (String para : paras) {
            String p = para.trim();
            if (p.length() == 0) {
                continue;
            }
            if (p.length() > maxLen) {
                if (cur.length() > 0) {
                    out.add(cur.toString());
                    cur.setLength(0);
                }
                int start = 0;
                for (int i = 0; i < p.length(); i++) {
                    char ch = p.charAt(i);
                    boolean end = ch == '\u3002' || ch == '\uFF01' || ch == '\uFF1F' || ch == '!' || ch == '?' || ch == '\u2026';
                    if ((end && i - start + 1 >= maxLen / 2) || i - start + 1 >= maxLen) {
                        out.add(p.substring(start, i + 1).trim());
                        start = i + 1;
                    }
                }
                if (start < p.length()) {
                    String tail = p.substring(start).trim();
                    if (tail.length() > 0) {
                        out.add(tail);
                    }
                }
                continue;
            }
            if (cur.length() > 0 && cur.length() + p.length() > maxLen) {
                out.add(cur.toString());
                cur.setLength(0);
            }
            if (cur.length() > 0) {
                cur.append('\n');
            }
            cur.append(p);
        }
        if (cur.length() > 0) {
            out.add(cur.toString());
        }
        return out;
    }

    /** Progress callback for full-book organizing (one callback per completed chapter). */
    public interface OrganizeProgress {
        void onProgress(int chapterDone, int totalChapters);
    }

    /** Optional pause / stop controller for background full-book organizing. */
    public interface OrganizeControl {
        boolean isPaused();

        boolean isStopped();
    }

    /**
     * 「选择书籍并整理全书」：按所选朗读模式的规则逐章生成并写入本机 AI 改编缓存。
     * 整理结果只存在于 cache/ai 中（隐私文本不写回原书），之后播放到对应章节会直接命中缓存。
     * 扮演读书遇到不适用题材时抛出 {@link UnsupportedGenreException}。
     */
    public static int organizeBook(Context c, Library.Book book, BookParser.BookContent bc, String mode,
                                   List<CharacterInfo> chars, OrganizeProgress progress) throws Exception {
        return organizeBook(c, book, bc, mode, chars, progress, null);
    }

    public static int organizeBook(Context c, Library.Book book, BookParser.BookContent bc, String mode,
                                   List<CharacterInfo> chars, OrganizeProgress progress, OrganizeControl ctrl) throws Exception {
        String m = ScriptBuilder.normalizeMode(mode);
        if (bc == null || bc.chapters == null || bc.chapters.isEmpty()) {
            throw new IOException("这本书没有可整理的章节");
        }
        List<CharacterInfo> cs = chars == null ? new ArrayList<CharacterInfo>() : chars;
        int total = bc.chapters.size();
        int totalUnits = 0;
        for (int i = 0; i < total; i++) {
            if (ctrl != null) {
                while (ctrl.isPaused() && !ctrl.isStopped()) {
                    try {
                        Thread.sleep(200L);
                    } catch (InterruptedException ie) {
                        break;
                    }
                }
                if (ctrl.isStopped()) {
                    break;
                }
            }
            Stream st = open(c, book, bc, i, m, cs);
            while (st.hasMore()) {
                if (ctrl != null) {
                    while (ctrl.isPaused() && !ctrl.isStopped()) {
                        try {
                            Thread.sleep(200L);
                        } catch (InterruptedException ie) {
                            break;
                        }
                    }
                    if (ctrl.isStopped()) {
                        break;
                    }
                }
                st.generateNext(2);
                totalUnits++;
            }
            if (ctrl != null && ctrl.isStopped()) {
                break;
            }
            if (progress != null) {
                progress.onProgress(i + 1, total);
            }
        }
        return totalUnits;
    }

    /** Convenience for callers that need the complete script synchronously (e.g. 全书整理 / 预览). */
    public static ChapterScript generate(Context c, Library.Book book, int chapterIdx, String mode,
                                         List<CharacterInfo> chars, LlmClient.LlmConfig llm) throws Exception {
        BookParser.BookContent bc = Library.parseBook(c, book);
        Stream st = open(c, book, bc, chapterIdx, mode, chars);
        while (st.hasMore()) {
            st.generateNext(1);
        }
        return st.script;
    }
}
