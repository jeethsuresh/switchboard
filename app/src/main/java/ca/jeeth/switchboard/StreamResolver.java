package ca.jeeth.switchboard;

import android.content.Context;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import android.net.Uri;
import androidx.media3.datasource.okhttp.OkHttpDataSource;
import okhttp3.OkHttpClient;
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
        JSONObject small=new JSONObject();for(String key:new String[]{"id","title","duration","is_live","extractor_key","requested_formats","url","http_headers","protocol","filesize","downloader_options","height","vcodec","acodec","_resolver","available_audio","available_video","caption_tracks","subtitles","automatic_captions"})if(info.has(key))small.put(key,info.get(key));
        cache.put(url,small);expires.put(url,SystemClock.elapsedRealtime()+(info.optBoolean("is_live")?30000:300000));
        while(cache.size()>8){String first=cache.keySet().iterator().next();cache.remove(first);expires.remove(first);}
    }
    static void prefetch(Context context,JSONObject request){String url=request.optString("url");if(url.isEmpty()||MediaUrl.direct(url))return;maintenance.execute(()->{try{if(cached(url)!=null)return;JSONObject info=NativeStreams.resolve(context.getApplicationContext(),url);remember(url,info);}catch(Exception ignored){}});}

    static final class Result {
        final JSONObject info;
        final MediaSource source;
        final SponsorSegments segments;
        final boolean sponsorAvailable;
        final HlsProtection protection;
        Result(JSONObject info,MediaSource source,SponsorSegments segments,boolean available,HlsProtection protection) {this.protection=protection;this.info=info;this.source=source;this.segments=segments;this.sponsorAvailable=available;}
    }
    static Result resolve(Context context,JSONObject request,String processId) throws Exception {
        String url=MediaUrl.require(request.optBoolean("_refresh")?request.optString("pageUrl",request.getString("url")):request.getString("url"));
        JSONObject info;
        if((request.optBoolean("direct")&&!(request.optBoolean("_refresh")&&request.has("pageUrl")))||MediaUrl.direct(url)) info=new JSONObject().put("url",url).put("title",request.optString("title","Video"));
        else {
            long start=SystemClock.elapsedRealtime();info=request.optBoolean("_fullExtractor")||request.optBoolean("_refresh")?null:cached(url);
            if(info==null&&!request.optBoolean("_fullExtractor"))try{info=NativeStreams.resolve(context,url);}catch(InterruptedException cancelled){throw cancelled;}catch(Exception unsupported){/* The maintained extractor covers challenges, clips and other sites. */}
            if(info==null){
                if(!runtimeReady){YoutubeDL.getInstance().init(context);runtimeReady=true;}
                YoutubeDLRequest query=new YoutubeDLRequest(url);
                query.addOption("--remote-components","ejs:github").addOption("--dump-single-json").addOption("--skip-download").addOption("--no-playlist")
                    .addOption("--socket-timeout",15).addOption("--retries",1).addOption("--extractor-retries",1)
                    .addOption("-f","bv[height<=2160]+ba[language^=en]/bv[height<=2160]+ba/b[height<=2160]/b");
                try{info=new JSONObject(YoutubeDL.getInstance().execute(query,processId,null).getOut()).put("_resolver","yt-dlp");}
                catch(Exception unsupported){if(Thread.currentThread().isInterrupted())throw new InterruptedException();if(NativeStreams.publicPlayer(url))throw unsupported;info=HtmlMediaExtractor.resolve(context,url);}
            }
            audioChoices(info);
            videoChoices(info);
            if(request.optJSONObject("headers")==null&&!info.optBoolean("_cacheHit")&&!info.optString("_resolver").equals("html-browser")) remember(url,info);
            info.put("_resolveMs",SystemClock.elapsedRealtime()-start);
        }
        HlsProtection protection = new HlsProtection();
        MediaSource media=media(context,info,request,request.optString("_audioId"),request.optInt("_videoHeight"),protection);
        List<double[]> ranges=new ArrayList<>();boolean available=true;
        if(!info.optBoolean("is_live")&&info.optString("extractor_key").equalsIgnoreCase("Youtube")&&request.optBoolean("sponsorBlock",true)) {
            try { ranges=segments(info.getString("id"), info.optDouble("duration",0)); }
            catch(Exception unavailable){available=false;}
        }
        return new Result(info,media,new SponsorSegments(ranges),available,protection);
    }
    private static void audioChoices(JSONObject info)throws Exception{
        if(info.has("available_audio"))return;JSONArray selected=info.optJSONArray("requested_formats"),all=info.optJSONArray("formats");if(selected==null||all==null)return;
        int audioIndex=-1;for(int i=0;i<selected.length();i++)if(selected.getJSONObject(i).optString("vcodec").equals("none"))audioIndex=i;if(audioIndex<0)return;
        JSONObject original=selected.getJSONObject(audioIndex);String protocol=original.optString("protocol");Map<String,JSONObject> best=new LinkedHashMap<>();
        for(int i=0;i<all.length();i++){JSONObject f=all.getJSONObject(i);if(!f.optString("vcodec").equals("none")||f.optString("acodec","none").equals("none")||!f.has("url")||!f.optString("protocol").equals(protocol))continue;String language=f.optString("language","und"),note=f.optString("format_note").toLowerCase(Locale.ROOT);String role=note.contains("descriptive")||note.contains("description")?"description":note.contains("original")?"original":"main";String key=language+"/"+role;JSONObject old=best.get(key);if(old==null||f.optDouble("abr",f.optDouble("tbr"))>old.optDouble("abr",old.optDouble("tbr")))best.put(key,f);}
        JSONArray choices=new JSONArray();JSONObject english=null;for(Map.Entry<String,JSONObject> e:best.entrySet()){JSONObject f=new JSONObject(e.getValue().toString());String language=f.optString("language","und");String label=Locale.forLanguageTag(language).getDisplayName(Locale.ENGLISH);if(label.isEmpty())label="Original audio";if(e.getKey().endsWith("/description"))label+=" (audio description)";else if(e.getKey().endsWith("/original"))label+=" (original)";f.put("audioId",f.optString("format_id")).put("label",label);choices.put(f);if((language.equals("en")||language.startsWith("en-"))&&!e.getKey().endsWith("/description")&&(english==null||e.getKey().endsWith("/original")))english=f;}
        if(choices.length()>0){info.put("available_audio",choices);if(english!=null)selected.put(audioIndex,english);else original.put("audioId",original.optString("format_id"));}
    }
    static void videoChoices(JSONObject info) throws JSONException {
        if (!YoutubeQuality.applies(info) || info.has("available_video")) return;
        JSONArray formats = info.optJSONArray("formats");
        if (formats == null) return;

        JSONArray selected = info.optJSONArray("requested_formats");
        int videoIndex = YoutubeQuality.videoIndex(selected);
        JSONObject baseline = selected == null ? info : selected.optJSONObject(videoIndex);
        if (baseline == null || !progressive(baseline)) return;

        boolean includesAudio = includesAudio(baseline);
        Map<Integer, JSONObject> byHeight = new TreeMap<>();
        for (int i = 0; i < formats.length(); i++) {
            JSONObject format = formats.getJSONObject(i);
            int height = format.optInt("height");
            if (height <= 0 || !progressive(format) || includesAudio(format) != includesAudio
                    || !NativeStreams.supportsVideo(format.optString("vcodec"), format)) continue;
            JSONObject previous = byHeight.get(height);
            if (previous == null || videoScore(format) > videoScore(previous)) byHeight.put(height, format);
        }
        if (baseline.optInt("height") > 0) byHeight.put(baseline.optInt("height"), baseline);
        if (byHeight.size() <= 1) return;

        JSONArray choices = new JSONArray();
        for (JSONObject format : byHeight.values()) {
            JSONObject media = new JSONObject();
            for (String field : new String[]{"height", "url", "protocol", "http_headers", "filesize", "downloader_options"}) {
                if (format.has(field)) media.put(field, format.get(field));
            }
            choices.put(media);
        }
        info.put("available_video", choices);
    }

    private static boolean progressive(JSONObject format) {
        String protocol = format.optString("protocol");
        return (protocol.equals("http") || protocol.equals("https")) && format.has("url");
    }

    private static boolean includesAudio(JSONObject format) {
        return !format.optString("acodec", "none").equals("none");
    }

    private static double videoScore(JSONObject format) {
        return format.optDouble("fps", 0) * 1_000_000 + format.optDouble("tbr", 0);
    }

    static MediaSource media(Context context, JSONObject info, JSONObject request, String audioId, int videoHeight) throws Exception {
        return media(context, info, request, audioId, videoHeight, new HlsProtection());
    }

    private static MediaSource media(Context context, JSONObject info, JSONObject request, String audioId,
                                     int videoHeight, HlsProtection protection) throws Exception {
        JSONObject headers = request.optJSONObject("headers");
        JSONArray scopes = request.optJSONArray("scopes");
        // Cookies selected for the originally detected CDN must never be forwarded to a new grant.
        if (request.optBoolean("_refresh") && request.has("pageUrl")) {
            headers = null;
            scopes = null;
        }
        JSONArray formats = info.optJSONArray("requested_formats");
        JSONArray audioChoices = info.optJSONArray("available_audio");
        JSONObject audio = null;
        if (!audioId.isEmpty() && audioChoices != null) {
            for (int i = 0; i < audioChoices.length(); i++) {
                JSONObject choice = audioChoices.getJSONObject(i);
                if (choice.optString("audioId").equals(audioId)) audio = choice;
            }
        }
        JSONObject video = YoutubeQuality.select(YoutubeQuality.options(info), videoHeight);
        if (formats == null) return source(context, video == null ? info : video, headers, scopes, request.optString("mime"), captions(info), protection);

        int videoIndex = YoutubeQuality.videoIndex(formats);
        List<MediaSource> sources = new ArrayList<>();
        for (int i = 0; i < formats.length(); i++) {
            JSONObject format = formats.getJSONObject(i);
            if (i == videoIndex && video != null) format = video;
            else if (audio != null && format.has("audioId")) format = audio;
            sources.add(source(context, format, headers, scopes, "", i == 0 ? captions(info) : Collections.emptyList(), protection));
        }
        return sources.size() == 1 ? sources.get(0) : new MergingMediaSource(sources.toArray(new MediaSource[0]));
    }
    private static List<MediaItem.SubtitleConfiguration> captions(JSONObject info)throws Exception{
        JSONArray list=info.optJSONArray("caption_tracks");
        if(list==null){list=new JSONArray();for(String key:new String[]{"subtitles","automatic_captions"}){JSONObject langs=info.optJSONObject(key);if(langs==null)continue;Iterator<String> names=langs.keys();while(names.hasNext()){String lang=names.next();JSONArray formats=langs.optJSONArray(lang);if(formats==null)continue;for(int i=0;i<formats.length();i++){JSONObject f=formats.getJSONObject(i);if(!f.optString("ext").equals("vtt"))continue;list.put(new JSONObject(f.toString()).put("language",lang).put("name",lang+(key.equals("automatic_captions")?" (automatic)":"")));break;}}}}
        List<MediaItem.SubtitleConfiguration> result=new ArrayList<>();for(int i=0;i<list.length()&&result.size()<100;i++){JSONObject f=list.getJSONObject(i);String ext=f.optString("ext"),mime=ext.equals("vtt")?MimeTypes.TEXT_VTT:ext.equals("srt")?MimeTypes.APPLICATION_SUBRIP:ext.equals("ttml")?MimeTypes.APPLICATION_TTML:null;if(mime==null)continue;result.add(new MediaItem.SubtitleConfiguration.Builder(Uri.parse(MediaUrl.require(f.getString("url")))).setId("caption-"+i).setMimeType(mime).setLanguage(f.optString("language")).setLabel(f.optString("name",f.optString("language"))).build());}return result;
    }
    private static MediaSource source(Context context, JSONObject format, JSONObject supplied, JSONArray scopes,
                                      String mime, List<MediaItem.SubtitleConfiguration> captions,
                                      HlsProtection protection) throws Exception {
        String url = MediaUrl.require(format.getString("url"));
        OkHttpClient client = new PlaybackSession(url, format.optJSONObject("http_headers"), supplied, scopes).client();
        OkHttpDataSource.Factory http = new OkHttpDataSource.Factory(client);
        String type = MediaCandidate.hlsMime(mime) ? MediaCandidate.HLS
                : (mime.startsWith("video/") || mime.startsWith("audio/") || mime.equals("application/dash+xml"))
                ? mime : MediaUrl.mime(url);
        String protocol=format.optString("protocol");
        if(type.isEmpty()&&protocol.equals("dash"))type="application/dash+xml";
        if(type.isEmpty()&&protocol.startsWith("m3u8"))type="application/x-mpegURL";
        if(type.isEmpty()&&protocol.equals("http_dash_segments"))throw new IOException("This source needs a DASH manifest");
        MediaItem.Builder item=new MediaItem.Builder().setUri(url).setSubtitleConfigurations(captions);
        if(!type.isEmpty())item.setMimeType(type);
        if (MediaCandidate.hlsMime(type)) {
            String host = URI.create(url).getHost().toLowerCase(Locale.ROOT);
            boolean twitch = host.endsWith(".ttvnw.net") || host.endsWith(".jtvnw.net");
            return new HlsMediaSource.Factory(new HlsRequests(client))
                    .setLoadErrorHandlingPolicy(new StreamLoadPolicy())
                    .setPlaylistParserFactory(new StreamPlaylistParser(protection, twitch))
                    .createMediaSource(item.build());
        }
        String host=URI.create(url).getHost();long size=format.optLong("filesize",-1);
        if(size<0&&host!=null&&host.endsWith(".googlevideo.com"))try{
            for(String pair:URI.create(url).getRawQuery().split("&"))if(pair.startsWith("clen="))size=Long.parseLong(pair.substring(5));
        }catch(Exception ignored){}
        if(!type.equals("application/dash+xml")&&host!=null&&host.endsWith(".googlevideo.com")&&size>0){
            final long contentSize=size;
            JSONObject options=format.optJSONObject("downloader_options");
            final long chunkSize=Math.max(65536,Math.min(10485760,options==null?1048576:options.optLong("http_chunk_size",1048576)));
            return new DefaultMediaSourceFactory(context).setDataSourceFactory(()->new YoutubeRangeDataSource(http.createDataSource(),contentSize,chunkSize,url)).setLoadErrorHandlingPolicy(new StreamLoadPolicy()).createMediaSource(item.build());
        }
        return new DefaultMediaSourceFactory(context).setDataSourceFactory(http).setLoadErrorHandlingPolicy(new StreamLoadPolicy()).createMediaSource(item.build());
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
