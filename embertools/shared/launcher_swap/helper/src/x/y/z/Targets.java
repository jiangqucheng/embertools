package x.y.z;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Where Home should go. The choice made on the tablet (picker / notification)
 * is kept in SharedPreferences; until one is made, the target embertools wrote
 * to TARGET_FILE over ADB is used.  "previous" is the target before the last
 * switch, offered in the notification as a one-tap way back.
 */
final class Targets {
    static final String TARGET_FILE = "/data/local/tmp/embertools_target";

    /** Stock launchers the redirect replaces; never offered as a target. */
    static final Set<String> BLOCKED = new HashSet<String>(Arrays.asList(
            "com.amazon.firelauncher",
            "com.amazon.tv.launcher",
            "com.android.launcher3"
    ));

    /** The stock Amazon launcher, offered in the picker behind Lock. When it is
     *  the target the redirect simply stands aside. */
    static final ComponentName FIRE =
            new ComponentName("com.amazon.firelauncher", "com.amazon.firelauncher.Launcher");

    private static final String PREFS = "targets";

    static boolean isStock(ComponentName cn) {
        return cn != null && BLOCKED.contains(cn.getPackageName());
    }

    private Targets() { }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** The current target, or null if none is configured anywhere. A target
     *  written to TARGET_FILE after the last on-tablet choice (embertools
     *  `apply` run again) wins over that choice. */
    static ComponentName current(Context c) {
        SharedPreferences p = prefs(c);
        ComponentName file = fromFile();
        String fileFlat = file == null ? "" : file.flattenToString();
        ComponentName cn = ComponentName.unflattenFromString(p.getString("current", ""));
        if (cn == null || !fileFlat.equals(p.getString("file_seen", ""))) {
            return file != null ? file : cn;
        }
        return cn;
    }

    /** Where to go back to from the current target: the last other launcher,
     *  or, while on the stock launcher, the one used before it. Never stock. */
    static ComponentName previous(Context c) {
        SharedPreferences p = prefs(c);
        String key = isStock(current(c)) ? "before_stock" : "previous";
        ComponentName cn = ComponentName.unflattenFromString(p.getString(key, ""));
        return cn != null ? cn : ComponentName.unflattenFromString(p.getString("previous", ""));
    }

    /** Make `cn` the target. A visit to the stock launcher does not replace
     *  "previous", so the way back to the other launcher stays offered. */
    static void set(Context c, ComponentName cn) {
        ComponentName old = current(c);
        ComponentName file = fromFile();
        SharedPreferences.Editor e = prefs(c).edit()
                .putString("current", cn.flattenToString())
                .putString("file_seen", file == null ? "" : file.flattenToString());
        if (old != null && !old.equals(cn) && !isStock(old)) {
            e.putString(isStock(cn) ? "before_stock" : "previous", old.flattenToString());
        }
        e.apply();
    }

    /** "Keep in front": while on, the redirect brings the target back whenever
     *  another app comes to the front, not only the stock launcher. Turning it
     *  off asks for the password (PickerActivity). Any later write of
     *  TARGET_FILE (embertools `apply`, even with the same target) turns it
     *  off, so ADB is a way out here too. */
    static boolean keepFront(Context c) {
        SharedPreferences p = prefs(c);
        return p.getBoolean("keep_front", false)
                && fileStamp().equals(p.getString("keep_front_file", ""));
    }

    static void setKeepFront(Context c, boolean on) {
        prefs(c).edit()
                .putBoolean("keep_front", on)
                .putString("keep_front_file", fileStamp())
                .apply();
    }

    /** TARGET_FILE's target and time of last write. */
    private static String fileStamp() {
        ComponentName file = fromFile();
        return (file == null ? "" : file.flattenToString())
                + "@" + new File(TARGET_FILE).lastModified();
    }

    private static ComponentName fromFile() {
        try {
            File f = new File(TARGET_FILE);
            if (!f.canRead()) return null;
            BufferedReader r = new BufferedReader(new FileReader(f));
            String p = r.readLine();
            String a = r.readLine();
            r.close();
            if (p == null || a == null || p.trim().isEmpty() || a.trim().isEmpty()) return null;
            return new ComponentName(p.trim(), a.trim());
        } catch (Exception e) {
            return null;
        }
    }

    /** Apps that registered a Home screen, minus the stock ones and this app. */
    static List<ResolveInfo> homeApps(Context c) {
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        List<ResolveInfo> out = new ArrayList<ResolveInfo>();
        for (ResolveInfo ri : c.getPackageManager().queryIntentActivities(home, 0)) {
            String pkg = ri.activityInfo.packageName;
            if (BLOCKED.contains(pkg) || pkg.equals(c.getPackageName())) continue;
            if (pkg.equals("com.android.settings")) continue;   // FallbackHome
            out.add(ri);
        }
        return out;
    }

    static String label(Context c, ComponentName cn) {
        if (cn == null) return "?";
        if (isStock(cn)) return c.getString(R.string.fire_label);
        PackageManager pm = c.getPackageManager();
        try {
            return pm.getApplicationLabel(pm.getApplicationInfo(cn.getPackageName(), 0)).toString();
        } catch (PackageManager.NameNotFoundException e) {
            return cn.getPackageName();
        }
    }

    static boolean installed(Context c, ComponentName cn) {
        try {
            c.getPackageManager().getActivityInfo(cn, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    /** Start `cn` as a Home screen. Returns false if it could not be started. */
    static boolean launch(Context c, ComponentName cn) {
        if (cn == null) return false;
        try {
            Intent i = new Intent(Intent.ACTION_MAIN);
            i.addCategory(Intent.CATEGORY_HOME);
            i.setComponent(cn);
            i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            c.startActivity(i);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
