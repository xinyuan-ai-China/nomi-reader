package com.nomi.app;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.media.AudioAttributes;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * System TextToSpeech wrapper with multi-engine fallback.
 *
 * Why: the default TextToSpeech(Context, listener) constructor only binds the engine stored in
 * Settings.Secure.TTS_DEFAULT_SYNTH. On many phones that value is empty or points to an engine
 * that is disabled / has no Chinese voice data, so init returns ERROR even though another TTS
 * engine is installed and working. We therefore try the system default first, then every engine
 * advertised through "android.intent.action.TTS_SERVICE", and prefer an engine that actually
 * supports Chinese. A per-engine timeout avoids hanging forever on a broken engine.
 *
 * All callbacks are delivered on the main thread. speak() before init finishes keeps the latest
 * request and speaks it right after init.
 */
public final class SystemSpeaker {

    public interface Listener {
        void onReady(boolean ok);

        void onStart(String uttId);

        void onDone(String uttId);

        void onError(String uttId, String message);
    }

    private static final long INIT_TIMEOUT_MS = 7000L;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Listener listener;
    private final Context app;
    private final List<String> candidates = new ArrayList<>();

    private int index = -1;
    private int gen = 0;
    private String currentPkg = "";
    private String fallbackEngine = "";
    private String lastError = "";
    private boolean languageOk = false;
    private boolean ready = false;
    private boolean failed = false;
    private boolean released = false;

    private TextToSpeech tts;
    private TextToSpeech fallbackTts;
    private Runnable currentTimeout;

    private String pendingText;
    private String pendingId;
    private float pendingPitch = 1f;
    private float pendingRate = 1f;
    private float pendingVolume = 1f;

    public SystemSpeaker(Context c, Listener l) {
        this.listener = l;
        this.app = c.getApplicationContext();
        Set<String> pkgs = new LinkedHashSet<>();
        try {
            PackageManager pm = app.getPackageManager();
            List<ResolveInfo> ris = pm.queryIntentServices(
                    new Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0);
            if (ris != null) {
                for (ResolveInfo ri : ris) {
                    if (ri != null && ri.serviceInfo != null && ri.serviceInfo.packageName != null
                            && ri.serviceInfo.packageName.length() > 0) {
                        pkgs.add(ri.serviceInfo.packageName);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        String defaultSynth = "";
        try {
            defaultSynth = android.provider.Settings.Secure.getString(app.getContentResolver(),
                    android.provider.Settings.Secure.TTS_DEFAULT_SYNTH);
            if (defaultSynth == null) {
                defaultSynth = "";
            }
            defaultSynth = defaultSynth.trim();
        } catch (Throwable ignored) {
        }
        // "" = system default engine (Settings.Secure.TTS_DEFAULT_SYNTH)
        if (!pkgs.isEmpty()) {
            candidates.add("");
        }
        if (defaultSynth.length() > 0 && !pkgs.contains(defaultSynth)) {
            candidates.add(defaultSynth);
        }
        candidates.addAll(pkgs);
        if (candidates.isEmpty()) {
            // No TTS service is installed at all (e.g. many emulators): fail fast with a clear reason.
            fail("未检测到系统 TTS 引擎");
            return;
        }
        tryNext();
    }

    // ------------------------------------------------------------ engine probing

    private void tryNext() {
        if (released) {
            return;
        }
        if (currentTimeout != null) {
            main.removeCallbacks(currentTimeout);
            currentTimeout = null;
        }
        if (tts != null) {
            shutdownQuietly(tts);
            tts = null;
        }
        index++;
        if (index >= candidates.size()) {
            if (fallbackTts != null) {
                TextToSpeech fb = fallbackTts;
                fallbackTts = null;
                currentPkg = fallbackEngine;
                accept(fb, false);
                return;
            }
            fail(lastError.length() > 0 ? lastError : "未找到可用的系统 TTS 引擎");
            return;
        }
        final int myGen = ++gen;
        final String pkg = candidates.get(index);
        currentPkg = pkg;
        try {
            TextToSpeech.OnInitListener init = new TextToSpeech.OnInitListener() {
                @Override
                public void onInit(final int status) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            onInitMain(myGen, status);
                        }
                    });
                }
            };
            TextToSpeech t = pkg.length() == 0 ? new TextToSpeech(app, init) : new TextToSpeech(app, init, pkg);
            tts = t;
            currentTimeout = new Runnable() {
                @Override
                public void run() {
                    if (!released && myGen == gen && !ready) {
                        lastError = "引擎初始化超时（" + label(pkg) + "）";
                        tryNext();
                    }
                }
            };
            main.postDelayed(currentTimeout, INIT_TIMEOUT_MS);
        } catch (Throwable e) {
            lastError = "引擎加载失败（" + label(pkg) + "）";
            main.post(new Runnable() {
                @Override
                public void run() {
                    if (!released && myGen == gen) {
                        tryNext();
                    }
                }
            });
        }
    }

    private void onInitMain(int myGen, int status) {
        if (released || ready || myGen != gen) {
            return;
        }
        if (currentTimeout != null) {
            main.removeCallbacks(currentTimeout);
            currentTimeout = null;
        }
        TextToSpeech t = tts;
        if (status != TextToSpeech.SUCCESS || t == null) {
            lastError = "引擎初始化失败（" + label(currentPkg) + "）";
            tryNext();
            return;
        }
        boolean ok = applyChinese(t);
        if (!ok) {
            if (fallbackTts == null) {
                fallbackEngine = currentPkg;
                fallbackTts = t;
                tts = null;
                final int myGen2 = gen;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!released && myGen2 == gen) {
                            tryNext();
                        }
                    }
                });
            } else {
                tts = null;
                shutdownQuietly(t);
                final int myGen2 = gen;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!released && myGen2 == gen) {
                            tryNext();
                        }
                    }
                });
            }
            return;
        }
        accept(t, true);
    }

    private boolean applyChinese(TextToSpeech t) {
        try {
            int r = t.setLanguage(Locale.CHINA);
            if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                r = t.setLanguage(Locale.SIMPLIFIED_CHINESE);
            }
            if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                r = t.setLanguage(Locale.CHINESE);
            }
            // Do NOT fall back to Locale.getDefault()/English: a non-Chinese system engine reads Chinese
            // text with a heavy foreign accent. Reject it so PlaybackService falls back to the built-in
            // Chinese offline voice instead.
            return r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
                    && r >= TextToSpeech.LANG_AVAILABLE;
        } catch (Throwable e) {
            return false;
        }
    }

    private void accept(TextToSpeech t, boolean langOk) {
        if (released) {
            shutdownQuietly(t);
            return;
        }
        if (!langOk) {
            lastError = "系统 TTS 未安装中文语音数据";
            failed = true;
            ready = false;
            shutdownQuietly(t);
            if (listener != null) {
                listener.onReady(false);
            }
            return;
        }
        tts = t;
        languageOk = true;
        ready = true;
        failed = false;
        try {
            t.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build());
        } catch (Throwable ignored) {
        }
        try {
            t.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override
                public void onStart(final String utteranceId) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (!released && listener != null) {
                                listener.onStart(utteranceId);
                            }
                        }
                    });
                }

                @Override
                public void onDone(final String utteranceId) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (!released && listener != null) {
                                listener.onDone(utteranceId);
                            }
                        }
                    });
                }

                @Override
                public void onError(final String utteranceId) {
                    postError(utteranceId, "引擎报告错误");
                }

                @Override
                public void onError(final String utteranceId, int errorCode) {
                    postError(utteranceId, errorText(errorCode));
                }
            });
        } catch (Throwable ignored) {
        }
        if (listener != null) {
            listener.onReady(true);
        }
        String queued = pendingText;
        String id = pendingId;
        float pi = pendingPitch;
        float ra = pendingRate;
        float vo = pendingVolume;
        pendingText = null;
        pendingId = null;
        if (queued != null) {
            boolean ok = speak(queued, pi, ra, vo, id);
            if (!ok && listener != null) {
                listener.onError(id, "引擎拒绝朗读请求");
            }
        }
    }

    private void fail(String msg) {
        failed = true;
        ready = false;
        lastError = msg == null ? "" : msg;
        if (tts != null) {
            shutdownQuietly(tts);
            tts = null;
        }
        if (fallbackTts != null) {
            shutdownQuietly(fallbackTts);
            fallbackTts = null;
        }
        if (currentTimeout != null) {
            main.removeCallbacks(currentTimeout);
            currentTimeout = null;
        }
        // Always deliver asynchronously so the caller's "sys = new SystemSpeaker(...)" assignment
        // has completed before the owner reacts to the failure.
        main.post(new Runnable() {
            @Override
            public void run() {
                if (!released && listener != null) {
                    listener.onReady(false);
                }
            }
        });
    }

    private void postError(final String utteranceId, final String message) {
        main.post(new Runnable() {
            @Override
            public void run() {
                if (!released && listener != null) {
                    listener.onError(utteranceId, message);
                }
            }
        });
    }

    private static String errorText(int code) {
        switch (code) {
            case TextToSpeech.ERROR_SYNTHESIS:
                return "语音合成失败（-3）";
            case TextToSpeech.ERROR_SERVICE:
                return "TTS 服务异常（-2）";
            case TextToSpeech.ERROR_NETWORK:
                return "TTS 网络错误（-4）";
            case TextToSpeech.ERROR_INVALID_REQUEST:
                return "TTS 请求无效（-5）";
            case TextToSpeech.ERROR_NETWORK_TIMEOUT:
                return "TTS 网络超时（-6）";
            default:
                return "TTS 错误（" + code + "）";
        }
    }

    private static String label(String pkg) {
        return pkg == null || pkg.length() == 0 ? "系统默认" : pkg;
    }

    // ------------------------------------------------------------ public API

    public boolean isReady() {
        return ready && !failed && !released;
    }

    public boolean isFailed() {
        return failed || released;
    }

    /** True when the accepted engine reported Chinese language support. */
    public boolean languageOk() {
        return languageOk;
    }

    /** Human-readable reason for the last failure (empty if none). */
    public String lastError() {
        return lastError == null ? "" : lastError;
    }

    /** Returns false if the engine is unavailable or rejected the request. */
    public boolean speak(String text, float pitch, float rate, float volume, String uttId) {
        if (released || failed || tts == null || text == null || text.trim().length() == 0) {
            return false;
        }
        final String t = text.trim();
        try {
            if (!ready) {
                pendingText = t;
                pendingId = uttId;
                pendingPitch = pitch;
                pendingRate = rate;
                pendingVolume = volume;
                return true;
            }
            tts.setPitch(clamp(pitch, 0.5f, 2.0f));
            tts.setSpeechRate(clamp(rate, 0.5f, 2.0f));
            Bundle params = new Bundle();
            params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, clamp(volume, 0f, 1f));
            int r = tts.speak(t, TextToSpeech.QUEUE_FLUSH, params, uttId);
            return r == TextToSpeech.SUCCESS;
        } catch (Throwable e) {
            lastError = "调用系统 TTS 失败：" + e.getMessage();
            return false;
        }
    }

    public void stop() {
        pendingText = null;
        pendingId = null;
        if (tts != null && ready && !released) {
            try {
                tts.stop();
            } catch (Throwable ignored) {
            }
        }
    }

    public void shutdown() {
        released = true;
        ready = false;
        pendingText = null;
        pendingId = null;
        if (currentTimeout != null) {
            main.removeCallbacks(currentTimeout);
            currentTimeout = null;
        }
        if (tts != null) {
            try {
                tts.stop();
            } catch (Throwable ignored) {
            }
            shutdownQuietly(tts);
            tts = null;
        }
        if (fallbackTts != null) {
            shutdownQuietly(fallbackTts);
            fallbackTts = null;
        }
    }

    private static void shutdownQuietly(TextToSpeech t) {
        if (t == null) {
            return;
        }
        try {
            t.stop();
        } catch (Throwable ignored) {
        }
        try {
            t.shutdown();
        } catch (Throwable ignored) {
        }
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
