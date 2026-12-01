package ca.jeeth.switchboard;

import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.datasource.*;
import java.io.IOException;
import java.util.*;

/** Present a continuous seekable file while fetching finite CDN byte ranges. */
@androidx.media3.common.util.UnstableApi
final class YoutubeRangeDataSource implements DataSource {
    private final DataSource upstream;
    private final long size,chunkSize;
    private DataSpec request;
    private long remaining,offset,chunkRemaining;
    private boolean connected,bypass;
    private String mediaUrl;
    YoutubeRangeDataSource(DataSource upstream,long size,long chunkSize){
        if(size<0||chunkSize<=0)throw new IllegalArgumentException();
        this.upstream=upstream;this.size=size;this.chunkSize=chunkSize;
    }
    YoutubeRangeDataSource(DataSource upstream,long size,long chunkSize,String mediaUrl){this(upstream,size,chunkSize);this.mediaUrl=mediaUrl;}
    public void addTransferListener(TransferListener listener){upstream.addTransferListener(listener);}
    public long open(DataSpec spec)throws IOException{
        request=spec;offset=0;chunkRemaining=0;
        bypass=mediaUrl!=null&&!mediaUrl.equals(spec.uri.toString());
        if(bypass){connected=true;return upstream.open(spec);}
        if(spec.position>size)throw new DataSourceException(androidx.media3.common.PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE);
        remaining=spec.length==C.LENGTH_UNSET?size-spec.position:Math.min(spec.length,size-spec.position);
        if(remaining>0)openChunk();
        // The extractor needs the WHOLE remaining file length, not the first HTTP chunk's length.
        return remaining;
    }
    private void openChunk()throws IOException{
        chunkRemaining=Math.min(chunkSize,remaining);
        try{upstream.open(request.subrange(offset,chunkRemaining));connected=true;}
        catch(IOException e){try{upstream.close();}catch(IOException ignored){}throw e;}
    }
    public int read(byte[] buffer,int start,int length)throws IOException{
        if(bypass)return upstream.read(buffer,start,length);
        if(length==0)return 0;
        if(remaining==0)return C.RESULT_END_OF_INPUT;
        if(chunkRemaining==0){upstream.close();connected=false;openChunk();}
        int read=upstream.read(buffer,start,(int)Math.min(length,chunkRemaining));
        if(read==C.RESULT_END_OF_INPUT)throw new java.io.EOFException("Media range ended before its declared length");
        offset+=read;remaining-=read;chunkRemaining-=read;return read;
    }
    public Uri getUri(){return request==null?null:connected?upstream.getUri():request.uri;}
    public Map<String,List<String>> getResponseHeaders(){return upstream.getResponseHeaders();}
    public void close()throws IOException{try{if(connected)upstream.close();}finally{connected=false;request=null;remaining=0;chunkRemaining=0;}}
}
