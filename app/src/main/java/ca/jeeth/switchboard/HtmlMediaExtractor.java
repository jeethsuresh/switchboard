package ca.jeeth.switchboard;

import android.content.Context;
import android.os.*;
import android.webkit.*;
import ca.jeeth.switchboard.cast.MediaUrl;
import ca.jeeth.switchboard.cast.MediaCandidate;
import okhttp3.Request;
import okhttp3.Response;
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
    private int bestRank;
    private final Runnable choose = complete::countDown;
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
    private void candidate(String value) {
        if (closed || browser == null || seen.size() >= 32 || !seen.add(value)) return;
        try {
            String url = MediaUrl.require(value);
            String page = MediaUrl.require(browser.getUrl());
            String agent = browser.getSettings().getUserAgentString();
            URI origin = URI.create(page), media = URI.create(url);
            boolean local = origin.getScheme().equalsIgnoreCase(media.getScheme())
                    && origin.getRawAuthority().equalsIgnoreCase(media.getRawAuthority());
            String referer = local ? page : origin.getScheme() + "://" + origin.getRawAuthority() + "/";
            String cookie = local ? android.webkit.CookieManager.getInstance().getCookie(url) : null;
            JsonBody headers = new JsonBody().put("User-Agent", agent).put("Referer", referer);
            if (cookie != null) headers.put("Cookie", cookie);
            probes.execute(() -> probe(url, headers));
        } catch (IllegalArgumentException | RejectedExecutionException ignored) {
            // The page may have closed or supplied a non-network URL.
        }
    }

    private void probe(String url, JSONObject headers) {
        if (closed) return;
        try {
            Request request = new Request.Builder().url(url).header("Range", "bytes=0-16383").build();
            try (Response response = new PlaybackSession(url, null, headers, null).client().newBuilder()
                    .callTimeout(7, TimeUnit.SECONDS).build().newCall(request).execute()) {
                if (!response.isSuccessful()) return;
                String prefix = response.peekBody(16384).string();
                if (prefix.isEmpty()) return;
                MediaCandidate candidate = MediaCandidate.detect(url, response.header("Content-Type"), prefix);
                if (candidate == null) return;
                JsonBody found = new JsonBody().put("url", url).put("title", "Web video")
                        .put("http_headers", headers).put("_resolver", "html-browser");
                if (candidate.hls) found.put("protocol", "m3u8_native");
                if (candidate.mime.equals("application/dash+xml")) found.put("protocol", "dash");
                ui.post(() -> consider(candidate, found));
            }
        } catch (Exception ignored) {
            // A blocked or stale resource must not prevent checking the rest of the page.
        }
    }

    private void consider(MediaCandidate candidate, JSONObject found) {
        if (closed || candidate.rank <= bestRank) return;
        if (result == null) ui.postDelayed(choose, candidate.audioOnly ? 1800 : 800);
        result = found;
        bestRank = candidate.rank;
        if (bestRank == 100) complete.countDown();
    }

    private void destroy() {
        ui.removeCallbacks(scan);
        ui.removeCallbacks(choose);
        if (browser != null) {
            browser.stopLoading();
            browser.loadUrl("about:blank");
            browser.destroy();
            browser = null;
        }
    }
}
