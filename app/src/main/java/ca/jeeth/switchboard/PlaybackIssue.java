package ca.jeeth.switchboard;

import androidx.media3.common.PlaybackException;
import androidx.media3.datasource.HttpDataSource;
import java.io.IOException;
import java.net.SocketTimeoutException;

/** Only fixed, non-sensitive messages and codes are exposed to viewers. */
@androidx.media3.common.util.UnstableApi
final class PlaybackIssue extends IOException {
    final String code;
    final boolean retry;

    PlaybackIssue(String code, String message, boolean retry) {
        super(message);
        this.code = code;
        this.retry = retry;
    }

    static PlaybackIssue find(Throwable error) {
        for (Throwable e = error; e != null; e = e.getCause())
            if (e instanceof PlaybackIssue) return (PlaybackIssue) e;
        return null;
    }

    static PlaybackIssue http(int status, String resource) {
        if (resource.equals("key"))
            return new PlaybackIssue("key_unavailable", "The site didn't provide the AES key (HTTP " + status
                    + "). Sign in and resend the video.", true);
        if (status == 401 || status == 403)
            return new PlaybackIssue("access_denied", "The site rejected the " + resource + " request (HTTP " + status
                    + "). Sign in and resend from Switchboard Send.", true);
        if (status == 410)
            return new PlaybackIssue("link_expired", "This stream link expired. Resend the original video page.", true);
        if (status == 404)
            return new PlaybackIssue("link_missing", "The " + resource + " link is missing or expired. Resend the original page.", true);
        return new PlaybackIssue("http_error", "The " + resource + " server returned HTTP " + status + ". Try again later.",
                status >= 500 || status == 408 || status == 429);
    }

    static PlaybackIssue describe(Throwable error) {
        PlaybackIssue issue = find(error);
        if (issue != null) return issue;
        for (Throwable e = error; e != null; e = e.getCause()) {
            if (e instanceof HttpDataSource.InvalidResponseCodeException)
                return http(((HttpDataSource.InvalidResponseCodeException)e).responseCode, "media");
            if (e instanceof SocketTimeoutException) return network();
        }
        if (!(error instanceof PlaybackException)) return new PlaybackIssue("lookup_failed",
                "Could not find playable video. Open the page in Switchboard Send and choose Browse for video.", false);
        return forCode(((PlaybackException) error).errorCode);
    }

    private static PlaybackIssue network() {
        return new PlaybackIssue("connection_failed", "The stream stopped responding. Check the TV's network and try again.", true);
    }

    static PlaybackIssue forCode(int code) {
        if (code >= PlaybackException.ERROR_CODE_DRM_UNSPECIFIED && code <= PlaybackException.ERROR_CODE_DRM_LICENSE_EXPIRED)
            return new PlaybackIssue("drm_required", "This video needs a DRM license. Use the provider's TV app.", false);
        switch (code) {
            case PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED:
            case PlaybackException.ERROR_CODE_DECODER_INIT_FAILED:
            case PlaybackException.ERROR_CODE_DECODING_FAILED:
            case PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED:
            case PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES:
                return new PlaybackIssue("codec_unsupported", "The TV can't decode this format. Try another quality or audio track.", false);
            case PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED:
            case PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED:
            case PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE:
                return new PlaybackIssue("manifest_invalid", "The site returned an invalid playlist. Resend the original video page.", false);
            case PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW:
                return new PlaybackIssue("live_window", "Playback fell behind the live stream. Reopen it to return to live.", true);
            case PlaybackException.ERROR_CODE_IO_UNSPECIFIED:
            case PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED:
            case PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT:
            case PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS:
                return network();
            default:
                return new PlaybackIssue("playback_failed", "This video can't play on the TV. Try a different stream.", false);
        }
    }
}
