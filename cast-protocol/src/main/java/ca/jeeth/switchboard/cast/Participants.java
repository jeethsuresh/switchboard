package ca.jeeth.switchboard.cast;

import org.json.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

/** Named LAN participants. Joining is PIN-free; existing identities still require their token. */
public final class Participants {
    public static final int LIMIT=32;
    public static final class ExistingIdentity extends IllegalArgumentException {public ExistingIdentity(){super("This browser identity already joined. Reconnect with its saved token or use a new identity.");}}
    private static final class Person {String name,token;long seen;Person(String name,String token){this.name=name;this.token=token;}}
    private final Map<String,Person> people=new LinkedHashMap<>();
    private final ReceiverServer.Storage storage;
    private final SecureRandom random=new SecureRandom();
    private long revision;
    public synchronized long revision(){return revision;}
    public Participants(ReceiverServer.Storage storage){this.storage=storage;
        try{JSONObject saved=new JSONObject(storage.get("participants"));Iterator<String> ids=saved.keys();while(ids.hasNext()&&people.size()<LIMIT){String id=ids.next();JSONObject p=saved.getJSONObject(id);people.put(id,new Person(p.optString("name"),p.getString("token")));}}
        catch(Exception empty){try{JSONObject legacy=new JSONObject(storage.get("tokens"));Iterator<String> ids=legacy.keys();while(ids.hasNext()&&people.size()<LIMIT){String id=ids.next();people.put(id,new Person("",legacy.getString(id)));}}catch(Exception ignored){}}
    }
    private boolean equal(String a,String b){return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8),b.getBytes(StandardCharsets.UTF_8));}
    private void save(){revision++;JSONObject saved=new JSONObject(),tokens=new JSONObject();for(Map.Entry<String,Person> e:people.entrySet()){saved.put(e.getKey(),new JSONObject().put("name",e.getValue().name).put("token",e.getValue().token));tokens.put(e.getKey(),e.getValue().token);}storage.put("participants",saved.toString());storage.put("tokens",tokens.toString());}
    public synchronized String authenticate(String auth){if(auth==null||!auth.startsWith("Bearer "))return null;String token=auth.substring(7);for(Map.Entry<String,Person> e:people.entrySet())if(equal(e.getValue().token,token)){e.getValue().seen=System.currentTimeMillis();return e.getKey();}return null;}
    public synchronized JSONObject join(JSONObject request,String authenticated){
        String id=request.getString("clientId"),name=request.optString("name","Guest").trim().replaceAll("\\s+"," ");
        if(!id.matches("[a-zA-Z0-9-]{8,80}"))throw new IllegalArgumentException("Invalid browser identity");
        if(name.isEmpty()||name.length()>40||name.matches("(?s).*\\p{Cc}.*"))throw new IllegalArgumentException("Choose a name from 1 to 40 characters");
        Person person=people.get(id);
        if(person!=null&&!id.equals(authenticated))throw new ExistingIdentity();
        if(person==null){if(people.size()>=LIMIT)throw new IllegalArgumentException("The TV has 32 saved participants. Remove an old participant on the TV.");byte[] bytes=new byte[32];random.nextBytes(bytes);person=new Person(name,Base64.getUrlEncoder().withoutPadding().encodeToString(bytes));people.put(id,person);}
        person.name=name;person.seen=System.currentTimeMillis();save();
        return new JSONObject().put("participantId",id).put("name",name).put("token",person.token);
    }
    public synchronized String name(String id){Person p=people.get(id);return p==null||p.name.isEmpty()?"Guest":p.name;}
    public synchronized JSONObject snapshot(String self){JSONArray list=new JSONArray();long now=System.currentTimeMillis();for(Map.Entry<String,Person> e:people.entrySet())list.put(new JSONObject().put("id",e.getKey()).put("name",name(e.getKey())).put("active",now-e.getValue().seen<120000));
        JSONObject out=new JSONObject().put("participants",list);if(self!=null&&people.containsKey(self))out.put("self",new JSONObject().put("id",self).put("name",name(self)).put("needsName",people.get(self).name.isEmpty()));return out;}
    public synchronized void remove(String id){if(people.remove(id)!=null)save();}
    public synchronized void clear(){people.clear();save();}
}
