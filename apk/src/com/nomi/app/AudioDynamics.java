package com.nomi.app;

/**
 * v1.2 动态稳定音量（类似 YouTube 稳定音量 / 自动增益 + 压缩限幅）。
 * 对朗读 PCM 逐块做平滑 RMS 归一化：安静段落适度提升、响亮段落压低，并用软限幅避免削波；
 * 增益变化采用 attack / release 平滑，避免听起来忽大忽小或出现抽吸感。
 */
public final class AudioDynamics {

    /** Target speech RMS (~ -18 dBFS). */
    private static final float TARGET_RMS = 0.12f;
    private static final float MAX_BOOST = 2.2f;
    private static final float MAX_CUT = 0.45f;
    private static final float LIMIT = 0.94f;
    private float gain = 1.0f;

    /**
     * Process one PCM chunk (mono, [-1,1]). Returns the same array (modified in place) for zero-copy;
     * callers must not share the source buffer across concurrent speakers.
     */
    public float[] process(float[] samples, int sampleRate) {
        if (samples == null || samples.length == 0) {
            return samples;
        }
        // measure RMS over the chunk (ignoring silence)
        double sum = 0;
        for (int i = 0; i < samples.length; i++) {
            float s = samples[i];
            sum += (double) s * s;
        }
        float rms = (float) Math.sqrt(sum / samples.length);
        float desired = gain;
        if (rms > 0.004f) {
            desired = TARGET_RMS / rms;
            if (desired > MAX_BOOST) {
                desired = MAX_BOOST;
            } else if (desired < MAX_CUT) {
                desired = MAX_CUT;
            }
        }
        // Smooth per-sample gain (fast attack when too loud, slow release when quiet).
        double alphaUp = 1.0 - Math.exp(-1.0 / Math.max(1.0, sampleRate * 0.012));
        double alphaDown = 1.0 - Math.exp(-1.0 / Math.max(1.0, sampleRate * 0.180));
        for (int i = 0; i < samples.length; i++) {
            float target = desired;
            double a = target < gain ? alphaUp : alphaDown;
            gain = (float) (gain + (target - gain) * a);
            float s = samples[i] * gain;
            // soft limiter: linear below 0.72, tanh-like knee above, hard ceiling at LIMIT
            if (s > 0.72f) {
                s = 0.72f + (LIMIT - 0.72f) * (float) Math.tanh((s - 0.72f) / (LIMIT - 0.72f));
            } else if (s < -0.72f) {
                s = -0.72f - (LIMIT - 0.72f) * (float) Math.tanh((-s - 0.72f) / (LIMIT - 0.72f));
            }
            if (s > LIMIT) {
                s = LIMIT;
            } else if (s < -LIMIT) {
                s = -LIMIT;
            }
            samples[i] = s;
        }
        return samples;
    }

    /** Simple block peak normalizer for short samples (used by tests / diagnostics). */
    public static float peak(float[] samples) {
        if (samples == null) {
            return 0f;
        }
        float p = 0f;
        for (float s : samples) {
            float a = Math.abs(s);
            if (a > p) {
                p = a;
            }
        }
        return p;
    }
}
