package ca.jeeth.switchboard;

import android.app.*;
import android.os.*;
import android.view.*;
import androidx.media3.common.*;
import androidx.media3.exoplayer.ExoPlayer;
import fi.iki.elonen.NanoHTTPD;
import org.json.*;
import java.io.*;
import java.lang.reflect.Field;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;

/** Actual HLS audio/CC decoding, generic JS extraction, repeated grants and cancellation. */
@androidx.annotation.OptIn(markerClass=androidx.media3.common.util.UnstableApi.class)
final class HlsPlaybackCheck {
    private final Instrumentation probe;private final StreamingActivity activity;
    private volatile int token,grants,denied;private String base;
    private volatile boolean liveFixture;private volatile long programStart;
    private HlsPlaybackCheck(Instrumentation probe,StreamingActivity activity){this.probe=probe;this.activity=activity;}
    private Object field(Object o,String name)throws Exception{Field f=o.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(o);}
    private <T>T main(Callable<T> task)throws Exception{AtomicReference<T> result=new AtomicReference<>();AtomicReference<Throwable> error=new AtomicReference<>();probe.runOnMainSync(()->{try{result.set(task.call());}catch(Throwable e){error.set(e);}});if(error.get()!=null)throw new AssertionError(error.get());return result.get();}
    private ExoPlayer player()throws Exception{return (ExoPlayer)field(activity,"player");}
    private void check(boolean b,String why){if(!b)throw new AssertionError(why);}
    private void await(Callable<Boolean> condition,String why)throws Exception{long until=SystemClock.uptimeMillis()+45000;do{if(main(condition))return;Thread.sleep(50);}while(SystemClock.uptimeMillis()<until);throw new AssertionError(why+" · "+activity.status());}
    private boolean selected(int type,String language)throws Exception{ExoPlayer p=player();if(p==null)return false;for(Tracks.Group g:p.getCurrentTracks().getGroups())if(g.getType()==type)for(int i=0;i<g.length;i++)if(g.isTrackSelected(i)&&(language==null||language.equals(g.getTrackFormat(i).language)))return true;return false;}
    private void choose(boolean text,String name)throws Exception{
        int target=main(()->{PlaybackTracks controls=(PlaybackTracks)field(activity,"tracks");if(text)controls.showCaptions();else controls.showAudio();AlertDialog dialog=(AlertDialog)field(controls,"dialog");check(dialog!=null&&dialog.isShowing(),"Track dialog missing");android.widget.ListView list=dialog.getListView();int found=-1;for(int i=0;i<list.getCount();i++)if(list.getItemAtPosition(i).toString().contains(name))found=i;check(found>=0,"Missing track: "+name);check(list.requestFocus(),"Track list lacks remote focus");return found;});
        Thread.sleep(150);
        for(int attempt=0;attempt<12;attempt++){int selected=main(()->((AlertDialog)field(field(activity,"tracks"),"dialog")).getListView().getSelectedItemPosition());if(selected==target)break;probe.sendKeyDownUpSync(selected<target?KeyEvent.KEYCODE_DPAD_DOWN:KeyEvent.KEYCODE_DPAD_UP);Thread.sleep(70);}
        check(main(()->((AlertDialog)field(field(activity,"tracks"),"dialog")).getListView().getSelectedItemPosition())==target,"D-pad could not focus "+name);
        probe.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);Thread.sleep(150);
        check(main(()->!((AlertDialog)field(field(activity,"tracks"),"dialog")).isShowing()),"D-pad selection did not close the track dialog");
    }
    private NanoHTTPD.Response serve(NanoHTTPD.IHTTPSession session){try{
        String path=session.getUri();
        if(path.equals("/script-with-player"))return NanoHTTPD.newFixedLengthResponse("<html><iframe src='https://www.youtube.com/embed/switchboard-fixture'></iframe><iframe src='/embedded'></iframe></html>");
        if(path.equals("/script"))return NanoHTTPD.newFixedLengthResponse("<html><iframe src='/embedded'></iframe></html>");
        if(path.equals("/embedded"))return NanoHTTPD.newFixedLengthResponse("<html><video muted></video><button class='play-button' onclick=\"fetch('/grant').then(r=>r.text()).then(u=>document.querySelector('video').src=u)\">Play</button></html>");
        if(path.equals("/grant"))return NanoHTTPD.newFixedLengthResponse(base+"/entry.m3u8");
        if(path.equals("/entry.m3u8")||path.equals("/live.m3u8")){synchronized(this){token++;grants++;}NanoHTTPD.Response r=NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.REDIRECT,"text/plain","");r.addHeader("Location",base+"/grant/"+token+"/master.m3u8");r.addHeader("Cache-Control","no-store");return r;}
        if(path.startsWith("/grant/")){String[] parts=path.split("/",5);int grant=Integer.parseInt(parts[2]);if(grant!=token){denied++;return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.FORBIDDEN,"text/plain","Grant expired");}String asset="hls/"+path.substring(("/grant/"+grant+"/").length());InputStream in=probe.getContext().getAssets().open(asset);if(liveFixture&&path.endsWith("index.m3u8")){ByteArrayOutputStream bytes=new ByteArrayOutputStream();byte[] b=new byte[2048];int n;while((n=in.read(b))!=-1)bytes.write(b,0,n);in.close();String text=bytes.toString("UTF-8").replace("#EXT-X-ENDLIST","").replace("#EXT-X-PLAYLIST-TYPE:VOD","");int first=text.indexOf("#EXTINF");text=text.substring(0,first)+"#EXT-X-PROGRAM-DATE-TIME:"+java.time.Instant.ofEpochMilli(programStart).toString()+"\n"+text.substring(first);in=new ByteArrayInputStream(text.getBytes("UTF-8"));}return NanoHTTPD.newChunkedResponse(NanoHTTPD.Response.Status.OK,path.endsWith(".m3u8")?"application/vnd.apple.mpegurl":path.endsWith(".vtt")?"text/vtt":"video/mp2t",in);}
    }catch(Exception ignored){}return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.NOT_FOUND,"text/plain","");}
    private void execute()throws Exception{
        probe.setInTouchMode(false);probe.waitForIdleSync();
        NanoHTTPD fixture=new NanoHTTPD(0){public Response serve(IHTTPSession session){return HlsPlaybackCheck.this.serve(session);}};fixture.start(5000,true);base="http://127.0.0.1:"+fixture.getListeningPort();
        try{
            JSONObject extracted=HtmlMediaExtractor.resolve(probe.getTargetContext(),base+"/script-with-player");check(extracted.optString("protocol").startsWith("m3u8"),"Generic iframe/JS player did not yield HLS");check(extracted.getString("url").equals(base+"/entry.m3u8"),"Generic detector chose an unrelated URL");
            StreamResolver.Result resolved=StreamResolver.resolve(probe.getTargetContext(),new JSONObject().put("url",base+"/script"),"html-fixture");check(resolved.info.optString("protocol").startsWith("m3u8"),"Maintained-extractor to browser fallback did not resolve the script-created stream");
            activity.accept(new JSONObject().put("command","play").put("url",base+"/script").put("senderName","HLS test"));
            await(()->{ExoPlayer p=player();if(p==null)return false;p.setVolume(0);return p.getPlaybackState()==Player.STATE_READY&&p.getCurrentPosition()>500&&selected(C.TRACK_TYPE_AUDIO,"en");},"HLS did not start in English despite Spanish being manifest default");
            check(main(()->!selected(C.TRACK_TYPE_TEXT,null)),"Captions must initially be off");
            choose(false,"Spanish");check(main(()->field(field(activity,"tracks"),"audioLanguage")).equals("es"),"Spanish dialog action did not run");await(()->selected(C.TRACK_TYPE_AUDIO,"es"),"Audio selection did not change to Spanish");
            choose(true,"English");await(()->selected(C.TRACK_TYPE_TEXT,"en"),"English captions did not select");
            await(()->!player().getCurrentCues().cues.isEmpty(),"Selected VTT captions were not rendered");
            main(()->{player().pause();player().seekTo(65000);return null;});await(()->player().getPlaybackState()==Player.STATE_READY&&player().getCurrentPosition()>=64900,"Initial seek failed");
            int before=grants;token++;
            main(()->{player().seekTo(1000);return null;});
            await(()->grants>before&&player()!=null&&player().getPlaybackState()==Player.STATE_READY&&player().getCurrentPosition()>=900&&player().getCurrentPosition()<2000,"Expired HLS did not reacquire the original page and preserve position");
            check(main(()->!player().getPlayWhenReady()&&selected(C.TRACK_TYPE_AUDIO,"es")&&selected(C.TRACK_TYPE_TEXT,"en")),"Renewal lost pause/audio/caption choices");
            int first=grants;token++;main(()->{player().seekTo(80000);return null;});
            await(()->grants>first&&player()!=null&&player().getPlaybackState()==Player.STATE_READY&&player().getCurrentPosition()>=79900,"Second expired grant did not renew");
            check(denied>0,"Fixture did not exercise actual HTTP expiry");
            main(()->{player().play();return null;});await(()->player().getCurrentPosition()>80500,"Renewed stream did not resume decoded playback");
            choose(true,"Off");await(()->!selected(C.TRACK_TYPE_TEXT,null),"CC Off did not disable captions");
            token++;main(()->{player().seekTo(1000);return null;});activity.accept(new JSONObject().put("command","stop"));Thread.sleep(1500);check(main(()->player()==null),"Stopped video was resurrected by a stale renewal");
            activity.accept(new JSONObject().put("command","play").put("url",base+"/entry.m3u8"));await(()->{ExoPlayer p=player();if(p==null)return false;p.setVolume(0);return p.getPlaybackState()==Player.STATE_READY&&selected(C.TRACK_TYPE_AUDIO,"en");},"New video did not reset preferred audio to English");

            liveFixture=true;programStart=System.currentTimeMillis()-90000;
            activity.accept(new JSONObject().put("command","play").put("url",base+"/live.m3u8"));
            await(()->{ExoPlayer p=player();if(p==null)return false;p.setVolume(0);return p.getPlaybackState()==Player.STATE_READY&&p.isCurrentMediaItemLive();},"Live HLS did not start");
            main(()->{player().pause();player().seekTo(20000);return null;});await(()->player().getPlaybackState()==Player.STATE_READY,"Live DVR seek failed");
            long expected=main(()->player().getCurrentTimeline().getWindow(0,new Timeline.Window()).windowStartTimeMs+89000);int liveGrant=grants;token++;programStart+=12000;
            main(()->{player().seekTo(89000);return null;});
            await(()->grants>liveGrant&&player()!=null&&player().getPlaybackState()==Player.STATE_READY&&Math.abs(player().getCurrentTimeline().getWindow(0,new Timeline.Window()).windowStartTimeMs+player().getCurrentPosition()-expected)<1500,"Live grant did not renew at the same program timestamp across a shifted window");
            check(main(()->!player().getPlayWhenReady()),"Live renewal lost pause");
        }finally{activity.accept(new JSONObject().put("command","stop"));fixture.stop();}
    }
    static void run(Instrumentation probe,StreamingActivity activity)throws Exception{new HlsPlaybackCheck(probe,activity).execute();}
}
