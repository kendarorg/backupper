package kbackup.common.model;

/**
 * A file known to the server (inventory entry).
 *
 * @param path       path relative to the target root ('/', NFC)
 * @param sourcePath original path relative to the job's source folder; null for pre-existing files
 *                   (for standard/mirror targets it normally equals {@code path})
 * @param size       bytes
 * @param createdMs  creation time, epoch millis (equals modified where the source has none)
 * @param modifiedMs modification time, epoch millis
 */
public record FileEntry(String path, String sourcePath, long size, long createdMs, long modifiedMs) {
    /** Path of the file on the device after restore (source path if recorded, else relative path). */
    public String restorePath() {
        return (sourcePath == null || sourcePath.isEmpty()) ? path : sourcePath;
    }
}
