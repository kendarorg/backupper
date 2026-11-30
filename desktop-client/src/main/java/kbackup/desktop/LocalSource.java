package kbackup.desktop;

import kbackup.common.client.BackupSource;
import kbackup.common.model.LocalFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** BackupSource over a local folder. Symlinks (and Windows junctions) are skipped and reported. */
public final class LocalSource implements BackupSource {
    private final Path root;

    public LocalSource(Path root) { this.root = root; }

    @Override public List<LocalFile> list(Consumer<String> warn) throws IOException {
        if (!Files.isDirectory(root)) throw new IOException("source folder missing or not a directory: " + root);
        if (!Files.isReadable(root)) throw new IOException("source folder not readable: " + root);
        List<LocalFile> out = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes a) {
                if (!dir.equals(root) && (a.isSymbolicLink() || a.isOther())) {
                    warn.accept("Skipping symlink/junction folder: " + rel(dir));
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path f, BasicFileAttributes a) {
                if (a.isSymbolicLink()) warn.accept("Skipping symlink: " + rel(f));
                else if (a.isRegularFile()) {
                    long mod = a.lastModifiedTime().toMillis();
                    long cre = Platform.LINUX ? mod : a.creationTime().toMillis();
                    out.add(new LocalFile(rel(f), a.size(), cre, mod));
                } else warn.accept("Skipping special file: " + rel(f));
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFileFailed(Path f, IOException e) throws IOException {
                if (f.equals(root)) throw e;
                warn.accept("Cannot read " + rel(f) + ": " + e);
                return FileVisitResult.CONTINUE;
            }
        });
        return out;
    }

    private String rel(Path p) { return root.relativize(p).toString().replace('\\', '/'); }

    @Override public InputStream open(String path) throws IOException {
        Path p = root.resolve(path).normalize();
        if (!p.startsWith(root.normalize())) throw new IOException("path escapes source: " + path);
        return Files.newInputStream(p);
    }
}
