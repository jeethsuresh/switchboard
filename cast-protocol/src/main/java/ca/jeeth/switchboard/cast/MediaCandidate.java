package ca.jeeth.switchboard.cast;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Shared ranking for bounded HTML media probes on the TV and Android sender. */
public final class MediaCandidate {
    public static final String HLS = "application/x-mpegURL";
    public final String mime, label;
    public final int rank;
    public final boolean hls, audioOnly;

    private MediaCandidate(String mime, String label, int rank, boolean audioOnly) {
        this.mime = mime;
        this.label = label;
        this.rank = rank;
        this.hls = HLS.equals(mime);
        this.audioOnly = audioOnly;
    }

    private static final Pattern STREAM = Pattern.compile("(?m)^#EXT-X-STREAM-INF:([^\\r\\n]*)");
    private static final Pattern CODECS = Pattern.compile("(?:^|,)\\s*CODECS=\"([^\"]+)\"");
    private static final Pattern AUDIO_CODEC = Pattern.compile("(?i)(mp4a|aac|ac-3|ec-3|opus|flac|alac|mp3)(\\..*)?");
    private static final Pattern AUDIO_PATH = Pattern.compile(".*(?:^|[/_.-])(?:audio|audioonly|audio-only)(?:[/_.-].*)?$");

    /** Unknown variant codecs must not hide a potentially playable video behind audio-only choices. */
    private static boolean allAudio(String attributes) {
        if (attributes.contains("RESOLUTION=") || attributes.contains("VIDEO=")) return false;
        Matcher codecs = CODECS.matcher(attributes);
        if (!codecs.find()) return false;
        for (String codec : codecs.group(1).split(",")) {
            if (!AUDIO_CODEC.matcher(codec.trim()).matches()) return false;
        }
        return true;
    }

    public static MediaCandidate audioPlaylist() {
        return new MediaCandidate(HLS, "HLS audio", 20, true);
    }

    public static boolean hlsMime(String value) {
        String type = value.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        return type.matches("(?:application|audio|video)/(?:vnd\\.apple\\.mpegurl|x-mpegurl|mpegurl)");
    }

    /** An empty prefix means the browser supplied metadata only. Body signatures take precedence. */
    public static MediaCandidate detect(String url, String contentType, String prefix) {
        String path;
        try { path = URI.create(MediaUrl.require(url)).getPath().toLowerCase(Locale.ROOT); }
        catch (IllegalArgumentException invalid) { return null; }
        String type = contentType == null ? "" : contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        String body = prefix == null ? "" : prefix.trim();
        if (body.startsWith("\uFEFF")) body = body.substring(1).trim();
        if (body.isEmpty() && (type.equals("text/html") || type.equals("application/json"))) return null;
        if (body.equals("#EXTM3U") || body.startsWith("#EXTM3U\n") || body.startsWith("#EXTM3U\r")
                || (body.isEmpty() && (hlsMime(type) || path.endsWith(".m3u8")))) {
            Matcher streams = STREAM.matcher(body);
            boolean master = false, audio = true;
            while (streams.find()) {
                master = true;
                audio &= allAudio(streams.group(1));
            }
            if (!master) {
                audio = AUDIO_PATH.matcher(path).matches() || body.matches("(?s).*\\n[^#\\r\\n]+\\.(?:aac|m4a|mp3)(?:\\?[^\\r\\n]*)?(?:[\\r\\n].*)?");
                if (body.contains("#EXT-X-I-FRAMES-ONLY") || body.matches("(?s).*\\n[^#\\r\\n]+\\.vtt(?:\\?[^\\r\\n]*)?(?:[\\r\\n].*)?")) return null;
            }
            if (audio) return audioPlaylist();
            return master ? new MediaCandidate(HLS, "Adaptive HLS", 100, false)
                    : new MediaCandidate(HLS, "HLS stream", 75, false);
        }
        if (body.startsWith("<MPD") || (body.startsWith("<?xml") && body.contains("<MPD"))
                || (body.isEmpty() && (type.equals("application/dash+xml") || path.endsWith(".mpd"))))
            return new MediaCandidate("application/dash+xml", "Adaptive DASH", 95, false);
        if (type.equals("text/html") || body.startsWith("<") || body.startsWith("{") || body.startsWith("[")
                || path.matches(".*\\.(m4s|cmfv|cmfa|ts|vtt|key|m3u8|mpd)") || type.equals("video/mp2t")
                || type.equals("video/iso.segment") || type.equals("audio/iso.segment")
                || path.matches(".*/(?:init|frag(?:ment)?|seg(?:ment)?|chunk|part)[-_.]?[0-9]*\\.(?:mp4|aac|m4a|webm)")) return null;
        if (type.startsWith("audio/") || path.matches(".*\\.(m4a|aac|mp3|ogg)"))
            return new MediaCandidate(type.startsWith("audio/") ? type : "", "Audio", 10, true);
        if (type.startsWith("video/") || MediaUrl.direct(url) || (prefix != null && prefix.startsWith("ftyp", 4)))
            return new MediaCandidate(type.startsWith("video/") ? type : "", "Video", 65, false);
        return null;
    }
}
