package kbackup.android;

import kbackup.common.client.CancelToken;

/** Ensures only one backup/restore runs at a time on the device and lets the UI cancel it. */
public final class RunCoordinator {
    private static String currentJobId;
    private static CancelToken currentToken;
    private static boolean dryKnown, dryRun, currentRestore;

    private RunCoordinator() {}

    /** @return true if the caller now owns the slot and must call {@link #finish()}. */
    public static synchronized boolean tryStart(String jobId, CancelToken token) {
        if (currentJobId != null) return false;
        currentJobId = jobId;
        currentToken = token;
        dryKnown = false;
        dryRun = false;
        return true;
    }

    public static synchronized void finish() { currentJobId = null; currentToken = null; dryKnown = false; dryRun = false; }

    /** Called when the server announced the session mode (TargetSelected.dryRun). */
    public static synchronized void setDryRun(boolean dry) { dryKnown = true; dryRun = dry; }

    public static synchronized boolean isDryRunKnown() { return dryKnown; }

    /** True when the current run is a server dry run (only meaningful once {@link #isDryRunKnown()}). */
    public static synchronized boolean isDryRun() { return dryRun; }

    public static synchronized void setRestore(boolean restore) { currentRestore = restore; }

    public static synchronized boolean isRestore() { return currentRestore; }

    public static synchronized boolean isRunning() { return currentJobId != null; }

    public static synchronized String currentJobId() { return currentJobId; }

    public static synchronized void cancelCurrent() { if (currentToken != null) currentToken.cancel(); }
}
