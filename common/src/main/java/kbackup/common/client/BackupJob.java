package kbackup.common.client;

import kbackup.common.model.BackupType;

/**
 * @param targetName     server target name
 * @param type           backup type
 * @param forceDeletions mirror only: override the deletion guard (per-job setting or one-off forced run)
 */
public record BackupJob(String targetName, BackupType type, boolean forceDeletions) {
    public BackupJob(String targetName, BackupType type) { this(targetName, type, false); }
}
