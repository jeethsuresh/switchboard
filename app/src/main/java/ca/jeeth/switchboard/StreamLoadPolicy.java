package ca.jeeth.switchboard;

import androidx.media3.common.C;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy;

/** Expired grants need resolution, not repeated requests to the same signed segment. */
@androidx.media3.common.util.UnstableApi
final class StreamLoadPolicy extends DefaultLoadErrorHandlingPolicy {
    static boolean expired(Throwable error){for(Throwable e=error;e!=null;e=e.getCause())if(e instanceof HttpDataSource.InvalidResponseCodeException){int code=((HttpDataSource.InvalidResponseCodeException)e).responseCode;if(code==401||code==403||code==404||code==410)return true;}return false;}
    @Override public long getRetryDelayMsFor(LoadErrorInfo info){return PlaybackIssue.find(info.exception)!=null||expired(info.exception)?C.TIME_UNSET:super.getRetryDelayMsFor(info);}
}
