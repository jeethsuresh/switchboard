package ca.jeeth.switchboard;

import android.app.*;
import android.content.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.DecoderCounters;
import ca.jeeth.switchboard.cast.*;
import org.json.*;
import java.io.*;
import java.net.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import fi.iki.elonen.NanoHTTPD;

/** Explicit opt-in external-service probe. Never runs in fixture CI or changes TV system settings. */
@androidx.annotation.OptIn(markerClass=androidx.media3.common.util.UnstableApi.class)
public final class LivePlaybackProbe extends Instrumentation {
    private Bundle args;
    private StreamingActivity activity;
    private String probeClientId;
    private Handler muteHandler;
    private boolean muted=true;
    private final Runnable mute = new Runnable(){public void run(){if(activity!=null){try{ExoPlayer p=(ExoPlayer)field(activity,"player");if(p!=null)p.setVolume(muted?0:1);activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);}catch(Exception ignored){}}if(muteHandler!=null)muteHandler.postDelayed(this,10);}};
    @Override public void onCreate(Bundle arguments){args=arguments;muted=!"false".equals(arguments.getString("muted","true"));super.onCreate(arguments);start();}
    private Object field(Object target,String name)throws Exception{Field f=target.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(target);}
    private void check(boolean value,String why){if(!value)throw new AssertionError(why);}
    private JSONObject post(String path,JSONObject body,String token)throws Exception{
        HttpURLConnection c=(HttpURLConnection)new URL("http://127.0.0.1:8787/v1/"+path).openConnection();
        c.setConnectTimeout(5000);c.setReadTimeout(5000);c.setRequestMethod("POST");c.setRequestProperty("Content-Type","application/json");
        if(token!=null)c.setRequestProperty("Authorization","Bearer "+token);
        byte[] data=body.toString().getBytes("UTF-8");c.setFixedLengthStreamingMode(data.length);c.setDoOutput(true);
        try{try(OutputStream out=c.getOutputStream()){out.write(data);}check(c.getResponseCode()/100==2,"Receiver HTTP "+c.getResponseCode());
            ByteArrayOutputStream out=new ByteArrayOutputStream();try(InputStream in=c.getInputStream()){byte[] b=new byte[2048];int n;while((n=in.read(b))!=-1)out.write(b,0,n);}return new JSONObject(out.toString("UTF-8"));
        }finally{c.disconnect();}
    }
    private JSONObject snapshot()throws Exception{
        AtomicReference<JSONObject> result=new AtomicReference<>();
        runOnMainSync(()->{try{
            JSONObject s=activity.status();ExoPlayer p=(ExoPlayer)field(activity,"player");
            s.put("sponsorRanges",((SponsorSegments)field(activity,"segments")).size());
            if(p!=null){s.put("playWhenReady",p.getPlayWhenReady()).put("playerState",p.getPlaybackState()).put("live",p.isCurrentMediaItemLive()).put("durationMs",p.getDuration()).put("bufferMs",p.getBufferedPosition()).put("width",p.getVideoSize().width).put("height",p.getVideoSize().height);
                DecoderCounters v=p.getVideoDecoderCounters(),a=p.getAudioDecoderCounters();
                if(v!=null){v.ensureUpdated();s.put("videoFrames",v.renderedOutputBufferCount).put("droppedFrames",v.droppedBufferCount);}
                if(a!=null){a.ensureUpdated();s.put("audioBuffers",a.renderedOutputBufferCount);}
                if(p.getPlayerError()!=null)s.put("playerError",p.getPlayerError().getErrorCodeName());
            }result.set(s);
        }catch(Exception e){throw new RuntimeException(e);}});return result.get();
    }
    private void control(String token,String command,double seconds)throws Exception{JSONObject body=new JSONObject().put("requestId",UUID.randomUUID().toString()).put("command",command);if(command.equals("seek"))body.put("seconds",seconds);post("control",body,token);}
    private Button sponsorButton(View v){if(v instanceof Button&&((Button)v).getText().toString().startsWith("SponsorBlock:"))return (Button)v;if(v instanceof ViewGroup)for(int i=0;i<((ViewGroup)v).getChildCount();i++){Button found=sponsorButton(((ViewGroup)v).getChildAt(i));if(found!=null)return found;}return null;}
    @Override public void onStart(){new Thread(()->{Bundle result=new Bundle();try{
        check("true".equals(args.getString("allowExternal")),"Explicit allowExternal=true required");
        if("range".equals(args.getString("mode"))){RangeDataSourceCheck.run();result.putString("range","Finite HTTP ranges, continuous bytes, seek, EOF and cancellation passed");finish(Activity.RESULT_OK,result);return;}
        String url=MediaUrl.require(args.getString("url","http://127.0.0.1/"));
        if("native-metadata".equals(args.getString("mode"))){
            long before=SystemClock.elapsedRealtime();JSONObject info=NativeStreams.resolve(getTargetContext(),url),summary=new JSONObject().put("elapsedMs",SystemClock.elapsedRealtime()-before);
            for(String key:new String[]{"id","is_live","height","protocol","_resolver"})if(info.has(key))summary.put(key,info.get(key));
            JSONArray raw=info.optJSONArray("requested_formats"),formats=new JSONArray();if(raw!=null)for(int i=0;i<raw.length();i++){JSONObject f=raw.getJSONObject(i);formats.put(new JSONObject().put("id",f.opt("format_id")).put("filesize",f.opt("filesize")));}summary.put("formats",formats);
            result.putString("nativeMetadata",summary.toString());finish(Activity.RESULT_OK,result);return;
        }
        if("resolve".equals(args.getString("mode"))){
            StreamResolver.Result resolved=StreamResolver.resolve(getTargetContext(),new JSONObject().put("url",url),"live-probe-resolve");
            JSONObject summary=new JSONObject();for(String k:new String[]{"id","extractor_key","is_live","live_status","duration","vcodec","acodec","height","protocol","_resolver","_resolveMs","_cacheHit"})if(resolved.info.has(k))summary.put(k,resolved.info.get(k));
            if("true".equals(args.getString("requireNative")))check(resolved.info.optString("_resolver").startsWith("native"),"Native public-player resolution fell back");
            summary.put("sponsorRanges",resolved.segments.size()).put("sponsorAvailable",resolved.sponsorAvailable);result.putString("resolved",summary.toString());
            JSONArray selected=resolved.info.optJSONArray("requested_formats");if(selected!=null){JSONArray formats=new JSONArray();for(int i=0;i<selected.length();i++){JSONObject source=selected.getJSONObject(i),f=new JSONObject();for(String k:new String[]{"format_id","filesize","protocol","ext","vcodec","acodec","downloader_options"})if(source.has(k))f.put(k,source.get(k));formats.put(f);}result.putString("formats",formats.toString());}
        }else{
            activity=(StreamingActivity)startActivitySync(new Intent(getTargetContext(),StreamingActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));waitForIdleSync();
            muteHandler=new Handler(Looper.getMainLooper());muteHandler.post(mute);
            ReceiverServer receiver=(ReceiverServer)field(activity,"server");probeClientId="playback-probe-"+UUID.randomUUID();String token=post("join",new JSONObject().put("name","Playback test").put("clientId",probeClientId),null).getString("token");
            if("hls".equals(args.getString("mode"))){HlsPlaybackCheck.run(this,activity);result.putString("hls","Generic JavaScript/iframe extraction, English default, audio/CC switching, repeated expiry/position/pause restoration and Stop cancellation passed");finish(Activity.RESULT_OK,result);return;}
            if("interface".equals(args.getString("mode"))){activity=TvInterfaceCheck.run(this,activity);result.putString("interface","TV timed settings, QR placement, focus, continuous drawer playback, saved playlist CRUD and Home entry passed");finish(Activity.RESULT_OK,result);return;}
            if("queue".equals(args.getString("mode"))){
                NanoHTTPD fixture=new NanoHTTPD(0){public Response serve(IHTTPSession s){try{return newChunkedResponse(Response.Status.OK,"video/mp4",getContext().getAssets().open("stream-fixture.mp4"));}catch(Exception e){return newFixedLengthResponse("");}}};
                fixture.start(5000,true);try{QueuePlaybackCheck.run(this,activity,token,"http://127.0.0.1:"+fixture.getListeningPort());}finally{fixture.stop();}
                result.putString("queue","Native queue completion, shared reordering, Next, retained pending videos and no edit replay passed");finish(Activity.RESULT_OK,result);return;
            }
            post("play",new JSONObject().put("requestId",UUID.randomUUID().toString()).put("url",url).put("sponsorBlock",true),token);
            long start=SystemClock.uptimeMillis(),deadline=start+120000;JSONArray samples=new JSONArray();JSONObject last=null;int baseline=-1;boolean decoded=false;
            long firstPlaying=0;int rebuffers=0;boolean wasBuffering=false;
            while(SystemClock.uptimeMillis()<deadline){last=snapshot();samples.put(last);Bundle update=new Bundle();update.putString("sample",last.toString());sendStatus(1,update);
                if(last.optString("state").equals("error"))break;
                boolean buffering=last.optInt("playerState")==2;
                if(firstPlaying>0&&buffering&&!wasBuffering)rebuffers++;
                wasBuffering=buffering;int frames=last.optInt("videoFrames",0);
                if(frames>0&&last.optInt("audioBuffers",0)>0&&last.optDouble("positionSeconds")>1){if(baseline<0){baseline=frames;firstPlaying=SystemClock.uptimeMillis();}else if(frames-baseline>=120&&last.optDouble("positionSeconds")>8&&SystemClock.uptimeMillis()-firstPlaying>=Long.parseLong(args.getString("observeMs","0"))){decoded=true;break;}}
                Thread.sleep(1500);
            }
            result.putString("samples",samples.toString());check(decoded,"No sustained native audio/video decode: "+last);
            result.putInt("rebuffers",rebuffers);if("true".equals(args.getString("noRebuffer")))check(rebuffers==0,"Playback rebuffered "+rebuffers+" times after starting");
            if(args.containsKey("sponsorAt")){
                check(last.getInt("sponsorRanges")>0,"No real SponsorBlock ranges loaded");double at=Double.parseDouble(args.getString("sponsorAt")),end=Double.parseDouble(args.getString("sponsorEnd"));
                runOnMainSync(()->sponsorButton(activity.getWindow().getDecorView()).performClick());
                control(token,"seek",at);control(token,"resume",0);Thread.sleep(2500);JSONObject off=snapshot();
                check(off.getDouble("positionSeconds")>=at-.5&&off.getDouble("positionSeconds")<at+10,"Disabled SponsorBlock unexpectedly skipped");result.putString("sponsorOff",off.toString());
                runOnMainSync(()->sponsorButton(activity.getWindow().getDecorView()).performClick());
                long until=SystemClock.uptimeMillis()+10000;JSONObject on=null;
                do{Thread.sleep(200);on=snapshot();}while(on.getDouble("positionSeconds")<end-.5&&SystemClock.uptimeMillis()<until);
                check(on.getDouble("positionSeconds")>=end-.5,"Enabled SponsorBlock did not skip to segment end");result.putString("sponsorOn",on.toString());
            }
            if("true".equals(args.getString("requireNative")))check(last.optString("resolver").startsWith("native"),"Playback required full extractor fallback");
            if("true".equals(args.getString("repeat"))){
                AtomicReference<ExoPlayer> prior=new AtomicReference<>();runOnMainSync(()->{try{prior.set((ExoPlayer)field(activity,"player"));}catch(Exception e){throw new RuntimeException(e);}});
                post("play",new JSONObject().put("requestId",UUID.randomUUID().toString()).put("url",url).put("sponsorBlock",true),token);
                long until=SystemClock.uptimeMillis()+60000;JSONObject replay=null;boolean fresh=false;
                do{Thread.sleep(200);AtomicReference<Boolean> replaced=new AtomicReference<>(false);runOnMainSync(()->{try{replaced.set(field(activity,"player")!=null&&field(activity,"player")!=prior.get());}catch(Exception e){throw new RuntimeException(e);}});replay=snapshot();fresh=replaced.get()&&replay.optLong("startupMs")>0&&replay.optInt("videoFrames")>0&&replay.optInt("audioBuffers")>0&&replay.optString("state").equals("playing")&&replay.optDouble("positionSeconds")>1;
                    if(replay.optString("state").equals("error"))break;
                }while(!fresh&&SystemClock.uptimeMillis()<until);
                check(fresh,"Repeated source did not render new audio/video: "+replay);result.putString("repeat",replay.toString());
                if("true".equals(args.getString("requireNative")))check(replay.optString("resolver").startsWith("native"),"Repeated playback required full extractor fallback");
            }
            result.putString("playback","Native audio/video decoded and position advanced");control(token,"stop",0);
        }
        finish(Activity.RESULT_OK,result);
    }catch(Throwable e){String message=e.toString().replaceAll("https?://\\S+","[URL]");result.putString("failure",message);finish(Activity.RESULT_CANCELED,result);
    }finally{if(muteHandler!=null){Handler old=muteHandler;muteHandler=null;old.removeCallbacksAndMessages(null);}if(activity!=null){try{((ReceiverServer)field(activity,"server")).removeParticipant(probeClientId);}catch(Exception ignored){}runOnMainSync(activity::finish);}}},"external-playback-probe").start();}
}
