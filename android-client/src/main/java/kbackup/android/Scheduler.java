package kbackup.android;

import android.content.Context;
import androidx.work.BackoffPolicy;
import androidx.work.Constraints;
import androidx.work.Data;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import java.util.List;
import java.util.concurrent.TimeUnit;
import kbackup.android.logic.JobConfig;
import kbackup.android.logic.SchedulePlanner;

/** WorkManager scheduling (plan 12.3): periodic job runs with Wi-Fi/charging constraints plus missed-run triggers. */
public final class Scheduler {
    static final String KEY_JOB = "jobId";
    private static final String UNIQUE_PERIODIC_CHECK = "kbackup-check-periodic";
    private static final String UNIQUE_TRIGGER_CHARGING = "kbackup-trigger-charging";
    private static final String UNIQUE_TRIGGER_WIFI = "kbackup-trigger-wifi";
    private static final long TRIGGER_DELAY_MINUTES = 30;

    private Scheduler() {}

    private static Constraints constraints(boolean unmetered, boolean charging) {
        return new Constraints.Builder()
                .setRequiredNetworkType(unmetered ? NetworkType.UNMETERED : NetworkType.CONNECTED)
                .setRequiresCharging(charging)
                .build();
    }

    /** (Re)schedules everything: all jobs, the periodic missed-run check and the charging/Wi-Fi triggers. */
    public static void scheduleAll(Context c) {
        List<JobConfig> jobs = JobStore.all(c);
        for (JobConfig j : jobs) apply(c, j);
        WorkManager wm = WorkManager.getInstance(c);
        wm.enqueueUniquePeriodicWork(UNIQUE_PERIODIC_CHECK, ExistingPeriodicWorkPolicy.KEEP,
                new PeriodicWorkRequest.Builder(MissedRunWorker.class, 60, TimeUnit.MINUTES).build());
        scheduleTriggers(c, jobs, ExistingWorkPolicy.KEEP);
    }

    /** Applies the job's schedule (cancels it when disabled). */
    public static void apply(Context c, JobConfig j) {
        WorkManager wm = WorkManager.getInstance(c);
        SchedulePlanner.WorkPlan p = SchedulePlanner.plan(j);
        if (p == null) { wm.cancelUniqueWork(SchedulePlanner.uniqueName(j.id)); return; }
        PeriodicWorkRequest req = new PeriodicWorkRequest.Builder(BackupWorker.class, p.repeatMinutes, TimeUnit.MINUTES)
                .setConstraints(constraints(p.requireUnmetered, p.requireCharging))
                .setInputData(new Data.Builder().putString(KEY_JOB, j.id).putBoolean(BackupWorker.KEY_PERIODIC, true).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
                .build();
        wm.enqueueUniquePeriodicWork(p.uniqueName, ExistingPeriodicWorkPolicy.UPDATE, req);
        scheduleTriggers(c, JobStore.all(c), ExistingWorkPolicy.KEEP);
    }

    public static void remove(Context c, String jobId) {
        WorkManager.getInstance(c).cancelUniqueWork(SchedulePlanner.uniqueName(jobId));
    }

    /**
     * One-time "condition became true" triggers: work that only becomes runnable when charging starts / an unmetered
     * network connects, then runs the missed-run check. The worker re-enqueues them (with a delay to avoid loops).
     */
    public static void scheduleTriggers(Context c, List<JobConfig> jobs, ExistingWorkPolicy policy) {
        WorkManager wm = WorkManager.getInstance(c);
        if (SchedulePlanner.needsChargingTrigger(jobs)) {
            wm.enqueueUniqueWork(UNIQUE_TRIGGER_CHARGING, policy, trigger(false, true));
        } else wm.cancelUniqueWork(UNIQUE_TRIGGER_CHARGING);
        if (SchedulePlanner.needsWifiTrigger(jobs)) {
            wm.enqueueUniqueWork(UNIQUE_TRIGGER_WIFI, policy, trigger(true, false));
        } else wm.cancelUniqueWork(UNIQUE_TRIGGER_WIFI);
    }

    private static OneTimeWorkRequest trigger(boolean unmetered, boolean charging) {
        return new OneTimeWorkRequest.Builder(MissedRunWorker.class)
                .setConstraints(constraints(unmetered, charging))
                .setInitialDelay(TRIGGER_DELAY_MINUTES, TimeUnit.MINUTES)
                .build();
    }

    /** Re-arms the triggers after one fired (called by MissedRunWorker). */
    static void rearmTriggers(Context c) {
        scheduleTriggers(c, JobStore.all(c), ExistingWorkPolicy.APPEND_OR_REPLACE);
    }

    /** Queues an immediate catch-up run (conditions were verified by the caller; constraints are kept as safety net). */
    public static void runNow(Context c, JobConfig j) {
        OneTimeWorkRequest req = new OneTimeWorkRequest.Builder(BackupWorker.class)
                .setConstraints(constraints(j.requireWifi, j.requireCharging))
                .setInputData(new Data.Builder().putString(KEY_JOB, j.id).build())
                .build();
        WorkManager.getInstance(c).enqueueUniqueWork("kbackup-catchup-" + j.id, ExistingWorkPolicy.KEEP, req);
    }
}
