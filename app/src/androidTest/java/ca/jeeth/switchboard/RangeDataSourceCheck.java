package ca.jeeth.switchboard;

import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.datasource.*;
import fi.iki.elonen.NanoHTTPD;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.io.*;

/** CDN fixture rejects unbounded requests; checks bytes across chunks, seeks, EOF and close. */
@androidx.annotation.OptIn(markerClass=androidx.media3.common.util.UnstableApi.class)
final class RangeDataSourceCheck {
    static void run()throws Exception{
        byte[] payload=new byte[32771];for(int i=0;i<payload.length;i++)payload[i]=(byte)(i*31);
        AtomicInteger requests=new AtomicInteger(),unbounded=new AtomicInteger();
        NanoHTTPD fixture=new NanoHTTPD(0){public Response serve(IHTTPSession session){
            if(session.getUri().equals("/caption"))return newFixedLengthResponse(Response.Status.OK,"text/vtt","WEBVTT\n");
            requests.incrementAndGet();String range=session.getHeaders().getOrDefault("range","");
            if(!range.matches("bytes=[0-9]+-[0-9]+")){unbounded.incrementAndGet();return newFixedLengthResponse(Response.Status.BAD_REQUEST,"text/plain","Finite range required");}
            String[] span=range.substring(6).split("-");int start=Integer.parseInt(span[0]),end=Integer.parseInt(span[1]);
            if(start<0||end>=payload.length||end<start)return newFixedLengthResponse(Response.Status.RANGE_NOT_SATISFIABLE,"text/plain","");
            Response response=newFixedLengthResponse(Response.Status.PARTIAL_CONTENT,"application/octet-stream",new ByteArrayInputStream(payload,start,end-start+1),end-start+1);
            response.addHeader("Content-Range","bytes "+start+"-"+end+"/"+payload.length);return response;
        }};fixture.start(5000,true);
        YoutubeRangeDataSource source=new YoutubeRangeDataSource(new DefaultHttpDataSource.Factory().createDataSource(),payload.length,4096);
        Uri uri=Uri.parse("http://127.0.0.1:"+fixture.getListeningPort()+"/media");
        try{
            for(long[] span:new long[][]{{0,payload.length},{4093,10000},{payload.length-3,3},{payload.length,0}}){
                DataSpec.Builder spec=new DataSpec.Builder().setUri(uri).setPosition(span[0]);if(span[1]>0&&span[0]>0)spec.setLength(span[1]);
                long length=source.open(spec.build());if(length!=span[1])throw new AssertionError("Extractor received chunk length instead of requested file length");
                ByteArrayOutputStream received=new ByteArrayOutputStream();byte[] buffer=new byte[777];int n;while((n=source.read(buffer,0,buffer.length))!=C.RESULT_END_OF_INPUT)received.write(buffer,0,n);
                if(!Arrays.equals(Arrays.copyOfRange(payload,(int)span[0],(int)(span[0]+span[1])),received.toByteArray()))throw new AssertionError("Chunked bytes corrupted across a seek/boundary");source.close();
            }
            source.open(new DataSpec.Builder().setUri(uri).build());source.read(new byte[20],0,20);source.close();int stopped=requests.get();Thread.sleep(50);
            if(requests.get()!=stopped||source.getUri()!=null||unbounded.get()!=0)throw new AssertionError("Range close/bounds contract failed");
            YoutubeRangeDataSource sidecar=new YoutubeRangeDataSource(new DefaultHttpDataSource.Factory().createDataSource(),payload.length,4096,uri.toString());
            try{long length=sidecar.open(new DataSpec.Builder().setUri(uri.buildUpon().path("/caption").build()).build());if(length!=7)throw new AssertionError("Caption inherited the video file length");byte[] bytes=new byte[32];ByteArrayOutputStream text=new ByteArrayOutputStream();int n;while((n=sidecar.read(bytes,0,32))!=C.RESULT_END_OF_INPUT)text.write(bytes,0,n);if(!text.toString("UTF-8").equals("WEBVTT\n"))throw new AssertionError("Caption inherited finite video ranges");}finally{sidecar.close();}
        }finally{source.close();fixture.stop();}
    }
}
