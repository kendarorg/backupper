package kbackup.common.client;

import kbackup.common.model.LocalFile;

import java.io.IOException;
import java.io.OutputStream;
import java.util.List;

/**
 * Local destination of a restore. Paths are relative to the restore root, '/' separated, already sanitized.
 * Methods for different paths are called concurrently.
 */
public interface RestoreTarget {
    /** True if the file system distinguishes case (Linux). false for Windows/Mac defaults: collisions are reported. */
    boolean isCaseSensitive();

    /** True to sanitize forbidden characters (Windows). */
    boolean needsWindowsNames();

    /** Existing local files (used for mirror deletions). May be empty if the folder does not exist yet. */
    List<LocalFile> listExisting() throws IOException;

    /** Opens a temp file next to the final one (create parent folders). */
    OutputStream openTemp(String path) throws IOException;

    /** Renames the verified temp file over the final path and applies dates (modified always, created where supported). */
    void commit(String path, long createdMs, long modifiedMs) throws IOException;

    /** Deletes the temp file after a failed download. Must not throw if absent. */
    void discardTemp(String path);

    /** Mirror restore: moves a local file to the client's trash folder. */
    void moveToTrash(String path) throws IOException;
}
