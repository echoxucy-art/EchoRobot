package com.aikeminit.robot;

import android.content.Context;
import android.content.res.AssetManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import edu.cmu.pocketsphinx.Config;
import edu.cmu.pocketsphinx.Decoder;
import edu.cmu.pocketsphinx.Hypothesis;

final class OfflineVoice {
    static final int RATE = PersonalVoice.RATE;
    private static final String MODEL = "mandarin-v3";

    interface InputListener {
        default void onReady(int sampleRate) { }
        default void onLevel(double rms) { }
    }

    interface Listener extends InputListener {
        default void onMatching() { }
        default void onBridge() { }
        default void onReply(AiBridge.Reply reply) { }
        default void onIdle() { }
        void onResult(String keyword, String error);
    }

    interface WakeListener {
        void onReady();
        void onWake();
        void onUnavailable();
        default void onUnmatched() { }
    }

    interface ClipListener extends InputListener {
        void onResult(short[] samples, double peak, String error);
    }

    interface TrainingListener extends InputListener {
        void onResult(float[][] features, String error);
    }

    private static final class Clip {
        final short[] samples;
        final double peak;

        Clip(short[] samples, double peak) {
            this.samples = samples;
            this.peak = peak;
        }
    }

    private final Context context;
    private final Handler main;
    final VoiceTemplates templates;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private final Object microphoneLock = new Object();
    private volatile int generation;
    private volatile int finishGeneration = -1;
    private AudioRecord microphone;
    private AiBridge.Request activeRequest;
    private Decoder decoder;

    OfflineVoice(Context context, Handler main) {
        this.context = context.getApplicationContext();
        this.main = main;
        templates = new VoiceTemplates(this.context);
    }

    void start(Listener listener, AiBridge bridge, boolean spokenReply, int waitForSpeech, String context) {
        cancel();
        final int turn = generation;
        worker.execute(() -> recognize(turn, listener, bridge, spokenReply, waitForSpeech, context));
    }

    void watchWake(boolean reportUnmatched, WakeListener listener) {
        cancel();
        final int turn = generation;
        worker.execute(() -> {
            AudioRecord input = null;
            try {
                WakeMatcher matcher = templates.wakeMatcher();
                if (matcher == null) throw new IOException("No wake profile");
                input = beginRecording(turn);
                if (input == null) return;
                int rate = input.getSampleRate();
                WakeGate gate = new WakeGate(rate);
                short[] frame = new short[rate / 40];
                post(turn, listener::onReady);
                int emptyReads = 0;
                while (turn == generation) {
                    int read = input.read(frame, 0, frame.length);
                    if (read == 0 && emptyReads++ < 8) { SystemClock.sleep(25); continue; }
                    if (read <= 0) throw new IOException("Wake microphone read failed: " + read);
                    emptyReads = 0;
                    short[] segment = gate.push(frame, read);
                    if (segment != null) {
                        if (matcher.matches(resample(segment, segment.length, rate))) {
                            post(turn, listener::onWake);
                            break;
                        }
                        if (reportUnmatched) post(turn, listener::onUnmatched);
                    }
                }
            } catch (IOException | RuntimeException error) {
                if (turn == generation) Log.w("MiniT", "Wake microphone", error);
                post(turn, listener::onUnavailable);
            } finally {
                releaseRecording(input);
            }
        });
    }

    void record(int duration, ClipListener listener) {
        record(duration, false, listener);
    }

    void recordReply(int duration, ClipListener listener) {
        record(duration, true, listener);
    }

    void finishReplyRecording() {
        finishGeneration = generation;
    }

    private void record(int duration, boolean endOnQuiet, ClipListener listener) {
        cancel();
        final int turn = generation;
        worker.execute(() -> {
            try {
                Clip clip = capture(turn, duration, listener, endOnQuiet);
                if (clip != null) post(turn, () -> listener.onResult(clip.samples, clip.peak, null));
            } catch (IOException | RuntimeException exception) {
                Log.w("MiniT", "Microphone test or echo", exception);
                post(turn, () -> listener.onResult(null, 0, "麦克风打开或录音失败"));
            }
        });
    }

    void recordPhrase(int wait, ClipListener listener) {
        cancel();
        final int turn = generation;
        worker.execute(() -> {
            try {
                Clip clip = awaitSpeech(turn, wait, listener);
                post(turn, () -> listener.onResult(clip == null ? null : clip.samples, clip == null ? 0 : clip.peak, null));
            } catch (IOException | RuntimeException exception) {
                Log.w("MiniT", "Desktop mode microphone", exception);
                post(turn, () -> listener.onResult(null, 0, "麦克风打开或录音失败"));
            }
        });
    }

    void train(boolean wake, TrainingListener listener) {
        cancel();
        final int turn = generation;
        worker.execute(() -> {
            try {
                Clip clip = capture(turn, wake ? 3200 : 2750, listener);
                if (clip == null) return;
                float[][] features = PersonalVoice.features(wake ? WakeMatcher.compact(clip.samples) : clip.samples);
                post(turn, () -> listener.onResult(features, features == null ? "没录到完整短句，请重试" : null));
            } catch (IOException | RuntimeException exception) {
                Log.w("MiniT", "Voice enrollment", exception);
                post(turn, () -> listener.onResult(null, "麦克风打开或录音失败"));
            }
        });
    }

    void cancel() {
        generation++;
        synchronized (microphoneLock) {
            if (microphone != null
                    && microphone.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                try { microphone.stop(); } catch (IllegalStateException ignored) { }
            }
            if (activeRequest != null) activeRequest.cancel();
        }
    }

    void close() {
        cancel();
        worker.execute(() -> {
            if (decoder != null) decoder.delete();
            decoder = null;
        });
        worker.shutdown();
        network.shutdown();
    }

    private void recognize(int turn, Listener listener, AiBridge bridge, boolean spokenReply, int waitForSpeech, String bridgeContext) {
        try {
            Clip clip = waitForSpeech > 0 ? awaitSpeech(turn, waitForSpeech, listener)
                    : capture(turn, bridge == null ? 2750 : 7200, listener, bridge != null);
            if (clip == null) {
                if (waitForSpeech > 0) post(turn, listener::onIdle);
                return;
            }
            if (clip.peak < 35) {
                post(turn, () -> listener.onResult(null, "麦克风没收到明显声音 · 可在「装壳诊断」试麦"));
                return;
            }
            post(turn, listener::onMatching);
            float[][] signature = PersonalVoice.features(clip.samples);
            String learned = signature == null ? null : templates.match(signature);
            if (learned != null) {
                post(turn, () -> listener.onResult(learned, null));
                return;
            }
            if (turn != generation) return;
            if (bridge != null) {
                post(turn, listener::onBridge);
                network.execute(() -> askBridge(turn, listener, bridge, clip.samples, spokenReply, bridgeContext));
                return;
            }
            try {
                if (decoder == null) decoder = createDecoder(context);
                String found = decode(clip.samples, turn, false);
                final String result = found != null || turn != generation ? found : decode(clip.samples, turn, true);
                post(turn, () -> listener.onResult(result, result == null ? "收到声音，没认出口令 · 可以教它认你的声音" : null));
            } catch (IOException | RuntimeException | LinkageError exception) {
                Log.w("MiniT", "Built-in voice model", exception);
                post(turn, () -> listener.onResult(null, "已收到声音 · 内置语音不可用，可以训练个人口令"));
            }
        } catch (IOException | RuntimeException exception) {
            Log.w("MiniT", "Microphone input", exception);
            post(turn, () -> listener.onResult(null, "麦克风打开或录音失败 · 可在「装壳诊断」试麦"));
        }
    }

    private void askBridge(int turn, Listener listener, AiBridge bridge, short[] samples, boolean spokenReply, String context) {
        AiBridge.Request request = bridge.new Request();
        synchronized (microphoneLock) {
            if (turn != generation) return;
            activeRequest = request;
        }
        try {
            AiBridge.Reply reply = request.send(samples, spokenReply, context);
            post(turn, () -> listener.onReply(reply));
        } catch (IOException | org.json.JSONException | RuntimeException error) {
            if (turn == generation) Log.w("MiniT", "AI bridge", error);
            post(turn, () -> listener.onResult(null, "AI 桥接暂未响应 · 请检查 Mac 和 Wi‑Fi"));
        } finally {
            synchronized (microphoneLock) {
                if (activeRequest == request) activeRequest = null;
            }
        }
    }

    private String decode(short[] samples, int turn, boolean batch) {
        decoder.setSearch(batch ? "recheck" : "commands");
        decoder.startStream();
        decoder.startUtt();
        try {
            if (batch) decoder.processRaw(samples, samples.length, false, true);
            else {
                short[] chunk = new short[1024];
                for (int offset = 0; offset < samples.length && turn == generation; offset += chunk.length) {
                    int count = Math.min(chunk.length, samples.length - offset);
                    System.arraycopy(samples, offset, chunk, 0, count);
                    decoder.processRaw(chunk, count, false, false);
                    String heard = keyword(decoder);
                    if (heard != null) return heard;
                }
            }
        } finally {
            decoder.endUtt();
        }
        return keyword(decoder);
    }

    private void post(int turn, Runnable action) {
        main.post(() -> { if (turn == generation) action.run(); });
    }

    private Clip capture(int turn, int duration, InputListener listener) throws IOException {
        return capture(turn, duration, listener, false);
    }

    private Clip awaitSpeech(int turn, int waitingMillis, InputListener listener) throws IOException {
        AudioRecord recording = beginRecording(turn);
        if (recording == null) return null;
        try {
            int rate = recording.getSampleRate();
            WakeGate gate = new WakeGate(rate, true);
            short[] frame = new short[rate / 40];
            long until = SystemClock.elapsedRealtime() + waitingMillis;
            long nextMeter = 0;
            double peak = 0;
            int emptyReads = 0;
            post(turn, () -> listener.onReady(rate));
            while (turn == generation && (SystemClock.elapsedRealtime() < until ||
                    gate.hasPendingSpeech() && SystemClock.elapsedRealtime() < until + 8200)) {
                int count = recording.read(frame, 0, frame.length);
                if (count == 0 && emptyReads++ < 8) { SystemClock.sleep(25); continue; }
                if (count <= 0) throw new IOException("Dialogue microphone read failed: " + count);
                emptyReads = 0;
                double level = PersonalVoice.rms(frame, 0, count);
                peak = Math.max(peak, level);
                long now = SystemClock.elapsedRealtime();
                if (now >= nextMeter) {
                    post(turn, () -> listener.onLevel(level));
                    nextMeter = now + 100;
                }
                short[] phrase = gate.push(frame, count);
                if (phrase != null) return new Clip(resample(phrase, phrase.length, rate), peak);
            }
            return null;
        } finally {
            releaseRecording(recording);
        }
    }

    private Clip capture(int turn, int duration, InputListener listener, boolean endOnQuiet) throws IOException {
        AudioRecord recording = beginRecording(turn);
        if (recording == null) return null;
        try {
            int rate = recording.getSampleRate();
            post(turn, () -> listener.onReady(rate));
            short[] raw = new short[rate * duration / 1000];
            int position = 0;
            double peak = 0;
            int chunk = rate / 40;
            long nextMeter = 0;
            int quiet = 0, speech = 0;
            double noise = 22;
            long deadline = SystemClock.elapsedRealtime() + duration + 1400;
            while (turn == generation && finishGeneration != turn && position < raw.length
                    && SystemClock.elapsedRealtime() < deadline) {
                int count = recording.read(raw, position, Math.min(chunk, raw.length - position));
                if (count < 0 && turn == generation) throw new IOException("Microphone read failed: " + count);
                if (count <= 0) break;
                double level = PersonalVoice.rms(raw, position, count);
                peak = Math.max(peak, level);
                position += count;
                if (endOnQuiet) {
                    if (level >= Math.max(38, noise * 1.9)) {
                        speech += count;
                        quiet = 0;
                    } else {
                        quiet += count;
                        if (speech == 0) noise += (level - noise) * 0.12;
                    }
                    if (speech > rate / 5 && quiet > rate * 8 / 10) break;
                    if (speech == 0 && position > rate * 3) break;
                }
                long now = SystemClock.elapsedRealtime();
                if (now >= nextMeter) {
                    post(turn, () -> listener.onLevel(level));
                    nextMeter = now + 90;
                }
            }
            if (turn != generation) return null;
            if (position < rate / 3) throw new IOException("Microphone did not provide audio frames");
            return new Clip(resample(raw, position, rate), peak);
        } finally {
            releaseRecording(recording);
        }
    }

    static short[] resample(short[] samples, int count, int rate) {
        if (rate == RATE) return count == samples.length ? samples : Arrays.copyOf(samples, count);
        short[] output = new short[(int) ((long) count * RATE / rate)];
        if (rate > RATE) {
            for (int i = 0; i < output.length; i++) {
                int start = (int) ((long) i * rate / RATE), end = (int) ((long) (i + 1) * rate / RATE);
                int sum = 0;
                for (int j = start; j < end; j++) sum += samples[j];
                output[i] = (short) (sum / (end - start));
            }
        } else {
            for (int i = 0; i < output.length; i++) {
                long point = (long) i * rate;
                int start = (int) (point / RATE), right = Math.min(start + 1, count - 1);
                int remainder = (int) (point % RATE);
                output[i] = (short) ((samples[start] * (RATE - remainder) + samples[right] * remainder) / RATE);
            }
        }
        return output;
    }

    private AudioRecord beginRecording(int turn) throws IOException {
        for (int rate : new int[]{RATE, 44100, 8000}) {
            if (turn != generation) return null;
            AudioRecord recording = null;
            boolean started = false;
            try {
                int minimum = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                if (minimum <= 0) continue;
                recording = new AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT, Math.max(rate / 2, minimum * 2));
                if (recording.getState() != AudioRecord.STATE_INITIALIZED) continue;
                synchronized (microphoneLock) {
                    if (turn != generation) return null;
                    recording.startRecording();
                    if (recording.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) continue;
                    microphone = recording;
                    started = true;
                }
                return recording;
            } catch (SecurityException exception) {
                throw exception;
            } catch (RuntimeException exception) {
                Log.w("MiniT", "Microphone did not initialize at " + rate + " Hz", exception);
            } finally {
                if (!started && recording != null) recording.release();
            }
        }
        throw new IOException("No supported microphone recording rate");
    }

    private void releaseRecording(AudioRecord recording) {
        if (recording == null) return;
        synchronized (microphoneLock) {
            if (microphone == recording) microphone = null;
            recording.release();
        }
    }

    static String keyword(Decoder decoder) {
        Hypothesis hypothesis = decoder.hyp();
        if (hypothesis == null) return null;
        String text = hypothesis.getHypstr().trim();
        if (text.isEmpty()) return null;
        return text.split("\\s+", 2)[0];
    }

    static Decoder createDecoder(Context context) throws IOException {
        System.loadLibrary("pocketsphinx_jni");
        File folder = new File(context.getFilesDir(), MODEL);
        File ready = new File(folder, ".ready");
        if (!ready.isFile()) {
            unpack(context.getAssets(), "speech", folder);
            if (!ready.createNewFile() && !ready.isFile()) throw new IOException("Could not mark model ready");
        }
        Config config = Decoder.defaultConfig();
        try {
            config.setString("-hmm", new File(folder, "acoustic").getAbsolutePath());
            config.setString("-dict", new File(folder, "words.dict").getAbsolutePath());
            config.setString("-logfn", "/dev/null");
            config.setFloat("-samprate", RATE);
            Decoder decoder = new Decoder(config);
            try {
                decoder.setKws("commands", new File(folder, "commands.kws").getAbsolutePath());
                decoder.setKws("recheck", new File(folder, "recheck.kws").getAbsolutePath());
                decoder.setSearch("commands");
                return decoder;
            } catch (RuntimeException exception) {
                decoder.delete();
                throw exception;
            }
        } finally {
            config.delete();
        }
    }

    private static void unpack(AssetManager assets, String name, File destination) throws IOException {
        String[] children = assets.list(name);
        if (children != null && children.length > 0) {
            if (!destination.isDirectory() && !destination.mkdirs()) throw new IOException(name);
            for (String child : children) unpack(assets, name + "/" + child, new File(destination, child));
            return;
        }
        try (InputStream input = assets.open(name); FileOutputStream output = new FileOutputStream(destination)) {
            byte[] buffer = new byte[32768];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
        }
    }
}
