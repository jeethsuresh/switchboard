package ca.jeeth.switchboard.cast;

import org.json.JSONObject;

import java.net.URI;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * One TV player, one current sender, at most one in-flight renewal. Only a player
 * worker waits here. HTTP workers poll or complete a challenge and return immediately.
 */
final class RenewalBroker {
    private final Participants participants;
    private Play current;

    private static final class Play {
        final String key = UUID.randomUUID().toString();
        final Participants.Session owner;
        final String playId;
        final boolean renewable;
        final URI origin;
        long lastPoll;
        Challenge challenge;

        Play(Participants.Session owner, JSONObject play) {
            this.owner = owner;
            playId = play.getString("requestId");
            renewable = play.optBoolean("renewable");
            URI media = URI.create(play.getString("url"));
            // Never retain the original signed path or query in the broker.
            origin = URI.create(media.getScheme() + "://" + media.getRawAuthority());
        }
    }

    private static final class Challenge {
        final String id = UUID.randomUUID().toString();
        final long deadline;
        long pollDeadline;
        boolean answered;
        JSONObject media;

        Challenge(long timeoutMs, long lastPoll) {
            long now = System.nanoTime();
            deadline = now + TimeUnit.MILLISECONDS.toNanos(Math.min(timeoutMs, 15_000));
            // Give a newly started or backgrounded sender one poll interval plus jitter.
            pollDeadline = lastPoll == 0 || now - lastPoll > TimeUnit.SECONDS.toNanos(8)
                    ? Math.min(deadline, now + TimeUnit.SECONDS.toNanos(5)) : deadline;
        }
    }

    RenewalBroker(Participants participants) {
        this.participants = participants;
    }

    synchronized void start(Participants.Session owner, JSONObject play) {
        clear();
        JSONObject headers = play.optJSONObject("headers");
        if (play.optBoolean("renewable") || play.has("scopes") || (headers != null && headers.length() > 0)
                || (play.optBoolean("direct") && play.has("pageUrl"))) {
            // Even a nonrenewable detected URL may have a signed path or carry browser cookies.
            current = new Play(owner, play);
            play.put("_pendingKey", current.key);
            if (current.renewable) play.put("_renewalKey", current.key);
        }
    }

    synchronized void clear() {
        current = null;
        notifyAll();
    }

    synchronized void prune() {
        if (current != null && !participants.active(current.owner)) clear();
    }

    synchronized void end(String key) {
        if (current != null && current.key.equals(key)) clear();
    }

    synchronized boolean authorized(String key) {
        prune();
        return current != null && current.key.equals(key);
    }

    synchronized boolean canRenew(String key) {
        return authorized(key) && current.renewable;
    }

    synchronized boolean matches(Participants.Session sender, String playId) {
        prune();
        return current != null && current.owner == sender && current.playId.equals(playId);
    }

    synchronized JSONObject poll(Participants.Session sender, String playId) {
        boolean active = matches(sender, playId) && current.renewable;
        JSONObject response = new JSONObject().put("active", active);
        if (active) {
            current.lastPoll = System.nanoTime();
            Challenge pending = current.challenge;
            if (pending != null && !pending.answered && current.lastPoll < pending.pollDeadline) {
                pending.pollDeadline = pending.deadline;
                response.put("renewalId", pending.id);
            }
        }
        return response;
    }

    synchronized JSONObject await(String key, long timeoutMs) throws InterruptedException {
        if (timeoutMs <= 0 || !canRenew(key) || current.challenge != null) return null;
        Play play = current;
        Challenge pending = new Challenge(timeoutMs, play.lastPoll);
        play.challenge = pending;
        try {
            while (canRenew(key) && !pending.answered) {
                long remaining = pending.pollDeadline - System.nanoTime();
                if (remaining <= 0) return null;
                // Recheck idle expiry even if the sender never reconnects.
                TimeUnit.NANOSECONDS.timedWait(this, Math.min(remaining, TimeUnit.SECONDS.toNanos(1)));
            }
            return current == play ? pending.media : null;
        } finally {
            play.challenge = null;
        }
    }

    synchronized boolean answer(Participants.Session sender, JSONObject body) {
        if (!matches(sender, PlaybackRequest.text(body, "playId", 80))) return false;
        Challenge pending = current.challenge;
        if (pending == null || pending.answered || System.nanoTime() >= pending.pollDeadline
                || !pending.id.equals(PlaybackRequest.text(body, "renewalId", 80))) return false;
        if (!body.has("declined") || !PlaybackRequest.flag(body, "declined")) {
            JSONObject media = PlaybackRequest.media(body);
            URI next = URI.create(media.getString("url"));
            if (!sameOrigin(current.origin, next)) return false;
            pending.media = media;
        }
        pending.answered = true;
        notifyAll();
        return true;
    }

    private static boolean sameOrigin(URI a, URI b) {
        return a.getScheme().equalsIgnoreCase(b.getScheme()) && a.getHost().equalsIgnoreCase(b.getHost())
                && port(a) == port(b);
    }

    private static int port(URI uri) {
        if (uri.getPort() != -1) return uri.getPort();
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }
}
