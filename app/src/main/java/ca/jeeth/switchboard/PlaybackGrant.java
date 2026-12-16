package ca.jeeth.switchboard;

import org.json.JSONObject;

/** A fresh grant replaces the entire media context. Optional fields must never survive a rotation. */
final class PlaybackGrant {
    static JsonBody replace(JSONObject previous, JSONObject fresh) {
        JsonBody request = new JsonBody(previous);
        for (String name : new String[]{"headers", "scopes", "mime"}) request.remove(name);
        if (fresh == null) {
            request.put("url", previous.optString("pageUrl")).put("direct", false);
        } else {
            request.put("url", fresh.optString("url")).put("direct", true);
            for (String name : new String[]{"headers", "scopes", "mime"})
                if (fresh.has(name)) request.put(name, fresh.opt(name));
        }
        return request;
    }

    private PlaybackGrant() {}
}
