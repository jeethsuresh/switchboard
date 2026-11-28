package ca.jeeth.switchboard;

import android.app.*;
import android.os.*;
import android.content.*;
import android.content.SharedPreferences;
import android.net.nsd.*;
import android.net.*;
import android.graphics.Bitmap;
import com.google.zxing.common.BitMatrix;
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
    private ImageView qr;
    private Button revoke;
    private ConnectivityManager connectivity;
    private ConnectivityManager.NetworkCallback networkChanges;
    private String senderAddress;
    private Future<?> resolving;
    private String processId="";
    private int generation;
    private boolean active;
    private volatile String state="waiting",error="";
    private volatile long position;
    private volatile String currentTitle="",currentUrl="";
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
        waiting=new LinearLayout(this);waiting.setOrientation(LinearLayout.VERTICAL);waiting.setGravity(Gravity.CENTER);waiting.setPadding(dp(32),dp(12),dp(32),dp(12));root.addView(waiting,new FrameLayout.LayoutParams(-1,-1));
        label("STREAMING",28);label("Scan to send a video",22);
        LinearLayout connect=new LinearLayout(this);connect.setGravity(Gravity.CENTER);waiting.addView(connect,new LinearLayout.LayoutParams(-1,dp(216)));
        qr=new ImageView(this);qr.setScaleType(ImageView.ScaleType.FIT_CENTER);qr.setContentDescription("Scan to open the Switchboard sender");connect.addView(qr,new LinearLayout.LayoutParams(dp(200),dp(200)));
        LinearLayout details=new LinearLayout(this);details.setOrientation(LinearLayout.VERTICAL);details.setGravity(Gravity.CENTER_VERTICAL);details.setPadding(dp(28),0,0,0);connect.addView(details,new LinearLayout.LayoutParams(dp(440),-1));
        address=label(details,"Connect the TV to Wi-Fi or Ethernet",19);address.setTextIsSelectable(false);
        pin=label(details,"",26);status=label(details,"Waiting for a compatible device…",17);
        label("Open the link on the same network, then enter the TV PIN.\nYouTube · Twitch · web video · no sender app needed",15);
        LinearLayout actions=new LinearLayout(this);actions.setGravity(Gravity.CENTER);waiting.addView(actions);
        revoke=new Button(this);revoke.setText("Forget paired devices");actions.addView(revoke);revoke.setOnClickListener(v->new AlertDialog.Builder(this).setTitle("Forget all senders?").setMessage("Saved sender connections will need the TV PIN again.").setNegativeButton("Cancel",null).setPositiveButton("Forget",(d,w)->{server.revoke();pin.setText("TV PIN   "+server.pin());}).show());
        Button sponsors=new Button(this);sponsors.setText("SponsorBlock: on");actions.addView(sponsors);sponsors.setOnClickListener(v->{skipSponsors=!skipSponsors;sponsors.setText("SponsorBlock: "+(skipSponsors?"on":"off"));});
        Button update=new Button(this);update.setText("Update video extractor");actions.addView(update);update.setOnClickListener(v->{update.setEnabled(false);status.setText("Updating video extractor…");resolver.execute(()->{String result;try{YoutubeDL.getInstance().init(this);YoutubeDL.getInstance().updateYoutubeDL(this,YoutubeDL.UpdateChannel._STABLE);result="Video extractor is up to date";}catch(Exception e){result="Update failed. Check the TV’s internet connection.";}String text=result;main.post(()->{status.setText(text);update.setEnabled(true);});});});
        Button next=new Button(this);next.setText("Next video");actions.addView(next);next.setOnClickListener(v->nextVideo(true));
        revoke.requestFocus();
    }
    private int dp(int value){return Math.round(value*getResources().getDisplayMetrics().density);}
    private TextView label(String text,int size){return label(waiting,text,size);}
    private TextView label(LinearLayout parent,String text,int size){TextView v=new TextView(this);v.setText(text);v.setTextColor(DashboardView.WHITE);v.setTextSize(size);v.setGravity(parent==waiting?Gravity.CENTER:Gravity.START);v.setPadding(0,dp(5),0,dp(5));parent.addView(v);return v;}
    @Override protected void onStart(){super.onStart();active=true;state="waiting";error="";waiting.setVisibility(View.VISIBLE);playerView.setVisibility(View.GONE);
        SharedPreferences prefs=getSharedPreferences("streaming",MODE_PRIVATE);
        server=new ReceiverServer(new ReceiverServer.Storage(){public String get(String k){return prefs.getString(k,"");}public void put(String k,String v){prefs.edit().putString(k,v).commit();}},this);
        try{server.start(5000,false);try{register();}catch(RuntimeException ignored){}status.setText("Waiting for a compatible device…");}catch(Exception e){status.setText("Could not start receiver. Close Streaming and try again.");}
        refreshAddress();pin.setText("TV PIN   "+server.pin());main.post(tick);
        connectivity=(ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE);
        networkChanges=new ConnectivityManager.NetworkCallback(){@Override public void onLinkPropertiesChanged(Network network,LinkProperties properties){main.post(()->{if(active)refreshAddress();});}@Override public void onLost(Network network){main.post(()->{if(active)refreshAddress();});}};
        try{connectivity.registerDefaultNetworkCallback(networkChanges);}catch(RuntimeException ignored){}
    }
    private void refreshAddress(){
        List<String> urls=new ArrayList<>();
        try{for(NetworkInterface iface:Collections.list(NetworkInterface.getNetworkInterfaces()))if(iface.isUp()&&!iface.isLoopback())for(InetAddress ip:Collections.list(iface.getInetAddresses()))
            if(ip instanceof Inet4Address&&ip.isSiteLocalAddress()) {
                String url="http://"+ip.getHostAddress()+":"+ReceiverServer.PORT+"/";
                if(iface.getName().matches("(?i)(wlan|eth|en|wl).*"))urls.add(0,url);else urls.add(url);
            }
        }catch(Exception ignored){}
        String next=urls.isEmpty()?"":urls.get(0);if(next.equals(senderAddress))return;senderAddress=next;
        address.setText(next.isEmpty()?"Connect the TV to Wi-Fi or Ethernet":next);
        qr.setVisibility(next.isEmpty()?View.GONE:View.VISIBLE);
        if(!next.isEmpty())try{
            BitMatrix code=SenderQr.encode(next,dp(200));int size=code.getWidth();int[] pixels=new int[size*size];
            for(int y=0;y<size;y++)for(int x=0;x<size;x++)pixels[y*size+x]=code.get(x,y)?0xff000000:0xffffffff;
            qr.setImageBitmap(Bitmap.createBitmap(pixels,size,size,Bitmap.Config.ARGB_8888));
        }catch(Exception error){qr.setVisibility(View.GONE);}
    }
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
        case "next":nextVideo(true);break;
        case "queue-added":if(state.equals("waiting")||state.equals("ended"))nextVideo(false);break;
    }}catch(Exception e){failed("Could not play that source. Try another video URL.");}});}
    @Override public JSONObject status(){try{return new JSONObject().put("state",state).put("error",error).put("positionSeconds",position/1000.0).put("title",currentTitle).put("url",currentUrl);}catch(JSONException e){throw new IllegalStateException(e);}}
    private void nextVideo(boolean stopIfEmpty){JSONObject next=server.takeNext();if(next!=null)play(next);else if(stopIfEmpty)stopVideo();}
    private void cancelResolve(){generation++;if(resolving!=null)resolving.cancel(true);if(!processId.isEmpty())YoutubeDL.getInstance().destroyProcessById(processId);processId="";}
    private void play(JSONObject request){
        cancelResolve();releasePlayer();currentUrl=request.optString("url");currentTitle=request.optString("title","");waiting.setVisibility(View.VISIBLE);playerView.setVisibility(View.GONE);state="resolving";error="";status.setText("Opening video on the TV…");final int version=generation;processId=UUID.randomUUID().toString();final String job=processId;
        resolving=resolver.submit(()->{try{StreamResolver.Result result=StreamResolver.resolve(getApplicationContext(),request,job);main.post(()->{if(!active||generation!=version)return;
            currentTitle=result.info.optString("title",currentTitle);segments=result.segments;player=new ExoPlayer.Builder(this).build();final ExoPlayer current=player;playerView.setPlayer(player);playerView.setVisibility(View.VISIBLE);waiting.setVisibility(View.GONE);playerView.requestFocus();
            player.addListener(new Player.Listener(){
                private boolean ended;
                public void onPlayerError(PlaybackException e){if(player==current)failed("Playback failed. This stream may have expired or use an unsupported codec. Send its original page URL again.");}
                private void refresh(){if(player!=current)return;int s=current.getPlaybackState();state=s==Player.STATE_BUFFERING?"buffering":s==Player.STATE_ENDED?"ended":current.isPlaying()?"playing":"paused";}
                public void onPlaybackStateChanged(int s){refresh();if(player==current&&s==Player.STATE_ENDED&&!ended){ended=true;main.post(()->{if(active&&player==current)nextVideo(false);});}}
                public void onIsPlayingChanged(boolean playing){refresh();}});
            player.setMediaSource(result.source);player.prepare();player.play();
            if(!result.sponsorAvailable)Toast.makeText(this,"SponsorBlock unavailable for this video",Toast.LENGTH_LONG).show();
        });}catch(Exception e){main.post(()->{if(active&&generation==version)failed("Could not open this video. Check the URL, livestream availability, and internet connection. Try Update video extractor if YouTube changed.");});}});
        main.postDelayed(()->{if(active&&generation==version&&state.equals("resolving")){cancelResolve();failed("Video lookup timed out. Try again or update the extractor.");}},60000);
    }
    private void failed(String message){releasePlayer();error=message;state="error";playerView.setVisibility(View.GONE);waiting.setVisibility(View.VISIBLE);status.setText(message);revoke.requestFocus();}
    private void releasePlayer(){if(player!=null){ExoPlayer old=player;player=null;playerView.setPlayer(null);old.release();}position=0;}
    private void stopVideo(){cancelResolve();releasePlayer();state="waiting";error="";currentTitle="";currentUrl="";playerView.setVisibility(View.GONE);waiting.setVisibility(View.VISIBLE);status.setText("Waiting for the next video…");}
    @Override public boolean dispatchKeyEvent(KeyEvent event){if(event.getKeyCode()==KeyEvent.KEYCODE_MEDIA_NEXT){if(event.getAction()==KeyEvent.ACTION_UP)nextVideo(true);return true;}if(player!=null&&playerView.dispatchKeyEvent(event))return true;return super.dispatchKeyEvent(event);}
    @Override public void onBackPressed(){if(player!=null||state.equals("resolving"))stopVideo();else super.onBackPressed();}
    @Override protected void onStop(){active=false;main.removeCallbacksAndMessages(null);cancelResolve();releasePlayer();if(server!=null)server.stop();if(connectivity!=null&&networkChanges!=null)try{connectivity.unregisterNetworkCallback(networkChanges);}catch(RuntimeException ignored){}if(nsd!=null&&registration!=null)try{nsd.unregisterService(registration);}catch(Exception ignored){}super.onStop();}
    @Override protected void onDestroy(){resolver.shutdownNow();super.onDestroy();}
}
