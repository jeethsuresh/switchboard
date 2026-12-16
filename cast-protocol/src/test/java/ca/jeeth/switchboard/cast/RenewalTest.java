package ca.jeeth.switchboard.cast;

import fi.iki.elonen.NanoHTTPD;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.*;

public class RenewalTest {
    private static final String POLL = "/v1/renewal?playId=first";
    private final HttpClient http = HttpClient.newHttpClient();
    private final List<JSONObject> commands = Collections.synchronizedList(new ArrayList<>());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Map<String, String> saved = new HashMap<>();
    private final ReceiverServer.Storage storage = new ReceiverServer.Storage() {
        public String get(String key) { return saved.getOrDefault(key, ""); }
        public void put(String key, String value) { saved.put(key, value); }
    };
    private final AtomicLong sessionChanges = new AtomicLong();
    private final ReceiverServer server = new ReceiverServer(0, storage, new ReceiverServer.Commands() {
        public void accept(JSONObject request) { commands.add(request); }
        public void sessionsChanged() { sessionChanges.incrementAndGet(); }
        public JSONObject status() { return new JSONObject().put("state", "waiting"); }
    });
    private String base, owner, peer;

    @Before public void start() throws Exception {
        server.setTempFileManagerFactory(() -> new NanoHTTPD.TempFileManager() {
            public void clear() {}
            public NanoHTTPD.TempFile createTempFile(String filename) {
                throw new AssertionError("Session data must remain in memory");
            }
        });
        server.start(2000, true);
        base = "http://127.0.0.1:" + server.getListeningPort();
        owner = join("alice-sender");
        peer = join("other-sender");
    }

    @After public void stop() {
        server.stop();
        worker.shutdownNow();
    }

    private JSONObject call(int expected, String token, String path, JSONObject body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(5));
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (body != null) request.header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()));
        HttpResponse<String> result = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(result.body(), expected, result.statusCode());
        assertFalse(result.body().contains("private-value"));
        assertFalse(result.body().contains("_renewalKey"));
        assertFalse(result.body().contains("_pendingKey"));
        return new JSONObject(result.body());
    }

    private String join(String id) throws Exception {
        return call(200, null, "/v1/join", new JSONObject().put("clientId", id)).getString("token");
    }

    private JSONObject play() {
        return new JSONObject().put("requestId", "first").put("url", "https://cdn.example/hls?exp=private-value")
                .put("pageUrl", "https://site.example/watch").put("mime", "application/x-mpegURL")
                .put("direct", true).put("renewable", true).put("headers", new JSONObject().put("cookie", "a=private-value"))
                .put("scopes", new JSONArray().put(new JSONObject().put("url", "https://keys.example/key")
                        .put("headers", new JSONObject().put("Origin", "https://site.example").put("Cookie", "b=private-value"))));
    }

    private String begin() throws Exception {
        call(202, owner, "/v1/play", play().put("_renewalKey", "forged").put("_refresh", true)
                .put("senderId", "other-sender").put("_videoHeight", 720));
        JSONObject accepted = commands.get(0);
        String key = accepted.getString("_renewalKey");
        assertNotEquals("forged", key);
        assertFalse(accepted.has("_refresh"));
        assertFalse(accepted.has("_videoHeight"));
        assertEquals("alice-sender", accepted.getString("senderId"));
        assertEquals("a=private-value", accepted.getJSONObject("headers").getString("Cookie"));
        assertTrue(server.canRenew(key));
        assertFalse(server.canRenew("first"));
        assertTrue(call(200, owner, POLL, null).getBoolean("active"));
        return key;
    }

    private String challenge() throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        do {
            JSONObject poll = call(200, owner, POLL, null);
            if (poll.has("renewalId")) return poll.getString("renewalId");
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("No active renewal challenge");
    }

    private JSONObject answer(String nonce) {
        return play().put("playId", "first").put("renewalId", nonce).put("url", "https://CDN.example:443/hls?exp=fresh")
                .put("_refresh", true).put("senderId", "somebody-else").put("pageUrl", "https://unrelated.example/");
    }

    @Test public void authenticatedSingleUseChallengeDeliversOnlyFreshMediaToThePlayer() throws Exception {
        String key = begin();
        Future<JSONObject> pending = worker.submit(() -> server.awaitRenewal(key, 10000));
        String nonce = challenge();
        assertEquals(nonce, challenge());
        assertNull(server.awaitRenewal(key, 100));
        call(401, null, POLL, null);
        call(401, null, "/v1/renewal", answer(nonce));
        call(400, owner, "/v1/renewal", null);
        call(400, owner, POLL + "&playId=first", null);
        assertFalse(call(200, peer, POLL, null).getBoolean("active"));
        assertFalse(call(200, owner, "/v1/renewal?playId=second", null).getBoolean("active"));
        call(409, peer, "/v1/renewal", answer(nonce));
        call(409, owner, "/v1/renewal", answer("wrong"));
        call(409, owner, "/v1/renewal", answer(nonce).put("playId", "second"));
        for (String other : new String[]{"http://cdn.example/v", "https://cdn.example:444/v", "https://cdn.example.evil/v"}) {
            call(409, owner, "/v1/renewal", answer(nonce).put("url", other));
        }
        call(400, owner, "/v1/renewal", answer(nonce).put("headers", new JSONObject().put("Host", "private-value")));
        call(400, owner, "/v1/renewal", answer(nonce).put("scopes", "private-value"));
        // Retrying the same play while the TV waits must not displace its challenge.
        call(202, owner, "/v1/play", play());
        assertEquals(1, commands.size());
        assertEquals(nonce, challenge());
        call(200, owner, "/v1/renewal", answer(nonce));
        JSONObject media = pending.get(2, TimeUnit.SECONDS);
        assertEquals(4, media.length());
        assertTrue(media.getString("url").endsWith("exp=fresh"));
        assertEquals("application/x-mpegURL", media.getString("mime"));
        assertEquals("a=private-value", media.getJSONObject("headers").getString("Cookie"));
        assertEquals("b=private-value", media.getJSONArray("scopes").getJSONObject(0).getJSONObject("headers").getString("Cookie"));
        call(409, owner, "/v1/renewal", answer(nonce));
        assertFalse(call(200, owner, POLL, null).has("renewalId"));
        assertFalse(call(200, peer, "/v1/session", null).toString().contains(nonce));
        assertFalse(saved.toString().contains("private-value"));
        Future<JSONObject> again = worker.submit(() -> server.awaitRenewal(key, 10000));
        String second = challenge();
        assertNotEquals(nonce, second);
        call(409, owner, "/v1/renewal", answer(nonce));
        call(200, owner, "/v1/renewal", new JSONObject().put("playId", "first").put("renewalId", second).put("declined", true));
        assertNull(again.get(2, TimeUnit.SECONDS));
    }

    @Test public void replacementAndStopCancelWaitersEvenWhenRequestIdsCollide() throws Exception {
        String key = begin();
        Future<JSONObject> pending = worker.submit(() -> server.awaitRenewal(key, 10000));
        String nonce = challenge();
        call(202, peer, "/v1/play", play());
        assertNull(pending.get(2, TimeUnit.SECONDS));
        assertEquals(2, commands.size());
        String replacement = commands.get(1).getString("_renewalKey");
        assertNotEquals(key, replacement);
        server.endRenewal(key);
        call(409, owner, "/v1/renewal", answer(nonce));
        assertFalse(call(200, owner, POLL, null).getBoolean("active"));
        assertTrue(call(200, peer, POLL, null).getBoolean("active"));
        assertTrue(server.canRenew(replacement));
        call(202, peer, "/v1/control", new JSONObject().put("requestId", "first").put("command", "stop"));
        assertFalse(server.canRenew(replacement));
        assertFalse(call(200, peer, POLL, null).getBoolean("active"));
    }

    @Test public void selectingAQueuedItemEndsOnlyThePreviousPlay() throws Exception {
        String key = begin();
        JSONObject queue = call(200, peer, "/v1/queue", new JSONObject().put("command", "add")
                .put("requestId", "enqueue").put("url", "https://site.example/another"));
        assertTrue(server.canRenew(key));
        Future<JSONObject> pending = worker.submit(() -> server.awaitRenewal(key, 10000));
        String nonce = challenge();
        call(200, peer, "/v1/queue", new JSONObject().put("command", "play").put("requestId", "play-now")
                .put("id", queue.getJSONArray("items").getJSONObject(0).getString("id"))
                .put("revision", queue.getLong("revision")));
        assertNull(pending.get(2, TimeUnit.SECONDS));
        assertFalse(server.canRenew(key));
        call(409, owner, "/v1/renewal", answer(nonce));
        assertFalse(saved.toString().contains("private-value"));
    }

    @Test public void leavingAndRejoiningCannotRecoverAnOldChallenge() throws Exception {
        String key = begin();
        Future<JSONObject> pending = worker.submit(() -> server.awaitRenewal(key, 10000));
        String nonce = challenge();
        call(200, owner, "/v1/participants", new JSONObject().put("command", "leave"));
        assertNull(pending.get(2, TimeUnit.SECONDS));
        call(401, owner, POLL, null);
        owner = join("alice-sender");
        assertFalse(call(200, owner, POLL, null).getBoolean("active"));
        call(409, owner, "/v1/renewal", answer(nonce));
        call(202, owner, "/v1/play", play());
        assertEquals(2, commands.size());
        String fresh = commands.get(1).getString("_renewalKey");
        assertTrue(server.canRenew(fresh));
        server.removeParticipant("alice-sender");
        assertFalse(server.canRenew(fresh));
    }

    @Test public void pendingCredentialsCannotOutliveTheSendingSessionOrBeReplayedOnRejoin() throws Exception {
        begin();
        JSONObject renewable = commands.get(0);
        assertTrue(server.canDispatch(renewable));
        call(200, owner, "/v1/participants", new JSONObject().put("command", "leave"));
        owner = join("alice-sender");
        assertFalse(server.canDispatch(renewable));
        assertEquals(1, sessionChanges.get());

        JSONObject direct = play().put("renewable", false).put("_pendingKey", "forged");
        direct.remove("pageUrl");
        direct.remove("scopes");
        call(202, owner, "/v1/play", direct);
        JSONObject unplayed = commands.get(1);
        assertNotEquals("forged", unplayed.getString("_pendingKey"));
        assertFalse(unplayed.has("_renewalKey"));
        assertFalse(call(200, owner, POLL, null).getBoolean("active"));
        assertTrue(server.canDispatch(unplayed));
        server.removeParticipant("other-sender");
        assertTrue(server.canDispatch(unplayed));
        server.removeParticipant("alice-sender");
        assertFalse(server.canDispatch(unplayed));
        assertEquals(3, sessionChanges.get());

        owner = join("alice-sender");
        JSONObject scoped = play().put("renewable", false);
        scoped.remove("headers");
        scoped.remove("pageUrl");
        call(202, owner, "/v1/play", scoped);
        JSONObject pending = commands.get(2);
        assertTrue(server.canDispatch(pending));
        server.revoke();
        assertFalse(server.canDispatch(pending));
        assertTrue(server.canDispatch(new JSONObject().put("command", "queue-added")));
        assertEquals(4, sessionChanges.get());
    }

    @Test public void pendingMediaTimeoutCannotCancelAReplacementOrBlockOrdinaryCommands() throws Exception {
        call(202, owner, "/v1/play", play().put("renewable", false));
        JSONObject pending = commands.get(0);
        assertTrue(server.canDispatch(pending));
        call(202, peer, "/v1/play", play());
        JSONObject current = commands.get(1);
        assertFalse(server.canDispatch(pending));
        server.endRenewal(pending.getString("_pendingKey"));
        assertTrue(server.canDispatch(current));
        server.endRenewal(current.getString("_pendingKey"));
        assertFalse(server.canDispatch(current));
        assertFalse(call(200, peer, POLL, null).getBoolean("active"));
        call(202, peer, "/v1/play", new JSONObject().put("url", "https://media.example/movie")
                .put("requestId", "standard").put("headers", new JSONObject()));
        server.revoke();
        assertTrue(server.canDispatch(commands.get(2)));
    }

    @Test public void expiryUsesSessionIdentityWithoutExtendingTheTokenLifetime() throws Exception {
        AtomicLong now = new AtomicLong();
        Participants people = new Participants(storage, now::get);
        RenewalBroker broker = new RenewalBroker(people);
        JSONObject profile = new JSONObject().put("clientId", "fixture-owner");
        String token = people.join(profile, null).getString("token");
        Participants.Session sender = people.authenticateSession("Bearer " + token);
        JSONObject request = play();
        broker.start(sender, request);
        String key = request.getString("_renewalKey");
        now.set(119999);
        assertTrue(broker.canRenew(key));
        now.set(120000);
        String fresh = people.join(profile, null).getString("token");
        assertFalse(broker.matches(people.authenticateSession("Bearer " + fresh), "first"));
        assertFalse(broker.canRenew(key));
        assertFalse(broker.authorized(request.getString("_pendingKey")));
        JSONObject direct = play().put("renewable", false);
        broker.start(people.authenticateSession("Bearer " + fresh), direct);
        assertTrue(broker.authorized(direct.getString("_pendingKey")));
        now.addAndGet(120000);
        assertFalse(broker.authorized(direct.getString("_pendingKey")));
    }

    @Test public void timeoutInterruptionAndShutdownDiscardInFlightResponses() throws Exception {
        String key = begin();
        assertNull(server.awaitRenewal(key, 10));
        assertFalse(call(200, owner, POLL, null).has("renewalId"));
        Future<JSONObject> cancelled = worker.submit(() -> server.awaitRenewal(key, 10000));
        String nonce = challenge();
        assertTrue(cancelled.cancel(true));
        worker.submit(() -> {}).get(2, TimeUnit.SECONDS);
        call(409, owner, "/v1/renewal", answer(nonce));
        Future<JSONObject> next = worker.submit(() -> server.awaitRenewal(key, 10000));
        assertNotEquals(nonce, challenge());
        server.stop();
        assertNull(next.get(2, TimeUnit.SECONDS));
    }

    @Test public void largeCredentialsStayInMemoryAndOnlyAllowedFieldsReachThePlayer() throws Exception {
        String cookie = "id=private-value" + "x".repeat(4500);
        call(202, owner, "/v1/play", play().put("headers", new JSONObject().put("Cookie", cookie)));
        assertEquals(cookie, commands.get(0).getJSONObject("headers").getString("Cookie"));
        call(202, owner, "/v1/control", play().put("requestId", "pause").put("command", "pause")
                .put("_renewalKey", "forged"));
        assertEquals(2, commands.get(1).length());
        assertFalse(commands.get(1).has("_renewalKey"));
        assertFalse(commands.get(1).has("headers"));
        assertFalse(saved.toString().contains("private-value"));
    }

    @Test public void malformedSessionFieldsCannotReplaceOrPersistExistingCredentials() throws Exception {
        String key = begin();
        JSONArray tooMany = new JSONArray();
        for (int i = 0; i < 13; i++) tooMany.put(play().getJSONArray("scopes").getJSONObject(0));
        for (JSONObject invalid : new JSONObject[]{
                play().put("direct", false), play().put("headers", "private-value"),
                play().put("renewable", "true"), play().put("pageUrl", JSONObject.NULL),
                play().put("mime", "application/x-mpegURL\nprivate-value"),
                play().put("headers", new JSONObject().put("cookie", "private-value").put("Cookie", "conflicting")),
                play().put("headers", new JSONObject().put("Cookie", 123)),
                play().put("headers", new JSONObject().put("Cookie", "a=private-value\u0000")),
                play().put("headers", new JSONObject().put("Origin", "https://site.example/private-value")),
                play().put("scopes", tooMany), play().put("scopes", new JSONArray().put("private-value")),
                play().put("scopes", new JSONArray().put(new JSONObject().put("url", "file:///private-value").put("headers", new JSONObject()))),
                play().put("scopes", new JSONArray().put(new JSONObject().put("url", "https://keys.example/key")
                        .put("headers", new JSONObject().put("Cookie", "a=private-value\r\nHost: bad"))))
        }) call(400, owner, "/v1/play", invalid.put("requestId", "bad"));
        for (String path : new String[]{"/v1/queue", "/v1/playlists"}) {
            call(400, owner, path, play().put("requestId", "add").put("command", "add"));
        }
        assertEquals(1, commands.size());
        assertTrue(server.canRenew(key));
        assertFalse(saved.toString().contains("private-value"));
        call(202, owner, "/v1/play", new JSONObject().put("requestId", "plain")
                .put("url", "https://site.example/video.mp4").put("_renewalKey", "forged"));
        assertFalse(server.canRenew(key));
        assertFalse(commands.get(1).has("_renewalKey"));
    }
}
