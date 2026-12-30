package com.nomi.app;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Minimal OpenAI-compatible Chat Completions client (used for character extraction / re-expression). */
public final class LlmClient {

    public static class LlmConfig {
        public String name = "";
        public String baseUrl = "";
        public String apiKey = "";
        public String model = "";
        /** Price per 1M tokens (CNY), used for the local cost estimate. */
        public float priceIn = 0f;
        public float priceOut = 0f;

        public String display() {
            if (name != null && name.trim().length() > 0) {
                return name.trim() + " · " + (model == null ? "" : model.trim());
            }
            return model == null ? "" : model.trim();
        }

        public boolean ok() {
            return apiKey != null && apiKey.trim().length() > 0
                    && baseUrl != null && baseUrl.startsWith("http")
                    && model != null && model.trim().length() > 0;
        }

        public String signature() {
            return (baseUrl == null ? "" : baseUrl) + "|" + (model == null ? "" : model);
        }
    }

    private LlmClient() {
    }

    private static String endpoint(String baseUrl) {
        String b = baseUrl.trim();
        while (b.endsWith("/")) {
            b = b.substring(0, b.length() - 1);
        }
        if (b.endsWith("/chat/completions")) {
            return b;
        }
        if (b.endsWith("/v1")) {
            return b + "/chat/completions";
        }
        return b + "/v1/chat/completions";
    }

    /** Cumulative token / cost counters for the running process (persisted by Prefs). */
    private static final java.util.concurrent.atomic.AtomicLong USAGE_PROMPT = new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong USAGE_COMPLETION = new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong USAGE_REQUESTS = new java.util.concurrent.atomic.AtomicLong();

    public static long sessionPromptTokens() {
        return USAGE_PROMPT.get();
    }

    public static long sessionCompletionTokens() {
        return USAGE_COMPLETION.get();
    }

    public static long sessionRequests() {
        return USAGE_REQUESTS.get();
    }

    public static String chat(LlmConfig cfg, String system, String user, int maxTokens, double temperature) throws IOException {
        if (!cfg.ok()) {
            throw new IOException("尚未配置 AI（需要在「设置 → AI 设置」填入 Base URL、API Key 和模型）");
        }
        HttpURLConnection conn = null;
        try {
            URL url = new URL(endpoint(cfg.baseUrl));
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(60000);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Authorization", "Bearer " + cfg.apiKey.trim());
            conn.setRequestProperty("Accept", "application/json");
            JSONObject body = new JSONObject();
            body.put("model", cfg.model.trim());
            JSONArray messages = new JSONArray();
            JSONObject sys = new JSONObject();
            sys.put("role", "system");
            sys.put("content", system);
            messages.put(sys);
            JSONObject usr = new JSONObject();
            usr.put("role", "user");
            usr.put("content", user);
            messages.put(usr);
            body.put("messages", messages);
            body.put("temperature", temperature);
            body.put("max_tokens", maxTokens);
            byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
            OutputStream os = conn.getOutputStream();
            try {
                os.write(payload);
            } finally {
                os.close();
            }
            int code = conn.getResponseCode();
            InputStream in = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
            String resp = in == null ? "" : new String(readAll(in), StandardCharsets.UTF_8);
            if (code < 200 || code >= 300) {
                throw new IOException("AI 接口返回 HTTP " + code + "：" + shortErr(resp));
            }
            JSONObject obj = new JSONObject(resp);
            JSONArray choices = obj.optJSONArray("choices");
            if (choices == null || choices.length() == 0) {
                throw new IOException("AI 返回中没有 choices：" + shortErr(resp));
            }
            JSONObject msg = choices.getJSONObject(0).optJSONObject("message");
            String content = msg == null ? "" : msg.optString("content");
            if (content == null || content.trim().length() == 0) {
                throw new IOException("AI 返回了空内容");
            }
            recordUsage(cfg, obj, system, user, content);
            return content.trim();
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("AI 请求失败：" + e.getMessage());
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static void recordUsage(LlmConfig cfg, JSONObject response, String system, String user, String content) {
        long prompt = 0;
        long completion = 0;
        try {
            JSONObject u = response == null ? null : response.optJSONObject("usage");
            if (u != null) {
                prompt = u.optLong("prompt_tokens", u.optLong("input_tokens", 0L));
                completion = u.optLong("completion_tokens", u.optLong("output_tokens", 0L));
            }
        } catch (Throwable ignored) {
        }
        if (prompt <= 0) {
            prompt = Math.max(1L, (long) ((system == null ? 0 : system.length()) + (user == null ? 0 : user.length())) / 2L);
        }
        if (completion <= 0) {
            completion = Math.max(1L, (long) (content == null ? 0 : content.length()) / 2L);
        }
        USAGE_PROMPT.addAndGet(prompt);
        USAGE_COMPLETION.addAndGet(completion);
        USAGE_REQUESTS.incrementAndGet();
        double cost = (prompt / 1000000.0) * Math.max(0f, cfg.priceIn)
                + (completion / 1000000.0) * Math.max(0f, cfg.priceOut);
        // Local mirror for UI display; activities also read Prefs directly.
        LAST_PROMPT = prompt;
        LAST_COMPLETION = completion;
        LAST_COST = cost;
        if (Arbiter.app != null) {
            Prefs.addLlmUsage(Arbiter.app, prompt, completion, cost);
        }
    }

    private static volatile long LAST_PROMPT = 0L;
    private static volatile long LAST_COMPLETION = 0L;
    private static volatile double LAST_COST = 0d;

    public static long lastPromptTokens() {
        return LAST_PROMPT;
    }

    public static long lastCompletionTokens() {
        return LAST_COMPLETION;
    }

    public static double lastCost() {
        return LAST_COST;
    }

    /**
     * Multi-model entry point: use the configured model list in priority order (active model first),
     * verify it on first use when 自检 is enabled, and automatically fail over to the next backup
     * model when an API call fails. Usage is accumulated into Prefs so the UI can show the total
     * token consumption and estimated cost.
     */
    public static String chatAuto(Context c, String system, String user, int maxTokens, double temperature) throws IOException {
        bind(c);
        List<LlmConfig> models = Prefs.llmModels(c);
        if (models == null || models.isEmpty()) {
            throw new IOException("尚未配置 AI 模型");
        }
        int active = Math.max(0, Math.min(Prefs.llmActiveIndex(c), models.size() - 1));
        boolean autoSwitch = Prefs.llmAutoFailover(c);
        String lastError = "";
        int tries = autoSwitch ? models.size() : 1;
        for (int step = 0; step < tries; step++) {
            int idx = autoSwitch ? (active + step) % models.size() : active;
            LlmConfig cfg = models.get(idx);
            if (cfg == null || !cfg.ok()) {
                lastError = "AI 模型 " + (idx + 1) + " 配置不完整";
                continue;
            }
            try {
                if (Prefs.llmSelfCheck(c) && !verified.contains(sigOf(cfg))) {
                    // tiny self-check request; failure falls through to the next backup
                    chat(cfg, "只回复 OK", "OK", 4, 0.0);
                    verified.add(sigOf(cfg));
                }
                String out = chat(cfg, system, user, maxTokens, temperature);
                if (idx != active) {
                    Prefs.setLlmActiveIndex(c, idx);
                }
                return out;
            } catch (Throwable t) {
                lastError = t.getMessage() == null ? t.toString() : t.getMessage();
                verified.remove(sigOf(cfg));
            }
        }
        throw new IOException("AI 请求失败（已尝试 " + tries + " 个模型）：" + lastError);
    }

    private static final java.util.Set<String> verified = java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    private static String sigOf(LlmConfig cfg) {
        return (cfg.baseUrl == null ? "" : cfg.baseUrl.trim()) + "|" + (cfg.model == null ? "" : cfg.model.trim())
                + "|" + (cfg.apiKey == null ? "" : Integer.toHexString(cfg.apiKey.hashCode()));
    }

    /** Same as chat(), but persists the actual usage of this request into Prefs. */
    private static String chatWithUsage(LlmConfig cfg, String system, String user, int maxTokens, double temperature) throws IOException {
        String out = chat(cfg, system, user, maxTokens, temperature);
        Prefs.addLlmUsage(Arbiter.app, LAST_PROMPT, LAST_COMPLETION, LAST_COST);
        return out;
    }

    /** Small holder so chatAuto can persist usage without changing every existing call signature. */
    public static final class Arbiter {
        static Context app;
    }

    /** Bind the application context for usage persistence (called by NarrationGenerator / BookAi). */
    public static void bind(Context c) {
        if (c != null) {
            Arbiter.app = c.getApplicationContext();
        }
    }

    /** Quick connectivity check of one model configuration (used by the 自检 button). */
    public static boolean test(LlmConfig cfg) {
        try {
            chat(cfg, "只回复 OK", "OK", 4, 0.0);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static String shortErr(String resp) {
        if (resp == null) {
            return "";
        }
        String r = resp.replaceAll("\\s+", " ").trim();
        return r.length() > 240 ? r.substring(0, 240) + "…" : r;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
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

    /** Pulls the first JSON array/object out of a model reply (strips markdown fences and chatter). */
    public static String extractJson(String raw, char open, char close) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim();
        s = s.replace("```json", "```").replace("```JSON", "```");
        int fence = s.indexOf("```");
        if (fence >= 0) {
            int next = s.indexOf("```", fence + 3);
            if (next > fence) {
                s = s.substring(fence + 3, next).trim();
            }
        }
        int a = s.indexOf(open);
        int b = s.lastIndexOf(close);
        if (a >= 0 && b > a) {
            return s.substring(a, b + 1);
        }
        return null;
    }

    // ------------------------------------------------------------------ character extraction

    public static List<Characters.CharacterInfo> extractCharacters(LlmConfig cfg, String sample) throws Exception {
        String sys = "你是一个中文小说角色分析与配音导演助手。只输出 JSON，不要输出解释或 Markdown。";
        String user = "请从下面的小说片段中找出有名有姓、会说话或有重要行动的角色（最多 12 个，按重要程度排序）。"
                + "只输出 JSON 数组，每项格式："
                + "{\"name\":\"角色名\",\"aliases\":\"别名1,别名2\",\"gender\":\"男/女/未知\",\"age\":\"老/中/青/少/未知\","
                + "\"persona\":\"不超过 24 字的性格、身份与说话方式描述\","
                + "\"voice\":0到7的整数（内置中文声线编号：0-3 女声，4-7 男声，按性别与年龄选择）,"
                + "\"pitch\":0.85到1.15的小数（声调高低，老人偏低、少年偏高）,"
                + "\"rate\":0.85到1.15的小数（语速，老人与沉稳角色偏慢、急性子偏快）,"
                + "\"voiceLabel\":\"简短声线说明，如 温柔女声/沉稳男声/少年音\"}。"
                + "没有别名时 aliases 留空。voice 必须是 0-7 的整数。\n\n小说片段：\n" + sample;
        String reply = chat(cfg, sys, user, 2200, 0.2);
        String json = extractJson(reply, '[', ']');
        if (json == null) {
            throw new IOException("AI 没有返回 JSON 数组");
        }
        JSONArray arr = new JSONArray(json);
        List<Characters.CharacterInfo> out = new ArrayList<>();
        for (int i = 0; i < arr.length() && out.size() < 14; i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) {
                continue;
            }
            String name = o.optString("name", "").trim();
            if (name.length() < 1 || name.length() > 12) {
                continue;
            }
            boolean dup = false;
            for (Characters.CharacterInfo old : out) {
                if (old.name.equals(name)) {
                    dup = true;
                    break;
                }
            }
            if (dup) {
                continue;
            }
            Characters.CharacterInfo ci = new Characters.CharacterInfo();
            ci.id = out.size() + 1;
            ci.name = name;
            ci.aliases = o.optString("aliases", "").trim();
            String g = o.optString("gender", "").trim();
            if (g.contains("女") || g.toLowerCase(java.util.Locale.ROOT).contains("female")) {
                g = "女";
            } else if (g.contains("男") || g.toLowerCase(java.util.Locale.ROOT).contains("male")) {
                g = "男";
            } else {
                g = "";
            }
            ci.gender = g;
            ci.persona = o.optString("persona", "").trim();
            String age = o.optString("age", "").trim();
            String vRaw = o.optString("voice", "").trim();
            boolean voiceParsed = false;
            try {
                int vid = Integer.parseInt(vRaw);
                if (vid >= 0 && vid < LocalTts.SPEAKER_COUNT) {
                    // If the AI picked a female voice for a male character (or vice versa), correct it.
                    boolean femaleVoice = vid <= 3;
                    boolean mismatch = ("\u5973".equals(g) && !femaleVoice) || ("\u7537".equals(g) && femaleVoice);
                    ci.voice = mismatch ? Characters.voiceForGender(g, ci.id) : String.valueOf(vid);
                    voiceParsed = true;
                }
            } catch (Throwable ignored) {
            }
            if (!voiceParsed) {
                ci.voice = Characters.voiceForGender(ci.gender, ci.id);
            }
            ci.role = o.optString("voiceLabel", vRaw).trim();
            ci.color = Characters.PALETTE[out.size() % Characters.PALETTE.length];
            double[] p = defaultPitch(out.size());
            double pitch = parseNum(o, "pitch", p[0]);
            double rate = parseNum(o, "rate", p[1]);
            if (!o.has("pitch")) {
                if ("\u5973".equals(g)) {
                    pitch = 1.04 + (out.size() % 3) * 0.02;
                } else if ("\u7537".equals(g)) {
                    pitch = 0.92 - (out.size() % 3) * 0.02;
                }
            }
            if (age.contains("老") || age.contains("年长")) {
                pitch *= 0.92;
                rate *= 0.86;
            } else if (age.contains("少") || age.contains("童")) {
                pitch *= 1.08;
                rate *= 1.06;
            } else if (age.contains("中")) {
                pitch *= 0.98;
                rate *= 0.96;
            }
            pitch = Math.max(0.6, Math.min(1.5, pitch));
            rate = Math.max(0.70, Math.min(1.30, rate));
            ci.pitch = pitch;
            ci.rate = rate;
            out.add(ci);
        }
        if (out.isEmpty()) {
            throw new IOException("AI 未识别出角色");
        }
        return out;
    }

    private static double parseNum(JSONObject o, String key, double fallback) {
        try {
            if (!o.has(key)) {
                return fallback;
            }
            Object v = o.opt(key);
            if (v instanceof Number) {
                return ((Number) v).doubleValue();
            }
            return Double.parseDouble(String.valueOf(v).trim());
        } catch (Throwable t) {
            return fallback;
        }
    }

    /** Ask the LLM to set an emotion/performance direction for each script segment (通读 / 扮演读书). */
    public static void annotateEmotions(LlmConfig cfg, List<ScriptBuilder.Seg> segs,
                                        List<Characters.CharacterInfo> chars) throws Exception {
        if (segs == null || segs.isEmpty()) {
            return;
        }
        StringBuilder roster = new StringBuilder();
        if (chars != null) {
            for (Characters.CharacterInfo ci : chars) {
                if (roster.length() > 0) {
                    roster.append("；");
                }
                roster.append(ci.name);
                if (ci.gender != null && ci.gender.length() > 0) {
                    roster.append("(").append(ci.gender).append(")");
                }
                if (ci.persona != null && ci.persona.length() > 0) {
                    roster.append(": ").append(ci.persona);
                }
            }
        }
        int okBatches = 0;
        int batches = 0;
        int i = 0;
        while (i < segs.size()) {
            StringBuilder block = new StringBuilder();
            int start = i;
            int charsInBatch = 0;
            while (i < segs.size() && i - start < 24 && charsInBatch < 900) {
                ScriptBuilder.Seg s = segs.get(i);
                String spName = Characters.speakerName(s.speaker, chars);
                String text = s.text == null ? "" : s.text.replace("\n", " ").trim();
                if (text.length() > 80) {
                    text = text.substring(0, 80) + "…";
                }
                block.append(i).append("|").append(spName).append("|").append(text).append("\n");
                charsInBatch += text.length();
                i++;
            }
            batches++;
            String sys = "你是中文有声书配音导演。根据角色性别、年龄、性格与上下文，为每条台词/段落判断语气。只输出严格合法的 JSON 数组，不要输出解释。";
            String user = "角色表：" + (roster.length() == 0 ? "（未提供）" : roster.toString()) + "\n"
                    + "可选语气：neutral(平静), happy(开心), sad(悲伤), angry(生气), fear(恐惧), whisper(轻声/耳语), warm(温柔), urgent(急促)。\n"
                    + "请为下列编号的台词/段落分别给出最合适的语气，输出如 [{\"i\":0,\"e\":\"warm\"},{\"i\":1,\"e\":\"angry\"}]，"
                    + "每条都要有 i（编号）和 e（语气英文代号），不要改字、不要遗漏。\n\n" + block;
            try {
                String reply = chat(cfg, sys, user, 700, 0.3);
                String json = extractJson(reply, '[', ']');
                if (json == null) {
                    continue;
                }
                JSONArray arr = new JSONArray(json);
                boolean any = false;
                for (int k = 0; k < arr.length(); k++) {
                    JSONObject o = arr.optJSONObject(k);
                    if (o == null) {
                        continue;
                    }
                    int idx = o.optInt("i", -1);
                    String e = o.optString("e", o.optString("emotion", "")).trim().toLowerCase(java.util.Locale.ROOT);
                    if (idx >= 0 && idx < segs.size() && isEmotion(e)) {
                        segs.get(idx).emotion = e;
                        any = true;
                    }
                }
                if (any) {
                    okBatches++;
                }
            } catch (Throwable ignored) {
            }
        }
        if (batches > 0 && okBatches == 0) {
            throw new IOException("AI 语气分析没有返回有效结果");
        }
    }

    private static boolean isEmotion(String e) {
        return "neutral".equals(e) || "happy".equals(e) || "sad".equals(e) || "angry".equals(e)
                || "fear".equals(e) || "whisper".equals(e) || "warm".equals(e) || "urgent".equals(e);
    }

    private static double[] defaultPitch(int i) {
        double[] pitches = {0.90, 1.10, 0.96, 1.15, 1.02, 0.88, 1.12, 0.94, 1.06, 1.00, 0.92, 1.14, 0.98, 1.08};
        double[] rates = {0.96, 1.0, 0.98, 1.0, 1.02, 0.94, 0.98, 1.0, 1.0, 0.97, 0.95, 1.0, 0.99, 0.97};
        return new double[]{pitches[i % pitches.length], rates[i % rates.length]};
    }

    // ------------------------------------------------------------------ three-person commentary

    public static List<ScriptBuilder.Seg> threePersonChunk(LlmConfig cfg, String chunk, List<Characters.CharacterInfo> chars, int paraBase) throws Exception {
        StringBuilder names = new StringBuilder();
        if (chars != null) {
            for (Characters.CharacterInfo ci : chars) {
                if (names.length() > 0) {
                    names.append("、");
                }
                names.append(ci.name);
            }
        }
        String sys = "你是一位中文有声书的三人视角重述编剧。你只把故事改写成站在第三者（旁观者）角度重新讲述的版本，绝不照读原文。只输出严格合法的 JSON 数组，不要输出 Markdown 或任何额外文字。";
        String user = "已知角色：" + (names.length() == 0 ? "（未提供）" : names.toString()) + "\n"
                + "小说片段：\n" + chunk + "\n\n"
                + "请把这段改写成「三人视角重述故事」脚本，输出 JSON 数组，每个元素格式：{\"role\":\"narrator|analyst|companion\",\"text\":\"...\"}。\n"
                + "核心要求：\n"
                + "- 整个脚本是站在第三者（旁观者）的位置，把发生的事重新讲成一个故事，不是朗读原文，也不是读后感或逐句点评。\n"
                + "- 禁止照抄原文整句（人物名、地名等专有名词除外），必须用自己的话重新组织叙述；把直接引语改写成间接引语（例如「他说，……」）。\n"
                + "- 禁止出现「原文」「作者」「读者」「这一段」「本章」「我们」「我」这类出戏或第一人称的字眼。\n"
                + "角色分工：\n"
                + "1. narrator：讲述者。用第三人称把情节、动作和人物的话讲出来，保留关键动作与对白内容，不遗漏主要情节；\n"
                + "2. analyst：观察者。用第三人称简明点出人物关系、动机、处境或伏笔（1-3 句），不直接喊话听众；\n"
                + "3. companion：共情者。用旁观者/第三人称口吻表达共情、感叹或留下一个轻柔的悬念（1-2 句）；\n"
                + "4. 顺序自然交替：narrator 讲一段，analyst 与 companion 各接一两句，再回到 narrator；\n"
                + "5. 全部使用中文；不剧透这段之后的情节；总字数约为原文的 80%-120%；\n"
                + "6. 只输出 JSON 数组，不要出现任何其他文字。";
        String reply = chat(cfg, sys, user, 2400, 0.6);
        String json = extractJson(reply, '[', ']');
        if (json == null) {
            throw new IOException("AI 没有返回 JSON 数组");
        }
        JSONArray arr = new JSONArray(json);
        List<ScriptBuilder.Seg> out = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) {
                continue;
            }
            String role = o.optString("role", "narrator").trim().toLowerCase(Locale.ROOT);
            String text = o.optString("text", "").trim();
            if (text.length() == 0) {
                continue;
            }
            if (text.contains("原文") || text.contains("作者") || text.contains("读者") || text.contains("这一段") || text.contains("我们三个人")) {
                continue; // out-of-character / old-style commentary: drop it
            }
            int speaker;
            if ("analyst".equals(role)) {
                speaker = Characters.ANALYST;
            } else if ("companion".equals(role)) {
                speaker = Characters.COMPANION;
            } else {
                speaker = Characters.NARRATOR;
            }
            String em = o.optString("emotion", "").trim().toLowerCase(Locale.ROOT);
            if (!("neutral".equals(em) || "warm".equals(em) || "sad".equals(em) || "angry".equals(em) || "fear".equals(em)
                    || "whisper".equals(em) || "urgent".equals(em) || "happy".equals(em))) {
                em = "analyst".equals(role) ? "neutral" : "companion".equals(role) ? "warm" : "neutral";
            }
            out.add(new ScriptBuilder.Seg(speaker, paraBase, text, em, true));
        }
        if (out.isEmpty()) {
            throw new IOException("AI 返回的重述脚本为空");
        }
        return out;
    }

    // ------------------------------------------------------------------ bedtime rewrite

    public static String bedtimeChunk(LlmConfig cfg, String chunk) throws Exception {
        String sys = "你是一位温柔的睡前故事讲述者。只输出改写后的正文，不要标题、不要 Markdown、不要解释。";
        String user = "请把下面这段小说改写成适合睡前收听的温柔故事：保留主要人物和情节走向，弱化或略去暴力、血腥、惊悚、激烈冲突的描写，"
                + "用柔和、舒缓、简短的中文句子，第三人称，不要添加原文没有的新冲突，不要评论原文。"
                + "字数控制在原文的 70%-110%。直接输出改写后的正文。\n\n原文：\n" + chunk;
        String reply = chat(cfg, sys, user, 1800, 0.6);
        String s = reply.trim();
        if (s.startsWith("```")) {
            int nl = s.indexOf('\n');
            if (nl >= 0) {
                s = s.substring(nl + 1);
            }
            if (s.endsWith("```")) {
                s = s.substring(0, s.length() - 3);
            }
        }
        s = s.replaceAll("^[\"“]+|[\"”]+$", "").trim();
        if (s.length() < 10) {
            throw new IOException("AI 改写的睡前故事过短");
        }
        return s;
    }

    // ================================================================== v1.2 realtime modes

    public static final String MODE_READ = ScriptBuilder.MODE_READ;
    public static final String MODE_ROLE = ScriptBuilder.MODE_ROLE;
    public static final String MODE_SHUOKE = ScriptBuilder.MODE_THREE;
    public static final String MODE_BEDTIME = ScriptBuilder.MODE_BEDTIME;
    public static final String MODE_TRANSLATE = ScriptBuilder.MODE_TRANSLATE;

    /**
     * 翻译听：把一个预读窗口内的外文原文实时翻译为自然流畅的简体中文。
     * 只输出译文；后续由 NarrationGenerator 按「翻译听」缓存目录写入译文结果块并匹配中文声线朗读。
     */
    public static String translateChunk(Context c, String chunk) throws IOException {
        bind(c);
        String sys = "你是一位专业的文学译者与有声书编辑。你只输出翻译后的简体中文正文，不要标题、不要 Markdown、不要解释。";
        String user = "请把下面这段外文翻译成自然、流畅、适合中文朗读的简体中文：\n"
                + "1. 忠实原文的情节、人物、语气与信息，不增删、不改写、不概括；\n"
                + "2. 译文符合中文表达习惯，长句按语义断开，保留原文段落划分；\n"
                + "3. 人名、地名等专名在同一段内保持统一，可保留原文括号注一次；\n"
                + "4. 只输出译文正文，不要出现「译文」「原文」「翻译」等说明。\n\n原文：\n" + chunk;
        int maxTokens = Math.min(2600, Math.max(1200, chunk == null ? 1200 : chunk.length() * 2));
        String out = cleanPlain(chatAuto(c, sys, user, maxTokens, 0.3));
        if (out == null || out.trim().length() < 4) {
            throw new IOException("AI 翻译结果为空");
        }
        return out.trim();
    }

    /** Book genre strings returned by {@link #classifyGenre}. */
    public static final String GENRE_NOVEL = "小说";
    public static final String GENRE_EPIC = "史诗";
    public static final String GENRE_HISTORY = "史料";
    public static final String GENRE_MYSTERY = "悬疑";
    public static final String GENRE_HORROR = "恐怖";
    public static final String GENRE_ROMANCE = "爱情";
    public static final String GENRE_GENERAL = "一般文献";

    /**
     * Classify the book for mode gating and voice casting. 扮演读书 only applies to narrative
     * fiction / epic / drama; general documents, poetry collections, textbooks, contracts etc.
     * return {@link #GENRE_GENERAL} (or 史料) and are rejected with a dialog in role mode.
     */
    public static String classifyGenre(Context c, String sample) throws IOException {
        bind(c);
        String sys = "你是中文图书题材分类助手。只输出一个词，不要解释。";
        String user = "请判断下面文本属于哪一类，只能从这些词中选一个输出：小说、史诗、悬疑、恐怖、爱情、史料、一般文献。"
                + "有连续人物、对话和情节的虚构叙事→小说（按氛围可细分为悬疑/恐怖/爱情）；"
                + "长篇史诗、神话、英雄叙事诗→史诗；真实历史记载、地方志、学术论文、教材、说明书、合同、散文随笔、诗歌集、工具书→一般文献（真实史书也可标 史料）。\n\n文本：\n"
                + (sample == null ? "" : sample.substring(0, Math.min(2500, sample.length())));
        String reply = chatAuto(c, sys, user, 12, 0.0).trim();
        for (String g : new String[]{GENRE_EPIC, GENRE_MYSTERY, GENRE_HORROR, GENRE_ROMANCE, GENRE_HISTORY, GENRE_NOVEL, GENRE_GENERAL}) {
            if (reply.contains(g)) {
                return g;
            }
        }
        return GENRE_NOVEL;
    }

    /** Heuristic fallback used when AI is unavailable or fails. */
    public static String guessGenre(String text) {
        String s = text == null ? "" : text;
        int quotes = 0;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '\u201C' || ch == '\u300C' || ch == '\u2018' || ch == '"') {
                quotes++;
            }
        }
        double ratio = s.length() == 0 ? 0 : (double) quotes / s.length();
        if (ratio > 0.004 || s.contains("道：") || s.contains("说道") || s.contains("问道")) {
            if (s.contains("恐怖") || s.contains("鬼") || s.contains("尸") || s.contains("阴森")) {
                return GENRE_HORROR;
            }
            if (s.contains("悬疑") || s.contains("凶手") || s.contains("侦探") || s.contains("谜")) {
                return GENRE_MYSTERY;
            }
            if (s.contains("爱") || s.contains("情") || s.contains("恋")) {
                return GENRE_ROMANCE;
            }
            return GENRE_EPIC;
        }
        if (s.contains("志") || s.contains("传") || s.contains("史") || s.contains("记")) {
            return GENRE_HISTORY;
        }
        return GENRE_GENERAL;
    }

    /** True when 扮演读书 supports this genre (narrative fiction / epic). */
    public static boolean roleSupported(String genre) {
        return GENRE_NOVEL.equals(genre) || GENRE_EPIC.equals(genre) || GENRE_MYSTERY.equals(genre)
                || GENRE_HORROR.equals(genre) || GENRE_ROMANCE.equals(genre);
    }

    /** Genre → narrator pitch/rate/emotion palette for 通读. */
    public static double[] genreVoiceMood(String genre) {
        if (GENRE_MYSTERY.equals(genre)) {
            return new double[]{0.90, 0.94}; // deep, slower, measured
        }
        if (GENRE_HORROR.equals(genre)) {
            return new double[]{0.86, 0.90};
        }
        if (GENRE_ROMANCE.equals(genre)) {
            return new double[]{1.02, 0.96};
        }
        if (GENRE_EPIC.equals(genre)) {
            return new double[]{0.92, 0.94};
        }
        if (GENRE_HISTORY.equals(genre)) {
            return new double[]{0.94, 0.96};
        }
        return new double[]{0.96, 0.98};
    }

    /**
     * 通读 AI 整理：fix OCR / garbled characters, restore sentence order and punctuation,
     * keep every word of the original story (no rewriting). Returns cleaned plain text.
     */
    public static String cleanChunk(Context c, String chunk) throws IOException {
        bind(c);
        String sys = "你是中文有声书文稿整理助手。只输出整理后的正文，不要解释、不要标题、不要 Markdown。";
        String user = "请整理下面这段书稿，供通读朗读使用：\n"
                + "1. 修正明显的 OCR 乱码、错字、重复字、断行错位与标点错误，恢复正确的段落和句子顺序；\n"
                + "2. 严格保留原文内容与语句，不得改写、删减、概括或添加情节；\n"
                + "3. 把长句按语义断成适合朗读的节奏（可调整标点），输出纯文本；\n"
                + "4. 不要输出任何说明。\n\n原文：\n" + chunk;
        String out = cleanPlain(chatAuto(c, sys, user, 1600, 0.1));
        if (out.length() < Math.max(4, chunk.trim().length() / 3)) {
            return chunk;
        }
        return out;
    }

    /**
     * 扮演读书 AI 分析：high-precision narrator vs character segmentation with voice direction
     * (personality, age, emotional state, story stage). Returns segments with speaker name and
     * optional pitch/rate hints. Falls back to the local rule-based script on malformed output.
     */
    public static List<ScriptBuilder.Seg> roleChunk(Context c, String chunk, List<Characters.CharacterInfo> chars,
                                                    int paraBase) throws IOException {
        bind(c);
        StringBuilder roster = new StringBuilder();
        if (chars != null) {
            for (Characters.CharacterInfo ci : chars) {
                if (roster.length() > 0) {
                    roster.append("；");
                }
                roster.append(ci.name);
                if (ci.aliases != null && ci.aliases.trim().length() > 0) {
                    roster.append("（别名:").append(ci.aliases.trim()).append("）");
                }
                if (ci.gender != null && ci.gender.length() > 0) {
                    roster.append("·").append(ci.gender);
                }
                if (ci.persona != null && ci.persona.length() > 0) {
                    roster.append("·").append(ci.persona);
                }
            }
        }
        String sys = "你是中文有声书配音导演与剧本分轨助手。只输出严格合法的 JSON 数组，不要输出 Markdown 或任何解释。";
        String user = "角色表：" + (roster.length() == 0 ? "（未识别，可按文中人名）" : roster.toString()) + "\n"
                + "请把下面这段原文拆成朗读脚本，输出 JSON 数组，每项格式："
                + "{\"speaker\":\"旁白 或 角色名\",\"text\":\"原文内容\",\"emotion\":\"neutral|happy|sad|angry|fear|whisper|warm|urgent\",\"pitch\":0.85-1.15,\"rate\":0.85-1.15}。\n"
                + "硬性要求：\n"
                + "- 必须逐句分辨旁白与人物对白：引号内或冒号后的说话内容是人物，其余叙述、动作、心理描写都是「旁白」；\n"
                + "- 不得改写原文，不得增删内容，不得改变小说/史诗的段落结构与顺序（只做分轨）；\n"
                + "- 说话人必须来自角色表；只有确实无法判断说话人时才写「旁白」；\n"
                + "- pitch/rate 要综合人物性别、年龄、性格、成长变化与当前故事阶段推断（例如少年偏高偏快，长者偏低偏慢，虚弱时更慢更轻）。\n\n原文：\n" + chunk;
        String reply = chatAuto(c, sys, user, 2400, 0.2);
        String json = extractJson(reply, '[', ']');
        if (json == null) {
            throw new IOException("AI 没有返回角色分轨 JSON");
        }
        JSONArray arr;
        try {
            arr = new JSONArray(json);
        } catch (org.json.JSONException je) {
            throw new IOException("AI 角色分轨 JSON 解析失败：" + je.getMessage());
        }
        List<ScriptBuilder.Seg> out = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) {
                continue;
            }
            String sp = o.optString("speaker", "旁白").trim();
            String text = o.optString("text", "").trim();
            if (text.length() == 0) {
                continue;
            }
            int speaker = Characters.NARRATOR;
            if (!("旁白".equals(sp) || "narrator".equalsIgnoreCase(sp) || "Narrator".equals(sp) || sp.length() == 0)) {
                Characters.CharacterInfo ci = matchChar(sp, chars);
                if (ci != null) {
                    speaker = ci.id;
                }
            }
            String em = o.optString("emotion", "neutral").trim().toLowerCase(Locale.ROOT);
            if (!isEmotion(em)) {
                em = "neutral";
            }
            double pitch = o.optDouble("pitch", 0.0);
            double rate = o.optDouble("rate", 0.0);
            if (pitch > 0 && rate > 0) {
                Characters.CharacterInfo ci = Characters.byId(speaker, chars);
                if (ci != null && (ci.pitch <= 0 || Math.abs(ci.pitch - 1.0) < 0.001)) {
                    // remember AI-inferred voice direction for future chunks / UI
                    // (only when the character still has the default neutral value)
                    ci.pitch = Math.max(0.72, Math.min(1.35, pitch));
                    ci.rate = Math.max(0.72, Math.min(1.35, rate));
                }
            }
            out.add(new ScriptBuilder.Seg(speaker, paraBase, text, em, i == 0));
        }
        if (out.isEmpty()) {
            throw new IOException("AI 角色分轨为空");
        }
        return out;
    }

    private static Characters.CharacterInfo matchChar(String name, List<Characters.CharacterInfo> chars) {
        if (name == null || chars == null) {
            return null;
        }
        String n = name.trim();
        if (n.startsWith("「") || n.startsWith("“")) {
            n = n.substring(1);
        }
        if (n.endsWith("」") || n.endsWith("”") || n.endsWith("说") || n.endsWith("道")) {
            n = n.substring(0, n.length() - 1);
        }
        for (Characters.CharacterInfo ci : chars) {
            if (ci == null || ci.name == null) {
                continue;
            }
            if (ci.name.equals(n) || n.equals(ci.name)) {
                return ci;
            }
            if (ci.aliases != null) {
                for (String a : ci.aliases.split("[,，、;；\\s]+")) {
                    if (a != null && a.trim().length() > 0 && a.trim().equals(n)) {
                        return ci;
                    }
                }
            }
        }
        return null;
    }

    /**
     * 说书 AI 改编：re-tell the chunk as a storyteller script (single 说书 voice, strong rhythm
     * 抑扬顿挫), accurate to the original plot but using storytelling phrasing.
     */
    public static List<ScriptBuilder.Seg> shuokeChunk(Context c, String chunk, List<Characters.CharacterInfo> chars,
                                                      int paraBase) throws IOException {
        bind(c);
        String sys = "你是一位中文说书人。你把小说原文改编成可以直接开口讲述的「说书文」，只输出说书文正文，不要标题、不要 Markdown、不要解释。";
        String user = "请把下面原文改编成适合一位说书人朗读的「说书文」：\n"
                + "1. 内容必须准确：人物、事件、因果、关键对白与数字不能编造或遗漏；\n"
                + "2. 采用传统说书的讲述口吻：句子短促有力、长短句交错、节奏鲜明、抑扬顿挫；可适度使用「话说」「且说」「只见」「谁知」「这正是」等衔接语，但不要滥用，不要照搬大段原文；\n"
                + "3. 直接引语可改成更生动的转述或保留为短对白，情绪转折处用短句停顿；\n"
                + "4. 篇幅约为原文的 85%-125%，使用中文；\n"
                + "5. 只输出说书文，不要出现「原文」「作者」「读者」「本章」「我们」等字眼。\n\n原文：\n" + chunk;
        String reply = chatAuto(c, sys, user, 1800, 0.55);
        String body = cleanPlain(reply);
        List<ScriptBuilder.Seg> out = splitStorytell(body, paraBase);
        if (out.isEmpty()) {
            throw new IOException("AI 说书文为空");
        }
        return out;
    }

    private static List<ScriptBuilder.Seg> splitStorytell(String body, int paraBase) {
        List<ScriptBuilder.Seg> out = new ArrayList<>();
        if (body == null) {
            return out;
        }
        String[] paras = body.split("\\n+");
        int p = paraBase;
        for (String para : paras) {
            String t = para.trim();
            if (t.length() == 0) {
                continue;
            }
            // split at sentence ends into 1-2 sentence beats with a light storytelling cadence
            StringBuilder cur = new StringBuilder();
            int idx = 0;
            for (int i = 0; i < t.length(); i++) {
                char ch = t.charAt(i);
                cur.append(ch);
                boolean end = ch == '。' || ch == '！' || ch == '？' || ch == '!' || ch == '?' || ch == '…' || ch == '；';
                if (end && cur.length() >= 12) {
                    out.add(new ScriptBuilder.Seg(Characters.NARRATOR, p, cur.toString().trim(),
                            idx % 5 == 3 ? "warm" : "neutral", idx == 0));
                    cur.setLength(0);
                    idx++;
                }
            }
            if (cur.length() > 0) {
                String tail = cur.toString().trim();
                if (tail.length() > 0) {
                    out.add(new ScriptBuilder.Seg(Characters.NARRATOR, p, tail, "warm", idx == 0));
                }
            }
            p++;
        }
        return out;
    }

    /**
     * 哄睡故事 AI 改编：based on the original, add gentle "磨耳朵" language rhythm and
     * psychological guidance (breathing, relaxation, imagery) naturally woven into the story.
     */
    public static String bedtimeChunk(Context c, String chunk, String prevTail) throws IOException {
        bind(c);
        String sys = "你是一位擅长儿童与成人睡前安抚的故事讲述者，同时懂睡眠心理学。只输出改编后的故事正文，不要标题、不要 Markdown、不要解释。";
        String user = "请把下面原文改写成适合哄睡的故事片段：\n"
                + "1. 以原文的人物和情节为基础，保留主要走向，但弱化/略去暴力、血腥、恐怖、激烈冲突与强刺激转折；\n"
                + "2. 自然融入「磨耳朵」：使用重复而有韵律的短句、叠词、排比、拟声词、押韵，让孩子/听者乐于反复听；\n"
                + "3. 自然融入心理学引导：把缓慢呼吸、身体放松、安全感、温暖想象、情绪接纳等引导嵌进故事情节与人物动作里，不要说教；\n"
                + "4. 句子柔和、简短，语速感受平缓，结尾逐渐安静、收束；不要添加原文没有的新冲突；\n"
                + "5. 篇幅约为原文的 75%-110%，纯中文正文；\n"
                + (prevTail != null && prevTail.trim().length() > 0 ? "上文结尾（仅用于自然衔接，不要复述）：" + prevTail.trim() + "\n" : "")
                + "\n原文：\n" + chunk;
        String reply = chatAuto(c, sys, user, 2000, 0.65);
        String s = cleanPlain(reply);
        if (s.length() < 10) {
            throw new IOException("AI 改写的哄睡故事过短");
        }
        return s;
    }

    private static String cleanPlain(String reply) {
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
        s = s.replaceAll("^[\"“]+|[\"”]+$", "").trim();
        return s;
    }

    /** Human-readable token/cost summary used in 高级与开发者 page. */
    public static String usageSummary(Context c) {
        long pin = Prefs.llmUsagePrompt(c);
        long pout = Prefs.llmUsageCompletion(c);
        double cost = Prefs.llmUsageCost(c);
        long req = Prefs.llmUsageRequests(c);
        return "累计请求 " + req + " 次 · 输入 " + pin + " tokens · 输出 " + pout
                + " tokens · 预估花销 ¥" + String.format(Locale.US, "%.4f", cost);
    }
}
