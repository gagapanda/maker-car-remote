package cn.makerbot.remote;

import java.util.Arrays;

// Monophonic melody extraction for a piezo buzzer. Pure Java so it can be
// exercised by the desktop checks: resample to 8 kHz, run normalized
// autocorrelation per 20 ms hop, debounce the pitch track and emit
// (MIDI note, 20 ms ticks) pairs. Each note gets a small gap at playback.
final class PitchAnalyzer {
    static final int TARGET_RATE = 8000;
    private static final int FRAME = 512;
    private static final int HOP = 160;  // 20 ms at 8 kHz, matches one firmware tick
    private static final int MIN_MIDI = 45;  // A2 110 Hz
    private static final int MAX_MIDI = 88;  // E6 1319 Hz
    private static final double MIN_FREQ = 440.0 * Math.pow(2, (MIN_MIDI - 69) / 12.0);
    private static final double MAX_FREQ = 440.0 * Math.pow(2, (MAX_MIDI - 69) / 12.0);
    private static final int DEBOUNCE_FRAMES = 3;
    private static final double MIN_CORRELATION = 0.55;

    private PitchAnalyzer() {}

    static byte[] extract(short[] samples, int sampleRate, int maxNotes) {
        if (samples == null || samples.length == 0 || sampleRate <= 0 || maxNotes <= 0) return new byte[0];
        double[] mono = resample(samples, sampleRate);
        if (mono.length < FRAME) return new byte[0];
        int frameCount = (mono.length - FRAME) / HOP + 1;
        double[] rms = new double[frameCount];
        double maxRms = 0;
        for (int f = 0; f < frameCount; f++) {
            int start = f * HOP;
            double sum = 0;
            for (int i = 0; i < FRAME; i++) {
                double v = mono[start + i];
                sum += v * v;
            }
            rms[f] = Math.sqrt(sum / FRAME);
            if (rms[f] > maxRms) maxRms = rms[f];
        }
        if (maxRms < 1e-4) return new byte[0];
        double gate = Math.max(maxRms * 0.07, 0.003);
        int minLag = (int) Math.floor(TARGET_RATE / MAX_FREQ);
        if (minLag < 2) minLag = 2;
        int maxLag = (int) Math.ceil(TARGET_RATE / MIN_FREQ);
        if (maxLag >= FRAME - 32) maxLag = FRAME - 32;
        int window = FRAME - maxLag;
        double[] frame = new double[FRAME];
        double[] corr = new double[maxLag + 2];
        int[] detected = new int[frameCount];
        for (int f = 0; f < frameCount; f++) {
            if (rms[f] < gate) continue;
            int start = f * HOP;
            double mean = 0;
            for (int i = 0; i < FRAME; i++) {
                frame[i] = mono[start + i];
                mean += frame[i];
            }
            mean /= FRAME;
            for (int i = 0; i < FRAME; i++) frame[i] -= mean;
            detected[f] = detect(frame, window, minLag, maxLag, corr);
        }
        int[] stable = debounce(detected);

        // Collapse the frame track into runs, then drop leading/trailing rests.
        int[] runNote = new int[frameCount];
        int[] runFrames = new int[frameCount];
        int runCount = 0;
        for (int f = 0; f < frameCount; f++) {
            if (runCount > 0 && runNote[runCount - 1] == stable[f]) {
                runFrames[runCount - 1]++;
            } else {
                runNote[runCount] = stable[f];
                runFrames[runCount] = 1;
                runCount++;
            }
        }
        int begin = 0;
        while (begin < runCount && runNote[begin] == 0) begin++;
        int end = runCount;
        while (end > begin && runNote[end - 1] == 0) end--;

        byte[] result = new byte[maxNotes * 2];
        int outCount = 0;
        for (int run = begin; run < end && outCount < maxNotes; run++) {
            int ticksLeft = runFrames[run];
            while (ticksLeft > 0 && outCount < maxNotes) {
                int chunk = Math.min(255, ticksLeft);
                result[outCount * 2] = (byte) runNote[run];
                result[outCount * 2 + 1] = (byte) chunk;
                outCount++;
                ticksLeft -= chunk;
            }
        }
        return Arrays.copyOf(result, outCount * 2);
    }

    private static double[] resample(short[] samples, int sampleRate) {
        if (sampleRate == TARGET_RATE) {
            double[] out = new double[samples.length];
            for (int i = 0; i < samples.length; i++) out[i] = samples[i] / 32768.0;
            return out;
        }
        double step = sampleRate / (double) TARGET_RATE;
        int outLength = (int) (samples.length / step);
        double[] out = new double[outLength];
        if (step >= 1.0) {
            // Box average acts as a crude anti-alias filter before decimation.
            for (int i = 0; i < outLength; i++) {
                int from = (int) Math.floor(i * step);
                int to = Math.min(samples.length, (int) Math.floor((i + 1) * step));
                if (to <= from) to = Math.min(samples.length, from + 1);
                double sum = 0;
                for (int j = from; j < to; j++) sum += samples[j];
                out[i] = sum / (to - from) / 32768.0;
            }
        } else {
            for (int i = 0; i < outLength; i++) {
                double position = i * step;
                int index = (int) position;
                double fraction = position - index;
                double a = samples[index] / 32768.0;
                double b = samples[Math.min(samples.length - 1, index + 1)] / 32768.0;
                out[i] = a + (b - a) * fraction;
            }
        }
        return out;
    }

    private static int detect(double[] frame, int window, int minLag, int maxLag, double[] corr) {
        double best = -1;
        for (int tau = minLag; tau <= maxLag; tau++) {
            double dot = 0, e0 = 0, e1 = 0;
            for (int i = 0; i < window; i++) {
                double a = frame[i], b = frame[i + tau];
                dot += a * b;
                e0 += a * a;
                e1 += b * b;
            }
            double norm = Math.sqrt(e0 * e1);
            double value = norm > 1e-12 ? dot / norm : 0;
            corr[tau] = value;
            if (value > best) best = value;
        }
        if (best < MIN_CORRELATION) return 0;
        // Take the first strong peak, not the global one: this avoids latching
        // onto 2x or 3x the period (an octave too low).
        int chosen = -1;
        for (int tau = minLag; tau <= maxLag; tau++) {
            double value = corr[tau];
            boolean peak = (tau == minLag || value >= corr[tau - 1]) && (tau == maxLag || value > corr[tau + 1]);
            if (peak && value >= best * 0.9 && value >= MIN_CORRELATION) {
                chosen = tau;
                break;
            }
        }
        if (chosen < 0) return 0;
        double refined = chosen;
        if (chosen > minLag && chosen < maxLag) {
            double a = corr[chosen - 1], b = corr[chosen], c = corr[chosen + 1];
            double denominator = a - 2 * b + c;
            if (Math.abs(denominator) > 1e-9) {
                double shift = 0.5 * (a - c) / denominator;
                if (shift > -1 && shift < 1) refined = chosen + shift;
            }
        }
        double frequency = TARGET_RATE / refined;
        if (frequency < MIN_FREQ || frequency > MAX_FREQ) return 0;
        long midi = Math.round(69 + 12 * Math.log(frequency / 440.0) / Math.log(2));
        if (midi < MIN_MIDI) midi = MIN_MIDI;
        if (midi > MAX_MIDI) midi = MAX_MIDI;
        return (int) midi;
    }

    private static int[] debounce(int[] frames) {
        int[] out = new int[frames.length];
        int stable = 0;
        int candidate = -1;
        int count = 0;
        for (int i = 0; i < frames.length; i++) {
            int value = frames[i];
            if (value == stable) {
                candidate = -1;
                count = 0;
            } else if (value == candidate) {
                if (++count >= DEBOUNCE_FRAMES) {
                    stable = value;
                    candidate = -1;
                    count = 0;
                }
            } else {
                candidate = value;
                count = 1;
            }
            out[i] = stable;
        }
        return out;
    }
}
