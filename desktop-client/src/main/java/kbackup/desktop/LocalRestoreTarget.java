package kbackup.desktop;

import kbackup.common.client.RestoreTarget;
import kbackup.common.model.LocalFile;
import kbackup.common.util.PathUtil;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;

/** RestoreTarget on the local file system; mirror deletions go to {@code trashDir/<stamp>/...}. */
public final class LocalRestoreTarget implements RestoreTarget {
    static final String TMP_SUFFIX = ".kbtmp";
    private final Path root;
    private final Path trashRun;
    private final boolean caseSensitive;
    private final boolean windowsNames;
    private final java.util.concurrent.atomic.AtomicBoolean tempsCleaned = new java.util.concurrent.atomic.AtomicBoolean();

    public LocalRestoreTarget(Path root, Path trashRun) {
        this(root, trashRun, Platform.LINUX, Platform.WINDOWS);
    }

    public LocalRestoreTarget(Path root, Path trashRun, boolean caseSensitive, boolean windowsNames) {
        this.root = root;
        this.trashRun = trashRun;
        this.caseSensitive = caseSensitive;
        this.windowsNames = windowsNames;
    }

    @Override public boolean isCaseSensitive() { return caseSensitive; }
    @Override public boolean needsWindowsNames() { return windowsNames; }

    @Override public List<LocalFile> listExisting() throws IOException {
        List<LocalFile> out = new ArrayList<>();
        if (!Files.isDirectory(root)) return out;
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override public FileVisitResult visitFile(Path f, BasicFileAttributes a) {
                if (a.isRegularFile() && !f.getFileName().toString().endsWith(TMP_SUFFIX)) {
                    long m = a.lastModifiedTime().toMillis();
                    out.add(new LocalFile(root.relativize(f).toString().replace('\\', '/'), a.size(),
                            Platform.LINUX ? m : a.creationTime().toMillis(), m));
                }
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFileFailed(Path f, IOException e) { return FileVisitResult.CONTINUE; }
        });
        return out;
    }

    private Path resolve(String rel) throws IOException {
        Files.createDirectories(root);
        return PathUtil.resolveInside(root, rel);
    }

    private Path tmpOf(Path fin) { return fin.resolveSibling(fin.getFileName() + TMP_SUFFIX); }

    /** Removes {@code .kbtmp} files left by a crashed earlier restore; runs once, before the first file is written (never in dry runs). */
    private void cleanStaleTemps() {
        if (!Files.isDirectory(root)) return;
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override public FileVisitResult visitFile(Path f, BasicFileAttributes a) {
                    if (a.isRegularFile() && f.getFileName().toString().endsWith(TMP_SUFFIX)) { try { Files.deleteIfExists(f); } catch (IOException ignored) { } }
                    return FileVisitResult.CONTINUE;
                }
                @Override public FileVisitResult visitFileFailed(Path f, IOException e) { return FileVisitResult.CONTINUE; }
            });
        } catch (IOException ignored) { }
    }

    @Override public OutputStream openTemp(String path) throws IOException {
        if (tempsCleaned.compareAndSet(false, true)) cleanStaleTemps();
        Path fin = resolve(path);
        Files.createDirectories(fin.getParent());
        return Files.newOutputStream(tmpOf(fin));
    }

    @Override public void commit(String path, long createdMs, long modifiedMs) throws IOException {
        Path fin = resolve(path);
        Path tmp = tmpOf(fin);
        try { Files.move(tmp, fin, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
        catch (AtomicMoveNotSupportedException e) { Files.move(tmp, fin, StandardCopyOption.REPLACE_EXISTING); }
        BasicFileAttributeView v = Files.getFileAttributeView(fin, BasicFileAttributeView.class);
        FileTime mod = FileTime.fromMillis(modifiedMs);
        // creation time only where the OS has/sets one (Windows, Mac)
        FileTime cre = (Platform.WINDOWS || Platform.MAC) ? FileTime.fromMillis(createdMs) : null;
        v.setTimes(mod, null, cre);
    }

    @Override public void discardTemp(String path) {
        try { Files.deleteIfExists(tmpOf(resolve(path))); } catch (Exception ignored) { }
    }

    @Override public void moveToTrash(String path) throws IOException {
        Path src = resolve(path);
        Path dst = trashRun.resolve(path);
        Files.createDirectories(dst.getParent());
        int n = 1;
        while (Files.exists(dst, LinkOption.NOFOLLOW_LINKS)) dst = trashRun.resolve(path + "." + n++);
        try { Files.move(src, dst); }
        catch (IOException e) { // cross-device
            Files.copy(src, dst, StandardCopyOption.COPY_ATTRIBUTES);
            Files.delete(src);
        }
    }
}
