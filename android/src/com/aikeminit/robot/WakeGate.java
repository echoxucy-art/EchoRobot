package com.aikeminit.robot;

import java.util.Arrays;

/** Finds short speech segments while the foreground face is listening. */
final class WakeGate {
    private final int rate;
    private final short[] lead;
    private final short[] segment;
    private final boolean conversation;
    private int leadSize;
    private int length;
    private int quiet;
    private int voiced;
    private double noise = 22;
    private boolean waitingForQuiet;
    private boolean probed;

    WakeGate(int samplesPerSecond) { this(samplesPerSecond, false); }

    WakeGate(int samplesPerSecond, boolean conversation) {
        rate = samplesPerSecond;
        this.conversation = conversation;
        lead = new short[rate / 5];
        segment = new short[conversation ? rate * 8 : rate * 31 / 10];
    }

    boolean hasPendingSpeech() { return length > 0 && voiced >= rate / 20; }

    short[] push(short[] frame, int count) {
        double rms = PersonalVoice.rms(frame, 0, count);
        if (length == 0) {
            if (rms < Math.max(34, noise * 2.35)) {
                noise += (rms - noise) * 0.12;
                quiet += count;
                if (quiet >= rate / 4) waitingForQuiet = false;
                remember(frame, count);
                return null;
            }
            quiet = 0;
            if (waitingForQuiet) return null;
            System.arraycopy(lead, 0, segment, 0, leadSize);
            length = leadSize;
            leadSize = 0;
        }

        if (length + count > segment.length) {
            short[] completed = conversation && voiced >= rate / 5 ? Arrays.copyOf(segment, length) : null;
            reset();
            waitingForQuiet = true;
            noise += (rms - noise) * 0.35;
            return completed;
        }
        System.arraycopy(frame, 0, segment, length, count);
        length += count;
        if (rms >= Math.max(27, noise * 1.6)) {
            quiet = 0;
            voiced += count;
            probed = false;
        } else quiet += count;
        short[] completed = null;
        int silence = rate * (conversation ? 70 : 27) / 100;
        if (!probed && quiet >= silence && voiced >= rate / 6) {
            completed = Arrays.copyOf(segment, length - quiet + rate / 8);
            probed = true;
        }
        // Try immediately after the short pause, then hold the first half in case the name is repeated.
        if (quiet >= rate * (conversation ? 70 : 76) / 100) reset();
        return completed;
    }

    private void remember(short[] frame, int count) {
        int kept = Math.min(leadSize, lead.length - count);
        System.arraycopy(lead, leadSize - kept, lead, 0, kept);
        System.arraycopy(frame, 0, lead, kept, count);
        leadSize = kept + count;
    }

    private void reset() {
        quiet = 0;
        length = 0;
        voiced = 0;
        probed = false;
    }
}
