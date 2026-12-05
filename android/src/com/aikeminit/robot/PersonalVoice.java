package com.aikeminit.robot;

import java.util.Arrays;

/** Speaker-specific matching for manually enrolled short phrases. */
final class PersonalVoice {
    static final int COEFFICIENTS = 12;
    static final int MAX_FRAMES = 280;
    static final int RATE = 16000;
    private static final int WINDOW = 400;
    private static final int STEP = 160;
    private static final int FFT = 512;
    private static final int MEL_BANDS = 24;
    private static final double[] WINDOW_WEIGHTS = new double[WINDOW];
    private static final double[][] MEL_WEIGHTS = new double[MEL_BANDS][FFT / 2 + 1];
    private static final double[][] DCT = new double[COEFFICIENTS][MEL_BANDS];

    static {
        for (int i = 0; i < WINDOW; i++) WINDOW_WEIGHTS[i] = 0.54 - 0.46 * Math.cos(2 * Math.PI * i / (WINDOW - 1));
        double low = mel(120), high = mel(7300);
        for (int b = 0; b < MEL_BANDS; b++) {
            double left = low + (high - low) * b / (MEL_BANDS + 1);
            double peak = low + (high - low) * (b + 1) / (MEL_BANDS + 1);
            double right = low + (high - low) * (b + 2) / (MEL_BANDS + 1);
            for (int k = 0; k <= FFT / 2; k++) {
                double frequency = mel(k * RATE / (double) FFT);
                MEL_WEIGHTS[b][k] = Math.max(0, Math.min((frequency - left) / (peak - left), (right - frequency) / (right - peak)));
            }
            for (int c = 0; c < COEFFICIENTS; c++) {
                DCT[c][b] = Math.cos(Math.PI * (c + 1) * (b + 0.5) / MEL_BANDS) * Math.sqrt(2.0 / MEL_BANDS);
            }
        }
    }

    private PersonalVoice() { }

    static float[][] features(short[] samples) {
        int blocks = samples.length / STEP;
        double[] levels = new double[blocks];
        double peak = 0;
        for (int i = 0; i < blocks; i++) {
            levels[i] = rms(samples, i * STEP, STEP);
            peak = Math.max(peak, levels[i]);
        }
        if (peak < 35) return null;
        double[] sorted = levels.clone();
        Arrays.sort(sorted);
        double threshold = Math.max(24, Math.max(peak * 0.055, Math.min(sorted[blocks / 5] * 2.4, peak * 0.22)));
        int from = 0, to = blocks - 1;
        while (from < blocks && levels[from] < threshold) from++;
        while (to > from && levels[to] < threshold) to--;
        if (to - from < 18 || to - from >= MAX_FRAMES) return null;
        from = Math.max(from - 2, 0);
        to = Math.min(to + 2, (samples.length - WINDOW) / STEP);
        float[][] result = new float[to - from + 1][COEFFICIENTS];
        double[] real = new double[FFT], imaginary = new double[FFT];
        double[] power = new double[FFT / 2 + 1], logEnergy = new double[MEL_BANDS];
        for (int frame = from; frame <= to; frame++) {
            Arrays.fill(real, 0);
            Arrays.fill(imaginary, 0);
            for (int j = 0; j < WINDOW; j++) {
                int index = frame * STEP + j;
                real[j] = (samples[index] - 0.95 * (index == 0 ? 0 : samples[index - 1])) * WINDOW_WEIGHTS[j];
            }
            fft(real, imaginary);
            for (int k = 0; k < power.length; k++) power[k] = real[k] * real[k] + imaginary[k] * imaginary[k];
            double maxEnergy = 1;
            for (int b = 0; b < MEL_BANDS; b++) {
                double sum = 0;
                for (int k = 0; k < power.length; k++) sum += power[k] * MEL_WEIGHTS[b][k];
                logEnergy[b] = sum;
                maxEnergy = Math.max(maxEnergy, sum);
            }
            for (int b = 0; b < MEL_BANDS; b++) logEnergy[b] = Math.log(Math.max(logEnergy[b], maxEnergy * 0.0001));
            for (int c = 0; c < COEFFICIENTS; c++) {
                double value = 0;
                for (int b = 0; b < MEL_BANDS; b++) value += logEnergy[b] * DCT[c][b];
                result[frame - from][c] = (float) value;
            }
        }
        return result;
    }

    static double rms(short[] samples, int offset, int count) {
        if (count == 0) return 0;
        double energy = 0;
        long sum = 0;
        for (int i = offset; i < offset + count; i++) {
            int value = samples[i];
            sum += value;
            energy += (double) value * value;
        }
        double mean = (double) sum / count;
        return Math.sqrt(Math.max(0, energy / count - mean * mean));
    }

    static double distance(float[][] a, float[][] b) {
        return distance(a, b, false);
    }

    static double distance(float[][] a, float[][] b, boolean compensateChannel) {
        int x = a.length, y = b.length;
        if (Math.max(x, y) > 2.1 * Math.min(x, y)) return Double.POSITIVE_INFINITY;
        double[] offsets = new double[COEFFICIENTS];
        if (compensateChannel) {
            for (int coefficient = 0; coefficient < 5; coefficient++) {
                double meanA = 0, meanB = 0;
                for (float[] frame : a) meanA += frame[coefficient];
                for (float[] frame : b) meanB += frame[coefficient];
                offsets[coefficient] = Math.max(-4, Math.min(4, 0.82 * (meanA / x - meanB / y)));
            }
        }
        double[] prior = new double[y + 1], row = new double[y + 1];
        Arrays.fill(prior, Double.POSITIVE_INFINITY);
        prior[0] = 0;
        int window = Math.max(10, (int) (y * 0.23));
        for (int i = 1; i <= x; i++) {
            Arrays.fill(row, Double.POSITIVE_INFINITY);
            int expected = (i * y + x / 2) / x;
            for (int j = Math.max(1, expected - window); j <= Math.min(y, expected + window); j++) {
                double difference = 0;
                for (int c = 0; c < COEFFICIENTS; c++) {
                    double delta = a[i - 1][c] - b[j - 1][c] - offsets[c];
                    difference += delta * delta / (1 + c * 0.12);
                }
                double cost = Math.sqrt(difference / COEFFICIENTS);
                row[j] = Math.min(prior[j - 1] + 2 * cost, Math.min(prior[j], row[j - 1]) + cost + 0.28);
            }
            double[] swap = prior;
            prior = row;
            row = swap;
        }
        return prior[y] / (x + y);
    }

    static double matchScore(float[][] query, float[][] first, float[][] second) {
        return (distance(query, first) + distance(query, second)) / 2;
    }

    static double acceptance(double trainingDistance) {
        return Math.min(1.85, Math.max(0.95, trainingDistance * 1.32 + 0.22));
    }

    private static double mel(double frequency) { return 1127 * Math.log1p(frequency / 700); }

    private static void fft(double[] real, double[] imaginary) {
        for (int i = 1, j = 0; i < FFT; i++) {
            int step = FFT >> 1;
            while ((j & step) != 0) { j ^= step; step >>= 1; }
            j ^= step;
            if (i < j) {
                double swap = real[i];
                real[i] = real[j];
                real[j] = swap;
            }
        }
        for (int size = 2; size <= FFT; size <<= 1) {
            double stepReal = Math.cos(-2 * Math.PI / size);
            double stepImag = Math.sin(-2 * Math.PI / size);
            for (int offset = 0; offset < FFT; offset += size) {
                double r = 1, im = 0;
                for (int j = 0; j < size / 2; j++) {
                    int left = offset + j, right = left + size / 2;
                    double re = r * real[right] - im * imaginary[right];
                    double imag = r * imaginary[right] + im * real[right];
                    real[right] = real[left] - re;
                    imaginary[right] = imaginary[left] - imag;
                    real[left] += re;
                    imaginary[left] += imag;
                    double next = r * stepReal - im * stepImag;
                    im = r * stepImag + im * stepReal;
                    r = next;
                }
            }
        }
    }
}
