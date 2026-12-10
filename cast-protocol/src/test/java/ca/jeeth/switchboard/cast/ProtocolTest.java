package ca.jeeth.switchboard.cast;

import org.junit.*;
import static org.junit.Assert.*;
import org.json.*;
import java.net.*;
import java.net.http.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

public class ProtocolTest {
    private ReceiverServer receiver;
    private final Map<String,String> disk=new HashMap<>();
    private final AtomicInteger accepted=new AtomicInteger();
    private String base;
    private String pairedToken;
    private final HttpClient client=HttpClient.newHttpClient();
    @Before public void start() throws Exception {
        receiver=new ReceiverServer(0,new ReceiverServer.Storage(){public String get(String k){return disk.getOrDefault(k,"");}public void put(String k,String v){disk.put(k,v);}},new ReceiverServer.Commands(){public void accept(JSONObject r){accepted.incrementAndGet();}public JSONObject status(){return new JSONObject().put("state","waiting");}});
        receiver.start(1000,true);base="http://127.0.0.1:"+receiver.getListeningPort();
    }
    @After public void stop(){receiver.stop();}
    private HttpResponse<String> call(String path,String body,String token,String origin) throws Exception {
        HttpRequest.Builder r=HttpRequest.newBuilder(URI.create(base+path));
        if(token!=null)r.header("Authorization","Bearer "+token);
        if(origin!=null)r.header("Origin",origin);
        if(body!=null)r.header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(body));
        return client.send(r.build(),HttpResponse.BodyHandlers.ofString());
    }
    private String pair() throws Exception {HttpResponse<String> r=call("/v1/pair",new JSONObject().put("name","Alice").put("clientId","test-client-1234").toString(),pairedToken,null);assertEquals(r.body(),200,r.statusCode());pairedToken=new JSONObject(r.body()).getString("token");return pairedToken;}
    @Test public void authIdempotencyAndRevocation() throws Exception {
        assertEquals(200,call("/v1/info",null,null,null).statusCode());
        String play=new JSONObject().put("url","https://youtu.be/abcdefghijk").put("requestId","one").toString();
        assertEquals(401,call("/v1/play",play,null,null).statusCode());
        String token=pair();assertEquals(token,pair());
        assertEquals(403,call("/v1/play",play,token,"https://evil.example").statusCode());
        assertEquals(202,call("/v1/play",play,token,null).statusCode());
        assertEquals(202,call("/v1/play",play,token,null).statusCode());assertEquals(1,accepted.get());
        assertEquals(200,call("/v1/status",null,token,null).statusCode());
        receiver.revoke();assertEquals(401,call("/v1/play",play,token,null).statusCode());
    }
    @Test public void tvIdentitySurvivesRestartWithoutParticipantTokens() throws Exception {
        String token=pair(),id=receiver.id;stop();start();assertEquals(id,receiver.id);assertEquals(401,call("/v1/status",null,token,null).statusCode());
    }
    @Test public void rejectsUnsafeUrlsHeadersCommandsAndOversizedBodies() throws Exception {
        String token=pair();
        for(String url:Arrays.asList("file:///etc/passwd","intent://host","javascript:alert(1)","https://user:pass@host/a"))
            assertEquals(400,call("/v1/play",new JSONObject().put("url",url).put("requestId","bad").toString(),token,null).statusCode());
        assertEquals(400,call("/v1/play",new JSONObject().put("url","https://example.com/a.m3u8").put("pageUrl","file:///private").put("requestId","bad-page").toString(),token,null).statusCode());
        String unsafe=new JSONObject().put("url","https://example.com/v.mp4").put("requestId","header").put("headers",new JSONObject().put("Host","localhost")).toString();
        assertEquals(400,call("/v1/play",unsafe,token,null).statusCode());
        assertEquals(400,call("/v1/control","{\"command\":\"delete\",\"requestId\":\"bad\"}",token,null).statusCode());
        // A size rejection may close while the HTTP client is still writing its body.
        try {assertEquals(400,call("/v1/play","x".repeat(17000),token,null).statusCode());}
        catch(IOException earlyDisconnect) { /* Closing an oversized request is also a rejection. */ }
        assertEquals(200,call("/v1/status",null,token,null).statusCode());
        assertEquals(0,accepted.get());
    }
    @Test public void noPinJoinCannotStealAnExistingParticipant() throws Exception {
        String token=pair();String body=new JSONObject().put("clientId","test-client-1234").put("name","Impostor").toString();
        assertEquals(409,call("/v1/join",body,null,null).statusCode());
        assertEquals(200,call("/v1/join",body,token,null).statusCode());
        assertEquals(200,call("/v1/join",new JSONObject().put("clientId","new-browser-1234").put("name","Bob").toString(),null,null).statusCode());
    }
    @Test public void servesBundledSenderWithRestrictiveHeaders() throws Exception {
        HttpResponse<String> page=call("/",null,null,null);
        assertEquals(200,page.statusCode());assertTrue(page.body().contains("id=\"pair-form\""));
        assertEquals("no-store",page.headers().firstValue("cache-control").get());
        assertTrue(page.headers().firstValue("content-security-policy").get().contains("frame-ancestors 'none'"));
        assertEquals("DENY",page.headers().firstValue("x-frame-options").get());
        assertFalse(page.headers().firstValue("access-control-allow-origin").isPresent());
        HttpResponse<String> head=client.send(HttpRequest.newBuilder(URI.create(base+"/")).method("HEAD",HttpRequest.BodyPublishers.noBody()).build(),HttpResponse.BodyHandlers.ofString());
        assertEquals(200,head.statusCode());assertTrue(head.body().isEmpty());
        assertTrue(call("/sender.js",null,null,null).body().contains("crypto.getRandomValues"));
        assertEquals(200,call("/sender.css",null,null,null).statusCode());
        assertEquals(404,call("/../build.gradle",null,null,null).statusCode());
    }
    @Test public void sameOriginBrowserCanPairPlayAndControl() throws Exception {
        String payload=new JSONObject().put("name","Browser guest").put("clientId","browser-client-1234").toString();
        HttpResponse<String> paired=call("/v1/pair",payload,null,base);assertEquals(200,paired.statusCode());
        String token=new JSONObject(paired.body()).getString("token");
        String play=new JSONObject().put("url","https://youtube.com/watch?v=fixture").put("requestId","browser-play").toString();
        assertEquals(202,call("/v1/play",play,token,base).statusCode());
        assertEquals(202,call("/v1/control","{\"command\":\"pause\",\"requestId\":\"browser-pause\"}",token,base).statusCode());
        assertEquals(200,call("/v1/status",null,token,base).statusCode());
        for(String origin:Arrays.asList("null","https://evil.example",base+"/path",base+".evil.example","https://127.0.0.1:"+receiver.getListeningPort()))
            assertEquals(origin,403,call("/v1/play",play,token,origin).statusCode());
        assertEquals(2,accepted.get());
    }
    private int rawRequest(String host,String origin,String fetchSite,String path) throws Exception {
        try(Socket socket=new Socket("127.0.0.1",receiver.getListeningPort())) {
            socket.setSoTimeout(3000);
            String request="GET "+path+" HTTP/1.1\r\nHost: "+host+"\r\nConnection: close\r\n"
                +(origin==null?"":"Origin: "+origin+"\r\n")+(fetchSite==null?"":"Sec-Fetch-Site: "+fetchSite+"\r\n")+"\r\n";
            socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
            String status=new BufferedReader(new InputStreamReader(socket.getInputStream(),StandardCharsets.US_ASCII)).readLine();
            return Integer.parseInt(status.split(" ")[1]);
        }
    }
    @Test public void blocksDnsRebindingAndCrossSiteApiRequests() throws Exception {
        int port=receiver.getListeningPort();
        assertEquals(403,rawRequest("attacker.example:"+port,"http://attacker.example:"+port,null,"/v1/info"));
        assertEquals(403,rawRequest("127.0.0.1:1",null,null,"/v1/info"));
        assertEquals(403,rawRequest("127.0.0.1:"+port,null,"cross-site","/v1/info"));
        assertEquals(200,rawRequest("127.0.0.1:"+port,null,"cross-site","/")); // Scanning/clicking a QR may be an external navigation.
        assertEquals(200,rawRequest("tv.local:"+port,"http://tv.local:"+port,"same-origin","/v1/info"));
    }
    @Test public void sponsorUnionBoundsAndSeekBack() {
        SponsorSegments ranges=new SponsorSegments(Arrays.asList(new double[]{5,10},new double[]{9,12},new double[]{-2,4},new double[]{Double.NaN,20},new double[]{18,22}));
        assertEquals(2,ranges.size());assertEquals(12000,ranges.skipTo(5000,100000));assertEquals(12000,ranges.skipTo(9000,100000));
        assertEquals(12000,ranges.skipTo(12000,100000));assertEquals(20000,ranges.skipTo(18500,20000));assertEquals(12000,ranges.skipTo(6000,100000));
    }
    @Test public void boundedDestinationRestorationNeverReplaysCommands() {
        DestinationHistory h=new DestinationHistory("home");h.visit("page-a");h.visit("page-b");assertEquals("page-a",h.back());assertEquals("home",h.back());
        assertEquals("page-a",h.forward());assertEquals("page-b",h.forward());assertFalse(h.canForward());
        h.back();h.visit("page-c");assertFalse(h.canForward());assertEquals("page-a",h.back());
        h.clear("other-tv");assertFalse(h.canBack());assertFalse(h.canForward());
        for(int i=0;i<60;i++)h.visit("page-"+i);int count=0;while(h.canBack()){h.back();count++;}assertEquals(31,count);
    }
    @Test public void twitchAdsBecomeGapsWithoutChangingSequenceOrContent() {
        String playlist="#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:100\n#EXT-X-DATERANGE:ID=\"stitched-ad-1\",CLASS=\"twitch-stitched-ad\",START-DATE=\"2026-11-27T00:00:05Z\",DURATION=5\n#EXT-X-PROGRAM-DATE-TIME:2026-11-27T00:00:00Z\n#EXTINF:5,live\ncontent.ts\n#EXTINF:5,live\nad.ts\n#EXTINF:5,live\nnext.ts\n#EXTINF:5,Amazon ad\ntitle-ad.ts\n";
        String filtered=TwitchAdFilter.filter(playlist);
        assertTrue(filtered.contains("#EXT-X-MEDIA-SEQUENCE:100"));
        assertTrue(filtered.contains("#EXTINF:5,live\ncontent.ts"));
        assertTrue(filtered.contains("#EXT-X-GAP\nad.ts"));
        assertTrue(filtered.contains("#EXTINF:5,live\nnext.ts"));
        assertTrue(filtered.contains("#EXT-X-GAP\ntitle-ad.ts"));
        assertEquals(filtered,TwitchAdFilter.filter(filtered));
    }
    @Test public void mediaValidation() {
        assertTrue(MediaUrl.direct("https://example.com/v.M3U8?token=x"));assertEquals("application/dash+xml",MediaUrl.mime("https://example.com/v.mpd"));assertFalse(MediaUrl.direct("https://youtube.com/watch?v=abc"));
        for(String invalid:Arrays.asList("https://host/a\nheader:yes","--exec rm","blob:https://host/id","rtmp://host/x"))try{MediaUrl.require(invalid);fail(invalid);}catch(IllegalArgumentException expected){}
    }
}
