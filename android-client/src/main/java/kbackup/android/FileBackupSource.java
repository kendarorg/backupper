package kbackup.android;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import kbackup.common.client.BackupSource;
import kbackup.common.model.LocalFile;

/** BackupSource over java.io.File (needs all-files access). */
public final class FileBackupSource implements BackupSource {
    private final File root;

    public FileBackupSource(File root) { this.root = root; }

    @Override public List<LocalFile> list(Consumer<String> warn) throws IOException {
        if (!root.isDirectory() || !root.canRead()) throw new IOException("Source folder missing or unreadable: " + root);
        List<LocalFile> out = new ArrayList<>();
        walk(root, "", out, warn);
        return out;
    }

    private void walk(File dir, String prefix, List<LocalFile> out, Consumer<String> warn) throws IOException {
        File[] children = dir.listFiles();
        // An unreadable directory must fail the listing: a partial list would make mirror delete files on the server.
        if (children == null) throw new IOException("Cannot read folder: " + dir);
        for (File f : children) {
            String rel = prefix + f.getName();
            if (Files.isSymbolicLink(f.toPath())) { warn.accept("Skipped symlink: " + rel); continue; }
            if (f.isDirectory()) walk(f, rel + "/", out, warn);
            else if (f.isFile()) {
                long m = f.lastModified();
                out.add(new LocalFile(rel, f.length(), m, m)); // no creation time on Android: created = modified
            }
        }
    }

    @Override public InputStream open(String path) throws IOException { return new FileInputStream(new File(root, path)); }
}
