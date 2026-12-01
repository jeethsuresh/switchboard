package ca.jeeth.switchboard.cast;

import org.json.*;
import java.util.*;

/** TV-owned pending videos. Persist original URLs only; never cookies, tokens, or resolved CDN links. */
public final class SharedQueue {
    public static final int LIMIT=100;
    private final ReceiverServer.Storage storage;
    private final List<JSONObject> items=new ArrayList<>();
    private long revision;
    public synchronized long revision(){return revision;}
    public static final class Conflict extends IllegalArgumentException {public Conflict(){super("The queue changed. Refresh and try again.");}}
    public SharedQueue(ReceiverServer.Storage storage){this.storage=storage;
        try{JSONObject saved=new JSONObject(storage.get("queue"));revision=Math.max(0,saved.optLong("revision"));JSONArray list=saved.getJSONArray("items");
            Set<String> ids=new HashSet<>();
            for(int i=0;i<list.length()&&items.size()<LIMIT;i++)try{JSONObject item=list.getJSONObject(i);String id=item.getString("id");
                if(!id.matches("[a-zA-Z0-9-]{8,80}")||!ids.add(id))continue;
                items.add(entry(id,item));
            }catch(Exception invalid){/* Ignore malformed saved entries. */}
        }catch(Exception empty){/* A new TV starts with an empty queue. */}
    }
    static JSONObject entry(String id,JSONObject request){
        String title=request.optString("title","").trim();if(title.length()>200)throw new IllegalArgumentException("Title too long");
        String sender=request.optString("senderName","Guest");if(sender.length()>40)sender=sender.substring(0,40);
        return new JSONObject().put("id",id).put("url",MediaUrl.require(request.optString("pageUrl",request.getString("url")))).put("title",title).put("sponsorBlock",request.optBoolean("sponsorBlock",true)).put("senderId",request.optString("senderId","")).put("senderName",sender);
    }
    public synchronized JSONObject snapshot(){JSONArray list=new JSONArray();for(JSONObject item:items)list.put(new JSONObject(item.toString()));return new JSONObject().put("revision",revision).put("items",list).put("limit",LIMIT);}
    private void save(){revision++;storage.put("queue",snapshot().toString());}
    private int index(String id){for(int i=0;i<items.size();i++)if(items.get(i).getString("id").equals(id))return i;throw new IllegalArgumentException("Video is no longer queued");}
    public synchronized void mutate(JSONObject request){
        String command=request.getString("command");
        if(!command.equals("add")&&(!request.has("revision")||request.getLong("revision")!=revision))throw new Conflict();
        switch(command){
            case "add":
                if(items.size()>=LIMIT)throw new IllegalArgumentException("Queue is full (100 videos)");
                if(request.has("headers"))throw new IllegalArgumentException("Send media requiring cookies directly instead");
                items.add(entry(UUID.randomUUID().toString(),request));break;
            case "move":{
                int from=index(request.getString("id"));String before=request.optString("beforeId","");
                if(before.equals(items.get(from).getString("id")))return;
                int to=before.isEmpty()?items.size():index(before);
                JSONObject item=items.remove(from);if(to>from)to--;items.add(to,item);break;
            }
            case "remove":items.remove(index(request.getString("id")));break;
            case "clear":if(items.isEmpty())return;items.clear();break;
            default:throw new IllegalArgumentException("Unknown queue action");
        }
        save();
    }
    /** Removing a selected item and persisting happens once, before playback starts. */
    public synchronized JSONObject take(String id){
        if(items.isEmpty()&&id==null)return null;
        JSONObject item=items.remove(id==null?0:index(id));save();
        return new JSONObject(item.toString()).put("command","play");
    }
    public synchronized JSONObject takeSelected(String id,long expected){if(expected!=revision)throw new Conflict();return take(id);}
    public synchronized void copyFrom(JSONArray source,boolean append){
        if(source.length()+(append?items.size():0)>LIMIT)throw new IllegalArgumentException("Queue is full (100 videos)");
        List<JSONObject> copy=new ArrayList<>();for(int i=0;i<source.length();i++)copy.add(entry(UUID.randomUUID().toString(),source.getJSONObject(i)));
        if(!append)items.clear();items.addAll(copy);save();
    }
}
