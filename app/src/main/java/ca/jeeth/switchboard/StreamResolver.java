package ca.jeeth.switchboard;

import android.content.Context;
import androidx.media3.common.MediaItem;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.source.*;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import com.yausername.youtubedl_android.*;
import ca.jeeth.switchboard.cast.*;
import org.json.*;
import java.net.*;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import android.os.SystemClock;

/** Extract fresh media URLs on the TV: signed CDN links never become saved destinations. */
@androidx.media3.common.util.UnstableApi
final class StreamResolver {
    private static final ExecutorService maintenance=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"stream-warmup");t.setDaemon(true);return t;});
    private static final LinkedHashMap<String,JSONObject> cache=new LinkedHashMap<>(8,.75f,true);
    private static final Map<String,Long> expires=new HashMap<>();
    private static volatile boolean runtimeReady;
    private static boolean warming;
    static synchronized void warm(Context context){if(warming)return;warming=true;Context app=context.getApplicationContext();maintenance.execute(()->{try{YoutubeDL.getInstance().init(app);runtimeReady=true;
        android.content.SharedPreferences prefs=app.getSharedPreferences("stream-extractor",Context.MODE_PRIVATE);
        if(System.currentTimeMillis()-prefs.getLong("updated",0)>86400000L){YoutubeDL.getInstance().updateYoutubeDL(app,YoutubeDL.UpdateChannel._STABLE);prefs.edit().putLong("updated",System.currentTimeMillis()).apply();}
    }catch(Exception ignored){}finally{synchronized(StreamResolver.class){warming=false;}}});}
    static synchronized void invalidate(String url){cache.remove(url);expires.remove(url);}
    static synchronized void clearCache(){cache.clear();expires.clear();}
    private static synchronized JSONObject cached(String url)throws Exception{if(expires.getOrDefault(url,0L)<SystemClock.elapsedRealtime()){invalidate(url);return null;}JSONObject saved=cache.get(url);return saved==null?null:new JSONObject(saved.toString()).put("_cacheHit",true);}
    private static synchronized void remember(String url,JSONObject info)throws Exception{
        JSONObject small=new JSONObject();for(String key:new String[]{"id","title","duration","is_live","extractor_key","requested_formats","url","http_headers","protocol","filesize","downloader_options","height","vcodec","acodec","_resolver"})if(info.has(key))small.put(key,info.get(key));
        cache.put(url,small);expires.put(url,SystemClock.elapsedRealtime()+(info.optBoolean("is_live")?30000:300000));
        while(cache.size()>8){String first=cache.keySet().iterator().next();cache.remove(first);expires.remove(first);}
    }
    static void prefetch(Context context,JSONObject request){String url=request.optString("url");if(url.isEmpty()||MediaUrl.direct(url))return;maintenance.execute(()->{try{if(cached(url)!=null)return;JSONObject info=NativeStreams.resolve(context.getApplicationContext(),url);remember(url,info);}catch(Exception ignored){}});}

    static final class Result {
        final JSONObject info;
        final MediaSource source;
        final SponsorSegments segments;
        final boolean sponsorAvailable;
        Result(JSONObject info,MediaSource source,SponsorSegments segments,boolean available) {this.info=info;this.source=source;this.segments=segments;this.sponsorAvailable=available;}
    }
    static Result resolve(Context context,JSONObject request,String processId) throws Exception {
        String url=MediaUrl.require(request.getString("url"));
        JSONObject info;
        if(request.optBoolean("direct")||MediaUrl.direct(url)) info=new JSONObject().put("url",url).put("title",request.optString("title","Video"));
        else {
            long start=SystemClock.elapsedRealtime();info=request.optBoolean("_fullExtractor")?null:cached(url);
            if(info==null&&!request.optBoolean("_fullExtractor"))try{info=NativeStreams.resolve(context,url);}catch(InterruptedException cancelled){throw cancelled;}catch(Exception unsupported){/* The maintained extractor covers challenges, clips and other sites. */}
            if(info==null){
                if(!runtimeReady){YoutubeDL.getInstance().init(context);runtimeReady=true;}
                YoutubeDLRequest query=new YoutubeDLRequest(url);
                query.addOption("--remote-components","ejs:github").addOption("--dump-single-json").addOption("--skip-download").addOption("--no-playlist")
                    .addOption("--socket-timeout",15).addOption("--retries",1).addOption("--extractor-retries",1)
                    .addOption("-f","bv[height<=2160]+ba/b[height<=2160]/b");
                info=new JSONObject(YoutubeDL.getInstance().execute(query,processId,null).getOut()).put("_resolver","yt-dlp");
            }
            if(request.optJSONObject("headers")==null&&!info.optBoolean("_cacheHit"))remember(url,info);
            info.put("_resolveMs",SystemClock.elapsedRealtime()-start);
        }
        JSONObject headers=request.optJSONObject("headers");
        JSONArray formats=info.optJSONArray("requested_formats");
        List<MediaSource> sources=new ArrayList<>();
        if(formats!=null)for(int i=0;i<formats.length();i++)sources.add(source(context,formats.getJSONObject(i),headers,""));
        else sources.add(source(context,info,headers,request.optString("mime")));
        MediaSource media=sources.size()==1?sources.get(0):new MergingMediaSource(sources.toArray(new MediaSource[0]));
        List<double[]> ranges=new ArrayList<>();boolean available=true;
        if(!info.optBoolean("is_live")&&info.optString("extractor_key").equalsIgnoreCase("Youtube")&&request.optBoolean("sponsorBlock",true)) {
            try { ranges=segments(info.getString("id"), info.optDouble("duration",0)); }
            catch(Exception unavailable){available=false;}
        }
        return new Result(info,media,new SponsorSegments(ranges),available);
    }
    private static MediaSource source(Context context,JSONObject format,JSONObject supplied,String mime) throws Exception {
        Map<String,String> headers=new HashMap<>();JSONObject defaults=format.optJSONObject("http_headers");
        if(defaults!=null){Iterator<String> keys=defaults.keys();while(keys.hasNext()){String key=keys.next();headers.put(key,defaults.getString(key));}}
        if(supplied!=null){Iterator<String> keys=supplied.keys();while(keys.hasNext()){String key=keys.next();headers.put(key,supplied.getString(key));}}
        String url=MediaUrl.require(format.getString("url"));
        DefaultHttpDataSource.Factory http=new DefaultHttpDataSource.Factory().setDefaultRequestProperties(headers).setConnectTimeoutMs(15000).setReadTimeoutMs(20000);
        String type=(mime.startsWith("video/")||mime.startsWith("audio/")||Arrays.asList("application/x-mpegURL","application/x-mpegurl","application/vnd.apple.mpegurl","application/dash+xml").contains(mime))?mime:MediaUrl.mime(url);
        String protocol=format.optString("protocol");
        if(type.isEmpty()&&protocol.startsWith("m3u8"))type="application/x-mpegURL";
        if(type.isEmpty()&&protocol.equals("http_dash_segments"))throw new IOException("This source needs a DASH manifest");
        MediaItem.Builder item=new MediaItem.Builder().setUri(url);
        if(!type.isEmpty())item.setMimeType(type);
        if(type.equalsIgnoreCase("application/x-mpegURL")||type.equals("application/vnd.apple.mpegurl"))
            {
                HlsMediaSource.Factory hls=new HlsMediaSource.Factory(http);
                String host=URI.create(url).getHost();
                if(host.endsWith(".ttvnw.net")||host.endsWith(".jtvnw.net"))hls.setPlaylistParserFactory(new TwitchPlaylistParser());
                return hls.createMediaSource(item.build());
            }
        String host=URI.create(url).getHost();long size=format.optLong("filesize",-1);
        if(size<0&&host!=null&&host.endsWith(".googlevideo.com"))try{
            for(String pair:URI.create(url).getRawQuery().split("&"))if(pair.startsWith("clen="))size=Long.parseLong(pair.substring(5));
        }catch(Exception ignored){}
        if(!type.equals("application/dash+xml")&&host!=null&&host.endsWith(".googlevideo.com")&&size>0){
            final long contentSize=size;
            JSONObject options=format.optJSONObject("downloader_options");
            final long chunkSize=Math.max(65536,Math.min(10485760,options==null?1048576:options.optLong("http_chunk_size",1048576)));
            return new ProgressiveMediaSource.Factory(()->new YoutubeRangeDataSource(http.createDataSource(),contentSize,chunkSize)).createMediaSource(item.build());
        }
        return new DefaultMediaSourceFactory(context).setDataSourceFactory(http).createMediaSource(item.build());
    }
    private static List<double[]> segments(String videoId,double duration) throws Exception {
        byte[] digest=MessageDigest.getInstance("SHA-256").digest(videoId.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String prefix=String.format(Locale.ROOT,"%02x%02x",digest[0]&255,digest[1]&255);
        String categories=URLEncoder.encode("[\"sponsor\",\"selfpromo\",\"interaction\",\"intro\",\"outro\",\"preview\",\"music_offtopic\"]","UTF-8");
        HttpURLConnection connection=(HttpURLConnection)new URL("https://sponsor.ajay.app/api/skipSegments/"+prefix+"?categories="+categories+"&actionTypes=%5B%22skip%22%5D").openConnection();
        connection.setConnectTimeout(1500);connection.setReadTimeout(1500);
        try {
            if(connection.getResponseCode()==404)return Collections.emptyList();
            if(connection.getResponseCode()!=200)throw new IOException();
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();byte[] buffer=new byte[4096];
            try(InputStream in=connection.getInputStream()){int n;while((n=in.read(buffer))!=-1){if(bytes.size()+n>1048576)throw new IOException();bytes.write(buffer,0,n);}}
            JSONArray videos=new JSONArray(bytes.toString("UTF-8"));List<double[]> ranges=new ArrayList<>();
            for(int i=0;i<videos.length();i++) {JSONObject video=videos.getJSONObject(i);if(!videoId.equals(video.optString("videoID")))continue;
                JSONArray entries=video.getJSONArray("segments");for(int j=0;j<entries.length();j++){JSONObject entry=entries.getJSONObject(j);
                    if(!entry.optString("actionType","skip").equals("skip"))continue;
                    double known=entry.optDouble("videoDuration",0);if(known>0&&duration>0&&Math.abs(known-duration)>2)continue;
                    JSONArray range=entry.getJSONArray("segment");ranges.add(new double[]{range.getDouble(0),range.getDouble(1)});
                }
            }
            return ranges;
        } finally { connection.disconnect(); }
    }
}
