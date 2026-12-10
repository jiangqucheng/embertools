package x.y.z;

import android.accessibilityservice.AccessibilityService;
import android.content.ComponentName;
import android.content.Context;
import android.os.Handler;
import android.os.Message;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Watches for a stock OEM launcher coming to the foreground and immediately
 * starts the chosen launcher instead (see Targets for where the choice lives).
 *
 * The redirect is only instant because this app also holds the voice-interaction
 * ("assistant") role -- that puts its uid in
 * ActivityManagerService.mAllowAppSwitchUids, exempting it from the ~5s
 * post-Home app-switch lock (AOSP APP_SWITCH_DELAY_TIME).  See AssistShimService.
 *
 * Three things bring the target back:
 *   - a window of the stock launcher comes to the front (the usual Home press);
 *   - the stock launcher is the active window and its content changes (it was
 *     already in front, so no new window appeared: e.g. Home pressed on it);
 *   - on connect, the stock launcher is the active window. The service also
 *     connects after this process was killed and restarted (low memory, a
 *     system_server restart), when the event that showed the stock launcher
 *     was missed.
 * With "keep in front" (Targets.keepFront) any other app counts like the stock
 * launcher, and a timer checks the active window every WATCH_MS as well.
 *
 * While connected it keeps an ongoing notification (StatusNotification) that
 * names the current target and opens the picker.
 */
public class RedirectService extends AccessibilityService implements Handler.Callback {

    static final String TAG = "HomeRedirect";

    static final int MSG_RETRY = 1, MSG_CHECK = 2, MSG_WATCH = 3;
    static final long[] RETRIES = { 60, 180, 400, 900 };

    /** Wait this long after connecting before looking at the active window. */
    static final long CONNECT_CHECK_MS = 400;
    /** At most one redirect per this long from content changes (they come in
     *  bursts) and from "keep in front". */
    static final long SLOW_TRIGGER_MS = 1000;
    /** How often "keep in front" checks the active window. */
    static final long WATCH_MS = 2000;

    /** Never pushed away by "keep in front": the notification shade and system
     *  dialogs, permission prompts, and (added in reload) this app, the target
     *  and the keyboards. */
    static final Set<String> ALWAYS_ALLOWED = new HashSet<String>(Arrays.asList(
            "android",
            "com.android.systemui",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller"
    ));

    private static RedirectService instance;

    private Handler handler;
    private ComponentName target;
    private boolean keepFront;
    private final Set<String> allowed = new HashSet<String>();
    private long lastLaunch = 0L;
    private int gen = 0;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        handler = new Handler(getMainLooper(), this);
        reload();
        Log.i(TAG, "connected target=" + target + " keepFront=" + keepFront);
        handler.sendMessageDelayed(handler.obtainMessage(MSG_CHECK, "connect"), CONNECT_CHECK_MS);
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        if (instance == this) instance = null;
        if (handler != null) handler.removeCallbacksAndMessages(null);
        StatusNotification.cancel(this);
        return super.onUnbind(intent);
    }

    /** Re-read the target and "keep in front", refresh the notification.
     *  Called after a switch. */
    void reload() {
        target = Targets.current(this);
        keepFront = Targets.keepFront(this) && target != null;
        allowed.clear();
        allowed.addAll(ALWAYS_ALLOWED);
        allowed.add(getPackageName());
        if (target != null) allowed.add(target.getPackageName());
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            for (InputMethodInfo im : imm.getEnabledInputMethodList()) allowed.add(im.getPackageName());
        }
        handler.removeMessages(MSG_WATCH);
        if (keepFront) handler.sendEmptyMessageDelayed(MSG_WATCH, WATCH_MS);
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

    /** Should a window of `pkg` in front be replaced by the target? */
    private boolean unwanted(String pkg) {
        if (pkg == null || target == null || pkg.equals(target.getPackageName())) return false;
        if (Targets.BLOCKED.contains(pkg)) return true;
        return keepFront && !allowed.contains(pkg);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || event.getPackageName() == null || handler == null) return;
        int type = event.getEventType();
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return;

        String pkg = event.getPackageName().toString();
        if (pkg.equals(getPackageName())) return;

        if (target != null && pkg.equals(target.getPackageName())) {
            if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                gen++;
                handler.removeMessages(MSG_RETRY);
            }
            return;
        }
        if (!unwanted(pkg)) return;

        if (!Targets.BLOCKED.contains(pkg)) {
            // "Keep in front", another app: look at the active window a moment
            // later, once it has settled (the event can come before it changes,
            // or from a window that does not take the front at all).
            if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                handler.removeMessages(MSG_CHECK);
                handler.sendMessageDelayed(handler.obtainMessage(MSG_CHECK, "keep in front"), 300);
            }
            return;
        }
        if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            // The stock launcher was already in front. Content changes come in
            // bursts: act at most once per SLOW_TRIGGER_MS, and only if it is
            // the active window.
            if (SystemClock.uptimeMillis() - lastLaunch < SLOW_TRIGGER_MS) return;
            if (!pkg.equals(activePackage())) return;
        }
        redirect();
    }

    /** Start the target now, and a few more times shortly after in case the
     *  stock launcher was still on its way to the front. */
    private void redirect() {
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

    /** The package of the window in front, or null if it can't be told. */
    private String activePackage() {
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) return null;
            CharSequence p = root.getPackageName();
            root.recycle();
            return p == null ? null : p.toString();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Redirect if the window in front is one that should not stay there. */
    private void checkFront(String why) {
        String front = activePackage();
        if (!unwanted(front)) return;
        Log.i(TAG, why + ": " + front + " in front, starting " + target);
        redirect();
    }

    private boolean screenOn() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        return pm == null || pm.isInteractive();
    }

    @Override
    public boolean handleMessage(Message msg) {
        switch (msg.what) {
            case MSG_RETRY:
                if (msg.arg1 == gen) launchTarget();
                break;
            case MSG_CHECK:
                checkFront(String.valueOf(msg.obj));
                break;
            case MSG_WATCH:
                if (keepFront && screenOn()
                        && SystemClock.uptimeMillis() - lastLaunch >= SLOW_TRIGGER_MS) {
                    checkFront("keep in front");
                }
                if (keepFront) handler.sendEmptyMessageDelayed(MSG_WATCH, WATCH_MS);
                break;
        }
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
