package ca.jeeth.switchboard.cast;

import org.junit.Test;
import static org.junit.Assert.*;

public class MediaCandidateTest {
    private MediaCandidate detect(String path, String mime, String prefix) {
        return MediaCandidate.detect("https://media.example.com/" + path, mime, prefix);
    }

    @Test public void signatureAndMimeAreIndependentOfUrlSuffix() {
        assertTrue(detect("stream?sig=one","Application/Vnd.Apple.MpegURL; charset=UTF-8", "").hls);
        assertTrue(detect("stream","audio/x-mpegurl","").hls);
        assertTrue(detect("playlist","application/octet-stream","\uFEFF#EXTM3U\r\n#EXTINF:4,\r\n1.ts").hls);
        assertNull(detect("stale.m3u8","text/html","<html>login</html>"));
        assertNull(detect("error.m3u8","application/json",""));
        assertNull(detect("fake","text/plain","#EXTM3UX"));
    }

    @Test public void mixedMasterOutranksVariantsAndAudio() {
        String hls = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=100,CODECS=\"mp4a.40.2\"\naudio.m3u8\n";
        MediaCandidate audio = detect("a", "", hls);
        MediaCandidate video = detect("v", "", hls + "#EXT-X-STREAM-INF:RESOLUTION=320x240,BANDWIDTH=200\nv.m3u8");
        MediaCandidate single = detect("other", "", "#EXTM3U\n#EXTINF:3,\n1.ts");
        assertTrue(audio.audioOnly);
        assertFalse(video.audioOnly);
        assertTrue(video.rank > single.rank && single.rank > audio.rank);
        assertTrue(detect("audio/en.m3u8", "", "").audioOnly);
        assertTrue(detect("clip", "", "#EXTM3U\n#EXTINF:3,\nclip.aac?x=1").audioOnly);
        assertFalse(detect("v.mp4", "video/mp4", "").audioOnly);
    }

    @Test public void fragmentsAndSubtitlePlaylistsAreNotChoices() {
        for (String path : new String[]{"clip.ts", "clip.m4s", "init.mp4", "seg-1.mp4", "chunk20.aac", "foo.vtt"})
            assertNull(path, detect(path, "video/mp4", ""));
        assertNull(detect("raw", "video/iso.segment", ""));
        assertNull(detect("cc", "", "#EXTM3U\n#EXTINF:5,\ncc.vtt"));
        assertNull(detect("iframe.m3u8", "", "#EXTM3U\n#EXT-X-I-FRAMES-ONLY\n000.ts"));
    }
}
