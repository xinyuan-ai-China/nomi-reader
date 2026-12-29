package com.nomi.app;

import android.content.Context;
import android.util.Base64;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;

/** TTS providers: built-in system TTS, nomi_tts (PRO), built-in offline neural voice, OpenAI-compatible, ElevenLabs, custom HTTP. */
public final class TtsProviders {

    public static final String NOMI_ID = "nomi_tts";
    public static final String NOMI_NAME = "nomi_tts（PRO专享）";

    /** One relay/agent endpoint for nomi_tts (OpenAI-compatible /audio/speech). */
    public static class Proxy {
        public String name = "";
        public String baseUrl = "";
        public String apiKey = "";
        public boolean enabled = true;

        public JSONObject toJson() {
            try {
                JSONObject o = new JSONObject();
                o.put("name", name == null ? "" : name);
                o.put("baseUrl", baseUrl == null ? "" : baseUrl);
                o.put("apiKey", apiKey == null ? "" : apiKey);
                o.put("enabled", enabled);
                return o;
            } catch (Exception e) {
                return new JSONObject();
            }
        }

        public static Proxy fromJson(JSONObject o) {
            Proxy x = new Proxy();
            if (o == null) {
                return x;
            }
            x.name = o.optString("name", "");
            x.baseUrl = o.optString("baseUrl", "");
            x.apiKey = o.optString("apiKey", "");
            x.enabled = o.optBoolean("enabled", true);
            return x;
        }
    }

    public static class Provider {
        public String id = "";
        public String name = "";
        public String type = "system"; // system | nomi | builtin | openai | elevenlabs | custom
        public String baseUrl = "";
        public String apiKey = "";
        public String model = "";
        public String voice = "";
        public String voiceAnalyst = "";
        public String voiceCompanion = "";
        public String bodyTemplate = "";
        public String headersJson = "";
        /** nomi_tts only: JSON array of relays/agents: [{name,baseUrl,apiKey,enabled}]. */
        public String proxiesJson = "";

        public JSONObject toJson() {
            try {
                JSONObject o = new JSONObject();
                o.put("id", id);
                o.put("name", name);
                o.put("type", type);
                o.put("baseUrl", baseUrl);
                o.put("apiKey", apiKey);
                o.put("model", model);
                o.put("voice", voice);
                o.put("voiceAnalyst", voiceAnalyst);
                o.put("voiceCompanion", voiceCompanion);
                o.put("bodyTemplate", bodyTemplate);
                o.put("headersJson", headersJson);
                o.put("proxiesJson", proxiesJson);
                return o;
            } catch (Exception e) {
                return new JSONObject();
            }
        }

        public static Provider fromJson(JSONObject o) {
            Provider p = new Provider();
            p.id = o.optString("id");
            p.name = o.optString("name");
            p.type = o.optString("type", "system");
            p.baseUrl = o.optString("baseUrl");
            p.apiKey = o.optString("apiKey");
            p.model = o.optString("model");
            p.voice = o.optString("voice");
            p.voiceAnalyst = o.optString("voiceAnalyst");
            p.voiceCompanion = o.optString("voiceCompanion");
            p.bodyTemplate = o.optString("bodyTemplate");
            p.headersJson = o.optString("headersJson");
            p.proxiesJson = o.optString("proxiesJson");
            return p;
        }

        public String typeLabel() {
            if ("openai".equals(type)) {
                return "OpenAI 兼容";
            }
            if ("elevenlabs".equals(type)) {
                return "ElevenLabs";
            }
            if ("custom".equals(type)) {
                return "自定义 HTTP";
            }
            if ("builtin".equals(type)) {
                return "内置离线语音";
            }
            if ("nomi".equals(type)) {
                return "PRO 专享";
            }
            return "系统 TTS";
        }
    }

    private TtsProviders() {
    }

    public static Provider systemProvider() {
        Provider p = new Provider();
        p.id = "system";
        p.name = "系统朗读（内置）";
        p.type = "system";
        return p;
    }

    /** Built-in offline neural TTS shipped inside the APK (sherpa-onnx + Kokoro-82M-v1.1-zh int8 multilingual). */
    public static Provider builtinProvider() {
        Provider p = new Provider();
        p.id = "builtin";
        p.name = "诺眠离线语音（内置）";
        p.type = "builtin";
        return p;
    }

    /** v1.1.0 nomi_tts（PRO 专享）：接口与 API Key 预留，可配置多条启用中的代理线路。 */
    public static Provider nomiProvider() {
        Provider p = new Provider();
        p.id = NOMI_ID;
        p.name = NOMI_NAME;
        p.type = "nomi";
        p.model = "tts-1";
        p.voice = "alloy";
        return p;
    }

    /** Parse the user-friendly line format: 名称 | Base URL | API Key | 启用(1/0) — one relay per line. */
    public static String proxiesToLines(String json) {
        StringBuilder sb = new StringBuilder();
        for (Proxy x : parseProxies(json)) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(x.name == null ? "" : x.name).append(" | ")
                    .append(x.baseUrl == null ? "" : x.baseUrl).append(" | ")
                    .append(x.apiKey == null ? "" : x.apiKey).append(" | ")
                    .append(x.enabled ? "1" : "0");
        }
        return sb.toString();
    }

    /** Parse lines "名称 | Base URL | API Key | 启用(1/0)". '#' starts a comment line. */
    public static String linesToProxies(String lines) {
        org.json.JSONArray arr = new org.json.JSONArray();
        if (lines != null) {
            String[] rows = lines.split("\\r?\\n");
            for (String row : rows) {
                String t = row == null ? "" : row.trim();
                if (t.length() == 0 || t.startsWith("#")) {
                    continue;
                }
                String[] parts = t.split("\\|", -1);
                Proxy x = new Proxy();
                if (parts.length >= 4) {
                    x.name = parts[0].trim();
                    x.baseUrl = parts[1].trim();
                    x.apiKey = parts[2].trim();
                    String en = parts[3].trim().toLowerCase(Locale.ROOT);
                    x.enabled = !("0".equals(en) || "false".equals(en) || "off".equals(en) || "否".equals(en) || "停用".equals(en));
                } else if (parts.length == 3) {
                    x.name = parts[0].trim();
                    x.baseUrl = parts[1].trim();
                    x.apiKey = parts[2].trim();
                    x.enabled = true;
                } else if (parts.length == 2) {
                    x.name = parts[0].trim();
                    x.baseUrl = parts[1].trim();
                    x.enabled = true;
                } else {
                    x.name = "线路 " + (arr.length() + 1);
                    x.baseUrl = parts[0].trim();
                    x.enabled = true;
                }
                if (x.baseUrl.length() == 0) {
                    continue;
                }
                arr.put(x.toJson());
            }
        }
        return arr.toString();
    }

    /** Parse proxiesJson; tolerant of legacy JSON arrays and line format. */
    public static java.util.List<Proxy> parseProxies(String json) {
        java.util.List<Proxy> out = new java.util.ArrayList<>();
        if (json == null || json.trim().length() == 0) {
            return out;
        }
        String raw = json.trim();
        if (!raw.startsWith("[")) {
            raw = linesToProxies(raw);
        }
        try {
            org.json.JSONArray arr = new org.json.JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) {
                    out.add(Proxy.fromJson(o));
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /** Candidate endpoints for nomi_tts: the legacy single baseUrl (if set) plus enabled proxies. */
    private static java.util.List<Proxy> nomiCandidates(Provider p) {
        java.util.List<Proxy> out = new java.util.ArrayList<>();
        for (Proxy x : parseProxies(p.proxiesJson)) {
            if (x.enabled && x.baseUrl != null && x.baseUrl.trim().startsWith("http")) {
                out.add(x);
            }
        }
        if (out.isEmpty() && p.baseUrl != null && p.baseUrl.trim().startsWith("http")) {
            Proxy x = new Proxy();
            x.name = "默认线路";
            x.baseUrl = p.baseUrl.trim();
            x.apiKey = p.apiKey == null ? "" : p.apiKey;
            x.enabled = true;
            out.add(x);
        }
        return out;
    }

    public static int enabledProxyCount(Provider p) {
        return p == null ? 0 : nomiCandidates(p).size();
    }

    public static String md5(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] d = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) {
                sb.append(String.format(Locale.US, "%02x", b & 0xff));
            }
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(s.hashCode());
        }
    }

    /** Synthesize one segment to a local cache file (blocking). Never called for type=system. */
    public static File synthesize(Context ctx, Provider p, String text, String voice, double speed,
                                  String emotion, double pitch) throws IOException {
        if (p == null || text == null || text.trim().length() == 0) {
            throw new IOException("空文本");
        }
        double sp = Math.max(0.25, Math.min(4.0, speed));
        String key = p.id + "|" + p.type + "|" + p.baseUrl + "|" + p.model + "|" + (voice == null ? "" : voice)
                + "|" + sp + "|" + emotion + "|" + pitch + "|" + text;
        File dir = new File(ctx.getCacheDir(), "tts");
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("无法创建缓存目录");
        }
        File cache = new File(dir, md5(key) + ".audio");
        if (cache.exists() && cache.length() > 0) {
            return cache;
        }
        byte[] audio;
        if ("openai".equals(p.type)) {
            audio = openaiSpeech(p, text, voice, sp);
        } else if ("elevenlabs".equals(p.type)) {
            audio = elevenSpeech(p, text, voice);
        } else if ("custom".equals(p.type)) {
            audio = customSpeech(p, text, voice, sp, emotion, pitch);
        } else if ("nomi".equals(p.type)) {
            audio = nomiSpeech(p, text, voice, sp, emotion);
        } else {
            throw new IOException("该提供商不需要云端合成: " + p.type);
        }
        if (audio == null || audio.length < 64) {
            throw new IOException("TTS 返回的音频为空");
        }
        File part = new File(dir, cache.getName() + ".part");
        OutputStream os = new FileOutputStream(part);
        try {
            os.write(audio);
        } finally {
            os.close();
        }
        if (cache.exists()) {
            //noinspection ResultOfMethodCallIgnored
            cache.delete();
        }
        if (!part.renameTo(cache)) {
            throw new IOException("无法写入语音缓存");
        }
        return cache;
    }

    private static String trimSlash(String s) {
        String b = s == null ? "" : s.trim();
        while (b.endsWith("/")) {
            b = b.substring(0, b.length() - 1);
        }
        return b;
    }

    // ------------------------------------------------------------------ OpenAI-compatible /audio/speech

    private static byte[] openaiSpeech(Provider p, String text, String voice, double speed) throws IOException {
        String base = trimSlash(p.baseUrl);
        if (base.length() == 0) {
            base = "https://api.openai.com/v1";
        }
        String url;
        if (base.endsWith("/audio/speech")) {
            url = base;
        } else if (base.endsWith("/v1") || base.endsWith("/v2") || base.endsWith("/api/v1")) {
            url = base + "/audio/speech";
        } else {
            url = base + "/v1/audio/speech";
        }
        String model = p.model == null || p.model.trim().length() == 0 ? "tts-1" : p.model.trim();
        String v = voice != null && voice.trim().length() > 0 ? voice.trim() : (p.voice != null && p.voice.trim().length() > 0 ? p.voice.trim() : "alloy");
        try {
            JSONObject body = new JSONObject();
            body.put("model", model);
            body.put("input", text);
            body.put("voice", v);
            body.put("speed", Math.max(0.25, Math.min(4.0, speed)));
            body.put("response_format", "mp3");
            java.util.HashMap<String, String> headers = new java.util.HashMap<>();
            if (p.apiKey != null && p.apiKey.trim().length() > 0) {
                headers.put("Authorization", "Bearer " + p.apiKey.trim());
            }
            headers.put("Content-Type", "application/json; charset=utf-8");
            headers.put("Accept", "audio/mpeg, application/octet-stream");
            Resp r = http("POST", url, body.toString().getBytes(StandardCharsets.UTF_8), headers);
            if (r.code < 200 || r.code >= 300) {
                throw new IOException("TTS 服务返回 HTTP " + r.code + "：" + shortText(r.body));
            }
            String ct = r.contentType == null ? "" : r.contentType.toLowerCase(Locale.ROOT);
            if (ct.contains("json") || ct.contains("text/")) {
                throw new IOException("TTS 服务没有返回音频：" + shortText(r.body));
            }
            return r.body;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("TTS 请求失败：" + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ nomi_tts (PRO, multi-proxy)

    private static final java.util.concurrent.atomic.AtomicInteger NOMI_RR = new java.util.concurrent.atomic.AtomicInteger(0);

    /** Try enabled relay/agent lines in round-robin order; fail over to the next line on any error. */
    private static byte[] nomiSpeech(Provider p, String text, String voice, double speed, String emotion) throws IOException {
        java.util.List<Proxy> lines = nomiCandidates(p);
        if (lines.isEmpty()) {
            throw new IOException("nomi_tts 尚未配置可用线路（请在「设置 → 高级与开发者 → 朗读引擎 → nomi_tts」填写 Base URL / API Key 并启用至少一条线路）");
        }
        int start = Math.abs(NOMI_RR.getAndIncrement() % lines.size());
        IOException last = null;
        for (int k = 0; k < lines.size(); k++) {
            Proxy line = lines.get((start + k) % lines.size());
            Provider sub = new Provider();
            sub.id = p.id;
            sub.name = p.name;
            sub.type = "openai";
            sub.baseUrl = line.baseUrl;
            sub.apiKey = line.apiKey != null && line.apiKey.trim().length() > 0 ? line.apiKey : (p.apiKey == null ? "" : p.apiKey);
            sub.model = p.model == null || p.model.trim().length() == 0 ? "tts-1" : p.model;
            sub.voice = voice != null && voice.trim().length() > 0 ? voice : p.voice;
            try {
                byte[] audio = openaiSpeech(sub, text, sub.voice, speed);
                if (audio != null && audio.length >= 64) {
                    return audio;
                }
                last = new IOException("线路「" + line.name + "」返回空音频");
            } catch (Throwable t) {
                String m = t.getMessage() == null ? t.toString() : t.getMessage();
                last = new IOException("线路「" + line.name + "」失败：" + m);
            }
        }
        throw last != null ? last : new IOException("nomi_tts 所有线路均不可用");
    }

    // ------------------------------------------------------------------ ElevenLabs

    private static byte[] elevenSpeech(Provider p, String text, String voice) throws IOException {
        String base = trimSlash(p.baseUrl);
        if (base.length() == 0) {
            base = "https://api.elevenlabs.io/v1";
        }
        String v = voice != null && voice.trim().length() > 0 ? voice.trim() : (p.voice != null && p.voice.trim().length() > 0 ? p.voice.trim() : "21m00Tcm4TlvDq8ikWAM");
        String url = base.contains("/text-to-speech") ? base : base + "/text-to-speech/" + v + "?output_format=mp3_44100_128";
        try {
            JSONObject body = new JSONObject();
            body.put("text", text);
            body.put("model_id", p.model == null || p.model.trim().length() == 0 ? "eleven_multilingual_v2" : p.model.trim());
            JSONObject vs = new JSONObject();
            vs.put("stability", 0.5);
            vs.put("similarity_boost", 0.75);
            body.put("voice_settings", vs);
            java.util.HashMap<String, String> headers = new java.util.HashMap<>();
            headers.put("xi-api-key", p.apiKey.trim());
            headers.put("Content-Type", "application/json; charset=utf-8");
            headers.put("Accept", "audio/mpeg");
            Resp r = http("POST", url, body.toString().getBytes(StandardCharsets.UTF_8), headers);
            if (r.code < 200 || r.code >= 300) {
                throw new IOException("ElevenLabs 返回 HTTP " + r.code + "：" + shortText(r.body));
            }
            return r.body;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("ElevenLabs 请求失败：" + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ custom HTTP

    private static byte[] customSpeech(Provider p, String text, String voice, double speed, String emotion, double pitch) throws IOException {
        String url = p.baseUrl == null ? "" : p.baseUrl.trim();
        if (url.length() == 0 || !url.startsWith("http")) {
            throw new IOException("自定义 TTS 未填写请求地址");
        }
        String template = p.bodyTemplate == null || p.bodyTemplate.trim().length() == 0
                ? "{\"text\":\"{{text}}\",\"voice\":\"{{voice}}\",\"speed\":{{speed}}}"
                : p.bodyTemplate.trim();
        String body = template
                .replace("{{text}}", jsonEsc(text))
                .replace("{{voice}}", jsonEsc(voice == null ? "" : voice))
                .replace("{{emotion}}", jsonEsc(emotion == null ? "" : emotion))
                .replace("{{model}}", jsonEsc(p.model == null ? "" : p.model))
                .replace("{{apiKey}}", jsonEsc(p.apiKey == null ? "" : p.apiKey))
                .replace("{{speed}}", String.format(Locale.US, "%.2f", speed))
                .replace("{{pitch}}", String.format(Locale.US, "%.2f", pitch));
        java.util.HashMap<String, String> headers = new java.util.HashMap<>();
        if (p.headersJson != null && p.headersJson.trim().length() > 0) {
            try {
                JSONObject ho = new JSONObject(p.headersJson);
                Iterator<String> it = ho.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    String val = ho.optString(k);
                    val = val.replace("{{apiKey}}", p.apiKey == null ? "" : p.apiKey).replace("{{model}}", p.model == null ? "" : p.model);
                    headers.put(k, val);
                }
            } catch (Exception e) {
                throw new IOException("自定义请求头不是合法 JSON：" + e.getMessage());
            }
        }
        boolean hasCt = false;
        for (String k : headers.keySet()) {
            if ("content-type".equalsIgnoreCase(k)) {
                hasCt = true;
            }
        }
        if (!hasCt) {
            headers.put("Content-Type", "application/json; charset=utf-8");
        }
        try {
            Resp r = http("POST", url, body.getBytes(StandardCharsets.UTF_8), headers);
            if (r.code < 200 || r.code >= 300) {
                throw new IOException("自定义 TTS 返回 HTTP " + r.code + "：" + shortText(r.body));
            }
            String ct = r.contentType == null ? "" : r.contentType.toLowerCase(Locale.ROOT);
            boolean looksJson = ct.contains("json") || (r.body.length > 0 && r.body[0] == '{' && (ct.length() == 0 || ct.contains("text")));
            if (looksJson) {
                String s = new String(r.body, StandardCharsets.UTF_8);
                JSONObject o = new JSONObject(s);
                String audioUrl = o.optString("audio_url", o.optString("url", ""));
                String b64 = o.optString("audio_base64", o.optString("audio", o.optString("data", "")));
                if (audioUrl.startsWith("http")) {
                    Resp ar = http("GET", audioUrl, null, new java.util.HashMap<String, String>());
                    if (ar.code < 200 || ar.code >= 300) {
                        throw new IOException("下载自定义 TTS 音频失败 HTTP " + ar.code);
                    }
                    return ar.body;
                }
                if (b64.length() > 32) {
                    if (b64.startsWith("data:") && b64.contains(",")) {
                        b64 = b64.substring(b64.indexOf(',') + 1);
                    }
                    return Base64.decode(b64, Base64.DEFAULT);
                }
                throw new IOException("自定义 TTS 的 JSON 响应中没有 audio_url / audio_base64");
            }
            return r.body;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("自定义 TTS 请求失败：" + e.getMessage());
        }
    }

    private static String jsonEsc(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (ch < 0x20) {
                        sb.append(String.format(Locale.US, "\\u%04x", (int) ch));
                    } else {
                        sb.append(ch);
                    }
            }
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ HTTP helper

    private static class Resp {
        int code;
        byte[] body;
        String contentType;
    }

    private static Resp http(String method, String url, byte[] body, Map<String, String> headers) throws IOException {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(120000);
            conn.setRequestMethod(method);
            conn.setInstanceFollowRedirects(true);
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    conn.setRequestProperty(e.getKey(), e.getValue());
                }
            }
            if (body != null) {
                conn.setDoOutput(true);
                if (conn.getRequestProperty("Content-Length") == null) {
                    conn.setFixedLengthStreamingMode(body.length);
                }
                OutputStream os = conn.getOutputStream();
                try {
                    os.write(body);
                } finally {
                    os.close();
                }
            }
            Resp r = new Resp();
            r.code = conn.getResponseCode();
            r.contentType = conn.getContentType();
            InputStream in = r.code >= 200 && r.code < 400 ? conn.getInputStream() : conn.getErrorStream();
            r.body = in == null ? new byte[0] : readAll(in);
            return r;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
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

    private static String shortText(byte[] body) {
        if (body == null || body.length == 0) {
            return "";
        }
        String s = new String(body, StandardCharsets.UTF_8).replaceAll("\\s+", " ").trim();
        return s.length() > 240 ? s.substring(0, 240) + "…" : s;
    }
}
