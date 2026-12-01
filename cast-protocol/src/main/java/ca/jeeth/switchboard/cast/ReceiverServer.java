package ca.jeeth.switchboard.cast;

import fi.iki.elonen.NanoHTTPD;
import org.json.*;
import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;

/** LAN-only receiver and same-origin web sender. Playback requires a joined participant token. */
public final class ReceiverServer extends NanoHTTPD {
    public static final int PORT = 8787;
    public interface Storage { String get(String key); void put(String key, String value); }
    public interface Commands { void accept(JSONObject request); JSONObject status(); }
    private final Storage storage;
    private final Commands commands;
    private final Participants participants;
    private final PlaylistLibrary playlists;
    private final Set<String> requests = new LinkedHashSet<>();
    public final String id;
    private final SharedQueue queue;
    public ReceiverServer(Storage storage, Commands commands) {
        this(PORT,storage,commands);
    }
    public ReceiverServer(int port,Storage storage,Commands commands) {
        super(port); this.storage=storage; this.commands=commands;
        String saved=storage.get("id");
        id=saved.isEmpty()?UUID.randomUUID().toString():saved;
        storage.put("id", id);
        participants=new Participants(storage);playlists=new PlaylistLibrary(storage);queue=new SharedQueue(storage);
        // Bound simultaneous sockets and reject excess work rather than spawning unlimited threads.
        setAsyncRunner(new AsyncRunner() {
            final Set<ClientHandler> clients=ConcurrentHashMap.newKeySet();
            final ExecutorService pool=Executors.newFixedThreadPool(4, r->{Thread t=new Thread(r,"cast-http");t.setDaemon(true);return t;});
            public void exec(ClientHandler client) { if(clients.size()>=16){client.close();return;} clients.add(client);pool.execute(client); }
            public void closed(ClientHandler client) { clients.remove(client); }
            public void closeAll() { for(ClientHandler c:clients)c.close(); clients.clear();pool.shutdownNow(); }
        });
    }
    public void revoke(){participants.clear();}
    public JSONObject participants(){return participants.snapshot(null);}
    public void removeParticipant(String id){participants.remove(id);}
    public long queueRevision(){return queue.revision();}
    public long playlistRevision(){return playlists.revision();}
    public long participantRevision(){return participants.revision();}
    public JSONObject queue(){return queue.snapshot();}
    public JSONObject takeNext(){return queue.take(null);}
    public JSONObject playlists(){return playlists.summary();}
    public JSONObject playlist(String id){return playlists.detail(id);}
    private void tag(JSONObject body,String id){body.put("senderId",id).put("senderName",id.equals("tv")?"TV":participants.name(id));}
    private JSONObject applyQueue(JSONObject body){
        if(body.optString("command").equals("play")){
            if(!body.has("revision"))throw new SharedQueue.Conflict();
            commands.accept(queue.takeSelected(body.getString("id"),body.getLong("revision")));
        }else{queue.mutate(body);if(body.optString("command").equals("add"))commands.accept(new JSONObject().put("command","queue-added"));}
        return queue.snapshot();
    }
    private JSONObject applyPlaylist(JSONObject body){
        String action=body.getString("command"),selected="";
        if(action.equals("save-queue"))selected=playlists.create(body.getString("name"),queue.snapshot().getJSONArray("items"));
        else if(action.equals("play-item")){
            selected=body.getString("playlistId");JSONArray videos=playlists.copy(selected,body.getLong("revision"));JSONObject chosen=null;
            for(int i=0;i<videos.length();i++)if(videos.getJSONObject(i).getString("id").equals(body.getString("id")))chosen=videos.getJSONObject(i);
            if(chosen==null)throw new IllegalArgumentException("Video no longer exists");commands.accept(chosen.put("command","play"));
        }
        else if(action.equals("play")||action.equals("append")){
            selected=body.getString("playlistId");JSONArray videos=playlists.copy(selected,body.getLong("revision"));
            if(videos.length()==0)throw new IllegalArgumentException("This playlist is empty");
            queue.copyFrom(videos,action.equals("append"));commands.accept(new JSONObject().put("command",action.equals("play")?"next":"queue-added"));
        }else selected=playlists.mutate(body);
        JSONObject result=playlists.summary();if(!selected.isEmpty())result.put("playlist",playlists.detail(selected));return result;
    }
    public JSONObject ownerQueue(JSONObject body){synchronized(requests){if(body.optString("command").equals("add"))tag(body,"tv");return applyQueue(body);}}
    public JSONObject ownerPlaylist(JSONObject body){synchronized(requests){if(body.optString("command").equals("add")&&!body.has("senderId"))tag(body,"tv");return applyPlaylist(body);}}
    private Response json(Response.Status status,JSONObject body) {
        Response r=newFixedLengthResponse(status,"application/json",body.toString());
        return secure(r);
    }
    private Response secure(Response r) {
        r.closeConnection(true);
        r.addHeader("Cache-Control","no-store");r.addHeader("X-Content-Type-Options","nosniff");
        r.addHeader("Referrer-Policy","no-referrer");r.addHeader("X-Frame-Options","DENY");
        r.addHeader("Cross-Origin-Resource-Policy","same-origin");
        r.addHeader("Content-Security-Policy","default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'");
        return r;
    }
    private Response asset(String file,String type) throws IOException {
        try(InputStream in=ReceiverServer.class.getResourceAsStream("/web/"+file)) {
            if(in==null)return error(Response.Status.NOT_FOUND,"Sender page unavailable");
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();byte[] buffer=new byte[4096];int n;
            while((n=in.read(buffer))!=-1)bytes.write(buffer,0,n);
            byte[] data=bytes.toByteArray();
            return secure(newFixedLengthResponse(Response.Status.OK,type,new ByteArrayInputStream(data),data.length));
        }
    }
    /** Reject public DNS names to prevent a rebinding site becoming an accepted origin. */
    private URI receiverOrigin(IHTTPSession session) {
        try {
            String host=session.getHeaders().getOrDefault("host","");
            URI origin=new URI("http://"+host);
            if(origin.getRawUserInfo()!=null||origin.getRawQuery()!=null||origin.getRawFragment()!=null||!origin.getRawPath().isEmpty())return null;
            int port=origin.getPort()<0?80:origin.getPort();if(port!=getListeningPort())return null;
            String name=origin.getHost();if(name==null)return null;
            if(name.equalsIgnoreCase("localhost")||name.toLowerCase(Locale.ROOT).matches("[a-z0-9.-]+\\.local"))return origin;
            if(name.startsWith("[")&&name.endsWith("]")&&name.substring(1,name.length()-1).matches("[a-fA-F0-9:.]+"))return origin;
            String[] parts=name.split("\\.",-1);if(parts.length!=4)return null;
            for(String part:parts)if(!part.matches("0|[1-9][0-9]{0,2}")||Integer.parseInt(part)>255)return null;
            return origin;
        }catch(Exception invalid){return null;}
    }
    private boolean browserAllowed(IHTTPSession session,URI receiver) {
        String supplied=session.getHeaders().get("origin");
        if(supplied==null)return true; // Native senders and ordinary same-origin GETs.
        try {
            URI origin=new URI(supplied);
            return "http".equals(origin.getScheme())&&origin.getHost()!=null&&origin.getHost().equalsIgnoreCase(receiver.getHost())
                &&(origin.getPort()<0?80:origin.getPort())==(receiver.getPort()<0?80:receiver.getPort())
                &&origin.getRawUserInfo()==null&&origin.getRawQuery()==null&&origin.getRawFragment()==null&&origin.getRawPath().isEmpty();
        }catch(Exception invalid){return false;}
    }
    private Response error(Response.Status status,String message) {
        try{return json(status,new JSONObject().put("error",message));}catch(JSONException impossible){throw new IllegalStateException(impossible);}
    }
    @Override public Response serve(IHTTPSession session) {
        try {
            URI receiver=receiverOrigin(session);
            if(receiver==null||!browserAllowed(session,receiver))return error(Response.Status.FORBIDDEN,"Open the sender address shown on the TV");
            String path=session.getUri();
            if(session.getMethod()==Method.GET||session.getMethod()==Method.HEAD) {
                if(path.equals("/")||path.equals("/index.html"))return asset("index.html","text/html; charset=utf-8");
                if(path.equals("/sender.css"))return asset("sender.css","text/css; charset=utf-8");
                if(path.equals("/sender.js"))return asset("sender.js","text/javascript; charset=utf-8");
            }
            if("cross-site".equals(session.getHeaders().get("sec-fetch-site")))return error(Response.Status.FORBIDDEN,"Open the sender address shown on the TV");
            if(session.getMethod()==Method.GET && path.equals("/v1/info"))
                return json(Response.Status.OK,new JSONObject().put("protocol",1).put("id",id).put("name","Switchboard TV"));
            String participant=participants.authenticate(session.getHeaders().get("authorization"));
            boolean authenticated=participant!=null;
            if(session.getMethod()==Method.GET && path.equals("/v1/session"))
                return authenticated?json(Response.Status.OK,new JSONObject().put("status",commands.status()).put("queue",queue.snapshot()).put("library",playlists.summary()).put("people",participants.snapshot(participant))):error(Response.Status.UNAUTHORIZED,"Join this TV first");
            if(session.getMethod()==Method.GET && path.equals("/v1/participants"))
                return authenticated?json(Response.Status.OK,participants.snapshot(participant)):error(Response.Status.UNAUTHORIZED,"Join this TV first");
            if(session.getMethod()==Method.GET && (path.equals("/v1/playlists")||path.startsWith("/v1/playlists/")))
                return authenticated?json(Response.Status.OK,path.equals("/v1/playlists")?playlists.summary():playlists.detail(path.substring("/v1/playlists/".length()))):error(Response.Status.UNAUTHORIZED,"Join this TV first");
            if(session.getMethod()==Method.GET && path.equals("/v1/status"))
                return authenticated?json(Response.Status.OK,commands.status()):error(Response.Status.UNAUTHORIZED,"Join this TV first");
            if(session.getMethod()==Method.GET && path.equals("/v1/queue"))
                return authenticated?json(Response.Status.OK,queue.snapshot()):error(Response.Status.UNAUTHORIZED,"Join this TV first");
            if(session.getMethod()!=Method.POST || !(path.equals("/v1/join")||path.equals("/v1/participants")||path.equals("/v1/playlists")||path.equals("/v1/pair")||path.equals("/v1/play")||path.equals("/v1/control")||path.equals("/v1/queue")))
                return error(Response.Status.NOT_FOUND,"Unknown endpoint");
            if(!path.equals("/v1/pair")&&!path.equals("/v1/join")&&!authenticated)return error(Response.Status.UNAUTHORIZED,"Join this TV first");
            int length=Integer.parseInt(session.getHeaders().getOrDefault("content-length","0"));
            if(length<2||length>16384||session.getHeaders().containsKey("transfer-encoding"))return error(Response.Status.BAD_REQUEST,"Invalid request size");
            if(!session.getHeaders().getOrDefault("content-type","").startsWith("application/json"))return error(Response.Status.UNSUPPORTED_MEDIA_TYPE,"JSON required");
            Map<String,String> files=new HashMap<>();session.parseBody(files);
            JSONObject body=new JSONObject(files.getOrDefault("postData","{}"));
            if(path.equals("/v1/pair")||path.equals("/v1/join"))return json(Response.Status.OK,participants.join(body,participant).put("id",id).put("protocol",1));
            if(path.equals("/v1/participants")){
                if(!body.optString("command").equals("leave"))throw new IllegalArgumentException("Unknown participant action");participants.remove(participant);return json(Response.Status.OK,new JSONObject().put("left",true));
            }
            String requestId=body.getString("requestId");if(requestId.length()>80||requestId.isEmpty())throw new IllegalArgumentException();
            if(path.equals("/v1/queue")||path.equals("/v1/playlists")){
                synchronized(requests){JSONObject result;
                    if(!requests.contains(requestId)){
                        if(body.optString("command").equals("add"))tag(body,participant);
                        result=path.equals("/v1/queue")?applyQueue(body):applyPlaylist(body);
                        requests.add(requestId);if(requests.size()>64)requests.remove(requests.iterator().next());
                    }else result=path.equals("/v1/queue")?queue.snapshot():playlists.summary();
                    return json(Response.Status.OK,result);
                }
            }
            if(path.equals("/v1/play")) {
                body.put("url",MediaUrl.require(body.getString("url")));
                if(body.has("pageUrl"))body.put("pageUrl",MediaUrl.require(body.getString("pageUrl")));
                JSONObject headers=body.optJSONObject("headers");
                if(headers!=null) { if(headers.length()>4)throw new IllegalArgumentException();
                    Iterator<String> keys=headers.keys();while(keys.hasNext()) { String k=keys.next();String v=headers.getString(k);
                        if(!k.matches("(?i)User-Agent|Referer|Origin|Cookie")||v.length()>8192||v.contains("\r")||v.contains("\n"))throw new IllegalArgumentException();
                    }
                }
                tag(body,participant);body.put("command","play");
            } else if(!Arrays.asList("pause","resume","stop","seek","seek-relative","next").contains(body.optString("command")))throw new IllegalArgumentException();
            if(body.optString("command").equals("seek")&&(body.getDouble("seconds")<0||!Double.isFinite(body.getDouble("seconds"))))throw new IllegalArgumentException();
            if(body.optString("command").equals("seek-relative")&&(!Double.isFinite(body.getDouble("seconds"))||Math.abs(body.getDouble("seconds"))>600))throw new IllegalArgumentException();
            synchronized(requests) { if(!requests.contains(requestId)) { commands.accept(body);requests.add(requestId);if(requests.size()>64)requests.remove(requests.iterator().next()); } }
            return json(Response.Status.ACCEPTED,new JSONObject().put("accepted",true).put("requestId",requestId));
        } catch(Participants.ExistingIdentity changed) { return error(Response.Status.CONFLICT,changed.getMessage()); }
        catch(PlaylistLibrary.Conflict changed) { return error(Response.Status.CONFLICT,changed.getMessage()); }
        catch(SharedQueue.Conflict changed) { return error(Response.Status.CONFLICT,changed.getMessage()); }
        catch(IllegalArgumentException invalid) { return error(Response.Status.BAD_REQUEST,invalid.getMessage()==null?"Invalid request":invalid.getMessage()); }
        catch(Exception e) { return error(Response.Status.BAD_REQUEST,"Invalid request"); }
    }
}
