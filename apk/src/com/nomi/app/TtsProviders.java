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

/** TTS providers: built-in system TTS, built-in offline neural voice, OpenAI-compatible, ElevenLabs, custom HTTP. */
public final class TtsProviders {

    public static class Provider {
        public String id = "";
        public String name = "";
        public String type = "system"; // system | builtin | openai | elevenlabs | custom
        public String baseUrl = "";
        public String apiKey = "";
        public String model = "";
        public String voice = "";
        public String voiceAnalyst = "";
        public String voiceCompanion = "";
        public String bodyTemplate = "";
        public String headersJson = "";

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
            headers.put("Authorization", "Bearer " + p.apiKey.trim());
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
