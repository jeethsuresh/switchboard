package ca.jeeth.switchboard.cast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** Active sender sessions live in memory and expire after two minutes without a request. */
public final class Participants {
    public static final int LIMIT = 32;
    private static final long IDLE_MS = TimeUnit.MINUTES.toMillis(2);

    public static final class ExistingIdentity extends IllegalArgumentException {
        public ExistingIdentity() { super("This sender is already joined. Use its current token or join with a new identity."); }
    }

    /** Identity for one token lifetime, distinct even if a sender reuses a client ID. */
    static final class Session {
        final String id;
        final String requestPrefix = java.util.UUID.randomUUID() + ":";
        Session(String id) { this.id = id; }
    }

    private static final class Person {
        final Session session;
        String name;
        final String token;
        long seen;

        Person(String id, String name, String token, long seen) {
            this.session = new Session(id);
            this.name = name;
            this.token = token;
            this.seen = seen;
        }
    }

    private final Map<String, Person> people = new LinkedHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private final LongSupplier clock;
    private long revision;

    public Participants(ReceiverServer.Storage storage) {
        this(storage, () -> TimeUnit.NANOSECONDS.toMillis(System.nanoTime()));
    }

    Participants(ReceiverServer.Storage storage, LongSupplier clock) {
        this.clock = clock;
        for (String key : new String[]{"participants", "tokens"}) {
            if (!storage.get(key).isEmpty()) storage.put(key, "");
        }
    }

    private void expire(long now) {
        if (people.values().removeIf(person -> now - person.seen >= IDLE_MS)) revision++;
    }

    public synchronized long revision() {
        expire(clock.getAsLong());
        return revision;
    }

    public String authenticate(String auth) {
        Session session = authenticateSession(auth);
        return session == null ? null : session.id;
    }

    synchronized boolean active(Session session) {
        expire(clock.getAsLong());
        Person person = session == null ? null : people.get(session.id);
        return person != null && person.session == session;
    }

    synchronized Session authenticateSession(String auth) {
        long now = clock.getAsLong();
        expire(now);
        if (auth == null || !auth.startsWith("Bearer ")) return null;
        byte[] token = auth.substring(7).getBytes(StandardCharsets.UTF_8);
        for (Map.Entry<String, Person> entry : people.entrySet()) {
            Person person = entry.getValue();
            if (MessageDigest.isEqual(person.token.getBytes(StandardCharsets.UTF_8), token)) {
                person.seen = now;
                return person.session;
            }
        }
        return null;
    }

    public synchronized JSONObject join(JSONObject request, String authenticated) {
        String id = request.getString("clientId");
        String name = request.optString("name", "Guest").trim().replaceAll("\\s+", " ");
        if (!id.matches("[a-zA-Z0-9-]{8,80}")) throw new IllegalArgumentException("Invalid browser identity");
        if (name.isEmpty() || name.length() > 40 || name.matches("(?s).*\\p{Cc}.*")) {
            throw new IllegalArgumentException("Choose a name from 1 to 40 characters");
        }
        long now = clock.getAsLong();
        expire(now);
        Person person = people.get(id);
        if (person != null && !id.equals(authenticated)) throw new ExistingIdentity();
        if (person == null) {
            if (people.size() >= LIMIT) throw new IllegalArgumentException("The TV has 32 active participants.");
            byte[] bytes = new byte[32];
            random.nextBytes(bytes);
            person = new Person(id, name, Base64.getUrlEncoder().withoutPadding().encodeToString(bytes), now);
            people.put(id, person);
        }
        person.name = name;
        person.seen = now;
        revision++;
        return new JSONObject().put("participantId", id).put("name", name).put("token", person.token);
    }

    public synchronized String name(String id) {
        Person person = people.get(id);
        return person == null ? "Guest" : person.name;
    }

    public synchronized JSONObject snapshot(String self) {
        expire(clock.getAsLong());
        JSONArray list = new JSONArray();
        for (Map.Entry<String, Person> entry : people.entrySet()) {
            list.put(new JSONObject().put("id", entry.getKey()).put("name", entry.getValue().name).put("active", true));
        }
        JSONObject out = new JSONObject().put("participants", list);
        if (self != null && people.containsKey(self)) {
            out.put("self", new JSONObject().put("id", self).put("name", name(self)).put("needsName", false));
        }
        return out;
    }

    public synchronized void remove(String id) {
        if (people.remove(id) != null) revision++;
    }

    public synchronized void clear() {
        if (!people.isEmpty()) {
            people.clear();
            revision++;
        }
    }
}
