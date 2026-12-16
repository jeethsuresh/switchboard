package ca.jeeth.switchboard.sender;

import android.app.*;
import android.content.*;
import android.net.nsd.*;
import android.os.*;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import ca.jeeth.switchboard.cast.*;
import cool.gravitas.navigation.GravitasEdgeNavigation;
import org.json.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.IntConsumer;

/** Native touch sender plus an isolated web browser for selecting actual HTML5 media. */
public final class SenderActivity extends Activity {
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService network=Executors.newSingleThreadExecutor();
    private final DestinationHistory history=new DestinationHistory("home");
    private SharedPreferences prefs;
    private EditText tv,url,displayName;
    private TextView status;
    private LinearLayout home,screen,detected;
    private WebView browser;
    private BrowserMedia media;
    private TextView browserStatus;
    private RenewingStream renewal;
    private NsdManager nsd;
    private NsdManager.DiscoveryListener discovery;
    private boolean restoring;
    private boolean browserVisible;
    private String target="",token="",tvId="",client;
    @Override public void onCreate(Bundle saved){super.onCreate(saved);
        prefs=getSharedPreferences("sender",MODE_PRIVATE);target=prefs.getString("target","");token=prefs.getString("token","");tvId=prefs.getString("tvId","");client=prefs.getString("client",UUID.randomUUID().toString());prefs.edit().putString("client",client).apply();
        screen=new LinearLayout(this);screen.setOrientation(LinearLayout.VERTICAL);int pad=Math.round(16*getResources().getDisplayMetrics().density);screen.setPadding(pad,pad,pad,pad);setContentView(screen);
        screen.setOnApplyWindowInsetsListener((view,insets)->{if(Build.VERSION.SDK_INT>=30){android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());view.setPadding(pad+bars.left,pad+bars.top,pad+bars.right,pad+bars.bottom);}else view.setPadding(pad+insets.getSystemWindowInsetLeft(),pad+insets.getSystemWindowInsetTop(),pad+insets.getSystemWindowInsetRight(),pad+insets.getSystemWindowInsetBottom());return insets;});screen.requestApplyInsets();
        home=new LinearLayout(this);home.setOrientation(LinearLayout.VERTICAL);ScrollView scroll=new ScrollView(this);scroll.addView(home);screen.addView(scroll,new LinearLayout.LayoutParams(-1,-1));
        text(home,"Switchboard Send",28);text(home,"Scan the TV’s sender QR or enter its address.",16);
        tv=field(home,"TV address, e.g. http://192.168.1.10:8787",target);button(home,"Find TVs",this::discover);
        displayName=field(home,"Your name",prefs.getString("name",""));button(home,"Join TV",()->{String next=receiverAddress();if(next==null)return;request(next,"/v1/join",new JSONObjectBuilder().put("name",displayName.getText().toString().trim()).put("clientId",client).value,next.equals(target)&&!token.isEmpty(),result->{
            endRenewal();if(!tvId.isEmpty()&&!tvId.equals(result.optString("id")))history.clear("home");target=next;token=result.optString("token");tvId=result.optString("id");prefs.edit().putString("target",target).putString("token",token).putString("tvId",tvId).putString("name",result.optString("name")).apply();status.setText("Joined as "+result.optString("name")+". This TV is saved.");});});
        url=field(home,"Video or web page URL",prefs.getString("source",""));button(home,"Send to TV",()->send(url.getText().toString(),null));button(home,"Browse for video",()->openBrowser(url.getText().toString()));
        LinearLayout controls=new LinearLayout(this);home.addView(controls);button(controls,"Pause",()->control("pause"));button(controls,"Play",()->control("resume"));button(controls,"Stop",()->control("stop"));
        button(home,"Playback status",()->{if(requirePair())request(target,"/v1/status",null,true,r->status.setText(r.optString("state")+" · "+r.optString("error")));});
        button(home,"Forget TV",this::forgetTv);
        status=text(home,target.isEmpty()?"Waiting for a TV":"Saved TV address ready.",16);
        GravitasEdgeNavigation.install(this,this::back,this::forward);receiveShare(getIntent());if(!token.isEmpty())discover();
    }
    private TextView text(LinearLayout parent,String value,int size){TextView v=new TextView(this);v.setText(value);v.setTextSize(size);v.setTextColor(0xffeff4f5);v.setPadding(0,8,0,8);parent.addView(v);return v;}
    private EditText field(LinearLayout parent,String hint,String value){EditText v=new EditText(this);v.setHint(hint);v.setText(value);v.setSingleLine(true);parent.addView(v);return v;}
    private void button(LinearLayout parent,String label,Runnable action){Button b=new Button(this);b.setText(label);parent.addView(b);b.setOnClickListener(v->action.run());}
    private String receiverAddress(){try{URI u=URI.create(MediaUrl.require(tv.getText().toString()));if(!u.getPath().isEmpty()&&!u.getPath().equals("/"))throw new IllegalArgumentException();if(u.getQuery()!=null||u.getFragment()!=null)throw new IllegalArgumentException();return new URI(u.getScheme(),null,u.getHost(),u.getPort(),null,null,null).toString();}catch(Exception e){status.setText("Enter the TV address shown in Streaming.");return null;}}
    private boolean requirePair(){if(token.isEmpty()){status.setText("Join the TV with your name first.");return false;}String typed=receiverAddress();if(typed==null||!typed.equals(target)){status.setText("Join this TV address before sending.");return false;}return true;}
    private void send(String source, DetectedStreams.Resource selected) {
        if (!requirePair()) {
            if (browserVisible) browserStatus.setText("Go Home and join the TV first.");
            return;
        }
        try {
            String valid = MediaUrl.require(source), id = UUID.randomUUID().toString();
            JSONObject body = new JSONObject().put("url", valid).put("direct", selected != null)
                    .put("requestId", id).put("sponsorBlock", true);
            endRenewal();
            if (selected != null) {
                String pageUrl = MediaUrl.require(browser.getUrl());
                boolean renewable = selected.media.hls && selected.observedAt > 0;
                body.put("pageUrl", pageUrl).put("renewable", renewable);
                media.page().attach(body, selected, browser.getSettings().getUserAgentString(),
                        media::cookiesFor);
                if (renewable) {
                    renewal = new RenewingStream(id, pageUrl, valid, browser, media, main,
                            (owner, path, payload, reply, failed) -> request(target, path, payload, true,
                                    reply::accept, owner, failed), browserStatus::setText);
                }
            }
            RenewingStream session = renewal;
            request(target, "/v1/play", body, true, result -> {
                if (selected == null) {
                    // A copied media URL may itself be a short-lived playback credential.
                    if (!MediaUrl.direct(valid) && URI.create(valid).getRawQuery() == null)
                        prefs.edit().putString("source", valid).apply();
                    url.setText(valid);
                }
                status.setText("Sent. Check playback status for the TV’s result.");
                if (session != null && session == renewal && !session.closed()) {
                    browserStatus.setText("Sent. Keep this page open so it can reload to refresh the link.");
                    session.poll();
                }
                Toast.makeText(this, "Sent to TV", Toast.LENGTH_SHORT).show();
            });
        } catch (JSONException | IllegalArgumentException e) {
            if (browserVisible) browserStatus.setText("Could not send this session. Try Send page.");
            else status.setText("Enter an HTTP or HTTPS video URL.");
        }
    }

    private void endRenewal() {
        if (renewal != null) renewal.close();
        renewal = null;
    }

    private void forgetTv() {
        endRenewal();
        if (!target.isEmpty() && !token.isEmpty()) {
            request(target, "/v1/participants", new JSONObjectBuilder().put("command", "leave").value, true, result -> {});
        }
        prefs.edit().remove("target").remove("token").remove("tvId").remove("name").apply();
        target = ""; token = ""; tvId = "";
        tv.setText("");
        displayName.setText("");
        history.clear("home");
        status.setText("TV forgotten on this device.");
    }
    private void control(String command){if(command.equals("stop"))endRenewal();if(requirePair())request(target,"/v1/control",new JSONObjectBuilder().put("command",command).put("requestId",UUID.randomUUID().toString()).value,true,r->status.setText("TV command accepted."));}
    private interface Reply {void receive(JSONObject result);}
    private void request(String base, String path, JSONObject body, boolean auth, Reply reply) {
        status.setText("Connecting to TV…");
        request(base, path, body, auth, reply, null, null);
    }

    private void request(String base, String path, JSONObject body, boolean auth, Reply reply,
            RenewingStream owner, IntConsumer failed) {
        String secret = token;
        network.execute(() -> {
            if (owner != null && owner.closed()) return;
            HttpURLConnection connection = null;
            int code = 0;
            try {
                connection = (HttpURLConnection) new URL(base + path).openConnection();
                connection.setConnectTimeout(5000);
                connection.setReadTimeout(8000);
                connection.setInstanceFollowRedirects(false);
                if (auth) connection.setRequestProperty("Authorization", "Bearer " + secret);
                if (body != null) {
                    byte[] bytes = body.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    connection.setRequestMethod("POST");
                    connection.setRequestProperty("Content-Type", "application/json");
                    connection.setFixedLengthStreamingMode(bytes.length);
                    connection.setDoOutput(true);
                    if (owner != null && owner.closed()) return;
                    try (OutputStream out = connection.getOutputStream()) { out.write(bytes); }
                }
                code = connection.getResponseCode();
                InputStream input = code >= 400 ? connection.getErrorStream() : connection.getInputStream();
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] bytes = new byte[2048];
                try (InputStream in = input) {
                    int n;
                    while (in != null && (n = in.read(bytes)) != -1) {
                        if (out.size() + n > 65536) throw new IOException();
                        out.write(bytes, 0, n);
                    }
                }
                JSONObject result = new JSONObject(out.toString("UTF-8"));
                if (code == 409 && path.equals("/v1/join") && !body.optBoolean("_newIdentity")) {
                    main.post(() -> {
                        if (isDestroyed() || !secret.equals(token)) return;
                        client = UUID.randomUUID().toString();
                        prefs.edit().putString("client", client).apply();
                        request(base, path, new JSONObjectBuilder().put("name", body.optString("name"))
                                .put("clientId", client).put("_newIdentity", true).value, false, reply);
                    });
                    return;
                }
                if (code < 200 || code >= 300) throw new IOException(result.optString("error", "TV rejected request"));
                main.post(() -> {
                    if (!isDestroyed() && (!auth || secret.equals(token)) && (owner == null || owner == renewal))
                        reply.receive(result);
                });
            } catch (Exception e) {
                int responseCode = code;
                main.post(() -> {
                    if (isDestroyed() || auth && !secret.equals(token)) return;
                    if (failed != null) {
                        if (owner == renewal) failed.accept(responseCode);
                        return;
                    }
                    String error = responseCode == 401 ? "Join the TV again before sending."
                            : responseCode >= 400 ? "The TV rejected the request. Check the source and try again."
                            : "Could not connect. Check that the TV is online and the address is correct.";
                    status.setText(error);
                    if (browserVisible) browserStatus.setText(error);
                });
            } finally {
                if (connection != null) connection.disconnect();
            }
        });
    }
    private void discover(){if(discovery!=null)return;status.setText("Finding TVs on this network…");nsd=(NsdManager)getSystemService(NSD_SERVICE);
        discovery=new NsdManager.DiscoveryListener(){public void onDiscoveryStarted(String t){}public void onDiscoveryStopped(String t){}public void onStartDiscoveryFailed(String t,int c){main.post(()->status.setText("Discovery unavailable. Enter the TV address manually."));stopDiscovery();}public void onStopDiscoveryFailed(String t,int c){}public void onServiceLost(NsdServiceInfo i){}
            public void onServiceFound(NsdServiceInfo service){if(!service.getServiceType().contains("_switchboard._tcp"))return;nsd.resolveService(service,new NsdManager.ResolveListener(){public void onResolveFailed(NsdServiceInfo i,int c){}public void onServiceResolved(NsdServiceInfo i){String host=i.getHost().getHostAddress();if(host.contains(":"))host="["+host+"]";String address="http://"+host+":"+i.getPort();byte[] id=i.getAttributes().get("id");String found=id==null?"":new String(id,java.nio.charset.StandardCharsets.UTF_8);main.post(()->{
                if(found.equals(tvId)&&!token.isEmpty()){if(!address.equals(target))endRenewal();target=address;prefs.edit().putString("target",target).apply();tv.setText(target);status.setText("Saved TV found.");}
                else button(home,service.getServiceName()+" · "+address,()->{tv.setText(address);status.setText("Choose your name and join this TV.");});
            });}});}};
        nsd.discoverServices("_switchboard._tcp.",NsdManager.PROTOCOL_DNS_SD,discovery);main.postDelayed(this::stopDiscovery,12000);
    }
    private void stopDiscovery(){if(nsd!=null&&discovery!=null)try{nsd.stopServiceDiscovery(discovery);}catch(Exception ignored){}discovery=null;}
    private void openBrowser(String input){try{String route=MediaUrl.require(input);history.visit(route);showBrowser(route,false);}catch(Exception e){status.setText("Enter a web page URL to browse.");}}
    @android.annotation.SuppressLint("SetJavaScriptEnabled") private void showBrowser(String route,boolean restore){
        endRenewal();
        if(browser==null){
            LinearLayout pane=new LinearLayout(this);pane.setOrientation(LinearLayout.VERTICAL);pane.setTag("browser");
            LinearLayout toolbar=new LinearLayout(this);pane.addView(toolbar);button(toolbar,"Home",()->{history.visit("home");showHome();});button(toolbar,"Send page",()->send(browser.getUrl(),null));button(toolbar,"Find video",this::scanDom);
            browserStatus = text(pane, "Play a video here, then choose a stream.", 14);
            detected=new LinearLayout(this);detected.setOrientation(LinearLayout.VERTICAL);ScrollView found=new ScrollView(this);found.addView(detected);pane.addView(found,new LinearLayout.LayoutParams(-1, Math.round(112 * getResources().getDisplayMetrics().density)));
            browser=new WebView(this);pane.addView(browser,new LinearLayout.LayoutParams(-1,0,1));screen.addView(pane,new LinearLayout.LayoutParams(-1,0,1));
            browser.getSettings().setJavaScriptEnabled(true);browser.getSettings().setDomStorageEnabled(true);browser.getSettings().setAllowFileAccess(false);browser.getSettings().setAllowContentAccess(false);browser.getSettings().setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
            media = new BrowserMedia(main, browser, this::renderStreams);
            browser.setWebViewClient(new WebViewClient(){
                public boolean shouldOverrideUrlLoading(WebView view,WebResourceRequest r){return !Arrays.asList("https","http").contains(r.getUrl().getScheme());}
                @Override public void onPageStarted(WebView view, String url, android.graphics.Bitmap icon) {
                    if (renewal != null) renewal.started(url);
                    media.reset();
                    detected.removeAllViews();
                    if (renewal == null || renewal.closed()) browserStatus.setText("Play a video here, then choose a stream.");
                }
                @Override public void onPageFinished(WebView view, String url) {
                    if (!restoring && browserVisible) history.visit(url);
                    restoring = false;
                    if (browserVisible) media.scan();
                }
                @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                    media.observe(request);
                    return null;
                }
            });
        }
        media.setActive(true);
        detected.removeAllViews();
        browserVisible=true;screen.getChildAt(0).setVisibility(View.GONE);screen.getChildAt(1).setVisibility(View.VISIBLE);restoring=restore;browser.onResume();browser.loadUrl(route);
    }
    private void scanDom() {
        if (media != null && browserVisible) {
            if (media.page().ranked().isEmpty()) browserStatus.setText("No stream yet. Start playback and try again.");
            media.scan();
        }
    }

    private void renderStreams() {
        if (!browserVisible) return;
        if (renewal != null && !renewal.closed()) renewal.changed();
        else browserStatus.setText(media.page().ranked().isEmpty() ? "Play a video here, then choose a stream."
                : "Send on a trusted network. Streams may include sign-in cookies.");
        detected.removeAllViews();
        int index = 0;
        for (DetectedStreams.Resource item : media.page().ranked()) {
            String label = item.media.label + " " + (++index) + " · " + URI.create(item.url).getHost();
            button(detected, "Send " + label, () -> send(item.url, item));
        }
    }
    private void showHome() {
        endRenewal();
        browserVisible = false;
        if (browser != null) {
            media.setActive(false);
            detected.removeAllViews();
            browser.onPause();
            screen.getChildAt(1).setVisibility(View.GONE);
        }
        screen.getChildAt(0).setVisibility(View.VISIBLE);
    }
    private void restore(String route){if(route.equals("home"))showHome();else{showBrowser(route,true);browser.onResume();}}
    private void back(){if(history.canBack())restore(history.back());else finish();}
    private void forward(){if(history.canForward())restore(history.forward());}
    @Override public void onBackPressed(){back();}
    @Override protected void onNewIntent(Intent intent){super.onNewIntent(intent);receiveShare(intent);}
    private void receiveShare(Intent intent){if(Intent.ACTION_SEND.equals(intent.getAction())){String shared=intent.getStringExtra(Intent.EXTRA_TEXT);if(shared!=null){java.util.regex.Matcher m=java.util.regex.Pattern.compile("https?://[^\\s]+").matcher(shared);if(m.find()){url.setText(m.group());history.visit("home");showHome();}}}}
    @Override protected void onStop(){stopDiscovery();if(browser!=null)browser.onPause();super.onStop();}
    @Override protected void onResume(){super.onResume();if(browser!=null&&browserVisible)browser.onResume();}
    @Override protected void onDestroy(){endRenewal();if(media!=null)media.close();main.removeCallbacksAndMessages(null);network.shutdownNow();if(browser!=null){browser.stopLoading();browser.destroy();}super.onDestroy();}
    private static final class JSONObjectBuilder {final JSONObject value=new JSONObject();JSONObjectBuilder put(String key,Object v){try{value.put(key,v);return this;}catch(JSONException e){throw new IllegalArgumentException(e);}}}
}
