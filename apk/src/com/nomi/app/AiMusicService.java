package com.nomi.app;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

/**
 * §5.15 AI 音乐抽象层：界面只依赖 {@link #generate(Context, Request, Callback)} 与 {@link Task}，
 * 不直接调用任何厂商 SDK。当前为本地占位合成（舒缓长音 WAV），后续可替换为真实生成服务。
 */
public final class AiMusicService {

    public static final int MIN_DURATION = 60;
    public static final int MAX_DURATION = 600;
    public static final int MIN_BPM = 40;
    public static final int MAX_BPM = 100;

    public static final class Request {
        public String prompt = "";
        public String tags = "";
        public int durationSec = 120;
        public String instrument = "钢琴";
        public int bpm = 60;
        public int count = 1;
    }

    public static final class Task {
        public String id = "";
        public String status = "queued"; // queued / generating / done / failed
        public String audioPath = "";
        public String error = "";
        public int durationSec = 120;
        public int bpm = 60;
        public long createdAt = 0L;

        public boolean isDone() {
            return "done".equals(status);
        }

        public boolean isFailed() {
            return "failed".equals(status);
        }
    }

    public interface Callback {
        void onUpdate(Task task);
    }

    private AiMusicService() {
    }

    public static File musicDir(Context c) {
        File d = new File(c.getApplicationContext().getFilesDir(), "ai_music");
        if (!d.exists()) {
            d.mkdirs();
        }
        return d;
    }

    public static int baseFreq(String instrument) {
        if (instrument == null) {
            return 26163;
        }
        if (instrument.contains("吉他")) {
            return 19600;
        }
        if (instrument.contains("竖琴")) {
            return 29366;
        }
        if (instrument.contains("长笛")) {
            return 34923;
        }
        if (instrument.contains("八音盒")) {
            return 52325;
        }
        if (instrument.contains("环境") || instrument.contains("氛围")) {
            return 14683;
        }
        if (instrument.contains("海浪") || instrument.contains("雨")) {
            return 17461;
        }
        return 26163; // 钢琴
    }

    /**
     * 提交生成任务：立即返回 queued 状态的 Task，随后后台线程推进 generating → done / failed，
     * 每次状态变化通过 Callback 在主线程回调。
     */
    public static Task generate(final Context c, final Request req, final Callback cb) {
        final Context app = c.getApplicationContext();
        final Handler h = new Handler(Looper.getMainLooper());
        final Task task = new Task();
        task.id = "ai" + System.currentTimeMillis();
        task.status = "queued";
        task.createdAt = System.currentTimeMillis();
        task.durationSec = req == null ? 120 : Math.max(MIN_DURATION, Math.min(MAX_DURATION, req.durationSec));
        task.bpm = req == null ? 60 : Math.max(MIN_BPM, Math.min(MAX_BPM, req.bpm));
        final Request r = req == null ? new Request() : req;

        h.post(new Runnable() {
            @Override
            public void run() {
                if (cb != null) {
                    cb.onUpdate(task);
                }
            }
        });

        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(650L);
                    synchronized (task) {
                        task.status = "generating";
                    }
                    h.post(new Runnable() {
                        @Override
                        public void run() {
                            if (cb != null) {
                                cb.onUpdate(task);
                            }
                        }
                    });
                    File out = new File(musicDir(app), task.id + ".wav");
                    writePlaceholderWav(out, r.instrument, task.bpm, task.durationSec);
                    synchronized (task) {
                        task.audioPath = out.getAbsolutePath();
                        task.status = "done";
                    }
                    h.post(new Runnable() {
                        @Override
                        public void run() {
                            if (cb != null) {
                                cb.onUpdate(task);
                            }
                        }
                    });
                } catch (final Throwable t) {
                    synchronized (task) {
                        task.status = "failed";
                        task.error = t.getMessage() == null ? t.toString() : t.getMessage();
                    }
                    h.post(new Runnable() {
                        @Override
                        public void run() {
                            if (cb != null) {
                                cb.onUpdate(task);
                            }
                        }
                    });
                }
            }
        }, "nomi-ai-music").start();
        return task;
    }

    /**
     * 本地占位合成：暖色三和弦铺底 + 缓慢呼吸包络 + 首尾渐入渐出，输出 22050Hz 16-bit 单声道 WAV。
     */
    private static void writePlaceholderWav(File out, String instrument, int bpm, int durationSec) throws Exception {
        final int sampleRate = 22050;
        final int total = sampleRate * durationSec;
        final int baseFreq = baseFreq(instrument); // 以 0.01Hz 为单位
        final int beatSamples = Math.max(1, (int) (60.0 / Math.max(1, bpm) * sampleRate));
        final int chordSamples = Math.max(1, beatSamples * 4);
        // 和弦根音偏移（半音）：温柔大七 / 小调 / 挂留
        final int[][] chords = {
                {0, 4, 7, 11},
                {-3, 0, 4, 7},
                {-5, -1, 2, 6},
                {-7, -3, 0, 4}
        };
        final int fade = Math.min(total / 4, sampleRate * 3);
        File parent = out.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        OutputStream os = new BufferedOutputStream(new FileOutputStream(out), 1 << 16);
        try {
            writeAscii(os, "RIFF");
            writeIntLE(os, 36 + total * 2);
            writeAscii(os, "WAVEfmt ");
            writeIntLE(os, 16);
            writeShortLE(os, 1);
            writeShortLE(os, 1);
            writeIntLE(os, sampleRate);
            writeIntLE(os, sampleRate * 2);
            writeShortLE(os, 2);
            writeShortLE(os, 16);
            writeAscii(os, "data");
            writeIntLE(os, total * 2);
            byte[] buf = new byte[8192];
            int bi = 0;
            double[] phase = new double[4];
            int lastChord = -1;
            double[] freqs = new double[4];
            for (int i = 0; i < total; i++) {
                int chordIdx = (i / chordSamples) % chords.length;
                if (chordIdx != lastChord) {
                    lastChord = chordIdx;
                    for (int k = 0; k < 4; k++) {
                        freqs[k] = baseFreq * Math.pow(2.0, chords[chordIdx][k] / 12.0) / 100.0;
                    }
                }
                // 呼吸感：两个不同周期的缓慢 LFO
                double t = (double) i / sampleRate;
                double breath = 0.72 + 0.28 * Math.sin(2.0 * Math.PI * 0.07 * t);
                double wander = 0.85 + 0.15 * Math.sin(2.0 * Math.PI * 0.023 * t + 1.3);
                double s = 0.0;
                for (int k = 0; k < 4; k++) {
                    phase[k] += 2.0 * Math.PI * freqs[k] / sampleRate;
                    if (phase[k] > 2.0 * Math.PI) {
                        phase[k] -= 2.0 * Math.PI;
                    }
                    double w = k == 0 ? 1.0 : (k == 3 ? 0.35 : 0.6);
                    s += w * (Math.sin(phase[k]) + 0.22 * Math.sin(2.0 * phase[k]));
                }
                s *= 0.085 * breath * wander;
                // 首尾渐入渐出
                if (i < fade) {
                    s *= (double) i / fade;
                } else if (i > total - fade) {
                    s *= (double) (total - i) / fade;
                }
                int v = (int) Math.round(s * 32767.0);
                if (v > 32767) {
                    v = 32767;
                } else if (v < -32768) {
                    v = -32768;
                }
                buf[bi++] = (byte) (v & 0xFF);
                buf[bi++] = (byte) ((v >> 8) & 0xFF);
                if (bi >= buf.length) {
                    os.write(buf, 0, bi);
                    bi = 0;
                }
            }
            if (bi > 0) {
                os.write(buf, 0, bi);
            }
        } finally {
            os.close();
        }
    }

    private static void writeAscii(OutputStream os, String s) throws Exception {
        os.write(s.getBytes("US-ASCII"));
    }

    private static void writeIntLE(OutputStream os, int v) throws Exception {
        os.write(v & 0xFF);
        os.write((v >> 8) & 0xFF);
        os.write((v >> 16) & 0xFF);
        os.write((v >> 24) & 0xFF);
    }

    private static void writeShortLE(OutputStream os, int v) throws Exception {
        os.write(v & 0xFF);
        os.write((v >> 8) & 0xFF);
    }
}
