package com.nomi.app;

import android.content.Context;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.Looper;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * v0.9.3 AI 音乐能力（音乐页的 AI 模块，全部在本机完成，不上传音频）：
 * <ul>
 *   <li>{@link #transcribeScore}：任意歌曲 → 解码 PCM → 自相关音高检测 → C 调简谱文本。</li>
 *   <li>{@link #arrange}：任意歌曲 → 提取主旋律 → 用目标乐器音色重新合成器乐纯音乐（WAV），
 *       并保存为 AI 曲目，可一键加入曲库。</li>
 * </ul>
 * 真实云端生成 / 商业级改编音源尚未接入的地方保留在同一接口下，界面只需继续调用这两个方法。
 */
public final class MusicAi {

    private MusicAi() {
    }

    /** Instruments offered by the arrangement card. */
    public static final String[] ARRANGE_INSTRUMENTS = {"钢琴", "八音盒", "竖琴", "长笛", "吉他", "大提琴", "古筝", "环境氛围"};

    private static final int TARGET_SR = 11025;
    private static final int MAX_ANALYZE_SEC = 180;
    private static final int FRAME_LEN = 1024;
    private static final int HOP = 512;
    private static final double MIN_FREQ = 75.0;
    private static final double MAX_FREQ = 1200.0;

    public interface Callback<T> {
        void onDone(T result);

        void onError(String message);
    }

    public static final class ScoreResult {
        public String title = "";
        public String notation = "";
        public String summary = "";
        public int noteCount = 0;
        public int durationSec = 0;
        public float coveragePercent = 0f;
        /** First (up to 160) recognised notes as MIDI numbers and start times in ms, for visual notation. */
        public int[] midis = new int[0];
        public int[] startMs = new int[0];

        public String toText() {
            return "《" + title + "》\n" + summary + "\n\n—— 简谱（C 调，1 = C4）——\n"
                    + "记号：1 2 3 4 5 6 7 = do re mi fa sol la si；# = 升半音；' = 高八度；, = 低八度\n\n"
                    + notation;
        }
    }

    public static final class ArrangeResult {
        public File file;
        public String title = "";
        public String instrument = "";
        public int durationSec = 0;
        public int noteCount = 0;
        public float coveragePercent = 0f;
        public Community.AiTrack track;

        public String toText() {
            return "《" + title + "》\n已用「" + instrument + "」重新演奏为纯音乐\n"
                    + "时长 " + MusicMeta.formatDuration(durationSec * 1000) + " · 识别到 " + noteCount
                    + " 个旋律音 · 音高覆盖 " + Math.round(coveragePercent) + "%\n\n"
                    + "说明：本机自动提取主旋律并用「" + instrument + "」音色重新合成，属于轻量级改编；"
                    + "更精细的多声部编曲将在接入云端改编引擎后提供。曲目已保存到「AI 曲目」，可以试听或加入曲库。";
        }
    }

    // ================================================================ score (识谱)

    /**
     * Analyse an audio file and produce a rough numbered-notation (C major) melody score.
     * Runs on a background thread; callbacks are delivered on the main thread.
     */
    public static void transcribeScore(final Context c, final File src, final Callback<ScoreResult> cb) {
        final Context app = c.getApplicationContext();
        final Handler h = new Handler(Looper.getMainLooper());
        if (src == null || !src.isFile()) {
            deliverError(h, cb, "找不到要识谱的音频文件");
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Decoded d = decode(app, src);
                    if (d.samples.length < FRAME_LEN * 4) {
                        throw new IOException("音频太短，无法识谱");
                    }
                    Frame[] frames = trackPitches(d.samples, d.sr);
                    ScoreResult r = buildScore(src.getName(), frames, d.sr, d.samples.length);
                    deliverDone(h, cb, r);
                } catch (Throwable t) {
                    deliverError(h, cb, msg(t));
                }
            }
        }, "nomi-ai-score").start();
    }

    private static ScoreResult buildScore(String fileName, Frame[] frames, int sr, int sampleCount) throws IOException {
        List<int[]> notes = smoothNotes(frames); // {midi, startFrame}
        if (notes.isEmpty()) {
            throw new IOException("没有识别到清晰的旋律音高（可能是纯节奏、噪音，或音频过短）");
        }
        ScoreResult r = new ScoreResult();
        r.title = baseName(fileName);
        r.durationSec = sampleCount / Math.max(1, sr);
        r.noteCount = notes.size();
        int total = Math.max(1, frames.length);
        r.coveragePercent = 100f * voicedCount(frames) / total;
        r.summary = "共识别 " + notes.size() + " 个旋律音 · 有效音高帧 " + Math.round(r.coveragePercent)
                + "% · 分析时长 " + MusicMeta.formatDuration(r.durationSec * 1000)
                + "（自动识谱，节奏与和弦未标注，仅供参考）";
        int vis = Math.min(notes.size(), 160);
        r.midis = new int[vis];
        r.startMs = new int[vis];
        for (int i = 0; i < vis; i++) {
            r.midis[i] = notes.get(i)[0];
            r.startMs[i] = notes.get(i)[1] * HOP * 1000 / Math.max(1, sr);
        }

        StringBuilder sb = new StringBuilder();
        int shown = Math.min(notes.size(), 480);
        int bar = 0;
        int lineBars = 0;
        for (int i = 0; i < shown; i++) {
            int[] n = notes.get(i);
            if (bar == 0) {
                if (lineBars == 0) {
                    int sec = n[1] * HOP / Math.max(1, sr);
                    if (sb.length() > 0) {
                        sb.append('\n');
                    }
                    sb.append('[').append(String.format(Locale.US, "%d:%02d", sec / 60, sec % 60)).append("] ");
                } else {
                    sb.append(" | ");
                }
            } else {
                sb.append(' ');
            }
            sb.append(notationOf(n[0]));
            bar++;
            if (bar >= 8) {
                bar = 0;
                lineBars++;
                if (lineBars >= 4) {
                    lineBars = 0;
                }
            }
        }
        if (notes.size() > shown) {
            sb.append("\n…（仅显示前 ").append(shown).append(" 个音符）");
        }
        r.notation = sb.toString();
        return r;
    }

    private static String baseName(String fileName) {
        if (fileName == null) {
            return "";
        }
        int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }

    /** MIDI note → C-major numbered notation token (C4 = "1"). */
    public static String notationOf(int midi) {
        int[] pcToNum = {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11};
        int pc = ((midi % 12) + 12) % 12;
        int oct = midi / 12 - 1; // C4 = midi 60 → oct 4
        String[] sharp = {"1", "#1", "2", "#2", "3", "4", "#4", "5", "#5", "6", "#6", "7"};
        String s = sharp[pcToNum[pc]];
        if (oct >= 5) {
            s = s + "'";
        } else if (oct <= 3) {
            s = s + ",";
        }
        return s;
    }

    // ================================================================ arrange (改编)

    /**
     * Re-perform an audio file with a target instrument: the dominant melody is extracted from the
     * source audio and re-synthesised with the chosen instrument timbre, producing an instrumental
     * WAV saved as an AI track. Runs on a background thread; callbacks on the main thread.
     */
    public static void arrange(final Context c, final File src, final String instrument, final Callback<ArrangeResult> cb) {
        final Context app = c.getApplicationContext();
        final Handler h = new Handler(Looper.getMainLooper());
        if (src == null || !src.isFile()) {
            deliverError(h, cb, "找不到要改编的音频文件");
            return;
        }
        final String ins = instrument == null || instrument.trim().length() == 0 ? "钢琴" : instrument.trim();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Decoded d = decode(app, src);
                    if (d.samples.length < FRAME_LEN * 4) {
                        throw new IOException("音频太短，无法改编");
                    }
                    Frame[] frames = trackPitches(d.samples, d.sr);
                    int voiced = voicedCount(frames);
                    if (voiced < 4) {
                        throw new IOException("没有识别到清晰的旋律音高，无法自动改编（纯节奏 / 噪音音频暂不支持）");
                    }
                    short[] out = renderMelody(frames, d.sr, ins);
                    if (out == null || out.length == 0) {
                        throw new IOException("改编结果为空");
                    }
                    File dir = AiMusicService.musicDir(app);
                    File file = new File(dir, "arr_" + System.currentTimeMillis() + ".wav");
                    writeWav(file, out, d.sr);

                    ArrangeResult r = new ArrangeResult();
                    r.file = file;
                    r.title = baseName(src.getName());
                    r.instrument = ins;
                    r.durationSec = out.length / Math.max(1, d.sr);
                    r.noteCount = smoothNotes(frames).size();
                    r.coveragePercent = 100f * voiced / Math.max(1, frames.length);

                    Community.AiTrack tr = new Community.AiTrack();
                    tr.name = r.title + " · " + ins + "改编";
                    tr.prompt = "由《" + src.getName() + "》自动提取主旋律并重新演奏";
                    tr.tags = ins;
                    tr.instrument = ins;
                    tr.bpm = 0;
                    tr.durationSec = r.durationSec;
                    tr.filePath = file.getAbsolutePath();
                    tr.createdAt = System.currentTimeMillis();
                    tr.inMix = false;
                    r.track = Community.saveAiTrack(app, tr);
                    deliverDone(h, cb, r);
                } catch (Throwable t) {
                    deliverError(h, cb, msg(t));
                }
            }
        }, "nomi-ai-arrange").start();
    }

    /** Collect the dominant melody as {midi, startFrame} notes (median filtered, blips removed). */
    private static List<int[]> smoothNotes(Frame[] frames) {
        int n = frames.length;
        int[] midi = new int[n];
        for (int i = 0; i < n; i++) {
            midi[i] = frames[i] != null && frames[i].voiced
                    ? (int) Math.round(69 + 12 * Math.log(frames[i].freq / 440.0) / Math.log(2)) : -1;
        }
        // 3-point median over voiced neighbours
        int[] med = new int[n];
        for (int i = 0; i < n; i++) {
            int a = i > 0 && midi[i - 1] > 0 ? midi[i - 1] : -1;
            int b = midi[i];
            int c2 = i + 1 < n && midi[i + 1] > 0 ? midi[i + 1] : -1;
            int[] v = new int[3];
            int k = 0;
            if (a > 0) {
                v[k++] = a;
            }
            if (b > 0) {
                v[k++] = b;
            }
            if (c2 > 0) {
                v[k++] = c2;
            }
            if (k == 0) {
                med[i] = -1;
            } else {
                Arrays.sort(v, 0, k);
                med[i] = v[k / 2];
            }
        }
        // remove isolated 1-frame blips
        for (int i = 1; i + 1 < n; i++) {
            if (med[i] > 0 && med[i - 1] != med[i] && med[i + 1] != med[i]) {
                if (med[i - 1] == med[i + 1]) {
                    med[i] = med[i - 1];
                } else if (med[i - 1] < 0 && med[i + 1] < 0) {
                    med[i] = -1;
                }
            }
        }
        List<int[]> out = new ArrayList<>();
        int i = 0;
        while (i < n) {
            int m = med[i];
            int j = i;
            while (j < n && med[j] == m) {
                j++;
            }
            if (m >= 36 && m <= 96) {
                out.add(new int[]{m, i});
            }
            i = j;
        }
        return out;
    }

    // ================================================================ pitch tracking

    private static final class Frame {
        boolean voiced;
        float freq;
        float rms;
    }

    private static int voicedCount(Frame[] frames) {
        int v = 0;
        for (Frame f : frames) {
            if (f.voiced) {
                v++;
            }
        }
        return v;
    }

    /** Autocorrelation pitch tracker over ~11 kHz mono PCM; one result per {@link #HOP} samples. */
    private static Frame[] trackPitches(short[] pcm, int sr) {
        int n = pcm.length;
        if (n < FRAME_LEN) {
            return new Frame[0];
        }
        int count = (n - FRAME_LEN) / HOP + 1;
        Frame[] out = new Frame[Math.max(0, count)];
        int minLag = Math.max(2, (int) Math.floor(sr / MAX_FREQ));
        int maxLag = Math.min(FRAME_LEN / 2 - 2, (int) Math.ceil(sr / MIN_FREQ));
        double[] x = new double[FRAME_LEN];
        double[] r = new double[FRAME_LEN / 2];
        for (int fi = 0; fi < count; fi++) {
            int off = fi * HOP;
            double mean = 0;
            for (int i = 0; i < FRAME_LEN; i++) {
                double v = pcm[off + i];
                x[i] = v;
                mean += v;
            }
            mean /= FRAME_LEN;
            double energy = 0;
            for (int i = 0; i < FRAME_LEN; i++) {
                x[i] -= mean;
                energy += x[i] * x[i];
            }
            Frame f = new Frame();
            out[fi] = f;
            double rms = Math.sqrt(energy / FRAME_LEN);
            f.rms = (float) rms;
            if (rms < 160.0) {
                continue; // silence / very quiet
            }
            double best = -1.0;
            double e0 = energy;
            for (int lag = minLag; lag <= maxLag; lag++) {
                double s = 0;
                double e1 = 0;
                int lim = FRAME_LEN - lag;
                for (int i = 0; i < lim; i++) {
                    double a = x[i];
                    double b = x[i + lag];
                    s += a * b;
                    e1 += b * b;
                }
                double denom = Math.sqrt(e0 * e1);
                double v = denom > 1e-9 ? s / denom : 0.0;
                r[lag] = v;
                if (v > best) {
                    best = v;
                }
                // the next lag window drops one leading term: x[N-(lag+1)] = x[lim-1]
                if (lim - 1 >= 0) {
                    e0 -= x[lim - 1] * x[lim - 1];
                }
                if (e0 < 0) {
                    e0 = 0;
                }
            }
            if (best < 0.5) {
                continue;
            }
            // Prefer the first strong local peak (>= 88% of the best) to avoid octave-down errors.
            int chosen = -1;
            double threshold = best * 0.88;
            for (int lag = minLag + 1; lag < maxLag; lag++) {
                double v = r[lag];
                if (v >= threshold && v >= r[lag - 1] && v >= r[lag + 1]) {
                    chosen = lag;
                    break;
                }
            }
            if (chosen < 0) {
                for (int lag = minLag; lag <= maxLag; lag++) {
                    if (r[lag] == best) {
                        chosen = lag;
                        break;
                    }
                }
            }
            if (chosen <= 0) {
                continue;
            }
            double refined = chosen;
            if (chosen > minLag && chosen < maxLag) {
                double a = r[chosen - 1];
                double b = r[chosen];
                double c2 = r[chosen + 1];
                double den = a - 2 * b + c2;
                if (Math.abs(den) > 1e-9) {
                    refined = chosen + 0.5 * (a - c2) / den;
                }
            }
            double freq = sr / refined;
            if (freq >= MIN_FREQ * 0.9 && freq <= MAX_FREQ * 1.1) {
                f.voiced = true;
                f.freq = (float) freq;
            }
        }
        return out;
    }

    // ================================================================ synthesis (arrange)

    private static final class Timbre {
        double[] harmonics;
        double[] amps;
        double attackSec;
        double decayPerSec;
        double gain;
        int transpose; // semitones

        Timbre(double[] h, double[] a, double attackSec, double decayPerSec, double gain, int transpose) {
            this.harmonics = h;
            this.amps = a;
            this.attackSec = attackSec;
            this.decayPerSec = decayPerSec;
            this.gain = gain;
            this.transpose = transpose;
        }
    }

    private static Timbre timbreOf(String instrument) {
        String ins = instrument == null ? "" : instrument;
        if (ins.contains("八音盒")) {
            return new Timbre(new double[]{1, 3, 6}, new double[]{1.0, 0.22, 0.10}, 0.002, 4.2, 0.9, 12);
        }
        if (ins.contains("竖琴")) {
            return new Timbre(new double[]{1, 2, 3, 4}, new double[]{1.0, 0.35, 0.15, 0.06}, 0.005, 1.3, 0.9, 0);
        }
        if (ins.contains("长笛")) {
            return new Timbre(new double[]{1, 2, 3}, new double[]{1.0, 0.18, 0.05}, 0.045, 0.25, 0.8, 12);
        }
        if (ins.contains("吉他")) {
            return new Timbre(new double[]{1, 2, 3, 4, 5}, new double[]{1.0, 0.5, 0.28, 0.14, 0.07}, 0.003, 2.0, 0.9, 0);
        }
        if (ins.contains("大提琴")) {
            return new Timbre(new double[]{1, 2, 3, 4, 5}, new double[]{1.0, 0.55, 0.30, 0.16, 0.08}, 0.04, 0.55, 0.85, -12);
        }
        if (ins.contains("古筝")) {
            return new Timbre(new double[]{1, 2, 3, 4, 5, 6}, new double[]{1.0, 0.5, 0.33, 0.2, 0.12, 0.07}, 0.002, 2.6, 0.9, 0);
        }
        if (ins.contains("环境") || ins.contains("氛围")) {
            return new Timbre(new double[]{1, 2, 3}, new double[]{1.0, 0.28, 0.1}, 0.22, 0.18, 0.75, 0);
        }
        // 钢琴 (default)
        return new Timbre(new double[]{1, 2, 3, 4}, new double[]{1.0, 0.42, 0.2, 0.09}, 0.006, 1.6, 0.95, 0);
    }

    /** Render the tracked melody frames into a mono 16-bit PCM signal with the instrument timbre. */
    private static short[] renderMelody(Frame[] frames, int sr, String instrument) {
        int n = frames.length;
        if (n == 0) {
            return null;
        }
        // per-frame midi (with median smoothing), -1 = rest
        int[] midi = new int[n];
        for (int i = 0; i < n; i++) {
            midi[i] = frames[i].voiced
                    ? (int) Math.round(69 + 12 * Math.log(frames[i].freq / 440.0) / Math.log(2)) : -1;
        }
        int[] med = new int[n];
        for (int i = 0; i < n; i++) {
            int a = i > 0 && midi[i - 1] > 0 ? midi[i - 1] : -1;
            int b = midi[i];
            int c2 = i + 1 < n && midi[i + 1] > 0 ? midi[i + 1] : -1;
            int[] v = new int[3];
            int k = 0;
            if (a > 0) {
                v[k++] = a;
            }
            if (b > 0) {
                v[k++] = b;
            }
            if (c2 > 0) {
                v[k++] = c2;
            }
            if (k == 0) {
                med[i] = -1;
            } else {
                Arrays.sort(v, 0, k);
                med[i] = v[k / 2];
            }
        }
        Timbre tb = timbreOf(instrument);
        int total = n * HOP + FRAME_LEN;
        float[] buf = new float[total];
        double[] phase = new double[tb.harmonics.length];
        int prevMidi = -1;
        int noteStart = 0;
        int releaseSamples = (int) (0.012 * sr);
        for (int fi = 0; fi < n; fi++) {
            int m = med[fi];
            int eff = m > 0 ? m + tb.transpose : -1;
            if (eff > 0 && (eff < 24 || eff > 108)) {
                eff = m;
            }
            if (eff != prevMidi) {
                for (int k = 0; k < phase.length; k++) {
                    phase[k] = 0;
                }
                noteStart = fi;
                prevMidi = eff;
            }
            if (eff <= 0) {
                continue;
            }
            double freq = 440.0 * Math.pow(2.0, (eff - 69) / 12.0);
            boolean last = fi + 1 >= n || med[fi + 1] != m;
            int attackSamples = Math.max(1, (int) (tb.attackSec * sr));
            double loud = 0.2 + 0.8 * Math.min(1.0, frames[fi].rms / 6500.0);
            float[] frameOut = new float[HOP];
            for (int j = 0; j < HOP; j++) {
                int elapsedSamples = (fi - noteStart) * HOP + j;
                double t = (double) elapsedSamples / sr;
                double env = tb.gain * Math.exp(-tb.decayPerSec * t) * loud;
                if (elapsedSamples < attackSamples) {
                    env *= (double) (elapsedSamples + 1) / attackSamples;
                }
                if (last && j >= HOP - releaseSamples) {
                    env *= (double) (HOP - j) / Math.max(1, releaseSamples);
                }
                double s = 0;
                for (int k = 0; k < tb.harmonics.length; k++) {
                    double f = freq * tb.harmonics[k];
                    if (f > sr * 0.45) {
                        continue;
                    }
                    s += tb.amps[k] * Math.sin(phase[k]);
                    phase[k] += 2.0 * Math.PI * f / sr;
                    if (phase[k] > 2.0 * Math.PI) {
                        phase[k] -= 2.0 * Math.PI;
                    }
                }
                frameOut[j] = (float) (s * env);
            }
            int base = fi * HOP;
            for (int j = 0; j < HOP && base + j < buf.length; j++) {
                buf[base + j] += frameOut[j];
            }
        }
        // find peak and normalise to ~0.72 full scale
        float peak = 0;
        for (float v : buf) {
            float a = Math.abs(v);
            if (a > peak) {
                peak = a;
            }
        }
        if (peak < 1e-4f) {
            return null;
        }
        float scale = 0.72f / peak;
        // trim trailing silence
        int end = buf.length;
        while (end > 0 && Math.abs(buf[end - 1]) < 1e-5f) {
            end--;
        }
        short[] out = new short[end];
        for (int i = 0; i < end; i++) {
            int v = Math.round(buf[i] * scale * 32767f);
            if (v > 32767) {
                v = 32767;
            } else if (v < -32768) {
                v = -32768;
            }
            out[i] = (short) v;
        }
        return out;
    }

    private static void writeWav(File out, short[] pcm, int sampleRate) throws IOException {
        File parent = out.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        int dataLen = pcm.length * 2;
        OutputStream os = new BufferedOutputStream(new FileOutputStream(out), 1 << 16);
        try {
            writeAscii(os, "RIFF");
            writeIntLE(os, 36 + dataLen);
            writeAscii(os, "WAVEfmt ");
            writeIntLE(os, 16);
            writeShortLE(os, 1);
            writeShortLE(os, 1);
            writeIntLE(os, sampleRate);
            writeIntLE(os, sampleRate * 2);
            writeShortLE(os, 2);
            writeShortLE(os, 16);
            writeAscii(os, "data");
            writeIntLE(os, dataLen);
            byte[] buf = new byte[8192];
            int bi = 0;
            for (short s : pcm) {
                buf[bi++] = (byte) (s & 0xFF);
                buf[bi++] = (byte) ((s >> 8) & 0xFF);
                if (bi >= buf.length) {
                    os.write(buf, 0, bi);
                    bi = 0;
                }
            }
            if (bi > 0) {
                os.write(buf, 0, bi);
            }
            os.flush();
        } finally {
            try {
                os.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void writeAscii(OutputStream os, String s) throws IOException {
        os.write(s.getBytes(StandardCharsets.US_ASCII));
    }

    private static void writeIntLE(OutputStream os, int v) throws IOException {
        os.write(v & 0xFF);
        os.write((v >> 8) & 0xFF);
        os.write((v >> 16) & 0xFF);
        os.write((v >> 24) & 0xFF);
    }

    private static void writeShortLE(OutputStream os, int v) throws IOException {
        os.write(v & 0xFF);
        os.write((v >> 8) & 0xFF);
    }

    // ================================================================ decoding

    private static final class Decoded {
        short[] samples;
        int sr;
    }

    private static final class DecodeState {
        int sr;
        int channels;
        int step;
        int accCount;
        float acc;
        boolean floatPcm;
        short[] out;
        int size;
        int maxSize;
    }

    /** Decode the first audio track of a file to mono ~11 kHz 16-bit PCM (capped at {@link #MAX_ANALYZE_SEC}). */
    private static Decoded decode(Context c, File src) throws Exception {
        MediaExtractor ex = new MediaExtractor();
        ex.setDataSource(src.getAbsolutePath());
        int track = -1;
        MediaFormat fmt = null;
        try {
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    track = i;
                    fmt = f;
                    break;
                }
            }
            if (track < 0) {
                throw new IOException("文件里没有可解码的音轨");
            }
            ex.selectTrack(track);
            String mime = fmt.getString(MediaFormat.KEY_MIME);
            int srcSr = fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE) ? fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
            int ch = fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT) ? fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;
            if (srcSr <= 0) {
                srcSr = 44100;
            }
            if (ch <= 0) {
                ch = 1;
            }
            DecodeState st = new DecodeState();
            st.floatPcm = pcmIsFloat(fmt);
            configureState(st, srcSr, ch);
            st.out = new short[Math.max(4096, st.sr * 4)];
            st.maxSize = MAX_ANALYZE_SEC * st.sr;

            MediaCodec codec = MediaCodec.createDecoderByType(mime);
            codec.configure(fmt, null, null, 0);
            codec.start();
            try {
                ByteBuffer[] inputs = codec.getInputBuffers();
                ByteBuffer[] outputs = codec.getOutputBuffers();
                MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                boolean inputDone = false;
                boolean outputDone = false;
                long safety = 0;
                while (!outputDone && st.size < st.maxSize) {
                    if (++safety > 20000000L) {
                        break;
                    }
                    if (!inputDone) {
                        int inIdx = codec.dequeueInputBuffer(10000);
                        if (inIdx >= 0) {
                            ByteBuffer ib = inputs[inIdx];
                            int sz = ex.readSampleData(ib, 0);
                            if (sz < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                inputDone = true;
                            } else {
                                codec.queueInputBuffer(inIdx, 0, sz, ex.getSampleTime(), 0);
                                ex.advance();
                            }
                        }
                    }
                    int outIdx = codec.dequeueOutputBuffer(info, 10000);
                    if (outIdx >= 0) {
                        if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true;
                        }
                        if (info.size > 0) {
                            decodeChunk(outputs[outIdx], info.offset, info.size, st);
                        }
                        codec.releaseOutputBuffer(outIdx, false);
                    } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        MediaFormat nf = codec.getOutputFormat();
                        int nsr = nf.containsKey(MediaFormat.KEY_SAMPLE_RATE) ? nf.getInteger(MediaFormat.KEY_SAMPLE_RATE) : st.sr;
                        int nch = nf.containsKey(MediaFormat.KEY_CHANNEL_COUNT) ? nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : st.channels;
                        boolean nfFloat = pcmIsFloat(nf);
                        if (nsr > 0 && nch > 0) {
                            if (nsr != st.sr || nch != st.channels || nfFloat != st.floatPcm) {
                                configureState(st, nsr, nch);
                                st.floatPcm = nfFloat;
                                st.maxSize = MAX_ANALYZE_SEC * st.sr;
                                if (st.out.length < st.maxSize) {
                                    st.out = Arrays.copyOf(st.out, Math.min(st.maxSize, Math.max(st.out.length * 2, st.size + 1024)));
                                }
                            }
                        }
                    } else if (outIdx == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) {
                        outputs = codec.getOutputBuffers();
                    }
                }
            } finally {
                try {
                    codec.stop();
                } catch (Throwable ignored) {
                }
                try {
                    codec.release();
                } catch (Throwable ignored) {
                }
            }
            Decoded d = new Decoded();
            d.sr = st.sr;
            d.samples = Arrays.copyOf(st.out, st.size);
            return d;
        } finally {
            try {
                ex.release();
            } catch (Throwable ignored) {
            }
        }
    }

    private static boolean pcmIsFloat(MediaFormat f) {
        try {
            if (f != null && f.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                return f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void configureState(DecodeState st, int srcSr, int ch) {
        st.sr = srcSr;
        st.channels = ch;
        int step = Math.max(1, Math.round(srcSr / (float) TARGET_SR));
        st.step = step;
        st.sr = Math.max(1000, srcSr / step);
        st.acc = 0;
        st.accCount = 0;
    }

    private static void decodeChunk(ByteBuffer buf, int offset, int size, DecodeState st) {
        try {
            ByteBuffer bb = buf.duplicate();
            bb.order(ByteOrder.LITTLE_ENDIAN);
            bb.position(offset);
            bb.limit(offset + size);
            int ch = Math.max(1, st.channels);
            int bytesPer = st.floatPcm ? 4 : 2;
            int frames = (size) / (bytesPer * ch);
            for (int i = 0; i < frames; i++) {
                float mono = 0;
                for (int c2 = 0; c2 < ch; c2++) {
                    float v;
                    if (st.floatPcm) {
                        v = bb.getFloat();
                    } else {
                        v = bb.getShort() / 32768f;
                    }
                    mono += v;
                }
                mono /= ch;
                st.acc += mono;
                st.accCount++;
                if (st.accCount >= st.step) {
                    float v = st.acc / st.accCount;
                    st.acc = 0;
                    st.accCount = 0;
                    if (st.size >= st.maxSize) {
                        return;
                    }
                    if (st.size >= st.out.length) {
                        int newLen = Math.min(st.maxSize, Math.max(st.out.length * 2, st.size + 1024));
                        if (newLen <= st.size) {
                            return;
                        }
                        st.out = Arrays.copyOf(st.out, newLen);
                    }
                    int s = Math.round(v * 32767f);
                    if (s > 32767) {
                        s = 32767;
                    } else if (s < -32768) {
                        s = -32768;
                    }
                    st.out[st.size++] = (short) s;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // ================================================================ misc

    private static String msg(Throwable t) {
        String m = t == null ? "" : t.getMessage();
        if (m == null || m.trim().length() == 0) {
            m = t == null ? "未知错误" : t.getClass().getSimpleName();
        }
        return m;
    }

    private static <T> void deliverDone(Handler h, final Callback<T> cb, final T result) {
        if (cb == null) {
            return;
        }
        h.post(new Runnable() {
            @Override
            public void run() {
                cb.onDone(result);
            }
        });
    }

    private static <T> void deliverError(Handler h, final Callback<T> cb, final String message) {
        if (cb == null) {
            return;
        }
        h.post(new Runnable() {
            @Override
            public void run() {
                cb.onError(message);
            }
        });
    }
}
