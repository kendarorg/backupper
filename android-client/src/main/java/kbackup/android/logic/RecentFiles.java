package kbackup.android.logic;

import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Folder browser helpers: sub-folders and the most recent files of a directory. */
public final class RecentFiles {
    private RecentFiles() {}

    /** Up to n regular files directly in dir, newest modification time first. Never null. */
    public static List<File> topN(File dir, int n) {
        File[] all = dir.listFiles();
        if (all == null) return new ArrayList<>();
        List<File> files = new ArrayList<>();
        for (File f : all) if (f.isFile()) files.add(f);
        files.sort(Comparator.comparingLong(File::lastModified).reversed().thenComparing(File::getName));
        return new ArrayList<>(files.subList(0, Math.min(n, files.size())));
    }

    /** Sub-folders of dir sorted by name (case-insensitive); '.kbackup' is hidden. Never null. */
    public static List<File> folders(File dir) {
        File[] all = dir.listFiles();
        List<File> out = new ArrayList<>();
        if (all == null) return out;
        for (File f : all) if (f.isDirectory() && !f.getName().equals(".kbackup")) out.add(f);
        out.sort((a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        return out;
    }

    /** True if a '.kbackup' directory exists in source or (bounded depth) below it: such a job must be rejected. */
    public static boolean containsReserved(File source, int maxDepth) {
        File[] all = source.listFiles();
        if (all == null) return false;
        for (File f : all) {
            if (!f.isDirectory()) continue;
            if (f.getName().equals(".kbackup")) return true;
            if (maxDepth > 0 && containsReserved(f, maxDepth - 1)) return true;
        }
        return false;
    }

    public static String humanSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        String[] u = {"KB", "MB", "GB", "TB"};
        double v = bytes;
        int i = -1;
        do { v /= 1024; i++; } while (v >= 1024 && i < u.length - 1);
        return String.format(java.util.Locale.ROOT, "%.1f %s", v, u[i]);
    }
}
