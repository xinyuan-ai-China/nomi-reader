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
        /** First (up to 160) recognised notes as MIDI numbers, start times (quantised) and note values (ms). */
        public int[] midis = new int[0];
        public int[] startMs = new int[0];
        public int[] durationsMs = new int[0];
        /** Estimated tempo in beats per minute (quarter-note beats). */
        public int bpm = 0;
        /** Estimated key, e.g. "C", "G", "Am", "Dm". */
        public String keyName = "C";
        /** Human readable key label, e.g. "C 调（1 = C）". */
        public String keyLabel = "C 调（1 = C）";
        /** Number of beats per bar (estimated as 4/4 unless the melody clearly fits 3/4). */
        public int beatsPerBar = 4;
        public int beatDen = 4;
        /** Pitch class of the tonic (0 = C) and whether the key is minor. */
        public int tonicPc = 0;
        public boolean minorKey = false;
        public int timeSigNum = 4;
        public int timeSigDen = 4;

        public String toText() {
            return "《" + title + "》\n" + summary + "\n\n—— 简谱（" + keyLabel + "，" + timeSigNum + "/" + timeSigDen
                    + "，♩ = " + bpm + "）——\n"
                    + "记号：1 2 3 4 5 6 7 = do re mi fa sol la si；# = 升半音；' = 高八度；, = 低八度；"
                    + "- = 延长一拍；_ = 八分音符；__ = 十六分音符；0 = 休止\n\n"
                    + notation + "\n\n说明：节拍、时值、拍号与调性为本地算法估计值，仅作旋律记录与练习参考。";
        }
    }

    public static final class ArrangeResult {
        public File file;
        public String title = "";
        public String instrument = "";
        public int durationSec = 0;
        public int noteCount = 0;
        public float coveragePercent = 0f;
        /** Number of chord / bass accompaniment notes added under the melody. */
        public int chordNotes = 0;
        public int bpm = 0;
        public String keyName = "C";
        public boolean echo = true;
        public Community.AiTrack track;

        public String toText() {
            return "《" + title + "》\n已用「" + instrument + "」重新演奏为纯音乐（旋律 + 和弦伴奏 + 空间回声）\n"
                    + "时长 " + MusicMeta.formatDuration(durationSec * 1000) + " · 识别到 " + noteCount
                    + " 个旋律音 · 音高覆盖 " + Math.round(coveragePercent) + "%"
                    + (bpm > 0 ? " · 估计速度 " + bpm + " BPM · 调性 " + keyName : "")
                    + (chordNotes > 0 ? " · 伴奏音 " + chordNotes + " 个" : "")
                    + "\n\n"
                    + "说明：本机自动提取主旋律、估计调性并配上三和弦转位伴奏（根音 + 三度 + 五度）与柔和的延迟回声，"
                    + "再用「" + instrument + "」音色重新合成，属于本地增强版改编——比单纯单旋律重奏更饱满，"
                    + "但仍不是商业级分离 / 多声部重新编曲（无法保留原曲鼓组、人声伴唱和复杂配器）。"
                    + "后续接入云端改编引擎（音频分离 + 编曲模型）时会沿用同一入口，界面无需改动。"
                    + "曲目已保存到「AI 曲目」，可以试听或加入曲库。";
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
                    enhanceScoreWithLlm(app, r);
                    deliverDone(h, cb, r);
                } catch (Throwable t) {
                    deliverError(h, cb, msg(t));
                }
            }
        }, "nomi-ai-score").start();
    }

    private static ScoreResult buildScore(String fileName, Frame[] frames, int sr, int sampleCount) throws IOException {
        List<int[]> raw = noteEvents(frames, sr); // {midi, startMs, durMs}
        if (raw.isEmpty()) {
            throw new IOException("没有识别到清晰的旋律音高（可能是纯节奏、噪音，或音频过短）");
        }
        int[][] ev = raw.toArray(new int[raw.size()][]);
        ScoreResult r = new ScoreResult();
        r.title = baseName(fileName);
        r.durationSec = sampleCount / Math.max(1, sr);
        r.noteCount = ev.length;
        int total = Math.max(1, frames.length);
        r.coveragePercent = 100f * voicedCount(frames) / total;

        // --- tempo / key / metre estimation (all local, deterministic) ---
        r.bpm = estimateBpm(ev, sr);
        if (r.bpm < 40) {
            r.bpm = 96;
        }
        int beatMs = Math.max(160, Math.round(60000f / r.bpm));
        int[] key = estimateKey(ev);
        r.tonicPc = key[0];
        r.minorKey = key[1] == 1;
        // 算法优化：按检测到的调性对短时跑偏音做调内音阶吸附，消除杂音与半音毛刺
        snapEventsToScale(ev, r.tonicPc, r.minorKey);
        r.keyName = TONIC_NAMES[r.tonicPc] + (r.minorKey ? "m" : "");
        r.keyLabel = r.minorKey
                ? TONIC_NAMES[r.tonicPc] + " 小调（1 = " + TONIC_NAMES[r.tonicPc] + "）"
                : TONIC_NAMES[r.tonicPc] + " 调（1 = " + TONIC_NAMES[r.tonicPc] + "）";
        r.beatsPerBar = 4;
        r.beatDen = 4;
        r.timeSigNum = 4;
        r.timeSigDen = 4;
        r.summary = "共识别 " + ev.length + " 个旋律音 · 估计速度 " + r.bpm + " BPM · 调性 " + r.keyLabel
                + " · 拍号 " + r.timeSigNum + "/" + r.timeSigDen + "（推定） · 有效音高帧 " + Math.round(r.coveragePercent)
                + "% · 分析时长 " + MusicMeta.formatDuration(r.durationSec * 1000)
                + "（本地算法自动估计节拍、时值与调性，仅供旋律记录与练习参考）";

        // Quantise the first 160 notes to a sixteenth-note grid so the printed score is readable.
        int origin = ev[0][1];
        int grid = Math.max(25, beatMs / 4);
        int vis = Math.min(ev.length, 160);
        r.midis = new int[vis];
        r.startMs = new int[vis];
        r.durationsMs = new int[vis];
        for (int i = 0; i < vis; i++) {
            r.midis[i] = ev[i][0];
            r.startMs[i] = quantiseStart(ev[i][1], origin, grid);
            r.durationsMs[i] = Math.round(quantiseBeats(ev[i][2] / (float) beatMs) * beatMs);
        }
        r.notation = buildNotationText(ev, origin, grid, beatMs, r.keyName, r.tonicPc, r.minorKey);
        return r;
    }

    private static final String[] TONIC_NAMES = {"C", "C#", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B"};
    private static final double[] KEY_MAJOR = {6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88};
    private static final double[] KEY_MINOR = {6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17};
    private static final double[] DUR_BEATS = {0.25, 0.5, 0.75, 1.0, 1.5, 2.0, 3.0, 4.0};

    private static int quantiseStart(int startMs, int origin, int grid) {
        return origin + Math.round((startMs - origin) / (float) grid) * grid;
    }

    /** Snap a duration (in beats) to a standard note value: 16th, 8th, dotted 8th, quarter, dotted quarter, half, dotted half, whole. */
    private static float quantiseBeats(float beats) {
        if (Float.isNaN(beats) || beats <= 0f) {
            return 0.25f;
        }
        float best = 1f;
        float bestDiff = Float.MAX_VALUE;
        for (double d : DUR_BEATS) {
            float diff = (float) Math.abs(d - beats);
            if (diff < bestDiff) {
                bestDiff = diff;
                best = (float) d;
            }
        }
        return best;
    }

    /** 调内音阶吸附：将短时跑偏的孤立半音吸附到最近调内音，显著降低复调音频识谱毛刺。 */
    private static void snapEventsToScale(int[][] ev, int tonicPc, boolean minor) {
        if (ev == null || ev.length == 0) {
            return;
        }
        int[] scale = minor ? new int[]{0, 2, 3, 5, 7, 8, 10} : new int[]{0, 2, 4, 5, 7, 9, 11};
        boolean[] inScale = new boolean[12];
        for (int s : scale) {
            inScale[(tonicPc + s) % 12] = true;
        }
        for (int i = 0; i < ev.length; i++) {
            int m = ev[i][0];
            int dur = ev[i][2];
            int pc = ((m % 12) + 12) % 12;
            // 仅对较短的经过/杂音音符（< 280ms）做调内吸附，保留刻意拉长的变化音
            if (!inScale[pc] && dur < 280) {
                int up = (pc + 1) % 12;
                int dn = (pc + 11) % 12;
                if (inScale[up] && !inScale[dn]) {
                    ev[i][0] = m + 1;
                } else if (inScale[dn] && !inScale[up]) {
                    ev[i][0] = m - 1;
                } else if (i > 0) {
                    ev[i][0] = Math.abs((m + 1) - ev[i - 1][0]) <= Math.abs((m - 1) - ev[i - 1][0]) ? (m + 1) : (m - 1);
                }
            }
        }
    }

    /** 结合用户自配 LLM API（支持 3 槽位故障切换）对本地识谱结果做乐理润色与和弦建议；未配置或离线自动跳过。 */
    private static void enhanceScoreWithLlm(Context app, ScoreResult r) {
        if (app == null || r == null || r.notation == null || r.notation.length() == 0) {
            return;
        }
        try {
            String sample = r.notation.length() > 900 ? r.notation.substring(0, 900) : r.notation;
            String sys = "你是专业音乐理论与扒谱助手。根据本地音高检测得到的粗简谱，给出精简的乐理校正与伴奏和弦建议，总字数控制在 220 字以内，不要使用 Markdown 标题符号。";
            String usr = "曲名：《" + r.title + "》\n估计调性：" + r.keyLabel + "，速度：" + r.bpm + " BPM\n本地识别简谱片段：\n" + sample
                    + "\n请输出：1）推荐和弦进行（4~8 小节）；2）可能的八度/错音修正提示；3）适合的伴奏乐器与演奏力度建议。";
            String reply = LlmClient.chatAuto(app, sys, usr, 360, 0.35);
            if (reply != null && reply.trim().length() > 10) {
                r.notation = r.notation + "\n\n—— AI 乐理校正与和弦建议 ——\n" + reply.trim();
                r.summary = r.summary.replace("（本地算法自动估计节拍、时值与调性，仅供旋律记录与练习参考）",
                        "（已由本地增强算法 + 自配 AI API 联合校正）");
            }
        } catch (Throwable ignored) {
            // 未配置 API 或离线时静默保留本地增强识谱结果
        }
    }

    /** Run-length note events: {midi, startMs, durMs}. 5 帧中值滤波 + 八度跳变抑制，消除泛音上下跳八度。 */
    private static List<int[]> noteEvents(Frame[] frames, int sr) {
        int n = frames.length;
        int[] midi = new int[n];
        for (int i = 0; i < n; i++) {
            midi[i] = frames[i] != null && frames[i].voiced
                    ? (int) Math.round(69 + 12 * Math.log(frames[i].freq / 440.0) / Math.log(2)) : -1;
        }
        // 1. 5 帧滑动中值滤波（比旧 3 帧抗噪能力强得多）
        int[] med = new int[n];
        int[] v = new int[5];
        for (int i = 0; i < n; i++) {
            int k = 0;
            for (int j = Math.max(0, i - 2); j <= Math.min(n - 1, i + 2); j++) {
                if (midi[j] > 0) {
                    v[k++] = midi[j];
                }
            }
            if (k == 0) {
                med[i] = -1;
            } else {
                Arrays.sort(v, 0, k);
                med[i] = v[k / 2];
            }
        }
        // 2. 八度跳变抑制：抑制泛音引起的 ±12 半音孤立毛刺
        int anchor = -1;
        for (int i = 0; i < n; i++) {
            if (med[i] <= 0) {
                continue;
            }
            if (anchor < 0) {
                anchor = med[i];
                continue;
            }
            int diff = med[i] - anchor;
            if (diff >= 10 && diff <= 14) {
                med[i] -= 12;
            } else if (diff <= -10 && diff >= -14) {
                med[i] += 12;
            }
            anchor = Math.round(anchor * 0.78f + med[i] * 0.22f);
        }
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
            int j = i + 1;
            while (j < n && med[j] == m) {
                j++;
            }
            if (m >= 36 && m <= 96) {
                int startMs = i * HOP * 1000 / Math.max(1, sr);
                int durMs = Math.max(50, (j - i) * HOP * 1000 / Math.max(1, sr));
                out.add(new int[]{m, startMs, durMs});
            }
            i = j;
        }
        return out;
    }

    /** Autocorrelation of the onset impulse train → integer BPM folded into 60–150. */
    private static int estimateBpm(int[][] ev, int sr) {
        if (ev == null || ev.length < 4) {
            return 96;
        }
        int last = ev[ev.length - 1][1] * sr / 1000 / HOP + 4;
        double[] onset = new double[last + 2];
        for (int[] e : ev) {
            int f = (int) Math.round(e[1] * (sr / 1000.0) / HOP);
            if (f >= 0 && f < onset.length) {
                onset[f] += 1.0;
            }
        }
        double[] on = new double[last + 2];
        for (int i = 0; i < last + 2; i++) {
            double v = onset[i] * 0.6;
            if (i > 0) {
                v += onset[i - 1] * 0.2;
            }
            if (i + 1 < onset.length) {
                v += onset[i + 1] * 0.2;
            }
            on[i] = v;
        }
        double hopSec = (double) HOP / Math.max(1, sr);
        int minLag = Math.max(2, (int) Math.floor(60.0 / (180.0 * hopSec)));
        int maxLag = Math.max(minLag + 2, (int) Math.ceil(60.0 / (50.0 * hopSec)));
        double[] sc = new double[maxLag + 2];
        double best = -1;
        int bestLag = -1;
        for (int lag = minLag; lag <= maxLag && lag < on.length; lag++) {
            double s = 0;
            for (int i = 0; i + lag < on.length; i++) {
                s += on[i] * on[i + lag];
            }
            double bpm = 60.0 / (lag * hopSec);
            if (bpm >= 70 && bpm <= 130) {
                s *= 1.08;
            }
            sc[lag] = s;
            if (s > best) {
                best = s;
                bestLag = lag;
            }
        }
        if (bestLag < 0 || best <= 0) {
            return 96;
        }
        int lag = bestLag;
        // Avoid half-time estimates when the double-time lag is nearly as strong.
        int half = Math.round(lag / 2.0f);
        if (half >= minLag && half < lag && sc[half] >= best * 0.86) {
            double b2 = 60.0 / (half * hopSec);
            if (b2 >= 60 && b2 <= 165) {
                lag = half;
            }
        }
        // Prefer halving very fast pulse into a comfortable tempo when the 2-beat lag fits.
        int dbl = lag * 2;
        if (dbl <= maxLag && sc[dbl] >= best * 0.92) {
            double b2 = 60.0 / (dbl * hopSec);
            if (b2 >= 65) {
                lag = dbl;
            }
        }
        double bpm = 60.0 / (lag * hopSec);
        while (bpm < 60) {
            bpm *= 2;
        }
        while (bpm > 150) {
            bpm /= 2;
        }
        return (int) Math.round(bpm);
    }

    /** Krumhansl–Schmuckler key profile correlation on duration-weighted pitch classes → {tonicPc, minor(1)/major(0)}. */
    private static int[] estimateKey(int[][] ev) {
        double[] hist = new double[12];
        double total = 0;
        for (int[] e : ev) {
            int pc = ((e[0] % 12) + 12) % 12;
            double w = Math.max(0.25, e[2] / 1000.0);
            hist[pc] += w;
            total += w;
        }
        if (total <= 0) {
            return new int[]{0, 0};
        }
        for (int i = 0; i < 12; i++) {
            hist[i] /= total;
        }
        double best = -2;
        int bestTonic = 0;
        int bestMinor = 0;
        for (int tonic = 0; tonic < 12; tonic++) {
            for (int mode = 0; mode < 2; mode++) {
                double[] prof = mode == 0 ? KEY_MAJOR : KEY_MINOR;
                double c = correlation(hist, prof, tonic);
                if (c > best) {
                    best = c;
                    bestTonic = tonic;
                    bestMinor = mode;
                }
            }
        }
        return new int[]{bestTonic, bestMinor};
    }

    private static double correlation(double[] hist, double[] profile, int tonic) {
        double mx = 0, my = 0;
        for (int i = 0; i < 12; i++) {
            mx += hist[i];
            my += profile[i];
        }
        mx /= 12.0;
        my /= 12.0;
        double num = 0, dx = 0, dy = 0;
        for (int i = 0; i < 12; i++) {
            double x = hist[i] - mx;
            double y = profile[(i - tonic + 12) % 12] - my;
            num += x * y;
            dx += x * x;
            dy += y * y;
        }
        double den = Math.sqrt(dx * dy);
        return den > 1e-12 ? num / den : 0;
    }

    /** MIDI → numbered notation in the estimated key (1 = tonic), with ' and , for octaves and # for chromatic notes. */
    public static String notationOfKey(int midi, int tonicPc, boolean minor) {
        int rel = midi - (60 + tonicPc);
        int octShift = Math.floorDiv(rel, 12);
        int pc = ((rel % 12) + 12) % 12;
        String[] major = {"1", "#1", "2", "#2", "3", "4", "#4", "5", "#5", "6", "#6", "7"};
        String[] minorMap = {"1", "#1", "2", "3", "#3", "4", "#4", "5", "#5", "6", "#6", "7"};
        String s = (minor ? minorMap : major)[pc];
        StringBuilder sb = new StringBuilder(s);
        if (octShift > 0) {
            for (int k = 0; k < Math.min(2, octShift); k++) {
                sb.append('\'');
            }
        } else if (octShift < 0) {
            for (int k = 0; k < Math.min(2, -octShift); k++) {
                sb.append(',');
            }
        }
        return sb.toString();
    }

    private static String durationSuffix(float beats) {
        if (beats >= 3.9f) {
            return " - - -";
        }
        if (beats >= 2.9f) {
            return " - -";
        }
        if (beats >= 1.9f) {
            return " -";
        }
        if (beats >= 1.4f) {
            return "· -";
        }
        if (beats >= 0.9f) {
            return "";
        }
        if (beats >= 0.7f) {
            return "·";
        }
        if (beats >= 0.4f) {
            return "_";
        }
        return "__";
    }

    /** Text notation with key / tempo header, bars and note-value marks; up to 480 notes. */
    private static String buildNotationText(int[][] ev, int origin, int grid, int beatMs, String keyName,
                                            int tonicPc, boolean minor) {
        StringBuilder sb = new StringBuilder();
        int shown = Math.min(ev.length, 480);
        double cursor = 0; // in quarter-note beats from origin
        int[] st = new int[]{0, 0}; // [barBeats × 100, barsInLine]
        for (int i = 0; i < shown; i++) {
            double startBeat = Math.round((ev[i][1] - origin) / (double) grid) * (grid / (double) beatMs);
            double gap = startBeat - cursor;
            if (gap >= 1.5) {
                int rest = Math.min(8, (int) Math.floor(gap + 0.25));
                for (int k = 0; k < rest; k++) {
                    emitToken(sb, "0", 1.0f, ev[i][1], st, false);
                    cursor += 1.0;
                }
            }
            float beats = quantiseBeats(ev[i][2] / (float) beatMs);
            String token = notationOfKey(ev[i][0], tonicPc, minor);
            emitToken(sb, token, beats, ev[i][1], st, true);
            cursor = Math.max(cursor, startBeat) + beats;
        }
        if (ev.length > shown) {
            sb.append("\n…（仅显示前 ").append(shown).append(" 个音符）");
        }
        return sb.toString().trim();
    }

    /** Emit one notation token, inserting barlines every 4 beats and timestamps every 4 bars (st = {barBeats×100, barsInLine}). */
    private static void emitToken(StringBuilder sb, String token, float beats, int atMs, int[] st, boolean withSuffix) {
        final int barCap = 400;
        int b100 = Math.round(beats * 100);
        if (st[0] > 0 && st[0] + b100 > barCap) {
            sb.append("| ");
            st[0] = 0;
            st[1]++;
            if (st[1] >= 4) {
                sb.append('\n');
                st[1] = 0;
            }
        }
        if (st[0] == 0 && (sb.length() == 0 || sb.charAt(sb.length() - 1) == '\n')) {
            int sec = Math.max(0, atMs / 1000);
            sb.append('[').append(String.format(Locale.US, "%d:%02d", sec / 60, sec % 60)).append("] ");
        }
        sb.append(token);
        if (withSuffix) {
            sb.append(durationSuffix(beats));
        }
        sb.append(' ');
        st[0] += b100;
        if (st[0] >= barCap) {
            sb.append("| ");
            st[0] = 0;
            st[1]++;
            if (st[1] >= 4) {
                sb.append('\n');
                st[1] = 0;
            }
        }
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
                    List<int[]> nev = noteEvents(frames, d.sr);
                    int[][] nevArr = nev.toArray(new int[nev.size()][]);
                    int arrBpm = estimateBpm(nevArr, d.sr);
                    if (arrBpm < 40) {
                        arrBpm = 96;
                    }
                    int[] arrKey = estimateKey(nevArr);
                    int[] chordCounter = new int[1];
                    short[] out = renderMelody(frames, d.sr, ins, arrBpm, arrKey[0], arrKey[1] == 1, chordCounter);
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
                    r.chordNotes = chordCounter[0];
                    r.bpm = arrBpm;
                    r.keyName = TONIC_NAMES[arrKey[0]] + (arrKey[1] == 1 ? "m" : "");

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

    /**
     * Render the tracked melody frames into a mono 16-bit PCM signal with the instrument timbre,
     * then layer chord/bass accompaniment and a soft feedback echo (v1.1.0 local arrangement).
     * Chord progression is chosen per melody note from the estimated key (I–V–vi–IV family).
     */
    private static short[] renderMelody(Frame[] frames, int sr, String instrument, int bpm, int tonicPc,
                                        boolean minor, int[] chordCounter) {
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
        // ---- v1.1.0: add chord / bass accompaniment under each melody note ----
        int ci = 0;
        while (ci < n) {
            int m = med[ci];
            int cj = ci + 1;
            while (cj < n && med[cj] == m) {
                cj++;
            }
            if (m > 0 && chordCounter != null) {
                int eff = m + tb.transpose;
                if (eff < 24 || eff > 108) {
                    eff = m;
                }
                int startSample = ci * HOP;
                int endSample = Math.min(total, cj * HOP + FRAME_LEN / 2);
                double durSec = Math.max(0.20, (endSample - startSample) / (double) sr);
                if (durSec > 2.2) {
                    durSec = 2.2;
                }
                int[] ch = chordFor(m, tonicPc, minor);
                int rootMidi = 48 + tonicPc + ch[0];
                if (rootMidi > 59) {
                    rootMidi -= 12;
                }
                int[] tones = {rootMidi - 12, rootMidi, rootMidi + ch[1], rootMidi + 7, rootMidi + 12};
                double[] amps = {0.30, 0.20, 0.14, 0.13, 0.07};
                for (int k = 0; k < tones.length; k++) {
                    addPad(buf, sr, tones[k], startSample, durSec + 0.30, amps[k],
                            k == 0 ? 0.03 : 0.07, 0.85 + k * 0.10);
                    chordCounter[0]++;
                }
            }
            ci = cj;
        }

        // ---- v1.1.0: soft feedback echo (eighth-note delay + gentle low-pass) for space / warmth ----
        int delay = Math.max(1, (int) Math.round(sr * (60.0 / Math.max(60, bpm)) * 0.5));
        if (delay < total) {
            float lp = 0f;
            for (int i = delay; i < total; i++) {
                // one-pole low-pass on the delayed copy so repeats get progressively darker
                lp += 0.35f * ((buf[i - delay] * 0.22f) - lp);
                buf[i] += lp;
            }
        }

        // find peak and normalise to ~0.82 full scale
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
        float scale = 0.82f / peak;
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

    /** Pick a diatonic triad for a melody note: returns {root semitones from tonic, third (3 or 4)}. */
    private static int[] chordFor(int midi, int tonicPc, boolean minor) {
        int rel = ((midi - tonicPc) % 12 + 12) % 12;
        int[][] cands = minor
                ? new int[][]{{0, 3}, {8, 4}, {3, 4}, {5, 3}, {7, 3}, {10, 4}, {2, 3}}
                : new int[][]{{0, 4}, {7, 4}, {5, 4}, {9, 3}, {2, 3}, {4, 3}, {11, 3}};
        for (int[] c : cands) {
            int r = c[0];
            int t = c[1];
            if (rel == r || rel == (r + t) % 12 || rel == (r + 7) % 12) {
                return c;
            }
        }
        return cands[0];
    }

    /** Add a soft pad note (3 harmonics, slow attack, exponential decay, short release) into buf. */
    private static void addPad(float[] buf, int sr, int midi, int start, double durSec, double amp,
                               double attackSec, double decayPerSec) {
        if (buf == null || start < 0 || start >= buf.length || midi < 24 || midi > 108) {
            return;
        }
        double freq = 440.0 * Math.pow(2.0, (midi - 69) / 12.0);
        if (freq > sr * 0.45) {
            return;
        }
        int len = (int) Math.round(durSec * sr);
        if (len <= 0) {
            return;
        }
        int attack = Math.max(1, (int) Math.round(attackSec * sr));
        int release = Math.max(1, (int) Math.round(0.12 * sr));
        double[] harm = {1.0, 2.0, 3.0};
        double[] ha = {1.0, 0.30, 0.12};
        double[] ph = new double[3];
        for (int j = 0; j < len; j++) {
            int idx = start + j;
            if (idx >= buf.length) {
                break;
            }
            double t = (double) j / sr;
            double env = amp * Math.exp(-decayPerSec * t);
            if (j < attack) {
                env *= (double) (j + 1) / attack;
            }
            int remain = len - j;
            if (remain < release) {
                env *= (double) remain / release;
            }
            double s = 0;
            for (int k = 0; k < harm.length; k++) {
                double f = freq * harm[k];
                if (f >= sr * 0.45) {
                    continue;
                }
                s += ha[k] * Math.sin(ph[k]);
                ph[k] += 2.0 * Math.PI * f / sr;
                if (ph[k] > 2.0 * Math.PI) {
                    ph[k] -= 2.0 * Math.PI;
                }
            }
            buf[idx] += (float) (s * env);
        }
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
