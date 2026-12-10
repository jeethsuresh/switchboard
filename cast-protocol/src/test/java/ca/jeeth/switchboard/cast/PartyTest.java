package ca.jeeth.switchboard.cast;

import org.junit.*;
import static org.junit.Assert.*;
import org.json.*;
import java.util.*;
import java.net.*;
import java.net.http.*;

public class PartyTest {
    private final Map<String,String> disk=new HashMap<>();
    private final ReceiverServer.Storage storage=new ReceiverServer.Storage(){public String get(String k){return disk.getOrDefault(k,"");}public void put(String k,String v){disk.put(k,v);}};
    @Test public void anonymousNamesPreserveTokensButCannotClaimAnotherIdentity(){
        Participants people=new Participants(storage);JSONObject alice=people.join(new JSONObject().put("clientId","alice-browser").put("name"," Alice "),null);
        String token=alice.getString("token");assertEquals("alice-browser",people.authenticate("Bearer "+token));assertEquals("Alice",people.name("alice-browser"));
        try{people.join(new JSONObject().put("clientId","alice-browser").put("name","Mallory"),null);fail();}catch(Participants.ExistingIdentity expected){}
        people.join(new JSONObject().put("clientId","alice-browser").put("name","Alice 2"),"alice-browser");
        assertEquals("Alice 2", people.name("alice-browser"));
        assertNull(new Participants(storage).authenticate("Bearer " + token));
        people.remove("alice-browser");
        assertNull(people.authenticate("Bearer " + token));
        assertEquals(0, people.snapshot(null).getJSONArray("participants").length());
        assertFalse(disk.containsKey("participants"));
        assertFalse(disk.containsKey("tokens"));
    }
    @Test public void legacySessionsAreClearedAndInactiveSessionsExpire() {
        disk.put("tokens", new JSONObject().put("old-browser-id", "old-secret").toString());
        disk.put("participants", "{\"old-browser-id\": {\"name\": \"Returning guest\"}}");
        java.util.concurrent.atomic.AtomicLong now = new java.util.concurrent.atomic.AtomicLong();
        Participants people = new Participants(storage, now::get);
        assertNull(people.authenticate("Bearer old-secret"));
        assertEquals("", disk.get("tokens"));
        assertEquals("", disk.get("participants"));
        String token = people.join(new JSONObject().put("clientId", "new-browser").put("name", "Guest"), null).getString("token");
        now.set(119999);
        assertEquals("new-browser", people.authenticate("Bearer " + token));
        now.addAndGet(120000);
        assertEquals(0, people.snapshot(null).getJSONArray("participants").length());
        assertNull(people.authenticate("Bearer " + token));
    }
    @Test public void participantCapacityAndNameBoundsKeepExistingSessionsUsable(){
        Participants people=new Participants(storage);for(int i=0;i<Participants.LIMIT;i++)people.join(new JSONObject().put("clientId","browser-"+i).put("name","Guest "+i),null);
        for(String name:Arrays.asList("","x".repeat(41)))try{people.join(new JSONObject().put("clientId","new-browser").put("name",name),null);fail();}catch(IllegalArgumentException expected){}
        try{people.join(new JSONObject().put("clientId","new-browser").put("name","Overflow"),null);fail();}catch(IllegalArgumentException expected){}
        people.join(new JSONObject().put("clientId","browser-0").put("name","Renamed"),"browser-0");assertEquals("Renamed",people.name("browser-0"));
    }
    @Test public void savedPlaylistsPreserveOrderAndSenderTagsWithoutSourceCookies(){
        PlaylistLibrary library=new PlaylistLibrary(storage);String id=library.create("Movie night",new JSONArray());
        for(String title:Arrays.asList("First","Second"))library.mutate(new JSONObject().put("command","add").put("playlistId",id).put("url","https://youtube.com/watch?v="+title).put("title",title).put("senderId","alice-browser").put("senderName","Alice"));
        JSONObject detail=library.detail(id);JSONArray items=detail.getJSONArray("items");String first=items.getJSONObject(0).getString("id"),second=items.getJSONObject(1).getString("id");
        library.mutate(new JSONObject().put("command","move").put("playlistId",id).put("id",second).put("beforeId",first).put("revision",detail.getLong("revision")));
        PlaylistLibrary restored=new PlaylistLibrary(storage);assertEquals("Second",restored.detail(id).getJSONArray("items").getJSONObject(0).getString("title"));assertEquals("Alice",restored.detail(id).getJSONArray("items").getJSONObject(0).getString("senderName"));
        try{restored.mutate(new JSONObject().put("command","remove").put("playlistId",id).put("id",first).put("revision",detail.getLong("revision")));fail();}catch(PlaylistLibrary.Conflict expected){}
        try{restored.mutate(new JSONObject().put("command","add").put("playlistId",id).put("url","https://example.com/private").put("headers",new JSONObject().put("Cookie","never-copy-secret")));fail();}catch(IllegalArgumentException expected){}
        assertFalse(disk.get("playlists").contains("never-copy-secret"));
        SharedQueue queue=new SharedQueue(storage);queue.copyFrom(restored.detail(id).getJSONArray("items"),false);assertEquals("Alice",queue.take(null).getString("senderName"));assertEquals(1,queue.snapshot().getJSONArray("items").length());
        detail=restored.detail(id);restored.mutate(new JSONObject().put("command","rename").put("playlistId",id).put("name","Saturday").put("revision",detail.getLong("revision")));assertEquals("Saturday",restored.detail(id).getString("name"));
    }
    @Test public void libraryBoundsAndInvalidCopiesAreAtomic(){
        PlaylistLibrary library=new PlaylistLibrary(storage);String id=library.create("One",new JSONArray());
        for(int i=0;i<SharedQueue.LIMIT;i++)library.mutate(new JSONObject().put("command","add").put("playlistId",id).put("url","https://example.com/"+i));
        try{library.mutate(new JSONObject().put("command","add").put("playlistId",id).put("url","https://example.com/overflow"));fail();}catch(IllegalArgumentException expected){}
        try{library.create("one",new JSONArray());fail();}catch(IllegalArgumentException expected){}
        SharedQueue queue=new SharedQueue(storage);queue.copyFrom(library.detail(id).getJSONArray("items"),false);String before=queue.snapshot().toString();
        try{queue.copyFrom(new JSONArray().put(new JSONObject().put("url","file:///private")),false);fail();}catch(IllegalArgumentException expected){}assertEquals(before,queue.snapshot().toString());
    }
    @Test public void actualSessionApiTagsTheAuthenticatedSenderAndSharesSavedLists()throws Exception{
        List<JSONObject> commands=Collections.synchronizedList(new ArrayList<>());ReceiverServer server=new ReceiverServer(0,storage,new ReceiverServer.Commands(){public void accept(JSONObject r){commands.add(r);}public JSONObject status(){return new JSONObject().put("state","waiting");}});
        server.start(1000,true);try{String base="http://127.0.0.1:"+server.getListeningPort();HttpClient client=HttpClient.newHttpClient();
            java.util.function.BiFunction<String,JSONObject,HttpResponse<String>> post=(path,body)->{try{String token=body.optString("_token");body.remove("_token");HttpRequest.Builder req=HttpRequest.newBuilder(URI.create(base+path)).header("Origin",base).header("Content-Type","application/json");if(!token.isEmpty())req.header("Authorization","Bearer "+token);return client.send(req.POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(),HttpResponse.BodyHandlers.ofString());}catch(Exception e){throw new RuntimeException(e);}};
            HttpResponse<String> joined=post.apply("/v1/join",new JSONObject().put("clientId","alice-browser").put("name","Alice"));assertEquals(200,joined.statusCode());String token=new JSONObject(joined.body()).getString("token");
            assertEquals(200,post.apply("/v1/queue",new JSONObject().put("_token",token).put("requestId","add").put("command","add").put("url","https://example.com/movie").put("senderId","forged").put("senderName","Mallory")).statusCode());
            JSONObject queued=server.queue().getJSONArray("items").getJSONObject(0);assertEquals("Alice",queued.getString("senderName"));assertEquals("alice-browser",queued.getString("senderId"));
            JSONObject saved=new JSONObject(post.apply("/v1/playlists",new JSONObject().put("_token",token).put("requestId","save").put("command","save-queue").put("name","Shared")).body());String id=saved.getJSONObject("playlist").getString("id");
            HttpResponse<String> session=client.send(HttpRequest.newBuilder(URI.create(base+"/v1/session")).header("Authorization","Bearer "+token).build(),HttpResponse.BodyHandlers.ofString());JSONObject all=new JSONObject(session.body());assertEquals("Alice",all.getJSONObject("people").getJSONObject("self").getString("name"));assertEquals(1,all.getJSONObject("library").getJSONArray("playlists").length());
            JSONObject play=new JSONObject().put("_token",token).put("requestId","playlist-play").put("command","play").put("playlistId",id).put("revision",saved.getLong("revision"));assertEquals(200,post.apply("/v1/playlists",play).statusCode());assertEquals("next",commands.get(commands.size()-1).getString("command"));
            assertEquals("Alice",server.takeNext().getString("senderName"));
        }finally{server.stop();}
    }
}
