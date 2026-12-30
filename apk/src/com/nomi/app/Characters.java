package com.nomi.app;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Character discovery & cards. Speaker ids: 0 = narrator, >0 = characters, negatives = special modes.
 */
public final class Characters {

    public static final int NARRATOR = 0;
    public static final int UNKNOWN = -1;
    public static final int ANALYST = -2;
    public static final int COMPANION = -3;

    public static final int[] PALETTE = {
            0xFFD8B26E, 0xFF8FB9DE, 0xFFE39AA6, 0xFF9FD5A8, 0xFFC7A6E8, 0xFFF0A36B,
            0xFF7FD1CC, 0xFFE6D47B, 0xFFB6A7F0, 0xFF9BC2E6, 0xFFE0A0C0, 0xFFA8D08D
    };

    public static class CharacterInfo {
        public int id = 0;
        public String name = "";
        public String aliases = "";
        public String gender = "";
        public String persona = "";
        public String voice = "";
        public double pitch = 1.0;
        public double rate = 1.0;
        public int color = PALETTE[0];
        public String role = "";

        public JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("name", name);
            o.put("aliases", aliases);
            o.put("gender", gender);
            o.put("persona", persona);
            o.put("voice", voice);
            o.put("pitch", pitch);
            o.put("rate", rate);
            o.put("color", color);
            o.put("role", role);
            return o;
        }

        public static CharacterInfo fromJson(JSONObject o) {
            CharacterInfo c = new CharacterInfo();
            c.id = o.optInt("id");
            c.name = o.optString("name");
            c.aliases = o.optString("aliases");
            c.gender = o.optString("gender");
            c.persona = o.optString("persona");
            c.voice = o.optString("voice");
            if (c.voice == null || c.voice.trim().length() == 0) {
                c.voice = defaultVoiceId(c.id);
            }
            c.pitch = o.optDouble("pitch", 1.0);
            c.rate = o.optDouble("rate", 1.0);
            c.color = o.optInt("color", PALETTE[0]);
            c.role = o.optString("role");
            return c;
        }
    }

    /** Default built-in voice code (logical id 0..7, see LocalTts.VOICE_LABELS) per character slot (id 1..N). */
    public static final int[] DEFAULT_VOICE = {2, 4, 3, 5, 1, 6, 7};

    /** Default built-in voice code for a character id; narrator / special ids fall back to "0". */
    public static String defaultVoiceId(int id) {
        if (id <= 0) {
            return "0";
        }
        int idx = (id - 1) % DEFAULT_VOICE.length;
        return String.valueOf(DEFAULT_VOICE[idx]);
    }

    private static final double[] DEFAULT_PITCH = {0.90, 1.10, 0.96, 1.15, 1.02, 0.88, 1.12, 0.94, 1.06, 1.00, 0.92, 1.14};
    private static final double[] DEFAULT_RATE = {0.96, 1.0, 0.98, 1.0, 1.02, 0.94, 0.98, 1.0, 1.0, 0.97, 0.95, 1.0};

    private static final HashSet<String> STOP = new HashSet<>(Arrays.asList(
            "他", "她", "它", "我", "你", "您", "他们", "她们", "我们", "你们", "大家", "众人", "有人", "对方", "那人", "此人",
            "自己", "心中", "心里", "这时", "此时", "突然", "忽然", "于是", "但是", "可是", "然后", "接着", "随后", "最后",
            "终于", "已经", "还是", "就是", "不是", "这里", "那里", "这个", "那个", "一个", "两个", "一位", "什么", "怎么",
            "为什么", "因为", "所以", "如果", "虽然", "只是", "还有", "没有", "可以", "应该", "可能", "似乎", "仿佛", "好像",
            "一边", "一面", "轻声", "低声", "沉声", "冷声", "大声", "小声", "笑着", "哭着", "冷静", "淡淡", "缓缓", "慢慢",
            "轻轻", "认真", "平静", "开口", "继续", "立刻", "马上", "连忙", "急忙", "赶紧", "摇头", "点头", "皱眉", "抬头",
            "低头", "转身", "回头", "看着", "望着", "心想", "暗道", "心道", "闻言", "说完", "说着", "听后", "众人", "所有人",
            "谁", "没有什么", "没有人", "那个人", "年轻人", "中年人", "老年人", "少年", "少女", "男子", "女子", "老人", "孩子",
            "父亲", "母亲", "哥哥", "姐姐", "弟弟", "妹妹", "师父", "师傅", "先生", "小姐", "姑娘", "公子", "阁下", "陛下",
            "听", "看", "想", "问", "说", "道", "答", "喊", "叫", "笑", "叹", "骂", "吼"));

    private static final String[] PREFIX = {
            "只见", "这时", "此时", "突然", "忽然", "于是", "但是", "可是", "然后", "接着", "随后", "最后", "终于", "已经",
            "还是", "就是", "不是", "只是", "还有", "没有", "那个", "这个", "一个", "两位", "几人",
            "被", "把", "对", "向", "跟", "让", "叫", "给"
    };
    private static final String[] SUFFIX = {
            "冷笑道", "淡淡道", "缓缓道", "轻声道", "低声道", "沉声道", "冷声道", "开口道", "回答道", "解释道",
            "忍不住", "想了想", "看了看", "也不知", "没再", "不再", "还没", "并未", "不知", "终于", "忽然", "突然",
            "冷笑", "微笑", "淡淡", "缓缓", "慢慢", "轻轻", "低声", "轻声", "沉声", "冷声", "大声", "小声", "笑着", "哭着",
            "连忙", "急忙", "赶紧", "开口", "继续", "点头", "摇头", "皱眉", "抬头", "低头", "转身", "回头", "闻言",
            "只是", "还是", "已经", "似乎", "仿佛", "好像", "竟然", "居然", "顿时", "立刻", "马上",
            "一下", "一声", "一笑", "一愣", "一怔", "一顿", "不禁", "不由",
            "没", "也", "又", "才", "就", "都", "却", "便", "还", "正", "只", "在", "不", "着", "了", "地", "得", "的",
            "说完", "说着", "听后", "一面", "一边", "咬牙", "顿了", "想了", "看了", "望了", "沉声", "沉着脸"
    };

    private static final Pattern SPEECH = Pattern.compile(
            "([\\u4e00-\\u9fa5A-Za-z·]{2,6})(?:[^，。！？；：\\n“”\"「」]{0,10}?)"
                    + "(?:说道|问道|答道|笑道|哭道|喊道|叫道|怒道|冷声道|沉声道|低声道|轻声道|叹道|开口道|回答道|解释道|喃喃道|想道|"
                    + "冷笑|淡淡道|低声|轻声|沉声|冷声|开口|说|道|问|答|喊|叫|吼|笑|叹|骂)");

    private Characters() {
    }

    // ------------------------------------------------------------------ persistence

    private static File file(Context c, String bookId) {
        return new File(Library.bookDir(c, bookId), "characters.json");
    }

    public static List<CharacterInfo> load(Context c, String bookId) {
        List<CharacterInfo> out = new ArrayList<>();
        File f = file(c, bookId);
        if (!f.exists()) {
            return out;
        }
        try {
            JSONArray arr = new JSONArray(Library.readText(f));
            for (int i = 0; i < arr.length(); i++) {
                out.add(CharacterInfo.fromJson(arr.getJSONObject(i)));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    public static void save(Context c, String bookId, List<CharacterInfo> list) {
        JSONArray arr = new JSONArray();
        for (CharacterInfo ci : list) {
            try {
                arr.put(ci.toJson());
            } catch (Exception ignored) {
            }
        }
        Library.writeText(file(c, bookId), arr.toString());
    }

    // ------------------------------------------------------------------ rule based extraction

    public static List<CharacterInfo> extract(String text) {
        List<CharacterInfo> out = new ArrayList<>();
        if (text == null || text.length() == 0) {
            return out;
        }
        if (text.length() > 320000) {
            text = text.substring(0, 320000);
        }
        Map<String, Integer> counts = new HashMap<>();
        Matcher m = SPEECH.matcher(text);
        while (m.find()) {
            String n = cleanCandidate(m.group(1));
            if (n == null) {
                continue;
            }
            Integer old = counts.get(n);
            counts.put(n, old == null ? 1 : old + 1);
        }
        // merge shorter aliases into longer names (e.g. 黛玉 -> 林黛玉)
        List<String> byLen = new ArrayList<>(counts.keySet());
        Collections.sort(byLen, new Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                return b.length() - a.length();
            }
        });
        Map<String, String> aliasOf = new HashMap<>();
        for (String longer : byLen) {
            if (longer.length() < 3) {
                continue;
            }
            for (String shorter : new ArrayList<>(counts.keySet())) {
                if (shorter.equals(longer) || shorter.length() < 2 || longer.length() - shorter.length() > 2) {
                    continue;
                }
                if (longer.startsWith(shorter) || longer.endsWith(shorter)) {
                    if (!counts.containsKey(longer)) {
                        continue;
                    }
                    counts.put(longer, counts.get(longer) + counts.get(shorter));
                    counts.remove(shorter);
                    aliasOf.put(longer, aliasOf.get(longer) == null ? shorter : aliasOf.get(longer) + "," + shorter);
                    if (longer.length() > shorter.length() && !longer.contains(shorter)) {
                        continue;
                    }
                    // if longer was already merged as alias into something else, skip (rare)
                }
            }
        }
        List<Map.Entry<String, Integer>> entries = new ArrayList<>(counts.entrySet());
        Collections.sort(entries, new Comparator<Map.Entry<String, Integer>>() {
            @Override
            public int compare(Map.Entry<String, Integer> a, Map.Entry<String, Integer> b) {
                return b.getValue() - a.getValue();
            }
        });
        int max = Math.min(12, entries.size());
        for (int i = 0; i < max; i++) {
            String name = entries.get(i).getKey();
            int cnt = entries.get(i).getValue();
            if (name.length() > 4) {
                continue;
            }
            CharacterInfo ci = new CharacterInfo();
            ci.id = out.size() + 1;
            ci.name = name;
            ci.aliases = aliasOf.get(name) == null ? "" : aliasOf.get(name);
            ci.gender = inferGender(name, text);
            ci.color = PALETTE[i % PALETTE.length];
            ci.pitch = DEFAULT_PITCH[i % DEFAULT_PITCH.length];
            ci.rate = DEFAULT_RATE[i % DEFAULT_RATE.length];
            ci.voice = voiceForGender(ci.gender, ci.id);
            out.add(ci);
        }
        return out;
    }

    // ------------------------------------------------------------------ gender inference

    private static final String FEMALE_NAME_CUES =
            "姑娘小姐夫人太太娘娘公主王妃母娘婆嫂姐妹姨奶婶妃后女媛婷娜丽芳燕雪兰梅琳婉妍婧嫣蓉薇瑶琪黛钗湘晴袭妙凤姝娴淑贞洁";
    private static final String MALE_NAME_CUES =
            "公子少爷先生将军老爷王爷皇帝太子殿下伯叔爷哥弟父兄郎君侯帝王夫强刚伟磊军明华龙虎杰峰涛勇斌宇轩浩泽鹏超毅健俊宏博远航鑫辉旭凯铭昊睿哲瑞坤霖";

    /**
     * Guess a character's gender from (a) strong cues in the name itself and (b) 他 / 她 pronouns in
     * nearby sentences. Empty string when there is not enough evidence. Used by pronoun resolution and
     * to give female / male characters a matching default voice.
     */
    public static String inferGender(String name, String text) {
        if (name == null || name.trim().length() == 0) {
            return "";
        }
        if (text == null) {
            text = "";
        }
        String n = name.trim();
        int fem = 0;
        int male = 0;
        // multi-char titles first (e.g. 公主 must not count as 公 -> male)
        if (n.contains("公主") || n.contains("王妃") || n.contains("夫人") || n.contains("太太")
                || n.contains("小姐") || n.contains("姑娘") || n.contains("娘娘")) {
            fem += 8;
        } else if (n.contains("公子") || n.contains("少爷") || n.contains("先生") || n.contains("将军")
                || n.contains("老爷") || n.contains("王爷") || n.contains("皇帝") || n.contains("太子")
                || n.contains("殿下")) {
            male += 8;
        }
        for (int i = 0; i < n.length(); i++) {
            char ch = n.charAt(i);
            if (FEMALE_NAME_CUES.indexOf(ch) >= 0) {
                fem += 2;
            }
            if (MALE_NAME_CUES.indexOf(ch) >= 0) {
                male += 2;
            }
        }
        // pronoun context: sentence windows around up to 60 mentions
        int idx = 0;
        int seen = 0;
        while (idx < text.length() && seen < 60) {
            int at = text.indexOf(n, idx);
            if (at < 0) {
                break;
            }
            seen++;
            int s = at;
            while (s > 0 && at - s < 40 && !isSentenceEnd(text.charAt(s - 1))) {
                s--;
            }
            int e = at + n.length();
            while (e < text.length() && e - (at + n.length()) < 60 && !isSentenceEnd(text.charAt(e))) {
                e++;
            }
            String win = text.substring(s, e);
            int she = 0;
            int he = 0;
            for (int k = 0; k < win.length(); k++) {
                char c = win.charAt(k);
                if (c == '\u5979') {
                    she++;
                } else if (c == '\u4ED6') {
                    char prev = k > 0 ? win.charAt(k - 1) : 0;
                    char next = k + 1 < win.length() ? win.charAt(k + 1) : 0;
                    if (prev != '\u5176' && next != '\u4EBA') { // 其他 / 他人 are not male pronouns
                        he++;
                    }
                }
            }
            if (she > 0 && he == 0) {
                fem += 1;
            } else if (he > 0 && she == 0) {
                male += 1;
            }
            idx = at + Math.max(1, n.length());
        }
        if (fem >= male + 2) {
            return "\u5973";
        }
        if (male >= fem + 2) {
            return "\u7537";
        }
        return "";
    }

    private static boolean isSentenceEnd(char c) {
        return c == '\u3002' || c == '\uFF01' || c == '\uFF1F' || c == '!' || c == '?' || c == '\n' || c == '\r';
    }

    /** Fill empty {@code gender} fields of already saved characters using the book text; returns true if changed. */
    public static boolean fillGenders(List<CharacterInfo> list, String text) {
        if (list == null || list.isEmpty() || text == null || text.length() == 0) {
            return false;
        }
        boolean changed = false;
        for (CharacterInfo ci : list) {
            if (ci == null || ci.name == null || ci.name.trim().length() == 0) {
                continue;
            }
            if (ci.gender != null && ci.gender.trim().length() > 0) {
                continue;
            }
            String g = inferGender(ci.name, text);
            if (g.length() > 0) {
                ci.gender = g;
                changed = true;
            }
        }
        return changed;
    }

    /** Gender-appropriate default built-in voice code (female 0..3, male 4..7). */
    public static String voiceForGender(String gender, int id) {
        String g = gender == null ? "" : gender;
        int slot = Math.max(0, id - 1);
        if (g.contains("\u5973") || g.toLowerCase(java.util.Locale.ROOT).contains("female")) {
            String[] f = {"1", "2", "3"};
            return f[slot % f.length];
        }
        if (g.contains("\u7537") || g.toLowerCase(java.util.Locale.ROOT).contains("male")) {
            String[] m = {"4", "5", "6", "7"};
            return m[slot % m.length];
        }
        return defaultVoiceId(id);
    }

    private static final String BAD_LEAD = "她他它我你您谁这那却便又也还只就才都没不别很太正刚已曾将";
    private static final String BAD_INNER = "没很了着的得吗呢吧啊呀哦嗯";

    private static String cleanCandidate(String raw) {
        if (raw == null) {
            return null;
        }
        String n = raw.trim();
        if (n.length() < 2) {
            return null;
        }
        // Reject leading pronouns / adverbs before stripping (so "她慢慢" / "她也不知" never survive)
        char first0 = n.charAt(0);
        if (first0 == '她' || first0 == '他' || first0 == '它' || first0 == '我' || first0 == '你' || first0 == '您') {
            return null;
        }
        boolean pChanged = true;
        while (pChanged) {
            pChanged = false;
            for (String p : PREFIX) {
                if (n.startsWith(p) && n.length() - p.length() >= 2) {
                    n = n.substring(p.length());
                    pChanged = true;
                }
            }
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (String s : SUFFIX) {
                if (n.endsWith(s) && n.length() - s.length() >= 2) {
                    n = n.substring(0, n.length() - s.length());
                    changed = true;
                }
            }
        }
        if (n.length() < 2 || n.length() > 4) {
            return null;
        }
        if (BAD_LEAD.indexOf(n.charAt(0)) >= 0) {
            return null;
        }
        if (STOP.contains(n)) {
            return null;
        }
        if (n.endsWith("的") || n.endsWith("了") || n.endsWith("着") || n.endsWith("地") || n.endsWith("得")) {
            return null;
        }
        for (int i = 0; i < n.length(); i++) {
            char ch = n.charAt(i);
            if (Character.isDigit(ch) || BAD_INNER.indexOf(ch) >= 0) {
                return null;
            }
        }
        return n;
    }

    // ------------------------------------------------------------------ lookup helpers

    public static CharacterInfo byId(int id, List<CharacterInfo> list) {
        if (list == null) {
            return null;
        }
        for (CharacterInfo ci : list) {
            if (ci.id == id) {
                return ci;
            }
        }
        return null;
    }

    public static CharacterInfo find(Context c, String bookId, String nameOrAlias) {
        if (nameOrAlias == null || nameOrAlias.length() == 0) {
            return null;
        }
        for (CharacterInfo ci : load(c, bookId)) {
            if (nameOrAlias.equals(ci.name)) {
                return ci;
            }
            if (ci.aliases != null) {
                for (String a : ci.aliases.split("[,，、\\s]+")) {
                    if (a.length() > 0 && a.equals(nameOrAlias)) {
                        return ci;
                    }
                }
            }
        }
        return null;
    }

    public static String speakerName(int speaker, List<CharacterInfo> list) {
        if (speaker == NARRATOR) {
            return "旁白";
        }
        if (speaker == ANALYST) {
            return "解说员 · 理性梳理";
        }
        if (speaker == COMPANION) {
            return "陪伴者 · 感性共鸣";
        }
        if (speaker == UNKNOWN) {
            return "对白";
        }
        CharacterInfo ci = byId(speaker, list);
        return ci == null ? "对白" : ci.name;
    }

    public static int speakerColor(int speaker, List<CharacterInfo> list) {
        if (speaker == NARRATOR) {
            return Ui.TEXT;
        }
        if (speaker == ANALYST) {
            return Ui.ACCENT2;
        }
        if (speaker == COMPANION) {
            return 0xFFE39AA6;
        }
        if (speaker == UNKNOWN) {
            return Ui.MUTED;
        }
        CharacterInfo ci = byId(speaker, list);
        return ci == null ? Ui.MUTED : (ci.color == 0 ? Ui.ACCENT : ci.color);
    }

    /** Next free id, so manual edits / LLM results never collide. */
    public static int nextId(List<CharacterInfo> list) {
        int max = 0;
        for (CharacterInfo ci : list) {
            max = Math.max(max, ci.id);
        }
        return max + 1;
    }
}
