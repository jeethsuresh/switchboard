package ca.jeeth.switchboard;

import androidx.media3.common.PlaybackException;
import java.io.IOException;
import org.junit.Test;
import static org.junit.Assert.*;

public class HlsProtectionTest {
    @Test public void clearKeysAndAesRotationRemainPlayable() throws Exception {
        HlsProtection state = new HlsProtection();
        state.inspect("#EXTM3U\n#EXT-X-KEY:METHOD=NONE\nplain.ts\n");
        state.inspect("#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"first,key\"\nvideo.ts\n"
                + "#EXT-X-KEY:URI=\"second\",METHOD=AES-128,KEYFORMAT=\"identity\"\nvideo2.ts\n");
        assertEquals("AES-128", state.scheme());
    }

    @Test public void sessionHintsDoNotBlockClearAlternatives() throws Exception {
        HlsProtection state = new HlsProtection();
        state.inspect("#EXTM3U\n#EXT-X-SESSION-KEY:METHOD=SAMPLE-AES,KEYFORMAT=\"com.widevine\",URI=\"x\"\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=100\nclear.m3u8\n");
        assertEquals("Widevine", state.sessionHint());
        assertEquals("", state.scheme());
        state.inspect("#EXTM3U\n#EXTINF:5,\nclear.ts\n");
        assertEquals("clear", state.scheme());
    }

    @Test public void identitySampleAesAndProviderKeysHaveDifferentDiagnoses() {
        for (String format : new String[]{"identity", "com.apple.streamingkeydelivery",
                "urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed", "com.microsoft.playready", "custom"}) {
            HlsProtection state = new HlsProtection();
            PlaybackIssue issue = assertThrows(PlaybackIssue.class, () -> state.inspect(
                    "#EXTM3U\n#EXT-X-KEY:URI=\"https://example.com/key?secret=one\",METHOD=SAMPLE-AES,KEYFORMAT=\""
                            + format + "\"\n#EXTINF:1,\nsecret.ts\n"));
            assertFalse(issue.retry);
            assertFalse(issue.getMessage().contains("secret"));
            assertEquals(format.equals("identity") ? "encryption_unsupported" : "drm_required", issue.code);
            if (format.startsWith("urn:uuid")) assertEquals("Widevine", state.scheme());
            if (format.startsWith("com.apple")) assertEquals("FairPlay", state.scheme());
            assertSame(issue, PlaybackIssue.describe(new IOException("wrapped", issue)));
        }
    }

    @Test public void diagnosticCategoriesAndRetryEligibility() {
        assertEquals("link_expired", PlaybackIssue.http(410, "segment").code);
        assertEquals("access_denied", PlaybackIssue.http(403, "playlist").code);
        assertEquals("key_unavailable", PlaybackIssue.http(401, "key").code);
        assertTrue(PlaybackIssue.http(403, "key").retry);
        assertEquals("codec_unsupported", PlaybackIssue.forCode(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED).code);
        assertFalse(PlaybackIssue.forCode(PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED).retry);
        assertEquals("drm_required", PlaybackIssue.forCode(PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED).code);
    }
}
