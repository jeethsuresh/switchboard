package ca.jeeth.switchboard;

import android.app.*;
import android.content.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.common.Player;
import ca.jeeth.switchboard.cast.*;
import fi.iki.elonen.NanoHTTPD;
import org.json.*;
import java.net.*;
import java.io.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;

/** Muted synthetic media only. Checks real buttons, drawer focus/continuity, dialogs and Home. */
@androidx.annotation.OptIn(markerClass=androidx.media3.common.util.UnstableApi.class)
final class TvInterfaceCheck {
    private final Instrumentation probe;
    private StreamingActivity activity;
    private String token,clientId,playlistId="";
    private TvInterfaceCheck(Instrumentation probe,StreamingActivity activity){this.probe=probe;this.activity=activity;}
    private Object field(Object target,String name)throws Exception{Field f=target.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(target);}
    private <T>T main(Callable<T> task)throws Exception{AtomicReference<T> value=new AtomicReference<>();AtomicReference<Throwable> error=new AtomicReference<>();probe.runOnMainSync(()->{try{value.set(task.call());}catch(Throwable e){error.set(e);}});if(error.get()!=null)throw new AssertionError(error.get());return value.get();}
    private void check(boolean value,String message){if(!value)throw new AssertionError(message);}
    private JSONObject post(String path,JSONObject body,boolean auth)throws Exception{
        HttpURLConnection c=(HttpURLConnection)new URL("http://127.0.0.1:8787/v1/"+path).openConnection();c.setConnectTimeout(5000);c.setReadTimeout(5000);c.setRequestMethod("POST");c.setRequestProperty("Content-Type","application/json");if(auth)c.setRequestProperty("Authorization","Bearer "+token);body.put("requestId",UUID.randomUUID().toString());byte[] data=body.toString().getBytes("UTF-8");c.setFixedLengthStreamingMode(data.length);c.setDoOutput(true);
        try{try(OutputStream out=c.getOutputStream()){out.write(data);}check(c.getResponseCode()/100==2,"HTTP "+c.getResponseCode());ByteArrayOutputStream out=new ByteArrayOutputStream();try(InputStream in=c.getInputStream()){byte[] b=new byte[2048];int n;while((n=in.read(b))!=-1)out.write(b,0,n);}return new JSONObject(out.toString("UTF-8"));}finally{c.disconnect();}
    }
    private ReceiverServer receiver()throws Exception{return (ReceiverServer)field(activity,"server");}
    private androidx.media3.ui.PlayerView controller() throws Exception { return (androidx.media3.ui.PlayerView)field(activity,"playerView"); }
    private PlaylistPanel panel()throws Exception{return (PlaylistPanel)field(activity,"playlistPanel");}
    private ExoPlayer player()throws Exception{return (ExoPlayer)field(activity,"player");}
    private void click(String tag)throws Exception{main(()->{View button=activity.getWindow().getDecorView().findViewWithTag(tag);check(button!=null&&button.isEnabled(),"Missing enabled TV control: "+tag);button.performClick();return null;});Thread.sleep(100);}
    private void clickField(String name)throws Exception{main(()->{View button=(View)field(activity,name);check(button.isShown()&&button.isEnabled()&&button.requestFocus(),"TV control must be visible, enabled and focused: "+name);return null;});probe.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);Thread.sleep(150);}
    private void waitReady()throws Exception{long until=SystemClock.uptimeMillis()+15000;while(SystemClock.uptimeMillis()<until){if(main(()->{ExoPlayer p=player();if(p==null)return false;p.setVolume(0);return p.getPlaybackState()==Player.STATE_READY&&p.getVideoDecoderCounters()!=null&&p.getVideoDecoderCounters().renderedOutputBufferCount>0;}))return;Thread.sleep(30);}throw new AssertionError("Native fixture did not decode with seek controls ready");}
    private void editDialog(String value,boolean save)throws Exception{main(()->{AlertDialog dialog=(AlertDialog)field(panel(),"editor");check(dialog!=null&&dialog.isShowing(),"Native editor not shown");View focus=dialog.getWindow().getDecorView().findFocus();check(focus instanceof EditText,"Name editor lacks input focus");((EditText)focus).setText(value);dialog.getButton(save?AlertDialog.BUTTON_POSITIVE:AlertDialog.BUTTON_NEGATIVE).performClick();return null;});Thread.sleep(150);}
    private void capture(String name)throws Exception{android.graphics.Bitmap shot=probe.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES).takeScreenshot();check(shot!=null,"Screenshot unavailable");try(OutputStream out=new FileOutputStream(new File(probe.getTargetContext().getFilesDir(),name))){shot.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);}finally{shot.recycle();}}
    private void verifyQuality(String base) throws Exception {
        main(() -> {
            PlaybackTracks tracks = (PlaybackTracks) field(activity, "tracks");
            Button quality = (Button) field(tracks, "qualityButton");
            check(quality.getVisibility() == View.GONE, "The quality picker should be hidden for a generic video");

            // Use local video files in the same result shape as the YouTube extractor.
            StreamResolver.Result original = (StreamResolver.Result) field(activity, "currentResult");
            JSONObject high = youtubeFormat(base + "/controls.mp4", 320, 180);
            JSONObject low = youtubeFormat(base + "/quality-low.mp4", 160, 90);
            JSONObject info = new JSONObject(high.toString()).put("extractor_key", "Youtube")
                .put("formats", new JSONArray().put(low).put(high));
            StreamResolver.videoChoices(info);
            check(YoutubeQuality.options(new JSONObject(info.toString())).size() == 2,
                "The YouTube fallback must retain both playable resolutions in its cacheable metadata");
            Field result = StreamingActivity.class.getDeclaredField("currentResult");
            result.setAccessible(true);
            result.set(activity, new StreamResolver.Result(info, original.source, original.segments, original.sponsorAvailable, original.protection));
            player().setPlaybackSpeed(1.25f);
            return null;
        });
        ExoPlayer original = main(this::player);
        selectQuality("90p");
        awaitQuality(90, original);
        selectQuality("Auto");
        awaitQuality(180, original);
        main(() -> {
            player().setPlaybackSpeed(1f);
            if (((View) field(activity, "settingsDrawer")).isShown()) activity.onBackPressed();
            return null;
        });
    }

    private JSONObject youtubeFormat(String url, int width, int height) throws JSONException {
        return new JSONObject().put("url", url).put("height", height).put("width", width)
            .put("protocol", "http").put("vcodec", "avc1.42001e").put("acodec", "mp4a.40.2");
    }

    private void selectQuality(String choice) throws Exception {
        main(() -> {
            View drawer = (View) field(activity, "settingsDrawer");
            if (!drawer.isShown()) {
                controller().showController();
                ((View) field(activity, "settingsButton")).performClick();
            }
            PlaybackTracks tracks = (PlaybackTracks) field(activity, "tracks");
            View quality = (View) field(tracks, "qualityButton");
            check(quality.isShown() && quality.isEnabled() && quality.requestFocus(), "YouTube quality must take focus");
            return null;
        });
        // Finish the drawer's focus/layout pass before delivering the OK key.
        probe.waitForIdleSync();
        probe.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
        AlertDialog dialog = awaitQualityDialog(choice);
        main(() -> {
            ListView options = dialog.getListView();
            for (int i = 0; i < options.getCount(); i++) {
                if (choice.equals(options.getItemAtPosition(i))) {
                    options.performItemClick(null, i, options.getItemIdAtPosition(i));
                    return null;
                }
            }
            throw new AssertionError("Missing quality " + choice);
        });
    }

    private AlertDialog awaitQualityDialog(String choice) throws Exception {
        long deadline = SystemClock.uptimeMillis() + 1500;
        while (SystemClock.uptimeMillis() < deadline) {
            AlertDialog dialog = main(() -> {
                PlaybackTracks tracks = (PlaybackTracks) field(activity, "tracks");
                AlertDialog candidate = (AlertDialog) field(tracks, "dialog");
                return candidate != null && candidate.isShowing() ? candidate : null;
            });
            if (dialog != null) return dialog;
            Thread.sleep(30);
        }
        throw new AssertionError("Remote OK did not open the quality picker for " + choice);
    }

    private void awaitQuality(int height, ExoPlayer original) throws Exception {
        long deadline = SystemClock.uptimeMillis() + 10000;
        while (SystemClock.uptimeMillis() < deadline) {
            if (main(() -> player().getPlaybackState() == Player.STATE_READY
                    && player().getVideoSize().height == height)) {
                check(main(() -> player() == original
                    && !player().getPlayWhenReady()
                    && Math.abs(player().getCurrentPosition() - 12000) < 500
                    && player().getPlaybackParameters().speed == 1.25f),
                    "Changing quality must preserve player, position, pause and speed");
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("Video did not switch to " + height + "p");
    }

    private StreamingActivity execute(MainActivity existingHome)throws Exception{
        // The CI phone emulator starts in touch mode; TV remotes use focus mode.
        probe.setInTouchMode(false);probe.waitForIdleSync();
        NanoHTTPD fixture=new NanoHTTPD(0){public Response serve(IHTTPSession s){try{return newChunkedResponse(Response.Status.OK,"video/mp4",probe.getContext().getAssets().open(s.getUri().equals("/quality-low.mp4")?"quality-low.mp4":"controls-fixture.mp4"));}catch(Exception e){return newFixedLengthResponse("");}}};fixture.start(5000,true);
        String base="http://127.0.0.1:"+fixture.getListeningPort(),name="Fixture "+UUID.randomUUID().toString().substring(0,6);
        clientId="ui-probe-"+UUID.randomUUID();token=post("join",new JSONObject().put("clientId",clientId).put("name","Interface tester"),false).getString("token");
        try{
            main(()->{activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);return null;});
            post("play",new JSONObject().put("url",base+"/controls.mp4").put("title","Control fixture"),true);waitReady();
            main(()->{player().pause();player().seekTo(12000);return null;});waitReady();
            main(()->{
                controller().showController();
                View play = controller().findViewById(androidx.media3.ui.R.id.exo_play_pause);
                check(play.requestFocus(), "Native play control must take focus");
                return null;
            });
            probe.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN);
            check(main(()->((View)field(activity,"playlistsButton")).hasFocus()), "D-pad Down must reach Playlists");
            probe.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
            check(main(()->((View)field(activity,"settingsButton")).hasFocus()), "Settings must sit next to Playlists");
            check(main(()->((View)field(activity,"playerCode")).isShown()), "Player must show the sender QR");
            clickField("settingsButton");
            View drawer=main(()->(View)field(activity,"settingsDrawer"));
            check(main(()->drawer.isShown() && drawer.hasFocus()), "Settings drawer must take focus");
            Thread.sleep(1700);
            probe.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN);
            Thread.sleep(1700);
            check(main(drawer::isShown), "A remote navigation key must restart the idle period");
            Thread.sleep(1500);
            check(main(()->!drawer.isShown() && !controller().isControllerFullyVisible()), "Settings and controller must expire together while a button is highlighted");
            verifyQuality(base);
            main(()->{controller().showController();return null;});
            main(()->{player().seekTo(12000);player().play();return null;});waitReady();ExoPlayer original=main(this::player);
            clickField("playlistsButton");check(main(()->panel().getVisibility()==View.VISIBLE&&panel().hasFocus()&&!((androidx.media3.ui.PlayerView)field(activity,"playerView")).getUseController()),"Drawer must own focus");
            check(main(()->((View)field(panel(),"senderCode")).isShown()), "Playlist drawer must show the sender QR");
            capture("playlist-drawer.png");long before=main(()->player().getCurrentPosition());Thread.sleep(700);check(main(()->player()==original&&player().isPlaying()&&player().getCurrentPosition()>before+300),"Drawer must preserve active playback and surface");
            main(()->{activity.onBackPressed();return null;});check(main(()->panel().getVisibility()==View.GONE&&player()==original&&((View)field(activity,"playlistsButton")).hasFocus()),"Back must close drawer and restore its button");
            main(()->{player().pause();return null;});clickField("playlistsButton");click("tab:saved");click("library:new");editDialog(name,true);
            JSONArray all=receiver().playlists().getJSONArray("playlists");for(int i=0;i<all.length();i++)if(all.getJSONObject(i).getString("name").equals(name))playlistId=all.getJSONObject(i).getString("id");check(!playlistId.isEmpty(),"Native Create playlist failed");
            click("playlist:"+playlistId);click("detail:current");check(receiver().playlist(playlistId).getJSONArray("items").length()==1,"Drawer must add the current original video");
            receiver().ownerPlaylist(new JSONObject().put("command","add").put("playlistId",playlistId).put("url",base+"/second.mp4").put("title","Second"));main(()->{panel().refresh(true);return null;});
            JSONArray videos=receiver().playlist(playlistId).getJSONArray("items");String second=videos.getJSONObject(1).getString("id");click("video:"+second+":up");check(receiver().playlist(playlistId).getJSONArray("items").getJSONObject(0).getString("id").equals(second),"Drawer reordering failed");
            main(()->{activity.onBackPressed();activity.onBackPressed();return null;});check(main(()->panel().getVisibility()==View.GONE&&player()==original&&!player().getPlayWhenReady()),"Managing paused media must not resume it");
            main(()->{activity.finish();return null;});probe.waitForIdleSync();Thread.sleep(200);
            // The Home-origin probe already has a singleTask MainActivity below Streaming.
            // startActivitySync waits for a new instance and would hang when Android reuses it.
            MainActivity home = existingHome != null ? existingHome
                : (MainActivity) probe.startActivitySync(new Intent(probe.getTargetContext(), MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            probe.waitForIdleSync();
            Instrumentation.ActivityMonitor monitor=probe.addMonitor(StreamingActivity.class.getName(),null,false);
            main(()->{Object dashboard=field(home,"dashboard");Map<?,?> cards=(Map<?,?>)field(dashboard,"cards");View playlists=(View)cards.get(HomeNavigation.PLAYLISTS);check(playlists!=null,"Home needs a Playlists entry");playlists.performClick();return null;});
            Activity opened=monitor.waitForActivityWithTimeout(10000);probe.removeMonitor(monitor);check(opened instanceof StreamingActivity,"Home Playlists did not open its manager");activity=(StreamingActivity)opened;probe.waitForIdleSync();
            main(()->{activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);return null;});check(main(()->panel().getVisibility()==View.VISIBLE&&panel().section().equals("saved")),"Home must open saved playlists directly");
            click("playlist:"+playlistId);click("detail:rename");editDialog(name+" renamed",true);check(receiver().playlist(playlistId).getString("name").equals(name+" renamed"),"Home manager rename failed");
            click("video:"+second+":play");waitReady();check(main(()->panel().isShown()&&panel().hasFocus()&&player().isPlaying()),"Starting a saved video must preserve drawer focus");
            capture("saved-playlists.png");click("detail:delete");main(()->{((AlertDialog)field(panel(),"editor")).getButton(AlertDialog.BUTTON_NEGATIVE).performClick();return null;});check(receiver().playlist(playlistId).getJSONArray("items").length()==2,"Cancelled delete must preserve videos");
            click("detail:delete");main(()->{((AlertDialog)field(panel(),"editor")).getButton(AlertDialog.BUTTON_POSITIVE).performClick();return null;});playlistId="";
            return activity;
        }finally{
            try{if(!playlistId.isEmpty()){JSONObject detail=receiver().playlist(playlistId);receiver().ownerPlaylist(new JSONObject().put("command","delete").put("playlistId",playlistId).put("revision",detail.getLong("revision")));}receiver().removeParticipant(clientId);}catch(Exception ignored){}
            fixture.stop();
        }
    }
    static StreamingActivity run(Instrumentation probe,StreamingActivity activity)throws Exception{return run(probe,activity,null);}
    static StreamingActivity run(Instrumentation probe, StreamingActivity activity, MainActivity home) throws Exception {
        return new TvInterfaceCheck(probe,activity).execute(home);
    }
}
