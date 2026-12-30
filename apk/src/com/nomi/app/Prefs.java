package com.nomi.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Local-only preferences (API keys never leave the device except to the user-configured endpoints). */
public final class Prefs {

    private static final String NAME = "nomi";

    private Prefs() {
    }

    public static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    // ---------- reading / playback ----------
    public static float fontSize(Context c) {
        return sp(c).getFloat("font_size", 18f);
    }

    public static void setFontSize(Context c, float v) {
        sp(c).edit().putFloat("font_size", v).apply();
    }

    public static String lastMode(Context c) {
        return sp(c).getString("last_mode", ScriptBuilder.MODE_READ);
    }

    public static void setLastMode(Context c, String mode) {
        sp(c).edit().putString("last_mode", mode).apply();
    }

    // ---------- ambience ----------
    public static boolean ambEnabled(Context c) {
        return sp(c).getBoolean("amb_enabled", false);
    }

    public static void setAmbEnabled(Context c, boolean v) {
        sp(c).edit().putBoolean("amb_enabled", v).apply();
    }

    public static String ambTrack(Context c) {
        return sp(c).getString("amb_track", "rain");
    }

    public static void setAmbTrack(Context c, String id) {
        sp(c).edit().putString("amb_track", id).apply();
    }

    public static int ambVolume(Context c) {
        return sp(c).getInt("amb_volume", 25);
    }

    public static void setAmbVolume(Context c, int v) {
        sp(c).edit().putInt("amb_volume", Math.max(0, Math.min(100, v))).apply();
    }

    // ---------- sleep timer / ambience extras ----------
    public static boolean sleepChapterEnd(Context c) {
        return sp(c).getBoolean("sleep_chapter_end", false);
    }

    public static void setSleepChapterEnd(Context c, boolean v) {
        sp(c).edit().putBoolean("sleep_chapter_end", v).apply();
    }

    // ---------- music player / separate volumes (v0.6.0) ----------
    /** Whether the imported-music layer starts automatically together with narration. */
    public static boolean musicEnabled(Context c) {
        return sp(c).getBoolean("music_enabled", false);
    }

    public static void setMusicEnabled(Context c, boolean v) {
        sp(c).edit().putBoolean("music_enabled", v).apply();
    }

    /** File name (inside filesDir/music) of the last selected music track. */
    public static String musicTrack(Context c) {
        return sp(c).getString("music_track", "");
    }

    public static void setMusicTrack(Context c, String name) {
        sp(c).edit().putString("music_track", name == null ? "" : name).apply();
    }

    /** Volume of the imported-music layer, 0..100 (independent from noise and narration). */
    public static int musicVolume(Context c) {
        return Math.max(0, Math.min(100, sp(c).getInt("music_volume", 60)));
    }

    public static void setMusicVolume(Context c, int v) {
        sp(c).edit().putInt("music_volume", Math.max(0, Math.min(100, v))).apply();
    }

    /** Volume of narration (TTS) itself, 0..100; scales every voice engine. */
    public static int narrationVolume(Context c) {
        return Math.max(0, Math.min(100, sp(c).getInt("narration_volume", 100)));
    }

    public static void setNarrationVolume(Context c, int v) {
        sp(c).edit().putInt("narration_volume", Math.max(0, Math.min(100, v))).apply();
    }

    // ---------- per-song LRC offset (seconds; positive = lyrics later, negative = earlier) ----------
    public static float lrcOffsetSec(Context c, String fileName) {
        if (c == null || fileName == null || fileName.length() == 0) {
            return 0f;
        }
        try {
            float v = sp(c).getFloat("lrc_offset_" + fileName, 0f);
            return Math.max(-30f, Math.min(30f, v));
        } catch (Throwable t) {
            return 0f;
        }
    }

    public static void setLrcOffsetSec(Context c, String fileName, float sec) {
        if (c == null || fileName == null || fileName.length() == 0) {
            return;
        }
        float v = Math.max(-30f, Math.min(30f, sec));
        v = Math.round(v * 10f) / 10f;
        sp(c).edit().putFloat("lrc_offset_" + fileName, v).apply();
    }

    /** Remove saved lyric offset (used when deleting a song's .lrc). */
    public static void clearLrcOffset(Context c, String fileName) {
        if (c == null || fileName == null || fileName.length() == 0) {
            return;
        }
        sp(c).edit().remove("lrc_offset_" + fileName).apply();
    }

    // ---------- sound protection / volume balance (v0.9.3) ----------
    /**
     * 「平衡音量」开关（默认关闭）：只有开启后才检测本应用各音频层音量（朗读 / 纯音乐 / 白噪声）并为后续
     * 自动平衡音量积累数据；关闭时完全跳过本应用音量检测，节省电量。
     */
    public static boolean balanceVolume(Context c) {
        // v1.2: 默认开启动态稳定音量（类似 YouTube 稳定音量），可在设置中关闭。
        return sp(c).getBoolean("balance_volume", true);
    }

    public static void setBalanceVolume(Context c, boolean v) {
        sp(c).edit().putBoolean("balance_volume", v).apply();
    }

    // ---------- built-in update check (GitHub Releases, v0.6.0) ----------
    public static long updateLastCheck(Context c) {
        return sp(c).getLong("update_last_check", 0L);
    }

    public static void setUpdateLastCheck(Context c, long ms) {
        sp(c).edit().putLong("update_last_check", ms).apply();
    }

    /** Latest version the user chose to skip (remembers "稍后" for automatic prompts). */
    public static String updateSkipVersion(Context c) {
        return sp(c).getString("update_skip_version", "");
    }

    public static void setUpdateSkipVersion(Context c, String version) {
        sp(c).edit().putString("update_skip_version", version == null ? "" : version).apply();
    }

    // ---------- TTS providers ----------
    public static List<TtsProviders.Provider> providers(Context c) {
        List<TtsProviders.Provider> out = new ArrayList<>();
        String raw = sp(c).getString("providers", "");
        if (raw != null && raw.length() > 0) {
            try {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    out.add(TtsProviders.Provider.fromJson(arr.getJSONObject(i)));
                }
            } catch (Exception ignored) {
            }
        }
        boolean hasSystem = false;
        boolean hasBuiltin = false;
        boolean hasNomi = false;
        for (TtsProviders.Provider p : out) {
            if ("system".equals(p.id)) {
                hasSystem = true;
            } else if ("builtin".equals(p.id)) {
                hasBuiltin = true;
            } else if (TtsProviders.NOMI_ID.equals(p.id) || "nomi".equals(p.type)) {
                hasNomi = true;
                if (TtsProviders.NOMI_ID.equals(p.id)) {
                    p.id = TtsProviders.NOMI_ID;
                    p.type = "nomi";
                }
            }
        }
        if (!hasSystem) {
            out.add(0, TtsProviders.systemProvider());
        }
        if (!hasNomi) {
            int at = 0;
            for (int i = 0; i < out.size(); i++) {
                if ("system".equals(out.get(i).id)) {
                    at = i + 1;
                    break;
                }
            }
            out.add(at, TtsProviders.nomiProvider());
        }
        if (!hasBuiltin) {
            int at = 0;
            for (int i = 0; i < out.size(); i++) {
                if ("system".equals(out.get(i).id)
                        || TtsProviders.NOMI_ID.equals(out.get(i).id)) {
                    at = i + 1;
                }
            }
            out.add(at, TtsProviders.builtinProvider());
        }
        return out;
    }

    public static void saveProviders(Context c, List<TtsProviders.Provider> list) {
        JSONArray arr = new JSONArray();
        for (TtsProviders.Provider p : list) {
            arr.put(p.toJson());
        }
        sp(c).edit().putString("providers", arr.toString()).apply();
    }

    public static String activeProviderId(Context c) {
        // v1.1.0: 默认使用系统朗读（内置）；离线语音与 nomi_tts 由用户在设置里选择。
        return sp(c).getString("active_provider", "system");
    }

    public static void setActiveProviderId(Context c, String id) {
        sp(c).edit().putString("active_provider", id).apply();
    }

    public static TtsProviders.Provider activeProvider(Context c) {
        List<TtsProviders.Provider> list = providers(c);
        String id = activeProviderId(c);
        for (TtsProviders.Provider p : list) {
            if (p.id.equals(id)) {
                // v1.1.0: nomi_tts 是 PRO 专享；未开通 PRO 时自动回退系统朗读（已保存的选择保留，
                // 等 PRO 生效后再次使用）。
                if ("nomi".equals(p.type) && !MeTab.isProActive(c)) {
                    break;
                }
                return p;
            }
        }
        return TtsProviders.systemProvider();
    }

    // ---------- playback speed & voice tone (v0.5.0, widened for Kokoro v1.1-zh) ----------
    /** Narration speed range: 0.25x (very slow) .. 4.0x (very fast). */
    public static final float SPEED_MIN = 0.25f;
    public static final float SPEED_MAX = 4.00f;
    /** Voice pitch range: 0.30x (very deep) .. 3.00x (very high) — about 3.3 octaves (10x). */
    public static final float PITCH_MIN = 0.30f;
    public static final float PITCH_MAX = 3.00f;

    /** Global narration speed multiplier, 0.25 .. 4.0 (applied on top of mode / emotion / character rate). */
    public static float playbackSpeed(Context c) {
        return clamp(sp(c).getFloat("playback_speed", 1.0f), SPEED_MIN, SPEED_MAX);
    }

    public static void setPlaybackSpeed(Context c, float v) {
        sp(c).edit().putFloat("playback_speed", clamp(v, SPEED_MIN, SPEED_MAX)).apply();
    }

    /** Global voice tone multiplier applied to pitch, 0.30 .. 3.00 (wide range: deep male/elder ~ low, bright female/child ~ high). */
    public static float voicePitch(Context c) {
        return clamp(sp(c).getFloat("voice_pitch", 1.0f), PITCH_MIN, PITCH_MAX);
    }

    public static void setVoicePitch(Context c, float v) {
        sp(c).edit().putFloat("voice_pitch", clamp(v, PITCH_MIN, PITCH_MAX)).apply();
    }

    // ---------- v2: narrator voice chosen in the 音色与语速 panel (internal 0..7, never shown in UI) ----------
    public static String narratorVoice(Context c) {
        return sp(c).getString("narrator_voice", "");
    }

    public static boolean hasNarratorVoice(Context c) {
        String v = narratorVoice(c);
        return v != null && v.length() > 0;
    }

    public static void setNarratorVoice(Context c, String voice) {
        sp(c).edit().putString("narrator_voice", voice == null ? "" : voice).apply();
    }

    // ---------- pure music playback mode (v0.9.0) ----------
    /** "loop_all" (default) | "loop_one" | "order" | "shuffle". */
    public static String musicPlayMode(Context c) {
        return sp(c).getString("music_play_mode", "loop_all");
    }

    public static void setMusicPlayMode(Context c, String mode) {
        sp(c).edit().putString("music_play_mode", mode == null ? "loop_all" : mode).apply();
    }

    // ---------- last playback target (lets the player console resume after the service stopped) ----------
    public static String lastBookId(Context c) {
        return sp(c).getString("last_book_id", "");
    }

    public static int lastPlayChapter(Context c) {
        return Math.max(0, sp(c).getInt("last_play_chapter", 0));
    }

    public static int lastPlaySeg(Context c) {
        return Math.max(0, sp(c).getInt("last_play_seg", 0));
    }

    public static String lastPlayMode(Context c) {
        return sp(c).getString("last_play_mode", ScriptBuilder.MODE_READ);
    }

    public static void setLastPlay(Context c, String bookId, int chapter, int seg, String mode) {
        sp(c).edit()
                .putString("last_book_id", bookId == null ? "" : bookId)
                .putInt("last_play_chapter", Math.max(0, chapter))
                .putInt("last_play_seg", Math.max(0, seg))
                .putString("last_play_mode", mode == null ? ScriptBuilder.MODE_READ : mode)
                .apply();
    }

    // ---------- sleep timer behaviour ----------
    /** false: timer stops playback and asks whether to restart; true: timer exits the app. */
    public static boolean timerExit(Context c) {
        return sp(c).getBoolean("timer_exit", false);
    }

    public static void setTimerExit(Context c, boolean v) {
        sp(c).edit().putBoolean("timer_exit", v).apply();
    }

    /** Upper bound for the sleep timer, matching the custom 1–480 minute input in the timer sheet. */
    public static final int TIMER_MAX_MINUTES = 480;

    public static int timerLastMinutes(Context c) {
        return Math.max(1, Math.min(TIMER_MAX_MINUTES, sp(c).getInt("timer_last_minutes", 15)));
    }

    public static void setTimerLastMinutes(Context c, int minutes) {
        sp(c).edit().putInt("timer_last_minutes", Math.max(1, Math.min(TIMER_MAX_MINUTES, minutes))).apply();
    }

    /** Set when a "stop playback" timer fires so the next resumed activity asks whether to restart it. */
    public static boolean pendingRepeat(Context c) {
        return sp(c).getBoolean("timer_pending_repeat", false);
    }

    public static void setPendingRepeat(Context c, boolean v) {
        sp(c).edit().putBoolean("timer_pending_repeat", v).apply();
    }

    /** Set when an "exit app" timer fires so background activities close themselves on next resume. */
    public static boolean timerExitPending(Context c) {
        return sp(c).getBoolean("timer_exit_pending", false);
    }

    public static void setTimerExitPending(Context c, boolean v) {
        sp(c).edit().putBoolean("timer_exit_pending", v).apply();
    }

    // ---------- reading typography (pure reading mode except fontSize, which reuses font_size) ----------
    /** Line spacing multiplier, 1.2 .. 2.4. */
    public static float readLineSpacing(Context c) {
        return clamp(sp(c).getFloat("read_line_spacing", 1.75f), 1.2f, 2.4f);
    }

    public static void setReadLineSpacing(Context c, float v) {
        sp(c).edit().putFloat("read_line_spacing", clamp(v, 1.2f, 2.4f)).apply();
    }

    /** Paragraph spacing in dp, 0 .. 36. */
    public static float readParaSpacing(Context c) {
        return clamp(sp(c).getFloat("read_para_spacing", 14f), 0f, 36f);
    }

    public static void setReadParaSpacing(Context c, float v) {
        sp(c).edit().putFloat("read_para_spacing", clamp(v, 0f, 36f)).apply();
    }

    /** Reading theme: ink | night | paper | sepia | green. */
    public static String readTheme(Context c) {
        return sp(c).getString("read_theme", "ink");
    }

    public static void setReadTheme(Context c, String theme) {
        sp(c).edit().putString("read_theme", theme == null ? "ink" : theme).apply();
    }

    /** Reading font: serif | sans. */
    public static String readFont(Context c) {
        return sp(c).getString("read_font", "serif");
    }

    public static void setReadFont(Context c, String font) {
        sp(c).edit().putString("read_font", font == null ? "serif" : font).apply();
    }

    /** First-line indent of Chinese paragraphs. */
    public static boolean readIndent(Context c) {
        return sp(c).getBoolean("read_indent", true);
    }

    public static void setReadIndent(Context c, boolean v) {
        sp(c).edit().putBoolean("read_indent", v).apply();
    }

    /** True: paginated reading with simulated paper page-turn (default). False: continuous scroll. */
    public static boolean readPaged(Context c) {
        return sp(c).getBoolean("read_paged", true);
    }

    public static void setReadPaged(Context c, boolean v) {
        sp(c).edit().putBoolean("read_paged", v).apply();
    }

    /** Page margins in dp, 12 .. 40. */
    public static float readMargin(Context c) {
        return clamp(sp(c).getFloat("read_margin", 22f), 12f, 40f);
    }

    public static void setReadMargin(Context c, float v) {
        sp(c).edit().putFloat("read_margin", clamp(v, 12f, 40f)).apply();
    }

    private static float clamp(float v, float lo, float hi) {
        if (Float.isNaN(v)) {
            return lo;
        }
        return Math.max(lo, Math.min(hi, v));
    }

    // ---------- LLM (OpenAI-compatible chat completions) ----------
    public static String llmBase(Context c) {
        return sp(c).getString("llm_base", "https://api.openai.com/v1");
    }

    public static String llmKey(Context c) {
        return sp(c).getString("llm_key", "");
    }

    public static String llmModel(Context c) {
        return sp(c).getString("llm_model", "gpt-4o-mini");
    }

    public static void setLlm(Context c, String base, String key, String model) {
        sp(c).edit()
                .putString("llm_base", base == null ? "" : base.trim())
                .putString("llm_key", key == null ? "" : key.trim())
                .putString("llm_model", model == null ? "" : model.trim())
                .apply();
    }

    /** 书稿整理费用预估：输入价格（元 / 百万 tokens）。0 表示未填写，仅显示 token 估算。 */
    public static float llmPriceIn(Context c) {
        return clamp(sp(c).getFloat("llm_price_in", 0f), 0f, 100000f);
    }

    /** 书稿整理费用预估：输出价格（元 / 百万 tokens）。 */
    public static float llmPriceOut(Context c) {
        return clamp(sp(c).getFloat("llm_price_out", 0f), 0f, 100000f);
    }

    public static void setLlmPrices(Context c, float in, float out) {
        sp(c).edit()
                .putFloat("llm_price_in", clamp(in, 0f, 100000f))
                .putFloat("llm_price_out", clamp(out, 0f, 100000f))
                .apply();
    }

    /** 入睡自动渐弱（默认 true）：睡眠定时到点前 8 秒把音量淡出；关闭则直接停止。 */
    public static boolean sleepFade(Context c) {
        return sp(c).getBoolean("sleep_fade", true);
    }

    public static void setSleepFade(Context c, boolean v) {
        sp(c).edit().putBoolean("sleep_fade", v).apply();
    }

    /** 朗读时显示原文（默认 true）：播放页歌词层显示当前章节的原文句子。 */
    public static boolean showOriginalText(Context c) {
        return sp(c).getBoolean("show_text", true);
    }

    public static void setShowOriginalText(Context c, boolean v) {
        sp(c).edit().putBoolean("show_text", v).apply();
    }

    // ---------- 本月聆听时长统计（真实播放毫秒，仅保存在本机） ----------
    private static String listenKey(Context c) {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        return String.format(java.util.Locale.US, "listen_ms_%04d-%02d",
                cal.get(java.util.Calendar.YEAR), cal.get(java.util.Calendar.MONTH) + 1);
    }

    public static long listenMsThisMonth(Context c) {
        return Math.max(0L, sp(c).getLong(listenKey(c), 0L));
    }

    public static void addListenMs(Context c, long deltaMs) {
        if (c == null || deltaMs <= 0) {
            return;
        }
        String k = listenKey(c);
        sp(c).edit().putLong(k, Math.max(0L, sp(c).getLong(k, 0L) + deltaMs)).apply();
    }

    public static String listenMsThisMonthLabel(Context c) {
        long ms = listenMsThisMonth(c);
        long mins = ms / 60000L;
        if (mins <= 0) {
            return "0 分钟";
        }
        if (mins < 60) {
            return mins + " 分钟";
        }
        return (mins / 60) + " 小时 " + (mins % 60) + " 分";
    }

    // ---------- v1.1.0: background keep-alive & sleep timer persistence ----------
    public static long sleepTimerEnd(Context c) {
        return sp(c).getLong("sleep_end", 0L);
    }

    public static String sleepTimerLabel(Context c) {
        return sp(c).getString("sleep_label", "");
    }

    public static void setSleepTimerState(Context c, long endElapsed, String label) {
        sp(c).edit()
                .putLong("sleep_end", Math.max(0L, endElapsed))
                .putString("sleep_label", label == null ? "" : label)
                .apply();
    }

    /** True while the pure-music player was playing or paused (used to restore after process death). */
    public static boolean musicActive(Context c) {
        return sp(c).getBoolean("music_active", false);
    }

    public static boolean musicPausedState(Context c) {
        return sp(c).getBoolean("music_paused", false);
    }

    public static void setMusicActive(Context c, boolean active, boolean paused) {
        sp(c).edit()
                .putBoolean("music_active", active)
                .putBoolean("music_paused", paused)
                .apply();
    }

    public static String musicPlaylist(Context c) {
        return sp(c).getString("music_playlist", "all");
    }

    public static void setMusicPlaylist(Context c, String id) {
        sp(c).edit().putString("music_playlist", id == null || id.length() == 0 ? "all" : id).apply();
    }

    public static LlmClient.LlmConfig llm(Context c) {
        LlmClient.LlmConfig cfg = new LlmClient.LlmConfig();
        cfg.baseUrl = llmBase(c);
        cfg.apiKey = llmKey(c);
        cfg.model = llmModel(c);
        cfg.priceIn = llmPriceIn(c);
        cfg.priceOut = llmPriceOut(c);
        cfg.name = cfg.model;
        return cfg;
    }

    // ---------- v1.2: 多 AI 模型（最多 3 个）、故障自动切换、自检与用量统计 ----------
    public static final int LLM_MAX_MODELS = 3;

    /** Active model index 0..2. */
    public static int llmActiveIndex(Context c) {
        return Math.max(0, Math.min(LLM_MAX_MODELS - 1, sp(c).getInt("llm_active_index", 0)));
    }

    public static void setLlmActiveIndex(Context c, int idx) {
        sp(c).edit().putInt("llm_active_index", Math.max(0, Math.min(LLM_MAX_MODELS - 1, idx))).apply();
    }

    /** Self-check before use: run a tiny ping when the model has not been verified recently. */
    public static boolean llmSelfCheck(Context c) {
        return sp(c).getBoolean("llm_self_check", true);
    }

    public static void setLlmSelfCheck(Context c, boolean v) {
        sp(c).edit().putBoolean("llm_self_check", v).apply();
    }

    /** Automatically switch to the next backup model when the current API is unavailable. */
    public static boolean llmAutoFailover(Context c) {
        return sp(c).getBoolean("llm_auto_failover", true);
    }

    public static void setLlmAutoFailover(Context c, boolean v) {
        sp(c).edit().putBoolean("llm_auto_failover", v).apply();
    }

    /** Saved model list (max 3). Falls back to the legacy single-model fields. */
    public static List<LlmClient.LlmConfig> llmModels(Context c) {
        List<LlmClient.LlmConfig> out = new ArrayList<>();
        String raw = sp(c).getString("llm_models", "");
        if (raw != null && raw.length() > 0) {
            try {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length() && out.size() < LLM_MAX_MODELS; i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) {
                        continue;
                    }
                    LlmClient.LlmConfig cfg = new LlmClient.LlmConfig();
                    cfg.name = o.optString("name", "");
                    cfg.baseUrl = o.optString("base", "");
                    cfg.apiKey = o.optString("key", "");
                    cfg.model = o.optString("model", "");
                    cfg.priceIn = (float) o.optDouble("priceIn", 0);
                    cfg.priceOut = (float) o.optDouble("priceOut", 0);
                    if (cfg.baseUrl.length() > 0 || cfg.apiKey.length() > 0 || cfg.model.length() > 0) {
                        out.add(cfg);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (out.isEmpty()) {
            out.add(llm(c));
        }
        return out;
    }

    public static void saveLlmModels(Context c, List<LlmClient.LlmConfig> models) {
        JSONArray arr = new JSONArray();
        if (models != null) {
            for (int i = 0; i < models.size() && arr.length() < LLM_MAX_MODELS; i++) {
                LlmClient.LlmConfig m = models.get(i);
                if (m == null) {
                    continue;
                }
                try {
                    JSONObject o = new JSONObject();
                    o.put("name", m.name == null ? "" : m.name);
                    o.put("base", m.baseUrl == null ? "" : m.baseUrl);
                    o.put("key", m.apiKey == null ? "" : m.apiKey);
                    o.put("model", m.model == null ? "" : m.model);
                    o.put("priceIn", m.priceIn);
                    o.put("priceOut", m.priceOut);
                    arr.put(o);
                } catch (Throwable ignored) {
                }
            }
        }
        sp(c).edit().putString("llm_models", arr.toString()).apply();
        // Keep legacy fields in sync with the first usable model.
        if (models != null && !models.isEmpty()) {
            LlmClient.LlmConfig m0 = models.get(0);
            if (m0 != null) {
                setLlm(c, m0.baseUrl, m0.apiKey, m0.model);
                setLlmPrices(c, m0.priceIn, m0.priceOut);
            }
        }
    }

    /** Primary configured model (for UI display). */
    public static LlmClient.LlmConfig llmPrimary(Context c) {
        List<LlmClient.LlmConfig> ms = llmModels(c);
        int idx = Math.min(llmActiveIndex(c), ms.size() - 1);
        return ms.get(Math.max(0, idx));
    }

    // ---------- v1.2.0+: 「翻译听」小开关（不是独立朗读模式）----------
    /** 原文 AI 朗读时是否开启「翻译听」：按预读窗口把外文实时翻译为中文并匹配中文声线。 */
    public static boolean translateListen(Context c) {
        return sp(c).getBoolean("translate_listen", false);
    }

    public static void setTranslateListen(Context c, boolean on) {
        sp(c).edit().putBoolean("translate_listen", on).apply();
    }

    // ---------- v1.3: 在线曲库（Jamendo 官方 API v3）Client ID，可留空 ----------
    public static String jamendoClientId(Context c) {
        String s = sp(c).getString("jamendo_client_id", "");
        return s == null ? "" : s.trim();
    }

    public static void setJamendoClientId(Context c, String id) {
        sp(c).edit().putString("jamendo_client_id", id == null ? "" : id.trim()).apply();
    }

    // ---- token usage & estimated cost (cumulative, stored locally) ----
    public static long llmUsagePrompt(Context c) {
        return Math.max(0L, sp(c).getLong("llm_usage_prompt", 0L));
    }

    public static long llmUsageCompletion(Context c) {
        return Math.max(0L, sp(c).getLong("llm_usage_completion", 0L));
    }

    public static double llmUsageCost(Context c) {
        return Math.max(0d, sp(c).getFloat("llm_usage_cost", 0f));
    }

    public static long llmUsageRequests(Context c) {
        return Math.max(0L, sp(c).getLong("llm_usage_requests", 0L));
    }

    public static void addLlmUsage(Context c, long prompt, long completion, double cost) {
        if (c == null) {
            return;
        }
        SharedPreferences.Editor e = sp(c).edit();
        e.putLong("llm_usage_prompt", llmUsagePrompt(c) + Math.max(0L, prompt));
        e.putLong("llm_usage_completion", llmUsageCompletion(c) + Math.max(0L, completion));
        e.putFloat("llm_usage_cost", (float) (llmUsageCost(c) + Math.max(0d, cost)));
        e.putLong("llm_usage_requests", llmUsageRequests(c) + 1L);
        e.apply();
    }

    public static void resetLlmUsage(Context c) {
        sp(c).edit()
                .putLong("llm_usage_prompt", 0L)
                .putLong("llm_usage_completion", 0L)
                .putFloat("llm_usage_cost", 0f)
                .putLong("llm_usage_requests", 0L)
                .apply();
    }

    // ---------- v1.2: 缓存管理 / 定期清理 ----------
    /** 0 = never auto clean, otherwise clean cached AI text older than N days. */
    public static int cacheAutoCleanDays(Context c) {
        return Math.max(0, Math.min(365, sp(c).getInt("cache_auto_clean_days", 7)));
    }

    public static void setCacheAutoCleanDays(Context c, int days) {
        sp(c).edit().putInt("cache_auto_clean_days", Math.max(0, Math.min(365, days))).apply();
    }

    /** Soft cap for AI cache per book (MB); 0 = unlimited. */
    public static int cacheMaxMb(Context c) {
        return Math.max(0, Math.min(2048, sp(c).getInt("cache_max_mb", 120)));
    }

    public static void setCacheMaxMb(Context c, int mb) {
        sp(c).edit().putInt("cache_max_mb", Math.max(0, Math.min(2048, mb))).apply();
    }

    public static long cacheLastClean(Context c) {
        return sp(c).getLong("cache_last_clean", 0L);
    }

    public static void setCacheLastClean(Context c, long ms) {
        sp(c).edit().putLong("cache_last_clean", Math.max(0L, ms)).apply();
    }

    // ---------- v1.2: 按模式记住所选声线 / Pro 声线自定义 ----------
    public static String modeVoice(Context c, String mode) {
        return sp(c).getString("mode_voice_" + (mode == null ? "read" : mode), "");
    }

    public static void setModeVoice(Context c, String mode, String voice) {
        sp(c).edit().putString("mode_voice_" + (mode == null ? "read" : mode), voice == null ? "" : voice).apply();
    }

    public static boolean voiceCustomEnabled(Context c) {
        return sp(c).getBoolean("voice_custom_enabled", false);
    }

    public static void setVoiceCustomEnabled(Context c, boolean v) {
        sp(c).edit().putBoolean("voice_custom_enabled", v).apply();
    }

    /** Pro custom voice: pitch/rate/warmth offsets layered on top of the chosen base voice. */
    public static float voiceCustomPitch(Context c) {
        return clamp(sp(c).getFloat("voice_custom_pitch", 1.0f), 0.5f, 1.8f);
    }

    public static void setVoiceCustomPitch(Context c, float v) {
        sp(c).edit().putFloat("voice_custom_pitch", clamp(v, 0.5f, 1.8f)).apply();
    }

    public static float voiceCustomRate(Context c) {
        return clamp(sp(c).getFloat("voice_custom_rate", 1.0f), 0.6f, 1.6f);
    }

    public static void setVoiceCustomRate(Context c, float v) {
        sp(c).edit().putFloat("voice_custom_rate", clamp(v, 0.6f, 1.6f)).apply();
    }

    public static float voiceCustomWarmth(Context c) {
        return clamp(sp(c).getFloat("voice_custom_warmth", 0f), 0f, 1f);
    }

    public static void setVoiceCustomWarmth(Context c, float v) {
        sp(c).edit().putFloat("voice_custom_warmth", clamp(v, 0f, 1f)).apply();
    }

    public static String voiceCustomName(Context c) {
        return sp(c).getString("voice_custom_name", "我的专属声线");
    }

    public static void setVoiceCustomName(Context c, String name) {
        sp(c).edit().putString("voice_custom_name", name == null || name.trim().length() == 0 ? "我的专属声线" : name.trim()).apply();
    }

    // ---------- v1.2: 歌词第三方兜底来源（默认关闭） ----------
    public static boolean thirdPartyLyricsEnabled(Context c) {
        return sp(c).getBoolean("lyrics_third_party_net", false);
    }

    public static void setThirdPartyLyricsEnabled(Context c, boolean v) {
        sp(c).edit().putBoolean("lyrics_third_party_net", v).apply();
    }
}
