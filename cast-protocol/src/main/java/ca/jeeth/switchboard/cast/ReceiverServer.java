package ca.jeeth.switchboard.cast;

import fi.iki.elonen.NanoHTTPD;
import org.json.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;

/** LAN-only, versioned receiver protocol. No browser CORS or unauthenticated playback. */
public final class ReceiverServer extends NanoHTTPD {
    public static final int PORT = 8787;
    public interface Storage { String get(String key); void put(String key, String value); }
    public interface Commands { void accept(JSONObject request); JSONObject status(); }
    private final Storage storage;
    private final Commands commands;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, String> tokens = new LinkedHashMap<>();
    private final Set<String> requests = new LinkedHashSet<>();
    private String pin;
    private long pinExpires, attemptWindow;
    private int attempts;
    public final String id;
    public ReceiverServer(Storage storage, Commands commands) {
        this(PORT,storage,commands);
    }
    public ReceiverServer(int port,Storage storage,Commands commands) {
        super(port); this.storage=storage; this.commands=commands;
        String saved=storage.get("id");
        id=saved.isEmpty()?UUID.randomUUID().toString():saved;
        storage.put("id", id);
        try { JSONObject stored=new JSONObject(storage.get("tokens"));
            Iterator<String> keys=stored.keys(); while(keys.hasNext()) { String k=keys.next(); tokens.put(k,stored.getString(k)); }
        } catch (JSONException ignored) { }
        rotatePin();
        // Bound simultaneous sockets and reject excess work rather than spawning unlimited threads.
        setAsyncRunner(new AsyncRunner() {
            final Set<ClientHandler> clients=ConcurrentHashMap.newKeySet();
            final ExecutorService pool=Executors.newFixedThreadPool(4, r->{Thread t=new Thread(r,"cast-http");t.setDaemon(true);return t;});
            public void exec(ClientHandler client) { if(clients.size()>=4){client.close();return;} clients.add(client);pool.execute(client); }
            public void closed(ClientHandler client) { clients.remove(client); }
            public void closeAll() { for(ClientHandler c:clients)c.close(); clients.clear();pool.shutdownNow(); }
        });
    }
    public synchronized String pin() { if (System.currentTimeMillis()>pinExpires) rotatePin(); return pin; }
    private void rotatePin() { pin=String.format(Locale.ROOT,"%06d",random.nextInt(1000000));pinExpires=System.currentTimeMillis()+600000; }
    public synchronized void revoke() { tokens.clear();storage.put("tokens","{}");rotatePin(); }
    private boolean equal(String a,String b) { return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8),b.getBytes(StandardCharsets.UTF_8)); }
    private synchronized boolean authenticated(IHTTPSession session) {
        String auth=session.getHeaders().getOrDefault("authorization", "");
        if(!auth.startsWith("Bearer "))return false;
        for(String token:tokens.values())if(equal(token,auth.substring(7)))return true;
        return false;
    }
    private Response json(Response.Status status,JSONObject body) {
        Response r=newFixedLengthResponse(status,"application/json",body.toString());
        r.closeConnection(true);
        r.addHeader("Cache-Control","no-store");r.addHeader("X-Content-Type-Options","nosniff");return r;
    }
    private Response error(Response.Status status,String message) {
        try{return json(status,new JSONObject().put("error",message));}catch(JSONException impossible){throw new IllegalStateException(impossible);}
    }
    @Override public Response serve(IHTTPSession session) {
        try {
            if(session.getHeaders().containsKey("origin"))return error(Response.Status.FORBIDDEN,"Use a Switchboard sender app");
            String path=session.getUri();
            if(session.getMethod()==Method.GET && path.equals("/v1/info"))
                return json(Response.Status.OK,new JSONObject().put("protocol",1).put("id",id).put("name","Switchboard TV"));
            if(session.getMethod()==Method.GET && path.equals("/v1/status"))
                return authenticated(session)?json(Response.Status.OK,commands.status()):error(Response.Status.UNAUTHORIZED,"Pair this device first");
            if(session.getMethod()!=Method.POST || !(path.equals("/v1/pair")||path.equals("/v1/play")||path.equals("/v1/control")))
                return error(Response.Status.NOT_FOUND,"Unknown endpoint");
            if(!path.equals("/v1/pair")&&!authenticated(session))return error(Response.Status.UNAUTHORIZED,"Pair this device first");
            int length=Integer.parseInt(session.getHeaders().getOrDefault("content-length","0"));
            if(length<2||length>16384||session.getHeaders().containsKey("transfer-encoding"))return error(Response.Status.BAD_REQUEST,"Invalid request size");
            if(!session.getHeaders().getOrDefault("content-type","").startsWith("application/json"))return error(Response.Status.UNSUPPORTED_MEDIA_TYPE,"JSON required");
            Map<String,String> files=new HashMap<>();session.parseBody(files);
            JSONObject body=new JSONObject(files.getOrDefault("postData","{}"));
            if(path.equals("/v1/pair"))return pair(body);
            if(path.equals("/v1/play")) {
                body.put("url",MediaUrl.require(body.getString("url")));
                JSONObject headers=body.optJSONObject("headers");
                if(headers!=null) { if(headers.length()>4)throw new IllegalArgumentException();
                    Iterator<String> keys=headers.keys();while(keys.hasNext()) { String k=keys.next();String v=headers.getString(k);
                        if(!k.matches("(?i)User-Agent|Referer|Origin|Cookie")||v.length()>8192||v.contains("\r")||v.contains("\n"))throw new IllegalArgumentException();
                    }
                }
                body.put("command","play");
            } else if(!Arrays.asList("pause","resume","stop","seek").contains(body.optString("command")))throw new IllegalArgumentException();
            if(body.optString("command").equals("seek")&&(body.getDouble("seconds")<0||!Double.isFinite(body.getDouble("seconds"))))throw new IllegalArgumentException();
            String requestId=body.getString("requestId");if(requestId.length()>80||requestId.isEmpty())throw new IllegalArgumentException();
            synchronized(requests) { if(!requests.contains(requestId)) { commands.accept(body);requests.add(requestId);if(requests.size()>64)requests.remove(requests.iterator().next()); } }
            return json(Response.Status.ACCEPTED,new JSONObject().put("accepted",true).put("requestId",requestId));
        } catch(Exception e) { return error(Response.Status.BAD_REQUEST,"Invalid request"); }
    }
    private synchronized Response pair(JSONObject body) throws JSONException {
        long now=System.currentTimeMillis();if(now-attemptWindow>60000){attemptWindow=now;attempts=0;}
        if(++attempts>5)return error(Response.Status.TOO_MANY_REQUESTS,"Wait one minute before pairing again");
        if(now>pinExpires||!equal(pin,body.optString("pin")))return error(Response.Status.FORBIDDEN,"Incorrect or expired TV PIN");
        String client=body.getString("clientId");if(!client.matches("[a-zA-Z0-9-]{8,80}"))throw new IllegalArgumentException();
        if(tokens.size()>=16&&!tokens.containsKey(client))return error(Response.Status.FORBIDDEN,"Forget paired devices on the TV first");
        String token=tokens.get(client);
        if(token==null) { byte[] bytes=new byte[32];random.nextBytes(bytes);token=Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);tokens.put(client,token); }
        storage.put("tokens",new JSONObject(tokens).toString());
        return json(Response.Status.OK,new JSONObject().put("id",id).put("token",token).put("protocol",1));
    }
}
