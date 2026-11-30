package kbackup.desktop;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.stream.Stream;

/** Trash folder in the data dir for mirror-restore deletions; run folders older than the retention are purged. */
public final class Trash {
    public static final int RETENTION_DAYS = 30;
    private final Path dir;

    public Trash(Path dir) { this.dir = dir; }

    public Path newRunDir() {
        return dir.resolve(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")));
    }

    /** Deletes run folders whose last modification is older than {@code days}. Returns number removed. */
    public int purge(int days, long nowMs) {
        if (!Files.isDirectory(dir)) return 0;
        long limit = nowMs - days * 86_400_000L;
        int n = 0;
        try (Stream<Path> s = Files.list(dir)) {
            for (Path p : (Iterable<Path>) s::iterator) {
                try {
                    if (Files.getLastModifiedTime(p, LinkOption.NOFOLLOW_LINKS).toMillis() < limit) { deleteTree(p); n++; }
                } catch (IOException ignored) { }
            }
        } catch (IOException ignored) { }
        return n;
    }

    static void deleteTree(Path p) throws IOException {
        Files.walkFileTree(p, new SimpleFileVisitor<>() {
            @Override public FileVisitResult visitFile(Path f, BasicFileAttributes a) throws IOException { Files.delete(f); return FileVisitResult.CONTINUE; }
            @Override public FileVisitResult postVisitDirectory(Path d, IOException e) throws IOException { Files.delete(d); return FileVisitResult.CONTINUE; }
        });
    }
}
