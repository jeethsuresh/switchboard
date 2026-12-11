package ca.jeeth.switchboard;

import android.content.Context;
import android.media.*;
import android.net.Uri;
import androidx.media3.common.MimeTypes;
import org.json.*;
import java.net.*;
import java.io.*;
import java.util.*;
import java.util.regex.*;

/** Fast anonymous public-player requests; unsupported responses fall back to maintained yt-dlp. */
@androidx.media3.common.util.UnstableApi
final class NativeStreams {
    private static final String YT_UA="Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15";
    private static final String TWITCH_CLIENT="ue6666qo983tsx6so1t0vnawi233wa";
    private static final Pattern VISITOR=Pattern.compile("\"VISITOR_DATA\"\\s*:\\s*(\"(?:[^\"\\\\]|\\\\.)*\")");
    private static final Pattern CANONICAL=Pattern.compile("<link[^>]+rel=[\"']canonical[\"'][^>]+href=[\"']https://www\\.youtube\\.com/watch\\?v=([A-Za-z0-9_-]{11})");
    private static final class Reply {String body,location;Map<String,List<String>> headers;}
    private static Reply request(String address,String method,JSONObject body,Map<String,String> headers,boolean partial)throws Exception{
        if(Thread.currentThread().isInterrupted())throw new InterruptedException();
        HttpURLConnection c=(HttpURLConnection)new URL(address).openConnection();c.setConnectTimeout(4000);c.setReadTimeout(5000);c.setRequestMethod(method);
        for(Map.Entry<String,String> header:headers.entrySet())c.setRequestProperty(header.getKey(),header.getValue());
        if(body!=null){c.setRequestProperty("Content-Type","application/json");byte[] bytes=body.toString().getBytes("UTF-8");c.setFixedLengthStreamingMode(bytes.length);c.setDoOutput(true);try(OutputStream out=c.getOutputStream()){out.write(bytes);}}
        try{if(c.getResponseCode()/100!=2)throw new IOException("Player HTTP "+c.getResponseCode());ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            try(InputStream in=c.getInputStream()){byte[] buffer=new byte[8192];int n;while((n=in.read(buffer))!=-1){if(Thread.currentThread().isInterrupted())throw new InterruptedException();if(bytes.size()+n>2097152){if(partial)break;throw new IOException("Player response too large");}bytes.write(buffer,0,n);}}
            Reply reply=new Reply();reply.body=bytes.toString("UTF-8");reply.headers=c.getHeaderFields();reply.location=c.getURL().toString();return reply;
        }finally{c.disconnect();}
    }
    static boolean youtube(String url){String host=Uri.parse(url).getHost();return host!=null&&(host.equalsIgnoreCase("youtu.be")||host.equalsIgnoreCase("youtube.com")||host.toLowerCase(Locale.ROOT).endsWith(".youtube.com"));}
    static boolean publicPlayer(String url){String host=Uri.parse(url).getHost();if(host==null)return false;host=host.toLowerCase(Locale.ROOT);return youtube(url)||host.equals("youtube-nocookie.com")||host.endsWith(".youtube-nocookie.com")||host.equals("twitch.tv")||host.endsWith(".twitch.tv");}
    static String youtubeId(String url){Uri uri=Uri.parse(url);String id=uri.getQueryParameter("v"),host=uri.getHost();List<String> parts=uri.getPathSegments();
        if(id==null&&host!=null&&host.equalsIgnoreCase("youtu.be")&&!parts.isEmpty())id=parts.get(0);
        if(id==null&&parts.size()>=2&&Arrays.asList("shorts","embed","live").contains(parts.get(0)))id=parts.get(1);
        return id!=null&&id.matches("[A-Za-z0-9_-]{11}")?id:null;
    }
    private static boolean supported(JSONObject format) {
        Matcher codec = Pattern.compile("codecs=\"([^\"]+)\"").matcher(format.optString("mimeType"));
        return codec.find() && supportsVideo(codec.group(1).split(",", 2)[0], format);
    }

    static boolean supportsVideo(String codec, JSONObject format) {
        String mime = MimeTypes.getMediaMimeType(codec);
        if (mime == null || !mime.startsWith("video/")) return false;
        int width = format.optInt("width"), height = format.optInt("height");
        if (width <= 0 || height <= 0 || height > 2160) return false;
        try {
            MediaFormat media = MediaFormat.createVideoFormat(mime, width, height);
            if (format.optInt("fps") > 0) media.setInteger(MediaFormat.KEY_FRAME_RATE, format.optInt("fps"));
            MediaCodecList codecs = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
            String decoder = codecs.findDecoderForFormat(media);
            if (decoder == null) return false;
            if (height > 1080 && android.os.Build.VERSION.SDK_INT >= 29) {
                for (MediaCodecInfo candidate : codecs.getCodecInfos()) {
                    if (candidate.getName().equals(decoder)) return candidate.isHardwareAccelerated();
                }
            }
            return true;
        } catch (RuntimeException unsupported) {
            return false;
        }
    }
    private static JSONObject format(JSONObject raw)throws Exception{
        JSONObject f=new JSONObject().put("url",raw.getString("url")).put("format_id",raw.optInt("itag")).put("filesize",Long.parseLong(raw.getString("contentLength"))).put("protocol","https").put("http_headers",new JSONObject().put("User-Agent",YT_UA)).put("downloader_options",new JSONObject().put("http_chunk_size",10485760));
        if (raw.optInt("height") > 0) f.put("height", raw.optInt("height"));
        JSONObject track=raw.optJSONObject("audioTrack");if(track!=null){String id=track.optString("id","original");f.put("audioId",id).put("language",id.split("\\.",2)[0]).put("label",track.optString("displayName",id)).put("audioDefault",track.optBoolean("audioIsDefault"));}return f;
    }
    private static long score(JSONObject raw){return raw.optLong("height")*100000000L+raw.optLong("fps")*1000000L+raw.optLong("bitrate");}
    static JSONObject youtube(Context context,String url)throws Exception{
        String id=youtubeId(url);String page=id==null?url:"https://www.youtube.com/watch?v="+id;
        Map<String,String> headers=new HashMap<>();headers.put("User-Agent",YT_UA);headers.put("Accept-Language","en");
        Reply watch=request(page,"GET",null,headers,true);
        if(id==null){id=youtubeId(watch.location);if(id==null){Matcher canonical=CANONICAL.matcher(watch.body);if(canonical.find())id=canonical.group(1);}}
        if(id==null)throw new IOException("Video identifier unavailable");Matcher visitorMatch=VISITOR.matcher(watch.body);if(!visitorMatch.find())throw new IOException("Visitor context unavailable");String visitor=new JSONArray("["+visitorMatch.group(1)+"]").getString(0);
        StringJoiner cookies=new StringJoiner("; ");for(Map.Entry<String,List<String>> entry:watch.headers.entrySet())if(entry.getKey()!=null&&entry.getKey().equalsIgnoreCase("Set-Cookie"))for(String value:entry.getValue())cookies.add(value.split(";",2)[0]);
        headers.put("Cookie",cookies.toString());headers.put("Origin","https://www.youtube.com");headers.put("X-YouTube-Client-Name","101");headers.put("X-YouTube-Client-Version","1.02");headers.put("X-Goog-Visitor-Id",visitor);
        JSONObject client=new JSONObject().put("clientName","VISIONOS").put("clientVersion","1.02").put("deviceMake","Apple").put("deviceModel","RealityDevice17,1").put("osName","visionOS").put("osVersion","26.5.23O471").put("userAgent",YT_UA).put("hl","en").put("visitorData",visitor);
        JSONObject body=new JSONObject().put("context",new JSONObject().put("client",client)).put("videoId",id).put("contentCheckOk",true).put("racyCheckOk",true).put("playbackContext",new JSONObject().put("contentPlaybackContext",new JSONObject().put("html5Preference","HTML5_PREF_WANTS")));
        JSONObject response=new JSONObject(request("https://www.youtube.com/youtubei/v1/player?prettyPrint=false","POST",body,headers,false).body);
        if(!response.getJSONObject("playabilityStatus").optString("status").equals("OK"))throw new IOException("YouTube playability "+response.getJSONObject("playabilityStatus").optString("status"));
        JSONObject details=response.getJSONObject("videoDetails"),data=response.getJSONObject("streamingData");JSONObject micro=response.optJSONObject("microformat");JSONObject broadcast=micro==null?null:micro.optJSONObject("playerMicroformatRenderer");broadcast=broadcast==null?null:broadcast.optJSONObject("liveBroadcastDetails");
        boolean live=details.optBoolean("isLive")||(broadcast!=null&&broadcast.optBoolean("isLiveNow"));
        JSONObject info=new JSONObject().put("id",id).put("title",details.optString("title","YouTube")).put("duration",details.optDouble("lengthSeconds",0)).put("is_live",live).put("extractor_key","Youtube").put("_resolver","native-youtube");
        if(live&&data.has("hlsManifestUrl"))return info.put("url",data.getString("hlsManifestUrl")).put("protocol","m3u8_native").put("http_headers",new JSONObject().put("User-Agent",YT_UA));
        JSONObject captions=response.optJSONObject("captions");captions=captions==null?null:captions.optJSONObject("playerCaptionsTracklistRenderer");JSONArray tracks=captions==null?null:captions.optJSONArray("captionTracks"),subs=new JSONArray();
        if(tracks!=null)for(int i=0;i<tracks.length();i++){JSONObject t=tracks.getJSONObject(i);String base=t.optString("baseUrl");if(!base.startsWith("https://"))continue;String language=t.optString("languageCode");JSONObject name=t.optJSONObject("name");String label=name==null?language:name.optString("simpleText",language);subs.put(new JSONObject().put("url",base+"&fmt=vtt").put("ext","vtt").put("language",language).put("name",label+(t.optString("kind").equals("asr")?" (automatic)":"")));}info.put("caption_tracks",subs);
        JSONArray formats=data.optJSONArray("adaptiveFormats");JSONObject audio=null;Map<String,JSONObject> alternatives=new LinkedHashMap<>();
        NavigableMap<Integer, JSONObject> resolutions = new TreeMap<>();
        if(formats!=null)for(int i=0;i<formats.length();i++){JSONObject raw=formats.getJSONObject(i);if(!raw.has("url")||!raw.has("contentLength"))continue;String mime=raw.optString("mimeType");
            if (mime.startsWith("video/") && supported(raw)) {
                int height = raw.optInt("height");
                JSONObject previous = resolutions.get(height);
                if (previous == null || score(raw) > score(previous)) resolutions.put(height, raw);
            }
            else if(mime.startsWith("audio/")){JSONObject track=raw.optJSONObject("audioTrack");String key=track==null?"original":track.optString("id","original");JSONObject old=alternatives.get(key);if(old==null||raw.optLong("bitrate")>old.optLong("bitrate"))alternatives.put(key,raw);}
        }
        JSONArray available=new JSONArray();int best=-1;for(JSONObject raw:alternatives.values()){JSONObject f=format(raw);available.put(f);String lang=f.optString("language");int rank=(lang.equals("en")||lang.startsWith("en-")?100:0)+(f.optBoolean("audioDefault")?10:0)-(f.optString("label").toLowerCase(Locale.ROOT).matches(".*(descript|description).*" )?5:0);if(rank>best){best=rank;audio=raw;}}
        if (resolutions.isEmpty() || audio == null) throw new IOException("Native formats unavailable");
        JSONArray videoChoices = new JSONArray();
        for (JSONObject raw : resolutions.values()) videoChoices.put(format(raw));
        JSONObject highest = videoChoices.getJSONObject(videoChoices.length() - 1);
        return info.put("height", highest.getInt("height"))
            .put("available_audio", available)
            .put("available_video", videoChoices)
            .put("requested_formats", new JSONArray().put(highest).put(format(audio)));
    }
    static JSONObject twitch(String url)throws Exception{
        Uri uri=Uri.parse(url);String host=uri.getHost();if(host==null||!(host.equalsIgnoreCase("twitch.tv")||host.equalsIgnoreCase("www.twitch.tv")||host.equalsIgnoreCase("m.twitch.tv")))throw new IOException("Not a Twitch page");
        List<String> path=uri.getPathSegments();boolean vod=path.size()==2&&path.get(0).equals("videos")&&path.get(1).matches("[0-9]{1,20}");
        if(!vod&&(path.size()!=1||!path.get(0).matches("[a-zA-Z0-9_]{1,25}")))throw new IOException("Use full Twitch extractor");String id=vod?path.get(1):path.get(0).toLowerCase(Locale.ROOT);
        String method=vod?"videoPlaybackAccessToken":"streamPlaybackAccessToken",parameter=vod?"id":"channelName";
        // Prefer the public embed live profile; retain marked-ad filtering and full-extractor fallback.
        String profile=vod?"site":"embed";
        String query="{ "+method+"("+parameter+":\""+id+"\",params:{platform:\"web\",playerBackend:\"mediaplayer\",playerType:\""+profile+"\"}) {value signature} }";
        Map<String,String> headers=new HashMap<>();headers.put("Client-ID",TWITCH_CLIENT);
        JSONObject response=new JSONObject(request("https://gql.twitch.tv/gql","POST",new JSONObject().put("query",query),headers,false).body);JSONObject token=response.getJSONObject("data").getJSONObject(method);
        String manifest="https://usher.ttvnw.net/"+(vod?"vod/":"api/channel/hls/")+id+".m3u8?allow_source=true&allow_audio_only=true&platform=web&player=twitchweb&supported_codecs=h264,h265&playlist_include_framerate=true&sig="+URLEncoder.encode(token.getString("signature"),"UTF-8")+"&token="+URLEncoder.encode(token.getString("value"),"UTF-8");
        return new JSONObject().put("id",id).put("title",vod?"Twitch video "+id:"Twitch · "+id).put("url",manifest).put("is_live",!vod).put("extractor_key",vod?"TwitchVod":"TwitchStream").put("protocol","m3u8_native").put("_resolver","native-twitch");
    }
    static JSONObject resolve(Context context,String url)throws Exception{return youtube(url)?youtube(context,url):twitch(url);}
}
