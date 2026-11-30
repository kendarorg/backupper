package kbackup.android;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import kbackup.common.client.RestoreTarget;
import kbackup.common.model.LocalFile;
import kbackup.common.util.PathUtil;

/** RestoreTarget over java.io.File; mirror deletions go to a trash folder in the app's external files dir. */
public final class FileRestoreTarget implements RestoreTarget {
    static final String TMP_SUFFIX = ".kbtmp";
    static final long TRASH_KEEP_MS = 30L * 24 * 3600 * 1000;

    private final File root;
    private final File trashRoot;
    private final String trashStamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());

    public FileRestoreTarget(File root, File trashRoot) { this.root = root; this.trashRoot = trashRoot; }

    /** Android shared storage is case-insensitive (FUSE emulation): collisions are reported, not overwritten. */
    @Override public boolean isCaseSensitive() { return false; }

    /** The FUSE layer rejects names with  : " * ? < > |  so sanitise like Windows. */
    @Override public boolean needsWindowsNames() { return true; }

    private File resolve(String path) { return PathUtil.resolveInside(root.toPath(), path).toFile(); }

    @Override public List<LocalFile> listExisting() throws IOException {
        List<LocalFile> out = new ArrayList<>();
        if (root.isDirectory()) walk(root, "", out);
        return out;
    }

    private void walk(File dir, String prefix, List<LocalFile> out) throws IOException {
        File[] children = dir.listFiles();
        if (children == null) throw new IOException("Cannot read folder: " + dir);
        for (File f : children) {
            if (Files.isSymbolicLink(f.toPath())) continue;
            if (f.isDirectory()) walk(f, prefix + f.getName() + "/", out);
            else if (f.isFile() && !f.getName().endsWith(TMP_SUFFIX)) {
                long m = f.lastModified();
                out.add(new LocalFile(prefix + f.getName(), f.length(), m, m));
            }
        }
    }

    private File tempFor(File dest) { return new File(dest.getParentFile(), dest.getName() + TMP_SUFFIX); }

    private final java.util.concurrent.atomic.AtomicBoolean tempsCleaned = new java.util.concurrent.atomic.AtomicBoolean();

    /** Removes {@code .kbtmp} files left by a crashed earlier restore; runs once, before the first file is written (never in dry runs). */
    private static void cleanStaleTemps(File dir) {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            if (Files.isSymbolicLink(k.toPath())) continue;
            if (k.isDirectory()) cleanStaleTemps(k);
            else if (k.getName().endsWith(TMP_SUFFIX)) k.delete();
        }
    }

    @Override public OutputStream openTemp(String path) throws IOException {
        if (tempsCleaned.compareAndSet(false, true) && root.isDirectory()) cleanStaleTemps(root);
        File dest = resolve(path);
        File parent = dest.getParentFile();
        if (!parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) throw new IOException("Cannot create folder " + parent);
        return new FileOutputStream(tempFor(dest));
    }

    @Override public void commit(String path, long createdMs, long modifiedMs) throws IOException {
        File dest = resolve(path);
        File tmp = tempFor(dest);
        Files.move(tmp.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING);
        if (!dest.setLastModified(modifiedMs)) LocalLog.log(kbackup.common.client.LogLevel.WARN, "Could not set modification time: " + path);
        // creation time is not settable on Android
    }

    @Override public void discardTemp(String path) {
        try { tempFor(resolve(path)).delete(); } catch (RuntimeException ignored) { }
    }

    @Override public void moveToTrash(String path) throws IOException {
        File src = resolve(path);
        File dest = new File(new File(trashRoot, trashStamp), path);
        File parent = dest.getParentFile();
        if (!parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) throw new IOException("Cannot create trash folder " + parent);
        Files.move(src.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }

    /** Deletes trash batches older than 30 days. */
    public static void purgeTrash(File trashRoot) {
        File[] batches = trashRoot.listFiles();
        if (batches == null) return;
        long limit = System.currentTimeMillis() - TRASH_KEEP_MS;
        for (File b : batches) {
            if (b.lastModified() < limit) deleteRecursive(b);
        }
    }

    private static void deleteRecursive(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRecursive(k);
        f.delete();
    }
}
