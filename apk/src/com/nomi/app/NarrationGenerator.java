package com.nomi.app;

import android.content.Context;

import com.nomi.app.Characters.CharacterInfo;
import com.nomi.app.ScriptBuilder.ChapterScript;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Turns a chapter into a playable ChapterScript.
 * Standard modes are instant; three-person / bedtime call the configured LLM per chunk and cache on disk.
 * Without an LLM (or if it fails) we fall back to the offline templates so playback never breaks.
 */
public final class NarrationGenerator {

    private NarrationGenerator() {
    }

    public static ChapterScript generate(Context c, Library.Book book, int chapterIdx, String mode,
                                         List<CharacterInfo> chars, LlmClient.LlmConfig llm) throws Exception {
        BookParser.BookContent bc = BookParser.parse(Library.sourceFile(c, book), book.format);
        if (chapterIdx < 0 || chapterIdx >= bc.chapters.size()) {
            throw new IllegalArgumentException("章节不存在：" + chapterIdx);
        }
        BookParser.Chapter ch = bc.chapters.get(chapterIdx);
        if (ScriptBuilder.MODE_READ.equals(mode) || ScriptBuilder.MODE_ROLE.equals(mode)) {
            if (llm != null && llm.ok()) {
                String sig = TtsProviders.md5("script-v4|" + mode + "|" + llm.signature());
                File cache = new File(Library.cacheDir(c, book.id), mode + "_" + chapterIdx + "_" + sig + ".json");
                if (cache.exists()) {
                    ChapterScript cached = ScriptBuilder.fromJson(Library.readText(cache));
                    if (cached != null && !cached.segs.isEmpty()) {
                        return cached;
                    }
                }
                ChapterScript cs = ScriptBuilder.buildStandard(ch, chars, mode);
                try {
                    LlmClient.annotateEmotions(llm, cs.segs, chars);
                    Library.writeText(cache, ScriptBuilder.toJson(cs));
                } catch (Throwable t) {
                    String msg = t.getMessage() == null ? t.toString() : t.getMessage();
                    if (msg.length() > 80) {
                        msg = msg.substring(0, 80) + "…";
                    }
                    cs.note = "AI 语气分析失败（" + msg + "），已使用本地语气";
                }
                return cs;
            }
            return ScriptBuilder.buildStandard(ch, chars, mode);
        }
        String sig = TtsProviders.md5("script-v3|" + mode + "|" + (llm == null ? "" : llm.signature()));
        File cache = new File(Library.cacheDir(c, book.id), mode + "_" + chapterIdx + "_" + sig + ".json");
        if (cache.exists()) {
            ChapterScript cached = ScriptBuilder.fromJson(Library.readText(cache));
            if (cached != null && !cached.segs.isEmpty()) {
                return cached;
            }
        }
        if (llm != null && llm.ok()) {
            try {
                ChapterScript cs = generateWithLlm(ch, chars, llm, mode);
                Library.writeText(cache, ScriptBuilder.toJson(cs));
                return cs;
            } catch (Throwable t) {
                ChapterScript fb = offline(ch, chars, mode);
                String msg = t.getMessage() == null ? t.toString() : t.getMessage();
                if (msg.length() > 80) {
                    msg = msg.substring(0, 80) + "…";
                }
                fb.note = "AI 改编失败（" + msg + "），已使用离线版本";
                return fb;
            }
        }
        return offline(ch, chars, mode);
    }

    private static ChapterScript offline(BookParser.Chapter ch, List<Characters.CharacterInfo> chars, String mode) {
        if (ScriptBuilder.MODE_THREE.equals(mode)) {
            return ScriptBuilder.buildThreeOffline(ch, chars);
        }
        return ScriptBuilder.buildBedtimeOffline(ch, chars);
    }

    private static ChapterScript generateWithLlm(BookParser.Chapter ch, List<Characters.CharacterInfo> chars,
                                                 LlmClient.LlmConfig llm, String mode) throws Exception {
        ChapterScript cs;
        if (ScriptBuilder.MODE_THREE.equals(mode)) {
            cs = new ChapterScript();
            cs.mode = mode;
            cs.title = ch.title == null ? "" : ch.title;
            String ttl = ch.title == null ? "" : ch.title.trim();
            cs.segs.add(new ScriptBuilder.Seg(Characters.NARRATOR, 0,
                    "这一章不照原文念，我们换一个旁观者的位置，把" + (ttl.length() > 0 ? "《" + ttl + "》里" : "") + "发生的事重新讲一遍。", "warm", true));
            List<String> chunks = chunk(ch.text, 620);
            int para = 1;
            for (String ck : chunks) {
                List<ScriptBuilder.Seg> segs = LlmClient.threePersonChunk(llm, ck, chars, para++);
                cs.segs.addAll(segs);
            }
            if (cs.segs.size() <= 1) {
                throw new IllegalStateException("AI 没有生成重述内容");
            }
            return cs;
        }
        cs = new ChapterScript();
        cs.mode = mode;
        cs.title = ch.title == null ? "" : ch.title;
        cs.segs.add(new ScriptBuilder.Seg(Characters.NARRATOR, 0,
                "晚安。下面这个故事，是根据原著温柔改编的，找一个舒服的姿势，慢慢听就好。", "warm", true));
        List<String> chunks = chunk(ch.text, 650);
        int para = 1;
        for (String ck : chunks) {
            String rewritten = LlmClient.bedtimeChunk(llm, ck);
            cs.segs.add(new ScriptBuilder.Seg(Characters.NARRATOR, para++, rewritten, "warm", true));
        }
        return cs;
    }

    /** Split chapter text into paragraph-aligned chunks of about maxLen chars. */
    static List<String> chunk(String text, int maxLen) {
        List<String> out = new ArrayList<>();
        String[] paras = text.split("\n+");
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
                // split the long paragraph at sentence boundaries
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
}
