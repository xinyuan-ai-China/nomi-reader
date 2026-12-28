package com.nomi.app;

/**
 * Pure-Java PCM pitch shifter used as a fallback when Android's AudioTrack playback-params
 * pitch shift is unavailable (some OEM audio stacks reject or ignore PlaybackParams).
 *
 * <p>Pitch is changed independently of duration with a WSOLA (Waveform Similarity Overlap-Add)
 * time-stretch followed by linear resampling. The same length as the input is returned, with
 * the waveform's pitch multiplied by {@code pitch}. Works for wide ratios (about 0.3x .. 3.0x).
 * This class has no Android dependencies so it can be unit-tested on a plain JVM.
 */
public final class PcmPitchShifter {

    private PcmPitchShifter() {
    }

    /**
     * Pitch-shift mono PCM samples by {@code pitch} (1.0 = unchanged) without changing duration.
     * Returns the input array itself when no shift is needed or the clip is too short.
     */
    public static float[] shift(float[] input, int sampleRate, float pitch) {
        if (input == null || input.length < 64 || sampleRate <= 0) {
            return input;
        }
        if (Math.abs(pitch - 1.0f) <= 0.02f) {
            return input;
        }
        final int n = input.length;
        int frame = Math.round(sampleRate * 0.032f); // 32 ms window (768 samples at 24 kHz)
        if (frame < 64) {
            frame = 64;
        }
        if ((frame & 1) == 1) {
            frame++;
        }
        if (n < frame * 2) {
            // Very short fragment: plain linear resampling (duration changes slightly, pitch is right).
            int outLen = Math.max(16, Math.round(n / pitch));
            float[] out = new float[outLen];
            double step = (double) (n - 1) / Math.max(1, outLen - 1);
            for (int i = 0; i < outLen; i++) {
                double pos = i * step;
                int i0 = (int) Math.floor(pos);
                if (i0 >= n - 1) {
                    out[i] = input[n - 1];
                } else {
                    float frac = (float) (pos - i0);
                    out[i] = input[i0] * (1f - frac) + input[i0 + 1] * frac;
                }
            }
            return out;
        }

        final double factor = Math.max(0.1, Math.min(10.0, pitch));
        final int hopOut = frame / 2;
        final int targetLen = Math.max(hopOut * 2, (int) Math.round(n * factor));
        final int delta = Math.max(16, Math.min(hopOut - 1, Math.round(sampleRate * 0.008f))); // +/- 8 ms search
        final int maxStart = n - frame;
        final int frames = (int) Math.ceil((double) targetLen / hopOut) + 1;

        // Periodic Hann window: two windows overlapping by 50% sum to exactly 1.0.
        float[] win = new float[frame];
        for (int i = 0; i < frame; i++) {
            win[i] = (float) (0.5 - 0.5 * Math.cos(2.0 * Math.PI * i / frame));
        }
        float[] stretched = new float[targetLen + frame + hopOut];
        int prevIn = 0;
        int outPos = 0;
        for (int k = 0; k < frames; k++) {
            int chosen;
            if (k == 0) {
                chosen = 0;
            } else {
                int nominal = (int) Math.round(k * (double) hopOut / factor);
                if (nominal < 0) {
                    nominal = 0;
                }
                if (nominal > maxStart) {
                    nominal = maxStart;
                }
                int tStart = prevIn + hopOut;
                if (tStart < 0) {
                    tStart = 0;
                }
                if (tStart > n - hopOut) {
                    tStart = Math.max(0, n - hopOut);
                }
                int lo = Math.max(0, nominal - delta);
                int hi = Math.min(maxStart, nominal + delta);
                double templateEnergy = 0.0;
                for (int i = 0; i < hopOut; i++) {
                    double s = input[tStart + i];
                    templateEnergy += s * s;
                }
                chosen = nominal;
                if (templateEnergy > 1e-9) {
                    double best = -Double.MAX_VALUE;
                    for (int q = lo; q <= hi; q++) {
                        double dot = 0.0;
                        double candEnergy = 0.0;
                        for (int i = 0; i < hopOut; i++) {
                            double s = input[q + i];
                            dot += s * input[tStart + i];
                            candEnergy += s * s;
                        }
                        if (candEnergy <= 1e-9) {
                            continue;
                        }
                        // Normalized correlation with the natural continuation of the previous frame.
                        double score = dot / Math.sqrt(candEnergy * templateEnergy);
                        if (score > best) {
                            best = score;
                            chosen = q;
                        }
                    }
                }
            }
            for (int i = 0; i < frame; i++) {
                int inIdx = chosen + i;
                int outIdx = outPos + i;
                if (inIdx >= 0 && inIdx < n && outIdx < stretched.length) {
                    stretched[outIdx] += input[inIdx] * win[i];
                }
            }
            prevIn = chosen;
            outPos += hopOut;
        }

        // Resample the time-stretched signal back to the original length. This restores the
        // original duration while keeping the pitch multiplication from the stretch/resample pair.
        float[] out = new float[n];
        if (n == 1) {
            out[0] = stretched[0];
            return out;
        }
        double srcStep = (double) (targetLen - 1) / (n - 1);
        for (int i = 0; i < n; i++) {
            double pos = i * srcStep;
            int i0 = (int) Math.floor(pos);
            if (i0 < 0) {
                i0 = 0;
            }
            if (i0 >= targetLen - 1) {
                out[i] = stretched[Math.min(targetLen - 1, stretched.length - 1)];
            } else {
                float frac = (float) (pos - i0);
                out[i] = stretched[i0] * (1f - frac) + stretched[i0 + 1] * frac;
            }
        }
        return out;
    }
}
