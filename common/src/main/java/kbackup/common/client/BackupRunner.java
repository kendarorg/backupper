package kbackup.common.client;

import kbackup.common.model.*;
import kbackup.common.protocol.Messages.FileResult;
import kbackup.common.protocol.FileTransfer;
import kbackup.common.util.*;

import java.io.IOException;
import java.io.InputStream;
import java.util.*;

/**
 * Runs one backup (plan 9.3): connect, login, select target, scan, inventory, compare, send plan, parallel upload, finish.
 * Never throws for run failures; the outcome is in the returned {@link RunSummary} (also sent to the server).
 * Blocking: call from a background thread. Cancel via the {@link CancelToken}.
 */
public final class BackupRunner extends RunBase {
    private final BackupJob job;
    private final BackupSource source;
    private final Map<String, String> originalPaths = new HashMap<>();

    private BackupRunner(ClientConfig cfg, BackupJob job, BackupSource source, RunCallbacks cb, CancelToken cancel) {
        super(cfg, cb, cancel);
        this.job = job;
        this.source = source;
    }

    public static RunSummary run(ClientConfig cfg, BackupJob job, BackupSource source, RunCallbacks cb, CancelToken cancel) {
        return new BackupRunner(cfg, job, source, cb, cancel).execute();
    }

    @Override protected RunSummary doRun() throws Exception {
        cb.progress(new Progress("connect", 0, 0, 0, 0, null));
        control = ControlConnection.open(cfg);
        registerCancel();
        SessionSettings st = control.settings();
        int par = Math.max(1, Math.min(cfg.parallelism, st.parallelism()));
        control.selectTarget(job.targetName(), SessionMode.BACKUP, job.type());
        log(LogLevel.INFO, "Connected; target '" + job.targetName() + "' locked, type " + job.type());
        cb.sessionStarted(control.dryRun());
        if (control.dryRun()) log(LogLevel.WARN, "DRY RUN: file data is sent and verified but the server stores nothing; counts show what WOULD happen");
        checkCancel();

        // scan
        cb.progress(new Progress("scan", 0, 0, 0, 0, null));
        List<LocalFile> raw = source.list(w -> log(LogLevel.WARN, w));
        ExcludeMatcher ex = new ExcludeMatcher(st.excludePatterns());
        Map<String, LocalFile> local = new LinkedHashMap<>();
        // source paths that are invalid (not excluded: excluded files are deliberately removed from a mirror, plan section 4): never delete their target copies
        Set<String> notBackedUp = new HashSet<>();
        for (LocalFile lf : raw) {
            if (PathUtil.containsReserved(lf.path()))
                throw new IOException("source folder contains reserved '" + PathUtil.RESERVED_DIR + "' folder: " + lf.path() + "; job rejected");
            String p = PathUtil.validateOrNull(lf.path());
            if (p == null) { notBackedUp.add(lf.path()); log(LogLevel.WARN, "Skipping file with invalid path: " + lf.path()); continue; }
            if (ex.matches(p)) { log(LogLevel.DEBUG, "Excluded: " + p); continue; }
            if (local.containsKey(p)) { log(LogLevel.WARN, "Duplicate path after normalization, skipped: " + lf.path()); continue; }
            if (!p.equals(lf.path())) originalPaths.put(p, lf.path());
            local.put(p, new LocalFile(p, lf.size(), lf.createdMs(), lf.modifiedMs()));
        }
        checkCancel();

        // inventory + compare
        cb.progress(new Progress("inventory", 0, 0, 0, 0, null));
        List<FileEntry> inventory = control.inventory();
        checkCancel();
        cb.progress(new Progress("compare", 0, local.size(), 0, 0, null));
        boolean dateOrdered = job.type() == BackupType.DATE_ORDERED;
        Map<String, FileEntry> index = new HashMap<>();
        for (FileEntry e : inventory) {
            String key = dateOrdered ? e.sourcePath() : e.path();
            if (key != null && !key.isEmpty()) index.putIfAbsent(key, e);
        }
        List<UpdateItem> items = new ArrayList<>();
        for (LocalFile lf : local.values()) {
            Action a = FileComparator.compare(lf.size(), lf.modifiedMs(), index.get(lf.path()));
            if (a == Action.SKIP) { skipped++; cb.fileEvent(lf.path(), "SKIPPED", null); }
            else items.add(new UpdateItem(lf.path(), a, lf.size(), lf.createdMs(), lf.modifiedMs()));
        }
        List<String> deletions = new ArrayList<>();
        if (job.type() == BackupType.MIRROR) {
            for (FileEntry e : inventory) {
                if (local.containsKey(e.path()) || notBackedUp.contains(e.path()) || PathUtil.containsReserved(e.path())) continue;
                deletions.add(e.path());
            }
            String reason = DeletionGuard.check(raw.isEmpty(), inventory.size(), deletions.size(), st);
            if (reason != null) {
                if (job.forceDeletions()) log(LogLevel.WARN, "Deletion guard overridden: " + reason);
                else {
                    log(LogLevel.ERROR, "Mirror deletion step aborted: " + reason);
                    deletions.clear();
                    partial = true;
                }
            }
        }
        log(LogLevel.INFO, "Plan: " + items.size() + " to send, " + skipped + " unchanged, " + deletions.size() + " deletions");
        checkCancel();
        cb.progress(new Progress("plan", 0, items.size(), 0, 0, null));
        control.sendPlan(items, deletions, job.forceDeletions());
        deleted = deletions.size();
        for (String d : deletions) cb.fileEvent(d, "DELETED", null);

        // upload
        long totalBytes = items.stream().mapToLong(UpdateItem::size).sum();
        pool = new WorkerPool(cfg, control.token(), par).compression(st.compression());
        if (cancel.isCancelled()) pool.closeAll();
        pool.run(items, (ch, it) -> upload(ch, it, items.size(), totalBytes),
                (it, e) -> {
                    failed.incrementAndGet();
                    done.incrementAndGet();
                    log(LogLevel.ERROR, "Upload failed: " + it.path() + ": " + e.getMessage());
                    cb.fileEvent(it.path(), "FAILED", e.getMessage());
                }, cancel);
        checkCancel();

        cb.progress(new Progress("finish", items.size(), items.size(), bytes.get(), totalBytes, null));
        return summary(failed.get() > 0 || partial ? Outcome.PARTIAL : Outcome.SUCCESS,
                failed.get() > 0 ? failed.get() + " files failed" : partial ? "deletion step aborted" : "");
    }

    private void upload(kbackup.common.protocol.MessageChannel ch, UpdateItem it, int total, long totalBytes) throws Exception {
        String orig = originalPaths.getOrDefault(it.path(), it.path());
        try (InputStream in = source.open(orig)) {
            FileTransfer.send(ch, it.path(), it.size(), it.createdMs(), it.modifiedMs(), in, cancel::isCancelled,
                    n -> cb.progress(new Progress("transfer", done.get(), total, bytes.addAndGet(n), totalBytes, it.path())));
        }
        FileResult r = ch.expect(FileResult.class);
        done.incrementAndGet();
        if (r.ok()) {
            switch (it.action()) {
                case OVERWRITE -> overwritten.incrementAndGet();
                case CONFLICT -> conflicts.incrementAndGet();
                default -> uploaded.incrementAndGet();
            }
            boolean dry = control.dryRun();
            String st = it.action() == Action.OVERWRITE ? (dry ? "WOULD_OVERWRITE" : "OVERWRITTEN")
                    : it.action() == Action.CONFLICT ? (dry ? "WOULD_CONFLICT" : "CONFLICT") : (dry ? "WOULD_UPLOAD" : "UPLOADED");
            cb.fileEvent(it.path(), st, r.message());
        } else {
            failed.incrementAndGet();
            log(LogLevel.ERROR, "Server rejected " + it.path() + ": " + r.message());
            cb.fileEvent(it.path(), "FAILED", r.message());
        }
        cb.progress(new Progress("transfer", done.get(), total, bytes.get(), totalBytes, it.path()));
    }
}
