package ca.jeeth.switchboard.sender;

import android.app.*;
import android.content.*;
import android.os.*;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.webkit.WebView;
import android.widget.EditText;
import ca.jeeth.switchboard.cast.DestinationHistory;
import fi.iki.elonen.NanoHTTPD;
import java.lang.reflect.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import android.widget.Button;
import android.widget.LinearLayout;
import org.json.JSONObject;

/** Exercises actual committed/cancelled system gestures; requires a gesture-mode API 34+ device. */
@android.annotation.TargetApi(34)
public final class SenderProbe extends Instrumentation {
    private SenderActivity activity;
    @Override public void onCreate(Bundle args){super.onCreate(args);start();}
    private Object field(String name)throws Exception{Field f=SenderActivity.class.getDeclaredField(name);f.setAccessible(true);return f.get(activity);}
    private void check(boolean value,String why){if(!value)throw new AssertionError(why);}
    private String route()throws Exception{return ((DestinationHistory)field("history")).current();}
    private void open(String url)throws Exception{runOnMainSync(()->{try{Method m=SenderActivity.class.getDeclaredMethod("openBrowser",String.class);m.setAccessible(true);m.invoke(activity,url);}catch(Exception e){throw new RuntimeException(e);}});long until=SystemClock.uptimeMillis()+20000;while(SystemClock.uptimeMillis()<until){AtomicReference<Boolean> done=new AtomicReference<>(false);runOnMainSync(()->{try{done.set(((WebView)field("browser")).getProgress()==100);}catch(Exception e){throw new RuntimeException(e);}});if(done.get())break;Thread.sleep(100);}Thread.sleep(300);}
    private void gesture(boolean right,boolean cancel)throws Exception{
        android.graphics.Rect bounds=activity.getWindowManager().getCurrentWindowMetrics().getBounds();int width=bounds.width(),height=bounds.height();float start=right?width-1:1,y=height*.35f;long down=SystemClock.uptimeMillis();
        inject(down,down,MotionEvent.ACTION_DOWN,start,y);
        for(int i=1;i<=12;i++){Thread.sleep(22);inject(down,SystemClock.uptimeMillis(),MotionEvent.ACTION_MOVE,start+(right?-1:1)*width*.42f*i/12,y);}
        inject(down,SystemClock.uptimeMillis(),cancel?MotionEvent.ACTION_CANCEL:MotionEvent.ACTION_UP,start+(right?-1:1)*width*.42f,y);Thread.sleep(700);waitForIdleSync();
    }
    private void inject(long down,long time,int action,float x,float y){MotionEvent e=MotionEvent.obtain(down,time,action,x,y,0);e.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES).injectInputEvent(e,true);e.recycle();}
    private boolean ime() {AtomicReference<Boolean> v=new AtomicReference<>(false);runOnMainSync(()->{WindowInsets in=activity.getWindow().getDecorView().getRootWindowInsets();v.set(in!=null&&in.isVisible(WindowInsets.Type.ime()));});return v.get();}
    private void openKeyboard()throws Exception{
        // Focus and the IME input connection settle asynchronously after restoring Home.
        // Wait for that real state instead of assuming a fixed emulator delay is enough.
        long deadline=SystemClock.uptimeMillis()+8000;
        while(!ime()&&SystemClock.uptimeMillis()<deadline){
            runOnMainSync(()->{try{EditText input=(EditText)field("url");input.requestFocus();input.requestRectangleOnScreen(new android.graphics.Rect(0,0,input.getWidth(),input.getHeight()),true);if(input.hasWindowFocus())((InputMethodManager)activity.getSystemService(Activity.INPUT_METHOD_SERVICE)).showSoftInput(input,InputMethodManager.SHOW_IMPLICIT);}catch(Exception e){throw new RuntimeException(e);}});
            Thread.sleep(200);
        }
        check(ime(),"Keyboard fixture did not open");
    }
    /** A real WebView, a rotating extensionless manifest and an isolated fake paired receiver. */
    private void checkRefresh() throws Exception {
        AtomicInteger visits = new AtomicInteger(), plays = new AtomicInteger();
        AtomicReference<JSONObject> initial = new AtomicReference<>(), renewed = new AtomicReference<>();
        NanoHTTPD receiver = new NanoHTTPD("127.0.0.1", 0) {
            @Override public Response serve(IHTTPSession session) {
                try {
                    String path = session.getUri();
                    if (path.equals("/source")) {
                        int version = visits.incrementAndGet();
                        Response page = newFixedLengthResponse("<html><body>Playing<script>"
                                + "setTimeout(()=>fetch('/stream?grant=" + version + "').then(r=>r.text()),150);"
                                + "</script></body></html>");
                        page.addHeader("Cache-Control", "no-store");
                        page.addHeader("Set-Cookie", "fixtureSession=" + version + "; Path=/stream; HttpOnly");
                        return page;
                    }
                    if (path.equals("/stream")) return newFixedLengthResponse(Response.Status.OK,
                            "application/octet-stream", "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000\nvideo.m3u8\n");
                    if (!"Bearer sender-fixture".equals(session.getHeaders().get("authorization")))
                        return newFixedLengthResponse(Response.Status.UNAUTHORIZED, "application/json", "{}");
                    if (session.getMethod() == Method.POST) {
                        java.util.Map<String,String> files = new java.util.HashMap<>();
                        session.parseBody(files);
                        JSONObject body = new JSONObject(files.get("postData"));
                        if (path.equals("/v1/play")) { plays.incrementAndGet(); initial.set(body); }
                        if (path.equals("/v1/renewal")) renewed.set(body);
                        return newFixedLengthResponse(Response.Status.OK, "application/json", "{}");
                    }
                    if (path.equals("/v1/renewal") && initial.get() != null
                            && initial.get().getString("requestId").equals(session.getParms().get("playId")))
                        return newFixedLengthResponse(Response.Status.OK, "application/json", new JSONObject()
                                .put("active", renewed.get() == null).put("renewalId", "refresh-one").toString());
                } catch (Exception ignored) { /* Any malformed request fails the fixture. */ }
                return newFixedLengthResponse(Response.Status.BAD_REQUEST, "application/json", "{}");
            }
        };
        receiver.start(3000, true);
        String base = "http://127.0.0.1:" + receiver.getListeningPort();
        try {
            runOnMainSync(() -> {
                try {
                    for (String key : new String[]{"target", "token"}) {
                        Field member = SenderActivity.class.getDeclaredField(key);
                        member.setAccessible(true);
                        member.set(activity, key.equals("target") ? base : "sender-fixture");
                    }
                    ((EditText)field("tv")).setText(base);
                } catch (Exception e) { throw new RuntimeException(e); }
            });
            open(base + "/source");
            AtomicReference<Boolean> clicked = new AtomicReference<>(false);
            long deadline = SystemClock.uptimeMillis() + 15000;
            while (!clicked.get() && SystemClock.uptimeMillis() < deadline) {
                runOnMainSync(() -> {
                    try {
                        LinearLayout choices = (LinearLayout)field("detected");
                        if (choices.getChildCount() == 0) return;
                        Button best = (Button)choices.getChildAt(0);
                        if (best.getText().toString().contains("Adaptive HLS")) clicked.set(best.performClick());
                    } catch (Exception e) { throw new RuntimeException(e); }
                });
                Thread.sleep(100);
            }
            check(clicked.get(), "No adaptive HLS choice for the extensionless stream");
            deadline = SystemClock.uptimeMillis() + 18000;
            while (renewed.get() == null && SystemClock.uptimeMillis() < deadline) Thread.sleep(100);
            JSONObject play = initial.get(), refresh = renewed.get();
            check(plays.get() == 1 && play != null && play.optBoolean("renewable"), "Incorrect immediate send");
            check(refresh != null && refresh.optString("playId").equals(play.optString("requestId"))
                    && refresh.optString("renewalId").equals("refresh-one"), "Renewal challenge unanswered");
            check(play.optString("url").equals(base + "/stream?grant=1")
                    && refresh.optString("url").equals(base + "/stream?grant=2"), "Expected a fresh stream URL");
            check(play.getJSONObject("headers").optString("Cookie").contains("fixtureSession=1")
                    && refresh.getJSONObject("headers").optString("Cookie").contains("fixtureSession=2"),
                    "Refresh did not use the current scoped cookie");
            check(route().equals(base + "/source"), "Reload must preserve navigation");
        } finally {
            runOnMainSync(() -> android.webkit.CookieManager.getInstance().setCookie(base + "/stream",
                    "fixtureSession=; Max-Age=0; Path=/stream; HttpOnly"));
            receiver.stop();
        }
    }
    @Override public void onStart(){new Thread(()->{Bundle result=new Bundle();NanoHTTPD fixture=null;try{
        check(Build.VERSION.SDK_INT>=34,"API 34+ required");
        getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES).setRotation(UiAutomation.ROTATION_FREEZE_0);
        fixture=new NanoHTTPD(0){public Response serve(IHTTPSession s){return newFixedLengthResponse("<html><body>Navigation fixture</body></html>");}};fixture.start(1000,true);String base="http://127.0.0.1:"+fixture.getListeningPort();
        activity=(SenderActivity)startActivitySync(new Intent(getTargetContext(),SenderActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));waitForIdleSync();
        open(base+"/a");open(base+"/b");
        runOnMainSync(()->activity.getWindow().getInsetsController().hide(WindowInsets.Type.ime()));Thread.sleep(400);
        check(!ime(),"Browser fixture keyboard must be closed before testing destination gestures");
        int mode=activity.getResources().getIdentifier("config_navBarInteractionMode","integer","android");
        check(mode!=0&&activity.getResources().getInteger(mode)==2,"Emulator must use system gesture navigation");
        gesture(false,false);check(route().equals(base+"/a"),"Left edge must go Back; actual="+route()+", ime="+ime()+", bounds="+activity.getWindowManager().getCurrentWindowMetrics().getBounds());gesture(true,false);check(route().equals(base+"/b"),"Right edge must go Forward");
        sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);Thread.sleep(700);check(route().equals(base+"/a"),"Hardware Back must go Back");open(base+"/c");gesture(true,false);check(route().equals(base+"/c"),"New branch must clear Forward");gesture(false,false);check(route().equals(base+"/a"),"Back through branch");gesture(true,true);check(route().equals(base+"/a"),"Cancelled gesture must change nothing");
        AtomicReference<AlertDialog> dialog=new AtomicReference<>();runOnMainSync(()->dialog.set(new AlertDialog.Builder(activity).setMessage("Modal fixture").setPositiveButton("OK",null).show()));gesture(true,false);check(route().equals(base+"/a"),"Modal must block Forward");runOnMainSync(()->{if(dialog.get().isShowing())dialog.get().dismiss();});
        gesture(false,false);check(route().equals("home"),"Nested Back must return home");openKeyboard();gesture(true,false);check(route().equals("home"),"Keyboard dismissal must precede Forward");long keyboardDeadline=SystemClock.uptimeMillis()+4000;while(ime()&&SystemClock.uptimeMillis()<keyboardDeadline)Thread.sleep(100);check(!ime(),"Keyboard was not dismissed");gesture(true,false);check(route().equals(base+"/a"),"Forward after IME dismissal must restore page");
        runOnMainSync(()->{try{((DestinationHistory)field("history")).clear("home");}catch(Exception e){throw new RuntimeException(e);}});gesture(true,false);check(route().equals("home"),"Clearing TV history must isolate Forward");
        checkRefresh();
        result.putString("refresh", "Extensionless HLS and fresh sender grant passed");
        result.putString("navigation","Real left/right gestures, hardware Back, branch, cancellation, modal, IME, and history isolation passed");finish(Activity.RESULT_OK,result);
    }catch(Throwable e){result.putString("failure",e.toString());finish(Activity.RESULT_CANCELED,result);}finally{if(fixture!=null)fixture.stop();if(activity!=null)runOnMainSync(activity::finish);}},"sender-probe").start();}
}
