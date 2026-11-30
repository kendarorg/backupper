package kbackup.android;

import android.content.Context;
import kbackup.android.logic.JobConfig;
import kbackup.android.logic.MissedRunPolicy;
import kbackup.common.client.LogLevel;

/** Missed-run check (plan 12.3): run overdue jobs when conditions allow, notify when missed for too long. */
public final class MissedRunChecker {
    private MissedRunChecker() {}

    /** Call on app open, when charging starts, when Wi-Fi connects, and periodically. */
    public static void check(Context c) {
        long now = System.currentTimeMillis();
        MissedRunPolicy.Conditions cond = Device.conditions(c);
        boolean running = RunCoordinator.isRunning();
        for (JobConfig j : JobStore.all(c)) {
            switch (MissedRunPolicy.decide(j, now, cond, running)) {
                case RUN_NOW:
                    LocalLog.log(LogLevel.INFO, "Missed-run check: starting overdue job '" + j.name + "'");
                    Scheduler.runNow(c, j);
                    break;
                case NOTIFY_MISSED:
                    LocalLog.log(LogLevel.WARN, "Backup '" + j.name + "' missed (conditions not met)");
                    Notifier.alert(c, "missed-" + j.id, "Backup missed: " + j.name,
                            "'" + j.name + "' has not run for a long time because "
                                    + (j.requireWifi ? "no Wi-Fi " : "") + (j.requireWifi && j.requireCharging ? "/ " : "")
                                    + (j.requireCharging ? "no charger " : "") + "was available. Open the app to run it manually.");
                    JobStore.update(c, j.id, x -> x.lastMissedNotifiedMs = now);
                    break;
                default:
                    break;
            }
        }
    }
}
