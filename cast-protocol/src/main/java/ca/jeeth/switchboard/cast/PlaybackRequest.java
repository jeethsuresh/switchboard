package ca.jeeth.switchboard.cast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URI;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;

/** Whitelist the wire format. Never pass resolver flags or TV-owned IDs from a sender. */
final class PlaybackRequest {
    private static final List<String> ALLOWED = Arrays.asList("User-Agent", "Referer", "Origin", "Cookie");

    static JSONObject play(JSONObject body, String requestId) {
        JSONObject play = media(body).put("requestId", requestId).put("command", "play");
        for (String key : new String[]{"direct", "sponsorBlock", "renewable"}) {
            if (body.has(key)) play.put(key, flag(body, key));
        }
        if (body.has("pageUrl")) play.put("pageUrl", url(body, "pageUrl"));
        if (body.has("title")) play.put("title", text(body, "title", 200));
        if (play.optBoolean("renewable") && (!play.optBoolean("direct") || !play.has("pageUrl")
                || !requestId.matches("[a-zA-Z0-9._-]{1,80}"))) throw invalid();
        if (!play.optBoolean("direct") && !MediaUrl.direct(play.getString("url"))
                && (play.has("scopes") || (play.has("headers") && play.getJSONObject("headers").length() > 0))) {
            throw invalid();
        }
        return play;
    }

    static JSONObject media(JSONObject body) {
        JSONObject result = new JSONObject().put("url", url(body, "url"));
        if (body.has("mime")) {
            String mime = text(body, "mime", 128);
            if (!mime.isEmpty() && !mime.matches("[a-zA-Z0-9.+_-]+/[a-zA-Z0-9.+_-]+")) throw invalid();
            result.put("mime", mime);
        }
        if (body.has("headers")) result.put("headers", headers(body.getJSONObject("headers")));
        if (body.has("scopes")) {
            JSONArray scopes = body.getJSONArray("scopes"), clean = new JSONArray();
            if (scopes.length() > 12) throw invalid();
            for (int i = 0; i < scopes.length(); i++) {
                JSONObject scope = scopes.getJSONObject(i);
                JSONObject entry = new JSONObject().put("url", url(scope, "url"))
                        .put("headers", headers(scope.getJSONObject("headers")));
                if (scope.has("segment")) entry.put("segment", flag(scope, "segment"));
                clean.put(entry);
            }
            result.put("scopes", clean);
        }
        return result;
    }

    private static JSONObject headers(JSONObject supplied) {
        if (supplied.length() > ALLOWED.size()) throw invalid();
        JSONObject clean = new JSONObject();
        for (Iterator<String> it = supplied.keys(); it.hasNext();) {
            String key = it.next(), name = null;
            for (String candidate : ALLOWED) if (candidate.equalsIgnoreCase(key)) name = candidate;
            if (name == null || clean.has(name)) throw invalid();
            String value = text(supplied, key, 8192);
            if (name.equals("Referer")) value = MediaUrl.require(value);
            if (name.equals("Origin") && !value.equals("null")) {
                URI origin = URI.create(MediaUrl.require(value));
                if (!origin.getRawPath().isEmpty() || origin.getRawQuery() != null
                        || origin.getRawFragment() != null) throw invalid();
            }
            clean.put(name, value);
        }
        return clean;
    }

    private static String url(JSONObject body, String key) {
        String value = MediaUrl.require(text(body, key, 8192));
        int port = URI.create(value).getPort();
        if (port == 0 || port > 65535) throw invalid();
        return value;
    }

    static String text(JSONObject body, String key, int max) {
        Object value = body.get(key);
        if (!(value instanceof String)) throw invalid();
        String text = (String) value;
        if (text.length() > max || text.chars().anyMatch(Character::isISOControl)) throw invalid();
        return text;
    }

    static boolean flag(JSONObject body, String key) {
        Object value = body.get(key);
        if (!(value instanceof Boolean)) throw invalid();
        return (Boolean) value;
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid media request");
    }

    private PlaybackRequest() {}
}
