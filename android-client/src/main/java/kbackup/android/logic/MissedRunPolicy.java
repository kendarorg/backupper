package kbackup.android.logic;

/**
 * Decides, when the app is opened / charging starts / Wi-Fi connects, whether a job is overdue and should run now,
 * or whether the user must be told that a backup was missed for too long (plan 12.3).
 */
public final class MissedRunPolicy {
    public enum Decision { NONE, RUN_NOW, NOTIFY_MISSED }

    /** Current device conditions. */
    public static final class Conditions {
        public final boolean onWifi;
        public final boolean charging;
        public Conditions(boolean onWifi, boolean charging) { this.onWifi = onWifi; this.charging = charging; }
    }

    /** Minimum pause after an attempt before the check starts another one (avoids retry storms after failures). */
    public static final long MIN_RETRY_MS = 30 * 60_000L;
    /** Minimum grace after the due time before a "missed" notification. */
    public static final long MIN_GRACE_MS = 60 * 60_000L;

    private MissedRunPolicy() {}

    public static long dueAt(JobConfig j) {
        long base = j.lastSuccessMs > 0 ? j.lastSuccessMs : j.createdMs;
        return base + j.intervalMinutes * 60_000L;
    }

    /** Grace after due time: half the interval, at least one hour. */
    public static long graceMs(JobConfig j) {
        return Math.max(MIN_GRACE_MS, j.intervalMinutes * 60_000L / 2);
    }

    public static boolean conditionsMet(JobConfig j, Conditions c) {
        return (!j.requireWifi || c.onWifi) && (!j.requireCharging || c.charging);
    }

    public static Decision decide(JobConfig j, long nowMs, Conditions c, boolean runningNow) {
        if (!j.enabled || runningNow) return Decision.NONE;
        long due = dueAt(j);
        if (nowMs < due) return Decision.NONE;
        if (conditionsMet(j, c)) {
            if (j.lastAttemptMs > 0 && nowMs - j.lastAttemptMs < MIN_RETRY_MS) return Decision.NONE;
            return Decision.RUN_NOW;
        }
        boolean missedTooLong = nowMs >= due + graceMs(j);
        // notify once per missed period: not again until the next due time has passed
        if (missedTooLong && j.lastMissedNotifiedMs < due) return Decision.NOTIFY_MISSED;
        return Decision.NONE;
    }

    /**
     * Guard for the periodic WorkManager run: periodic work may fire shortly after a manual or catch-up run;
     * skip it when the last success is younger than half the interval.
     */
    public static boolean shouldRunPeriodic(JobConfig j, long nowMs) {
        if (!j.enabled) return false;
        return j.lastSuccessMs <= 0 || nowMs - j.lastSuccessMs >= j.intervalMinutes * 60_000L / 2;
    }
}
