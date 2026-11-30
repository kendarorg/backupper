package kbackup.android.logic;

/** Translates a job into WorkManager parameters (kept free of Android types so it is unit-testable). */
public final class SchedulePlanner {
    public static final long MIN_PERIODIC_MINUTES = 15;

    /** Periodic work request description. */
    public static final class WorkPlan {
        public final String uniqueName;
        public final long repeatMinutes;
        public final boolean requireUnmetered;
        public final boolean requireCharging;
        WorkPlan(String n, long r, boolean u, boolean c) { uniqueName = n; repeatMinutes = r; requireUnmetered = u; requireCharging = c; }
    }

    private SchedulePlanner() {}

    public static String uniqueName(String jobId) { return "kbackup-job-" + jobId; }

    /** @return plan, or null when the job is disabled (the caller then cancels the unique work). */
    public static WorkPlan plan(JobConfig j) {
        if (!j.enabled) return null;
        long minutes = Math.max(MIN_PERIODIC_MINUTES, j.intervalMinutes);
        return new WorkPlan(uniqueName(j.id), minutes, j.requireWifi, j.requireCharging);
    }

    /** True when any enabled job needs the "charging started" trigger work. */
    public static boolean needsChargingTrigger(Iterable<JobConfig> jobs) {
        for (JobConfig j : jobs) if (j.enabled && j.requireCharging) return true;
        return false;
    }

    public static boolean needsWifiTrigger(Iterable<JobConfig> jobs) {
        for (JobConfig j : jobs) if (j.enabled && j.requireWifi) return true;
        return false;
    }
}
