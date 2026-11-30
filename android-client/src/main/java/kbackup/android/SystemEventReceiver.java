package kbackup.android;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Boot / app update: reschedule. Power connected: missed-run check (best effort; WorkManager triggers are the reliable path). */
public class SystemEventReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        String a = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(a) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) {
            Scheduler.scheduleAll(context);
        } else if (Intent.ACTION_POWER_CONNECTED.equals(a)) {
            MissedRunChecker.check(context);
        }
    }
}
