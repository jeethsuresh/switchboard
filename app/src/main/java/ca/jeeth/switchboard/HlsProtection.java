package ca.jeeth.switchboard;

import java.io.*;
import java.util.*;
import java.util.regex.*;

/** Inspect the actual playlists Media3 loads, including each rendition and live refresh. */
@androidx.media3.common.util.UnstableApi
final class HlsProtection {
    private static final Pattern ATTRIBUTE = Pattern.compile("([A-Z0-9-]+)=(?:\"([^\"]*)\"|([^,]*))");
    private volatile String scheme = "", hint = "";

    String scheme() { return scheme; }
    String sessionHint() { return hint; }

    private static String classify(String line) {
        Matcher matcher = ATTRIBUTE.matcher(line);
        String method = "", format = "identity";
        while (matcher.find()) {
            String value = matcher.group(2) != null ? matcher.group(2) : matcher.group(3).trim();
            if (matcher.group(1).equals("METHOD")) method = value;
            if (matcher.group(1).equals("KEYFORMAT")) format = value.toLowerCase(Locale.ROOT);
        }
        if (method.equals("NONE")) return "clear";
        if (format.equals("identity")) {
            if (method.equals("AES-128")) return "AES-128";
            if (method.startsWith("SAMPLE-AES")) return "SAMPLE-AES";
            return "unknown";
        }
        if (format.equals("com.apple.streamingkeydelivery")) return "FairPlay";
        if (format.equals("com.widevine") || format.equals("com.widevine.alpha") || format.equals("urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed")) return "Widevine";
        if (format.equals("com.microsoft.playready") || format.equals("urn:uuid:9a04f079-9840-4286-ab92-e65be0885f95")) return "PlayReady";
        return "DRM";
    }

    synchronized void inspect(String manifest) throws IOException {
        // SESSION-KEY is a preload hint. A master can advertise protected and clear alternatives.
        // Only reject encryption required by the selected rendition, before reading its segments.
        String required = "clear";
        boolean media = false;
        try (BufferedReader lines = new BufferedReader(new StringReader(manifest))) {
            String line;
            while ((line = lines.readLine()) != null) {
                if (line.startsWith("#EXTINF:") || line.startsWith("#EXT-X-TARGETDURATION:")) media = true;
                if (line.startsWith("#EXT-X-SESSION-KEY:")) {
                    if (hint.isEmpty()) hint = classify(line);
                } else if (line.startsWith("#EXT-X-KEY:")) {
                    String value = classify(line);
                    if (value.equals("clear")) required = "clear";
                    else if (value.equals("AES-128") || !required.equals("AES-128")) required = value;
                } else if ((!line.isEmpty() && !line.startsWith("#"))
                        || line.startsWith("#EXT-X-MAP:") || line.startsWith("#EXT-X-PART:")) {
                    observe(required);
                    // Each new key group can replace the method for the next segment.
                    required = "clear";
                }
            }
        }
        observe(required);
        if (media && scheme.isEmpty()) scheme = "clear";
    }

    private void observe(String value) throws PlaybackIssue {
        if (value.equals("clear")) return;
        scheme = value;
        if (value.equals("AES-128")) return;
        if (value.equals("SAMPLE-AES") || value.equals("unknown"))
            throw new PlaybackIssue("encryption_unsupported", value.equals("SAMPLE-AES")
                    ? "This stream uses unsupported SAMPLE-AES encryption. Choose a different stream."
                    : "The playlist uses unsupported encryption. Choose a different stream.", false);
        throw new PlaybackIssue("drm_required", "This stream requires a " + value
                + " license. Use the provider's TV app.", false);
    }
}
