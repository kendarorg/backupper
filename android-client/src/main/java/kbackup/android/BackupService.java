package kbackup.android;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;
import androidx.core.content.ContextCompat;
import kbackup.android.logic.JobConfig;
import kbackup.common.client.CancelToken;

/** Foreground service for manual backup and restore runs with a progress notification. */
public class BackupService extends Service {
    private static final String EXTRA_JOB = "jobId";
    private static final String EXTRA_RESTORE = "restore";
    private static final String EXTRA_OVERRIDE = "overrideGuard";

    private volatile CancelToken cancel;

    public static void start(Context c, String jobId, boolean restore, boolean overrideGuard) {
        Intent i = new Intent(c, BackupService.class).putExtra(EXTRA_JOB, jobId)
                .putExtra(EXTRA_RESTORE, restore).putExtra(EXTRA_OVERRIDE, overrideGuard);
        ContextCompat.startForegroundService(c, i);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        final String jobId = intent == null ? null : intent.getStringExtra(EXTRA_JOB);
        final boolean restore = intent != null && intent.getBooleanExtra(EXTRA_RESTORE, false);
        final boolean override = intent != null && intent.getBooleanExtra(EXTRA_OVERRIDE, false);
        JobConfig job = jobId == null ? null : JobStore.get(this, jobId);
        // startForeground must be called promptly after startForegroundService, even if we then stop at once
        startForeground(Notifier.ID_PROGRESS,
                Notifier.progress(this, job == null ? "Backup" : (restore ? "Restoring " : "Backing up ") + job.name, "Starting", -1),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        if (job == null) { stopSelf(startId); return START_NOT_STICKY; }
        final CancelToken token = new CancelToken();
        cancel = token;
        new Thread(() -> {
            try {
                JobExecutor.execute(getApplicationContext(), jobId, restore, override, token);
            } finally {
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf(startId);
            }
        }, "kbackup-run").start();
        return START_NOT_STICKY;
    }

    /** Android 15+: dataSync foreground services time out after ~6 h; stop gracefully by cancelling. */
    public void onTimeout(int startId, int fgsType) {
        CancelToken t = cancel;
        if (t != null) t.cancel();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
