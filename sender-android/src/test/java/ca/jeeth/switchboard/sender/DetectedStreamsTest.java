package ca.jeeth.switchboard.sender;

import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class DetectedStreamsTest {
    final DetectedStreams page = new DetectedStreams();
    final String root = "https://example.test/hls/channel?token=old";
    final String master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=4000,RESOLUTION=1920x1080\nvariant\n";
    final String child = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"https://key.test/session\"\n"
            + "#EXTINF:3,\n1.ts\n#EXTINF:3,\n2.ts\n";

    DetectedStreams.Resource detected(String url, String prefix) {
        DetectedStreams.Resource result = page.observe(url, Collections.emptyMap());
        assertTrue(page.classify(result, "", prefix));
        return result;
    }

    @Test public void detectsExtensionlessMasterAndRanksVideoBeforeAudio() {
        DetectedStreams.Resource audio = detected("https://example.test/audio.m3u8", "#EXTM3U\n#EXTINF:1,\n1.aac\n");
        DetectedStreams.Resource variant = detected("https://example.test/hls/variant", child);
        DetectedStreams.Resource top = detected(root, master);
        assertEquals(Arrays.asList(top, variant, audio), page.ranked());
        assertTrue(audio.media.audioOnly);
        assertFalse(page.classify(top, "", ""));
        assertEquals("Adaptive HLS", top.media.label);
    }

    @Test public void masterResolvesAudioTracksInEitherDetectionOrder() {
        String english = "https://example.test/hls/en/index.m3u8";
        String french = "https://example.test/hls/fr/index.m3u8";
        DetectedStreams.Resource first = detected(english, child);
        DetectedStreams.Resource adaptive = detected(root, master
                + "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"sound\",URI=\"en/index.m3u8\"\n"
                + "#EXT-X-MEDIA:GROUP-ID=\"sound\",TYPE=AUDIO,URI=\"fr/index.m3u8\"\n");
        DetectedStreams.Resource last = detected(french, child);
        DetectedStreams.Resource video = detected("https://example.test/hls/variant", child);
        assertTrue(first.media.audioOnly);
        assertTrue(last.media.audioOnly);
        assertEquals(Arrays.asList(adaptive, video, first, last), page.ranked());
    }

    @Test public void reopensOnlyTheExactGetAndExcludesAuthRoutes() {
        String page = "https://example.test/watch?episode=3";
        assertTrue(DetectedStreams.canReload(page, page));
        assertFalse(DetectedStreams.canReload(page, ""));
        assertFalse(DetectedStreams.canReload(page, page + "0"));
        for (String path : List.of("/signin", "/oauth2", "/%6Cogin", "/v1/callback?code=x", "/watch?code=x",
                "/watch#auth", "/create-session", "/logout/next", "/account/consent")) {
            String url = "https://example.test" + path;
            assertFalse(path, DetectedStreams.canReload(url, url));
        }
    }

    @Test public void grantsFollowObservedPlaylistEdgesOnly() throws Exception {
        DetectedStreams.Resource top = detected(root, master);
        page.observe(root, Map.of("referer", "https://source.test/page", "ORIGIN", "https://source.test",
                "Authorization", "never", "X-Other", "never", "Cookie", "stale"));
        detected("https://example.test/hls/variant", child);
        page.observe("https://key.test/session", Map.of("Origin", "https://source.test"));
        page.observe("https://example.test/hls/1.ts", Map.of());
        page.observe("https://unrelated.test/api", Map.of());
        JSONObject body = new JSONObject();
        List<String> accessed = new ArrayList<>();
        page.attach(body, top, "test-UA", url -> {accessed.add(url); return "sid=" + accessed.size();});
        JSONObject headers = body.getJSONObject("headers");
        assertEquals("https://source.test/page", headers.getString("Referer"));
        assertEquals("https://source.test", headers.getString("Origin"));
        assertEquals("sid=1", headers.getString("Cookie"));
        assertFalse(headers.has("Authorization"));
        assertFalse(headers.has("X-Other"));
        JSONArray scopes = body.getJSONArray("scopes");
        assertEquals(3, scopes.length());
        assertEquals("https://key.test/session", scopes.getJSONObject(0).getString("url"));
        assertEquals("sid=2", scopes.getJSONObject(0).getJSONObject("headers").getString("Cookie"));
        assertFalse(scopes.getJSONObject(0).has("segment"));
        assertEquals("https://example.test/hls/variant", scopes.getJSONObject(1).getString("url"));
        assertFalse(scopes.getJSONObject(1).has("segment"));
        assertTrue(scopes.getJSONObject(2).getBoolean("segment"));
        assertFalse(accessed.contains("https://unrelated.test/api"));
        assertFalse(accessed.contains("https://example.test/hls/2.ts"));
    }

    @Test public void domHintsNeverInitiateProbesOrReadCredentials() throws Exception {
        String url = "https://example.test/preload.m3u8";
        DetectedStreams.Resource hint = page.hint(url);
        assertTrue(page.classify(hint, "", ""));
        assertFalse(page.beginProbe(hint));
        assertNull(page.replacement(url, 0));
        JSONObject body = new JSONObject();
        page.attach(body, hint, "test", ignored -> { throw new AssertionError("No cookie for DOM hint"); });
        assertFalse(body.getJSONObject("headers").has("Cookie"));
        assertSame(hint, page.observe(url, Map.of("Cookie", "browser=1", "Origin", "invalid")));
        assertTrue(page.beginProbe(hint));
        page.attach(body, hint, "test", ignored -> null);
        assertEquals("browser=1", body.getJSONObject("headers").getString("Cookie"));
        assertFalse(body.getJSONObject("headers").has("Origin"));
        assertTrue(page.classify(hint, "text/html", "<html>Sign in</html>"));
        assertFalse(page.classify(hint, "", ""));
        assertTrue(page.ranked().isEmpty());
    }

    @Test public void renewalRequiresAFreshObservationAndSameAsset() {
        detected(root, master);
        int previous = page.sequence();
        detected("https://example.test/hls/other?token=new", master);
        detected("https://example.test:444/hls/channel?token=new", master);
        detected("https://example.test/hls/channel?video_id=else", master);
        detected("https://other.test/hls/channel?token=new", master);
        assertNull(page.replacement(root, previous));
        DetectedStreams.Resource fresh = detected("https://example.test:443/hls/channel?token=new", master);
        assertSame(fresh, page.replacement(root, previous));
        assertNull(page.replacement(root, page.sequence()));
        assertFalse(DetectedStreams.matches(root, "http://example.test/hls/channel"));
    }

    @Test public void groupsOnlySegmentsByDirectoryIncludingInitAndParts() throws Exception {
        DetectedStreams.Resource top = detected(root, "#EXTM3U\n"
                + "#EXT-X-SESSION-KEY:METHOD=AES-128,URI=\"key\"\n"
                + "#EXT-X-MAP:URI=\"init/start.mp4\"\n"
                + "#EXT-X-PART:DURATION=1,URI=\"chunks/1.m4s?token=old\"\n"
                + "#EXT-X-PRELOAD-HINT:TYPE=PART,URI=\"chunks/2.m4s\"\n"
                + "#EXTINF:3,\nchunks/3.m4s\n#EXTINF:3,\nchunks/4.m4s\n");
        for (String path : List.of("key", "init/start.mp4", "chunks/1.m4s?token=old", "chunks/2.m4s",
                "chunks/3.m4s", "chunks/4.m4s")) page.observe("https://example.test/hls/" + path, Map.of());
        JSONObject body = new JSONObject();
        page.attach(body, top, "ua", url -> "s=ok");
        JSONArray scopes = body.getJSONArray("scopes");
        assertEquals(3, scopes.length());
        assertFalse(scopes.getJSONObject(0).has("segment"));
        assertTrue(scopes.getJSONObject(1).getBoolean("segment"));
        assertTrue(scopes.getJSONObject(2).getBoolean("segment"));
        assertEquals("https://example.test/hls/init/start.mp4", scopes.getJSONObject(1).getString("url"));
        assertEquals("https://example.test/hls/chunks/1.m4s?token=old", scopes.getJSONObject(2).getString("url"));
    }

    @Test public void boundsProbesAndCredentialsByWireBytes() throws Exception {
        DetectedStreams.Resource top = detected(root, master);
        StringBuilder media = new StringBuilder("#EXTM3U\n");
        for (int i=0; i<128; i++) {
            String path = "dir" + (i % 20) + "/" + i + ".ts";
            DetectedStreams.Resource segment = page.observe("https://example.test/hls/" + path, Map.of());
            assertFalse(page.beginProbe(segment));
            media.append("#EXTINF:4,\n").append(path).append("\n");
        }
        media.append("#EXT-X-KEY:METHOD=AES-128,URI=\"https://keys.test/late\"\n");
        page.observe("https://keys.test/late", Map.of());
        detected("https://example.test/hls/variant", media.toString());
        JSONObject body = new JSONObject();
        page.attach(body, top, "ua", url -> "s=ok");
        JSONArray scopes = body.getJSONArray("scopes");
        assertEquals(12, scopes.length());
        assertEquals("https://keys.test/late", scopes.getJSONObject(0).getString("url"));
        assertEquals("https://example.test/hls/variant", scopes.getJSONObject(1).getString("url"));
        for (int i=2; i<12; i++) assertTrue(scopes.getJSONObject(i).getBoolean("segment"));
        page.attach(body, top, "ua", url -> "s=" + "x".repeat(7500));
        assertEquals(1, body.getJSONArray("scopes").length());
        assertTrue(body.toString().getBytes(StandardCharsets.UTF_8).length <= 16384);
        for (int i=0; i<32; i++) {
            DetectedStreams.Resource resource = page.observe("https://example.test/api/"+i, Map.of());
            assertEquals(i<16, page.beginProbe(resource));
            assertFalse(page.beginProbe(resource));
        }
        assertTrue(page.beginProbe(top));
    }
}
