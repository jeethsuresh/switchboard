package ca.jeeth.switchboard;

import androidx.media3.common.C;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.okhttp.OkHttpDataSource;
import androidx.media3.exoplayer.hls.HlsDataSourceFactory;
import java.io.IOException;
import okhttp3.*;

/** Keep the same credential context across tracks and identify key failures before decoding. */
@androidx.media3.common.util.UnstableApi
final class HlsRequests implements HlsDataSourceFactory {
    private final OkHttpDataSource.Factory manifests, keys, media;

    HlsRequests(OkHttpClient client) {
        manifests = factory(client, "playlist");
        keys = factory(client, "key");
        media = factory(client, "segment");
    }

    private static OkHttpDataSource.Factory factory(OkHttpClient client, String resource) {
        return new OkHttpDataSource.Factory(client.newBuilder()
                .addInterceptor(chain -> checked(chain, resource)).build());
    }

    static Response checked(Interceptor.Chain chain, String resource) throws IOException {
        boolean key = resource.equals("key");
        PlaybackSession.Resource role = key ? PlaybackSession.Resource.KEY
                : resource.equals("segment") ? PlaybackSession.Resource.SEGMENT : PlaybackSession.Resource.PLAYLIST;
        Response result = null;
        try {
            result = chain.proceed(chain.request().newBuilder().tag(PlaybackSession.Resource.class, role).build());
            int status = result.code();
            if (!result.isSuccessful() && (key || status == 401 || status == 403 || status == 410))
                throw PlaybackIssue.http(status, resource);
            if (key && result.peekBody(17).contentLength() != 16)
                throw new PlaybackIssue("key_invalid", "The site returned an invalid AES key. Sign in and resend the video.", true);
            return result;
        } catch (IOException failure) {
            if (result != null) result.close();
            if (!key || failure instanceof PlaybackIssue) throw failure;
            throw new PlaybackIssue("key_unavailable", "The TV couldn't load the AES key. Check the connection and resend.", true);
        }
    }

    @Override public DataSource createDataSource(int dataType) {
        if (dataType == C.DATA_TYPE_DRM) return keys.createDataSource();
        if (dataType == C.DATA_TYPE_MANIFEST) return manifests.createDataSource();
        return media.createDataSource();
    }
}
