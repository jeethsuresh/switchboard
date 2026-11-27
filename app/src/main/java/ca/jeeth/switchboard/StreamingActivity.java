package ca.jeeth.switchboard;

import android.app.*;
import android.os.*;
import android.content.*;
import android.content.SharedPreferences;
import android.net.nsd.*;
import android.view.*;
import android.widget.*;
import androidx.media3.common.*;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.ui.PlayerView;
import ca.jeeth.switchboard.cast.*;
import com.yausername.youtubedl_android.YoutubeDL;
import org.json.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

/** Receiver exists only while Streaming is visible. Home/Back immediately stop playback/listening. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public final class StreamingActivity extends Activity implements ReceiverServer.Commands {
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService resolver=Executors.newSingleThreadExecutor();
    private ReceiverServer server;
    private NsdManager nsd;
    private NsdManager.RegistrationListener registration;
    private ExoPlayer player;
    private PlayerView playerView;
    private LinearLayout waiting;
    private TextView address,status,pin;
    private Future<?> resolving;
    private String processId="";
    private int generation;
    private boolean active;
    private volatile String state="waiting",error="";
    private volatile long position;
    private SponsorSegments segments=new SponsorSegments(Collections.emptyList());
    private boolean skipSponsors=true;
    private final Runnable tick=new Runnable(){public void run(){
        if(!active)return;
        if(server!=null){String text="TV PIN   "+server.pin();if(!text.contentEquals(pin.getText()))pin.setText(text);}
        if(player!=null){position=player.getCurrentPosition();if(skipSponsors&&!player.isCurrentMediaItemLive()){
            long next=segments.skipTo(position,player.getDuration());if(next>position)player.seekTo(next);
        }}
        main.postDelayed(this,250);
    }};
    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        FrameLayout root=new FrameLayout(this);root.setBackgroundColor(DashboardView.BG);setContentView(root);
        playerView=new PlayerView(this);root.addView(playerView,new FrameLayout.LayoutParams(-1,-1));playerView.setVisibility(View.GONE);
        waiting=new LinearLayout(this);waiting.setOrientation(LinearLayout.VERTICAL);waiting.setGravity(Gravity.CENTER);waiting.setPadding(40,24,40,24);root.addView(waiting,new FrameLayout.LayoutParams(-1,-1));
        label("STREAMING",32);label("Send a video from Switchboard Send",22);
        address=label("",17);pin=label("",26);status=label("Waiting for a compatible device…",17);
        label("YouTube · Twitch · web video\nKeep the sender and TV on the same trusted network",15);
        Button revoke=new Button(this);revoke.setText("Forget paired devices");waiting.addView(revoke);revoke.setOnClickListener(v->new AlertDialog.Builder(this).setTitle("Forget all senders?").setMessage("Saved sender connections will need the TV PIN again.").setNegativeButton("Cancel",null).setPositiveButton("Forget",(d,w)->{server.revoke();pin.setText("TV PIN   "+server.pin());}).show());
        Button sponsors=new Button(this);sponsors.setText("SponsorBlock: on");waiting.addView(sponsors);sponsors.setOnClickListener(v->{skipSponsors=!skipSponsors;sponsors.setText("SponsorBlock: "+(skipSponsors?"on":"off"));});
        Button update=new Button(this);update.setText("Update video extractor");waiting.addView(update);update.setOnClickListener(v->{update.setEnabled(false);status.setText("Updating video extractor…");resolver.execute(()->{String result;try{YoutubeDL.getInstance().init(this);YoutubeDL.getInstance().updateYoutubeDL(this,YoutubeDL.UpdateChannel._STABLE);result="Video extractor is up to date";}catch(Exception e){result="Update failed. Check the TV’s internet connection.";}String text=result;main.post(()->{status.setText(text);update.setEnabled(true);});});});
        revoke.requestFocus();
    }
    private TextView label(String text,int size){TextView v=new TextView(this);v.setText(text);v.setTextColor(DashboardView.WHITE);v.setTextSize(size);v.setGravity(Gravity.CENTER);v.setPadding(0,5,0,5);waiting.addView(v);return v;}
    @Override protected void onStart(){super.onStart();active=true;state="waiting";error="";waiting.setVisibility(View.VISIBLE);playerView.setVisibility(View.GONE);
        SharedPreferences prefs=getSharedPreferences("streaming",MODE_PRIVATE);
        server=new ReceiverServer(new ReceiverServer.Storage(){public String get(String k){return prefs.getString(k,"");}public void put(String k,String v){prefs.edit().putString(k,v).commit();}},this);
        try{server.start(5000,false);try{register();}catch(RuntimeException ignored){}status.setText("Waiting for a compatible device…");}catch(Exception e){status.setText("Could not start receiver. Close Streaming and try again.");}
        address.setText(addresses()+"\nTV ID: "+server.id);pin.setText("TV PIN   "+server.pin());main.post(tick);
    }
    private String addresses(){List<String> urls=new ArrayList<>();try{for(NetworkInterface iface:Collections.list(NetworkInterface.getNetworkInterfaces()))for(InetAddress a:Collections.list(iface.getInetAddresses()))if(a instanceof Inet4Address&&!a.isLoopbackAddress()&&iface.isUp())urls.add("http://"+a.getHostAddress()+":"+ReceiverServer.PORT);}catch(Exception ignored){}return urls.isEmpty()?"Connect the TV to Wi-Fi or Ethernet":android.text.TextUtils.join("  ",urls);}
    private void register(){
        nsd=(NsdManager)getSystemService(NSD_SERVICE);NsdServiceInfo info=new NsdServiceInfo();info.setServiceName("Switchboard-"+server.id.substring(0,8));info.setServiceType("_switchboard._tcp.");info.setPort(ReceiverServer.PORT);info.setAttribute("id",server.id);info.setAttribute("protocol","1");
        registration=new NsdManager.RegistrationListener(){public void onServiceRegistered(NsdServiceInfo i){}public void onRegistrationFailed(NsdServiceInfo i,int e){}public void onServiceUnregistered(NsdServiceInfo i){}public void onUnregistrationFailed(NsdServiceInfo i,int e){}};
        nsd.registerService(info,NsdManager.PROTOCOL_DNS_SD,registration);
    }
    @Override public void accept(JSONObject request){main.post(()->{if(!active)return;try{switch(request.getString("command")){
        case "play":play(request);break;
        case "pause":if(player!=null)player.pause();break;
        case "resume":if(player!=null)player.play();break;
        case "seek":if(player!=null&&player.isCurrentMediaItemSeekable())player.seekTo((long)Math.min(request.getDouble("seconds")*1000,Math.max(0,player.getDuration())));break;
        case "stop":stopVideo();break;
    }}catch(Exception e){failed("Could not play that source. Try another video URL.");}});}
    @Override public JSONObject status(){try{return new JSONObject().put("state",state).put("error",error).put("positionSeconds",position/1000.0);}catch(JSONException e){throw new IllegalStateException(e);}}
    private void cancelResolve(){generation++;if(resolving!=null)resolving.cancel(true);if(!processId.isEmpty())YoutubeDL.getInstance().destroyProcessById(processId);processId="";}
    private void play(JSONObject request){
        cancelResolve();releasePlayer();waiting.setVisibility(View.VISIBLE);playerView.setVisibility(View.GONE);state="resolving";error="";status.setText("Opening video on the TV…");final int version=generation;processId=UUID.randomUUID().toString();final String job=processId;
        resolving=resolver.submit(()->{try{StreamResolver.Result result=StreamResolver.resolve(getApplicationContext(),request,job);main.post(()->{if(!active||generation!=version)return;
            segments=result.segments;player=new ExoPlayer.Builder(this).build();playerView.setPlayer(player);playerView.setVisibility(View.VISIBLE);waiting.setVisibility(View.GONE);playerView.requestFocus();
            player.addListener(new Player.Listener(){public void onPlayerError(PlaybackException e){failed("Playback failed. This stream may have expired or use an unsupported codec. Send its original page URL again.");}
                public void onPlaybackStateChanged(int s){state=s==Player.STATE_BUFFERING?"buffering":s==Player.STATE_ENDED?"ended":player.isPlaying()?"playing":"paused";}
                public void onIsPlayingChanged(boolean playing){state=playing?"playing":"paused";}});
            player.setMediaSource(result.source);player.prepare();player.play();
            if(!result.sponsorAvailable)Toast.makeText(this,"SponsorBlock unavailable for this video",Toast.LENGTH_LONG).show();
        });}catch(Exception e){main.post(()->{if(active&&generation==version)failed("Could not open this video. Check the URL, livestream availability, and internet connection. Try Update video extractor if YouTube changed.");});}});
        main.postDelayed(()->{if(active&&generation==version&&state.equals("resolving")){cancelResolve();failed("Video lookup timed out. Try again or update the extractor.");}},60000);
    }
    private void failed(String message){releasePlayer();error=message;state="error";playerView.setVisibility(View.GONE);waiting.setVisibility(View.VISIBLE);status.setText(message);waiting.getChildAt(6).requestFocus();}
    private void releasePlayer(){if(player!=null){playerView.setPlayer(null);player.release();player=null;}position=0;}
    private void stopVideo(){cancelResolve();releasePlayer();state="waiting";error="";playerView.setVisibility(View.GONE);waiting.setVisibility(View.VISIBLE);status.setText("Waiting for the next video…");}
    @Override public boolean dispatchKeyEvent(KeyEvent event){if(player!=null&&playerView.dispatchKeyEvent(event))return true;return super.dispatchKeyEvent(event);}
    @Override public void onBackPressed(){if(player!=null||state.equals("resolving"))stopVideo();else super.onBackPressed();}
    @Override protected void onStop(){active=false;main.removeCallbacksAndMessages(null);cancelResolve();releasePlayer();if(server!=null)server.stop();if(nsd!=null&&registration!=null)try{nsd.unregisterService(registration);}catch(Exception ignored){}super.onStop();}
    @Override protected void onDestroy(){resolver.shutdownNow();super.onDestroy();}
}
