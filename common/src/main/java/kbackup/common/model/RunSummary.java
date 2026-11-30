package kbackup.common.model;

/** Summary of a backup/restore run, sent to the server in the Finish message and returned to the caller. {@code dryRun}: the server ran the session in dry run, all counts are "would" counts. */
public record RunSummary(Outcome outcome, long startMs, long endMs, int uploaded, int overwritten, int conflicts,
                         int skipped, int deleted, int failed, long bytes, String message, boolean dryRun) {
    /** For restore: uploaded = downloaded files, overwritten = unused, conflicts = local case-collision reports. */
    public String toLine() {
        return (dryRun ? "DRY RUN, nothing was changed, counts are what WOULD happen: " : "") + outcome
                + ": new/downloaded=" + uploaded + " overwritten=" + overwritten + " conflicts=" + conflicts
                + " skipped=" + skipped + " deleted=" + deleted + " failed=" + failed + " bytes=" + bytes
                + (message == null || message.isEmpty() ? "" : " (" + message + ")");
    }
}
