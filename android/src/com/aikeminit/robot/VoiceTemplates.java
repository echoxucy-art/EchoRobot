package com.aikeminit.robot;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import java.nio.ByteBuffer;

/** Stores derived features only. The short recordings are discarded after each interaction. */
final class VoiceTemplates {
    static final String[] COMMANDS = {"rear", "hello", "photo", "sleep"};
    static final String[] PHRASES = {"打开后摄", "小履带你好", "帮我拍张照", "小履带晚安"};
    static final String WAKE_KEY = "aike-wake";
    static final String WAKE_PHRASE = "爱可爱可";
    private final SharedPreferences preferences;

    VoiceTemplates(Context context) {
        preferences = context.getSharedPreferences("voice-templates-v1", Context.MODE_PRIVATE);
    }

    boolean knows(String command) { return preferences.contains(command); }

    boolean save(String command, float[][] first, float[][] second) {
        double difference = PersonalVoice.distance(first, second);
        if (difference > 1.48) return false;
        store(command, new float[][][]{first, second});
        return true;
    }

    boolean saveWake(float[][][] samples) {
        for (int i = 0; i < samples.length; i++) {
            double nearest = Double.POSITIVE_INFINITY;
            for (int j = 0; j < samples.length; j++) {
                if (i != j) nearest = Math.min(nearest, PersonalVoice.distance(samples[i], samples[j], true));
            }
            if (nearest > 1.62) return false;
        }
        store(WAKE_KEY, samples);
        return true;
    }

    private void store(String command, float[][][] samples) {
        int length = 0;
        for (float[][] sample : samples) length += 2 + sample.length * PersonalVoice.COEFFICIENTS * 2;
        ByteBuffer data = ByteBuffer.allocate(length);
        for (float[][] sample : samples) pack(data, sample);
        preferences.edit().putString(command, Base64.encodeToString(data.array(), Base64.NO_WRAP)).apply();
    }

    String match(float[][] signature) {
        String winner = null;
        double best = Double.POSITIVE_INFINITY, next = Double.POSITIVE_INFINITY;
        for (String command : COMMANDS) {
            double distance = acceptedDistance(command, signature);
            if (distance < best) {
                next = best;
                best = distance;
                winner = command;
            } else next = Math.min(next, distance);
        }
        return next - best > 0.14 ? winner : null;
    }

    WakeMatcher wakeMatcher() {
        String entry = preferences.getString(WAKE_KEY, null);
        if (entry == null) return null;
        try {
            ByteBuffer data = ByteBuffer.wrap(Base64.decode(entry, Base64.NO_WRAP));
            float[][] first = unpack(data), second = unpack(data);
            return new WakeMatcher(data.hasRemaining()
                    ? new float[][][]{first, second, unpack(data)} : new float[][][]{first, second});
        } catch (IllegalArgumentException | java.nio.BufferUnderflowException ignored) {
            return null;
        }
    }

    private double acceptedDistance(String command, float[][] signature) {
        String entry = preferences.getString(command, null);
        if (entry == null) return Double.POSITIVE_INFINITY;
        try {
            ByteBuffer data = ByteBuffer.wrap(Base64.decode(entry, Base64.NO_WRAP));
            float[][] first = unpack(data);
            float[][] second = unpack(data);
            double similarity = PersonalVoice.matchScore(signature, first, second);
            double trainingDistance = PersonalVoice.distance(first, second);
            double limit = PersonalVoice.acceptance(trainingDistance);
            if (similarity <= limit) return similarity;
        } catch (IllegalArgumentException | java.nio.BufferUnderflowException ignored) {
            // A damaged template leaves the other commands available.
        }
        return Double.POSITIVE_INFINITY;
    }

    private static void pack(ByteBuffer data, float[][] values) {
        data.putShort((short) values.length);
        for (float[] frame : values) for (float value : frame) data.putShort((short) Math.round(value * 256));
    }

    private static float[][] unpack(ByteBuffer data) {
        int frames = data.getShort();
        if (frames < 1 || frames > PersonalVoice.MAX_FRAMES) throw new IllegalArgumentException("Invalid frame count");
        float[][] values = new float[frames][PersonalVoice.COEFFICIENTS];
        for (float[] frame : values) for (int c = 0; c < frame.length; c++) frame[c] = data.getShort() / 256f;
        return values;
    }
}
