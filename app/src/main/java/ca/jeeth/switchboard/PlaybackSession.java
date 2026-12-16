package ca.jeeth.switchboard;

import ca.jeeth.switchboard.cast.MediaUrl;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.TimeUnit;
import okhttp3.*;
import org.json.*;

/**
 * A fresh session per resolved source. Only the connection pool is shared.
 * Network interceptors run for every hop, including redirects within one load.
 */
final class PlaybackSession implements Interceptor {
    private static final OkHttpClient TRANSPORT = new OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
            .followSslRedirects(false).build();

    enum Resource { PLAYLIST, SEGMENT, KEY }

    private static final class Scope {
        final HttpUrl url;
        final String directory;
        final boolean primary, segment;
        final Map<String,String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);

        Scope(String url, JSONObject defaults, JSONObject supplied, boolean primary, boolean segment) {
            this.primary = primary;
            this.segment = segment;
            this.url = HttpUrl.get(MediaUrl.require(url));
            String path = this.url.encodedPath();
            directory = path.substring(0, path.lastIndexOf('/') + 1);
            copy(defaults);
            copy(supplied);
        }

        private void copy(JSONObject source) {
            if (source == null) return;
            for (Iterator<String> it = source.keys(); it.hasNext();) {
                String key = it.next(), value = source.optString(key);
                // Media3 controls Range, encoding and connection headers.
                if (key.matches("(?i)Cookie|Referer|User-Agent|Origin|Accept|Accept-Language|Authorization")
                        && value.matches("[\\x20-\\x7e]*")) headers.put(key, value);
            }
        }

        int match(HttpUrl target, Resource resource) {
            if (!sameOrigin(url, target)) return -1;
            if (segment && resource != Resource.SEGMENT) return -1;
            if (target.encodedPath().equals(url.encodedPath())
                    && Objects.equals(target.encodedQuery(), url.encodedQuery())) return Integer.MAX_VALUE;
            // Auxiliary keys and playlists are exact grants. In particular, /key must never
            // turn into permission to send its cookie to every other path on the CDN.
            if (!primary && !segment) return -1;
            if (!target.encodedPath().startsWith(directory)) return -1;
            return directory.length() * 2 + (segment ? 1 : 0);
        }
    }

    private final List<Scope> scopes = new ArrayList<>();
    private final Map<String,Cookie> cookies = new LinkedHashMap<>();

    PlaybackSession(String url, JSONObject defaults, JSONObject headers, JSONArray others) {
        scopes.add(new Scope(url, defaults, headers, true, false));
        if (others != null) for (int i = 0; i < others.length(); i++) {
            JSONObject entry = others.optJSONObject(i);
            scopes.add(new Scope(entry.optString("url"), null, entry.optJSONObject("headers"), false, entry.optBoolean("segment")));
        }
    }

    OkHttpClient client() {
        return TRANSPORT.newBuilder().addNetworkInterceptor(this).build();
    }

    private static boolean sameOrigin(HttpUrl a, HttpUrl b) {
        return a.scheme().equals(b.scheme()) && a.host().equals(b.host()) && a.port() == b.port();
    }

    private static String origin(HttpUrl url) {
        return url.scheme() + "://" + url.host() + ":" + url.port() + "\n";
    }

    private synchronized void remember(Response response) {
        HttpUrl url = response.request().url();
        for (Cookie cookie : Cookie.parseAll(url, response.headers())) {
            // Keep even an expired replacement as a tombstone for a sender's stale cookie.
            String key = origin(url) + cookie.name() + "\n" + cookie.path();
            if (cookie.name().length() + cookie.value().length() + key.length() > 8192) continue;
            cookies.put(key, cookie);
            if (cookies.size() > 64) cookies.remove(cookies.keySet().iterator().next());
        }
    }

    private synchronized String cookieHeader(HttpUrl url, String initial) {
        if (cookies.isEmpty()) return initial;
        String prefix = origin(url);
        List<Cookie> matches = new ArrayList<>();
        for (Map.Entry<String,Cookie> entry : cookies.entrySet()) {
            if (entry.getKey().startsWith(prefix) && entry.getValue().matches(url)) matches.add(entry.getValue());
        }
        if (matches.isEmpty()) return initial;
        matches.sort((a, b) -> Integer.compare(b.path().length(), a.path().length()));
        Set<String> replaced = new HashSet<>();
        List<String> values = new ArrayList<>();
        for (Cookie cookie : matches) {
            if (replaced.add(cookie.name()) && cookie.expiresAt() > System.currentTimeMillis())
                values.add(cookie.name() + "=" + cookie.value());
        }
        if (initial != null) for (String pair : initial.split("; *")) {
            int index = pair.indexOf('=');
            if (index > 0 && !replaced.contains(pair.substring(0, index))) values.add(pair);
        }
        return String.join("; ", values);
    }

    Request apply(Request request) {
        HttpUrl target = request.url();
        Request.Builder builder = request.newBuilder();
        for (String key : new String[]{"Cookie", "Origin", "Referer", "Authorization"}) builder.removeHeader(key);
        Scope selected = null;
        int best = -1;
        for (Scope scope : scopes) {
            int score = scope.match(target, request.tag(Resource.class));
            if (score > best) {
                selected = scope;
                best = score;
            }
        }
        String agent = scopes.get(0).headers.get("User-Agent");
        if (agent != null) builder.header("User-Agent", agent);
        if (selected != null) {
            for (Map.Entry<String,String> entry : selected.headers.entrySet()) {
                if (!entry.getKey().equalsIgnoreCase("Cookie")) builder.header(entry.getKey(), entry.getValue());
            }
        }
        String cookie = cookieHeader(target, selected == null ? null : selected.headers.get("Cookie"));
        if (cookie != null && !cookie.isEmpty() && cookie.length() <= 8192) builder.header("Cookie", cookie);
        return builder.build();
    }

    @Override public Response intercept(Chain chain) throws IOException {
        Response response = chain.proceed(apply(chain.request()));
        remember(response);
        return response;
    }
}
