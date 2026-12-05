package com.aikeminit.robot;

import android.util.Base64;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.Charset;

final class AiBridge {
    final String address;
    final String token;

    static final class Reply {
        final String transcript;
        final String action;
        final String answer;
        final byte[] audio;

        Reply(JSONObject object) {
            transcript = object.optString("transcript", "");
            action = object.optString("action", "");
            answer = object.optString("answer", "");
            String encoded = object.optString("audio", "");
            audio = encoded.isEmpty() ? null : Base64.decode(encoded, Base64.DEFAULT);
        }
    }

    AiBridge(String address, String token) {
        this.address = address;
        this.token = token;
    }

    static AiBridge validated(String address, String token) throws IOException {
        URL url = new URL(address.trim());
        if (url.getUserInfo() != null || url.getQuery() != null || url.getRef() != null) {
            throw new IOException("Invalid bridge address");
        }
        String scheme = url.getProtocol();
        if (!"https".equals(scheme) && !("http".equals(scheme) && privateIPv4(url.getHost()))) {
            throw new IOException("HTTP bridge must use a private IPv4 address");
        }
        if (!token.matches("[A-Za-z0-9_-]{12,128}")) throw new IOException("Invalid pairing key");
        String normalized = url.toExternalForm();
        while (normalized.endsWith("/")) normalized = normalized.substring(0, normalized.length() - 1);
        return new AiBridge(normalized, token);
    }

    private static boolean privateIPv4(String host) {
        if (!host.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) return false;
        String[] octets = host.split("\\.");
        for (String octet : octets) if (Integer.parseInt(octet) > 255) return false;
        int first = Integer.parseInt(octets[0]), second = Integer.parseInt(octets[1]);
        return first == 10 || first == 192 && second == 168 || first == 172 && second >= 16 && second <= 31;
    }

    final class Request {
        private volatile HttpURLConnection connection;
        private volatile boolean cancelled;

        void cancel() {
            cancelled = true;
            HttpURLConnection active = connection;
            if (active != null) active.disconnect();
        }

        Reply send(short[] samples, boolean spokenReply) throws IOException, JSONException {
            return send(samples, spokenReply, "");
        }

        Reply send(short[] samples, boolean spokenReply, String context) throws IOException, JSONException {
            URL url = new URL(address + "/voice");
            HttpURLConnection call = (HttpURLConnection) url.openConnection();
            connection = call;
            try {
                if (cancelled) throw new IOException("Cancelled");
                call.setConnectTimeout(4500);
                call.setReadTimeout(33000);
                call.setInstanceFollowRedirects(false);
                call.setRequestMethod("POST");
                call.setRequestProperty("Authorization", "Bearer " + token);
                call.setRequestProperty("Content-Type", "audio/wav");
                call.setRequestProperty("X-Aike-Speak", spokenReply ? "1" : "0");
                if (!context.isEmpty()) {
                    call.setRequestProperty("X-Aike-Context", Base64.encodeToString(
                            context.getBytes(Charset.forName("UTF-8")), Base64.NO_WRAP));
                }
                call.setDoOutput(true);
                byte[] wave = wav(samples);
                call.setFixedLengthStreamingMode(wave.length);
                try (OutputStream output = call.getOutputStream()) { output.write(wave); }
                int status = call.getResponseCode();
                if (status != 200) throw new IOException("Bridge HTTP " + status);
                try (InputStream input = call.getInputStream(); ByteArrayOutputStream result = new ByteArrayOutputStream()) {
                    byte[] chunk = new byte[8192];
                    int count;
                    while ((count = input.read(chunk)) != -1) {
                        if (result.size() + count > 768 * 1024) throw new IOException("Bridge reply too large");
                        result.write(chunk, 0, count);
                    }
                    return new Reply(new JSONObject(new String(result.toByteArray(), Charset.forName("UTF-8"))));
                }
            } finally {
                call.disconnect();
                connection = null;
            }
        }
    }

    static byte[] wav(short[] samples) {
        int bytes = samples.length * 2;
        Charset ascii = Charset.forName("US-ASCII");
        ByteBuffer header = ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN);
        header.put("RIFF".getBytes(ascii)).putInt(36 + bytes);
        header.put("WAVEfmt ".getBytes(ascii)).putInt(16).putShort((short) 1).putShort((short) 1);
        header.putInt(OfflineVoice.RATE).putInt(OfflineVoice.RATE * 2).putShort((short) 2).putShort((short) 16);
        header.put("data".getBytes(ascii)).putInt(bytes);
        for (short sample : samples) header.putShort(sample);
        return header.array();
    }
}
