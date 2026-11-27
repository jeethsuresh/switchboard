package ca.jeeth.switchboard.cast;

import org.junit.*;
import static org.junit.Assert.*;
import org.json.*;
import java.net.*;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

public class ProtocolTest {
    private ReceiverServer receiver;
    private final Map<String,String> disk=new HashMap<>();
    private final AtomicInteger accepted=new AtomicInteger();
    private String base;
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
    private String pair() throws Exception {HttpResponse<String> r=call("/v1/pair",new JSONObject().put("pin",receiver.pin()).put("clientId","test-client-1234").toString(),null,null);assertEquals(r.body(),200,r.statusCode());return new JSONObject(r.body()).getString("token");}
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
    @Test public void stableIdentityAndTokensSurviveRestart() throws Exception {
        String token=pair(),id=receiver.id;stop();start();assertEquals(id,receiver.id);assertEquals(200,call("/v1/status",null,token,null).statusCode());
    }
    @Test public void rejectsUnsafeUrlsHeadersCommandsAndOversizedBodies() throws Exception {
        String token=pair();
        for(String url:Arrays.asList("file:///etc/passwd","intent://host","javascript:alert(1)","https://user:pass@host/a"))
            assertEquals(400,call("/v1/play",new JSONObject().put("url",url).put("requestId","bad").toString(),token,null).statusCode());
        String unsafe=new JSONObject().put("url","https://example.com/v.mp4").put("requestId","header").put("headers",new JSONObject().put("Host","localhost")).toString();
        assertEquals(400,call("/v1/play",unsafe,token,null).statusCode());
        assertEquals(400,call("/v1/control","{\"command\":\"delete\",\"requestId\":\"bad\"}",token,null).statusCode());
        assertEquals(400,call("/v1/play","x".repeat(17000),token,null).statusCode());assertEquals(0,accepted.get());
    }
    @Test public void limitsPinGuessing() throws Exception {
        for(int i=0;i<5;i++)assertEquals(403,call("/v1/pair","{\"pin\":\"wrong\",\"clientId\":\"test-client\"}",null,null).statusCode());
        assertEquals(429,call("/v1/pair",new JSONObject().put("pin",receiver.pin()).put("clientId","test-client").toString(),null,null).statusCode());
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
