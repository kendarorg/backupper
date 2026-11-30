package kbackup.desktop;

import java.io.IOException;
import java.nio.file.*;

/** Checks that the drive holding a folder is present before a run (plan 12.2). */
public final class DriveCheck {
    private DriveCheck() {}

    /**
     * @param requireFolder true: the folder itself must exist (backup); false: only the drive/mount must (restore may create it)
     * @return null if OK, else a human readable reason
     */
    public static String check(Path folder, boolean requireFolder) {
        Path abs = folder.toAbsolutePath().normalize();
        Path root = abs.getRoot();
        if (Platform.WINDOWS && root != null && !Files.exists(root)) return "drive " + root + " is not present";
        Path mount = removableMountRoot(abs);
        if (mount != null) {
            if (!Files.isDirectory(mount)) return "drive " + mount + " is not mounted";
            try {
                Path parent = mount.getParent();
                if (parent != null && Files.getFileStore(mount).equals(Files.getFileStore(parent)))
                    return "drive " + mount + " is not mounted (mount point is empty)";
            } catch (IOException ignored) { }
        }
        if (requireFolder && !Files.isDirectory(abs)) return "source folder " + abs + " does not exist (drive missing?)";
        return null;
    }

    private static String user() { return System.getProperty("user.name", ""); }

    /** Mount point for paths under typical removable-media locations, else null. */
    static Path removableMountRoot(Path abs) {
        if (Platform.WINDOWS) return null;
        String s = abs.toString();
        int skip;
        if (s.startsWith("/Volumes/")) skip = 2;
        else if (s.startsWith("/run/media/")) skip = abs.getNameCount() > 2 && abs.getName(2).toString().equals(user()) ? 4 : 3;
        else if (s.startsWith("/media/")) skip = abs.getNameCount() > 1 && abs.getName(1).toString().equals(user()) ? 3 : 2;
        else return null;
        if (abs.getNameCount() < skip) return null;
        return abs.getRoot().resolve(abs.subpath(0, skip));
    }
}
