package com.nomi.app;

import android.content.Context;
import android.content.res.AssetManager;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.PlaybackParams;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.Log;

import com.k2fsa.sherpa.onnx.GeneratedAudio;
import com.k2fsa.sherpa.onnx.OfflineTts;
import com.k2fsa.sherpa.onnx.OfflineTtsConfig;
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig;
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;

/**
 * Built-in offline neural TTS ("诺眠离线语音") — Kokoro v1.1-zh via sherpa-onnx.
 *
 * v0.9.3 latency rework: synthesis and playback run on two separate single-thread executors.
 * Synthesised PCM is kept in a small in-memory LRU cache keyed by text + speaker + rate
 * (pitch is applied at playback time, so it does not invalidate the cache). The narration
 * scheduler can warm up the next segment with {@link #prepare(String, int, float)} while the
 * current segment is still playing, which removes the synthesis gap between segments.
 */
public final class LocalTts {

    private static final String TAG = "NomiLocalTts";
    public static final String ASSET_DIR = "tts";
    /** Logical built-in voices: 4 Chinese female + 4 Chinese male + 2 English female + 1 English male. */
    public static final int SPEAKER_COUNT = 11;
    public static final String[] VOICE_LABELS = {
            "知夏 · 中文女声（默认，自然）",
            "温言 · 中文女声（低沉温婉）",
            "书瑶 · 中文女声（柔和）",
            "清歌 · 中文女声（清亮）",
            "云深 · 中文男声（浑厚）",
            "景行 · 中文男声（沉稳）",
            "清风 · 中文男声（清朗）",
            "墨言 · 中文男声（儒雅）",
            "Elena · 英文女声（标准美式）",
            "Mia · 英文女声（清亮）",
            "Owen · 英文男声（沉稳）"
    };
    /** logical voice id -> Kokoro speaker id in kokoro-int8-multi-lang-v1_1. */
    private static final int[] VOICE_TO_SID = {3, 10, 30, 40, 55, 58, 65, 80, 100, 101, 102};

    private static final int CACHE_MAX_ENTRIES = 24;
    /** Soft budget on cached source text length (roughly 30–60 MB of float PCM at most). */
    private static final int CACHE_MAX_CHARS = 2800;

    public interface Listener {
        void onReady(boolean ok, String error);

        void onStart(String uttId);

        void onDone(String uttId);

        void onError(String uttId, String message);
    }

    private static final String MODEL = ASSET_DIR + "/model.onnx";
    private static final String VOICES = ASSET_DIR + "/voices.bin";
    private static final String LEXICON = ASSET_DIR + "/lexicon-us-en.txt," + ASSET_DIR + "/lexicon-zh.txt";
    private static final String TOKENS = ASSET_DIR + "/tokens.txt";
    private static final String RULE_FSTS = ASSET_DIR + "/phone-zh.fst," + ASSET_DIR + "/date-zh.fst," + ASSET_DIR + "/number-zh.fst";
    private static final String ESPEAK_ASSET_DIR = ASSET_DIR + "/espeak-ng-data";
    private static final String ESPEAK_DIR_NAME = "espeak-ng-data";

    private final Context app;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    /** Synthesis worker (owns the OfflineTts instance). */
    private final ExecutorService synthExec = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override
        public Thread newThread(final Runnable r) {
            return new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY);
                    } catch (Throwable ignored) {
                    }
                    r.run();
                }
            }, "nomi-local-tts-synth");
        }
    });
    /** Playback worker (owns the AudioTrack and pitch shifting). */
    private final ExecutorService playExec = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override
        public Thread newThread(final Runnable r) {
            return new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
                    } catch (Throwable ignored) {
                    }
                    r.run();
                }
            }, "nomi-local-tts-play");
        }
    });

    private static final class Pcm {
        final float[] samples;
        final int sampleRate;

        Pcm(float[] samples, int sampleRate) {
            this.samples = samples;
            this.sampleRate = sampleRate;
        }
    }

    private final Object cacheLock = new Object();
    private final LinkedHashMap<String, Pcm> cache = new LinkedHashMap<>(32, 0.75f, true);
    private int cacheChars = 0;
    private final Set<String> synthesizing = new HashSet<>();
    /** Generation whose chunk synthesis failed (guarded by cacheLock). */
    private int synthErrorGen = -1;
    private String lastSynthError = "";

    private final Object trackLock = new Object();
    private AudioTrack track;

    private volatile boolean released = false;
    private volatile boolean failed = false;
    private volatile int gen = 0;
    private volatile String activeUtt = "";
    private volatile String lastError = "";

    /** Only touched on the synthesis thread. */
    private OfflineTts tts;
    private boolean readyReported = false;

    public LocalTts(Context c, Listener l) {
        this.app = c.getApplicationContext();
        this.listener = l;
    }

    // ------------------------------------------------------------ static helpers

    /** True when the model files are actually packaged in the APK assets. */
    public static boolean modelAvailable(Context c) {
        if (c == null) {
            return false;
        }
        try {
            String[] names = c.getApplicationContext().getAssets().list(ASSET_DIR);
            if (names == null) {
                return false;
            }
            boolean model = false, voices = false, tok = false, lex = false, esp = false;
            for (String n : names) {
                if ("model.onnx".equals(n)) {
                    model = true;
                } else if ("voices.bin".equals(n)) {
                    voices = true;
                } else if ("tokens.txt".equals(n)) {
                    tok = true;
                } else if ("lexicon-zh.txt".equals(n)) {
                    lex = true;
                } else if ("espeak-ng-data".equals(n)) {
                    esp = true;
                }
            }
            return model && voices && tok && lex && esp;
        } catch (Throwable t) {
            return false;
        }
    }

    public String lastError() {
        return lastError == null ? "" : lastError;
    }

    public boolean isFailed() {
        return failed || released;
    }

    // ------------------------------------------------------------ public API

    /**
     * Warm up the PCM cache for a future segment without touching current playback.
     * speakerId is a logical built-in voice id 0..7; rate maps to sherpa-onnx speed.
     */
    public boolean prepare(String text, int speakerId, float rate) {
        if (released || failed || text == null || text.trim().length() == 0) {
            return false;
        }
        final String t = text.trim();
        final int sid = VOICE_TO_SID[clampInt(speakerId, 0, SPEAKER_COUNT - 1)];
        final float r = clamp(rate, Prefs.SPEED_MIN, Prefs.SPEED_MAX);
        final int rq = Math.max(1, Math.round(r * 100f));
        final List<String> chunks = splitForSpeech(t);
        if (chunks.isEmpty()) {
            return true;
        }
        // Capture the current utterance generation: if playback is stopped / switched before this
        // prefetch finishes, it stops between chunks instead of wasting CPU on stale text.
        final int myGen = gen;
        try {
            synthExec.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        for (String chunk : chunks) {
                            if (released || failed || myGen != gen) {
                                return;
                            }
                            String key = cacheKey(chunk, sid, rq);
                            if (cacheGet(key) == null) {
                                synthesize(chunk, sid, rq / 100f, key);
                            }
                        }
                    } catch (Throwable e) {
                        lastError = friendlyError(e);
                    }
                }
            });
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    /**
     * Queue one segment for synthesis and playback. Any previous request is cancelled.
     * speakerId is a logical built-in voice id 0..7 (see VOICE_LABELS) mapped to a Kokoro
     * v1.1-zh speaker id. pitch is applied by AudioTrack playback params with a pure-Java
     * WSOLA fallback; rate maps to sherpa-onnx speed.
     */
    public boolean speak(String text, int speakerId, float pitch, float rate, float volume, String uttId) {
        if (released || failed || text == null || text.trim().length() == 0) {
            return false;
        }
        final String t = text.trim();
        final String id = uttId == null ? "" : uttId;
        final List<String> chunks = splitForSpeech(t);
        if (chunks.isEmpty()) {
            return false;
        }
        final int myGen = ++gen;
        final int logical = clampInt(speakerId, 0, SPEAKER_COUNT - 1);
        final int sid = VOICE_TO_SID[logical];
        final float p = clamp(pitch, Prefs.PITCH_MIN, Prefs.PITCH_MAX);
        final float r = clamp(rate, Prefs.SPEED_MIN, Prefs.SPEED_MAX);
        final float v = clamp(volume, 0f, 1.5f);
        final int rq = Math.max(1, Math.round(r * 100f));
        activeUtt = id;
        stopTrack();
        try {
            // 1) synthesis worker: synthesise every chunk of this segment in order, caching as it goes
            //    (playback can start as soon as the first short chunk is ready, while the rest is built).
            synthExec.execute(new Runnable() {
                @Override
                public void run() {
                    synthChunks(myGen, chunks, sid, rq);
                }
            });
            // 2) playback worker: stream chunks into one AudioTrack as soon as each chunk is cached.
            playExec.execute(new Runnable() {
                @Override
                public void run() {
                    runSpeak(myGen, chunks, sid, p, rq, v, id);
                }
            });
            return true;
        } catch (Throwable e) {
            lastError = "无法启动内置语音线程：" + msgOf(e);
            return false;
        }
    }

    public void stop() {
        gen++;
        activeUtt = "";
        stopTrack();
    }

    public void release() {
        if (released) {
            return;
        }
        released = true;
        gen++;
        activeUtt = "";
        stopTrack();
        try {
            synthExec.execute(new Runnable() {
                @Override
                public void run() {
                    freeEngine();
                }
            });
        } catch (Throwable ignored) {
        }
        try {
            synthExec.shutdown();
        } catch (Throwable ignored) {
        }
        try {
            playExec.shutdownNow();
        } catch (Throwable ignored) {
        }
        synchronized (cacheLock) {
            cache.clear();
            cacheChars = 0;
            synthesizing.clear();
            cacheLock.notifyAll();
        }
    }

    // ------------------------------------------------------------ synthesis thread

    private static String cacheKey(String text, int sid, int rateTimes100) {
        return text.length() + "|" + sid + "|" + rateTimes100 + "|" + text;
    }

    private Pcm cacheGet(String key) {
        synchronized (cacheLock) {
            return cache.get(key);
        }
    }

    private Pcm getOrSynthesize(final String text, final int sid, final float rate, final int rq) throws Exception {
        final String key = cacheKey(text, sid, rq);
        Pcm hit = cacheGet(key);
        if (hit != null) {
            return hit;
        }
        Future<Pcm> f;
        try {
            f = synthExec.submit(new Callable<Pcm>() {
                @Override
                public Pcm call() throws Exception {
                    Pcm again = cacheGet(key);
                    if (again != null) {
                        return again;
                    }
                    return synthesize(text, sid, rate, key);
                }
            });
        } catch (Throwable e) {
            throw new IllegalStateException("内置语音线程不可用：" + msgOf(e));
        }
        try {
            return f.get();
        } catch (ExecutionException ee) {
            Throwable c = ee.getCause();
            if (c instanceof Exception) {
                throw (Exception) c;
            }
            throw new IllegalStateException(msgOf(c == null ? ee : c));
        }
    }

    /** Runs on the synthesis thread only. */
    private Pcm synthesize(String text, int sid, float rate, String key) throws Exception {
        if (released) {
            throw new IllegalStateException("语音引擎已释放");
        }
        Pcm cached = cacheGet(key);
        if (cached != null) {
            return cached;
        }
        initEngine();
        if (tts == null) {
            throw new IllegalStateException("语音引擎初始化失败");
        }
        GeneratedAudio audio = tts.generate(text, sid, rate);
        if (audio == null) {
            throw new IllegalStateException("合成结果为空");
        }
        float[] samples = audio.getSamples();
        int sr = audio.getSampleRate();
        if (samples == null || samples.length == 0) {
            throw new IllegalStateException("合成结果为空");
        }
        if (sr <= 0) {
            sr = 24000;
        }
        samples = trimAndSmoothPcm(samples, sr);
        Pcm pcm = new Pcm(samples, sr);
        synchronized (cacheLock) {
            if (!cache.containsKey(key)) {
                cache.put(key, pcm);
                cacheChars += key.length();
                java.util.Iterator<Map.Entry<String, Pcm>> it = cache.entrySet().iterator();
                while (it.hasNext() && (cache.size() > CACHE_MAX_ENTRIES || cacheChars > CACHE_MAX_CHARS)) {
                    Map.Entry<String, Pcm> eldest = it.next();
                    if (eldest.getValue() == pcm) {
                        break;
                    }
                    cacheChars -= eldest.getKey().length();
                    it.remove();
                }
            }
        }
        return pcm;
    }

    /**
     * 段落过渡流畅度算法优化：
     * 1）修剪 Kokoro 模型首尾多余死静音（仅保留 25ms 自然吸气前导 + 42ms 自然气口尾韵），消除段间 500ms+ 卡顿感；
     * 2）首尾施加 6ms 半余弦平滑淡入/淡出，避免句间与切换角色声线时产生爆音/咔哒声。
     */
    private static float[] trimAndSmoothPcm(float[] in, int sr) {
        if (in == null || in.length < sr / 10) {
            return in;
        }
        final float thresh = 0.006f;
        int first = 0;
        while (first < in.length && Math.abs(in[first]) < thresh) {
            first++;
        }
        if (first >= in.length) {
            return in;
        }
        int last = in.length - 1;
        while (last > first && Math.abs(in[last]) < thresh) {
            last--;
        }
        int leadKeep = Math.max(0, Math.round(sr * 0.025f));
        int tailKeep = Math.max(0, Math.round(sr * 0.042f));
        int start = Math.max(0, first - leadKeep);
        int end = Math.min(in.length, last + 1 + tailKeep);
        int len = end - start;
        if (len <= 0 || len >= in.length) {
            return in;
        }
        float[] out = new float[len];
        System.arraycopy(in, start, out, 0, len);
        int fade = Math.min(len / 4, Math.max(1, Math.round(sr * 0.006f)));
        for (int i = 0; i < fade; i++) {
            float w = 0.5f * (1f - (float) Math.cos(Math.PI * i / fade));
            out[i] *= w;
            out[len - 1 - i] *= w;
        }
        return out;
    }

    private void initEngine() throws Exception {
        if (tts != null) {
            return;
        }
        String espeakDataDir = ensureEspeakData();
        if (espeakDataDir.length() == 0) {
            throw new IllegalStateException("内置语音资源不完整（缺少 espeak-ng-data）");
        }
        OfflineTtsKokoroModelConfig kokoro = new OfflineTtsKokoroModelConfig();
        kokoro.setModel(MODEL);
        kokoro.setVoices(VOICES);
        kokoro.setTokens(TOKENS);
        kokoro.setLexicon(LEXICON);
        kokoro.setDataDir(espeakDataDir);
        kokoro.setLengthScale(1.0f);

        OfflineTtsModelConfig mc = new OfflineTtsModelConfig();
        mc.setKokoro(kokoro);
        int cpus = 2;
        try {
            cpus = Runtime.getRuntime().availableProcessors();
        } catch (Throwable ignored) {
        }
        // Kokoro is a larger model than the old 8 kHz VITS: allow up to 4 threads for low latency.
        mc.setNumThreads(Math.max(2, Math.min(8, cpus)));
        mc.setDebug(false);
        mc.setProvider("cpu");

        OfflineTtsConfig cfg = new OfflineTtsConfig();
        cfg.setModel(mc);
        cfg.setRuleFsts(RULE_FSTS);
        cfg.setMaxNumSentences(1);
        cfg.setSilenceScale(0.08f);

        OfflineTts engine = new OfflineTts(app.getAssets(), cfg);
        if (released) {
            try {
                engine.release();
            } catch (Throwable ignored) {
            }
            return;
        }
        tts = engine;
        if (!readyReported) {
            readyReported = true;
            main.post(new Runnable() {
                @Override
                public void run() {
                    if (!released && listener != null) {
                        listener.onReady(true, "");
                    }
                }
            });
        }
    }

    // ------------------------------------------------------------ playback thread

    /** Split a segment into short prosodic chunks (≈4–36 chars) so first audio is fast and playback
     *  never waits for a whole paragraph to finish synthesising. */
    private static List<String> splitForSpeech(String text) {
        List<String> out = new ArrayList<>();
        if (text == null) {
            return out;
        }
        String s = text.trim();
        int n = s.length();
        if (n == 0) {
            return out;
        }
        final int SOFT = 12;
        final int HARD = 26;
        final String enders = "。！？!?.;；…\n";
        final String softs = "，,、：: ";
        final String closers = "”’」』）)】》\"'";
        int start = 0;
        int i = 0;
        while (i < n) {
            char ch = s.charAt(i);
            int cur = i - start + 1;
            boolean cut = false;
            if (cur >= HARD) {
                cut = true;
            } else if (enders.indexOf(ch) >= 0 && cur >= 4) {
                cut = true;
            } else if (softs.indexOf(ch) >= 0 && cur >= SOFT) {
                cut = true;
            }
            if (cut) {
                int end = i + 1;
                // English / mixed text: never cut in the middle of a Latin word or number.
                if (cur >= HARD && end < n && isWordChar(s.charAt(end)) && isWordChar(ch)) {
                    int back = i;
                    for (int k = i; k > start && k > i - 12; k--) {
                        if (s.charAt(k) == ' ') {
                            back = k;
                            break;
                        }
                    }
                    end = back > start ? back + 1 : end;
                }
                while (end < n && closers.indexOf(s.charAt(end)) >= 0) {
                    end++;
                }
                String part = s.substring(start, end).trim();
                if (part.length() > 0) {
                    out.add(part);
                }
                start = end;
                i = end;
            } else {
                i++;
            }
        }
        if (start < n) {
            String part = s.substring(start).trim();
            if (part.length() > 0) {
                out.add(part);
            }
        }
        return out;
    }

    /** Synthesis worker: build & cache every chunk of one utterance, in order. */
    private void synthChunks(int myGen, List<String> chunks, int sid, int rq) {
        try {
            for (String chunk : chunks) {
                synchronized (cacheLock) {
                    if (myGen != gen || released) {
                        return;
                    }
                    if (cache.containsKey(cacheKey(chunk, sid, rq))) {
                        continue;
                    }
                }
                synthesize(chunk, sid, rq / 100f, cacheKey(chunk, sid, rq));
                synchronized (cacheLock) {
                    cacheLock.notifyAll();
                }
            }
        } catch (Throwable e) {
            synchronized (cacheLock) {
                if (myGen == gen) {
                    synthErrorGen = myGen;
                    lastSynthError = friendlyError(e);
                    lastError = lastSynthError;
                }
                cacheLock.notifyAll();
            }
        }
    }

    /** Playback worker: block until one chunk is in the cache (or the utterance fails / is cancelled). */
    private Pcm waitForChunk(String chunk, int sid, int rq, int myGen) throws Exception {
        String key = cacheKey(chunk, sid, rq);
        synchronized (cacheLock) {
            while (true) {
                if (released) {
                    throw new IllegalStateException("语音引擎已释放");
                }
                Pcm p = cache.get(key);
                if (p != null) {
                    return p;
                }
                if (synthErrorGen == myGen) {
                    throw new IllegalStateException(lastSynthError.length() == 0 ? "语音合成失败" : lastSynthError);
                }
                if (myGen != gen) {
                    throw new IllegalStateException("已取消");
                }
                try {
                    cacheLock.wait(60L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("播放被中断");
                }
            }
        }
    }

    private void runSpeak(final int myGen, final List<String> chunks, final int sid, final float pitch,
                          final int rq, final float volume, final String uttId) {
        if (myGen != gen || released) {
            return;
        }
        AudioTrack t = null;
        try {
            if (chunks.isEmpty()) {
                throw new IllegalStateException("合成结果为空");
            }
            // Wait for the first chunk's PCM (also tells us the sample rate) before creating the AudioTrack.
            Pcm first = waitForChunk(chunks.get(0), sid, rq, myGen);
            if (myGen != gen || released) {
                return;
            }
            if (first == null || first.samples == null || first.samples.length == 0) {
                throw new IllegalStateException("合成结果为空");
            }
            final int sr = first.sampleRate > 0 ? first.sampleRate : 24000;
            int minBuf;
            try {
                minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            } catch (Throwable e) {
                minBuf = 0;
            }
            if (minBuf <= 0) {
                minBuf = Math.max(1600, sr / 5 * 2);
            }
            // ≈6 s stream buffer: while the hardware plays the buffered current chunk, the synthesis thread
            // builds the following chunks and this thread appends them right behind it (no underrun gaps).
            int bufBytes = Math.max(minBuf * 2, sr * 2 * 8);
            try {
                t = new AudioTrack.Builder()
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build())
                        .setAudioFormat(new AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(sr)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                .build())
                        .setBufferSizeInBytes(bufBytes)
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .build();
            } catch (Throwable e) {
                throw new IllegalStateException("无法创建音频输出：" + msgOf(e));
            }
            if (t.getState() != AudioTrack.STATE_INITIALIZED) {
                throw new IllegalStateException("音频输出初始化失败（采样率 " + sr + " Hz）");
            }
            // Prefer AudioTrack's native pitch shifter when available; otherwise fall back to the pure-Java
            // WSOLA shifter per chunk so the wide pitch range still works.
            boolean pitchApplied = Math.abs(pitch - 1.0f) <= 0.02f;
            if (!pitchApplied) {
                try {
                    PlaybackParams pp = new PlaybackParams();
                    pp.setPitch(pitch);
                    pp.setSpeed(1.0f);
                    t.setPlaybackParams(pp);
                    pitchApplied = true;
                } catch (Throwable ignored) {
                }
            }
            final boolean needSoftPitch = !pitchApplied;
            synchronized (trackLock) {
                if (myGen != gen || released) {
                    return;
                }
                track = t;
            }
            t.play();
            main.post(new Runnable() {
                @Override
                public void run() {
                    if (myGen == gen && !released && listener != null) {
                        listener.onStart(uttId);
                    }
                }
            });
            final int block = 2048;
            short[] pcm = new short[block];
            long totalFrames = 0L;
            AudioDynamics agc = Prefs.balanceVolume(app) ? new AudioDynamics() : null;
            for (int ci = 0; ci < chunks.size(); ci++) {
                if (myGen != gen || released) {
                    return;
                }
                Pcm cur = ci == 0 ? first : waitForChunk(chunks.get(ci), sid, rq, myGen);
                if (cur == null || cur.samples == null || cur.samples.length == 0) {
                    throw new IllegalStateException("合成结果为空");
                }
                float[] samples = cur.samples;
                if (needSoftPitch) {
                    try {
                        samples = PcmPitchShifter.shift(samples, sr, pitch);
                    } catch (Throwable e) {
                        Log.w(TAG, "software pitch shift failed, playing original pitch: " + msgOf(e));
                        samples = cur.samples;
                    }
                }
                // v1.2 稳定音量：对每段语音做响度归一化 + 平滑压缩限幅（类似 YouTube 稳定音量），
                // 避免不同段落 / 声线之间忽大忽小，也不让峰值削波。
                if (agc != null) {
                    samples = java.util.Arrays.copyOf(samples, samples.length);
                    samples = agc.process(samples, sr);
                }
                final int total = samples.length;
                totalFrames += total;
                int pos = 0;
                while (pos < total) {
                    if (myGen != gen || released) {
                        return;
                    }
                    int n = Math.min(block, total - pos);
                    for (int i = 0; i < n; i++) {
                        float s = samples[pos + i] * volume;
                        if (s > 1f) {
                            s = 1f;
                        } else if (s < -1f) {
                            s = -1f;
                        }
                        pcm[i] = (short) (s * 32767f);
                    }
                    int off = 0;
                    while (off < n) {
                        if (myGen != gen || released) {
                            return;
                        }
                        // Non-blocking writes with short sleeps: pausing / switching segments never
                        // leaves the playback thread stuck inside a blocking write.
                        int w = t.write(pcm, off, n - off, AudioTrack.WRITE_NON_BLOCKING);
                        if (w < 0) {
                            if (w == AudioTrack.ERROR_DEAD_OBJECT) {
                                throw new IllegalStateException("音频输出中断");
                            }
                            throw new IllegalStateException("音频输出错误：" + w);
                        } else if (w == 0) {
                            try {
                                Thread.sleep(8);
                            } catch (InterruptedException ie) {
                                Thread.currentThread().interrupt();
                                return;
                            }
                        } else {
                            off += w;
                        }
                    }
                    pos += n;
                }
            }
            // Wait until the hardware has actually played the buffered tail.
            long deadline = System.currentTimeMillis() + (totalFrames * 1000L / Math.max(1, sr)) + 8000L;
            while (myGen == gen && !released) {
                long head;
                try {
                    head = t.getPlaybackHeadPosition() & 0xFFFFFFFFL;
                } catch (Throwable e) {
                    head = totalFrames;
                }
                if (head >= totalFrames) {
                    break;
                }
                if (System.currentTimeMillis() > deadline) {
                    break;
                }
                try {
                    Thread.sleep(15);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            if (myGen != gen || released) {
                return;
            }
            main.post(new Runnable() {
                @Override
                public void run() {
                    if (myGen == gen && !released && listener != null) {
                        listener.onDone(uttId);
                    }
                }
            });
        } catch (final Throwable e) {
            if (myGen != gen || released) {
                return;
            }
            final String msg = friendlyError(e);
            lastError = msg;
            if (!readyReported) {
                readyReported = true;
                failed = true;
            }
            Log.w(TAG, "local tts failed: " + msg, e);
            main.post(new Runnable() {
                @Override
                public void run() {
                    if (myGen != gen || released || listener == null) {
                        return;
                    }
                    if (failed) {
                        listener.onReady(false, msg);
                    }
                    listener.onError(uttId, msg);
                }
            });
        } finally {
            if (t != null) {
                synchronized (trackLock) {
                    if (track == t) {
                        track = null;
                    }
                }
                try {
                    t.stop();
                } catch (Throwable ignored) {
                }
                try {
                    t.release();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * Copy assets/tts/espeak-ng-data to filesDir/tts/espeak-ng-data on first use and return the
     * absolute path of that directory (what sherpa-onnx expects as Kokoro's dataDir on Android).
     */
    private String ensureEspeakData() {
        File base = new File(app.getFilesDir(), ASSET_DIR);
        File out = new File(base, ESPEAK_DIR_NAME);
        File marker = new File(base, ".espeak_ready");
        if (marker.exists() && new File(out, "phondata").exists()) {
            return out.getAbsolutePath();
        }
        try {
            AssetManager am = app.getAssets();
            deleteRecursive(out);
            //noinspection ResultOfMethodCallIgnored
            base.mkdirs();
            if (!copyAssetDir(am, ESPEAK_ASSET_DIR, out)) {
                return "";
            }
            if (!new File(out, "phondata").exists()) {
                Log.w(TAG, "espeak-ng-data copy incomplete: phondata missing");
                return "";
            }
            try {
                FileOutputStream fos = new FileOutputStream(marker);
                fos.write(1);
                fos.close();
            } catch (Throwable ignored) {
            }
            return out.getAbsolutePath();
        } catch (Throwable e) {
            Log.w(TAG, "failed to prepare espeak-ng-data: " + e);
            return "";
        }
    }

    /** Recursively copy an asset directory (or single file) to {@code dst}; returns true if anything was copied. */
    private static boolean copyAssetDir(AssetManager am, String path, File dst) throws Exception {
        String[] children = am.list(path);
        if (children == null) {
            return false;
        }
        if (children.length == 0) {
            InputStream in = am.open(path);
            try {
                File parent = dst.getParentFile();
                if (parent != null && !parent.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    parent.mkdirs();
                }
                FileOutputStream os = new FileOutputStream(dst);
                try {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        os.write(buf, 0, n);
                    }
                } finally {
                    os.close();
                }
            } finally {
                in.close();
            }
            return true;
        }
        if (!dst.exists() && !dst.mkdirs()) {
            throw new IllegalStateException("无法创建目录：" + dst);
        }
        for (String c : children) {
            copyAssetDir(am, path + "/" + c, new File(dst, c));
        }
        return true;
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) {
            return;
        }
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) {
                for (File k : kids) {
                    deleteRecursive(k);
                }
            }
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    private void freeEngine() {
        if (tts != null) {
            try {
                tts.release();
            } catch (Throwable ignored) {
            }
            tts = null;
        }
    }

    // ------------------------------------------------------------ helpers

    private void stopTrack() {
        AudioTrack t;
        synchronized (trackLock) {
            t = track;
            track = null;
        }
        if (t == null) {
            return;
        }
        try {
            t.pause();
        } catch (Throwable ignored) {
        }
        try {
            t.flush();
        } catch (Throwable ignored) {
        }
    }

    private String friendlyError(Throwable e) {
        if (e == null) {
            return "未知错误";
        }
        if (e instanceof UnsatisfiedLinkError || e instanceof NoClassDefFoundError) {
            String abi = "未知";
            try {
                String[] abis = android.os.Build.SUPPORTED_ABIS;
                if (abis != null && abis.length > 0) {
                    abi = abis[0];
                }
            } catch (Throwable ignored) {
            }
            return "内置语音引擎不支持当前设备架构（" + abi + "），或安装包缺少语音组件";
        }
        if (e instanceof OutOfMemoryError) {
            return "内存不足，无法加载内置语音模型";
        }
        if (e instanceof NoSuchMethodError || e instanceof NoSuchFieldError) {
            return "内置语音组件版本不匹配：" + msgOf(e);
        }
        String m = msgOf(e);
        if (m.length() == 0) {
            m = e.getClass().getSimpleName();
        }
        return m;
    }

    private static String msgOf(Throwable e) {
        if (e == null) {
            return "";
        }
        String m = e.getMessage();
        return m == null ? "" : m.trim();
    }

    private static boolean isWordChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '\'';
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static int clampInt(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
