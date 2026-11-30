package kbackup.common.util;

import kbackup.common.model.Action;
import kbackup.common.model.FileEntry;

/** Change detection rules of plan section 7 (first match wins, times within 2 s are equal). */
public final class FileComparator {
    public static final long TOLERANCE_MS = 2000;

    private FileComparator() {}

    /** @param target the matched target entry or null if not present */
    public static Action compare(long sourceSize, long sourceModifiedMs, FileEntry target) {
        if (target == null) return Action.UPLOAD;
        boolean sizeDiffers = sourceSize != target.size();
        boolean targetNewer = target.modifiedMs() - sourceModifiedMs > TOLERANCE_MS;
        boolean sourceNewer = sourceModifiedMs - target.modifiedMs() > TOLERANCE_MS;
        if (targetNewer && sizeDiffers) return Action.CONFLICT;
        if (sizeDiffers || sourceNewer) return Action.OVERWRITE;
        return Action.SKIP;
    }
}
