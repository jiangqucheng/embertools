package x.y.z;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * The ongoing status-bar notification: "Home → <target>". Tapping it opens the
 * picker; its one action asks for the password and switches back to the
 * previous target, the way out if the current Home app misbehaves. A second
 * action turns "keep in front" on, or off behind the password (Targets.keepFront).
 */
final class StatusNotification {
    private static final String CHANNEL = "home_redirect";
    private static final int ID = 1;

    private StatusNotification() { }

    static void show(Context c) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;

        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL, c.getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
            b = new Notification.Builder(c, CHANNEL);
        } else {
            b = new Notification.Builder(c).setPriority(Notification.PRIORITY_LOW);
        }

        ComponentName cur = Targets.current(c);
        b.setSmallIcon(R.drawable.ic_home)
                .setContentTitle(c.getString(Targets.keepFront(c) ? R.string.notif_title_kept : R.string.notif_title,
                        Targets.label(c, cur)))
                .setContentText(c.getString(R.string.notif_text))
                .setOngoing(true)
                .setShowWhen(false)
                .setContentIntent(PendingIntent.getActivity(c, 0,
                        new Intent(c, PickerActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        PendingIntent.FLAG_UPDATE_CURRENT));

        ComponentName prev = Targets.previous(c);
        // The action opens the password prompt for that launcher (PickerActivity).
        // "previous" is never the stock launcher; see Targets.previous.
        if (prev != null && !prev.equals(cur) && !Targets.isStock(prev) && Targets.installed(c, prev)) {
            Intent sw = new Intent(c, PickerActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(PickerActivity.EXTRA_PICK, prev.flattenToString());
            b.addAction(new Notification.Action.Builder(0,
                    c.getString(R.string.notif_switch, Targets.label(c, prev)),
                    PendingIntent.getActivity(c, 1, sw, PendingIntent.FLAG_UPDATE_CURRENT)).build());
        }
        if (cur != null) {
            // "Keep in front": on at once, off behind the password (PickerActivity).
            boolean kept = Targets.keepFront(c);
            Intent keep = new Intent(c, PickerActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(PickerActivity.EXTRA_KEEP, !kept);
            b.addAction(new Notification.Action.Builder(0,
                    c.getString(kept ? R.string.notif_keep_off : R.string.notif_keep_on),
                    PendingIntent.getActivity(c, 2, keep, PendingIntent.FLAG_UPDATE_CURRENT)).build());
        }
        nm.notify(ID, b.build());
    }

    static void cancel(Context c) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(ID);
    }
}
