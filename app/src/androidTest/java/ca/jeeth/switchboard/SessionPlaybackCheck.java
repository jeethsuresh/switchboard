package ca.jeeth.switchboard;

import android.app.Instrumentation;
import android.os.SystemClock;
import androidx.media3.exoplayer.ExoPlayer;
import ca.jeeth.switchboard.cast.ReceiverServer;
import fi.iki.elonen.NanoHTTPD;
import fi.iki.elonen.NanoHTTPD.IHTTPSession;
import fi.iki.elonen.NanoHTTPD.Response;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import static fi.iki.elonen.NanoHTTPD.newFixedLengthResponse;

/** Synthetic two-origin HLS. The first AES key expires, then a sender renews the same play. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class SessionPlaybackCheck {
    private static final String HLS = "application/vnd.apple.mpegurl";
    private static final String VOD = "#EXTM3U\n#EXT-X-VERSION:5\n#EXT-X-TARGETDURATION:12\n#EXT-X-MEDIA-SEQUENCE:0\n";
    private static final byte[] KEY = "test-key-16bytes".getBytes(StandardCharsets.US_ASCII);
    private final Instrumentation probe;
    private final StreamingActivity activity;
    private final String token;
    private final String playId = UUID.randomUUID().toString();
    private final Field player;
    private final byte[] encrypted;
    private String media, assets;
    private volatile boolean denied, renewed, redirected, leaked, invalidRequest;

    private SessionPlaybackCheck(Instrumentation probe, StreamingActivity activity, String token) throws Exception {
        this.probe = probe;
        this.activity = activity;
        this.token = token;
        player = StreamingActivity.class.getDeclaredField("player");
        player.setAccessible(true);
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(KEY, "AES"), new IvParameterSpec(new byte[16]));
        try (InputStream in = probe.getContext().getAssets().open("hls/video/000.ts")) {
            encrypted = cipher.doFinal(read(in));
        }
    }

    private static byte[] read(InputStream in) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int n;
        while ((n = in.read(buffer)) != -1) bytes.write(buffer, 0, n);
        return bytes.toByteArray();
    }

    private static Response binary(String type, byte[] bytes) {
        return newFixedLengthResponse(Response.Status.OK, type, new ByteArrayInputStream(bytes), bytes.length);
    }

    private Response unexpected() {
        invalidRequest = true;
        return newFixedLengthResponse(Response.Status.FORBIDDEN, "text/plain", "Unexpected fixture request");
    }

    private Response serveMedia(IHTTPSession request) {
        String path = request.getUri();
        if (path.equals("/blocked.m3u8")) {
            return newFixedLengthResponse(Response.Status.OK, HLS, VOD
                    + "#EXT-X-KEY:METHOD=SAMPLE-AES,KEYFORMAT=\"com.apple.streamingkeydelivery\",URI=\"skd://fixture\"\n"
                    + "#EXTINF:12,\n/blocked-segment.ts\n#EXT-X-ENDLIST\n");
        }
        Map<String, String> headers = request.getHeaders();
        if (!media.equals(headers.get("origin")) || !(media + "/watch").equals(headers.get("referer"))) return unexpected();
        String grant = "grant=fresh".equals(request.getQueryParameterString()) ? "fresh" : "old";
        if (path.equals("/media/start")) {
            if (!("session=" + grant).equals(headers.get("cookie"))) return unexpected();
            Response master = newFixedLengthResponse(Response.Status.OK, HLS,
                    "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=200000,RESOLUTION=320x180,CODECS=\"avc1.42c00b\"\n"
                            + "video.m3u8?grant=" + grant + "\n");
            master.addHeader("Set-Cookie", "session=rotated-" + grant + "; Path=/media");
            return master;
        }
        if (!("session=rotated-" + grant).equals(headers.get("cookie"))) return unexpected();
        if (path.equals("/media/video.m3u8")) {
            return newFixedLengthResponse(Response.Status.OK, HLS, VOD
                    + "#EXT-X-KEY:METHOD=AES-128,URI=\"" + assets + "/keys/content?grant=" + grant + "\"\n"
                    + "#EXTINF:12,\nchunk.ts?grant=" + grant + "\n#EXT-X-ENDLIST\n");
        }
        if (!path.equals("/media/chunk.ts")) return unexpected();
        Response redirect = newFixedLengthResponse(Response.Status.REDIRECT, "text/plain", "");
        redirect.addHeader("Location", assets + "/public/chunk.ts");
        return redirect;
    }

    private Response serveAssets(IHTTPSession request) {
        Map<String, String> headers = request.getHeaders();
        if (request.getUri().equals("/keys/content")) {
            boolean fresh = "grant=fresh".equals(request.getQueryParameterString());
            if (!(fresh ? "access=fresh" : "access=old").equals(headers.get("cookie"))
                    || headers.containsKey("referer") || headers.containsKey("origin")) return unexpected();
            if (!fresh) {
                denied = true;
                return newFixedLengthResponse(Response.Status.FORBIDDEN, "text/plain", "Expired");
            }
            renewed = true;
            return binary("application/octet-stream", KEY);
        }
        if (!request.getUri().equals("/public/chunk.ts")) return unexpected();
        redirected = true;
        for (String header : new String[]{"cookie", "authorization", "referer", "origin"})
            if (headers.containsKey(header)) leaked = true;
        return binary("video/mp2t", encrypted);
    }

    private JSONObject send(String route, JSONObject body) throws Exception {
        URL url = new URL("http://127.0.0.1:" + ReceiverServer.PORT + "/v1/" + route);
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setConnectTimeout(2000);
        connection.setReadTimeout(2000);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("Authorization", "Bearer " + token);
        try {
            if (body != null) {
                byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
                connection.setRequestMethod("POST");
                connection.setRequestProperty("Content-Type", "application/json");
                connection.setFixedLengthStreamingMode(payload.length);
                connection.setDoOutput(true);
                try (OutputStream out = connection.getOutputStream()) { out.write(payload); }
            }
            int code = connection.getResponseCode();
            if (code / 100 != 2) throw new AssertionError("Session fixture HTTP " + code);
            try (InputStream in = connection.getInputStream()) {
                return new JSONObject(new String(read(in), StandardCharsets.UTF_8));
            }
        } finally {
            connection.disconnect();
        }
    }

    private JSONObject grant(String version) throws Exception {
        JSONObject key = new JSONObject().put("url", assets + "/keys/content?grant=" + version)
                .put("headers", new JSONObject().put("Cookie", "access=" + version));
        return new JSONObject().put("url", media + "/media/start?grant=" + version).put("mime", HLS)
                .put("headers", new JSONObject().put("Cookie", "session=" + version)
                        .put("Origin", media).put("Referer", media + "/watch"))
                .put("scopes", new JSONArray().put(key));
    }

    private boolean rendered() {
        AtomicBoolean result = new AtomicBoolean();
        probe.runOnMainSync(() -> {
            try {
                ExoPlayer current = (ExoPlayer) player.get(activity);
                result.set(current != null && current.isPlaying() && current.getCurrentPosition() > 150
                        && current.getVideoDecoderCounters() != null
                        && current.getVideoDecoderCounters().renderedOutputBufferCount > 0);
            } catch (IllegalAccessException e) { throw new AssertionError(e); }
        });
        return result.get();
    }

    private void exercise() throws Exception {
        long deadline = SystemClock.uptimeMillis() + 15000;
        send("play", grant("old").put("direct", true).put("renewable", true)
                .put("requestId", playId).put("pageUrl", media + "/watch"));
        String challenge = "";
        while (challenge.isEmpty() && !invalidRequest && SystemClock.uptimeMillis() < deadline) {
            JSONObject poll = send("renewal?playId=" + playId, null);
            if (!poll.optBoolean("active")) throw new AssertionError("Renewal ended before challenge");
            challenge = poll.optString("renewalId");
            if (challenge.isEmpty()) Thread.sleep(75);
        }
        if (!denied || challenge.isEmpty() || invalidRequest) throw new AssertionError("Expected an expired scoped AES key");
        send("renewal", grant("fresh").put("playId", playId).put("renewalId", challenge));
        while (!invalidRequest && SystemClock.uptimeMillis() < deadline && !rendered()) Thread.sleep(50);
        JSONObject status = send("status", null);
        if (!renewed || !redirected || invalidRequest || leaked || !rendered()
                || !"AES-128".equals(status.optString("encryption"))
                || !"sender-renewal".equals(status.optString("resolver")) || status.optInt("renewals") != 1)
            throw new AssertionError("AES playback, renewal or redirect isolation failed: " + status.optString("errorCode"));
        if (status.toString().contains("grant=") || status.toString().contains("access=") || status.toString().contains(challenge))
            throw new AssertionError("Playback status disclosed a session secret");
        send("play", new JSONObject().put("requestId", UUID.randomUUID().toString()).put("url", media + "/blocked.m3u8"));
        while (!"error".equals(activity.status().optString("state")) && SystemClock.uptimeMillis() < deadline)
            Thread.sleep(50);
        if (invalidRequest || !"drm_required".equals(activity.status().optString("errorCode")))
            throw new AssertionError("Expected a DRM diagnosis before any segment or license request");
    }

    static void run(Instrumentation probe, StreamingActivity activity, String token) throws Exception {
        SessionPlaybackCheck check = new SessionPlaybackCheck(probe, activity, token);
        NanoHTTPD origin = new NanoHTTPD("127.0.0.1", 0) {
            @Override public Response serve(IHTTPSession request) { return check.serveMedia(request); }
        };
        NanoHTTPD cdn = new NanoHTTPD("127.0.0.1", 0) {
            @Override public Response serve(IHTTPSession request) { return check.serveAssets(request); }
        };
        try {
            origin.start(2000, true);
            cdn.start(2000, true);
            check.media = "http://127.0.0.1:" + origin.getListeningPort();
            check.assets = "http://127.0.0.1:" + cdn.getListeningPort();
            check.exercise();
        } finally {
            activity.accept(new JSONObject().put("command", "stop"));
            probe.waitForIdleSync();
            origin.stop();
            cdn.stop();
        }
    }
}
