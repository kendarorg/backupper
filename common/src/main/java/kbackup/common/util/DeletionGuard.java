package kbackup.common.util;

import kbackup.common.model.SessionSettings;

/** Mirror deletion guard (plan 5.3 and 9.4 step 5). */
public final class DeletionGuard {
    private DeletionGuard() {}

    /**
     * @param referenceEmpty true if the side that deletions are derived from is empty/unreadable
     *                       (backup: local source; restore: server inventory)
     * @param totalFiles     number of files on the side being deleted from (backup: target files; restore: local files)
     * @param deletions      planned deletions
     * @return null if allowed, else the reason the deletion step must be aborted
     */
    public static String check(boolean referenceEmpty, int totalFiles, int deletions, int percent, int minFiles) {
        if (deletions <= 0) return null;
        if (referenceEmpty) return "source is empty or unreadable; refusing to delete " + deletions + " files";
        if (totalFiles > 0 && deletions >= totalFiles) return "deleting all " + totalFiles + " files exceeds guard (never delete everything without override)";
        if ((long) deletions * 100 > (long) percent * totalFiles && deletions > minFiles)
            return "deleting " + deletions + " of " + totalFiles + " files exceeds guard (" + percent + "% and " + minFiles + " files)";
        return null;
    }

    public static String check(boolean referenceEmpty, int totalFiles, int deletions, SessionSettings s) {
        return check(referenceEmpty, totalFiles, deletions, s.mirrorGuardPercent(), s.mirrorGuardMinFiles());
    }
}
