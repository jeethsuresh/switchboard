package ca.jeeth.switchboard.sender;

import ca.jeeth.switchboard.cast.MediaCandidate;
import ca.jeeth.switchboard.cast.MediaUrl;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** One page's observed GETs. Only browser traffic can supply credentials to a grant. */
final class DetectedStreams {
    private static final int MAX_BODY = 16 * 1024;
    private static final Pattern HLS_LINK = Pattern.compile("(?:^|[:,])URI=\"([^\"]+)\"");
    private static final Pattern AUTH_ROUTE = Pattern.compile(
            "(?i)(?:^|[^a-z0-9])(?:login|logout|log[-_]?in|log[-_]?out|sign[-_]?(?:in|out|up)|"
            + "oauth2?|oidc|saml|sso|auth(?:entication|orize)?|callback|consent|register|password|verify|"
            + "magic[-_]?link|checkout|payment|session|access_token|id_token|csrf|code|redirect_uri)(?:$|[^a-z0-9])");
    private final Set<String> audioRenditions = new HashSet<>();
    private final Map<String,Resource> observed = new LinkedHashMap<>();
    private final Map<String,Resource> candidates = new LinkedHashMap<>();
    private int probes, sequence;

    // Ordering matters when several linked resources share a URL or the grant is full.
    private enum Role {
        KEY, PLAYLIST, SEGMENT;
        static Role first(Role a, Role b) { return a.compareTo(b) <= 0 ? a : b; }
    }

    static final class Resource {
        final String url;
        final Map<String,String> headers = new LinkedHashMap<>();
        final Map<String,Role> links = new LinkedHashMap<>();
        MediaCandidate media;
        boolean probed, rejected;
        int observedAt;

        Resource(String url) { this.url = url; }

        void observe(Map<String,String> request) {
            headers.clear();
            for (String allowed : new String[]{"Referer", "Origin", "Cookie"}) {
                for (Map.Entry<String,String> item : request.entrySet()) {
                    if (!allowed.equalsIgnoreCase(item.getKey())) continue;
                    String value = item.getValue();
                    if (value == null || value.length() > 8192 || value.chars().anyMatch(Character::isISOControl)) continue;
                    try {
                        if (allowed.equals("Cookie") || allowed.equals("Origin") && value.equals("null")) {
                            headers.put(allowed, value);
                        } else {
                            String url = MediaUrl.require(value);
                            URI uri = URI.create(url);
                            if (!allowed.equals("Origin") || uri.getRawPath().isEmpty()
                                    && uri.getRawQuery() == null && uri.getRawFragment() == null) headers.put(allowed, url);
                        }
                    } catch (IllegalArgumentException ignored) { /* Malformed browser metadata. */ }
                }
            }
        }

        Map<String,String> authorized(String userAgent, Function<String,String> cookies) {
            Map<String,String> result = new LinkedHashMap<>(headers);
            result.put("User-Agent", userAgent);
            String cookie = observedAt == 0 ? null : cookies.apply(url);
            if (cookie != null) {
                result.remove("Cookie");
                if (!cookie.isEmpty() && cookie.length() <= 8192 && cookie.chars().noneMatch(Character::isISOControl))
                    result.put("Cookie", cookie);
            }
            return result;
        }

        private void parseLinks(String prefix, Set<String> audioRenditions) {
            URI base = URI.create(url);
            boolean master = prefix.contains("#EXT-X-STREAM-INF:");
            for (String line : prefix.split("\\r?\\n")) {
                line = line.trim();
                if (line.isEmpty()) continue;
                Role role = master ? Role.PLAYLIST : Role.SEGMENT;
                boolean audio = line.startsWith("#EXT-X-MEDIA:") && line.matches(".*[:,]TYPE=AUDIO(?:,.*)?");
                if (line.startsWith("#")) {
                    if (line.startsWith("#EXT-X-KEY:") || line.startsWith("#EXT-X-SESSION-KEY:")) role = Role.KEY;
                    else if (line.matches("#EXT-X-(MEDIA|I-FRAME-STREAM-INF|RENDITION-REPORT):.*")) role = Role.PLAYLIST;
                    else if (line.matches("#EXT-X-(MAP|PART|PRELOAD-HINT):.*")) role = Role.SEGMENT;
                    else continue;
                    Matcher link = HLS_LINK.matcher(line);
                    if (!link.find()) continue;
                    line = link.group(1);
                }
                // A long VOD can rotate keys well beyond the first batch of segments.
                if (links.size() >= 96 && role == Role.SEGMENT) continue;
                if (links.size() >= 256) break;
                try {
                    String link = MediaUrl.require(base.resolve(line).toString());
                    links.merge(link, role, Role::first);
                    if (audio && !url.equals(link)) audioRenditions.add(link);
                } catch (IllegalArgumentException ignored) { /* unsupported HLS URI */ }
            }
        }
    }

    Resource observe(String url, Map<String,String> request) {
        Resource resource = hint(url);
        resource.observe(request);
        resource.observedAt = ++sequence;
        return resource;
    }

    Resource hint(String url) {
        url = MediaUrl.require(url);
        Resource resource = observed.get(url);
        if (resource == null) {
            if (observed.size() >= 256) {
                // Keep the chosen playlist, but let a long-running page expose a new grant.
                Iterator<String> iterator = observed.keySet().iterator();
                while (iterator.hasNext()) if (!candidates.containsKey(iterator.next())) {iterator.remove(); break;}
            }
            resource = new Resource(url);
            observed.put(url, resource);
        }
        return resource;
    }

    Resource lookup(String url) { return observed.get(url); }

    boolean classify(Resource resource, String mime, String prefix) {
        if (observed.get(resource.url) != resource || resource.rejected) return false;
        MediaCandidate media = MediaCandidate.detect(resource.url, mime, prefix);
        if (media == null) {
            if (!prefix.isEmpty()) {
                resource.rejected = true;
                resource.media = null;
                return candidates.remove(resource.url) != null;
            }
            return false;
        }
        if (media.hls && audioRenditions.contains(resource.url)) media = MediaCandidate.audioPlaylist();
        if (resource.media != null && resource.media.rank >= media.rank && prefix.isEmpty()) return false;
        if (resource.media == null && candidates.size() >= 24) {
            List<Resource> sorted = ranked();
            Resource weakest = sorted.get(sorted.size() - 1);
            if (weakest.media.rank >= media.rank) return false;
            candidates.remove(weakest.url);
            weakest.media = null;
        }
        resource.media = media;
        if (media.hls && !prefix.isEmpty()) {
            resource.parseLinks(prefix, audioRenditions);
            for (String link : resource.links.keySet()) {
                Resource child = candidates.get(link);
                if (child != null && child.media.hls && audioRenditions.contains(link))
                    child.media = MediaCandidate.audioPlaylist();
            }
        }
        candidates.put(resource.url, resource);
        return true;
    }

    boolean beginProbe(Resource resource) {
        if (resource.observedAt == 0 || resource.rejected || resource.probed || probes >= 24 || (resource.media == null && probes >= 16)) return false;
        if (resource.media != null && !resource.media.hls) return false;
        String path = URI.create(resource.url).getPath().toLowerCase(Locale.ROOT);
        if (path.matches(".*\\.(ts|m4s|vtt|key|aac|cmfa|cmfv|css|js|json|woff2?|svg|jpg|jpeg|png|webp)$")) return false;
        resource.probed = true;
        probes++;
        return true;
    }

    List<Resource> ranked() {
        List<Resource> result = new ArrayList<>(candidates.values());
        result.sort((a,b) -> Integer.compare(b.media.rank, a.media.rank));
        return result;
    }

    // Allow token rotation but do not switch to a different origin, media path or named asset.
    static boolean matches(String previous, String candidate) {
        URI a = URI.create(MediaUrl.require(previous)), b = URI.create(MediaUrl.require(candidate));
        return sameOrigin(a, b) && a.getRawPath().equals(b.getRawPath()) && asset(a).equals(asset(b));
    }

    static boolean sameOrigin(URI a, URI b) {
        return a.getScheme().equalsIgnoreCase(b.getScheme()) && a.getHost().equalsIgnoreCase(b.getHost())
                && port(a) == port(b);
    }

    static boolean canReload(String pageUrl, String lastGet) {
        if (!pageUrl.equals(lastGet)) return false;
        URI uri = URI.create(MediaUrl.require(pageUrl));
        return !AUTH_ROUTE.matcher(uri.getPath()).find()
                && (uri.getQuery() == null || !AUTH_ROUTE.matcher(uri.getQuery()).find())
                && uri.getFragment() == null;
    }

    private static int port(URI uri) {
        return uri.getPort() != -1 ? uri.getPort() : "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    private static List<String> asset(URI uri) {
        List<String> result = new ArrayList<>();
        if (uri.getRawQuery() != null) for (String param : uri.getRawQuery().split("&")) {
            if (param.matches("(?i)(id|video|asset|file|channel|episode|track|video_?id|asset_?id|content_?id|stream|src)=.*")) result.add(param);
        }
        Collections.sort(result);
        return result;
    }

    int sequence() { return sequence; }

    Resource replacement(String previous, int after) {
        Resource best = null;
        for (Resource item : candidates.values()) {
            if (!item.media.hls || !matches(previous, item.url) || item.observedAt <= after) continue;
            if (best == null || item.observedAt > best.observedAt) best = item;
        }
        return best;
    }

    void attach(JSONObject body, Resource selected, String userAgent, Function<String,String> cookies) throws JSONException {
        if (candidates.get(selected.url) != selected) throw new IllegalArgumentException("Select a current stream.");
        body.put("url", selected.url).put("mime", selected.media.mime)
                .put("headers", new JSONObject(selected.authorized(userAgent, cookies)));
        if (bytes(body) > MAX_BODY) throw new IllegalArgumentException("This playback session is too large to send.");
        if (!selected.media.hls || selected.links.isEmpty()) return;
        JSONArray scopes = new JSONArray();
        body.put("scopes", scopes);
        Map<Resource,Role> extras = new LinkedHashMap<>();
        Set<Resource> traversed = new HashSet<>();
        Deque<Resource> pending = new ArrayDeque<>();
        pending.add(selected);
        while (!pending.isEmpty()) {
            Resource playlist = pending.remove();
            if (!traversed.add(playlist)) continue;
            for (Map.Entry<String,Role> entry : playlist.links.entrySet()) {
                Resource child = observed.get(entry.getKey());
                if (child == null || child == selected || child.observedAt == 0) continue;
                Role role = entry.getValue();
                if (role == Role.PLAYLIST && !child.links.isEmpty()) pending.add(child);
                extras.merge(child, role, Role::first);
            }
        }
        Set<URI> directories = new HashSet<>();
        for (Role role : Role.values()) {
            for (Map.Entry<Resource,Role> entry : extras.entrySet()) {
                if (entry.getValue() != role) continue;
                Resource child = entry.getKey();
                boolean segment = role == Role.SEGMENT;
                if (segment && !directories.add(URI.create(child.url).resolve("."))) continue;
                Map<String,String> headers = child.authorized(userAgent, cookies);
                headers.remove("User-Agent");
                JSONObject scope = new JSONObject().put("url", child.url).put("headers", new JSONObject(headers));
                if (segment) scope.put("segment", true);
                scopes.put(scope);
                if (bytes(body) > MAX_BODY) scopes.remove(scopes.length() - 1);
                if (scopes.length() == 12) return;
            }
        }
        if (scopes.length() == 0) body.remove("scopes");
    }

    private static int bytes(JSONObject body) {
        return body.toString().getBytes(StandardCharsets.UTF_8).length;
    }
}
