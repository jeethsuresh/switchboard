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
    private final LinkedHashSet<String> candidates=new LinkedHashSet<>();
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
            if(!tvId.isEmpty()&&!tvId.equals(result.optString("id")))history.clear("home");target=next;token=result.optString("token");tvId=result.optString("id");prefs.edit().putString("target",target).putString("token",token).putString("tvId",tvId).putString("name",result.optString("name")).apply();status.setText("Joined as "+result.optString("name")+". This TV is saved.");});});
        url=field(home,"Video or web page URL",prefs.getString("source",""));button(home,"Send to TV",()->send(url.getText().toString(),false));button(home,"Browse for video",()->openBrowser(url.getText().toString()));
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
    private void send(String source,boolean direct){if(!requirePair())return;try{
        String valid=MediaUrl.require(source);JSONObject body=new JSONObject().put("url",valid).put("direct",direct).put("requestId",UUID.randomUUID().toString()).put("sponsorBlock",true);
        if(direct&&browser!=null){body.put("pageUrl",MediaUrl.require(browser.getUrl()));JSONObject headers=new JSONObject().put("User-Agent",browser.getSettings().getUserAgentString()).put("Referer",browser.getUrl());String cookie=android.webkit.CookieManager.getInstance().getCookie(valid);if(cookie!=null)headers.put("Cookie",cookie);body.put("headers",headers);}
        request(target,"/v1/play",body,true,r->{if(!direct){prefs.edit().putString("source",valid).apply();url.setText(valid);}status.setText("Sent. Check playback status for the TV’s result.");Toast.makeText(this,"Sent to TV",Toast.LENGTH_SHORT).show();});
    }catch(Exception e){status.setText("Enter an HTTP or HTTPS video URL.");}}
    private void forgetTv() {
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
    private void control(String command){if(requirePair())request(target,"/v1/control",new JSONObjectBuilder().put("command",command).put("requestId",UUID.randomUUID().toString()).value,true,r->status.setText("TV command accepted."));}
    private interface Reply {void receive(JSONObject result);}
    private void request(String base,String path,JSONObject body,boolean auth,Reply reply){status.setText("Connecting to TV…");final String secret=token;network.execute(()->{HttpURLConnection c=null;try{
        c=(HttpURLConnection)new URL(base+path).openConnection();c.setConnectTimeout(5000);c.setReadTimeout(8000);c.setInstanceFollowRedirects(false);
        if(auth)c.setRequestProperty("Authorization","Bearer "+secret);
        if(body!=null){byte[] bytes=body.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);c.setRequestMethod("POST");c.setRequestProperty("Content-Type","application/json");c.setFixedLengthStreamingMode(bytes.length);c.setDoOutput(true);try(OutputStream out=c.getOutputStream()){out.write(bytes);}}
        int code=c.getResponseCode();InputStream input=code>=400?c.getErrorStream():c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] bytes=new byte[2048];try(InputStream in=input){int n;while(in!=null&&(n=in.read(bytes))!=-1){if(out.size()+n>65536)throw new IOException();out.write(bytes,0,n);}}
        JSONObject result=new JSONObject(out.toString("UTF-8"));if(code==409&&path.equals("/v1/join")&&!body.optBoolean("_newIdentity")){main.post(()->{client=UUID.randomUUID().toString();prefs.edit().putString("client",client).apply();request(base,path,new JSONObjectBuilder().put("name",body.optString("name")).put("clientId",client).put("_newIdentity",true).value,false,reply);});return;}if(code<200||code>=300)throw new IOException(result.optString("error","TV rejected request"));main.post(()->{if(!isDestroyed())reply.receive(result);});
    }catch(Exception e){main.post(()->{if(!isDestroyed()&&(!auth||secret.equals(token)))status.setText(e instanceof IOException&&e.getMessage()!=null?"Connection failed: "+e.getMessage():"Could not connect. Check that the TV is online and the address is correct.");});}finally{if(c!=null)c.disconnect();}});}
    private void discover(){if(discovery!=null)return;status.setText("Finding TVs on this network…");nsd=(NsdManager)getSystemService(NSD_SERVICE);
        discovery=new NsdManager.DiscoveryListener(){public void onDiscoveryStarted(String t){}public void onDiscoveryStopped(String t){}public void onStartDiscoveryFailed(String t,int c){main.post(()->status.setText("Discovery unavailable. Enter the TV address manually."));stopDiscovery();}public void onStopDiscoveryFailed(String t,int c){}public void onServiceLost(NsdServiceInfo i){}
            public void onServiceFound(NsdServiceInfo service){if(!service.getServiceType().contains("_switchboard._tcp"))return;nsd.resolveService(service,new NsdManager.ResolveListener(){public void onResolveFailed(NsdServiceInfo i,int c){}public void onServiceResolved(NsdServiceInfo i){String host=i.getHost().getHostAddress();if(host.contains(":"))host="["+host+"]";String address="http://"+host+":"+i.getPort();byte[] id=i.getAttributes().get("id");String found=id==null?"":new String(id,java.nio.charset.StandardCharsets.UTF_8);main.post(()->{
                if(found.equals(tvId)&&!token.isEmpty()){target=address;prefs.edit().putString("target",target).apply();tv.setText(target);status.setText("Saved TV found.");}
                else button(home,service.getServiceName()+" · "+address,()->{tv.setText(address);status.setText("Choose your name and join this TV.");});
            });}});}};
        nsd.discoverServices("_switchboard._tcp.",NsdManager.PROTOCOL_DNS_SD,discovery);main.postDelayed(this::stopDiscovery,12000);
    }
    private void stopDiscovery(){if(nsd!=null&&discovery!=null)try{nsd.stopServiceDiscovery(discovery);}catch(Exception ignored){}discovery=null;}
    private void openBrowser(String input){try{String route=MediaUrl.require(input);history.visit(route);showBrowser(route,false);}catch(Exception e){status.setText("Enter a web page URL to browse.");}}
    @android.annotation.SuppressLint("SetJavaScriptEnabled") private void showBrowser(String route,boolean restore){
        if(browser==null){
            LinearLayout pane=new LinearLayout(this);pane.setOrientation(LinearLayout.VERTICAL);pane.setTag("browser");
            LinearLayout toolbar=new LinearLayout(this);pane.addView(toolbar);button(toolbar,"Home",()->{history.visit("home");showHome();});button(toolbar,"Send page",()->send(browser.getUrl(),false));button(toolbar,"Find video",this::scanDom);
            detected=new LinearLayout(this);detected.setOrientation(LinearLayout.VERTICAL);ScrollView found=new ScrollView(this);found.addView(detected);pane.addView(found,new LinearLayout.LayoutParams(-1,160));
            browser=new WebView(this);pane.addView(browser,new LinearLayout.LayoutParams(-1,0,1));screen.addView(pane,new LinearLayout.LayoutParams(-1,0,1));
            browser.getSettings().setJavaScriptEnabled(true);browser.getSettings().setDomStorageEnabled(true);browser.getSettings().setAllowFileAccess(false);browser.getSettings().setAllowContentAccess(false);browser.getSettings().setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
            browser.setWebViewClient(new WebViewClient(){
                public boolean shouldOverrideUrlLoading(WebView view,WebResourceRequest r){return !Arrays.asList("https","http").contains(r.getUrl().getScheme());}
                public void onPageStarted(WebView view,String url,android.graphics.Bitmap icon){candidates.clear();detected.removeAllViews();}
                public void onPageFinished(WebView view,String url){if(!restoring&&browserVisible)history.visit(url);restoring=false;scanDom();}
                public WebResourceResponse shouldInterceptRequest(WebView view,WebResourceRequest r){String candidate=r.getUrl().toString();try{if(MediaUrl.direct(candidate))main.post(()->addCandidate(candidate));}catch(IllegalArgumentException ignored){}return null;}
            });
        }
        browserVisible=true;screen.getChildAt(0).setVisibility(View.GONE);screen.getChildAt(1).setVisibility(View.VISIBLE);restoring=restore;browser.onResume();browser.loadUrl(route);
    }
    private void scanDom(){if(browser==null)return;browser.evaluateJavascript("JSON.stringify(Array.from(document.querySelectorAll('video,video source,audio,audio source')).map(v=>v.currentSrc||v.src).filter(u=>u&&/^https?:/.test(u)))",result->{try{String value=new JSONArray("["+result+"]").getString(0);JSONArray urls=new JSONArray(value);for(int i=0;i<urls.length();i++)addCandidate(urls.getString(i));}catch(Exception ignored){}});}
    private void addCandidate(String value){try{String valid=MediaUrl.require(value);if(candidates.size()>=24||!candidates.add(valid))return;button(detected,"Send video "+candidates.size()+" · "+URI.create(valid).getHost(),()->send(valid,true));}catch(Exception ignored){}}
    private void showHome(){browserVisible=false;if(browser!=null){browser.onPause();screen.getChildAt(1).setVisibility(View.GONE);}screen.getChildAt(0).setVisibility(View.VISIBLE);}
    private void restore(String route){if(route.equals("home"))showHome();else{showBrowser(route,true);browser.onResume();}}
    private void back(){if(history.canBack())restore(history.back());else finish();}
    private void forward(){if(history.canForward())restore(history.forward());}
    @Override public void onBackPressed(){back();}
    @Override protected void onNewIntent(Intent intent){super.onNewIntent(intent);receiveShare(intent);}
    private void receiveShare(Intent intent){if(Intent.ACTION_SEND.equals(intent.getAction())){String shared=intent.getStringExtra(Intent.EXTRA_TEXT);if(shared!=null){java.util.regex.Matcher m=java.util.regex.Pattern.compile("https?://[^\\s]+").matcher(shared);if(m.find()){url.setText(m.group());history.visit("home");showHome();}}}}
    @Override protected void onStop(){stopDiscovery();if(browser!=null)browser.onPause();super.onStop();}
    @Override protected void onResume(){super.onResume();if(browser!=null&&browserVisible)browser.onResume();}
    @Override protected void onDestroy(){main.removeCallbacksAndMessages(null);network.shutdownNow();if(browser!=null){browser.stopLoading();browser.destroy();}super.onDestroy();}
    private static final class JSONObjectBuilder {final JSONObject value=new JSONObject();JSONObjectBuilder put(String key,Object v){try{value.put(key,v);return this;}catch(JSONException e){throw new IllegalArgumentException(e);}}}
}
