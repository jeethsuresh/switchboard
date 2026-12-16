package ca.jeeth.switchboard;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import ca.jeeth.switchboard.cast.ReceiverServer;
import org.json.JSONObject;

import java.io.IOException;
import java.util.function.Consumer;

/** Owns the sender for the lifetime of the TV service, independently of the player screen. */
public final class ReceiverService extends Service {
    private static final int NOTIFICATION = 22;
    private static final String CHANNEL = "switchboard-receiver";
    private static Host host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Host owner;

    static void start(Context context) {
        try {
            context.startForegroundService(new Intent(context, ReceiverService.class));
        } catch (IllegalStateException restricted) {
            // A visible activity or the boot receiver can start it when Android allows it.
        }
    }

    static void startFromGuard(RemoteGuardService guard) {
        // The user-enabled guard can host the sender on TVs that suppress boot broadcasts.
        host(guard).listen();
        start(guard);
    }

    static void onRemoteInteraction() {
        if (host != null && host.player != null) host.player.notePlaybackInteraction();
    }

    static Host host(Context context) {
        if (host == null) host = new Host(context.getApplicationContext());
        return host;
    }

    public static final class Startup extends BroadcastReceiver {
        @Override public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (Intent.ACTION_BOOT_COMPLETED.equals(action) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
                start(context);
            }
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        owner = host(this);
        owner.updateNotification = this::showNotification;
        showNotification(owner.hasPending);
        main.removeCallbacks(ensureListening);
        ensureListening.run();
        return START_STICKY;
    }

    private void showNotification(boolean pending) {
        Notification notification = notification(this, pending);
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION, notification);
        }
    }

    private final Runnable ensureListening = new Runnable() {
        @Override public void run() {
            if (!owner.listen()) main.postDelayed(this, 5000);
        }
    };

    @Override public IBinder onBind(Intent intent) { return null; }
    @Override public void onDestroy() {
        main.removeCallbacksAndMessages(null);
        if (owner != null) owner.close();
        if (host == owner) host = null;
        super.onDestroy();
    }

    private static Intent streaming(Context context) {
        return new Intent(context, StreamingActivity.class).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    }

    private static Notification notification(Context context, boolean pending) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "Switchboard sender", NotificationManager.IMPORTANCE_LOW));
        return new Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.app_icon)
            .setContentTitle(pending ? "Switchboard has a video ready" : "Switchboard sender is available")
            .setContentText(pending ? "Open Streaming to play it" : "Send videos or manage playlists")
            .setContentIntent(PendingIntent.getActivity(context, NOTIFICATION, streaming(context), PendingIntent.FLAG_IMMUTABLE))
            .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false).build();
    }

    static final class Host implements ReceiverServer.Commands {
        private final Context app;
        private final Handler ui = new Handler(Looper.getMainLooper());
        private final ReceiverServer.Storage storage;
        private volatile ReceiverServer server;
        private volatile StreamingActivity player;
        private volatile boolean hasPending;
        private JSONObject pending;
        private static final long PENDING_MEDIA_MS = 120_000;
        private long pendingDeadline;
        // Polling a renewable grant can keep its sender joined indefinitely. Bound the time
        // unplayed credentials may remain in memory behind a blocked background launch.
        private final Runnable expirePending = () -> {
            if (pending == null || !pending.has("_pendingKey")) return;
            if (server != null) server.endRenewal(pending.optString("_pendingKey"));
            clearPending();
        };
        private Consumer<Boolean> updateNotification = pending -> {};
        private NsdManager.RegistrationListener registration;

        Host(Context app) {
            this.app = app;
            SharedPreferences prefs = app.getSharedPreferences("streaming", MODE_PRIVATE);
            storage = new ReceiverServer.Storage() {
                @Override public String get(String key) { return prefs.getString(key, ""); }
                @Override public void put(String key, String value) {
                    SharedPreferences.Editor edit = prefs.edit();
                    if (value.isEmpty()) edit.remove(key); else edit.putString(key, value);
                    edit.commit();
                }
            };
        }

        boolean listen() {
            if (server != null) return true;
            ReceiverServer candidate = new ReceiverServer(storage, this);
            try {
                candidate.start(5000, true);
            } catch (IOException unavailable) {
                candidate.stop();
                return false;
            }
            server = candidate;
            advertise(candidate);
            return true;
        }

        ReceiverServer attach(StreamingActivity activity) {
            player = activity;
            listen();
            if (pending != null && pending.has("_pendingKey") && SystemClock.elapsedRealtime() >= pendingDeadline)
                expirePending.run();
            if (pending != null) {
                JSONObject request = pending;
                clearPending();
                dispatch(activity, request);
            }
            return server;
        }

        void detach(StreamingActivity activity) {
            if (player == activity) player = null;
        }

        ReceiverServer receiver() { return server; }

        @Override public void accept(JSONObject request) {
            ui.post(() -> route(request));
        }

        @Override public void sessionsChanged() {
            ui.post(() -> {
                if (pending != null && (server == null || !server.canDispatch(pending))) clearPending();
            });
        }

        private void dispatch(StreamingActivity target, JSONObject request) {
            if (server == null || !server.canDispatch(request)) return;
            if (request.has("_pendingKey") && !request.has("_renewalKey"))
                server.endRenewal(request.optString("_pendingKey"));
            target.accept(request);
        }

        private void route(JSONObject request) {
            String command = request.optString("command");
            if (command.equals("stop")) clearPending();
            StreamingActivity current = player;
            if (current != null) {
                dispatch(current, request);
                return;
            }
            if (server == null || !server.canDispatch(request)) return;
            if (!(command.equals("play") || command.equals("next") || command.equals("queue-added"))) return;
            if (command.equals("queue-added") && pending != null) return;
            boolean opening = pending == null;
            pending = request;
            ui.removeCallbacks(expirePending);
            if (request.has("_pendingKey")) {
                pendingDeadline = SystemClock.elapsedRealtime() + PENDING_MEDIA_MS;
                ui.postDelayed(expirePending, PENDING_MEDIA_MS);
            }
            hasPending = true;
            updateNotification.accept(true);
            if (opening) {
                RemoteGuardService guard = RemoteGuardService.instance;
                if (guard != null) guard.dismissOverlay();
                try {
                    (guard == null ? app : guard).startActivity(streaming(app));
                } catch (RuntimeException blocked) {
                    // The notification opens the same pending request on restricted devices.
                }
            }
        }

        private void clearPending() {
            if (pending == null) return;
            ui.removeCallbacks(expirePending);
            pending = null;
            hasPending = false;
            updateNotification.accept(false);
        }

        @Override public JSONObject status() {
            StreamingActivity current = player;
            return current == null ? new JsonBody().put("state", hasPending ? "pending" : "waiting") : current.status();
        }

        private void advertise(ReceiverServer receiver) {
            NsdManager nsd = app.getSystemService(NsdManager.class);
            NsdServiceInfo info = new NsdServiceInfo();
            info.setServiceName("Switchboard-" + receiver.id.substring(0, 8));
            info.setServiceType("_switchboard._tcp.");
            info.setPort(ReceiverServer.PORT);
            info.setAttribute("id", receiver.id);
            info.setAttribute("protocol", "1");
            registration = new NsdManager.RegistrationListener() {
                @Override public void onServiceRegistered(NsdServiceInfo registered) {}
                @Override public void onRegistrationFailed(NsdServiceInfo failed, int error) {}
                @Override public void onServiceUnregistered(NsdServiceInfo unregistered) {}
                @Override public void onUnregistrationFailed(NsdServiceInfo failed, int error) {}
            };
            try {
                nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, registration);
            } catch (RuntimeException unavailable) {
                registration = null;
            }
        }

        void close() {
            ui.removeCallbacksAndMessages(null);
            if (registration != null) {
                try {
                    app.getSystemService(NsdManager.class).unregisterService(registration);
                } catch (RuntimeException ignored) {}
            }
            if (server != null) server.stop();
            server = null;
            player = null;
            pending = null;
            hasPending = false;
        }
    }
}
