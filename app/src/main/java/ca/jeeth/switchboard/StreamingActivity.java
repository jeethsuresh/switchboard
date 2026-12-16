package ca.jeeth.switchboard;

import android.app.*;
import android.os.*;
import android.content.*;
import android.net.*;
import android.view.*;
import android.widget.*;
import androidx.media3.common.*;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.ui.PlayerView;
import ca.jeeth.switchboard.cast.*;
import com.yausername.youtubedl_android.YoutubeDL;
import org.json.*;
import java.util.*;
import java.util.concurrent.*;

/** Native player and playlist UI for the independently running sender service. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public final class StreamingActivity extends Activity implements ReceiverServer.Commands {
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService resolver=Executors.newSingleThreadExecutor();
    private ReceiverServer server;
    private ReceiverService.Host receiver;
    private final OverlayTimeout controlsTimeout = new OverlayTimeout(main, this::hidePlaybackOverlay);
    private ExoPlayer player;
    private PlayerView playerView;
    private LinearLayout waiting, settingsDrawer;
    private FrameLayout root;
    private PlaylistPanel playlistPanel;
    private Button playlistsButton;
    private View settingsButton;
    private PlaybackTracks tracks;
    private JSONObject currentRequest;
    private volatile StreamResolver.Result currentResult;
    private volatile String errorCode = "", lastProtection = "";
    private PlaybackIssue lastIssue;
    private boolean refreshing;
    private int recoveryAttempts;
    private volatile int renewals;
    private long healthySince;
    private TextView address,status,attendance,nowPlaying;
    private SenderCodeView qr, playerCode;
    private Button revoke;
    private ConnectivityManager connectivity;
    private ConnectivityManager.NetworkCallback networkChanges;
    private String senderAddress;
    private Future<?> resolving;
    private String processId="";
    private int generation;
    private boolean active;
    private volatile String state="waiting",error="",resolutionMethod="";
    private volatile long position;
    private volatile String currentTitle="",currentUrl="",currentSender="",currentSenderId="";
    private volatile long duration;
    private volatile boolean seekable,live;
    private boolean currentSponsors=true;
    private volatile long firstFrameMs;
    private long openingStarted;
    private String prefetched="";
    private long prefetchedRevision=-1;
    private SponsorSegments segments=new SponsorSegments(Collections.emptyList());
    private boolean skipSponsors=true;
    private final Runnable tick=new Runnable(){public void run(){
        if(!active)return;
        if(server==null&&receiver!=null){server=receiver.receiver();if(server!=null)refreshAddress();}
        if(server!=null){String text=server.participants().optJSONArray("participants").length()+" participants";if(!text.contentEquals(attendance.getText()))attendance.setText(text);}
        if(player!=null){if(player.isPlaying()){if(healthySince==0)healthySince=SystemClock.elapsedRealtime();if(SystemClock.elapsedRealtime()-healthySince>10000)recoveryAttempts=0;}else healthySince=0;position=player.getCurrentPosition();duration=player.getDuration();seekable=player.isCurrentMediaItemSeekable();live=player.isCurrentMediaItemLive();if(skipSponsors&&!player.isCurrentMediaItemLive()){
            long next=segments.skipTo(position,player.getDuration());if(next>position)player.seekTo(next);
        }}
        if(server!=null&&player!=null&&player.isPlaying()&&server.queueRevision()!=prefetchedRevision){prefetchedRevision=server.queueRevision();JSONArray pending=server.queue().optJSONArray("items");if(pending.length()>0){JSONObject next=pending.optJSONObject(0);String url=next.optString("url");if(!url.equals(prefetched)){prefetched=url;StreamResolver.prefetch(getApplicationContext(),next);}}else prefetched="";}
        if(playlistPanel.getVisibility()==View.VISIBLE)playlistPanel.refresh(false);
        main.postDelayed(this,250);
    }};
    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        root=new FrameLayout(this);root.setBackgroundColor(DashboardView.BG);setContentView(root);
        playerView = (PlayerView) getLayoutInflater().inflate(R.layout.switchboard_player, root, false);
        playerView.setControllerShowTimeoutMs(0);
        playerView.setControllerAnimationEnabled(false);
        playerView.setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING);
        root.addView(playerView, new FrameLayout.LayoutParams(-1, -1));
        playerView.setVisibility(View.GONE);
        waiting=new LinearLayout(this);waiting.setOrientation(LinearLayout.VERTICAL);waiting.setGravity(Gravity.CENTER);waiting.setPadding(dp(32),dp(12),dp(32),dp(12));root.addView(waiting,new FrameLayout.LayoutParams(-1,-1));
        label("STREAMING",28);label("Scan to send a video",22);
        LinearLayout connect=new LinearLayout(this);connect.setGravity(Gravity.CENTER);waiting.addView(connect,new LinearLayout.LayoutParams(-1,dp(216)));
        qr=new SenderCodeView(this);connect.addView(qr,new LinearLayout.LayoutParams(dp(200),dp(200)));
        LinearLayout details=new LinearLayout(this);details.setOrientation(LinearLayout.VERTICAL);details.setGravity(Gravity.CENTER_VERTICAL);details.setPadding(dp(28),0,0,0);connect.addView(details,new LinearLayout.LayoutParams(dp(440),-1));
        address=label(details,"Connect the TV to Wi-Fi or Ethernet",19);address.setTextIsSelectable(false);
        attendance=label(details,"",22);status=label(details,"Waiting for a compatible device…",17);
        label("Open the link on the same network, then choose your name.\nYouTube · Twitch · web video · no sender app needed",15);
        LinearLayout primary=new LinearLayout(this);primary.setGravity(Gravity.CENTER);waiting.addView(primary);
        Button manage=new Button(this);manage.setText("Playlists");primary.addView(manage);manage.setOnClickListener(v->openPanel("saved"));
        Button people=new Button(this);people.setText("Participants");primary.addView(people);people.setOnClickListener(v->openPanel("people"));
        LinearLayout actions=new LinearLayout(this);actions.setGravity(Gravity.CENTER);waiting.addView(actions);
        revoke=new Button(this);revoke.setText("Clear participants");actions.addView(revoke);revoke.setOnClickListener(v->new AlertDialog.Builder(this).setTitle("Remove all participants?").setMessage("Participants can join again with their names.").setNegativeButton("Cancel",null).setPositiveButton("Forget",(d,w)->{if(server!=null)server.revoke();}).show());
        Button sponsors=new Button(this);sponsors.setText("SponsorBlock: on");actions.addView(sponsors);sponsors.setOnClickListener(v->{skipSponsors=!skipSponsors;sponsors.setText("SponsorBlock: "+(skipSponsors?"on":"off"));});
        Button update=new Button(this);update.setText("Update video extractor");actions.addView(update);update.setOnClickListener(v->{update.setEnabled(false);status.setText("Updating video extractor…");resolver.execute(()->{String result;try{YoutubeDL.getInstance().init(this);YoutubeDL.getInstance().updateYoutubeDL(this,YoutubeDL.UpdateChannel._STABLE);result="Video extractor is up to date";}catch(Exception e){result="Update failed. Check the TV’s internet connection.";}String text=result;main.post(()->{status.setText(text);update.setEnabled(true);});});});
        Button next=new Button(this);next.setText("Next video");primary.addView(next);next.setOnClickListener(v->nextVideo(true));
        nowPlaying=new TextView(this);nowPlaying.setTextColor(DashboardView.WHITE);nowPlaying.setTextSize(15);nowPlaying.setGravity(Gravity.CENTER);nowPlaying.setMaxLines(1);nowPlaying.setEllipsize(android.text.TextUtils.TruncateAt.END);nowPlaying.setPadding(dp(12),dp(4),dp(12),dp(4));nowPlaying.setBackgroundColor(0xdd0c1215);
        root.addView(nowPlaying,new FrameLayout.LayoutParams(-1,dp(36),Gravity.TOP));nowPlaying.setVisibility(View.GONE);
        playerCode=playerView.findViewById(R.id.player_sender_code);
        tracks = new PlaybackTracks(this, new PlaybackTracks.Host() {
            @Override public ExoPlayer player() { return player; }
            @Override public JSONObject info() { return currentResult == null ? new JsonBody() : currentResult.info; }
            @Override public void audio(String id) { switchAudio(id); }
            @Override public boolean replaceVideo(int height) { return replaceProgressiveTracks(tracks.audioId, height); }
        });
        tracks.setInteraction(this::notePlaybackInteraction);
        setupSettingsDrawer();

        playlistPanel=new PlaylistPanel(this,new PlaylistPanel.Host(){public ReceiverServer receiver(){return server;}public JSONObject current(){return currentVideo();}public void closePanel(){StreamingActivity.this.closePanel();}});
        playlistPanel.setInteraction(this::notePlaybackInteraction);
        root.addView(playlistPanel,new FrameLayout.LayoutParams(-1,-1,Gravity.RIGHT));playlistPanel.setVisibility(View.GONE);
        playerView.setControllerVisibilityListener((PlayerView.ControllerVisibilityListener) visibility -> {
            boolean visible = player != null && visibility == View.VISIBLE;
            nowPlaying.setVisibility(visible ? View.VISIBLE : View.GONE);
            if (visible) notePlaybackInteraction();
        });
        manage.requestFocus();
    }
    private void setupSettingsDrawer() {
        LinearLayout bottom = playerView.findViewById(androidx.media3.ui.R.id.exo_basic_controls);
        settingsButton = bottom.findViewById(androidx.media3.ui.R.id.exo_settings);
        settingsButton.setOnClickListener(v -> openSettings());

        playlistsButton = PlaylistPanel.styledButton(this, "Playlists");
        playlistsButton.setId(View.generateViewId());
        LinearLayout.LayoutParams button = new LinearLayout.LayoutParams(-2, dp(44));
        button.setMarginEnd(dp(8));
        bottom.addView(playlistsButton, bottom.indexOfChild(settingsButton), button);
        playlistsButton.setOnClickListener(v -> openPanel("queue"));
        playlistsButton.setNextFocusRightId(settingsButton.getId());
        settingsButton.setNextFocusLeftId(playlistsButton.getId());
        View play = playerView.findViewById(androidx.media3.ui.R.id.exo_play_pause);
        play.setNextFocusDownId(playlistsButton.getId());
        playlistsButton.setNextFocusUpId(play.getId());
        settingsButton.setNextFocusUpId(play.getId());

        settingsDrawer = new LinearLayout(this);
        settingsDrawer.setOrientation(LinearLayout.VERTICAL);
        settingsDrawer.setBackgroundColor(DashboardView.BG);
        settingsDrawer.setPadding(dp(18), dp(16), dp(18), dp(16));
        label(settingsDrawer, "Playback settings", 23);
        Button audio = settingsAction("Audio language", tracks::showAudio);
        Button captions = settingsAction("CC", tracks::showCaptions);
        Button quality = settingsAction("Video quality", tracks::showQuality);
        quality.setVisibility(View.GONE);
        Button speed = settingsAction("Playback speed", tracks::showSpeed);
        settingsAction("Close", this::closeSettings);
        tracks.buttons(audio, captions, speed, quality);
        int width = Math.min(dp(340), getResources().getDisplayMetrics().widthPixels * 3 / 5);
        root.addView(settingsDrawer, new FrameLayout.LayoutParams(width, -1, Gravity.RIGHT));
        settingsDrawer.setVisibility(View.GONE);
    }

    private Button settingsAction(String title, Runnable action) {
        Button button = PlaylistPanel.styledButton(this, title);
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, dp(48));
        layout.topMargin = dp(8);
        settingsDrawer.addView(button, layout);
        button.setOnClickListener(v -> {
            notePlaybackInteraction();
            action.run();
        });
        return button;
    }

    private void openSettings() {
        playerView.setUseController(false);
        settingsDrawer.setVisibility(View.VISIBLE);
        tracks.refresh();
        settingsDrawer.getChildAt(1).requestFocus();
        notePlaybackInteraction();
    }

    private void closeSettings() {
        tracks.dismiss();
        settingsDrawer.setVisibility(View.GONE);
        playerView.setUseController(true);
        if (player != null) {
            playerView.showController();
            settingsButton.requestFocus();
            notePlaybackInteraction();
        }
    }

    void notePlaybackInteraction() {
        if (player != null && (playerView.isControllerFullyVisible() || settingsDrawer.isShown() || playlistPanel.isShown())) {
            controlsTimeout.reset();
        }
    }

    private void hidePlaybackOverlay() {
        controlsTimeout.cancel();
        tracks.dismiss();
        if (player == null) return;
        playlistPanel.dismissDialogs();
        playlistPanel.setVisibility(View.GONE);
        settingsDrawer.setVisibility(View.GONE);
        playerView.setUseController(true);
        playerView.hideController();
        playerView.requestFocus();
    }

    private void seekRelative(double seconds){if(player!=null&&player.isCurrentMediaItemSeekable()){long end=player.getDuration();long target=Math.max(0,player.getCurrentPosition()+(long)(seconds*1000));if(end>=0)target=Math.min(end,target);player.seekTo(target);}}
    private JSONObject currentVideo(){return new JsonBody().put("url",currentUrl).put("title",currentTitle).put("senderId",currentSenderId).put("senderName",currentSender).put("sponsorBlock",currentSponsors).put("state",state);}
    private void panelSize(){if(playlistPanel==null)return;FrameLayout.LayoutParams p=(FrameLayout.LayoutParams)playlistPanel.getLayoutParams();p.width=player==null?-1:Math.min(dp(480),getResources().getDisplayMetrics().widthPixels*3/5);playlistPanel.setLayoutParams(p);}
    private void openPanel(String section) {
        panelSize();
        playlistPanel.setVisibility(View.VISIBLE);
        playerView.setUseController(false);
        playlistPanel.open(section);
        notePlaybackInteraction();
    }

    private void closePanel() {
        playlistPanel.dismissDialogs();
        playlistPanel.setVisibility(View.GONE);
        playerView.setUseController(true);
        if (player != null) {
            playerView.showController();
            playlistsButton.requestFocus();
            notePlaybackInteraction();
        } else {
            revoke.requestFocus();
        }
    }
    @Override protected void onNewIntent(Intent intent){super.onNewIntent(intent);setIntent(intent);if(intent.getBooleanExtra("managePlaylists",false))openPanel("saved");}
    private int dp(int value){return Math.round(value*getResources().getDisplayMetrics().density);}
    private TextView label(String text,int size){return label(waiting,text,size);}
    private TextView label(LinearLayout parent,String text,int size){TextView v=new TextView(this);v.setText(text);v.setTextColor(DashboardView.WHITE);v.setTextSize(size);v.setGravity(parent==waiting?Gravity.CENTER:Gravity.START);v.setPadding(0,dp(5),0,dp(5));parent.addView(v);return v;}
    @Override protected void onStart(){super.onStart();active=true;state="waiting";error="";errorCode="";lastProtection="";currentUrl="";currentTitle="";currentSender="";currentSenderId="";waiting.setVisibility(View.VISIBLE);playerView.setVisibility(View.GONE);
        ReceiverService.start(this);
        receiver = ReceiverService.host(this);
        server = receiver.attach(this);
        status.setText(server == null ? "Starting the sender…" : "Waiting for a compatible device…");
        StreamResolver.warm(getApplicationContext());
        refreshAddress();
        main.post(tick);
        if (getIntent().getBooleanExtra("managePlaylists",false)) openPanel("saved");

        connectivity = (ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE);
        networkChanges = new ConnectivityManager.NetworkCallback() {
            @Override public void onLinkPropertiesChanged(Network network, LinkProperties properties) {
                main.post(() -> { if (active) refreshAddress(); });
            }
            @Override public void onLost(Network network) {
                StreamResolver.clearCache();
                main.post(() -> { if (active) refreshAddress(); });
            }
        };
        try { connectivity.registerDefaultNetworkCallback(networkChanges); } catch (RuntimeException ignored) {}
    }

    private void refreshAddress() {
        String next = server == null ? "" : SenderCodeView.address(this, ReceiverServer.PORT);
        if (next.equals(senderAddress)) return;
        senderAddress = next;
        address.setText(next.isEmpty() ? "Connect the TV to Wi-Fi or Ethernet" : next);
        qr.showAddress(next);
        playerCode.showAddress(next);
        playlistPanel.showSenderAddress(next);
    }

    @Override public void accept(JSONObject request){main.post(()->{if(!active)return;try{switch(request.getString("command")){
        case "play":play(request);break;
        case "pause":if(player!=null)player.pause();break;
        case "resume":if(player!=null){if(player.getPlaybackState()==Player.STATE_ENDED){if(server.queue().optJSONArray("items").length()>0)nextVideo(false);else{player.seekTo(0);player.play();}}else player.play();}break;
        case "seek":if(player!=null&&player.isCurrentMediaItemSeekable())player.seekTo((long)Math.min(request.getDouble("seconds")*1000,Math.max(0,player.getDuration())));break;
        case "seek-relative":seekRelative(request.optDouble("seconds"));break;
        case "stop":stopVideo();break;
        case "next":nextVideo(true);break;
        case "queue-added":if(state.equals("waiting")||state.equals("ended"))nextVideo(false);break;
    }}catch(Exception e){failed("Could not play that source. Try another video URL.");}});}
    @Override public JSONObject status() {
        StreamResolver.Result result = currentResult;
        // The public session endpoint is shared by all joined viewers. Never share grant paths or queries.
        String host = Uri.parse(currentUrl).getHost();
        return new JsonBody().put("state", state).put("error", error).put("errorCode", errorCode)
                .put("encryption", result == null ? lastProtection : result.protection.scheme())
                .put("encryptionHint", result == null ? "" : result.protection.sessionHint())
                .put("positionSeconds", position / 1000.0).put("title", currentTitle).put("url", host == null ? "" : host)
                .put("senderName", currentSender).put("senderId", currentSenderId)
                .put("durationSeconds", Math.max(0, duration) / 1000.0).put("seekable", seekable)
                .put("live", live).put("startupMs", firstFrameMs).put("resolver", resolutionMethod).put("renewals", renewals);
    }

    private void endGrant() {
        if (server != null && currentRequest != null) server.endRenewal(currentRequest.optString("_renewalKey"));
    }

    private void clearGrant() {
        endGrant();
        currentRequest = null;
        currentResult = null;
        lastIssue = null;
    }
    private void nextVideo(boolean stopIfEmpty){if(server==null)return;JSONObject next=server.takeNext();if(next!=null)play(next);else if(stopIfEmpty)stopVideo();}
    private void cancelResolve(){generation++;if(resolving!=null)resolving.cancel(true);if(!processId.isEmpty())YoutubeDL.getInstance().destroyProcessById(processId);processId="";}
    private void play(JSONObject request){
        cancelResolve();clearGrant();releasePlayer();tracks.reset();lastProtection="";errorCode="";currentRequest=new JsonBody(request);refreshing=false;recoveryAttempts=0;renewals=0;healthySince=0;
        currentUrl=request.optString("pageUrl",request.optString("url"));currentTitle=request.optString("title","");currentSender=request.optString("senderName","TV");currentSenderId=request.optString("senderId","tv");currentSponsors=request.optBoolean("sponsorBlock",true);
        openingStarted=SystemClock.elapsedRealtime();firstFrameMs=0;resolutionMethod="";waiting.setVisibility(View.VISIBLE);playerView.setVisibility(View.GONE);state="resolving";error="";status.setText("Opening video on the TV…");
        resolveCurrent(false,false,0,true,false,0,C.TIME_UNSET);
    }
    private void resolveCurrent(boolean renewal,boolean full,long resume,boolean playWhenReady,boolean wasLive,long liveOffset,long programTime){
        final int version = generation;
        processId = UUID.randomUUID().toString();
        final String job = processId;
        JSONObject original = currentRequest;
        ReceiverServer host = server;
        String key = original.optString("_renewalKey");
        boolean askSender = renewal && !full && recoveryAttempts < 3 && host != null && host.canRenew(key);
        String audio = tracks.audioId;
        int height = tracks.videoHeight();
        resolving = resolver.submit(() -> {
            try {
                JSONObject fresh = askSender ? host.awaitRenewal(key, 15000) : null;
                if (Thread.currentThread().isInterrupted()) return;
                JsonBody grant = renewal && original.has("pageUrl")
                        ? PlaybackGrant.replace(original, fresh) : new JsonBody(original);
                JsonBody request = new JsonBody(grant).put("_refresh", renewal && fresh == null)
                        .put("_audioId", audio).put("_videoHeight", height);
                if (full) request.put("_fullExtractor", true);
                StreamResolver.Result result = StreamResolver.resolve(getApplicationContext(), request, job);
                main.post(() -> {
                    if (!active || generation != version) return;
                    refreshing = false;
                    currentRequest = grant;
                    currentResult = result;
                    resolutionMethod = fresh != null ? "sender-renewal" : result.info.optString("_resolver", "direct");
                    currentTitle = result.info.optString("title", currentTitle);
                    nowPlaying.setText("From " + currentSender + " · " + currentTitle);
                    segments = result.segments;
                    if (player == null) {
                        player = new ExoPlayer.Builder(this).setSeekBackIncrementMs(10000).setSeekForwardIncrementMs(10000).build();
                        playerView.setPlayer(player);
                        listen(player);
                    }
                    long target = renewal ? player.getCurrentPosition() : resume;
                    boolean shouldPlay = renewal ? player.getPlayWhenReady() : playWhenReady;
                    tracks.apply();
                    player.setMediaSource(result.source, wasLive ? C.TIME_UNSET : target);
                    player.prepare();
                    player.setPlayWhenReady(shouldPlay);
                    playerView.setVisibility(View.VISIBLE);
                    waiting.setVisibility(View.GONE);
                    if (wasLive) restoreLivePosition(player, version, liveOffset, programTime);
                    panelSize();
                    if (playlistPanel.getVisibility() != View.VISIBLE && !settingsDrawer.isShown()) {
                        if (!renewal) playerView.requestFocus();
                        playerView.showController();
                    } else notePlaybackInteraction();
                    tracks.refresh();
                    if (!renewal && !result.sponsorAvailable)
                        Toast.makeText(this, "SponsorBlock unavailable for this video", Toast.LENGTH_LONG).show();
                });
            } catch (Exception e) {
                main.post(() -> {
                    if (!active || generation != version) return;
                    refreshing = false;
                    if (renewal && recoveryAttempts < 3 && !askSender) recover(full);
                    else failed(renewal && lastIssue != null ? lastIssue : PlaybackIssue.describe(e));
                });
            }
        });
        main.postDelayed(() -> {
            if (active && generation == version && (state.equals("resolving") || refreshing)) {
                cancelResolve();
                failed(renewal && lastIssue != null ? lastIssue : new PlaybackIssue("lookup_timeout",
                        "Video lookup timed out. Try again or update the extractor.", false));
            }
        }, 60000);
    }
    private void restoreLivePosition(ExoPlayer current,int version,long offset,long programTime){
        if(offset==C.TIME_UNSET&&programTime==C.TIME_UNSET)return;
        current.addListener(new Player.Listener(){public void onTimelineChanged(Timeline timeline,int reason){
            if(current!=player||generation!=version){current.removeListener(this);return;}
            if(timeline.isEmpty())return;Timeline.Window window=timeline.getWindow(current.getCurrentMediaItemIndex(),new Timeline.Window());
            if(window.isPlaceholder||window.durationUs==C.TIME_UNSET)return;current.removeListener(this);if(!window.isLive())return;
            long end=C.usToMs(window.durationUs),target;
            if(programTime!=C.TIME_UNSET&&window.windowStartTimeMs!=C.TIME_UNSET)target=programTime-window.windowStartTimeMs;
            else if(offset!=C.TIME_UNSET)target=end-offset;
            else{current.seekToDefaultPosition();return;}
            current.seekTo(Math.max(0,Math.min(end,target)));
        }});
    }
    private void listen(ExoPlayer current){current.addListener(new Player.Listener(){
        private boolean ended;
        public void onRenderedFirstFrame(){if(player==current&&firstFrameMs==0)firstFrameMs=SystemClock.elapsedRealtime()-openingStarted;}
        public void onTracksChanged(Tracks changed){if(player==current)tracks.onTracksChanged();}
        public void onVideoSizeChanged(VideoSize size){if(player==current)tracks.refresh();}
        public void onPlayerError(PlaybackException e){if(player!=current||refreshing)return;
            lastIssue = PlaybackIssue.describe(e);
            if (lastIssue.retry) recover(false);
            else if (currentResult != null && currentResult.info.optString("_resolver").startsWith("native")
                    && !currentRequest.optBoolean("_fullExtractor") && PlaybackIssue.find(e) == null) {
                currentRequest = new JsonBody(currentRequest).put("_fullExtractor", true);
                recover(true);
            } else failed(lastIssue);
        }
        private void refresh(){if(player!=current||refreshing)return;int s=current.getPlaybackState();state=s==Player.STATE_BUFFERING?"buffering":s==Player.STATE_ENDED?"ended":current.isPlaying()?"playing":"paused";}
        public void onPlaybackStateChanged(int s){if(s==Player.STATE_READY)ended=false;refresh();if(player==current&&!refreshing&&s==Player.STATE_ENDED&&current.getPlayWhenReady()&&!ended){ended=true;endGrant();main.post(()->{if(active&&player==current&&!refreshing)nextVideo(false);});}}
        public void onIsPlayingChanged(boolean playing){refresh();}
    });}
    private void recover(boolean full){
        if(refreshing||player==null||currentRequest==null)return;
        if (++recoveryAttempts > 3) { failed(lastIssue); return; }
        long resume=player.getCurrentPosition(),offset=player.getCurrentLiveOffset();boolean playing=player.getPlayWhenReady(),wasLive=player.isCurrentMediaItemLive();
        long programTime=C.TIME_UNSET;if(wasLive&&!player.getCurrentTimeline().isEmpty()){Timeline.Window window=player.getCurrentTimeline().getWindow(player.getCurrentMediaItemIndex(),new Timeline.Window());if(window.windowStartTimeMs!=C.TIME_UNSET)programTime=window.windowStartTimeMs+resume;}final long atTime=programTime;
        cancelResolve();refreshing=true;renewals++;healthySince=0;state="renewing";error="";errorCode="";StreamResolver.invalidate(currentUrl);tracks.dismiss();final int version=generation;
        main.postDelayed(()->{if(active&&generation==version&&refreshing)resolveCurrent(true,full,resume,playing,wasLive,offset,atTime);},recoveryAttempts==1?0:1000);
    }
    private void switchAudio(String id) {
        if (currentResult == null) return;
        JSONArray alternatives = currentResult.info.optJSONArray("available_audio");
        if (alternatives == null || alternatives.length() < 2) return;
        if (!replaceProgressiveTracks(id, tracks.videoHeight())) {
            Toast.makeText(this, "Could not switch to that audio track", Toast.LENGTH_SHORT).show();
        }
    }

    private boolean replaceProgressiveTracks(String audioId, int videoHeight) {
        if (player == null || currentResult == null || refreshing) return false;
        try {
            androidx.media3.exoplayer.source.MediaSource source =
                StreamResolver.media(this, currentResult.info, currentRequest, audioId, videoHeight);
            long position = player.getCurrentPosition();
            player.setMediaSource(source, position);
            player.prepare();
            return true;
        } catch (Exception unavailable) {
            return false;
        }
    }
    private void failed(PlaybackIssue issue) {
        errorCode = issue.code;
        failed(issue.getMessage());
    }

    private void failed(String message){
        if (currentResult != null) lastProtection = currentResult.protection.scheme();
        clearGrant();
        refreshing=false;tracks.dismiss();releasePlayer();panelSize();error=message;state="error";playerView.setVisibility(View.GONE);waiting.setVisibility(View.VISIBLE);status.setText(message);if(playlistPanel.getVisibility()!=View.VISIBLE)revoke.requestFocus();}
    private void releasePlayer(){if(player!=null){ExoPlayer old=player;player=null;playerView.setPlayer(null);old.release();}position=0;duration=0;seekable=false;live=false;controlsTimeout.cancel();if(settingsDrawer!=null)settingsDrawer.setVisibility(View.GONE);if(nowPlaying!=null)nowPlaying.setVisibility(View.GONE);}
    private void stopVideo(){cancelResolve();refreshing=false;clearGrant();errorCode="";lastProtection="";tracks.reset();releasePlayer();state="waiting";error="";currentTitle="";currentUrl="";currentSender="";currentSenderId="";panelSize();playerView.setVisibility(View.GONE);waiting.setVisibility(View.VISIBLE);status.setText("Waiting for the next video…");}
    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        notePlaybackInteraction();
        if (event.getKeyCode() == KeyEvent.KEYCODE_MEDIA_NEXT) {
            if (event.getAction() == KeyEvent.ACTION_UP) nextVideo(true);
            return true;
        }
        if (playlistPanel.isShown() || settingsDrawer.isShown()) return super.dispatchKeyEvent(event);
        if (player != null && playerView.dispatchKeyEvent(event)) return true;
        return super.dispatchKeyEvent(event);
    }

    @Override public void onBackPressed() {
        if (settingsDrawer.isShown()) {
            closeSettings();
        } else if (playlistPanel.isShown()) {
            if (!playlistPanel.back()) closePanel();
        } else if (player != null || state.equals("resolving")) {
            stopVideo();
        } else {
            super.onBackPressed();
        }
    }

    @Override protected void onStop() {
        active = false;
        if (receiver != null) receiver.detach(this);
        controlsTimeout.cancel();
        tracks.dismiss();
        playlistPanel.dismissDialogs();
        playlistPanel.setVisibility(View.GONE);
        playerView.setUseController(true);
        main.removeCallbacksAndMessages(null);
        cancelResolve();
        clearGrant();
        releasePlayer();
        if (connectivity != null && networkChanges != null) {
            try { connectivity.unregisterNetworkCallback(networkChanges); } catch (RuntimeException ignored) {}
        }
        super.onStop();
    }

    @Override protected void onDestroy(){resolver.shutdownNow();super.onDestroy();}
}
