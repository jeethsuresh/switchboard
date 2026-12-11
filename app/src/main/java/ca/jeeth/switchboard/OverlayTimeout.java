package ca.jeeth.switchboard;

import android.os.Handler;

/** Counts inactivity independently of the currently focused control. */
final class OverlayTimeout {
    private static final long IDLE_MS = 3000;
    private final Handler handler;
    private final Runnable dismiss;

    OverlayTimeout(Handler handler, Runnable dismiss) {
        this.handler = handler;
        this.dismiss = dismiss;
    }

    void reset() {
        cancel();
        handler.postDelayed(dismiss, IDLE_MS);
    }

    void cancel() {
        handler.removeCallbacks(dismiss);
    }
}
