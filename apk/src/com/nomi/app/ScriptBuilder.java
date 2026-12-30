package com.nomi.app;

import org.json.JSONArray;
import org.json.JSONObject;

import com.nomi.app.Characters.CharacterInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;

/** Builds a chapter "script": ordered speech segments with speaker / emotion / paragraph info. */
public final class ScriptBuilder {

    public static final String MODE_READ = "read";
    public static final String MODE_ROLE = "role";
    public static final String MODE_THREE = "three";
    public static final String MODE_BEDTIME = "bedtime";
    /** 旧版内部值（兼容历史缓存）；「翻译听」现为原文 AI 朗读时的独立小开关（Prefs.translateListen），不再作为朗读模式卡片。 */
    public static final String MODE_TRANSLATE = "translate";

    public static final String[] MODES = {MODE_READ, MODE_ROLE, MODE_THREE, MODE_BEDTIME};
    public static final String[] MODE_LABELS = {"通读", "扮演读书", "说书", "哄睡故事"};

    public static class Seg {
        public int speaker = Characters.NARRATOR;
        public int para = 0;
        public String text = "";
        public String emotion = "neutral";
        public boolean newPara = false;

        public Seg() {
        }

        public Seg(int speaker, int para, String text, String emotion, boolean newPara) {
            this.speaker = speaker;
            this.para = para;
            this.text = text;
            this.emotion = emotion;
            this.newPara = newPara;
        }

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("speaker", speaker);
            o.put("para", para);
            o.put("text", text);
            o.put("emotion", emotion);
            o.put("newPara", newPara);
            return o;
        }

        static Seg fromJson(JSONObject o) {
            Seg s = new Seg();
            s.speaker = o.optInt("speaker", 0);
            s.para = o.optInt("para", 0);
            s.text = o.optString("text");
            s.emotion = o.optString("emotion", "neutral");
            s.newPara = o.optBoolean("newPara", false);
            return s;
        }
    }

    public static class ChapterScript {
        public String mode = MODE_READ;
        public String title = "";
        public String note = "";
        /** CopyOnWriteArrayList: v1.2 实时改编会在后台线程继续追加后续段落。 */
        public List<Seg> segs = new java.util.concurrent.CopyOnWriteArrayList<>();
    }

    private ScriptBuilder() {
    }

    public static String modeLabel(String mode) {
        for (int i = 0; i < MODES.length; i++) {
            if (MODES[i].equals(mode)) {
                return MODE_LABELS[i];
            }
        }
        return "通读";
    }

    public static String modeHint(String mode) {
        if (MODE_ROLE.equals(mode)) {
            return "AI 高精度区分旁白与人物，按性格/成长/阶段推断声线；系统 TTS 不可用";
        }
        if (MODE_THREE.equals(mode)) {
            return "AI 实时改编为说书文，节奏鲜明、抑扬顿挫，适配说书声线";
        }
        if (MODE_BEDTIME.equals(mode)) {
            return "AI 基于原文温柔改编，融入磨耳朵与睡前心理引导";
        }
        if (MODE_TRANSLATE.equals(mode)) {
            return "原文朗读时的小开关：按预读窗口把外文实时翻译为自然中文，并自动匹配中文声线";
        }
        return "单一选定声线有节奏、有感情地连贯朗读，支持所有引擎";
    }

    /** 说书模式（原「三人解说」）兼容旧缓存/角色 id 的映射。 */
    public static String normalizeMode(String mode) {
        if (mode == null || mode.length() == 0) {
            return MODE_READ;
        }
        if ("shuoke".equals(mode) || "story".equals(mode)) {
            return MODE_THREE;
        }
        if ("translation".equals(mode) || "translate_listen".equals(mode) || MODE_TRANSLATE.equals(mode)) {
            // 旧版把翻译听当作独立模式保存过：迁移回「通读」，翻译由开关 Prefs.translateListen 控制
            return MODE_READ;
        }
        return mode;
    }

    // ------------------------------------------------------------------ standard (read / role)

    public static ChapterScript buildStandard(BookParser.Chapter chapter, List<CharacterInfo> chars, String mode) {
        ChapterScript cs = new ChapterScript();
        cs.mode = mode;
        cs.title = chapter.title == null ? "" : chapter.title;
        List<Seg> raw = new ArrayList<>();
        String text = chapter.text == null ? "" : chapter.text;
        // Characters may not have been extracted yet (or the book has no characters.json): fall back to
        // rule-based extraction over this chapter, then to a light "name + speech verb" frequency scan.
        List<CharacterInfo> cs2 = chars;
        if (cs2 == null || cs2.isEmpty()) {
            cs2 = Characters.extract(text);
        }
        if (cs2.isEmpty()) {
            cs2 = fallbackNames(text);
        }
        Ctx ctx = new Ctx(cs2);
        String[] paras = text.split("\n+");
        int pidx = 0;
        for (String para : paras) {
            String p = para.trim();
            if (p.length() == 0) {
                continue;
            }
            parseParagraph(p, pidx, cs2, ctx, raw);
            pidx++;
        }
        cs.segs = splitLong(raw);
        return cs;
    }

    /** Per-chapter dialogue state: remembers who spoke last so unlabelled dialogue can alternate A/B. */
    private static final class Ctx {
        final List<CharacterInfo> chars;
        int lastSpeaker = Characters.UNKNOWN;
        int lastQuote = Characters.UNKNOWN;
        int prevQuote = Characters.UNKNOWN;

        Ctx(List<CharacterInfo> chars) {
            this.chars = chars == null ? new ArrayList<CharacterInfo>() : chars;
        }

        void noteQuote(int sp) {
            if (sp > 0) {
                if (sp != lastQuote) {
                    if (lastQuote > 0) {
                        prevQuote = lastQuote;
                    }
                    lastQuote = sp;
                }
                lastSpeaker = sp;
            }
        }

        /** A/B alternation for unlabelled dialogue once at least two distinct speakers were seen. */
        int alternate() {
            if (lastQuote > 0 && prevQuote > 0 && prevQuote != lastQuote) {
                return prevQuote;
            }
            return Characters.UNKNOWN;
        }
    }

    /** Opening quote -> matching closing quote; 0 when the char is not an opening quote. */
    private static char closeFor(char open) {
        switch (open) {
            case '\u201C':
                return '\u201D';
            case '\u300C':
                return '\u300D';
            case '\u300E':
                return '\u300F';
            case '\u2018':
                return '\u2019';
            case '\uFE41':
                return '\uFE42';
            case '\uFE43':
                return '\uFE44';
            case '\uFF02':
                return '\uFF02';
            case '"':
                return '"';
            case '\'':
                return '\'';
            default:
                return 0;
        }
    }

    private static void parseParagraph(String p, int paraIndex, List<CharacterInfo> chars, Ctx ctx, List<Seg> out) {
        int startOut = out.size();
        int len = p.length();
        int last = 0;
        int i = 0;
        while (i < len) {
            char ch = p.charAt(i);
            char close = closeFor(ch);
            if (close == 0) {
                i++;
                continue;
            }
            int end = p.indexOf(close, i + 1);
            if (end < 0 || end == i + 1) {
                // unmatched quote or empty pair: keep as plain text
                i = (end < 0) ? i + 1 : end + 1;
                continue;
            }
            // narration between the previous quote and this one (may itself contain colon / dash dialogue)
            String chunk = p.substring(last, i);
            emitNarration(out, chunk, paraIndex, chars, ctx, p.substring(0, last));
            // the quoted speech itself
            String beforeRaw = p.substring(Math.max(0, i - 48), i);
            String before = clauseTail(beforeRaw);
            if (before.length() > 24) {
                before = before.substring(before.length() - 24);
            }
            String after = p.substring(end + 1, Math.min(len, end + 1 + 36));
            int cut = -1;
            for (int k = 0; k < after.length(); k++) {
                char c = after.charAt(k);
                if (closeFor(c) != 0 || c == '\n' || c == '\r') {
                    cut = k;
                    break;
                }
            }
            if (cut >= 0) {
                after = after.substring(0, cut);
            }
            String quote = p.substring(i, end + 1);
            int speaker = detectSpeakerCtx(before, after, chars, ctx);
            String emotion = detectEmotion(before + after);
            out.add(new Seg(speaker, paraIndex, quote, emotion, false));
            ctx.noteQuote(speaker);
            last = end + 1;
            i = end + 1;
        }
        String tailRaw = p.substring(last);
        emitNarration(out, tailRaw, paraIndex, chars, ctx, p.substring(0, last));
        if (out.size() > startOut) {
            out.get(startOut).newPara = true;
        }
    }

    /** The part of {@code s} after its last sentence-ending punctuation / closing quote. */
    private static String clauseTail(String s) {
        if (s == null) {
            return "";
        }
        for (int k = s.length() - 1; k >= 0; k--) {
            char c = s.charAt(k);
            if (c == '\u3002' || c == '\uFF01' || c == '\uFF1F' || c == '!' || c == '?' || c == '\n' || c == '\r'
                    || c == '\u201D' || c == '\u300D' || c == '\u300F' || c == '"' || c == '\u2019') {
                return s.substring(k + 1);
            }
        }
        return s;
    }

    private static String tailOf(String s, int n) {
        if (s == null) {
            return "";
        }
        return s.length() <= n ? s : s.substring(s.length() - n);
    }

    private static void addNarrationSeg(List<Seg> out, String text, int paraIndex) {
        String t = text == null ? "" : text.trim();
        if (t.length() == 0) {
            return;
        }
        out.add(new Seg(Characters.NARRATOR, paraIndex, t, "neutral", false));
    }

    /**
     * Add a narration chunk. Recognises dialogue that is not wrapped in quotation marks:
     * <ul>
     *   <li>colon dialogue — {@code 林黛玉说：你来了。} / {@code 他说：……}</li>
     *   <li>em-dash dialogue at a sentence start — {@code ——你来了？}</li>
     * </ul>
     */
    private static void emitNarration(List<Seg> out, String raw, int paraIndex, List<CharacterInfo> chars,
                                      Ctx ctx, String preceding) {
        String s = raw == null ? "" : raw.trim();
        if (s.length() == 0) {
            return;
        }
        String prev = tailOf(preceding == null ? "" : preceding, 30);

        // (a) colon dialogue: cue ending with ：/: followed by unquoted speech
        int colon = findDialogueColon(s, chars);
        if (colon >= 0) {
            String head = s.substring(0, colon + 1).trim();
            String speech = s.substring(colon + 1).trim();
            if (speech.length() > 0) {
                addNarrationSeg(out, head, paraIndex);
                String cue = clauseTail(s.substring(0, colon));
                if (cue.length() > 24) {
                    cue = cue.substring(cue.length() - 24);
                }
                int sp = detectSpeakerCtx(cue, "", chars, ctx);
                if (sp == Characters.UNKNOWN) {
                    sp = ctx.alternate();
                }
                out.add(new Seg(sp, paraIndex, speech, detectEmotion(cue), false));
                ctx.noteQuote(sp);
                return;
            }
        }

        // (b) em-dash dialogue: ——speech at the start of the chunk or right after a sentence end
        int dash = findDashDialogue(s);
        if (dash >= 0) {
            String head = s.substring(0, dash).trim();
            String speech = s.substring(dash).replaceFirst("^[\\s\u2014\u2015-]+", "").trim();
            if (speech.length() > 0) {
                addNarrationSeg(out, head, paraIndex);
                String cue = clauseTail(prev + head);
                if (cue.length() > 24) {
                    cue = cue.substring(cue.length() - 24);
                }
                int sp = detectSpeakerCtx(cue, "", chars, ctx);
                if (sp == Characters.UNKNOWN) {
                    sp = ctx.alternate();
                }
                out.add(new Seg(sp, paraIndex, speech, detectEmotion(cue), false));
                ctx.noteQuote(sp);
                return;
            }
        }

        addNarrationSeg(out, s, paraIndex);
    }

    /** Position of a colon that introduces unquoted speech, or -1. */
    private static int findDialogueColon(String s, List<CharacterInfo> chars) {
        int from = 0;
        while (from < s.length()) {
            int c = -1;
            for (int k = from; k < s.length(); k++) {
                char ch = s.charAt(k);
                if (ch == '\uFF1A' || ch == ':') {
                    c = k;
                    break;
                }
            }
            if (c < 0) {
                return -1;
            }
            from = c + 1;
            if (c + 1 >= s.length()) {
                return -1;
            }
            // time like 12:30, or a URL scheme
            if (Character.isDigit(s.charAt(c - 1)) && Character.isDigit(s.charAt(c + 1))) {
                continue;
            }
            if (s.charAt(c) == ':' && c + 2 < s.length() && s.charAt(c + 1) == '/' && s.charAt(c + 2) == '/') {
                continue;
            }
            String speech = s.substring(c + 1).trim();
            if (speech.length() < 2) {
                continue;
            }
            int ss = 0;
            for (int k = c - 1; k >= 0; k--) {
                char ch = s.charAt(k);
                if (ch == '\u3002' || ch == '\uFF01' || ch == '\uFF1F' || ch == '!' || ch == '?' || ch == '\n') {
                    ss = k + 1;
                    break;
                }
            }
            String cue = s.substring(ss, c).trim();
            if (cue.length() < 2 || cue.length() > 26) {
                continue;
            }
            boolean hasVerb = false;
            Matcher vm = SPEECH_VERB.matcher(cue);
            while (vm.find()) {
                if (looksLikeSpeechVerb(cue, vm.start(), vm.end())) {
                    hasVerb = true;
                }
            }
            if (!hasVerb && nameNearEnd(cue, chars, 4).id == Characters.UNKNOWN) {
                continue;
            }
            return c;
        }
        return -1;
    }

    /** Index of an em-dash that opens unquoted speech, or -1. */
    private static int findDashDialogue(String s) {
        int idx = 0;
        while (true) {
            int k = s.indexOf('\u2014', idx);
            if (k < 0) {
                return -1;
            }
            int run = 0;
            while (k + run < s.length() && s.charAt(k + run) == '\u2014') {
                run++;
            }
            idx = k + run;
            String rest = s.substring(k + run).trim();
            if (rest.length() < 2) {
                continue;
            }
            if (k == 0) {
                return 0;
            }
            char prev = s.charAt(k - 1);
            boolean boundary = prev == '\u3002' || prev == '\uFF01' || prev == '\uFF1F' || prev == '\u2026'
                    || prev == '\n' || prev == ';' || prev == '\uFF1B' || prev == '!' || prev == '?';
            if (boundary) {
                return k;
            }
        }
    }

    // ------------------------------------------------------------------ speaker detection

    private static final class NameHit {
        int id = Characters.UNKNOWN;
        int dist = Integer.MAX_VALUE;
        int len = 0;
    }

    /** Speech verbs / cues. Longer forms are listed before the single characters so the regex prefers them. */
    private static final java.util.regex.Pattern SPEECH_VERB = java.util.regex.Pattern.compile(
            "(说道|问道|答道|笑道|哭道|喊道|叫道|吼道|怒道|叹道|骂道|嚷道|冷笑道|淡淡道|缓缓道|冷冷道|沉声道|低声道|轻声道|柔声道"
                    + "|开口道|回答道|解释道|补充道|接着道|继续道|反问道|追问道|低低道|低声说|轻声说|沉声说|大声说|小声说|笑着说"
                    + "|冷冷地说|淡淡地说|缓缓地说|轻声问道|低声问道|开口说|接着说|继续说|反问|追问|嘀咕|嘟囔|喃喃|开口|厉声|柔声"
                    + "|低声|轻声|沉声|冷声|冷笑|淡淡|缓缓|说|道|问|答|喊|叫|吼|笑|叹|骂|嚷)");

    private static boolean looksLikeSpeechVerb(String s, int start, int end) {
        if (end - start >= 2) {
            return true;
        }
        char c = s.charAt(start);
        char prev = start > 0 ? s.charAt(start - 1) : 0;
        char next = end < s.length() ? s.charAt(end) : 0;
        if (c == '\u9053') { // 道
            if ("\u77E5\u5473\u8857\u96BE\u62A5\u6E20\u516C\u9891\u94C1\u96A7\u8BF4\u8F68\u822A\u9738\u8D70\u8FC7\u4E0D".indexOf(prev) >= 0) {
                return false;
            }
            return next != '\u7406' && next != '\u8DEF' && next != '\u5FB7' && next != '\u6B49' && next != '\u8C22' && next != '\u5177';
        }
        if (c == '\u95EE') { // 问
            return "\u5B66\u8BBF\u987E\u7591\u8BE2\u8FFD".indexOf(prev) < 0;
        }
        if (c == '\u8BF4') { // 说
            return next != '\u660E' && next != '\u6CD5' && next != '\u670D' && next != '\u8BDD';
        }
        if (c == '\u7B11') { // 笑
            return next != '\u5BB9' && next != '\u8138' && next != '\u610F';
        }
        if (c == '\u7B54') { // 答
            return prev != '\u56DE' || next == 0 || next == '\uFF0C' || next == '\u3002' || next == '\u9053' || next == '\u8BF4';
        }
        return true;
    }

    /** Nearest character name to the END of {@code s} within {@code maxDist} chars. */
    private static NameHit nameNearEnd(String s, List<CharacterInfo> chars, int maxDist) {
        NameHit hit = new NameHit();
        if (s == null || s.length() == 0 || chars == null) {
            return hit;
        }
        for (CharacterInfo ci : chars) {
            for (String n : namesOf(ci)) {
                if (n == null || n.length() == 0) {
                    continue;
                }
                int idx = s.lastIndexOf(n);
                if (idx < 0) {
                    continue;
                }
                int d = s.length() - (idx + n.length());
                if (d > maxDist) {
                    continue;
                }
                if (d < hit.dist || (d == hit.dist && n.length() > hit.len)) {
                    hit.id = ci.id;
                    hit.dist = d;
                    hit.len = n.length();
                }
            }
        }
        return hit;
    }

    /** Nearest character name to the START of {@code s} within {@code maxDist} chars. */
    private static NameHit nameNearStart(String s, List<CharacterInfo> chars, int maxDist) {
        NameHit hit = new NameHit();
        if (s == null || s.length() == 0 || chars == null) {
            return hit;
        }
        for (CharacterInfo ci : chars) {
            for (String n : namesOf(ci)) {
                if (n == null || n.length() == 0) {
                    continue;
                }
                int idx = s.indexOf(n);
                if (idx < 0) {
                    continue;
                }
                if (idx > maxDist) {
                    continue;
                }
                if (idx < hit.dist || (idx == hit.dist && n.length() > hit.len)) {
                    hit.id = ci.id;
                    hit.dist = idx;
                    hit.len = n.length();
                }
            }
        }
        return hit;
    }

    /** Index of the last pronoun (他/她/我) in {@code s}, or -1. Skips 其他 / 他人 / 他们 etc. */
    private static int lastPronoun(String s) {
        if (s == null) {
            return -1;
        }
        for (int k = s.length() - 1; k >= 0; k--) {
            char c = s.charAt(k);
            if (c == '\u4ED6' || c == '\u5979' || c == '\u6211') {
                char prev = k > 0 ? s.charAt(k - 1) : 0;
                char next = k + 1 < s.length() ? s.charAt(k + 1) : 0;
                if (prev == '\u5176' || next == '\u4EEC') {
                    continue;
                }
                if (c == '\u4ED6' && (next == '\u4EBA' || prev == '\u5409' || prev == '\u5176')) {
                    continue;
                }
                return k;
            }
        }
        return -1;
    }

    /**
     * Bind a pronoun to a character: first the last identified speaker (when gender-compatible),
     * then the nearest character name before the pronoun.
     */
    private static boolean genderCompatible(CharacterInfo ci, boolean male, boolean female) {
        String g = ci == null || ci.gender == null ? "" : ci.gender.toLowerCase(java.util.Locale.ROOT);
        if (male && (g.contains("\u5973") || g.contains("female"))) {
            return false;
        }
        if (female && (g.contains("\u7537") || g.contains("male"))) {
            return false;
        }
        return true;
    }

    private static boolean isClauseBreak(char c) {
        return c == '\u3002' || c == '\uFF01' || c == '\uFF1F' || c == '!' || c == '?' || c == '\uFF0C' || c == ','
                || c == '\uFF1B' || c == ';' || c == '\uFF1A' || c == ':' || c == '\n' || c == '\r'
                || c == '\u201D' || c == '\u300D' || c == '\u300F' || c == '"' || c == '\u2019';
    }

    /**
     * Find the subject (speaker) name of a cue: look at clauses from right to left, take the leftmost
     * name in a clause (Chinese is subject-first), and skip clauses where the name is only the object
     * of a coverb such as 对 / 向 / 看着 / 问. This fixes "贾母对林黛玉说" (贾母, not 林黛玉) and
     * "林黛玉看着宝玉说" (林黛玉, not 宝玉).
     */
    private static NameHit subjectName(String win, List<CharacterInfo> chars) {
        NameHit none = new NameHit();
        if (win == null || win.length() == 0 || chars == null) {
            return none;
        }
        int end = win.length();
        while (end > 0) {
            int start = end - 1;
            while (start >= 0 && !isClauseBreak(win.charAt(start))) {
                start--;
            }
            String seg = win.substring(start + 1, end).trim();
            end = start;
            if (seg.length() == 0) {
                continue;
            }
            NameHit first = new NameHit();
            for (CharacterInfo ci : chars) {
                for (String n : namesOf(ci)) {
                    if (n == null || n.length() == 0) {
                        continue;
                    }
                    int idx = seg.indexOf(n);
                    if (idx < 0) {
                        continue;
                    }
                    if (idx < first.dist || (idx == first.dist && n.length() > first.len)) {
                        first.id = ci.id;
                        first.dist = idx;
                        first.len = n.length();
                    }
                }
            }
            if (first.id == Characters.UNKNOWN) {
                continue;
            }
            String pre = seg.substring(0, first.dist).trim();
            if (pre.length() > 0) {
                if (endsWithAny(pre, "\u5BF9", "\u5411", "\u671D", "\u8DDF", "\u548C", "\u540C", "\u4E0E", "\u51B2", "\u7ED9", "\u628A", "\u88AB",
                        "\u95EE", "\u544A\u8BC9", "\u671B\u7740", "\u770B\u7740", "\u76EF\u7740", "\u89C1\u4E86", "\u53EB", "\u8BA9", "\u8BF7",
                        "\u5411\u7740", "\u5BF9\u7740", "\u51B2\u7740", "\u671D\u7740", "\u8DDF\u7740", "\u95EE\u4E86", "\u770B\u4E86\u770B", "\u671B\u4E86\u671B")) {
                    continue; // object of a coverb, try an earlier clause for the real subject
                }
                if (pre.length() > 12) {
                    continue;
                }
            }
            return first;
        }
        return none;
    }

    private static boolean endsWithAny(String s, String... suffixes) {
        for (String x : suffixes) {
            if (s.endsWith(x)) {
                return true;
            }
        }
        return false;
    }

    /** Nearest character name to the pronoun, preferring the same clause, then the last identified speaker. */
    private static int resolvePronoun(String search, int pronIdx, String pron, List<CharacterInfo> chars, Ctx ctx) {
        boolean female = "\u5979".equals(pron);
        boolean male = "\u4ED6".equals(pron);
        if (search != null && pronIdx > 0) {
            String pre = search.substring(Math.max(0, pronIdx - 28), pronIdx);
            int cut = 0;
            for (int k = pre.length() - 1; k >= 0; k--) {
                if (isClauseBreak(pre.charAt(k))) {
                    cut = k + 1;
                    break;
                }
            }
            String clause = pre.substring(cut);
            NameHit hit = nameNearEnd(clause, chars, 16);
            if (hit.id != Characters.UNKNOWN && hit.dist <= 10
                    && genderCompatible(Characters.byId(hit.id, chars), male, female)) {
                return hit.id;
            }
        }
        if (ctx != null && ctx.lastSpeaker != Characters.UNKNOWN) {
            if (genderCompatible(Characters.byId(ctx.lastSpeaker, chars), male, female)) {
                return ctx.lastSpeaker;
            }
        }
        if (search != null && pronIdx > 0) {
            String pre = search.substring(Math.max(0, pronIdx - 28), Math.min(pronIdx, search.length()));
            NameHit hit = nameNearEnd(pre, chars, 28);
            if (hit.id != Characters.UNKNOWN && genderCompatible(Characters.byId(hit.id, chars), male, female)) {
                return hit.id;
            }
        }
        return Characters.UNKNOWN;
    }

    /** Speaker from a cue placed BEFORE the quote: 林黛玉笑道：“…” / 他说：“…” / 林黛玉：“…” */
    private static int speakerFromBeforeCue(String b, List<CharacterInfo> chars, Ctx ctx) {
        if (b == null || b.length() == 0) {
            return Characters.UNKNOWN;
        }
        Matcher m = SPEECH_VERB.matcher(b);
        int verbStart = -1;
        while (m.find()) {
            if (looksLikeSpeechVerb(b, m.start(), m.end())) {
                verbStart = m.start();
            }
        }
        if (verbStart >= 0) {
            int from = Math.max(0, verbStart - 36);
            String win = b.substring(from, verbStart);
            NameHit hit = subjectName(win, chars);
            if (hit.id != Characters.UNKNOWN) {
                return hit.id;
            }
            int pi = lastPronoun(win);
            if (pi >= 0) {
                int pid = resolvePronoun(win, pi, win.substring(pi, pi + 1), chars, ctx);
                if (pid != Characters.UNKNOWN) {
                    return pid;
                }
            }
            return Characters.UNKNOWN;
        }
        // colon style without a speech verb: 林黛玉：“…” / 她：“…”
        String t = b.replaceAll("[\\s\u3000]+$", "");
        if (t.endsWith("\uFF1A") || t.endsWith(":")) {
            String full = t.substring(0, t.length() - 1);
            String win = full.length() > 36 ? full.substring(full.length() - 36) : full;
            NameHit hit = subjectName(win, chars);
            if (hit.id != Characters.UNKNOWN) {
                return hit.id;
            }
            int pi = lastPronoun(win);
            if (pi >= 0) {
                int pid = resolvePronoun(win, pi, win.substring(pi, pi + 1), chars, ctx);
                if (pid != Characters.UNKNOWN) {
                    return pid;
                }
            }
        }
        return Characters.UNKNOWN;
    }

    /** Speaker from a cue placed AFTER the quote: “…”林黛玉说。/ “…。”她说。 */
    private static int speakerFromAfterCue(String after, List<CharacterInfo> chars, Ctx ctx) {
        if (after == null || after.length() == 0) {
            return Characters.UNKNOWN;
        }
        Matcher m = SPEECH_VERB.matcher(after);
        int verbStart = -1;
        int limit = Math.min(after.length() - 1, 22);
        while (m.find()) {
            if (m.start() > limit) {
                break;
            }
            if (looksLikeSpeechVerb(after, m.start(), m.end())) {
                verbStart = m.start();
                break;
            }
        }
        if (verbStart < 0) {
            return Characters.UNKNOWN;
        }
        String win = after.substring(0, verbStart);
        NameHit hit = subjectName(win, chars);
        if (hit.id != Characters.UNKNOWN) {
            return hit.id;
        }
        int pi = lastPronoun(win);
        if (pi >= 0) {
            int pid = resolvePronoun(win, pi, win.substring(pi, pi + 1), chars, ctx);
            if (pid != Characters.UNKNOWN) {
                return pid;
            }
        }
        String rest = after.substring(Math.min(after.length(), verbStart + 1));
        if (rest.length() > 14) {
            rest = rest.substring(0, 14);
        }
        NameHit afterVerb = nameNearStart(rest, chars, 6);
        if (afterVerb.id != Characters.UNKNOWN) {
            return afterVerb.id;
        }
        return Characters.UNKNOWN;
    }

    /**
     * Attribute a quote to a speaker. Kept public with its original signature for callers that only
     * have the surrounding text; {@link #detectSpeakerCtx} adds chapter-level state (pronouns, A/B
     * alternation).
     */
    public static int detectSpeaker(String before, String after, List<CharacterInfo> chars) {
        return detectSpeakerCtx(before, after, chars, null);
    }

    private static int detectSpeakerCtx(String before, String after, List<CharacterInfo> chars, Ctx ctx) {
        if (chars == null || chars.isEmpty()) {
            return Characters.UNKNOWN;
        }
        String b = before == null ? "" : before;
        String a = after == null ? "" : after;
        // 1) cue before the quote (name / colon style / pronoun next to a speech verb)
        int sp = speakerFromBeforeCue(b, chars, ctx);
        if (sp != Characters.UNKNOWN) {
            return sp;
        }
        // 2) cue after the quote
        sp = speakerFromAfterCue(a, chars, ctx);
        if (sp != Characters.UNKNOWN) {
            return sp;
        }
        String bt = b.replaceAll("[\\s\u3000]+$", "");
        boolean endsCue = bt.endsWith("\uFF1A") || bt.endsWith(":") || bt.endsWith("\u8BF4") || bt.endsWith("\u9053")
                || bt.endsWith("\u95EE") || bt.endsWith("\u7B54") || bt.endsWith("\u558A") || bt.endsWith("\u53EB")
                || bt.endsWith("\u7B11") || bt.endsWith("\u53F9") || bt.endsWith("\u9053\u7740");
        // 3) nearest character name in the preceding narration, weighted by distance — only when the
        //    text right before the quote is not a speech cue / colon (a failed cue must not blame an object)
        if (!endsCue) {
            NameHit hit = nameNearEnd(b, chars, 24);
            if (hit.id != Characters.UNKNOWN && hit.dist <= 16) {
                return hit.id;
            }
        }
        if (ctx != null) {
            // 4) pronoun in the clause before the quote (她转过身：“…”) — checked before blind alternation
            String tail = bt.length() > 18 ? bt.substring(bt.length() - 18) : bt;
            int pi = lastPronoun(tail);
            if (pi >= 0) {
                int pid = resolvePronoun(tail, pi, tail.substring(pi, pi + 1), chars, ctx);
                if (pid != Characters.UNKNOWN) {
                    return pid;
                }
            }
            // 5) A -> B -> A -> B alternation when two speakers are already in play
            int alt = ctx.alternate();
            if (alt != Characters.UNKNOWN) {
                return alt;
            }
        }
        return Characters.UNKNOWN;
    }

    private static String[] namesOf(CharacterInfo ci) {
        List<String> names = new ArrayList<>();
        if (ci.name != null && ci.name.length() > 0) {
            names.add(ci.name);
        }
        if (ci.aliases != null && ci.aliases.length() > 0) {
            for (String a : ci.aliases.split("[,，、\\s]+")) {
                if (a.length() > 0) {
                    names.add(a);
                }
            }
        }
        return names.toArray(new String[0]);
    }

    // ------------------------------------------------------------------ character-name fallback

    private static final java.util.HashSet<String> NAME_STOP = new java.util.HashSet<>(java.util.Arrays.asList(
            "他们", "她们", "我们", "你们", "自己", "大家", "众人", "有人", "对方", "那人", "此人", "这人", "旁人",
            "这时", "此时", "突然", "忽然", "于是", "但是", "可是", "然后", "接着", "随后", "最后", "终于", "已经",
            "还是", "就是", "不是", "只是", "还有", "没有", "可以", "应该", "可能", "似乎", "仿佛", "好像", "一边",
            "一面", "轻声", "低声", "沉声", "冷声", "大声", "小声", "笑着", "哭着", "冷冷", "淡淡", "缓缓", "慢慢",
            "轻轻", "连忙", "急忙", "赶紧", "摇头", "点头", "皱眉", "抬头", "低头", "转身", "回头", "闻言", "说完",
            "说着", "听后", "心中", "心里", "父亲", "母亲", "哥哥", "姐姐", "弟弟", "妹妹", "师父", "师傅", "先生",
            "小姐", "姑娘", "公子", "阁下", "陛下", "老人", "孩子", "少年", "少女", "男子", "女子", "年轻人", "中年人",
            "所有人", "没有人", "一个人", "两个人", "半晌", "良久", "过了", "一会", "片刻", "紧接着", "不由得",
            "没有人", "所有人", "所有人", "许多人", "几个人", "两个人", "三个人"));

    private static final java.util.regex.Pattern FALLBACK_NAME = java.util.regex.Pattern.compile(
            "([\\u4e00-\\u9fa5]{2,4}?)(?:说道|问道|答道|笑道|哭道|喊道|叫道|吼道|怒道|叹道|骂道|嚷道|冷笑道|淡淡道|缓缓道|冷冷道"
                    + "|沉声道|低声道|轻声道|柔声道|开口道|回答道|解释道|补充道|接着道|继续道|反问道|追问道|低低道"
                    + "|低声说|轻声说|沉声说|大声说|小声说|笑着说|冷冷地说|淡淡地说|缓缓地说|轻声问道|低声问道|开口说"
                    + "|接着说|继续说|反问|追问|嘀咕|嘟囔|喃喃|开口|说|道|问|答|喊|叫|吼|笑|叹|骂|嚷)");

    /**
     * Light-weight fallback when neither saved characters nor {@link Characters#extract(String)}
     * produced anything: pick the most frequent 2–4 char "name + speech verb" candidates.
     */
    private static List<CharacterInfo> fallbackNames(String text) {
        List<CharacterInfo> out = new ArrayList<>();
        if (text == null || text.trim().length() == 0) {
            return out;
        }
        String t = text.length() > 80000 ? text.substring(0, 80000) : text;
        final java.util.Map<String, Integer> cnt = new java.util.HashMap<>();
        Matcher m = FALLBACK_NAME.matcher(t);
        while (m.find()) {
            String n = m.group(1);
            while (n.length() > 2 && "\u7684\u4E86\u7740\u662F\u8FD9\u90A3\u548C\u4E0E\u4FBF\u5C31\u90FD\u53C8\u8FD8\u4E5F\u624D\u53EA\u4E0D\u4ED6\u5979\u6211\u4F60".indexOf(n.charAt(0)) >= 0) {
                n = n.substring(1);
            }
            while (n.length() > 2 && "\u7684\u4E86\u7740\u662F\u8FD9\u90A3\u548C\u4E0E\u4FBF\u5C31\u90FD\u53C8\u8FD8\u4E5F\u624D\u53EA\u4E0D".indexOf(n.charAt(n.length() - 1)) >= 0) {
                n = n.substring(0, n.length() - 1);
            }
            if (n.length() < 2 || n.length() > 4) {
                continue;
            }
            if (NAME_STOP.contains(n)) {
                continue;
            }
            boolean digit = false;
            for (int k = 0; k < n.length(); k++) {
                if (Character.isDigit(n.charAt(k))) {
                    digit = true;
                }
            }
            if (digit) {
                continue;
            }
            Integer old = cnt.get(n);
            cnt.put(n, old == null ? 1 : old + 1);
        }
        List<java.util.Map.Entry<String, Integer>> es = new ArrayList<>(cnt.entrySet());
        java.util.Collections.sort(es, new java.util.Comparator<java.util.Map.Entry<String, Integer>>() {
            @Override
            public int compare(java.util.Map.Entry<String, Integer> a, java.util.Map.Entry<String, Integer> b) {
                return b.getValue() - a.getValue();
            }
        });
        int max = Math.min(8, es.size());
        for (int i = 0; i < max; i++) {
            if (es.get(i).getValue() < 2) {
                continue;
            }
            CharacterInfo ci = new CharacterInfo();
            ci.id = out.size() + 1;
            ci.name = es.get(i).getKey();
            ci.color = Characters.PALETTE[(ci.id - 1) % Characters.PALETTE.length];
            ci.pitch = 1.0;
            ci.rate = 1.0;
            ci.voice = Characters.defaultVoiceId(ci.id);
            out.add(ci);
        }
        return out;
    }

    public static String detectEmotion(String ctx) {
        if (ctx == null) {
            return "neutral";
        }
        if (containsAny(ctx, "低声", "轻声", "喃喃", "小声", "压低", "耳语", "呢喃", "悄声")) {
            return "whisper";
        }
        if (containsAny(ctx, "怒", "吼", "喝", "厉声", "咬牙", "恨", "愤", "骂", "拍案", "咆哮", "冷声", "冷笑")) {
            return "angry";
        }
        if (containsAny(ctx, "哭", "泪", "哽", "悲", "痛", "哀", "叹", "呜咽", "颤抖着说", "叹息", "苦笑", "酸楚")) {
            return "sad";
        }
        if (containsAny(ctx, "颤", "怕", "恐", "惊", "抖", "骇然", "尖叫", "脸色发白")) {
            return "fear";
        }
        if (containsAny(ctx, "笑", "喜", "乐", "开心", "欢", "温柔", "柔声", "轻声笑", "眉开眼笑")) {
            return "happy";
        }
        if (containsAny(ctx, "急", "忙", "快", "喝止", "喊道", "大叫", "连忙", "催促")) {
            return "urgent";
        }
        if (containsAny(ctx, "轻", "柔", "暖", "安然", "抚", "哄", "慰")) {
            return "warm";
        }
        return "neutral";
    }

    private static boolean containsAny(String s, String... keys) {
        for (String k : keys) {
            if (s.contains(k)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Split overly long narration into shorter segments: faster first audio and a finer highlight.
     * Sentence end after 50 chars / comma after 100 / hard cut at 140 (was 70 / 150 / 190).
     */
    private static List<Seg> splitLong(List<Seg> in) {
        List<Seg> out = new ArrayList<>();
        for (Seg s : in) {
            String t = s.text;
            if (t == null) {
                continue;
            }
            if (t.length() <= 140) {
                out.add(s);
                continue;
            }
            boolean first = true;
            int start = 0;
            int len = t.length();
            int i = 0;
            while (i < len) {
                char ch = t.charAt(i);
                int cur = i - start + 1;
                boolean sentenceEnd = (ch == '\u3002' || ch == '\uFF01' || ch == '\uFF1F' || ch == '!' || ch == '?' || ch == '\u2026' || ch == ';' || ch == '\uFF1B');
                boolean comma = (ch == '\uFF0C' || ch == ',' || ch == '\u3001');
                boolean cut = (sentenceEnd && cur >= 50) || (comma && cur >= 100) || cur >= 140 || i == len - 1;
                if (cut) {
                    String part = t.substring(start, i + 1).trim();
                    if (part.length() > 0) {
                        out.add(new Seg(s.speaker, s.para, part, s.emotion, first && s.newPara));
                        first = false;
                    }
                    start = i + 1;
                }
                i++;
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ offline fallbacks for special modes

    /**
     * Offline fallback for 三人解说: three third-person storytellers (讲述者 / 观察者 / 共情者) retell the
     * chapter from an observer's viewpoint instead of reading the original aloud with commentary.
     * Direct speech is turned into indirect speech so the result reads as a retelling.
     */
    public static ChapterScript buildThreeOffline(BookParser.Chapter chapter, List<CharacterInfo> chars) {
        ChapterScript cs = new ChapterScript();
        cs.mode = MODE_THREE;
        cs.title = chapter.title == null ? "" : chapter.title;
        cs.note = "未配置 AI 时使用离线第三人称重述；配置大模型后可获得更完整自然的三人视角重述故事";
        List<Seg> out = new ArrayList<>();
        if (cs.title.length() > 0) {
            out.add(new Seg(Characters.NARRATOR, 0, "话说《" + cs.title + "》这一段故事，且听我慢慢道来。", "neutral", true));
        } else {
            out.add(new Seg(Characters.NARRATOR, 0, "话说这一段故事，且听我慢慢道来。", "neutral", true));
        }
        String[] paras = chapter.text.split("\n+");
        List<String> group = new ArrayList<>();
        int groupChars = 0;
        int groupNo = 1;
        for (String para : paras) {
            String p = para.trim();
            if (p.length() == 0) {
                continue;
            }
            group.add(p);
            groupChars += p.length();
            if (group.size() >= 4 || groupChars >= 520) {
                appendThreeGroup(out, group, groupNo, chars);
                group.clear();
                groupChars = 0;
                groupNo++;
            }
        }
        if (!group.isEmpty()) {
            appendThreeGroup(out, group, groupNo, chars);
        }
        cs.segs = splitLong(out);
        return cs;
    }

    private static final java.util.regex.Pattern SPEECH_INDIRECT = java.util.regex.Pattern.compile(
            "([\\u4e00-\\u9fa5]{1,6})(说道|问道|答道|笑道|冷笑道|低声道|沉声道|轻声道|叹道|喊道|叫道|怒道|说|道|问|答|喊|叫|吼)"
                    + "\\s*[:：，,]?\\s*[“「『]([^”」』]{1,240})[”」』]");
    private static final java.util.regex.Pattern QUOTE_OPEN = java.util.regex.Pattern.compile("[“「『]");
    private static final java.util.regex.Pattern QUOTE_CLOSE = java.util.regex.Pattern.compile("[”」』]");

    /** Turn direct quotations into indirect (reported) speech so the passage reads as a third-person retelling. */
    static String toIndirect(String para) {
        if (para == null) {
            return "";
        }
        java.util.regex.Matcher m = SPEECH_INDIRECT.matcher(para);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String rep = m.group(1) + m.group(2) + "，" + m.group(3);
            m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(rep));
        }
        m.appendTail(sb);
        String t = sb.toString();
        t = QUOTE_OPEN.matcher(t).replaceAll("");
        t = QUOTE_CLOSE.matcher(t).replaceAll("");
        t = t.replaceAll("\\s+", " ").trim();
        t = t.replace("？。", "。").replace("！。", "。").replace("。。", "。");
        return t;
    }

    private static void appendThreeGroup(List<Seg> out, List<String> group, int groupNo, List<CharacterInfo> chars) {
        String joined = join(group);
        int added = 0;
        StringBuilder buf = new StringBuilder();
        for (String p : group) {
            String indirect = toIndirect(p);
            if (indirect.length() == 0) {
                continue;
            }
            if (buf.length() > 0) {
                buf.append(' ');
            }
            buf.append(indirect);
        }
        if (buf.length() > 0) {
            List<String> pieces = splitLongBuf(buf.toString());
            for (int i = 0; i < pieces.size(); i++) {
                if (pieces.get(i).length() == 0) {
                    continue;
                }
                out.add(new Seg(Characters.NARRATOR, groupNo, pieces.get(i), "neutral", i == 0));
                added++;
            }
        }
        List<String> names = new ArrayList<>();
        if (chars != null) {
            for (CharacterInfo ci : chars) {
                if (ci.name != null && ci.name.length() > 0 && joined.contains(ci.name)) {
                    names.add(ci.name);
                }
            }
        }
        String who;
        if (names.isEmpty()) {
            who = "故事里的人物";
        } else if (names.size() == 1) {
            who = names.get(0);
        } else {
            who = names.get(0) + "和" + names.get(1) + (names.size() > 2 ? "等人" : "");
        }
        String beat = groupNo % 2 == 1
                ? "这正是：山重水复疑无路，且看" + who + "下一步如何应对。"
                : "欲知后事如何，且听下回分解；先说" + who + "这一段，已是暗流涌动。";
        out.add(new Seg(Characters.NARRATOR, groupNo, beat, "warm", true));
        if (added == 0) {
            out.add(new Seg(Characters.NARRATOR, groupNo, "这一幕看似安静，实则暗藏机锋。", "neutral", true));
        }
    }

    private static List<String> splitLongBuf(String t) {
        List<String> out = new ArrayList<>();
        if (t.length() <= 300) {
            out.add(t);
            return out;
        }
        int start = 0;
        int len = t.length();
        for (int i = 0; i < len; i++) {
            char ch = t.charAt(i);
            boolean end = ch == '\u3002' || ch == '\uFF01' || ch == '\uFF1F' || ch == '!' || ch == '?' || ch == '\u2026';
            if ((end && i - start + 1 >= 80) || i - start + 1 >= 220 || i == len - 1) {
                out.add(t.substring(start, i + 1).trim());
                start = i + 1;
            }
        }
        return out;
    }

    public static ChapterScript buildBedtimeOffline(BookParser.Chapter chapter, List<CharacterInfo> chars) {
        ChapterScript cs = new ChapterScript();
        cs.mode = MODE_BEDTIME;
        cs.title = chapter.title == null ? "" : chapter.title;
        cs.note = "离线哄睡：柔声慢读原文；配置大模型后可先把情节改编成温柔的睡前故事";
        List<Seg> out = new ArrayList<>();
        String intro = "晚安。今天读给你听的故事，是《" + (cs.title.length() > 0 ? cs.title : "书里的这一章") + "》。找一个舒服的姿势，慢慢闭上眼睛，听我讲就好。";
        out.add(new Seg(Characters.NARRATOR, 0, intro, "warm", true));
        ChapterScript std = buildStandard(chapter, chars, MODE_BEDTIME);
        int idx = 1;
        for (Seg s : std.segs) {
            Seg n = new Seg(Characters.NARRATOR, idx++, s.text, "warm", s.newPara);
            out.add(n);
        }
        cs.segs = out;
        return cs;
    }

    private static String join(List<String> paras) {
        StringBuilder sb = new StringBuilder();
        for (String p : paras) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(p);
        }
        return sb.toString();
    }

    private static String firstSentence(String text, int maxLen) {
        int end = -1;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '\u3002' || ch == '\uFF01' || ch == '\uFF1F' || ch == '!' || ch == '?') {
                end = i;
                break;
            }
        }
        String s = end > 0 ? text.substring(0, end) : text;
        return clip(s, maxLen);
    }

    private static String lastSentence(String text, int maxLen) {
        String t = text.trim();
        while (t.length() > 0 && (t.charAt(t.length() - 1) == '\u3002' || t.charAt(t.length() - 1) == '\uFF01' || t.charAt(t.length() - 1) == '\uFF1F'
                || t.charAt(t.length() - 1) == '"' || t.charAt(t.length() - 1) == '\u201D')) {
            t = t.substring(0, t.length() - 1);
        }
        int start = 0;
        for (int i = t.length() - 1; i >= 0; i--) {
            char ch = t.charAt(i);
            if (ch == '\u3002' || ch == '\uFF01' || ch == '\uFF1F' || ch == '!' || ch == '?' || ch == '\n') {
                start = i + 1;
                break;
            }
        }
        return clip(t.substring(Math.min(start, t.length())), maxLen);
    }

    public static String clip(String s, int max) {
        if (s == null) {
            return "";
        }
        s = s.trim();
        if (s.length() <= max) {
            return s;
        }
        return s.substring(0, max) + "…";
    }

    // ------------------------------------------------------------------ serialization

    public static String toJson(ChapterScript cs) {
        try {
            JSONObject o = new JSONObject();
            o.put("mode", cs.mode);
            o.put("title", cs.title);
            o.put("note", cs.note);
            JSONArray arr = new JSONArray();
            for (Seg s : cs.segs) {
                arr.put(s.toJson());
            }
            o.put("segs", arr);
            return o.toString();
        } catch (Exception e) {
            return "";
        }
    }

    public static ChapterScript fromJson(String raw) {
        try {
            JSONObject o = new JSONObject(raw);
            ChapterScript cs = new ChapterScript();
            cs.mode = o.optString("mode", MODE_READ);
            cs.title = o.optString("title");
            cs.note = o.optString("note");
            JSONArray arr = o.optJSONArray("segs");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    cs.segs.add(Seg.fromJson(arr.getJSONObject(i)));
                }
            }
            return cs;
        } catch (Exception e) {
            return null;
        }
    }
}
