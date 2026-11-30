package kbackup.desktop;

import java.nio.file.Path;
import java.nio.file.Paths;

/** OS detection and per-OS locations. */
public final class Platform {
    private Platform() {}

    public static final String OS = System.getProperty("os.name", "").toLowerCase();
    public static final boolean WINDOWS = OS.contains("win");
    public static final boolean MAC = OS.contains("mac") || OS.contains("darwin");
    public static final boolean LINUX = !WINDOWS && !MAC;

    /** Data dir: -Dkbackup.data / KBACKUP_DATA, else per-OS default. Holds config, logs, trash. */
    public static Path dataDir() {
        String o = System.getProperty("kbackup.data", System.getenv("KBACKUP_DATA"));
        if (o != null && !o.isBlank()) return Paths.get(o);
        String home = System.getProperty("user.home");
        if (WINDOWS) {
            String ad = System.getenv("APPDATA");
            return Paths.get(ad != null ? ad : home, "KBackup");
        }
        if (MAC) return Paths.get(home, "Library", "Application Support", "KBackup");
        String xdg = System.getenv("XDG_CONFIG_HOME");
        return xdg != null && !xdg.isBlank() ? Paths.get(xdg, "kbackup") : Paths.get(home, ".config", "kbackup");
    }

    public static String hostName() {
        try { return java.net.InetAddress.getLocalHost().getHostName(); }
        catch (Exception e) {
            String h = System.getenv("HOSTNAME");
            return h != null ? h : System.getenv("COMPUTERNAME") != null ? System.getenv("COMPUTERNAME") : "desktop";
        }
    }
}
