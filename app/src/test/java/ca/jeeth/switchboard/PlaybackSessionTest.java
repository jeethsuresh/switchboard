package ca.jeeth.switchboard;

import fi.iki.elonen.NanoHTTPD;
import okhttp3.*;
import org.json.*;
import org.junit.Test;
import java.util.concurrent.atomic.AtomicReference;
import java.util.Map;

import static org.junit.Assert.*;

public class PlaybackSessionTest {
    private static final String ROOT = "https://video.example.com/title/master?sig=one";
    private static JSONObject first() {
        return new JsonBody().put("Cookie", "video=yes").put("Referer", "https://site.example/watch")
                .put("Origin", "https://site.example").put("User-Agent", "fixture");
    }
    private static Request get(String url) { return new Request.Builder().url(url).build(); }
    private static JSONObject scope(String url, String cookie) {
        return new JsonBody().put("url", url).put("headers", new JsonBody().put("Cookie", cookie));
    }

    @Test public void requestUsesMostSpecificOriginAndDirectory() throws Exception {
        JSONArray others = new JSONArray().put(scope("https://audio.example.com/items/en/01.ts", "audio=yes").put("segment", true))
                .put(scope("https://video.example.com/title/keys/key", "key=yes"));
        PlaybackSession session = new PlaybackSession(ROOT, null, first(), others);
        assertEquals("video=yes", session.apply(get("https://video.example.com/title/video/01.ts")).header("Cookie"));
        assertEquals("key=yes", session.apply(get("https://video.example.com/title/keys/key")).header("Cookie"));
        assertEquals("audio=yes", session.apply(get("https://audio.example.com/items/en/32.ts").newBuilder()
                .tag(PlaybackSession.Resource.class, PlaybackSession.Resource.SEGMENT).build()).header("Cookie"));
        for (String url : new String[]{"https://video.example.com/title2/01.ts", "https://video.example.com:444/title/01.ts",
                "http://video.example.com/title/01.ts", "https://video.example.com.bad.example/title/01.ts",
                "https://video.example.com/title/%2e%2e/private", "https://audio.example.com/items/es/01.ts"}) {
            Request next = session.apply(get(url).newBuilder().header("Authorization", "previous").build());
            for (String name : new String[]{"Cookie", "Origin", "Referer", "Authorization"}) assertNull(next.header(name));
            assertEquals("fixture", next.header("User-Agent"));
        }
    }

    @Test public void exactGrantsDoNotExpandToTheWholeCdnOrAnotherQuery() throws Exception {
        JSONArray scopes = new JSONArray().put(scope("https://cdn.example/key", "key=one"))
                .put(scope("https://cdn.example/key?id=2", "key=two"))
                .put(scope("https://cdn.example/items/first.ts", "media=yes").put("segment", true));
        PlaybackSession session = new PlaybackSession(ROOT, null, first(), scopes);
        assertEquals("key=one", session.apply(get("https://cdn.example/key")).header("Cookie"));
        assertEquals("key=two", session.apply(get("https://cdn.example/key?id=2")).header("Cookie"));
        for (String path : new String[]{"/public/chunk.ts", "/key?id=3", "/items/other.key", "/items/audio.m3u8"})
            assertNull(session.apply(get("https://cdn.example" + path)).header("Cookie"));
        assertNull(session.apply(get("https://cdn.example/items/first.ts").newBuilder()
                .tag(PlaybackSession.Resource.class, PlaybackSession.Resource.KEY).build()).header("Cookie"));
    }

    @Test public void redirectsReevaluateCredentialsAndCookieRotationIsLocalToOnePlay() throws Exception {
        AtomicReference<Map<String,String>> received = new AtomicReference<>();
        NanoHTTPD other = new NanoHTTPD("127.0.0.1", 0) {
            public Response serve(IHTTPSession request) {
                received.set(request.getHeaders());
                return newFixedLengthResponse("ok");
            }
        };
        NanoHTTPD origin = new NanoHTTPD("127.0.0.1", 0) {
            public Response serve(IHTTPSession request) {
                if (request.getUri().equals("/path/redirect")) {
                    Response r = newFixedLengthResponse(Response.Status.REDIRECT, "text/plain", "");
                    r.addHeader("Location", "http://127.0.0.1:" + other.getListeningPort() + "/path/final");
                    r.addHeader("Set-Cookie", "video=rotated; Path=/path; HttpOnly");
                    return r;
                }
                Response r = newFixedLengthResponse(request.getHeaders().getOrDefault("cookie", "absent"));
                r.addHeader("Set-Cookie", "video=deleted; Path=/path; Max-Age=0");
                return r;
            }
        };
        try {
            origin.start(3000, true);
            other.start(3000, true);
            String base = "http://127.0.0.1:" + origin.getListeningPort() + "/path/";
            String otherKey = "http://127.0.0.1:" + other.getListeningPort() + "/key";
            OkHttpClient client = new PlaybackSession(base + "redirect", null, first(),
                    new JSONArray().put(scope(otherKey, "never=forward"))).client();
            try (Response response = client.newCall(get(base + "redirect")).execute()) {
                assertEquals(200, response.code());
                for (String name : new String[]{"cookie", "referer", "origin", "authorization"})
                    assertFalse(received.get().containsKey(name));
            }
            try (Response response = client.newCall(get(base + "segment")).execute()) {
                assertEquals("video=rotated", response.body().string());
            }
            try (Response response = client.newCall(get(base + "segment")).execute()) {
                assertEquals("absent", response.body().string());
            }
            OkHttpClient fresh = new PlaybackSession(base, null, first(), null).client();
            try (Response response = fresh.newCall(get(base + "segment")).execute()) {
                assertEquals("video=yes", response.body().string());
            }
        } finally { origin.stop(); other.stop(); }
    }

    @Test public void renewalAndFallbackNeverReuseOldHeadersOrMedia() {
        JsonBody original = new JsonBody().put("url", ROOT).put("pageUrl", "https://site.example/watch")
                .put("direct", true).put("headers", first()).put("mime", "application/x-mpegURL")
                .put("scopes", new JSONArray().put(scope(ROOT, "secret"))).put("_renewalKey", "private");
        JsonBody renewed = PlaybackGrant.replace(original, new JsonBody().put("url", ROOT + "2"));
        assertEquals(ROOT + "2", renewed.optString("url"));
        assertTrue(renewed.optBoolean("direct"));
        JsonBody fallback = PlaybackGrant.replace(original, null);
        assertEquals(original.optString("pageUrl"), fallback.optString("url"));
        assertFalse(fallback.optBoolean("direct"));
        for (JsonBody body : new JsonBody[]{fallback, renewed}) {
            assertEquals("private", body.optString("_renewalKey"));
            assertFalse(body.has("headers") || body.has("scopes") || body.has("mime"));
        }
        assertTrue(original.has("headers"));
    }
}
