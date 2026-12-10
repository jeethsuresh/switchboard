package ca.jeeth.switchboard;

import android.app.*;
import android.widget.Button;
import androidx.media3.common.*;
import androidx.media3.exoplayer.ExoPlayer;
import org.json.*;
import java.util.*;

/** Choices are semantic across renewed manifests; track-group objects belong to one source only. */
@androidx.media3.common.util.UnstableApi
final class PlaybackTracks {
    interface Host {ExoPlayer player();JSONObject info();void audio(String id);}
    private final Activity activity;private final Host host;
    private Button audioButton,ccButton,speedButton;private AlertDialog dialog;
    private Runnable interaction = () -> {};
    void setInteraction(Runnable interaction){this.interaction=interaction;}
    private void showDialog(){
        dialog.setOnKeyListener((window, key, event) -> { interaction.run(); return false; });
        dialog.show();
    }
    private String audioLanguage="en",audioLabel="",textLanguage="en",textLabel="";
    String audioId="";private boolean captions;
    PlaybackTracks(Activity activity,Host host){this.activity=activity;this.host=host;}
    void buttons(Button audio, Button captions, Button speed) {
        audioButton = audio;
        ccButton = captions;
        speedButton = speed;
    }
    void reset(){audioId="";audioLanguage="en";audioLabel="";textLanguage="en";textLabel="";captions=false;dismiss();}
    void apply(){ExoPlayer p=host.player();if(p==null)return;
        p.setTrackSelectionParameters(p.getTrackSelectionParameters().buildUpon().clearOverrides()
            .setPreferredAudioLanguages(audioLanguage,"en","eng").setPreferredAudioLabels(audioLabel)
            .setPreferredTextLanguages(textLanguage,"en","eng").setPreferredTextLabels(textLabel)
            .setSelectTextByDefault(captions).setTrackTypeDisabled(C.TRACK_TYPE_TEXT,!captions).build());
    }
    private static String language(String value){if(value==null||value.isEmpty()||value.equals("und"))return "Unknown language";String name=Locale.forLanguageTag(value).getDisplayName(Locale.ENGLISH);return name.isEmpty()?value:name;}
    private static String label(Format f){String lang=language(f.language);return f.label==null||f.label.isEmpty()?lang:f.label.toLowerCase(Locale.ROOT).contains(lang.toLowerCase(Locale.ROOT))?f.label:lang+" · "+f.label;}
    void refresh(){if(audioButton==null)return;ExoPlayer p=host.player();String audio="Audio",cc="CC: off";
        JSONArray external=host.info().optJSONArray("available_audio");if(external!=null)for(int i=0;i<external.length();i++){JSONObject f=external.optJSONObject(i);if(f.optString("audioId").equals(selectedAudioId()))audio="Audio: "+f.optString("label",language(f.optString("language")));}
        if(p!=null)for(Tracks.Group g:p.getCurrentTracks().getGroups())for(int i=0;i<g.length;i++)if(g.isTrackSelected(i)){Format f=g.getTrackFormat(i);if(g.getType()==C.TRACK_TYPE_AUDIO&&external==null)audio="Audio: "+language(f.language);if(g.getType()==C.TRACK_TYPE_TEXT)cc="CC: "+language(f.language);}
        audioButton.setText(audio);ccButton.setText(cc);
        speedButton.setText("Speed · " + speedLabel(p == null ? 1f : p.getPlaybackParameters().speed));
    }
    private static String speedLabel(float speed) {
        return speed == 1f ? "Normal" : java.text.NumberFormat.getNumberInstance().format(speed) + "×";
    }

    void showSpeed() {
        ExoPlayer player = host.player();
        if (player == null || !player.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)) return;
        dismiss();
        float[] speeds = {.25f, .5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f};
        String[] labels = new String[speeds.length];
        int selected = -1;
        for (int i = 0; i < speeds.length; i++) {
            labels[i] = speedLabel(speeds[i]);
            if (speeds[i] == player.getPlaybackParameters().speed) selected = i;
        }
        dialog = new AlertDialog.Builder(activity).setTitle("Playback speed")
            .setSingleChoiceItems(labels, selected, (window, which) -> {
                if (host.player() == player) {
                    player.setPlaybackSpeed(speeds[which]);
                    refresh();
                }
                window.dismiss();
            }).setNegativeButton("Close", null).create();
        showDialog();
    }
    private String selectedAudioId(){if(!audioId.isEmpty())return audioId;JSONArray f=host.info().optJSONArray("requested_formats");if(f!=null)for(int i=0;i<f.length();i++)if(f.optJSONObject(i).has("audioId"))return f.optJSONObject(i).optString("audioId");return "";}
    void showAudio(){show(C.TRACK_TYPE_AUDIO);}
    void showCaptions(){show(C.TRACK_TYPE_TEXT);}
    private void show(int type){ExoPlayer p=host.player();if(p==null)return;dismiss();
        List<String> labels=new ArrayList<>();List<Runnable> actions=new ArrayList<>();boolean text=type==C.TRACK_TYPE_TEXT;int checked=0;
        labels.add(text?"Off":"Automatic · prefer English");actions.add(()->{if(text){captions=false;apply();}else{audioLanguage="en";audioLabel="";audioId="";apply();host.audio("");}});
        JSONArray external=text?null:host.info().optJSONArray("available_audio");
        if(external!=null&&external.length()>1){for(int i=0;i<external.length();i++){JSONObject f=external.optJSONObject(i);String id=f.optString("audioId");labels.add(f.optString("label",language(f.optString("language"))));if(selectedAudioId().equals(id))checked=labels.size()-1;actions.add(()->{audioId=id;audioLanguage=f.optString("language","en");audioLabel="";apply();host.audio(id);});}}
        else for(Tracks.Group g:p.getCurrentTracks().getGroups())if(g.getType()==type){Set<String> seen=new HashSet<>();for(int i=0;i<g.length;i++){if(!g.isTrackSupported(i))continue;Format f=g.getTrackFormat(i);String name=label(f);if(!seen.add(name))continue;final int index=i;labels.add(name);if(g.isTrackSelected(i)&&(!text||captions))checked=labels.size()-1;actions.add(()->{if(text){captions=true;textLanguage=f.language==null?"en":f.language;textLabel=f.label==null?"":f.label;}else{audioLanguage=f.language==null?"en":f.language;audioLabel=f.label==null?"":f.label;}apply();p.setTrackSelectionParameters(p.getTrackSelectionParameters().buildUpon().setTrackTypeDisabled(type,false).setOverrideForType(new TrackSelectionOverride(g.getMediaTrackGroup(),index)).build());});}}
        if(labels.size()==1){dialog=new AlertDialog.Builder(activity).setTitle(text?"Captions":"Audio language").setMessage(text?"This video has no available captions.":"This video has one audio track. English is preferred whenever multiple languages are available.").setPositiveButton("Close",null).create();showDialog();return;}
        dialog=new AlertDialog.Builder(activity).setTitle(text?"Captions":"Audio language").setSingleChoiceItems(labels.toArray(new String[0]),checked,(d,which)->{if(host.player()==p){actions.get(which).run();refresh();}d.dismiss();}).setNegativeButton("Close",null).create();showDialog();
    }
    void dismiss(){if(dialog!=null){dialog.dismiss();dialog=null;}}
}
