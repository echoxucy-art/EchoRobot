package com.aikeminit.robot;

import java.util.Arrays;

/** Matches the enrolled double name while allowing a natural pause and distance changes. */
final class WakeMatcher {
    private final float[][][] references;
    private final int lowerFrames;
    private final int upperFrames;
    private final double threshold;

    WakeMatcher(float[][][] references) {
        this.references = references;
        int shortest = Integer.MAX_VALUE, longest = 0;
        double closest = Double.POSITIVE_INFINITY;
        for (int i = 0; i < references.length; i++) {
            shortest = Math.min(shortest, references[i].length);
            longest = Math.max(longest, references[i].length);
            for (int j = 0; j < i; j++) {
                closest = Math.min(closest, PersonalVoice.distance(references[i], references[j], true));
            }
        }
        lowerFrames = (int) (shortest * 0.66);
        upperFrames = (int) (longest * 1.75);
        threshold = Math.min(1.48, Math.max(1.03, closest * 1.32 + 0.31));
    }

    boolean matches(short[] samples) {
        short[] compacted = compact(samples);
        if (score(PersonalVoice.features(compacted)) <= threshold) return true;
        return compacted != samples && score(PersonalVoice.features(samples)) <= threshold;
    }

    double score(float[][] candidate) {
        if (candidate == null || candidate.length < lowerFrames || candidate.length > upperFrames) {
            return Double.POSITIVE_INFINITY;
        }
        double best = Double.POSITIVE_INFINITY, next = Double.POSITIVE_INFINITY;
        for (float[][] reference : references) {
            double cost = PersonalVoice.distance(candidate, reference, true);
            if (cost < best) {
                next = best;
                best = cost;
            } else next = Math.min(next, cost);
        }
        return (best * 0.63 + next * 0.37);
    }

    static short[] compact(short[] samples) {
        final int frame = PersonalVoice.RATE / 100;
        int frames = samples.length / frame;
        double[] levels = new double[frames];
        double peak = 0;
        for (int i = 0; i < frames; i++) {
            levels[i] = PersonalVoice.rms(samples, i * frame, frame);
            peak = Math.max(peak, levels[i]);
        }
        double quiet = Math.max(23, peak * 0.07);
        int from = 0, to = frames - 1;
        while (from < frames && levels[from] < quiet) from++;
        while (to > from && levels[to] < quiet) to--;
        if (from >= to) return samples;
        short[] result = null;
        int written = 0, last = 0;
        for (int i = from + 1; i < to;) {
            if (levels[i] >= quiet) { i++; continue; }
            int start = i;
            while (i < to && levels[i] < quiet) i++;
            if (i - start < 16) continue;
            if (result == null) result = new short[samples.length];
            int preserve = (start + 4) * frame;
            System.arraycopy(samples, last, result, written, preserve - last);
            written += preserve - last;
            last = (i - 4) * frame;
        }
        if (result == null) return samples;
        System.arraycopy(samples, last, result, written, samples.length - last);
        return Arrays.copyOf(result, written + samples.length - last);
    }
}
