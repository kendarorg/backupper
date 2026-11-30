package kbackup.common.client;

/**
 * Callbacks of a run. All methods have empty defaults. Calls may come from several worker threads;
 * implementations must be thread-safe and should return quickly (throttle UI updates yourself).
 */
public interface RunCallbacks {
    default void log(LogLevel level, String message) {}

    /** Called once right after the target was selected, with the server's dry-run flag (TargetSelected.dryRun). Dry run: label everything "DRY RUN". */
    default void sessionStarted(boolean dryRun) {}

    /** Overall progress; called often (per block). */
    default void progress(Progress p) {}

    /** Per-file result. status: UPLOADED, OVERWRITTEN, CONFLICT, SKIPPED, DELETED, FAILED, DOWNLOADED, RENAMED, COLLISION;
     * in dry run WOULD_UPLOAD, WOULD_OVERWRITE, WOULD_CONFLICT, WOULD_DOWNLOAD, WOULD_DELETE (and FAILED). */
    default void fileEvent(String path, String status, String message) {}

    /** Asked to confirm a risky step (mirror deletion guard override). Default: no. May block. */
    default boolean confirm(String question) { return false; }

    RunCallbacks NONE = new RunCallbacks() {};
}
