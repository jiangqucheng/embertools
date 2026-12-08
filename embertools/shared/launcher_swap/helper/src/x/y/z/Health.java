package x.y.z;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;

/**
 * Are the two secure settings the redirect needs still in place? A Fire OS
 * update resets both:
 *   - enabled_accessibility_services must list RedirectService (and
 *     accessibility_enabled be 1), or nothing watches for the stock launcher;
 *   - voice_interaction_service must name AssistShimService, or the redirect
 *     waits out the ~5 s app-switch lock.
 *
 * embertools `apply` grants this app WRITE_SECURE_SETTINGS (pm grant over ADB),
 * so it can put them back itself: at boot (BootReceiver) and whenever the
 * picker opens. Without the grant the picker explains what to do instead.
 */
final class Health {
    static final String WRITE_SECURE_SETTINGS = "android.permission.WRITE_SECURE_SETTINGS";
    private static final String TAG = RedirectService.TAG;

    private Health() { }

    private static String a11y(Context c) {
        return new ComponentName(c, RedirectService.class).flattenToString();
    }

    private static String get(Context c, String key) {
        String v = Settings.Secure.getString(c.getContentResolver(), key);
        return v == null ? "" : v;
    }

    /** The enabled accessibility services, minus ours and the "com.invalid/x"
     *  placeholder embertools writes to make the system re-read the list. */
    private static List<String> otherServices(Context c) {
        ComponentName mine = new ComponentName(c, RedirectService.class);
        List<String> out = new ArrayList<String>();
        for (String s : get(c, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).split(":")) {
            ComponentName cn = ComponentName.unflattenFromString(s);
            if (cn == null || cn.equals(mine) || "com.invalid".equals(cn.getPackageName())) continue;
            out.add(s);
        }
        return out;
    }

    /** RedirectService is switched on in settings. */
    static boolean a11yEnabled(Context c) {
        if (!"1".equals(get(c, Settings.Secure.ACCESSIBILITY_ENABLED))) return false;
        ComponentName mine = new ComponentName(c, RedirectService.class);
        for (String s : get(c, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).split(":")) {
            if (mine.equals(ComponentName.unflattenFromString(s))) return true;
        }
        return false;
    }

    /** RedirectService is switched on and the system has bound it. */
    static boolean redirectOk(Context c) {
        return a11yEnabled(c) && RedirectService.isRunning();
    }

    /** This app holds the assistant role (the app-switch exemption). */
    static boolean assistantOk(Context c) {
        return new ComponentName(c, AssistShimService.class).equals(
                ComponentName.unflattenFromString(get(c, "voice_interaction_service")));
    }

    static boolean ok(Context c) {
        return redirectOk(c) && assistantOk(c);
    }

    static boolean canRepair(Context c) {
        return c.checkPermission(WRITE_SECURE_SETTINGS, Process.myPid(), Process.myUid())
                == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * Put back whatever is missing. Returns false without the permission.
     * With `rebind`, a service that is listed but not bound is taken off the
     * list and put back a second later, which makes the system bind it again
     * (the same toggle embertools does over ADB).
     */
    static boolean repair(Context c, boolean rebind) {
        if (!canRepair(c)) return false;
        try {
            final Context app = c.getApplicationContext();
            if (!assistantOk(app)) {
                put(app, "voice_interaction_service",
                        new ComponentName(app, AssistShimService.class).flattenToString());
                put(app, "voice_recognition_service",
                        new ComponentName(app, AssistRecognitionService.class).flattenToString());
                Log.i(TAG, "repaired the assistant role");
            }
            if (!a11yEnabled(app)) {
                enableA11y(app);
                Log.i(TAG, "repaired the accessibility service");
            } else if (rebind && !RedirectService.isRunning()) {
                put(app, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                        TextUtils.join(":", otherServices(app)));
                new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                    public void run() { enableA11y(app); }
                }, 1000);
                Log.i(TAG, "re-binding the accessibility service");
            }
            return true;
        } catch (SecurityException e) {
            Log.w(TAG, "repair refused", e);
            return false;
        }
    }

    private static void enableA11y(Context c) {
        List<String> list = otherServices(c);
        list.add(a11y(c));
        put(c, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, TextUtils.join(":", list));
        put(c, Settings.Secure.ACCESSIBILITY_ENABLED, "1");
    }

    private static void put(Context c, String key, String value) {
        Settings.Secure.putString(c.getContentResolver(), key, value);
    }
}
