package ca.jeeth.switchboard;

import android.app.Instrumentation;
import android.os.SystemClock;
import androidx.media3.exoplayer.ExoPlayer;
import ca.jeeth.switchboard.cast.ReceiverServer;
import org.json.*;
import java.net.*;
import java.io.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

/** Actual player completion/Next checks using only the local synthetic MP4 fixture. */
@androidx.annotation.OptIn(markerClass=androidx.media3.common.util.UnstableApi.class)
final class QueuePlaybackCheck {
    private final Instrumentation probe;
    private final StreamingActivity activity;
    private final String token,base;
    private QueuePlaybackCheck(Instrumentation p,StreamingActivity a,String token,String base){probe=p;activity=a;this.token=token;this.base=base;}
    private Object field(Object obj,String name)throws Exception{Field f=obj.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(obj);}
    private void check(boolean valid,String why){if(!valid)throw new AssertionError(why);}
    private JSONObject post(String path,JSONObject body)throws Exception{
        body.put("requestId",UUID.randomUUID().toString());HttpURLConnection c=(HttpURLConnection)new URL("http://127.0.0.1:8787/v1/"+path).openConnection();
        c.setConnectTimeout(5000);c.setReadTimeout(5000);c.setRequestMethod("POST");c.setRequestProperty("Authorization","Bearer "+token);c.setRequestProperty("Content-Type","application/json");
        byte[] data=body.toString().getBytes("UTF-8");c.setFixedLengthStreamingMode(data.length);c.setDoOutput(true);
        try{try(OutputStream out=c.getOutputStream()){out.write(data);}check(c.getResponseCode()/100==2,"Queue HTTP "+c.getResponseCode());
            ByteArrayOutputStream out=new ByteArrayOutputStream();try(InputStream in=c.getInputStream()){byte[] b=new byte[2048];int n;while((n=in.read(b))!=-1)out.write(b,0,n);}return new JSONObject(out.toString("UTF-8"));
        }finally{c.disconnect();}
    }
    private void control(String command)throws Exception{post("control",new JSONObject().put("command",command));}
    private JSONObject queue()throws Exception{return ((ReceiverServer)field(activity,"server")).queue();}
    private void add(String name)throws Exception{post("queue",new JSONObject().put("command","add").put("url",base+"/"+name+".mp4").put("title",name));}
    private void decoded(String name)throws Exception{
        String url=base+"/"+name+".mp4";long until=SystemClock.uptimeMillis()+15000;AtomicReference<Boolean> ready=new AtomicReference<>(false);
        while(SystemClock.uptimeMillis()<until){probe.runOnMainSync(()->{try{ExoPlayer p=(ExoPlayer)field(activity,"player");ready.set(url.equals(activity.status().optString("url"))&&p!=null&&p.isPlaying()&&p.getCurrentPosition()>150&&p.getVideoDecoderCounters()!=null&&p.getVideoDecoderCounters().renderedOutputBufferCount>0);}catch(Exception e){throw new RuntimeException(e);}});if(ready.get())return;Thread.sleep(50);}
        throw new AssertionError("Queued video did not decode: "+name+"; "+activity.status());
    }
    private void execute()throws Exception{
        check(queue().getJSONArray("items").length()==0,"Use an empty queue for the fixture test");
        try{
            add("first");decoded("first");control("pause");Thread.sleep(150);
            add("second");add("third");JSONObject saved=queue();JSONArray items=saved.getJSONArray("items");check(items.length()==2,"Paused playback must retain pending videos");
            post("queue",new JSONObject().put("command","move").put("id",items.getJSONObject(1).getString("id")).put("beforeId",items.getJSONObject(0).getString("id")).put("revision",saved.getLong("revision")));
            control("resume");decoded("third");control("pause");Thread.sleep(150);
            check(queue().getJSONArray("items").getJSONObject(0).getString("title").equals("second"),"Completion must follow shared order");
            control("next");decoded("second");control("pause");Thread.sleep(150);
            add("saved");control("stop");Thread.sleep(200);
            saved=queue();check(saved.getJSONArray("items").length()==1,"Stop must retain pending queue");
            post("queue",new JSONObject().put("command","remove").put("id",saved.getJSONArray("items").getJSONObject(0).getString("id")).put("revision",saved.getLong("revision")));
            Thread.sleep(250);check(activity.status().getString("state").equals("waiting"),"Editing a stopped queue must not replay media");
        }finally{
            if(activity.status().optString("url").startsWith(base))control("stop");
            // Remove only this test's remaining entries, preserving other senders' additions.
            for(int attempt=0;attempt<100;attempt++){
                JSONObject snapshot=queue();JSONArray items=snapshot.getJSONArray("items");JSONObject own=null;
                for(int i=0;i<items.length();i++)if(items.getJSONObject(i).getString("url").startsWith(base+"/")){own=items.getJSONObject(i);break;}
                if(own==null)break;
                post("queue",new JSONObject().put("command","remove").put("id",own.getString("id")).put("revision",snapshot.getLong("revision")));
            }
        }
    }
    static void run(Instrumentation probe,StreamingActivity activity,String token,String base)throws Exception{new QueuePlaybackCheck(probe,activity,token,base).execute();}
}
