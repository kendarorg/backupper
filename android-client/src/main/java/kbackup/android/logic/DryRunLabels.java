package kbackup.android.logic;

import java.util.Locale;

/** Pure text helpers that make dry runs unmistakable in the UI, notifications and logs. */
public final class DryRunLabels {
    public static final String TAG = "DRY RUN";

    private DryRunLabels() {}

    /** Progress notification title, e.g. "DRY RUN - Backing up Photos". */
    public static String title(String base, boolean dry) { return dry ? TAG + " - " + base : base; }

    /** Progress notification text; says what a dry run does not do. */
    public static String progressText(String text, boolean restore, boolean dry) {
        if (!dry) return text;
        return text + " (" + TAG + ": " + (restore ? "nothing written to this phone" : "nothing stored on the server") + ")";
    }

    /** "WOULD_UPLOAD" -> "would upload"; live statuses are returned unchanged. */
    public static String status(String status) {
        if (status != null && status.startsWith("WOULD_")) return status.replace('_', ' ').toLowerCase(Locale.ROOT);
        return status;
    }

    /** True for the per-file statuses of a dry run (WOULD_*). */
    public static boolean isWould(String status) { return status != null && status.startsWith("WOULD_"); }

    /** Log line prefix: "[DRY RUN] " or "". */
    public static String logPrefix(boolean dry) { return dry ? "[" + TAG + "] " : ""; }

    /** Per-file log line, e.g. "[DRY RUN] would upload a/b.jpg: dry run: would upload". */
    public static String fileLine(String status, String path, String message, boolean dry) {
        return logPrefix(dry) + status(status) + " " + path + (message == null || message.isEmpty() ? "" : ": " + message);
    }

    /** Title of the run-result notification. */
    public static String resultTitle(boolean restore, String outcome, String jobName, boolean dry) {
        String what = restore ? "Restore" : "Backup";
        if (dry) {
            if ("FAILED".equals(outcome)) return TAG + ": " + what.toLowerCase(Locale.ROOT) + " check failed: " + jobName;
            if ("PARTIAL".equals(outcome)) return TAG + ": " + what.toLowerCase(Locale.ROOT) + " check incomplete: " + jobName;
            return TAG + " finished: " + jobName;
        }
        return what + ("FAILED".equals(outcome) ? " failed: " : " incomplete: ") + jobName;
    }

    /** Result text: the summary line plus an explicit "nothing was changed" note in dry run. */
    public static String resultText(String summaryLine, boolean restore, boolean dry) {
        if (!dry) return summaryLine;
        return summaryLine + (summaryLine.contains(TAG) ? "" : " " + TAG + ": "
                + (restore ? "nothing was written to this phone." : "nothing was stored on the server."));
    }

    /** Main-screen "Last run" detail, e.g. "DRY RUN SUCCESS". */
    public static String lastRun(String outcome, String message, boolean dry) {
        String o = (dry ? TAG + " " : "") + outcome;
        return o + (message == null || message.isEmpty() || "SUCCESS".equals(outcome) ? "" : " - " + message);
    }

    /** Main-screen state of the currently running job. */
    public static String runningState(boolean restore, boolean dryKnown, boolean dry) {
        String what = restore ? "Restoring" : "Backing up";
        if (!dryKnown) return what + "...";
        return dry ? TAG + ": " + what.toLowerCase(Locale.ROOT) + " (file data is checked but nothing is "
                + (restore ? "written" : "stored") + ")" : what + "...";
    }
}
