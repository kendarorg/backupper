package kbackup.android.logic;

/** Limits notification updates and formats progress text. Thread-safe. */
public final class ProgressThrottle {
    private final long minIntervalMs;
    private long last = Long.MIN_VALUE;

    public ProgressThrottle(long minIntervalMs) { this.minIntervalMs = minIntervalMs; }

    public synchronized boolean shouldEmit(long nowMs) {
        if (last == Long.MIN_VALUE || nowMs - last >= minIntervalMs || nowMs < last) { last = nowMs; return true; }
        return false;
    }

    public static int percent(long done, long total) {
        if (total <= 0) return -1;
        return (int) Math.max(0, Math.min(100, done * 100 / total));
    }

    public static String text(String phase, int filesDone, int filesTotal, long bytesDone, long bytesTotal) {
        if ("transfer".equals(phase) && filesTotal > 0) {
            return filesDone + "/" + filesTotal + " files, " + RecentFiles.humanSize(bytesDone)
                    + (bytesTotal > 0 ? " of " + RecentFiles.humanSize(bytesTotal) : "");
        }
        switch (phase == null ? "" : phase) {
            case "connect": return "Connecting";
            case "scan": return "Scanning local files";
            case "inventory": return "Reading server inventory";
            case "compare": return "Comparing files";
            case "plan": return "Planning";
            case "delete": return "Processing deletions";
            case "finish": return "Finishing";
            default: return phase == null ? "" : phase;
        }
    }
}
