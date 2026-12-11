package ca.jeeth.switchboard;

import android.app.AlertDialog;
import android.content.*;
import android.content.res.ColorStateList;
import android.graphics.drawable.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import ca.jeeth.switchboard.cast.*;
import org.json.*;
import java.net.URI;

/** One remote-friendly playlist/people view reused by the lobby and the in-player drawer. */
final class PlaylistPanel extends LinearLayout {
    interface Host {ReceiverServer receiver();JSONObject current();void closePanel();}
    private final Host host;
    private final LinearLayout content;
    private final ScrollView scroll;
    private final SenderCodeView senderCode;
    private Runnable interaction = () -> {};
    private AlertDialog editor;
    void dismissDialogs(){if(editor!=null&&editor.isShowing())editor.dismiss();editor=null;}
    private String tab="queue",selected="",signature="",stamp="";
    PlaylistPanel(Context context,Host host){super(context);this.host=host;setOrientation(VERTICAL);setBackgroundColor(DashboardView.BG);setPadding(dp(18),dp(14),dp(18),dp(14));
        LinearLayout heading=row(this);text(heading,"PLAYLISTS",23);button(heading,"Close","close",host::closePanel);
        LinearLayout tabs=row(this);button(tabs,"Up next","tab:queue",()->select("queue"));button(tabs,"Saved","tab:saved",()->select("saved"));button(tabs,"People","tab:people",()->select("people"));
        senderCode = new SenderCodeView(context);
        LayoutParams qrLayout = new LayoutParams(dp(90), dp(90));
        qrLayout.gravity = Gravity.CENTER_HORIZONTAL;
        addView(senderCode, qrLayout);
        scroll=new ScrollView(context);content=new LinearLayout(context);content.setOrientation(VERTICAL);scroll.addView(content);addView(scroll,new LayoutParams(-1,0,1));setFocusable(true);
    }
    void showSenderAddress(String address) { senderCode.showAddress(address); }
    void setInteraction(Runnable interaction) { this.interaction = interaction; }

    private void showEditor(AlertDialog dialog) {
        editor = dialog;
        dialog.setOnKeyListener((window, key, event) -> { interaction.run(); return false; });
        dialog.show();
    }

    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private LinearLayout row(LinearLayout parent){LinearLayout row=new LinearLayout(getContext());row.setGravity(Gravity.CENTER_VERTICAL);parent.addView(row,new LayoutParams(-1,-2));return row;}
    private TextView text(LinearLayout parent,String value,int size){TextView label=new TextView(getContext());label.setText(value);label.setTextColor(DashboardView.WHITE);label.setTextSize(size);label.setPadding(0,dp(6),dp(8),dp(6));parent.addView(label,new LayoutParams(-2,-2));return label;}
    static Button styledButton(Context context,String label){Button b=new Button(context);b.setText(label);b.setAllCaps(false);b.setTextSize(15);b.setMinHeight(0);b.setMinimumHeight(0);b.setPadding(18,8,18,8);
        StateListDrawable background=new StateListDrawable();for(boolean focused:new boolean[]{true,false}){GradientDrawable shape=new GradientDrawable();shape.setColor(focused?DashboardView.ACCENT:DashboardView.SURFACE);shape.setCornerRadius(12);background.addState(focused?new int[]{android.R.attr.state_focused}:new int[]{},shape);}b.setBackground(background);b.setTextColor(new ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled},new int[]{android.R.attr.state_focused},new int[]{}},new int[]{DashboardView.MUTED,DashboardView.BG,DashboardView.WHITE}));return b;
    }
    private Button button(LinearLayout parent,String label,String key,Runnable action){Button b=styledButton(getContext(),label);b.setTag(key);LayoutParams p=new LayoutParams(-2,dp(44));p.setMargins(0,dp(4),dp(7),dp(4));parent.addView(b,p);b.setOnClickListener(v->{try{interaction.run();action.run();refresh(true);}catch(Exception e){Toast.makeText(getContext(),e.getMessage()==null?"Could not update this playlist":e.getMessage(),Toast.LENGTH_LONG).show();refresh(false);}});return b;}
    private void select(String value){tab=value;selected="";signature="";refresh(true);}
    void open(String section){tab=section;selected="";signature="";refresh(true);post(()->{View target=findViewWithTag("tab:"+tab);if(target!=null)target.requestFocus();});}
    boolean back(){if(!selected.isEmpty()){selected="";signature="";refresh(true);return true;}return false;}
    String section(){return tab;}
    private void prompt(String title,String initial,java.util.function.Consumer<String> accept){EditText input=new EditText(getContext());input.setSingleLine(true);input.setText(initial);input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(60)});
        AlertDialog dialog=new AlertDialog.Builder(getContext()).setTitle(title).setView(input).setNegativeButton("Cancel",null).setPositiveButton("Save",null).create();dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{try{accept.accept(input.getText().toString());dialog.dismiss();signature="";refresh(true);}catch(Exception e){input.setError(e.getMessage());}}));showEditor(dialog);input.requestFocus();}
    private void confirm(String title,Runnable action){showEditor(new AlertDialog.Builder(getContext()).setTitle(title).setNegativeButton("Cancel",null).setPositiveButton("Remove",(d,w)->{try{action.run();signature="";refresh(true);}catch(Exception e){Toast.makeText(getContext(),e.getMessage(),Toast.LENGTH_LONG).show();}}).create());}
    void refresh(boolean force){if(host.receiver()==null)return;try{
        ReceiverServer server=host.receiver();String version=tab+selected+":"+(tab.equals("queue")?server.queueRevision():tab.equals("people")?server.participantRevision():server.playlistRevision())+host.current().optString("url")+host.current().optString("state")+host.current().optString("title");
        if(!force&&version.equals(stamp))return;stamp=version;
        JSONObject snapshot=tab.equals("queue")?host.receiver().queue():tab.equals("people")?host.receiver().participants():selected.isEmpty()?host.receiver().playlists():host.receiver().playlist(selected);
        String next=tab+selected+snapshot.toString()+host.current().optString("url")+host.current().optString("state")+host.current().optString("title");if(!force&&next.equals(signature))return;signature=next;
        View focus=findFocus();String key=focus!=null&&focus.getTag() instanceof String?(String)focus.getTag():null;int y=scroll.getScrollY();content.removeAllViews();
        if(tab.equals("people"))people(snapshot);else if(tab.equals("saved")&&selected.isEmpty())library(snapshot);else videos(snapshot);
        if(key!=null)post(()->{View target=findViewWithTag(key);if(target!=null&&target.isEnabled())target.requestFocus();else{View fallback=findViewWithTag("tab:"+tab);if(fallback!=null)fallback.requestFocus();}scroll.scrollTo(0,y);});
    }catch(Exception stale){if(!selected.isEmpty()){selected="";signature="";refresh(true);}}}
    private void people(JSONObject snapshot){JSONArray people=snapshot.optJSONArray("participants");text(content,people.length()+" participants",18);
        for(int i=0;i<people.length();i++){JSONObject p=people.optJSONObject(i);LinearLayout card=new LinearLayout(getContext());card.setOrientation(VERTICAL);content.addView(card);text(card,p.optString("name"),18);button(card,"Remove","person:"+p.optString("id"),()->confirm("Remove "+p.optString("name")+"?",()->host.receiver().removeParticipant(p.optString("id"))));}
        if(people.length()>0)button(content,"Clear participants","people:clear",()->confirm("Remove all participants? They can rejoin with a name.",()->host.receiver().revoke()));
    }
    private void library(JSONObject snapshot){LinearLayout actions=row(content);button(actions,"New playlist","library:new",()->prompt("Playlist name","",name->host.receiver().ownerPlaylist(new JsonBody().put("command","create").put("name",name))));
        button(actions,"Save up next","library:save",()->prompt("Save up next as…","",name->host.receiver().ownerPlaylist(new JsonBody().put("command","save-queue").put("name",name))));
        JSONArray lists=snapshot.optJSONArray("playlists");if(lists.length()==0)text(content,"Create a playlist or save the shared queue.",17);
        for(int i=0;i<lists.length();i++){JSONObject l=lists.optJSONObject(i);Button b=button(content,l.optString("name")+" · "+l.optInt("count")+" videos","playlist:"+l.optString("id"),()->{selected=l.optString("id");signature="";refresh(true);post(()->{View v=findViewWithTag("detail:back");if(v!=null)v.requestFocus();});});b.setLayoutParams(new LayoutParams(-1,dp(54)));}
    }
    private void videos(JSONObject snapshot){boolean saved=tab.equals("saved");long revision=snapshot.optLong("revision");JSONArray items=snapshot.optJSONArray("items");
        if(saved){button(content,"‹ Saved playlists","detail:back",()->{selected="";signature="";});text(content,snapshot.optString("name"),22);
            LinearLayout actions=row(content);button(actions,"Play all","detail:play",()->host.receiver().ownerPlaylist(new JsonBody().put("command","play").put("playlistId",selected).put("revision",revision))).setEnabled(items.length()>0);
            button(actions,"Add to queue","detail:append",()->host.receiver().ownerPlaylist(new JsonBody().put("command","append").put("playlistId",selected).put("revision",revision))).setEnabled(items.length()>0);
            LinearLayout edits=row(content);button(edits,"Rename","detail:rename",()->prompt("Playlist name",snapshot.optString("name"),name->host.receiver().ownerPlaylist(new JsonBody().put("command","rename").put("playlistId",selected).put("revision",revision).put("name",name))));
            button(edits,"Delete","detail:delete",()->confirm("Delete this saved playlist?",()->{host.receiver().ownerPlaylist(new JsonBody().put("command","delete").put("playlistId",selected).put("revision",revision));selected="";}));
            JSONObject current=host.current();if(!current.optString("url").isEmpty())button(content,"Add current video","detail:current",()->host.receiver().ownerPlaylist(new JsonBody(current).put("command","add").put("playlistId",selected)));
        }else{ text(content,items.length()+" videos up next",21);button(content,"Save up next","queue:save",()->prompt("Playlist name","",name->host.receiver().ownerPlaylist(new JsonBody().put("command","save-queue").put("name",name))));if(items.length()>0)button(content,"Clear up next","queue:clear",()->confirm("Remove all queued videos?",()->host.receiver().ownerQueue(new JsonBody().put("command","clear").put("revision",revision))));}
        if(items.length()==0)text(content,"No videos here yet. Add links from the QR sender.",17);
        for(int i=0;i<items.length();i++){JSONObject item=items.optJSONObject(i);String id=item.optString("id"),title=item.optString("title");if(title.isEmpty())try{title=URI.create(item.optString("url")).getHost();}catch(Exception ignored){title="Video";}
            LinearLayout card=new LinearLayout(getContext());card.setOrientation(VERTICAL);card.setPadding(0,dp(12),0,dp(10));content.addView(card);TextView name=text(card,(i+1)+". "+title,18);name.setMaxLines(2);name.setEllipsize(TextUtils.TruncateAt.END);text(card,"From "+item.optString("senderName","Guest"),14);TextView link=text(card,item.optString("url"),12);link.setTextColor(DashboardView.MUTED);link.setMaxLines(1);link.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            LinearLayout actions=row(card);final int index=i;
            if(saved)button(actions,"Play","video:"+id+":play",()->host.receiver().ownerPlaylist(new JsonBody().put("command","play-item").put("playlistId",selected).put("id",id).put("revision",revision)));
            if(!saved)button(actions,"Play","video:"+id+":play",()->host.receiver().ownerQueue(new JsonBody().put("command","play").put("id",id).put("revision",revision)));
            for(String direction:new String[]{"up","down"}){boolean up=direction.equals("up");Button move=button(actions,up?"↑":"↓","video:"+id+":"+direction,()->{String before=up?items.optJSONObject(index-1).optString("id"):index+2<items.length()?items.optJSONObject(index+2).optString("id"):"";JsonBody body=new JsonBody().put("command","move").put("id",id).put("beforeId",before).put("revision",revision);if(saved)host.receiver().ownerPlaylist(body.put("playlistId",selected));else host.receiver().ownerQueue(body);});move.setContentDescription((up?"Move up: ":"Move down: ")+title);move.setEnabled(up?i>0:i+1<items.length());}
            button(actions,"Remove","video:"+id+":remove",()->{JsonBody body=new JsonBody().put("command","remove").put("id",id).put("revision",revision);if(saved)host.receiver().ownerPlaylist(body.put("playlistId",selected));else host.receiver().ownerQueue(body);});
        }
    }
}
