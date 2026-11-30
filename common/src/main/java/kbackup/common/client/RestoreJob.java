package kbackup.common.client;

import kbackup.common.model.BackupType;

/**
 * @param targetName       server target name
 * @param type             type of the target's backup (mirror enables local deletions after restore)
 * @param overrideGuard    mirror only: pre-confirmed override of the deletion guard (otherwise RunCallbacks.confirm is asked)
 */
public record RestoreJob(String targetName, BackupType type, boolean overrideGuard) {
    public RestoreJob(String targetName, BackupType type) { this(targetName, type, false); }
}
