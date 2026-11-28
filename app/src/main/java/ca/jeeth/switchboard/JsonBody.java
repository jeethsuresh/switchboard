package ca.jeeth.switchboard;

import org.json.*;
import java.util.Iterator;

/** Small JSON command builder for native view callbacks. */
final class JsonBody extends JSONObject {
    JsonBody(){}
    JsonBody(JSONObject source){Iterator<String> keys=source.keys();while(keys.hasNext()){String key=keys.next();put(key,source.opt(key));}}
    @Override public JsonBody put(String key,Object value){try{super.put(key,value);return this;}catch(JSONException e){throw new IllegalArgumentException(e);}}
    @Override public JsonBody put(String key,int value){return put(key,Integer.valueOf(value));}
    @Override public JsonBody put(String key,long value){return put(key,Long.valueOf(value));}
    @Override public JsonBody put(String key,boolean value){return put(key,Boolean.valueOf(value));}
    @Override public JsonBody put(String key,double value){return put(key,Double.valueOf(value));}
}
