package com.nomi.app;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Two independent looping audio layers (v0.6.0), called from the main thread:
 *  - NOISE layer: six built-in procedurally generated loops (res/raw rain/waves/fire/forest/noise/piano);
 *  - MUSIC layer: the user's imported files (filesDir/music) played as a looping playlist — usable as a
 *    standalone pure music player on the bookshelf and as background music during narration.
 * Each layer has its own volume so music, white noise and narration can be balanced separately.
 */
public final class Ambience {

    /** Notified whenever the MUSIC layer changes state (play / pause / track switch / stop). */
    public interface MusicListener {
        void onMusicStateChanged();
    }

    public static class Track {
        public String id;
        public String label;
        public boolean builtin;

        Track(String id, String label, boolean builtin) {
            this.id = id;
            this.label = label;
            this.builtin = builtin;
        }
    }

    public static final String[] BUILTIN_IDS = {
            "rain", "waves", "fire", "forest", "noise", "piano",
            "brown", "pink", "train", "stream"
    };
    public static final String[] BUILTIN_LABELS = {
            "雨声", "海浪", "篝火", "森林", "白噪音", "钢琴",
            "褐噪助眠（深沉低频）", "粉红雨雾（丝绒均衡）", "深夜电车（车厢低鸣）", "山涧溪流（清澈水声）"
    };

    // ---- pure music playback modes (v0.9.0)
    public static final String MODE_LOOP_ALL = "loop_all";
    public static final String MODE_LOOP_ONE = "loop_one";
    public static final String MODE_ORDER = "order";
    public static final String MODE_SHUFFLE = "shuffle";
    public static final String[] MUSIC_MODES = {MODE_LOOP_ALL, MODE_LOOP_ONE, MODE_ORDER, MODE_SHUFFLE};
    public static final String[] MUSIC_MODE_LABELS = {"列表循环", "单曲循环", "顺序播放", "随机播放"};
    private static final java.util.Random RANDOM = new java.util.Random();

    public static String musicPlayModeLabel(Context c) {
        String m = Prefs.musicPlayMode(c);
        for (int i = 0; i < MUSIC_MODES.length; i++) {
            if (MUSIC_MODES[i].equals(m)) {
                return MUSIC_MODE_LABELS[i];
            }
        }
        return MUSIC_MODE_LABELS[0];
    }

    /** Pick a random playlist index different from {@code cur} (when more than one track exists). */
    private static int randomOther(int cur, int n) {
        if (n <= 1) {
            return 0;
        }
        int r = RANDOM.nextInt(n - 1);
        if (r >= cur) {
            r++;
        }
        return r;
    }

    // ---- NOISE layer (MediaPlayer for res/raw + continuous procedural SynthNoise for seamless infinite tracks)
    private static MediaPlayer noisePlayer;
    private static SynthNoise synthNoise;
    private static int noiseFadeToken = 0;
    private static String noiseId = "";
    private static int noiseVol = 25;
    // ---- MUSIC layer
    private static MediaPlayer musicPlayer;
    private static String musicName = "";
    private static int musicIndex = -1;
    private static boolean musicPaused = false;
    private static int musicVol = 60;
    /** v1.2 动态平衡音量：朗读人声播放时平滑压低背景音乐（类似 YouTube 稳定音量的 ducking）。 */
    private static float musicDuck = 1f;
    private static float musicDuckTarget = 1f;
    private static final float DUCK_LEVEL = 0.42f;
    private static final Runnable DUCK_STEP = new Runnable() {
        @Override
        public void run() {
            float diff = musicDuckTarget - musicDuck;
            if (Math.abs(diff) < 0.02f) {
                musicDuck = musicDuckTarget;
                applyMusicVolume();
                return;
            }
            musicDuck += diff * 0.32f;
            applyMusicVolume();
            handler().postDelayed(this, 40L);
        }
    };
    private static Context appCtx;

    private static int fadeToken = 0;
    private static Handler handler;
    private static MusicListener musicListener;
    /** Random-play history (track names) so "上一首" goes back to what was actually played. */
    private static final List<String> shuffleHistory = new ArrayList<>();

    private Ambience() {
    }

    private static Handler handler() {
        if (handler == null) {
            handler = new Handler(Looper.getMainLooper());
        }
        return handler;
    }

    /** Apply the stored music volume multiplied by the current narration ducking factor. */
    private static void applyMusicVolume() {
        if (musicPlayer == null) {
            return;
        }
        try {
            float v = Math.max(0f, Math.min(1f, (musicVol / 100f) * musicDuck));
            musicPlayer.setVolume(v, v);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 动态平衡音量：朗读开始/继续时平滑压低音乐（ducking），暂停/结束后平滑恢复，
     * 避免人声与音乐叠加时忽大忽小。关闭「平衡音量」时由调用方传入 false 立即恢复。
     */
    public static void setNarrationDucked(boolean ducked) {
        float target = ducked ? DUCK_LEVEL : 1f;
        if (Math.abs(target - musicDuckTarget) < 0.001f) {
            return;
        }
        musicDuckTarget = target;
        try {
            handler().removeCallbacks(DUCK_STEP);
            handler().post(DUCK_STEP);
        } catch (Throwable ignored) {
            musicDuck = target;
            applyMusicVolume();
        }
    }

    public static boolean isNarrationDucked() {
        return musicDuckTarget < 0.99f;
    }

    public static void setMusicListener(MusicListener l) {
        musicListener = l;
    }

    private static void notifyMusic() {
        MusicListener l = musicListener;
        if (l != null) {
            try {
                l.onMusicStateChanged();
            } catch (Throwable ignored) {
            }
        }
    }

    public static int rawFor(String id) {
        if ("rain".equals(id)) {
            return R.raw.rain;
        }
        if ("waves".equals(id)) {
            return R.raw.waves;
        }
        if ("fire".equals(id)) {
            return R.raw.fire;
        }
        if ("forest".equals(id)) {
            return R.raw.forest;
        }
        if ("noise".equals(id)) {
            return R.raw.noise;
        }
        if ("piano".equals(id)) {
            return R.raw.piano;
        }
        return -1;
    }

    /** Legacy list: built-in loops followed by imported files ("file:name"). */
    public static List<Track> tracks(Context c) {
        List<Track> out = new ArrayList<>();
        for (int i = 0; i < BUILTIN_IDS.length; i++) {
            out.add(new Track(BUILTIN_IDS[i], BUILTIN_LABELS[i], true));
        }
        for (String n : musicNames(c)) {
            out.add(new Track("file:" + n, n, false));
        }
        return out;
    }

    public static String labelFor(Context c, String id) {
        if (id == null || id.length() == 0) {
            return "关闭";
        }
        for (Track t : tracks(c)) {
            if (t.id.equals(id)) {
                return t.label;
            }
        }
        return id;
    }

    /** 全部本地音频，按「全部音乐」歌单的自定义顺序排列。 */
    public static List<String> musicNames(Context c) {
        if (c == null) {
            return new ArrayList<>();
        }
        return MusicStore.allTracks(c);
    }

    /** 当前活动歌单的播放队列。 */
    public static List<String> playQueue(Context c) {
        if (c == null) {
            return new ArrayList<>();
        }
        return MusicStore.tracks(c, MusicStore.activeId(c));
    }

    /** 切换活动歌单；若音乐层已加载则立即切到新歌单第一首（空歌单则停止）。 */
    public static void switchPlaylist(Context c, String playlistId) {
        if (c == null) {
            return;
        }
        final Context app = c.getApplicationContext();
        appCtx = app;
        Prefs.setMusicPlaylist(app, playlistId);
        shuffleHistory.clear();
        if (musicPlayer != null) {
            List<String> q = playQueue(app);
            if (q.isEmpty()) {
                stopMusic();
            } else {
                playMusicIndexInternal(app, 0);
            }
        }
    }

    private static AudioAttributes musicAttrs() {
        return new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build();
    }

    private static int clamp(int v) {
        return Math.max(0, Math.min(100, v));
    }

    // ------------------------------------------------------------------ combined state

    /** True when either the noise layer or the music layer is active (playing or paused). */
    public static boolean isPlaying() {
        return noisePlayer != null || synthNoise != null || musicPlayer != null;
    }

    public static String currentId() {
        if (noisePlayer != null || synthNoise != null) {
            return noiseId;
        }
        if (musicPlayer != null) {
            return "file:" + musicName;
        }
        return "";
    }

    // ------------------------------------------------------------------ legacy / settings API (routes by id)

    /**
     * Play a track from {@link #tracks(Context)}: built-in ids drive the noise layer, "file:xxx" drives the
     * music layer. Kept for Settings compatibility.
     */
    public static void play(Context c, String trackId, int volumePercent) {
        if (c == null || trackId == null || trackId.length() == 0) {
            stopNoise();
            return;
        }
        if (trackId.startsWith("file:")) {
            playMusicFile(c, trackId.substring(5), volumePercent);
        } else {
            playNoise(c, trackId, volumePercent);
        }
    }

    // ------------------------------------------------------------------ NOISE layer

    private static boolean isSynthId(String id) {
        return "brown".equals(id) || "pink".equals(id) || "train".equals(id) || "stream".equals(id);
    }

    /** Smoothly crossfades out an outgoing MediaPlayer over 420ms so switching soundscapes never clicks. */
    private static void fadeOutOldMediaPlayer(final MediaPlayer oldMp, final float fromVol) {
        if (oldMp == null) {
            return;
        }
        final long start = System.currentTimeMillis();
        final long dur = 420L;
        final Handler h = handler();
        h.post(new Runnable() {
            @Override
            public void run() {
                long el = System.currentTimeMillis() - start;
                if (el >= dur) {
                    try {
                        oldMp.stop();
                    } catch (Throwable ignored) {
                    }
                    try {
                        oldMp.release();
                    } catch (Throwable ignored) {
                    }
                    return;
                }
                float k = 1f - (el / (float) dur);
                float v = Math.max(0f, fromVol * k * k);
                try {
                    oldMp.setVolume(v, v);
                } catch (Throwable ignored) {
                }
                h.postDelayed(this, 35L);
            }
        });
    }

    public static void playNoise(Context c, String trackId, int volumePercent) {
        if (c == null || trackId == null || trackId.length() == 0) {
            stopNoise();
            return;
        }
        final Context app = c.getApplicationContext();
        appCtx = app;
        int vol = clamp(volumePercent);
        if ((noisePlayer != null || synthNoise != null) && trackId.equals(noiseId)) {
            setNoiseVolume(vol);
            return;
        }
        // 切歌平滑淡出旧声景（避免生硬截断或爆音）
        final float prevVol = Math.max(0f, Math.min(1f, noiseVol / 100f));
        final MediaPlayer oldMp = noisePlayer;
        final SynthNoise oldSn = synthNoise;
        noisePlayer = null;
        synthNoise = null;
        noiseFadeToken++;
        if (oldMp != null) {
            fadeOutOldMediaPlayer(oldMp, prevVol);
        }
        if (oldSn != null) {
            oldSn.fadeOutAndStop();
        }

        noiseVol = vol;
        if (isSynthId(trackId)) {
            try {
                SynthNoise sn = new SynthNoise(trackId, vol / 100f);
                sn.start();
                synthNoise = sn;
                noiseId = trackId;
            } catch (Throwable t) {
                synthNoise = null;
                noiseId = "";
            }
            return;
        }
        int raw = rawFor(trackId);
        if (raw == -1) {
            noiseId = "";
            return;
        }
        MediaPlayer mp = null;
        try {
            mp = MediaPlayer.create(app, raw);
            if (mp == null) {
                noiseId = "";
                return;
            }
            mp.setAudioAttributes(musicAttrs());
            mp.setLooping(true);
            mp.setVolume(0f, 0f);
            mp.start();
            noisePlayer = mp;
            noiseId = trackId;
            // 650ms 柔和淡入，过渡顺滑无突兀感
            final MediaPlayer targetMp = mp;
            final int myFade = ++noiseFadeToken;
            final long start = System.currentTimeMillis();
            final long dur = 650L;
            final Handler h = handler();
            h.post(new Runnable() {
                @Override
                public void run() {
                    if (myFade != noiseFadeToken || noisePlayer != targetMp) {
                        return;
                    }
                    long el = System.currentTimeMillis() - start;
                    float targetV = Math.max(0f, Math.min(1f, noiseVol / 100f));
                    if (el >= dur) {
                        try {
                            targetMp.setVolume(targetV, targetV);
                        } catch (Throwable ignored) {
                        }
                        return;
                    }
                    float k = el / (float) dur;
                    float v = targetV * (1f - (1f - k) * (1f - k));
                    try {
                        targetMp.setVolume(v, v);
                    } catch (Throwable ignored) {
                    }
                    h.postDelayed(this, 35L);
                }
            });
        } catch (Throwable t) {
            if (mp != null) {
                try {
                    mp.release();
                } catch (Throwable ignored) {
                }
            }
            noisePlayer = null;
            noiseId = "";
        }
    }

    public static void setNoiseVolume(int volumePercent) {
        noiseVol = clamp(volumePercent);
        float v = noiseVol / 100f;
        if (noisePlayer != null) {
            try {
                noisePlayer.setVolume(v, v);
            } catch (Throwable ignored) {
            }
        }
        if (synthNoise != null) {
            synthNoise.setVolume(v);
        }
    }

    /** Legacy name used by SettingsActivity: sets the white-noise / ambience layer volume. */
    public static void setVolume(int volumePercent) {
        setNoiseVolume(volumePercent);
    }

    public static boolean noisePlaying() {
        return noisePlayer != null || synthNoise != null;
    }

    public static String currentNoiseId() {
        return noiseId;
    }

    public static void stopNoise() {
        noiseFadeToken++;
        float prevVol = Math.max(0f, Math.min(1f, noiseVol / 100f));
        if (noisePlayer != null) {
            MediaPlayer old = noisePlayer;
            noisePlayer = null;
            fadeOutOldMediaPlayer(old, prevVol);
        }
        if (synthNoise != null) {
            SynthNoise old = synthNoise;
            synthNoise = null;
            old.fadeOutAndStop();
        }
        noiseId = "";
    }

    private static void releaseNoisePlayer() {
        noiseFadeToken++;
        if (noisePlayer != null) {
            try {
                noisePlayer.stop();
            } catch (Throwable ignored) {
            }
            try {
                noisePlayer.release();
            } catch (Throwable ignored) {
            }
            noisePlayer = null;
        }
        if (synthNoise != null) {
            synthNoise.stopNow();
            synthNoise = null;
        }
    }

    /**
     * 实时连续程序化助眠声景引擎（AudioTrack 22050Hz 16-bit PCM）：
     * 彻底无循环接缝、自带 700ms 柔波淡入与 450ms 平滑淡出，零爆音零卡顿。
     */
    private static final class SynthNoise {
        private static final int SR = 22050;
        private final String kind;
        private volatile float targetVol;
        private volatile boolean running = true;
        private volatile boolean fadingOut = false;
        private Thread thread;

        SynthNoise(String kind, float initialVol) {
            this.kind = kind;
            this.targetVol = Math.max(0f, Math.min(1f, initialVol));
        }

        void setVolume(float v) {
            this.targetVol = Math.max(0f, Math.min(1f, v));
        }

        void fadeOutAndStop() {
            this.fadingOut = true;
        }

        void stopNow() {
            this.running = false;
            this.fadingOut = true;
        }

        void start() {
            thread = new Thread(new Runnable() {
                @Override
                public void run() {
                    android.media.AudioTrack at = null;
                    try {
                        int minBuf = android.media.AudioTrack.getMinBufferSize(
                                SR,
                                android.media.AudioFormat.CHANNEL_OUT_MONO,
                                android.media.AudioFormat.ENCODING_PCM_16BIT);
                        int bufBytes = Math.max(minBuf * 2, SR / 2);
                        at = new android.media.AudioTrack.Builder()
                                .setAudioAttributes(musicAttrs())
                                .setAudioFormat(new android.media.AudioFormat.Builder()
                                        .setSampleRate(SR)
                                        .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                                        .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO)
                                        .build())
                                .setBufferSizeInBytes(bufBytes)
                                .setTransferMode(android.media.AudioTrack.MODE_STREAM)
                                .build();
                        at.play();

                        final short[] pcm = new short[1024];
                        final java.util.Random rng = new java.util.Random();
                        // DSP 滤波器状态（持续演算，永无接缝）
                        double b0 = 0, b1 = 0, b2 = 0, b3 = 0, b4 = 0, b5 = 0, b6 = 0;
                        double brown = 0, lp1 = 0, lp2 = 0, hpPrev = 0, hpOut = 0;
                        long sampleIdx = 0;
                        float curGain = 0f;
                        float fadeGain = 1f;
                        final int fadeInSamples = (int) (SR * 0.70);
                        final float fadeOutStep = 1f / (SR * 0.45f);

                        while (running) {
                            for (int i = 0; i < pcm.length; i++) {
                                double w = rng.nextDouble() * 2.0 - 1.0;
                                double t = sampleIdx / (double) SR;
                                double sig;

                                if ("brown".equals(kind)) {
                                    // 深沉暖褐噪 + 柔和呼吸感慢调制
                                    brown = (brown + 0.024 * w) / 1.024;
                                    lp1 += 0.09 * (brown * 3.8 - lp1);
                                    lp2 += 0.06 * (lp1 - lp2);
                                    double breath = 0.86 + 0.14 * Math.sin(2.0 * Math.PI * 0.08 * t);
                                    sig = lp2 * breath * 0.72;
                                } else if ("pink".equals(kind)) {
                                    // Paul Kellet 7 阶丝绒粉红噪音
                                    b0 = 0.99886 * b0 + w * 0.0555179;
                                    b1 = 0.99332 * b1 + w * 0.0750759;
                                    b2 = 0.96900 * b2 + w * 0.1538520;
                                    b3 = 0.86650 * b3 + w * 0.3104856;
                                    b4 = 0.55000 * b4 + w * 0.5329522;
                                    b5 = -0.7616 * b5 - w * 0.0168980;
                                    double pink = (b0 + b1 + b2 + b3 + b4 + b5 + b6 + w * 0.5362) * 0.11;
                                    b6 = w * 0.115926;
                                    lp1 += 0.22 * (pink - lp1);
                                    double swell = 0.90 + 0.10 * Math.sin(2.0 * Math.PI * 0.06 * t);
                                    sig = lp1 * swell * 0.65;
                                } else if ("train".equals(kind)) {
                                    // 深夜电车：暖低频车厢低鸣 + 温柔规律铁轨双节拍（da-dum ...）
                                    brown = (brown + 0.028 * w) / 1.028;
                                    lp1 += 0.08 * (brown * 3.5 - lp1);
                                    double phase = t % 1.48;
                                    double clack = 0.0;
                                    if (phase < 0.07) {
                                        clack = Math.sin(Math.PI * phase / 0.07) * 0.34;
                                    } else if (phase > 0.22 && phase < 0.29) {
                                        clack = Math.sin(Math.PI * (phase - 0.22) / 0.07) * 0.26;
                                    }
                                    double rail = w * clack;
                                    lp2 += 0.14 * (rail - lp2);
                                    double hum = 0.035 * Math.sin(2.0 * Math.PI * 62.0 * t);
                                    sig = (lp1 * 0.62 + lp2 * 0.78 + hum);
                                } else {
                                    // 山涧溪流：双频起伏水声 + 轻微柔风拂叶
                                    b0 = 0.997 * b0 + w * 0.06;
                                    b1 = 0.985 * b1 + w * 0.09;
                                    b2 = 0.940 * b2 + w * 0.16;
                                    double base = (b0 + b1 + b2 + w * 0.18) * 0.18;
                                    lp1 += 0.26 * (base - lp1);
                                    hpOut = 0.94 * (hpOut + lp1 - hpPrev);
                                    hpPrev = lp1;
                                    double mod1 = 0.65 + 0.35 * Math.sin(2.0 * Math.PI * 0.23 * t + 0.6);
                                    double mod2 = 0.72 + 0.28 * Math.sin(2.0 * Math.PI * 0.37 * t);
                                    sig = (lp1 * 0.55 * mod1 + hpOut * 0.48 * mod2) * 0.85;
                                }

                                // 平滑包络：700ms 余弦淡入 + 实时音量平滑跟踪 + 450ms 淡出
                                float envIn = sampleIdx < fadeInSamples
                                        ? (float) (0.5 - 0.5 * Math.cos(Math.PI * sampleIdx / fadeInSamples))
                                        : 1f;
                                curGain += (targetVol - curGain) * 0.0025f;
                                if (fadingOut) {
                                    fadeGain = Math.max(0f, fadeGain - fadeOutStep);
                                }
                                double out = sig * curGain * envIn * fadeGain;
                                if (out > 0.96) {
                                    out = 0.96;
                                } else if (out < -0.96) {
                                    out = -0.96;
                                }
                                pcm[i] = (short) (out * 32767.0);
                                sampleIdx++;
                            }
                            if (fadingOut && fadeGain <= 0.0005f) {
                                break;
                            }
                            int written = at.write(pcm, 0, pcm.length);
                            if (written < 0) {
                                break;
                            }
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        if (at != null) {
                            try {
                                at.stop();
                            } catch (Throwable ignored) {
                            }
                            try {
                                at.release();
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
            }, "nomi-synth-noise");
            thread.setDaemon(true);
            thread.start();
        }
    }

    // ------------------------------------------------------------------ MUSIC layer (pure music player + background music)

    /**
     * Start (or resume) the music playlist from the saved track (or the first track) without resetting a
     * track that is already playing / paused. Used when narration starts with "music with narration" enabled.
     */
    public static void playMusic(Context c, int volumePercent) {
        if (c == null) {
            return;
        }
        final Context app = c.getApplicationContext();
        appCtx = app;
        musicVol = clamp(volumePercent);
        if (musicPlayer != null) {
            setMusicVolume(musicVol);
            if (musicPaused) {
                try {
                    musicPlayer.start();
                    musicPaused = false;
                    Prefs.setMusicActive(app, true, false);
                } catch (Throwable ignored) {
                }
                notifyMusic();
            }
            return;
        }
        List<String> names = playQueue(app);
        if (names.isEmpty()) {
            musicName = "";
            musicIndex = -1;
            Prefs.setMusicActive(app, false, false);
            return;
        }
        int idx = names.indexOf(Prefs.musicTrack(app));
        if (idx < 0) {
            idx = 0;
        }
        playMusicIndexInternal(app, idx);
    }

    public static void playMusicFile(Context c, String fileName, int volumePercent) {
        if (c == null || fileName == null || fileName.length() == 0) {
            stopMusic();
            return;
        }
        final Context app = c.getApplicationContext();
        appCtx = app;
        musicVol = clamp(volumePercent);
        List<String> names = playQueue(app);
        int idx = names.indexOf(fileName);
        if (idx < 0) {
            // Tapping a track outside the active playlist (e.g. from the asset list): switch to 全部音乐.
            Prefs.setMusicPlaylist(app, MusicStore.DEFAULT_ID);
            shuffleHistory.clear();
            names = playQueue(app);
            idx = names.indexOf(fileName);
        }
        if (idx < 0) {
            if (names.isEmpty()) {
                stopMusic();
            } else {
                playMusicIndexInternal(app, 0);
            }
            return;
        }
        shuffleHistory.clear();
        playMusicIndexInternal(app, idx);
    }

    public static void playMusicIndex(Context c, int index, int volumePercent) {
        if (c == null) {
            return;
        }
        final Context app = c.getApplicationContext();
        appCtx = app;
        musicVol = clamp(volumePercent);
        playMusicIndexInternal(app, index);
    }

    private static void playMusicIndexInternal(Context app, int idx) {
        playMusicIndexInner(app, idx);
        notifyMusic();
    }

    private static void playMusicIndexInner(Context app, int idx) {
        List<String> names = playQueue(app);
        if (names.isEmpty()) {
            stopMusic();
            return;
        }
        int n = names.size();
        idx = ((idx % n) + n) % n;
        releaseMusicPlayer();
        final String name = names.get(idx);
        File f = new File(Library.musicDir(app), name);
        if (!f.exists() || f.length() == 0) {
            musicName = "";
            musicIndex = -1;
            musicPaused = false;
            return;
        }
        MediaPlayer mp = null;
        try {
            mp = new MediaPlayer();
            mp.setAudioAttributes(musicAttrs());
            try {
                mp.setWakeMode(app, PowerManager.PARTIAL_WAKE_LOCK);
            } catch (Throwable ignored) {
            }
            mp.setDataSource(f.getAbsolutePath());
            // v0.9.0 play modes: loop_one repeats the same file in MediaPlayer; a single-track playlist
            // repeats too except in "order" mode (it plays once and then stops). order / shuffle /
            // loop_all advance in playNextOnCompletion().
            final boolean single = n == 1;
            final String mode = Prefs.musicPlayMode(app);
            final boolean repeatSelf = MODE_LOOP_ONE.equals(mode) || (single && !MODE_ORDER.equals(mode));
            mp.setLooping(repeatSelf);
            mp.prepare();
            final MediaPlayer me = mp;
            final Context fapp = app;
            mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer m) {
                    if (musicPlayer == me && !me.isLooping() && appCtx != null) {
                        playNextOnCompletion(fapp);
                    }
                }
            });
            mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer m, int what, int extra) {
                    if (musicPlayer == m) {
                        releaseMusicPlayer();
                        musicName = "";
                        musicIndex = -1;
                        musicPaused = false;
                        Prefs.setMusicActive(app, false, false);
                        // Let MusicService / UI drop their "playing" state instead of keeping a stale notification.
                        notifyMusic();
                    }
                    return true;
                }
            });
            float v = Math.max(0f, Math.min(1f, (musicVol / 100f) * musicDuck));
            mp.setVolume(v, v);
            mp.start();
            musicPlayer = mp;
            musicName = name;
            musicIndex = idx;
            musicPaused = false;
            Prefs.setMusicTrack(app, name);
            Prefs.setMusicActive(app, true, false);
        } catch (Throwable t) {
            if (mp != null) {
                try {
                    mp.release();
                } catch (Throwable ignored) {
                }
            }
            musicPlayer = null;
            musicName = "";
            musicIndex = -1;
            musicPaused = false;
        }
    }

    /**
     * Natural track end: loop_all -> next (wrap); order -> next or stop after the last track;
     * shuffle -> a random different track; loop_one is handled by MediaPlayer.setLooping().
     */
    private static void playNextOnCompletion(Context app) {
        List<String> names = playQueue(app);
        if (names.isEmpty()) {
            stopMusic();
            return;
        }
        int n = names.size();
        int cur = musicIndex;
        if (cur < 0) {
            cur = names.indexOf(musicName);
        }
        String mode = Prefs.musicPlayMode(app);
        if (MODE_ORDER.equals(mode)) {
            if (cur + 1 < n) {
                playMusicIndexInternal(app, cur + 1);
            } else {
                // end of playlist in "order" mode: stop playback (the track stays as the saved selection)
                stopMusic();
            }
        } else if (MODE_SHUFFLE.equals(mode)) {
            rememberShuffle(musicName);
            playMusicIndexInternal(app, randomOther(Math.max(0, cur), n));
        } else {
            playMusicIndexInternal(app, cur + 1);
        }
    }

    private static void rememberShuffle(String name) {
        if (name == null || name.length() == 0) {
            return;
        }
        shuffleHistory.add(name);
        while (shuffleHistory.size() > 200) {
            shuffleHistory.remove(0);
        }
    }

    /**
     * Re-apply the looping flag to the currently loaded track, so a play-mode change in the music
     * panel takes effect immediately (even in the middle of the current song).
     */
    public static void applyMusicPlayMode(Context c) {
        if (musicPlayer == null || c == null) {
            return;
        }
        try {
            int n = playQueue(c).size();
            String mode = Prefs.musicPlayMode(c);
            boolean repeatSelf = MODE_LOOP_ONE.equals(mode) || (n <= 1 && !MODE_ORDER.equals(mode));
            musicPlayer.setLooping(repeatSelf);
        } catch (Throwable ignored) {
        }
    }

    /** Pure music player: play / pause toggle. Starts the playlist if nothing is loaded. */
    public static void toggleMusic(Context c) {
        if (c != null) {
            appCtx = c.getApplicationContext();
        }
        if (musicPlayer != null) {
            try {
                if (musicPaused) {
                    musicPlayer.start();
                    musicPaused = false;
                } else {
                    musicPlayer.pause();
                    musicPaused = true;
                }
                if (appCtx != null) {
                    Prefs.setMusicActive(appCtx, true, musicPaused);
                }
            } catch (Throwable ignored) {
            }
            notifyMusic();
            return;
        }
        if (appCtx != null) {
            playMusic(appCtx, Prefs.musicVolume(appCtx));
        }
    }

    public static void nextMusic(Context c) {
        if (appCtx == null && c != null) {
            appCtx = c.getApplicationContext();
        }
        if (appCtx == null) {
            return;
        }
        List<String> names = playQueue(appCtx);
        if (names.isEmpty()) {
            return;
        }
        int cur = musicIndex;
        if (cur < 0) {
            cur = names.indexOf(musicName);
        }
        if (MODE_SHUFFLE.equals(Prefs.musicPlayMode(appCtx))) {
            rememberShuffle(musicName);
            playMusicIndexInternal(appCtx, randomOther(Math.max(0, cur), names.size()));
        } else {
            playMusicIndexInternal(appCtx, cur + 1);
        }
    }

    public static void prevMusic(Context c) {
        if (appCtx == null && c != null) {
            appCtx = c.getApplicationContext();
        }
        if (appCtx == null) {
            return;
        }
        List<String> names = playQueue(appCtx);
        if (names.isEmpty()) {
            return;
        }
        int cur = musicIndex;
        if (cur < 0) {
            cur = names.indexOf(musicName);
        }
        if (MODE_SHUFFLE.equals(Prefs.musicPlayMode(appCtx))) {
            // Go back through the real shuffle history when available.
            while (!shuffleHistory.isEmpty()) {
                String prev = shuffleHistory.remove(shuffleHistory.size() - 1);
                int pi = names.indexOf(prev);
                if (pi >= 0 && !prev.equals(musicName)) {
                    playMusicIndexInternal(appCtx, pi);
                    return;
                }
            }
            playMusicIndexInternal(appCtx, randomOther(Math.max(0, cur), names.size()));
        } else {
            if (cur < 0) {
                cur = 0;
            }
            playMusicIndexInternal(appCtx, cur - 1);
        }
    }

    public static void stopMusic() {
        releaseMusicPlayer();
        musicName = "";
        musicIndex = -1;
        musicPaused = false;
        shuffleHistory.clear();
        if (appCtx != null) {
            Prefs.setMusicActive(appCtx, false, false);
        }
        notifyMusic();
    }

    public static void setMusicVolume(int volumePercent) {
        musicVol = clamp(volumePercent);
        applyMusicVolume();
    }

    public static int musicVolume() {
        return musicVol;
    }

    public static boolean musicPlaying() {
        return musicPlayer != null && !musicPaused;
    }

    public static boolean isMusicPaused() {
        return musicPlayer != null && musicPaused;
    }

    public static String currentMusicName() {
        return musicName;
    }

    public static int currentMusicIndex() {
        return musicIndex;
    }

    // ---- v0.9.3: position / duration / seek for the standalone music page

    /** Current playback position in ms (0 when nothing is loaded). */
    public static int musicPosition() {
        if (musicPlayer == null) {
            return 0;
        }
        try {
            return Math.max(0, musicPlayer.getCurrentPosition());
        } catch (Throwable t) {
            return 0;
        }
    }

    /** Duration of the loaded track in ms (0 when unknown / nothing loaded). */
    public static int musicDuration() {
        if (musicPlayer == null) {
            return 0;
        }
        try {
            return Math.max(0, musicPlayer.getDuration());
        } catch (Throwable t) {
            return 0;
        }
    }

    /** Seek the loaded music track to {@code ms} (clamped to the track duration). */
    public static void seekMusic(int ms) {
        if (musicPlayer == null) {
            return;
        }
        try {
            int d = musicPlayer.getDuration();
            int pos = Math.max(0, ms);
            if (d > 0) {
                pos = Math.min(pos, Math.max(0, d - 200));
            }
            musicPlayer.seekTo(pos);
        } catch (Throwable ignored) {
        }
        notifyMusic();
    }

    private static void releaseMusicPlayer() {
        if (musicPlayer != null) {
            try {
                musicPlayer.setOnCompletionListener(null);
            } catch (Throwable ignored) {
            }
            try {
                musicPlayer.setOnErrorListener(null);
            } catch (Throwable ignored) {
            }
            try {
                musicPlayer.stop();
            } catch (Throwable ignored) {
            }
            try {
                musicPlayer.release();
            } catch (Throwable ignored) {
            }
            musicPlayer = null;
        }
    }

    // ------------------------------------------------------------------ stop / fade (both layers)

    public static void stop() {
        boolean hadMusic = musicPlayer != null;
        fadeToken++;
        if (handler != null) {
            handler.removeCallbacksAndMessages(null);
        }
        releaseNoisePlayer();
        releaseMusicPlayer();
        noiseId = "";
        musicName = "";
        musicIndex = -1;
        musicPaused = false;
        shuffleHistory.clear();
        if (appCtx != null) {
            Prefs.setMusicActive(appCtx, false, false);
        }
        if (hadMusic) {
            notifyMusic();
        }
    }

    /** Gradually lowers both layers over ms milliseconds, then stops everything. Main thread. */
    public static void fadeOutAndStop(final long ms) {
        if (noisePlayer == null && synthNoise == null && musicPlayer == null) {
            stop();
            return;
        }
        final int myToken = ++fadeToken;
        final long start = System.currentTimeMillis();
        final float startNoise = Math.max(0f, Math.min(1f, noiseVol / 100f));
        final float startMusic = Math.max(0f, Math.min(1f, musicVol / 100f));
        final long total = Math.max(200L, ms);
        final Handler h = handler();
        h.removeCallbacksAndMessages(null);
        h.post(new Runnable() {
            @Override
            public void run() {
                if (myToken != fadeToken) {
                    return;
                }
                long elapsed = System.currentTimeMillis() - start;
                if (elapsed >= total) {
                    stop();
                    return;
                }
                float k = 1f - (elapsed / (float) total);
                float kk = k * k;
                try {
                    if (noisePlayer != null) {
                        noisePlayer.setVolume(startNoise * kk, startNoise * kk);
                    }
                    if (synthNoise != null) {
                        synthNoise.setVolume(startNoise * kk);
                    }
                } catch (Throwable ignored) {
                }
                try {
                    if (musicPlayer != null) {
                        musicPlayer.setVolume(startMusic * kk, startMusic * kk);
                    }
                } catch (Throwable ignored) {
                }
                h.postDelayed(this, 100);
            }
        });
    }
}
