package ca.jeeth.switchboard.cast;

import java.time.OffsetDateTime;
import java.util.*;
import java.util.regex.*;

/** Keep HLS sequence/timing intact, but mark explicitly identified Twitch ads as gaps. */
public final class TwitchAdFilter {
    private static final Pattern ATTRIBUTE=Pattern.compile("([A-Z0-9-]+)=(?:\"([^\"]*)\"|([^,]*))");
    private static Map<String,String> attributes(String line){Map<String,String> result=new HashMap<>();Matcher m=ATTRIBUTE.matcher(line);while(m.find())result.put(m.group(1),m.group(2)!=null?m.group(2):m.group(3));return result;}
    private static double time(String value){try{return OffsetDateTime.parse(value).toInstant().toEpochMilli()/1000.0;}catch(Exception e){return Double.NaN;}}
    private static double number(String value){try{return Double.parseDouble(value);}catch(Exception e){return Double.NaN;}}
    public static String filter(String playlist) {
        String[] lines=playlist.split("\\r?\\n");List<double[]> ads=new ArrayList<>();
        for(String line:lines)if(line.startsWith("#EXT-X-DATERANGE:")){
            Map<String,String> a=attributes(line);
            if(!"twitch-stitched-ad".equals(a.get("CLASS"))&&!a.getOrDefault("ID","").startsWith("stitched-ad-"))continue;
            double start=time(a.get("START-DATE")),end=time(a.get("END-DATE"));
            if(!Double.isFinite(end)) {double duration=number(a.get("DURATION"));if(!Double.isFinite(duration))duration=number(a.get("PLANNED-DURATION"));end=start+duration;}
            if(Double.isFinite(start)&&Double.isFinite(end)&&end>start)ads.add(new double[]{start,end});
        }
        StringBuilder out=new StringBuilder();double clock=Double.NaN,duration=0;boolean titleAd=false,gap=false;
        for(String line:lines){
            if(line.startsWith("#EXT-X-PROGRAM-DATE-TIME:"))clock=time(line.substring(25));
            if(line.startsWith("#EXTINF:")){String info=line.substring(8);int comma=info.indexOf(',');duration=number(comma<0?info:info.substring(0,comma));titleAd=comma>=0&&info.substring(comma+1).contains("Amazon");}
            if(line.equals("#EXT-X-GAP"))gap=true;
            boolean dateAd=false;for(double[] range:ads)if(clock>=range[0]&&clock<range[1])dateAd=true;
            if(line.startsWith("#EXT-X-PART:")&&(titleAd||dateAd)&&!line.contains("GAP="))line+=",GAP=YES";
            if(!line.isEmpty()&&!line.startsWith("#")){
                if((titleAd||dateAd)&&!gap)out.append("#EXT-X-GAP\n");
                if(Double.isFinite(clock)&&Double.isFinite(duration))clock+=duration;
                duration=0;titleAd=false;gap=false;
            }
            out.append(line).append('\n');
        }
        return out.toString();
    }
    private TwitchAdFilter(){}
}
