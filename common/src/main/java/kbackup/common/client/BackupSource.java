package kbackup.common.client;

import kbackup.common.model.LocalFile;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.function.Consumer;

/** File-system abstraction of the device's source folder; implemented by desktop (java.nio) and Android (File/SAF). */
public interface BackupSource {
    /**
     * Lists ALL regular files below the source folder recursively. Symlinks must be skipped and reported to
     * {@code warn}. Paths are relative to the source folder, '/' separated. Throw IOException if the folder is
     * missing/unreadable (e.g. external drive absent). createdMs = modifiedMs where no creation time exists.
     */
    List<LocalFile> list(Consumer<String> warn) throws IOException;

    /** Opens a file for reading; path is exactly what {@link #list} returned. */
    InputStream open(String path) throws IOException;
}
