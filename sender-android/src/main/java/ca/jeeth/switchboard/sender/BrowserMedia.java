package ca.jeeth.switchboard.sender;

import android.os.Handler;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import ca.jeeth.switchboard.cast.MediaUrl;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Read-only media discovery. No browser bridge, response rewriting or arbitrary script input. */
final class BrowserMedia {
    private static final String SCAN = "(()=>{const entries=performance.getEntriesByType('resource')"
            + ".filter(r=>/^(video|audio|fetch|xmlhttprequest)$/i.test(r.initiatorType))"
            + ".slice(-64).map(r=>[r.name,r.contentType||'']);"
            + "const dom=Array.from(document.querySelectorAll('video,video source,audio,audio source'))"
            + ".slice(0,24).map(v=>[v.currentSrc||v.src,(v.type||'').slice(0,128),true]);"
            + "return JSON.stringify(dom.concat(entries).filter(([u])=>u&&u.length<=8192&&/^https?:/.test(u)));})()";

    private final Handler main;
    private final WebView browser;
    private final Runnable changed;
    private final ExecutorService pool = Executors.newFixedThreadPool(2);
    private volatile DetectedStreams page = new DetectedStreams();
    private boolean scanPending;
    private volatile boolean active;
    private volatile String lastGet = "";
    private final Runnable scanLater = () -> { scanPending = false; scan(); };

    BrowserMedia(Handler main, WebView browser, Runnable changed) {
        this.main = main;
        this.browser = browser;
        this.changed = changed;
    }

    DetectedStreams page() { return page; }

    void checkReload(String pageUrl, java.util.function.Consumer<Boolean> reply) {
        if (!DetectedStreams.canReload(pageUrl, lastGet)) {
            reply.accept(false);
            return;
        }
        DetectedStreams current = page;
        browser.evaluateJavascript("!document.querySelector('form[method=post i],input[type=password i],"
                + "input[autocomplete=one-time-code i],input[autocomplete=username i]')", result -> {
            if (active && current == page) reply.accept("true".equals(result) && pageUrl.equals(lastGet));
        });
    }

    // Android may hide Cookie in intercepted requests. Only consult the cookie store for
    // the top page's own origin. Other hosts keep exactly what the browser exposed.
    String cookiesFor(String url) {
        try {
            URI origin = URI.create(MediaUrl.require(browser.getUrl()));
            if (DetectedStreams.sameOrigin(origin, URI.create(url))) {
                String cookies = CookieManager.getInstance().getCookie(url);
                return cookies == null ? "" : cookies;
            }
        } catch (IllegalArgumentException ignored) { /* Page is navigating away. */ }
        return null;
    }

    void reset() {
        page = new DetectedStreams();
        main.removeCallbacks(scanLater);
        scanPending = false;
    }

    void setActive(boolean active) {
        this.active = active;
        lastGet = "";
        reset();
    }

    void close() {
        setActive(false);
        pool.shutdownNow();
    }

    // WebView calls this off the UI thread. Page identity invalidates queued work on navigation.
    void observe(WebResourceRequest request) {
        if (!active) return;
        if (request.isForMainFrame()) {
            lastGet = "GET".equals(request.getMethod()) ? request.getUrl().toString() : "";
            return;
        }
        if (!"GET".equals(request.getMethod())) return;
        DetectedStreams current = page;
        String url = request.getUrl().toString();
        Map<String,String> headers = request.getRequestHeaders();
        main.post(() -> {
            if (!active || page != current || pool.isShutdown()) return;
            try {
                DetectedStreams.Resource item = current.observe(url, headers);
                if (MediaUrl.direct(item.url)) inspect(current, item, "", false);
                if (!scanPending) {
                    scanPending = true;
                    main.postDelayed(scanLater, 750);
                }
            } catch (IllegalArgumentException ignored) { /* Browser-only URL. */ }
        });
    }

    void scan() {
        if (!active) return;
        DetectedStreams current = page;
        browser.evaluateJavascript(SCAN, raw -> {
            if (!active || page != current || pool.isShutdown()) return;
            try {
                JSONArray entries = new JSONArray(new JSONArray("[" + raw + "]").getString(0));
                for (int i = 0; i < entries.length(); i++) {
                    JSONArray entry = entries.getJSONArray(i);
                    DetectedStreams.Resource item = current.lookup(entry.getString(0));
                    // Lazy DOM sources remain selectable, but cannot cause probes or cookie lookups.
                    if (item == null && entry.optBoolean(2)) {
                        try { item = current.hint(entry.getString(0)); }
                        catch (IllegalArgumentException ignored) { continue; }
                    }
                    if (item != null) inspect(current, item, entry.optString(1), true);
                }
            } catch (Exception ignored) { /* Document unloaded or unavailable. */ }
        });
    }

    private void inspect(DetectedStreams current, DetectedStreams.Resource item, String type, boolean resource) {
        if (current.classify(item, type, "")) changed.run();
        if (item.media == null && (!resource || !type.isEmpty() &&
                !type.matches("(?i)(application/octet-stream|text/plain|binary/octet-stream)(;.*)?"))) return;
        if (!current.beginProbe(item)) return;
        Map<String,String> headers = item.authorized(browser.getSettings().getUserAgentString(),
                this::cookiesFor);
        pool.execute(() -> {
            if (page != current) return;
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL(item.url).openConnection();
                connection.setConnectTimeout(3500);
                connection.setReadTimeout(3500);
                connection.setUseCaches(false);
                connection.setInstanceFollowRedirects(false);
                connection.setRequestProperty("Range", "bytes=0-16383");
                connection.setRequestProperty("Accept-Encoding", "identity");
                for (Map.Entry<String,String> entry : headers.entrySet()) {
                    connection.setRequestProperty(entry.getKey(), entry.getValue());
                }
                int status = connection.getResponseCode();
                if (status != 200 && status != 206) return;
                String typeHeader = connection.getHeaderField("Content-Type");
                String mime = typeHeader == null ? "" : typeHeader;
                byte[] bytes = new byte[16384];
                int used = 0;
                try (InputStream stream = connection.getInputStream()) {
                    int count;
                    while (used < bytes.length && page == current
                            && (count = stream.read(bytes, used, bytes.length - used)) != -1) used += count;
                }
                String prefix = new String(bytes, 0, used, StandardCharsets.UTF_8);
                main.post(() -> {
                    if (page == current && current.classify(item, mime, prefix)) changed.run();
                });
            } catch (IOException | RuntimeException ignored) {
                // Some servers reject range reads. Keep candidates identified by MIME or URL.
            } finally {
                if (connection != null) connection.disconnect();
            }
        });
    }
}
