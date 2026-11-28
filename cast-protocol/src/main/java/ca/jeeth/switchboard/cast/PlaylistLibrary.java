package ca.jeeth.switchboard.cast;

import org.json.*;
import java.util.*;

/** Saved named playlists on the TV, independent of the current watch queue. */
public final class PlaylistLibrary {
    public static final int LIMIT=20,TOTAL_VIDEOS=500;
    public static final class Conflict extends IllegalArgumentException {public Conflict(){super("The playlists changed. Refresh and try again.");}}
    private static final class ListData {String id,name;final List<JSONObject> items=new ArrayList<>();}
    private final Map<String,ListData> lists=new LinkedHashMap<>();
    private final ReceiverServer.Storage storage;
    private long revision;
    public synchronized long revision(){return revision;}
    public PlaylistLibrary(ReceiverServer.Storage storage){this.storage=storage;
        try{JSONObject saved=new JSONObject(storage.get("playlists"));revision=Math.max(0,saved.optLong("revision"));JSONArray all=saved.getJSONArray("playlists");
            for(int i=0;i<all.length()&&lists.size()<LIMIT;i++)try{JSONObject raw=all.getJSONObject(i);ListData list=new ListData();list.id=raw.getString("id");list.name=validName(raw.getString("name"),null);JSONArray items=raw.getJSONArray("items");
                for(int j=0;j<items.length()&&list.items.size()<SharedQueue.LIMIT&&total()+list.items.size()<TOTAL_VIDEOS;j++)try{JSONObject item=items.getJSONObject(j);list.items.add(SharedQueue.entry(item.getString("id"),item));}catch(Exception invalid){}
                lists.put(list.id,list);
            }catch(Exception invalid){}
        }catch(Exception empty){}
    }
    private int total(){int n=0;for(ListData l:lists.values())n+=l.items.size();return n;}
    private String validName(String input,String except){String name=input.trim().replaceAll("\\s+"," ");if(name.isEmpty()||name.length()>60||name.matches("(?s).*\\p{Cc}.*"))throw new IllegalArgumentException("Playlist names need 1 to 60 characters");
        for(ListData list:lists.values())if(!list.id.equals(except)&&name.equalsIgnoreCase(list.name))throw new IllegalArgumentException("A playlist already has that name");return name;}
    private ListData list(String id){ListData list=lists.get(id);if(list==null)throw new IllegalArgumentException("Playlist no longer exists");return list;}
    private JSONArray items(ListData list){JSONArray result=new JSONArray();for(JSONObject item:list.items)result.put(new JSONObject(item.toString()));return result;}
    public synchronized JSONObject summary(){JSONArray all=new JSONArray();for(ListData l:lists.values())all.put(new JSONObject().put("id",l.id).put("name",l.name).put("count",l.items.size()));return new JSONObject().put("revision",revision).put("playlists",all).put("limit",LIMIT);}
    public synchronized JSONObject detail(String id){ListData l=list(id);return new JSONObject().put("revision",revision).put("id",l.id).put("name",l.name).put("items",items(l));}
    private void save(){revision++;JSONArray all=new JSONArray();for(ListData l:lists.values())all.put(new JSONObject().put("id",l.id).put("name",l.name).put("items",items(l)));storage.put("playlists",new JSONObject().put("revision",revision).put("playlists",all).toString());}
    private void check(JSONObject request){if(!request.has("revision")||request.getLong("revision")!=revision)throw new Conflict();}
    private int index(ListData list,String id){for(int i=0;i<list.items.size();i++)if(list.items.get(i).getString("id").equals(id))return i;throw new IllegalArgumentException("Video no longer exists");}
    public synchronized String create(String name,JSONArray source){
        if(lists.size()>=LIMIT)throw new IllegalArgumentException("The TV can save 20 playlists");if(source.length()>SharedQueue.LIMIT||source.length()+total()>TOTAL_VIDEOS)throw new IllegalArgumentException("Playlist capacity reached");
        ListData list=new ListData();list.name=validName(name,null);list.id=UUID.randomUUID().toString();
        for(int i=0;i<source.length();i++)list.items.add(SharedQueue.entry(UUID.randomUUID().toString(),source.getJSONObject(i)));lists.put(list.id,list);save();return list.id;
    }
    public synchronized String mutate(JSONObject request){
        String command=request.getString("command");if(command.equals("create"))return create(request.getString("name"),new JSONArray());
        ListData list=list(request.getString("playlistId"));if(!command.equals("add"))check(request);
        switch(command){
            case "add":if(list.items.size()>=SharedQueue.LIMIT||total()>=TOTAL_VIDEOS)throw new IllegalArgumentException("Playlist capacity reached");if(request.has("headers"))throw new IllegalArgumentException("Source cookies cannot be saved");list.items.add(SharedQueue.entry(UUID.randomUUID().toString(),request));break;
            case "rename":list.name=validName(request.getString("name"),list.id);break;
            case "delete":lists.remove(list.id);save();return "";
            case "remove":list.items.remove(index(list,request.getString("id")));break;
            case "move":{int from=index(list,request.getString("id"));String before=request.optString("beforeId","");if(before.equals(list.items.get(from).getString("id")))return list.id;int to=before.isEmpty()?list.items.size():index(list,before);JSONObject item=list.items.remove(from);if(to>from)to--;list.items.add(to,item);break;}
            default:throw new IllegalArgumentException("Unknown playlist action");
        }save();return list.id;
    }
    public synchronized JSONArray copy(String id,long expected){if(expected!=revision)throw new Conflict();return items(list(id));}
}
