package ca.jeeth.switchboard;

import android.content.Context;
import android.os.*;
import android.webkit.*;
import ca.jeeth.switchboard.cast.MediaUrl;
import org.json.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

/** Generic last resort for script-created HTML5 players. No provider URLs or page parsers. */
@androidx.annotation.OptIn(markerClass=androidx.media3.common.util.UnstableApi.class)
final class HtmlMediaExtractor {
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final CountDownLatch complete=new CountDownLatch(1);
    private final ExecutorService probes=Executors.newFixedThreadPool(2);
    private final Set<String> seen=new HashSet<>(),pages=new HashSet<>();
    private final ArrayDeque<String> frames=new ArrayDeque<>();
    private volatile boolean closed;private volatile JSONObject result;
    private WebView browser;private long loaded;private boolean clicked;
    // Read standard DOM/media/resource APIs. The page runs its own player/grant JavaScript.
    private static final String SCAN="(()=>{window.open=()=>null;let media=[...document.querySelectorAll('video,audio,video source,audio source')].map(v=>v.currentSrc||v.src).filter(u=>/^https?:/.test(u)&&!u.endsWith('#'));let resources=performance.getEntriesByType('resource').filter(r=>/fetch|xmlhttprequest/.test(r.initiatorType)||/\\.(m3u8|mpd)(?:[?#]|$)/i.test(r.name)).map(r=>r.name);let html=document.documentElement.outerHTML.replaceAll('\\\\/','/');let inline=html.match(/https?:[^\\s\"'<>]+\\.(?:m3u8|mpd)(?:\\?[^\\s\"'<>]*)?/gi)||[];return JSON.stringify({media:[...new Set([...media,...resources,...inline])].slice(0,24),frames:[...document.querySelectorAll('iframe[src]')].map(f=>f.src).filter(u=>/^https?:/.test(u)).slice(0,8)});})()";
    private static final String PLAY="(()=>{window.open=()=>null;document.querySelectorAll('video,audio').forEach(v=>{v.muted=true;v.play().catch(()=>{});});let e=document.querySelector('button[aria-label*=\"play\" i],[class*=\"play-button\" i],.vjs-big-play-button,[title*=\"play\" i]');if(e)e.click();})()";
    static JSONObject resolve(Context context,String page)throws Exception{
        MediaUrl.require(page);HtmlMediaExtractor task=new HtmlMediaExtractor();
        task.ui.post(()->task.start(context.getApplicationContext(),page));
        try{if(!task.complete.await(30,TimeUnit.SECONDS)||task.result==null)throw new IOException("No playable HTML5 media detected");return task.result;}
        finally{task.closed=true;task.ui.post(task::destroy);task.probes.shutdownNow();}
    }
    @android.annotation.SuppressLint("SetJavaScriptEnabled") private void start(Context context,String page){
        if(closed)return;try{browser=new WebView(context);WebSettings s=browser.getSettings();s.setJavaScriptEnabled(true);s.setDomStorageEnabled(true);s.setAllowFileAccess(false);s.setAllowContentAccess(false);s.setMediaPlaybackRequiresUserGesture(false);s.setJavaScriptCanOpenWindowsAutomatically(false);s.setSupportMultipleWindows(true);s.setCacheMode(WebSettings.LOAD_NO_CACHE);
            android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(browser,true);browser.setWebChromeClient(new WebChromeClient(){@Override public boolean onCreateWindow(WebView v,boolean dialog,boolean gesture,Message message){return false;}});
            browser.setWebViewClient(new WebViewClient(){
                @Override public boolean shouldOverrideUrlLoading(WebView view,WebResourceRequest request){String url=request.getUrl().toString();if(!url.startsWith("http://")&&!url.startsWith("https://"))return true;return request.isForMainFrame()&&request.hasGesture()&&!url.equals(view.getUrl());}
                @Override public WebResourceResponse shouldInterceptRequest(WebView view,WebResourceRequest request){String url=request.getUrl().toString();if(NativeStreams.publicPlayer(url))return new WebResourceResponse("text/plain","UTF-8",new ByteArrayInputStream(new byte[0]));try{if(MediaUrl.direct(url))ui.post(()->candidate(url));}catch(Exception ignored){}return null;}
                @Override public void onPageFinished(WebView view,String url){loaded=SystemClock.elapsedRealtime();clicked=false;ui.removeCallbacks(scan);ui.post(scan);}
            });load(page);
        }catch(RuntimeException unsupported){complete.countDown();destroy();}
    }
    private void load(String page){if(closed||NativeStreams.publicPlayer(page)||pages.size()>=8||!pages.add(page))return;loaded=SystemClock.elapsedRealtime();clicked=false;browser.loadUrl(page,Collections.singletonMap("Cache-Control","no-cache"));ui.removeCallbacks(scan);ui.postDelayed(scan,700);}
    private final Runnable scan=new Runnable(){public void run(){if(closed||browser==null)return;
        browser.evaluateJavascript(SCAN,raw->{if(closed)return;try{String text=new JSONArray("["+raw+"]").getString(0);JSONObject found=new JSONObject(text);JSONArray media=found.getJSONArray("media");for(int i=0;i<media.length();i++)candidate(media.getString(i));JSONArray embeds=found.getJSONArray("frames");for(int i=0;i<embeds.length();i++){String u=MediaUrl.require(embeds.getString(i));if(!NativeStreams.publicPlayer(u)&&!pages.contains(u)&&!frames.contains(u))frames.add(u);}}catch(Exception ignored){}
            if(!clicked){clicked=true;browser.evaluateJavascript(PLAY,null);}
            if(SystemClock.elapsedRealtime()-loaded>2500&&!frames.isEmpty()){load(frames.removeFirst());return;}ui.postDelayed(scan,500);
        });
    }};
    private void candidate(String value){if(closed||browser==null||seen.size()>=32||!seen.add(value))return;String url;try{url=MediaUrl.require(value);}catch(Exception invalid){return;}
        String referrer=browser.getUrl(),ua=browser.getSettings().getUserAgentString(),cookie=android.webkit.CookieManager.getInstance().getCookie(url);
        try{probes.execute(()->{HttpURLConnection c=null;try{c=(HttpURLConnection)new URL(url).openConnection();c.setConnectTimeout(7000);c.setReadTimeout(7000);c.setRequestProperty("Range","bytes=0-4095");c.setRequestProperty("User-Agent",ua);if(referrer!=null)c.setRequestProperty("Referer",referrer);if(cookie!=null)c.setRequestProperty("Cookie",cookie);
            int code=c.getResponseCode();if(code!=200&&code!=206)return;byte[] b=new byte[4096];int n;try(InputStream in=c.getInputStream()){int used=0,read;while(used<b.length&&(read=in.read(b,used,b.length-used))!=-1)used+=read;n=used;}if(n<=0)return;String type=c.getContentType();String prefix=new String(b,0,n,java.nio.charset.StandardCharsets.UTF_8).replace("\uFEFF","").trim();boolean hls=prefix.startsWith("#EXTM3U"),dash=prefix.startsWith("<?xml")&&prefix.contains("<MPD")||prefix.startsWith("<MPD");boolean media=hls||dash||type!=null&&(type.startsWith("video/")||type.startsWith("audio/"))||n>8&&b[4]=='f'&&b[5]=='t'&&b[6]=='y'&&b[7]=='p';if(!media)return;
            JSONObject headers=new JSONObject().put("User-Agent",ua);if(referrer!=null)headers.put("Referer",referrer);if(cookie!=null)headers.put("Cookie",cookie);
            JSONObject found=new JSONObject().put("url",url).put("title","Web video").put("http_headers",headers).put("_resolver","html-browser");if(hls)found.put("protocol","m3u8_native");if(dash)found.put("protocol","dash");
            if(!closed&&result==null){result=found;complete.countDown();}
        }catch(Exception ignored){}finally{if(c!=null)c.disconnect();}});}catch(RejectedExecutionException cancelled){/* Lookup completed between the UI scan and probe submission. */}
    }
    private void destroy(){ui.removeCallbacks(scan);if(browser!=null){browser.stopLoading();browser.loadUrl("about:blank");browser.destroy();browser=null;}}
}
