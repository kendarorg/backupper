package kbackup.desktop;

import kbackup.common.client.LogLevel;

import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.*;

/** Starts due jobs (also catches up runs missed while the machine was off) and purges the trash daily. */
public final class Scheduler {
    private final AppConfig config;
    private final RunManager runs;
    private final LocalLog log;
    private final Trash trash;
    private final ScheduledExecutorService ex = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "kbackup-scheduler");
        t.setDaemon(true);
        return t;
    });
    private long lastPurge;
    long retryAfterSkipMs = 15 * 60_000L;

    public Scheduler(AppConfig config, RunManager runs, LocalLog log, Trash trash) {
        this.config = config; this.runs = runs; this.log = log; this.trash = trash;
    }

    public void start(long initialDelayMs, long periodMs) {
        ex.scheduleWithFixedDelay(() -> {
            try { tick(System.currentTimeMillis()); } catch (Throwable t) { log.log(LogLevel.ERROR, null, "Scheduler error: " + t); }
        }, initialDelayMs, periodMs, TimeUnit.MILLISECONDS);
    }

    public void stop() { ex.shutdownNow(); }

    /** One scheduling pass (package-visible for tests). */
    public void tick(long now) {
        if (now - lastPurge > 86_400_000L) {
            lastPurge = now;
            int n = trash.purge(Trash.RETENTION_DAYS, now);
            if (n > 0) log.log(LogLevel.INFO, null, "Purged " + n + " trash folder(s) older than " + Trash.RETENTION_DAYS + " days");
        }
        List<JobConfig> jobs;
        synchronized (config) { jobs = new ArrayList<>(config.jobs); }
        for (JobConfig j : jobs) {
            if (!j.enabled || j.schedule.mode.equals("manual") || runs.isRunning(j.id)) continue;
            Long sk = runs.skippedAt.get(j.id);
            if (sk != null && now - sk < retryAfterSkipMs) continue;
            long last = Math.max(j.lastStartMs, j.createdMs);
            if (j.schedule.nextDue(last, ZoneId.systemDefault()) > now) continue;
            log.log(LogLevel.INFO, j.id, "Scheduled run due for '" + j.name + "'");
            runs.startBackup(j, false);
        }
    }
}
