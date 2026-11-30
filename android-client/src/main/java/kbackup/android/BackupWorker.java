package kbackup.android;

import android.content.Context;
import android.content.pm.ServiceInfo;
import androidx.annotation.NonNull;
import androidx.work.ForegroundInfo;
import androidx.work.Worker;
import androidx.work.WorkerParameters;
import kbackup.android.logic.JobConfig;
import kbackup.android.logic.MissedRunPolicy;
import kbackup.common.client.CancelToken;
import kbackup.common.client.LogLevel;

/**
 * Scheduled backup. Runs inside WorkManager's foreground service (setForegroundAsync) so the run survives and shows
 * the progress notification; manual runs use {@link BackupService}.
 */
public class BackupWorker extends Worker {
    static final String KEY_PERIODIC = "periodic";
    private final CancelToken cancel = new CancelToken();

    public BackupWorker(@NonNull Context context, @NonNull WorkerParameters params) { super(context, params); }

    @NonNull @Override public Result doWork() {
        Context c = getApplicationContext();
        String id = getInputData().getString(Scheduler.KEY_JOB);
        JobConfig job = id == null ? null : JobStore.get(c, id);
        if (job == null || !job.enabled) return Result.success();
        if (getInputData().getBoolean(KEY_PERIODIC, false) && !MissedRunPolicy.shouldRunPeriodic(job, System.currentTimeMillis())) {
            return Result.success();
        }
        try {
            setForegroundAsync(new ForegroundInfo(Notifier.ID_PROGRESS,
                    Notifier.progress(c, "Backing up " + job.name, "Starting", -1),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)).get();
        } catch (Exception e) {
            LocalLog.log(LogLevel.WARN, "Could not enter foreground, running anyway: " + e);
        }
        JobExecutor.execute(c, id, false, false, cancel);
        return Result.success();
    }

    @Override public void onStopped() { cancel.cancel(); }
}
