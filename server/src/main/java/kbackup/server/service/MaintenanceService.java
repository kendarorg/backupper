package kbackup.server.service;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

/** Retention: .kbackup/deleted purge (skipped for dry-run targets), run summaries (6 months), log entries. */
@Service
public class MaintenanceService {
    public static final long DAY = 86_400_000L;

    private final TargetService targets;
    private final SettingsService settings;
    private final RunService runs;
    private final LogService log;
    private final LockManager locks;
    private final ConflictService conflicts;

    public MaintenanceService(TargetService targets, SettingsService settings, RunService runs, LogService log, LockManager locks, ConflictService conflicts) {
        this.conflicts = conflicts;
        this.targets = targets;
        this.settings = settings;
        this.runs = runs;
        this.log = log;
        this.locks = locks;
    }

    @Scheduled(fixedDelay = 3_600_000, initialDelay = 60_000)
    public void run() {
        purgeDeleted();
        purgeConflicts();
        long now = System.currentTimeMillis();
        runs.purgeOlderThan(now - 183 * DAY);
        log.purgeOlderThan(now - 60 * DAY);
    }

    /** Unresolved conflicts expire after the same retention as .kbackup/deleted. */
    public int purgeConflicts() {
        long limit = System.currentTimeMillis() - settings.get().deletedRetentionDays() * DAY;
        int n = 0;
        for (TargetService.Target t : targets.list()) {
            if (locks.holder(t.id()) != null || targets.isDryRun(t)) continue;
            n += conflicts.purgeOlderThan(t, limit);
        }
        if (n > 0) log.info(null, null, null, "purged " + n + " expired conflicts");
        return n;
    }

    /** @return number of purged batches */
    public int purgeDeleted() {
        long limit = System.currentTimeMillis() - settings.get().deletedRetentionDays() * DAY;
        int n = 0;
        for (TargetService.Target t : targets.list()) {
            if (locks.holder(t.id()) != null) continue;
            if (targets.isDryRun(t)) continue; // dry run targets are never modified
            try (Stream<Path> s = Files.list(t.deleted())) {
                for (Path batch : (Iterable<Path>) s::iterator) {
                    long epoch;
                    try { epoch = Long.parseLong(batch.getFileName().toString()); } catch (NumberFormatException e) { continue; }
                    if (epoch <= limit) {
                        try (Stream<Path> w = Files.walk(batch)) {
                            for (Path x : (Iterable<Path>) w.sorted(Comparator.reverseOrder())::iterator) Files.deleteIfExists(x);
                        }
                        n++;
                    }
                }
            } catch (IOException ignored) { }
        }
        if (n > 0) log.info(null, null, null, "purged " + n + " batches from .kbackup/deleted");
        return n;
    }
}
