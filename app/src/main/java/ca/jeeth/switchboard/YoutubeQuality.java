package ca.jeeth.switchboard;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.NavigableMap;
import java.util.TreeMap;

/** Resolution choices use heights so they survive refreshed YouTube URLs or format IDs. */
final class YoutubeQuality {
    private YoutubeQuality() {}

    static boolean applies(JSONObject info) {
        return "Youtube".equalsIgnoreCase(info.optString("extractor_key"));
    }

    static NavigableMap<Integer, JSONObject> options(JSONObject info) {
        NavigableMap<Integer, JSONObject> choices = new TreeMap<>();
        JSONArray formats = info.optJSONArray("available_video");
        if (formats == null) return choices;
        for (int i = 0; i < formats.length(); i++) {
            JSONObject format = formats.optJSONObject(i);
            if (format != null && format.optInt("height") > 0) {
                choices.put(format.optInt("height"), format);
            }
        }
        return choices;
    }

    static JSONObject select(NavigableMap<Integer, JSONObject> choices, int requestedHeight) {
        if (requestedHeight <= 0 || choices.isEmpty()) return null;
        var match = choices.floorEntry(requestedHeight);
        return (match != null ? match : choices.firstEntry()).getValue();
    }

    static int videoIndex(JSONArray selected) {
        if (selected == null) return -1;
        for (int i = 0; i < selected.length(); i++) {
            JSONObject format = selected.optJSONObject(i);
            if (format != null && format.optInt("height") > 0) return i;
        }
        return -1;
    }
}
