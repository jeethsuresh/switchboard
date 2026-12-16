package ca.jeeth.switchboard;

import android.app.*;
import android.content.*;
import android.os.*;
import androidx.media3.exoplayer.ExoPlayer;
import ca.jeeth.switchboard.cast.ReceiverServer;
import fi.iki.elonen.NanoHTTPD;
import org.json.*;
import java.net.*;
import java.io.*;
import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicReference;

/** Local media only; does not contact accounts, YouTube, Twitch, or the physical TV. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public final class StreamingProbe extends Instrumentation {
    @Override public void onCreate(Bundle args){super.onCreate(args);start();}
    private Object field(Object target,String name)throws Exception{Field f=target.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(target);}
    private JSONObject post(String path,JSONObject body,String token)throws Exception{
        HttpURLConnection c=(HttpURLConnection)new URL("http://127.0.0.1:8787"+path).openConnection();c.setConnectTimeout(5000);c.setReadTimeout(5000);c.setRequestMethod("POST");c.setRequestProperty("Content-Type","application/json");if(token!=null)c.setRequestProperty("Authorization","Bearer "+token);byte[] data=body.toString().getBytes("UTF-8");c.setFixedLengthStreamingMode(data.length);c.setDoOutput(true);try{try(OutputStream out=c.getOutputStream()){out.write(data);}if(c.getResponseCode()/100!=2)throw new AssertionError("HTTP "+c.getResponseCode());ByteArrayOutputStream out=new ByteArrayOutputStream();try(InputStream in=c.getInputStream()){byte[] b=new byte[1024];int n;while((n=in.read(b))!=-1)out.write(b,0,n);}return new JSONObject(out.toString("UTF-8"));}finally{c.disconnect();}
    }
    private void check(boolean value,String why){if(!value)throw new AssertionError(why);}
    private void progress(String message) {
        Bundle update = new Bundle();
        update.putString("check", message);
        sendStatus(1, update);
    }
    private void awaitSender() throws Exception {
        long deadline=SystemClock.uptimeMillis()+10000;
        do {
            try (Socket socket=new Socket("127.0.0.1",8787)) { return; }
            catch (ConnectException waiting) { Thread.sleep(100); }
        } while (SystemClock.uptimeMillis()<deadline);
        throw new AssertionError("Sender is unavailable outside Streaming");
    }
    @Override public void onStart(){new Thread(()->{Bundle result=new Bundle();Activity activity=null;NanoHTTPD fixture=null;try{
        progress("Finite CDN ranges");
        RangeDataSourceCheck.run();
        fixture=new NanoHTTPD(0){public Response serve(IHTTPSession s){try{InputStream in=getContext().getAssets().open("stream-fixture.mp4");return newChunkedResponse(Response.Status.OK,"video/mp4",in);}catch(Exception e){return newFixedLengthResponse(Response.Status.NOT_FOUND,"text/plain","");}}};fixture.start(5000,true);
        progress("Start sender from Home");
        MainActivity home=(MainActivity)startActivitySync(new Intent(getTargetContext(),MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));waitForIdleSync();
        awaitSender();
        String token=post("/v1/pair",new JSONObject().put("name","Fixture tester").put("clientId",java.util.UUID.randomUUID().toString()),null).getString("token");
        Instrumentation.ActivityMonitor openPlayer=addMonitor(StreamingActivity.class.getName(),null,false);
        post("/v1/play",new JSONObject().put("requestId","probe-video").put("url","http://127.0.0.1:"+fixture.getListeningPort()+"/video.mp4").put("direct",true),token);
        activity=openPlayer.waitForActivityWithTimeout(15000);removeMonitor(openPlayer);
        check(activity instanceof StreamingActivity,"Sending from Home did not open Streaming");waitForIdleSync();
        HttpURLConnection page=(HttpURLConnection)new URL("http://127.0.0.1:8787/").openConnection();
        page.setConnectTimeout(5000);page.setReadTimeout(5000);
        try {check(page.getResponseCode()==200,"Bundled web sender unavailable on Android");try(InputStream in=page.getInputStream()){ByteArrayOutputStream html=new ByteArrayOutputStream();byte[] buffer=new byte[4096];int n;while((n=in.read(buffer))!=-1)html.write(buffer,0,n);check(html.toString("UTF-8").contains("id=\"pair-form\""),"Sender assets missing in APK");}}finally{page.disconnect();}
        Activity target=activity;AtomicReference<ExoPlayer> current=new AtomicReference<>();long deadline=SystemClock.uptimeMillis()+45000;boolean played=false;
        while(SystemClock.uptimeMillis()<deadline){runOnMainSync(()->{try{ExoPlayer p=(ExoPlayer)field(target,"player");current.set(p);}catch(Exception e){throw new RuntimeException(e);}});AtomicReference<Boolean> moving=new AtomicReference<>(false);runOnMainSync(()->{ExoPlayer p=current.get();moving.set(p!=null&&p.getCurrentPosition()>500);});if(moving.get()){played=true;break;}Thread.sleep(200);}
        check(played,"Native local MP4 playback did not advance");
        post("/v1/control",new JSONObject().put("requestId","probe-pause").put("command","pause"),token);Thread.sleep(300);runOnMainSync(()->check(!current.get().getPlayWhenReady(),"Pause was ignored"));
        post("/v1/control",new JSONObject().put("requestId","probe-stop").put("command","stop"),token);Thread.sleep(300);runOnMainSync(()->{try{check(field(target,"player")==null,"Stop retained player");}catch(Exception e){throw new RuntimeException(e);}});
        progress("Encrypted HLS and sender session renewal");
        SessionPlaybackCheck.run(this,(StreamingActivity)target,token);
        progress("HLS playback, audio, captions, and grant renewal");
        HlsPlaybackCheck.run(this,(StreamingActivity)target);
        QueuePlaybackCheck.run(this,(StreamingActivity)target,token,"http://127.0.0.1:"+fixture.getListeningPort());
        progress("TV overlay, controller focus, and playlists");
        activity=TvInterfaceCheck.run(this,(StreamingActivity)target,home);Activity endTarget=activity;
        runOnMainSync(endTarget::finish);waitForIdleSync();
        long exitDeadline=SystemClock.uptimeMillis()+5000;AtomicReference<Boolean> destroyed=new AtomicReference<>(false);
        while(SystemClock.uptimeMillis()<exitDeadline){runOnMainSync(()->destroyed.set(endTarget.isDestroyed()));if(destroyed.get())break;Thread.sleep(100);}
        check(destroyed.get(),"Streaming Activity did not finish");
        awaitSender();
        check(post("/v1/participants",new JSONObject().put("command","leave"),token).optBoolean("left"),"An existing participant must be able to leave after exiting Streaming");
        result.putString("streaming","Native MP4/HLS, generic JavaScript iframe extraction, English-first audio/CC, repeated expiring grants, authenticated controls, queue order/completion/Next/stop, persistent sender across Home and player exit, QR placement, timed settings, YouTube quality switching, playlist drawer and Home dialogs passed");finish(Activity.RESULT_OK,result);
    }catch(Throwable e){try{android.graphics.Bitmap shot=getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES).takeScreenshot();if(shot!=null)try(OutputStream out=new FileOutputStream(new File(getTargetContext().getFilesDir(),"failure.png"))){shot.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);shot.recycle();}}catch(Exception ignored){}result.putString("failure",e.toString());finish(Activity.RESULT_CANCELED,result);}finally{if(fixture!=null)fixture.stop();if(activity!=null){Activity a=activity;runOnMainSync(a::finish);}}},"stream-probe").start();}
}
