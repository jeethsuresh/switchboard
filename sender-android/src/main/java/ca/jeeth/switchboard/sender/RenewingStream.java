package ca.jeeth.switchboard.sender;

import android.os.Handler;
import android.webkit.WebView;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** Main-thread owner of a single immediate send. Polls carry no browser URLs or cookies. */
final class RenewingStream {
    interface Transport {
        void request(RenewingStream owner, String path, JSONObject body, Consumer<JSONObject> reply, IntConsumer error);
    }

    private final String playId, pageUrl;
    private final WebView browser;
    private final BrowserMedia media;
    private final Handler main;
    private final Consumer<String> status;
    private final Transport transport;
    private String selectedUrl, lastChallenge = "", challenge;
    private int after, failures;
    private boolean loading, refreshing, collecting;
    private volatile boolean closed;
    private final Runnable poll = this::poll;
    private final Runnable expire = () -> answer(null);
    private final Runnable collect = this::collect;

    RenewingStream(String playId, String pageUrl, String selectedUrl, WebView browser, BrowserMedia media,
            Handler main, Transport transport, Consumer<String> status) {
        this.playId = playId;
        this.pageUrl = pageUrl;
        this.selectedUrl = selectedUrl;
        this.browser = browser;
        this.media = media;
        this.main = main;
        this.transport = transport;
        this.status = status;
        after = media.page().sequence();
    }

    boolean closed() { return closed; }

    void close() {
        closed = true;
        main.removeCallbacks(poll);
        main.removeCallbacks(expire);
        main.removeCallbacks(collect);
    }

    void started(String url) {
        if (loading && pageUrl.equals(url)) {
            loading = false;
            after = 0;
        } else close();
    }

    private boolean current() {
        if (!closed && !pageUrl.equals(browser.getUrl())) close();
        return !closed;
    }

    void poll() {
        if (!current()) return;
        transport.request(this, "/v1/renewal?playId=" + playId, null, response -> {
            if (!current()) return;
            failures = 0;
            if (!response.optBoolean("active")) {
                close();
                status.accept("Automatic refresh ended.");
                return;
            }
            String id = response.optString("renewalId");
            if (id.isEmpty() || id.equals(lastChallenge)) {
                main.postDelayed(poll, 3000);
                return;
            }
            if (!id.matches("[A-Za-z0-9_-]{1,80}")) { close(); return; }
            lastChallenge = challenge = id;
            status.accept("Refreshing the video link…");
            DetectedStreams.Resource fresh = media.page().replacement(selectedUrl, after);
            if (fresh != null) {
                answer(fresh);
                return;
            }
            refreshing = true;
            main.postDelayed(expire, 9000);
            media.checkReload(pageUrl, safe -> {
                if (!current() || !id.equals(challenge)) return;
                if (safe) {
                    // Repeat only the original, browser-observed GET. Never replay a form submission.
                    loading = true;
                    browser.loadUrl(pageUrl, java.util.Collections.singletonMap("Cache-Control", "no-cache"));
                } else {
                    status.accept("Start playback on this page to refresh the video link.");
                    changed();
                }
            });
        }, this::failed);
    }

    void changed() {
        if (!closed && refreshing && !loading && !collecting) {
            collecting = true;
            main.postDelayed(collect, 1000);
        }
    }

    private void collect() {
        collecting = false;
        if (!current() || !refreshing) return;
        DetectedStreams.Resource fresh = media.page().replacement(selectedUrl, after);
        if (fresh != null) answer(fresh);
        else changed();
    }

    private void answer(DetectedStreams.Resource resource) {
        if (!current() || challenge == null) return;
        main.removeCallbacks(expire);
        main.removeCallbacks(collect);
        refreshing = loading = collecting = false;
        try {
            JSONObject body = new JSONObject().put("playId", playId).put("renewalId", challenge);
            if (resource == null) body.put("declined", true);
            else {
                media.page().attach(body, resource, browser.getSettings().getUserAgentString(),
                        media::cookiesFor);
                selectedUrl = resource.url;
                after = media.page().sequence();
            }
            challenge = null;
            transport.request(this, "/v1/renewal", body, response -> {
                if (!current()) return;
                status.accept(resource == null ? "Start the video here and send it again to refresh."
                        : "Sent a fresh link. Keep this page open for automatic refresh.");
                main.postDelayed(poll, 3000);
            }, this::failed);
        } catch (JSONException | IllegalArgumentException invalid) {
            if (resource != null) answer(null);
            else close();
        }
    }

    private void failed(int code) {
        if (!current()) return;
        if ((code >= 400 && code < 500 && code != 409) || ++failures >= 3) {
            close();
            status.accept(code == 401 ? "Join the TV again to refresh this video." : "Automatic refresh is unavailable.");
        } else main.postDelayed(poll, 3000);
    }
}
