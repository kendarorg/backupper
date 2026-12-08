package kbackup.server.service;

import kbackup.common.model.BackupType;
import kbackup.common.util.PathUtil;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Index scan: indexes existing target content into the DB (plan 4). */
@Service
public class IndexService {
    public record ScanStatus(boolean running, long startedMs, long endedMs, int scanned, int added, int removed, int updated, String error) {}

    private final InventoryStore files;
    private final TargetService targets;
    private final RunService runs;
    private final LockManager locks;
    private final LogService log;
    private SettingsService settings;
    private final ExecutorService exec = Executors.newCachedThreadPool(r -> { Thread t = new Thread(r, "index-scan"); t.setDaemon(true); return t; });
    private final Map<Long, ScanStatus> status = new ConcurrentHashMap<>();

    public IndexService(InventoryStore files, TargetService targets, RunService runs, LockManager locks, LogService log) {
        this.files = files;
        this.targets = targets;
        this.runs = runs;
        this.locks = locks;
        this.log = log;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public void setSettings(@org.springframework.context.annotation.Lazy SettingsService settings) { this.settings = settings; }

    private static boolean isNum(String s, int len, int min, int max) {
        if (s.length() != len) return false;
        for (int i = 0; i < len; i++) if (s.charAt(i) < '0' || s.charAt(i) > '9') return false;
        int v = Integer.parseInt(s);
        return v >= min && v <= max;
    }

    /**
     * Date Ordered: path minus the leading date folders (as many as the year/month/day settings enable, only those that look like dates).
     * "2026/11/05/DCIM/IMG_1.jpg" becomes "DCIM/IMG_1.jpg". The file name itself is never stripped.
     */
    public static String stripDateFolders(kbackup.common.model.DateGrouping g, String path) {
        String[] seg = path.split("/");
        int i = 0;
        if (g.year() && i < seg.length - 1) { if (!isNum(seg[i], 4, 1, 9999)) return path; i++; }
        if (g.month() && i < seg.length - 1) { if (!isNum(seg[i], 2, 1, 12)) return stripped(seg, i); i++; }
        if (g.day() && i < seg.length - 1) { if (!isNum(seg[i], 2, 1, 31)) return stripped(seg, i); i++; }
        return stripped(seg, i);
    }

    private static String stripped(String[] seg, int from) { return String.join("/", java.util.Arrays.copyOfRange(seg, from, seg.length)); }

    public ScanStatus status(long targetId) { return status.get(targetId); }

    /** Admin "re-run index scan": async; fails if the target is in use. */
    public void startAsync(long targetId) {
        TargetService.Target t = targets.get(targetId);
        String holder = "index-scan";
        if (!locks.tryLock(targetId, holder)) throw new IllegalStateException("target is in use");
        status.put(targetId, new ScanStatus(true, System.currentTimeMillis(), 0, 0, 0, 0, 0, null));
        exec.submit(() -> {
            try {
                String hint = t.typeHint() != null ? t.typeHint() : runs.lastType(t.id());
                scan(t, hint == null ? BackupType.STANDARD : BackupType.valueOf(hint));
            } catch (Exception e) {
                ScanStatus s = status.get(targetId);
                status.put(targetId, new ScanStatus(false, s.startedMs(), System.currentTimeMillis(), s.scanned(), s.added(), s.removed(), s.updated(), e.toString()));
                log.error(null, null, t.name(), "index scan failed: " + e);
            } finally {
                locks.unlock(targetId, holder);
            }
        });
    }

    /** Synchronous scan; caller holds the target lock. New files get source path = relative path; for DATE_ORDERED the relative path minus the leading date folders. */
    public ScanStatus scan(TargetService.Target t, BackupType type) throws IOException {
        long start = System.currentTimeMillis();
        targets.ensureDirs(t);
        Map<String, InventoryStore.FileRec> known = new HashMap<>();
        long after = 0;
        while (true) {
            List<InventoryStore.FileRec> page = files.page(t.id(), after, 5000);
            for (InventoryStore.FileRec r : page) { known.put(r.path(), r); after = r.id(); }
            if (page.size() < 5000) break;
        }
        Set<String> seen = new HashSet<>();
        int[] c = new int[3]; // scanned, added, updated
        kbackup.common.model.DateGrouping grouping = type == BackupType.DATE_ORDERED && settings != null ? settings.sessionSettings().dateGrouping() : null;
        List<InventoryStore.NewFile> batch = new ArrayList<>();
        Path root = t.dir();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes a) {
                if (dir.getFileName() != null && !dir.equals(root) && dir.getFileName().toString().equalsIgnoreCase(PathUtil.RESERVED_DIR)) return FileVisitResult.SKIP_SUBTREE;
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path f, BasicFileAttributes a) {
                if (!a.isRegularFile() || a.isSymbolicLink()) return FileVisitResult.CONTINUE;
                String rel = root.relativize(f).toString().replace('\\', '/');
                if (PathUtil.validateOrNull(rel) == null) return FileVisitResult.CONTINUE;
                c[0]++;
                seen.add(rel);
                long mod = a.lastModifiedTime().toMillis();
                InventoryStore.FileRec r = known.get(rel);
                if (r == null) {
                    batch.add(new InventoryStore.NewFile(rel, grouping != null ? stripDateFolders(grouping, rel) : rel, a.size(), mod));
                    if (batch.size() >= 1000) { files.insertBatch(t.id(), batch); batch.clear(); }
                    c[1]++;
                } else if (r.size() != a.size() || Math.abs(r.modifiedMs() - mod) > 2000) {
                    files.updateStat(r.id(), a.size(), mod);
                    c[2]++;
                }
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFileFailed(Path f, IOException e) { return FileVisitResult.CONTINUE; }
        });
        files.insertBatch(t.id(), batch);
        int removed = 0;
        for (InventoryStore.FileRec r : known.values()) if (!seen.contains(r.path())) { files.deleteById(r.id()); removed++; }
        targets.markIndexed(t.id());
        ScanStatus s = new ScanStatus(false, start, System.currentTimeMillis(), c[0], c[1], removed, c[2], null);
        status.put(t.id(), s);
        log.info(null, null, t.name(), "index scan done: " + c[0] + " files, +" + c[1] + " -" + removed + " ~" + c[2]);
        return s;
    }
}
