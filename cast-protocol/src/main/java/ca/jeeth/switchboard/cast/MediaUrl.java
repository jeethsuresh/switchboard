package ca.jeeth.switchboard.cast;

import java.net.URI;
import java.util.Locale;

/** Only network media is accepted. Never pass sender-controlled options to a shell. */
public final class MediaUrl {
    public static String require(String value) {
        if (value == null || value.length() > 8192 || value.chars().anyMatch(c -> c < 32))
            throw new IllegalArgumentException("Enter an HTTP or HTTPS video URL");
        try {
            URI uri = new URI(value.trim());
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null || uri.getUserInfo() != null)
                throw new IllegalArgumentException();
            return uri.toASCIIString();
        } catch (Exception e) { throw new IllegalArgumentException("Enter an HTTP or HTTPS video URL"); }
    }
    public static boolean direct(String url) {
        String path = URI.create(require(url)).getPath().toLowerCase(Locale.ROOT);
        return path.matches(".*\\.(mp4|m4v|webm|mkv|mov|mp3|m4a|aac|ogg|flv|m3u8|mpd)$");
    }
    public static String mime(String url) {
        String path = URI.create(require(url)).getPath().toLowerCase(Locale.ROOT);
        return path.endsWith(".m3u8") ? "application/x-mpegURL" : path.endsWith(".mpd") ? "application/dash+xml" : "";
    }
    private MediaUrl() {}
}
