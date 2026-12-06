package com.aikeminit.robot;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.os.Handler;
import android.os.Process;
import android.os.SystemClock;
import android.util.Base64;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.Charset;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

final class DockLiveVoice {
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final String JSON = "application/json";
    private static final String PCM = "application/octet-stream";
    private static final int REPLY_RATE = 24000;
    private static final int BLOCK_MS = 120;
    private static final int START_BUFFER_MS = 180;
    private static final int RECOVERY_BUFFER_MS = 1600;
    private static final int WRITE_BYTES = REPLY_RATE * 2 * 40 / 1000;
    private static final String LOG_TAG = "AikeVoice";
    private static final byte[] FLUSH = new byte[0];
    private static final Object AUDIO_ROUTE = new Object();
    private final AudioManager audio;
    private final AiBridge bridge;
    private final Handler main;
    private final Listener listener;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicBoolean captureStarted = new AtomicBoolean();
    private final AtomicBoolean sendingFrame = new AtomicBoolean();
    private final ExecutorService cameraSender = Executors.newSingleThreadExecutor();
    private final LinkedBlockingDeque<byte[]> playback = new LinkedBlockingDeque<>(96);
    private volatile String sessionId = "";
    private volatile HttpURLConnection events;
    private volatile AudioRecord microphone;
    private volatile Thread speaker;
    private volatile int pendingVision = -1;
    private volatile boolean serverReady;
    private volatile boolean replyActive;
    private volatile int playbackEpoch;
    private long nextLevelUpdate;

    interface Listener {
        void onEvent(DockLiveVoice voice, JSONObject event);
        void onMicrophoneReady(DockLiveVoice voice);
        void onVoiceLevel(DockLiveVoice voice, int level);
        void onInputSound(DockLiveVoice voice);
        void onClosed(DockLiveVoice voice, String reason);
    }

    DockLiveVoice(Context context, AiBridge bridge, Handler main, Listener listener) {
        audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        this.bridge = bridge;
        this.main = main;
        this.listener = listener;
    }

    void start(String threadId) {
        new Thread(() -> receive(threadId), "aike-live-events").start();
    }

    void enableMicrophone() {
        if (serverReady && !closed.get() && captureStarted.compareAndSet(false, true)) {
            new Thread(this::capture, "aike-live-mic").start();
        }
    }

    void close() {
        finish("");
    }

    private void receive(String threadId) {
        String reason = "Mac 端已结束原生语音。";
        try {
            HttpURLConnection request = open("/dock/live/start", true, 6000);
            String id;
            try {
                send(request, JSON, new JSONObject().put("threadId", threadId).toString().getBytes(UTF8));
                require(request, 202, "启动原生语音失败。");
                id = new JSONObject(readLine(request.getInputStream())).getString("session");
                if (!id.matches("[a-f0-9]{32}")) throw new IOException("Mac 返回了无效的原生语音会话。");
            } finally {
                request.disconnect();
            }
            sessionId = id;
            if (closed.get()) {
                stopRemote(id);
                return;
            }
            events = open("/dock/live/events?session=" + id, false, 11000);
            require(events, 200, "无法接收 Mac 的原生语音。");
            long lastReceive = 0, lastSend = 0;
            try (BufferedReader stream = reader(events.getInputStream())) {
                String line;
                while (!closed.get() && (line = stream.readLine()) != null) {
                    JSONObject event = new JSONObject(line);
                    switch (event.optString("kind")) {
                        case "ready":
                            serverReady = true;
                            publish(event);
                            break;
                        case "audio":
                            if (pendingVision >= 0) break;
                            byte[] pcm = Base64.decode(event.getString("pcm"), Base64.DEFAULT);
                            long now = SystemClock.elapsedRealtime();
                            long sent = event.optLong("sentAtMs", 0);
                            if (replyActive && lastReceive > 0 && now - lastReceive >= 240) {
                                long bridgeGap = sent > 0 && lastSend > 0 ? sent - lastSend : -1;
                                Log.i(LOG_TAG, "audio gap phoneMs=" + (now - lastReceive) + " bridgeMs=" + bridgeGap);
                            }
                            lastReceive = now;
                            lastSend = sent;
                            queuePlayback(pcm);
                            break;
                        case "flush":
                            String eventReason = event.optString("reason");
                            if (!"turn.interrupted".equals(eventReason) && !"turn.cancelled".equals(eventReason)
                                    && !"output_audio_buffer.cleared".equals(eventReason)) eventReason = "server";
                            clearPlayback(eventReason);
                            lastReceive = lastSend = 0;
                            break;
                        case "error":
                            reason = event.optString("text", reason);
                            return;
                        case "closed":
                            return;
                        case "phase":
                            String phase = event.optString("value");
                            if ("speaking".equals(phase)) {
                                replyActive = true;
                                lastReceive = lastSend = 0;
                            } else if ("listening".equals(phase)) {
                                replyActive = false;
                            }
                            publish(event);
                            break;
                        case "startup":
                        case "transcript":
                        case "scene":
                            publish(event);
                            break;
                        case "vision":
                            if (event.optInt("revision", pendingVision) == pendingVision) releaseVisionSpeech();
                            publish(event);
                            break;
                        default:
                            break;
                    }
                }
            }
        } catch (VoiceFailure failure) {
            reason = failure.getMessage();
        } catch (IOException | JSONException | RuntimeException error) {
            reason = "与 Mac 的原生语音连接中断，请检查局域网后重试。";
        } finally {
            HttpURLConnection stream = events;
            if (stream != null) stream.disconnect();
            finish(reason);
        }
    }

    private void publish(JSONObject event) {
        main.post(() -> {
            if (!closed.get()) listener.onEvent(this, event);
        });
    }

    void holdSpeechForVision(int revision) {
        pendingVision = revision;
        clearPlayback("vision");
    }

    private void queuePlayback(byte[] pcm) {
        if (pcm.length == 0) return;
        synchronized (playback) {
            if (!playback.offerLast(pcm) && playback.peekFirst() != FLUSH) {
                playback.pollFirst();
                playback.offerLast(pcm);
                Log.i(LOG_TAG, "audio queue full");
            }
        }
    }

    private void clearPlayback(String reason) {
        synchronized (playback) {
            playbackEpoch++;
            playback.clear();
            playback.offerFirst(FLUSH);
        }
        Log.i(LOG_TAG, "audio cleared reason=" + reason);
    }

    void releaseVisionSpeech() {
        pendingVision = -1;
    }

    void streamFrame(int revision, byte[] jpeg) {
        if (closed.get() || !serverReady || !sendingFrame.compareAndSet(false, true)) return;
        try {
            cameraSender.execute(() -> {
                try {
                    if (!closed.get()) postCamera("frame", revision, jpeg, "image/jpeg");
                } finally {
                    sendingFrame.set(false);
                }
            });
        } catch (RejectedExecutionException ignored) {
            sendingFrame.set(false);
        }
    }

    void closeCamera(int revision) {
        if (closed.get() || !serverReady) return;
        new Thread(() -> postCamera("camera-off", revision, new byte[0], JSON), "aike-camera-close").start();
    }

    private void postCamera(String action, int revision, byte[] data, String contentType) {
        try {
            HttpURLConnection request = open("/dock/live/" + action + "?session=" + sessionId
                    + "&revision=" + revision, true, 2300);
            try {
                send(request, contentType, data);
                request.getResponseCode();
            } finally {
                request.disconnect();
            }
        } catch (IOException ignored) {
            // The next fresh frame can recover a transient connection loss.
        }
    }

    void look(int revision, String question, byte[] jpeg) {
        if (closed.get() || sessionId.isEmpty()) return;
        new Thread(() -> {
            String failure = null;
            try {
                JSONObject payload = new JSONObject().put("question", question)
                        .put("jpeg", Base64.encodeToString(jpeg, Base64.NO_WRAP));
                HttpURLConnection request = open("/dock/live/vision?session=" + sessionId
                        + "&revision=" + revision, true, 6000);
                try {
                    if (closed.get()) return;
                    send(request, JSON, payload.toString().getBytes(UTF8));
                    require(request, 202, "Mac 没有收到这次的镜头画面。");
                } finally {
                    request.disconnect();
                }
            } catch (VoiceFailure error) {
                failure = error.getMessage();
            } catch (IOException | JSONException error) {
                failure = "镜头画面发送失败，请检查连接后再试。";
            }
            if (failure != null && pendingVision == revision) {
                releaseVisionSpeech();
                try {
                    publish(new JSONObject().put("kind", "vision").put("state", "error")
                            .put("revision", revision).put("text", failure));
                } catch (JSONException ignored) { }
            }
        }, "aike-live-camera").start();
    }

    private void capture() {
        synchronized (AUDIO_ROUTE) {
            if (closed.get()) return;
            int previousMode = audio.getMode();
            boolean previousSpeaker = audio.isSpeakerphoneOn();
            AudioRecord input = null;
            AcousticEchoCanceler echo = null;
            try {
                audio.setMode(AudioManager.MODE_IN_COMMUNICATION);
                audio.setSpeakerphoneOn(true);
                input = openMicrophone();
                microphone = input;
                echo = enableEchoCanceler(input);
                if (closed.get()) return;
                speaker = new Thread(this::play, "aike-live-speaker");
                speaker.start();
                main.post(() -> {
                    if (!closed.get()) listener.onMicrophoneReady(this);
                });
                int rate = input.getSampleRate();
                short[] samples = new short[rate * BLOCK_MS / 1000];
                ByteBuffer frame = ByteBuffer.allocate(16000 * BLOCK_MS / 1000 * 2).order(ByteOrder.LITTLE_ENDIAN);
                int collected = 0;
                int voiced = 0;
                double roomLevel = 55;
                long lastInputReport = 0;
                while (!closed.get()) {
                    int count = input.read(samples, collected, samples.length - collected);
                    if (closed.get()) break;
                    if (count <= 0) throw new VoiceFailure("手机麦克风没有返回音频。");
                    collected += count;
                    if (collected < samples.length) continue;
                    double level = PersonalVoice.rms(samples, 0, samples.length);
                    if (level >= Math.max(180, roomLevel * 2.8)) voiced++;
                    else {
                        voiced = 0;
                        roomLevel = roomLevel * .95 + level * .05;
                    }
                    long now = SystemClock.uptimeMillis();
                    if (voiced >= 2 && now - lastInputReport >= 360) {
                        lastInputReport = now;
                        main.post(() -> {
                            if (!closed.get()) listener.onInputSound(this);
                        });
                    }
                    frame.clear();
                    frame.asShortBuffer().put(OfflineVoice.resample(samples, samples.length, rate));
                    sendAudio(frame.array());
                    collected = 0;
                }
            } catch (VoiceFailure failure) {
                finish(failure.getMessage());
            } catch (IOException error) {
                finish("手机麦克风与 Mac 的语音连接中断，请重试。");
            } catch (RuntimeException error) {
                finish("手机无法打开麦克风，请检查录音权限和麦克风占用。");
            } finally {
                microphone = null;
                if (input != null) stopMicrophone(input);
                if (echo != null) echo.release();
                if (input != null) input.release();
                Thread output = speaker;
                if (output != null) {
                    output.interrupt();
                    try {
                        output.join(1000);
                    } catch (InterruptedException error) {
                        Thread.currentThread().interrupt();
                    }
                }
                audio.setSpeakerphoneOn(previousSpeaker);
                audio.setMode(previousMode);
            }
        }
    }

    private AudioRecord openMicrophone() throws VoiceFailure {
        for (int source : new int[]{MediaRecorder.AudioSource.VOICE_COMMUNICATION, MediaRecorder.AudioSource.MIC}) {
            for (int rate : new int[]{16000, 44100, 48000, 8000}) {
                int channels = AudioFormat.CHANNEL_IN_MONO;
                int format = AudioFormat.ENCODING_PCM_16BIT;
                int minimum = AudioRecord.getMinBufferSize(rate, channels, format);
                if (minimum <= 0) continue;
                AudioRecord input = null;
                try {
                    input = new AudioRecord(source, rate, channels, format, Math.max(minimum * 2, rate / 2));
                    if (input.getState() == AudioRecord.STATE_INITIALIZED) {
                        input.startRecording();
                        if (input.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) return input;
                    }
                } catch (IllegalArgumentException | IllegalStateException error) {
                    // Try the next input format or source exposed by this Android build.
                }
                if (input != null) input.release();
            }
        }
        throw new VoiceFailure("手机无法启动原生语音的录音，请检查麦克风权限。");
    }

    private static AcousticEchoCanceler enableEchoCanceler(AudioRecord input) {
        try {
            if (AcousticEchoCanceler.isAvailable()) {
                AcousticEchoCanceler effect = AcousticEchoCanceler.create(input.getAudioSessionId());
                if (effect != null) {
                    if (effect.getEnabled() || effect.setEnabled(true) == 0) return effect;
                    effect.release();
                }
            }
        } catch (RuntimeException ignored) {
            // Recording remains usable with the device's default signal processing.
        }
        return null;
    }

    private void play() {
        AudioTrack output = null;
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
            int channels = AudioFormat.CHANNEL_OUT_MONO;
            int format = AudioFormat.ENCODING_PCM_16BIT;
            int minimum = AudioTrack.getMinBufferSize(REPLY_RATE, channels, format);
            if (minimum <= 0) throw new IllegalStateException("Unsupported reply rate");
            int bufferBytes = Math.max(minimum, REPLY_RATE * 2 * START_BUFFER_MS / 1000);
            output = new AudioTrack(AudioManager.STREAM_VOICE_CALL, REPLY_RATE, channels, format,
                    bufferBytes, AudioTrack.MODE_STREAM);
            boolean playing = false;
            long writtenFrames = 0;
            int reserveMs = START_BUFFER_MS;
            while (!closed.get()) {
                int epoch = playbackEpoch;
                byte[] pcm = playing ? playback.pollFirst(40, TimeUnit.MILLISECONDS) : playback.takeFirst();
                if (pcm == FLUSH || pcm == null) {
                    if (!playing) continue;
                    if (pcm == null) {
                        long playedFrames = output.getPlaybackHeadPosition() & 0xffffffffL;
                        if (playedFrames < writtenFrames) continue;
                        if (replyActive) {
                            reserveMs = RECOVERY_BUFFER_MS;
                            Log.i(LOG_TAG, "audio rebuffer targetMs=" + reserveMs);
                        }
                    }
                    output.pause();
                    output.flush();
                    playing = false;
                    writtenFrames = 0;
                    postVoiceLevel(0);
                    continue;
                }
                if (epoch != playbackEpoch) continue;
                if (!playing) {
                    long primingSince = SystemClock.elapsedRealtime();
                    pcm = prime(pcm, epoch, reserveMs);
                    if (pcm == FLUSH || closed.get() || epoch != playbackEpoch) continue;
                    // The Android 4.4 driver may wait for the full track buffer before starting.
                    int initialBytes = Math.min(bufferBytes, pcm.length);
                    writtenFrames = writePlayback(output, pcm, 0, initialBytes, epoch) / 2;
                    if (initialBytes < bufferBytes) {
                        byte[] padding = new byte[bufferBytes - initialBytes];
                        writtenFrames += writePlayback(output, padding, 0, padding.length, epoch) / 2;
                    }
                    if (closed.get() || epoch != playbackEpoch) {
                        output.flush();
                        writtenFrames = 0;
                        continue;
                    }
                    output.play();
                    playing = true;
                    Log.i(LOG_TAG, "audio start reserveMs=" + pcm.length * 1000 / (REPLY_RATE * 2)
                            + " primeMs=" + (SystemClock.elapsedRealtime() - primingSince));
                    writtenFrames += writePlayback(output, pcm, initialBytes, pcm.length - initialBytes, epoch) / 2;
                } else {
                    writtenFrames += writePlayback(output, pcm, 0, pcm.length, epoch) / 2;
                }
                measureSpeech(pcm);
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException error) {
            finish("手机无法播放原生语音，请检查声音输出。");
        } finally {
            if (output != null) output.release();
        }
    }

    private void measureSpeech(byte[] pcm) {
        long now = SystemClock.uptimeMillis();
        if (now < nextLevelUpdate) return;
        nextLevelUpdate = now + 85;
        int peak = 0;
        for (int i = 0; i + 1 < pcm.length; i += 8) {
            int sample = (short) ((pcm[i] & 255) | (pcm[i + 1] << 8));
            peak = Math.max(peak, Math.abs(sample));
        }
        postVoiceLevel(peak < 700 ? 0 : Math.min(8, 1 + peak / 3200));
    }

    private void postVoiceLevel(int level) {
        main.post(() -> {
            if (!closed.get()) listener.onVoiceLevel(this, level);
        });
    }

    private byte[] prime(byte[] first, int epoch, int reserveMs) throws InterruptedException {
        int targetBytes = REPLY_RATE * 2 * reserveMs / 1000;
        ByteArrayOutputStream pcm = new ByteArrayOutputStream(targetBytes);
        pcm.write(first, 0, first.length);
        long end = SystemClock.elapsedRealtime() + reserveMs + 250;
        while (!closed.get() && epoch == playbackEpoch && pcm.size() < targetBytes) {
            long remaining = end - SystemClock.elapsedRealtime();
            if (remaining <= 0) break;
            byte[] next = playback.pollFirst(remaining, TimeUnit.MILLISECONDS);
            if (next == null) break;
            if (next == FLUSH) return FLUSH;
            pcm.write(next, 0, next.length);
        }
        return pcm.toByteArray();
    }

    private int writePlayback(AudioTrack output, byte[] pcm, int offset, int length, int epoch) {
        int start = offset;
        int end = offset + length;
        while (!closed.get() && epoch == playbackEpoch && offset < end) {
            int count = output.write(pcm, offset, Math.min(WRITE_BYTES, end - offset));
            if (count <= 0) throw new IllegalStateException("Could not play PCM");
            offset += count;
        }
        return offset - start;
    }

    private void sendAudio(byte[] frame) throws IOException {
        HttpURLConnection request = open("/dock/live/audio?session=" + sessionId, true, 2600);
        try {
            send(request, PCM, frame);
            require(request, 204, "Mac 没有收到这次录音。");
        } finally {
            request.disconnect();
        }
    }

    private void finish(String reason) {
        if (!closed.compareAndSet(false, true)) return;
        cameraSender.shutdownNow();
        main.post(() -> listener.onClosed(this, reason));
        Thread output = speaker;
        if (output != null) output.interrupt();
        playback.clear();
        new Thread(() -> {
            AudioRecord input = microphone;
            if (input != null) stopMicrophone(input);
            String id = sessionId;
            if (!id.isEmpty()) stopRemote(id);
            HttpURLConnection stream = events;
            if (stream != null) stream.disconnect();
        }, "aike-live-stop").start();
    }

    private static void stopMicrophone(AudioRecord input) {
        try {
            if (input.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) input.stop();
        } catch (IllegalStateException ignored) { }
    }

    private void stopRemote(String id) {
        try {
            HttpURLConnection request = open("/dock/live/stop?session=" + id, true, 3000);
            try {
                send(request, JSON, new byte[0]);
                request.getResponseCode();
            } finally {
                request.disconnect();
            }
        } catch (IOException ignored) { }
    }

    private HttpURLConnection open(String path, boolean post, int timeout) throws IOException {
        HttpURLConnection request = (HttpURLConnection) new URL(bridge.address + path).openConnection();
        request.setConnectTimeout(3500);
        request.setReadTimeout(timeout);
        request.setRequestProperty("Authorization", "Bearer " + bridge.token);
        request.setInstanceFollowRedirects(false);
        if (post) request.setRequestMethod("POST");
        return request;
    }

    private static void send(HttpURLConnection request, String contentType, byte[] data) throws IOException {
        request.setRequestProperty("Content-Type", contentType);
        request.setFixedLengthStreamingMode(data.length);
        request.setDoOutput(true);
        try (OutputStream stream = request.getOutputStream()) {
            stream.write(data);
        }
    }

    private static void require(HttpURLConnection request, int expected, String message) throws IOException {
        int status = request.getResponseCode();
        if (status == expected) return;
        if (status == 401) throw new VoiceFailure("Mac 拒绝了配对，请从固定地址重新配对。");
        if (status == 404 && request.getURL().getPath().endsWith("/start")) {
            throw new VoiceFailure("Mac 桥需要更新到支持原生语音的版本。");
        }
        InputStream error = request.getErrorStream();
        if (error != null && String.valueOf(request.getContentType()).contains(JSON)) {
            try {
                message = new JSONObject(readLine(error)).optString("error", message);
            } catch (JSONException ignored) { }
        }
        throw new VoiceFailure(message);
    }

    private static String readLine(InputStream stream) throws IOException {
        try (BufferedReader input = reader(stream)) {
            String line = input.readLine();
            return line == null ? "" : line;
        }
    }

    private static BufferedReader reader(InputStream stream) {
        return new BufferedReader(new InputStreamReader(stream, UTF8));
    }

    private static final class VoiceFailure extends IOException {
        VoiceFailure(String message) {
            super(message);
        }
    }
}
