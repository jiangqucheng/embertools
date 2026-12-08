package x.y.z;

import android.accessibilityservice.AccessibilityService;
import android.content.ComponentName;
import android.os.Handler;
import android.os.Message;
import android.os.SystemClock;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;

/**
 * Watches for a stock OEM launcher coming to the foreground and immediately
 * starts the chosen launcher instead (see Targets for where the choice lives).
 *
 * The redirect is only instant because this app also holds the voice-interaction
 * ("assistant") role -- that puts its uid in
 * ActivityManagerService.mAllowAppSwitchUids, exempting it from the ~5s
 * post-Home app-switch lock (AOSP APP_SWITCH_DELAY_TIME).  See AssistShimService.
 *
 * While connected it keeps an ongoing notification (StatusNotification) that
 * names the current target and opens the picker.
 */
public class RedirectService extends AccessibilityService implements Handler.Callback {

    static final String TAG = "HomeRedirect";

    static final int MSG_RETRY = 1;
    static final long[] RETRIES = { 60, 180, 400, 900 };

    /** The service also reconnects whenever accessibility is re-bound (e.g. a
     *  uiautomator run); only nudge to the target on a connect this soon after
     *  boot, when the stock launcher is the screen that is showing. */
    static final long BOOT_NUDGE_WINDOW_MS = 3 * 60 * 1000;

    private static RedirectService instance;

    private Handler handler;
    private ComponentName target;
    private long lastLaunch = 0L;
    private int gen = 0;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        handler = new Handler(getMainLooper(), this);
        reload();
        Log.i(TAG, "connected target=" + target);
        if (SystemClock.elapsedRealtime() < BOOT_NUDGE_WINDOW_MS) {
            // Cold boot: the OEM launcher may already be in front before we bound
            // (no window event to react to), so nudge once now.
            handler.sendMessageDelayed(handler.obtainMessage(MSG_RETRY, gen, 0), 400);
        }
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        if (instance == this) instance = null;
        StatusNotification.cancel(this);
        return super.onUnbind(intent);
    }

    /** Re-read the target and refresh the notification. Called after a switch. */
    void reload() {
        target = Targets.current(this);
        StatusNotification.show(this);
    }

    /** The system has bound the service (it runs in this app's process). */
    static boolean isRunning() {
        return instance != null;
    }

    /** Tell a running service that the target changed (no-op if not running). */
    static void targetChanged() {
        RedirectService s = instance;
        if (s != null) s.reload();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || event.getPackageName() == null) return;
        if (event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;

        String pkg = event.getPackageName().toString();
        if (pkg.equals(getPackageName())) return;

        if (target != null && pkg.equals(target.getPackageName())) {
            gen++;
            handler.removeMessages(MSG_RETRY);
            return;
        }
        if (!Targets.BLOCKED.contains(pkg)) return;

        long now = SystemClock.uptimeMillis();
        if (now - lastLaunch < 40) return;
        lastLaunch = now;

        final int myGen = ++gen;
        launchTarget();
        handler.removeMessages(MSG_RETRY);
        for (long d : RETRIES) {
            handler.sendMessageDelayed(handler.obtainMessage(MSG_RETRY, myGen, 0), d);
        }
    }

    @Override
    public boolean handleMessage(Message msg) {
        if (msg.what == MSG_RETRY && msg.arg1 == gen) launchTarget();
        return true;
    }

    private void launchTarget() {
        if (Targets.launch(this, target)) return;
        // Target missing (uninstalled?) or refusing to start: fall back to the
        // previous choice rather than leaving the user on the stock launcher.
        ComponentName prev = Targets.previous(this);
        Log.w(TAG, "could not start " + target + ", trying " + prev);
        if (prev != null && Targets.installed(this, prev)) Targets.launch(this, prev);
    }

    @Override
    public void onInterrupt() { }
}
