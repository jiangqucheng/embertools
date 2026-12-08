package x.y.z;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * After a boot, put back the settings a Fire OS update wipes (see Health), if
 * embertools granted the permission to. A service that is enabled but not yet
 * bound is left alone: at boot the system binds it on its own.
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        if (Health.a11yEnabled(context) && Health.assistantOk(context)) return;
        Health.repair(context, false);
    }
}
