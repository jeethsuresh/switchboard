package ca.jeeth.switchboard;

import androidx.media3.exoplayer.hls.playlist.*;
import androidx.media3.exoplayer.upstream.ParsingLoadable;
import ca.jeeth.switchboard.cast.TwitchAdFilter;
import java.io.*;
import java.nio.charset.StandardCharsets;

/** Inspect the same bytes the player will parse, without a duplicate manifest fetch. */
@androidx.media3.common.util.UnstableApi
final class StreamPlaylistParser implements HlsPlaylistParserFactory {
    private final HlsPlaylistParserFactory delegate = new DefaultHlsPlaylistParserFactory();
    private final HlsProtection protection;
    private final boolean twitch;

    StreamPlaylistParser(HlsProtection protection, boolean twitch) {
        this.protection = protection;
        this.twitch = twitch;
    }

    public ParsingLoadable.Parser<HlsPlaylist> createPlaylistParser() {
        return wrap(delegate.createPlaylistParser());
    }

    public ParsingLoadable.Parser<HlsPlaylist> createPlaylistParser(HlsMultivariantPlaylist master, HlsMediaPlaylist previous) {
        return wrap(delegate.createPlaylistParser(master, previous));
    }

    private ParsingLoadable.Parser<HlsPlaylist> wrap(ParsingLoadable.Parser<HlsPlaylist> parser) {
        return (uri, input) -> {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = input.read(buffer)) != -1) {
                if (bytes.size() + n > 4 * 1024 * 1024)
                    throw new PlaybackIssue("manifest_too_large", "This playlist is too large. Try a shorter stream.", false);
                bytes.write(buffer, 0, n);
            }
            String manifest = bytes.toString("UTF-8");
            protection.inspect(manifest);
            if (twitch) manifest = TwitchAdFilter.filter(manifest);
            return parser.parse(uri, new ByteArrayInputStream(manifest.getBytes(StandardCharsets.UTF_8)));
        };
    }
}
