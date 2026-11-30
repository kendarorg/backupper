package kbackup.android;

import android.content.Context;
import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;
import kbackup.android.logic.DryRunLabels;
import kbackup.android.logic.JobConfig;
import kbackup.android.logic.ProgressThrottle;
import kbackup.common.client.BackupJob;
import kbackup.common.client.BackupRunner;
import kbackup.common.client.CancelToken;
import kbackup.common.client.ClientConfig;
import kbackup.common.client.LogLevel;
import kbackup.common.client.Progress;
import kbackup.common.client.RestoreJob;
import kbackup.common.client.RestoreRunner;
import kbackup.common.client.RunCallbacks;
import kbackup.common.model.BackupType;
import kbackup.common.model.Outcome;
import kbackup.common.model.RunSummary;

/** Runs one backup or restore (blocking), shared by the foreground service and the WorkManager worker. */
public final class JobExecutor {
    private JobExecutor() {}

    /**
     * @return the summary, or null if another run is already active (nothing was done).
     */
    public static RunSummary execute(Context ctx, String jobId, boolean restore, boolean overrideGuard, CancelToken cancel) {
        Context app = ctx.getApplicationContext();
        JobConfig job = JobStore.get(app, jobId);
        if (job == null) return null;
        if (!RunCoordinator.tryStart(jobId, cancel)) {
            LocalLog.log(LogLevel.INFO, "Run of '" + job.name + "' skipped: another run is active");
            return null;
        }
        RunCoordinator.setRestore(restore);
        long start = System.currentTimeMillis();
        String title = (restore ? "Restoring " : "Backing up ") + job.name;
        RunSummary summary;
        try {
            LocalLog.log(LogLevel.INFO, title + " (target " + job.targetName + ", " + job.type + ")");
            summary = precheck(app, job, start);
            if (summary == null) summary = runIt(app, job, restore, overrideGuard, cancel, title);
        } catch (RuntimeException e) {
            LocalLog.log(LogLevel.ERROR, "Unexpected error: " + e);
            summary = failed(start, "Unexpected error: " + e);
        } finally {
            RunCoordinator.finish();
        }
        finish(app, job, restore, summary, start);
        return summary;
    }

    private static RunSummary precheck(Context app, JobConfig job, long start) {
        Settings s = new Settings(app);
        if (!s.isConfigured()) return failed(start, "Server settings are missing");
        if (!Device.hasAllFilesAccess()) return failed(start, "All files access permission is not granted");
        File src = new File(job.sourcePath);
        if (!src.isDirectory() || !src.canRead()) return failed(start, "Source folder not available: " + job.sourcePath);
        return null;
    }

    private static RunSummary runIt(Context app, JobConfig job, boolean restore, boolean overrideGuard,
                                    CancelToken cancel, String title) {
        ClientConfig cfg = new Settings(app).toClientConfig();
        BackupType type = BackupType.valueOf(job.type);
        final ProgressThrottle throttle = new ProgressThrottle(1000);
        final AtomicBoolean dry = new AtomicBoolean();
        RunCallbacks cb = new RunCallbacks() {
            @Override public void sessionStarted(boolean dryRun) {
                dry.set(dryRun);
                RunCoordinator.setDryRun(dryRun);
                if (dryRun) {
                    try { Notifier.updateProgress(app, DryRunLabels.title(title, true), DryRunLabels.progressText("Starting", restore, true), -1); }
                    catch (SecurityException ignored) { }
                }
            }
            @Override public void log(LogLevel level, String message) { LocalLog.log(level, DryRunLabels.logPrefix(dry.get()) + message); }
            @Override public void progress(Progress p) {
                if (!throttle.shouldEmit(System.currentTimeMillis())) return;
                int pct = ProgressThrottle.percent(p.bytesDone() > 0 && p.bytesTotal() > 0 ? p.bytesDone() : p.filesDone(),
                        p.bytesDone() > 0 && p.bytesTotal() > 0 ? p.bytesTotal() : p.filesTotal());
                String text = ProgressThrottle.text(p.phase(), p.filesDone(), p.filesTotal(), p.bytesDone(), p.bytesTotal());
                try { Notifier.updateProgress(app, DryRunLabels.title(title, dry.get()), DryRunLabels.progressText(text, restore, dry.get()), pct); } catch (SecurityException ignored) { }
            }
            @Override public void fileEvent(String path, String status, String message) {
                boolean important = "FAILED".equals(status) || "COLLISION".equals(status) || "RENAMED".equals(status);
                if (important) {
                    LocalLog.log("FAILED".equals(status) ? LogLevel.ERROR : LogLevel.WARN, DryRunLabels.fileLine(status, path, message, dry.get()));
                } else if ("WOULD_CONFLICT".equals(status)) {
                    LocalLog.log(LogLevel.WARN, DryRunLabels.fileLine(status, path, message, true));
                }
            }
            @Override public boolean confirm(String question) {
                // Never answered interactively from a service; the user pre-confirms via the restore dialog.
                LocalLog.log(LogLevel.WARN, "Confirmation required, answered no: " + question);
                return false;
            }
        };
        if (restore) {
            File trash = trashDir(app);
            FileRestoreTarget.purgeTrash(trash);
            return RestoreRunner.run(cfg, new RestoreJob(job.targetName, type, overrideGuard),
                    new FileRestoreTarget(new File(job.sourcePath), trash), cb, cancel);
        }
        return BackupRunner.run(cfg, new BackupJob(job.targetName, type, job.forceDeletions),
                new FileBackupSource(new File(job.sourcePath)), cb, cancel);
    }

    static File trashDir(Context app) {
        File ext = app.getExternalFilesDir(null);
        return new File(ext != null ? ext : app.getFilesDir(), "trash");
    }

    private static RunSummary failed(long start, String msg) {
        LocalLog.log(LogLevel.ERROR, msg);
        return new RunSummary(Outcome.FAILED, start, System.currentTimeMillis(), 0, 0, 0, 0, 0, 0, 0, msg, false);
    }

    private static void finish(Context app, JobConfig job, boolean restore, RunSummary s, long start) {
        LocalLog.log(LogLevel.INFO, DryRunLabels.logPrefix(s.dryRun()) + "Finished '" + job.name + "': " + s.toLine());
        LocalLog.runSummary(job.name, restore, s);
        long now = System.currentTimeMillis();
        if (!restore) {
            JobStore.update(app, job.id, j -> {
                j.lastAttemptMs = now;
                j.lastOutcome = s.outcome().name();
                j.lastMessage = s.message() == null ? "" : s.message();
                j.lastDryRun = s.dryRun();
                if (s.outcome() == Outcome.SUCCESS) j.lastSuccessMs = now;
            });
        }
        if (s.dryRun()) { // a dry run always reports, clearly labelled
            Notifier.alert(app, "dry-" + job.id, DryRunLabels.resultTitle(restore, s.outcome().name(), job.name, true),
                    DryRunLabels.resultText(s.toLine(), restore, true));
        } else if (s.outcome() == Outcome.FAILED || s.outcome() == Outcome.PARTIAL) {
            Notifier.alert(app, "fail-" + job.id, DryRunLabels.resultTitle(restore, s.outcome().name(), job.name, false), s.toLine());
        }
    }
}
