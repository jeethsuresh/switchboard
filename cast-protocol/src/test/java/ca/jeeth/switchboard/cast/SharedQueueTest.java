package ca.jeeth.switchboard.cast;

import org.junit.*;
import static org.junit.Assert.*;
import org.json.*;
import java.util.*;
import java.net.*;
import java.net.http.*;

public class SharedQueueTest {
    private final Map<String,String> disk=new HashMap<>();
    private final ReceiverServer.Storage storage=new ReceiverServer.Storage(){public String get(String k){return disk.getOrDefault(k,"");}public void put(String k,String v){disk.put(k,v);}};
    private JSONObject add(String name){return new JSONObject().put("command","add").put("url","https://example.com/"+name).put("title",name);}
    @Test public void persistentQueueKeepsOrderOptionsAndNeverSecrets(){
        SharedQueue q=new SharedQueue(storage);q.mutate(add("first").put("sponsorBlock",false));q.mutate(add("second"));
        JSONObject snap=q.snapshot();String first=snap.getJSONArray("items").getJSONObject(0).getString("id"),second=snap.getJSONArray("items").getJSONObject(1).getString("id");
        q.mutate(new JSONObject().put("command","move").put("id",second).put("beforeId",first).put("revision",snap.getLong("revision")));
        SharedQueue restored=new SharedQueue(storage);assertEquals(second,restored.snapshot().getJSONArray("items").getJSONObject(0).getString("id"));
        assertEquals("https://example.com/second",restored.take(null).getString("url"));assertFalse(restored.take(null).getBoolean("sponsorBlock"));assertNull(restored.take(null));
        assertEquals(0,new SharedQueue(storage).snapshot().getJSONArray("items").length());
        try{restored.mutate(add("secret").put("headers",new JSONObject().put("Cookie","private")));fail();}catch(IllegalArgumentException expected){}
        assertFalse(disk.get("queue").contains("private"));
    }
    @Test public void detectedMediaSavesItsOriginalPage(){
        SharedQueue q=new SharedQueue(storage);q.mutate(add("temporary.m3u8").put("pageUrl","https://example.com/watch/123"));
        assertEquals("https://example.com/watch/123",new SharedQueue(storage).take(null).getString("url"));
        assertFalse(disk.get("queue").contains("temporary.m3u8"));
    }
    @Test public void staleReorderAndSelectionCannotOverwriteAnotherSender(){
        SharedQueue q=new SharedQueue(storage);q.mutate(add("a"));JSONObject old=q.snapshot();q.mutate(add("b"));String a=old.getJSONArray("items").getJSONObject(0).getString("id");
        for(String action:Arrays.asList("move","remove","clear"))try{q.mutate(new JSONObject().put("command",action).put("id",a).put("revision",old.getLong("revision")));fail();}catch(SharedQueue.Conflict expected){}
        try{q.takeSelected(a,old.getLong("revision"));fail();}catch(SharedQueue.Conflict expected){}
        assertEquals(2,q.snapshot().getJSONArray("items").length());
        try{q.mutate(new JSONObject().put("command","move").put("id",a).put("beforeId","missing").put("revision",q.snapshot().getLong("revision")));fail();}catch(IllegalArgumentException expected){}
        assertEquals(a,q.snapshot().getJSONArray("items").getJSONObject(0).getString("id"));
    }
    @Test public void boundedQueueRejectsInvalidEntriesAndDoesNotExposeMutableItems(){
        SharedQueue q=new SharedQueue(storage);for(int i=0;i<SharedQueue.LIMIT;i++)q.mutate(add("v"+i));
        try{q.mutate(add("overflow"));fail();}catch(IllegalArgumentException expected){}
        JSONObject snap=q.snapshot();snap.getJSONArray("items").getJSONObject(0).put("url","file:///private");
        assertEquals("https://example.com/v0",q.take(null).getString("url"));
        try{q.mutate(add("bad").put("url","blob:https://example.com/id"));fail();}catch(IllegalArgumentException expected){}
        try{q.mutate(add("bad").put("title","x".repeat(201)));fail();}catch(IllegalArgumentException expected){}
    }
    @Test public void twoPairedHttpSendersShareQueueWithIdempotencyAndConflicts()throws Exception{
        List<String> commands=Collections.synchronizedList(new ArrayList<>());
        ReceiverServer server=new ReceiverServer(0,storage,new ReceiverServer.Commands(){public void accept(JSONObject request){commands.add(request.getString("command"));}public JSONObject status(){return new JSONObject().put("state","waiting");}});
        server.start(1000,true);try{
            String base="http://127.0.0.1:"+server.getListeningPort();HttpClient http=HttpClient.newHttpClient();
            java.util.function.BiFunction<String,JSONObject,HttpRequest> post=(token,body)->HttpRequest.newBuilder(URI.create(base+"/v1/queue")).header("Authorization","Bearer "+token).header("Origin",base).header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
            List<String> tokens=new ArrayList<>();for(String sender:Arrays.asList("sender-one","sender-two")){
                HttpRequest req=HttpRequest.newBuilder(URI.create(base+"/v1/pair")).header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(new JSONObject().put("name",sender).put("clientId",sender).toString())).build();
                tokens.add(new JSONObject(http.send(req,HttpResponse.BodyHandlers.ofString()).body()).getString("token"));
            }
            HttpRequest first=post.apply(tokens.get(0),add("a").put("requestId","first"));
            assertEquals(200,http.send(first,HttpResponse.BodyHandlers.ofString()).statusCode());assertEquals(200,http.send(first,HttpResponse.BodyHandlers.ofString()).statusCode());
            HttpResponse<String> response=http.send(post.apply(tokens.get(1),add("b").put("requestId","second")),HttpResponse.BodyHandlers.ofString());
            JSONObject both=new JSONObject(response.body());assertEquals(2,both.getJSONArray("items").length());assertEquals(2,commands.size());
            HttpRequest get=HttpRequest.newBuilder(URI.create(base+"/v1/queue")).header("Authorization","Bearer "+tokens.get(0)).build();
            assertEquals(response.body(),http.send(get,HttpResponse.BodyHandlers.ofString()).body());
            assertEquals(401,http.send(HttpRequest.newBuilder(URI.create(base+"/v1/queue")).build(),HttpResponse.BodyHandlers.ofString()).statusCode());
            String b=both.getJSONArray("items").getJSONObject(1).getString("id");
            JSONObject move=new JSONObject().put("command","move").put("id",b).put("beforeId",both.getJSONArray("items").getJSONObject(0).getString("id")).put("revision",both.getLong("revision")).put("requestId","move");
            assertEquals(200,http.send(post.apply(tokens.get(1),move),HttpResponse.BodyHandlers.ofString()).statusCode());
            move.put("command","remove").put("requestId","stale");assertEquals(409,http.send(post.apply(tokens.get(0),move),HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(2,commands.size());assertEquals(b,server.takeNext().getString("id"));
            assertEquals(1,new SharedQueue(storage).snapshot().getJSONArray("items").length());
        }finally{server.stop();}
    }
}
