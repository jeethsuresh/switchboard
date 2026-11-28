package ca.jeeth.switchboard.cast;

import org.json.*;
import java.util.*;
import java.util.concurrent.*;

/** A test-only TV. Fixture commands are printed for the browser assertions; no real media plays. */
public final class WebSenderFixture {
    public static void main(String[] args) throws Exception {
        Map<String,String> memory=new HashMap<>();
        String[] state={"waiting"};
        ReceiverServer server=new ReceiverServer(0,new ReceiverServer.Storage(){
            public String get(String key){return memory.getOrDefault(key,"");}
            public void put(String key,String value){memory.put(key,value);}
        },new ReceiverServer.Commands(){
            public synchronized void accept(JSONObject request){
                String command=request.optString("command");
                state[0]=command.equals("pause")?"paused":command.equals("stop")?"waiting":"playing";
                if(request.optString("url").contains("/unavailable"))state[0]="error";
                System.out.println(new JSONObject().put("event","command").put("request",request));System.out.flush();
            }
            public synchronized JSONObject status(){return new JSONObject().put("state",state[0]).put("error",state[0].equals("error")?"This fixture video is unavailable.":"").put("positionSeconds",65);}
        });
        server.start(2000,true);
        Runtime.getRuntime().addShutdownHook(new Thread(server::stop));
        System.out.println(new JSONObject().put("event","ready").put("url","http://127.0.0.1:"+server.getListeningPort()).put("pin",server.pin()));System.out.flush();
        try(Scanner input=new Scanner(System.in)){
            while(input.hasNextLine()) {
                String command=input.nextLine();if(command.equals("stop"))break;
                if(command.equals("revoke")){server.revoke();System.out.println(new JSONObject().put("event","revoked").put("pin",server.pin()));System.out.flush();}
            }
        }finally{server.stop();}
    }
}
