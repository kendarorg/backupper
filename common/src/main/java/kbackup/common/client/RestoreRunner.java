package kbackup.common.client;

import kbackup.common.model.*;
import kbackup.common.protocol.FileTransfer;
import kbackup.common.protocol.Message;
import kbackup.common.protocol.Messages.*;
import kbackup.common.util.*;

import java.io.IOException;
import java.io.OutputStream;
import java.text.Normalizer;
import java.util.*;

/**
 * Runs one full restore (plan 9.4/10): connect, login, select target (restore lock), inventory, compute local paths
 * (recorded source path else relative path; Windows sanitising; case-collision reporting), parallel download with
 * local temp name + verify + rename + dates, and for mirror targets the guarded move-to-trash of extra local files.
 * Case collisions are reported (log WARN, fileEvent COLLISION, counted in summary.conflicts) and not downloaded.
 * The caller must have obtained user confirmation for mirror restores before calling.
 */
public final class RestoreRunner extends RunBase {
    private final RestoreJob job;
    private final RestoreTarget sink;

    private RestoreRunner(ClientConfig cfg, RestoreJob job, RestoreTarget sink, RunCallbacks cb, CancelToken cancel) {
        super(cfg, cb, cancel);
        this.job = job;
        this.sink = sink;
    }

    public static RunSummary run(ClientConfig cfg, RestoreJob job, RestoreTarget sink, RunCallbacks cb, CancelToken cancel) {
        return new RestoreRunner(cfg, job, sink, cb, cancel).execute();
    }

    private record Dl(FileEntry entry, String local) {}

    private String key(String p) {
        return sink.isCaseSensitive() ? p : Normalizer.normalize(p, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
    }

    @Override protected RunSummary doRun() throws Exception {
        cb.progress(new Progress("connect", 0, 0, 0, 0, null));
        control = ControlConnection.open(cfg);
        registerCancel();
        SessionSettings st = control.settings();
        int par = Math.max(1, Math.min(cfg.parallelism, st.parallelism()));
        control.selectTarget(job.targetName(), SessionMode.RESTORE, job.type());
        log(LogLevel.INFO, "Connected; target '" + job.targetName() + "' locked for restore");
        cb.sessionStarted(control.dryRun());
        if (control.dryRun()) log(LogLevel.WARN, "DRY RUN: file data is downloaded and verified but discarded; nothing is written locally; counts show what WOULD be restored");
        checkCancel();

        cb.progress(new Progress("inventory", 0, 0, 0, 0, null));
        List<FileEntry> inventory = new ArrayList<>(control.inventory());
        inventory.sort(Comparator.comparing(FileEntry::path));
        checkCancel();

        // compute local paths
        List<Dl> downloads = new ArrayList<>();
        Map<String, String> claimed = new HashMap<>(); // key -> first server path
        Set<String> keep = new HashSet<>();
        for (FileEntry e : inventory) {
            String p = PathUtil.validateOrNull(e.restorePath());
            if (p == null) {
                failed.incrementAndGet();
                log(LogLevel.ERROR, "Invalid restore path from server: " + e.restorePath());
                cb.fileEvent(e.path(), "FAILED", "invalid path");
                continue;
            }
            if (sink.needsWindowsNames()) {
                String s = WindowsNames.sanitizePath(p);
                if (!s.equals(p)) {
                    log(LogLevel.INFO, "Renamed for Windows: " + p + " -> " + s);
                    cb.fileEvent(p, "RENAMED", s);
                    p = s;
                }
            }
            String k = key(p);
            keep.add(k);
            String first = claimed.putIfAbsent(k, e.path());
            if (first != null) {
                conflicts.incrementAndGet();
                log(LogLevel.WARN, "Name collision on restore: '" + e.path() + "' collides with '" + first + "' at " + p + "; not restored");
                cb.fileEvent(p, "COLLISION", e.path());
                continue;
            }
            downloads.add(new Dl(e, p));
        }

        long totalBytes = downloads.stream().mapToLong(d -> d.entry.size()).sum();
        int total = downloads.size();
        pool = new WorkerPool(cfg, control.token(), par).compression(st.compression());
        if (cancel.isCancelled()) pool.closeAll();
        pool.run(downloads, (ch, d) -> download(ch, d, total, totalBytes),
                (d, e) -> {
                    failed.incrementAndGet();
                    done.incrementAndGet();
                    if (!control.dryRun()) sink.discardTemp(d.local);
                    log(LogLevel.ERROR, "Download failed: " + d.entry.path() + ": " + e.getMessage());
                    cb.fileEvent(d.entry.path(), "FAILED", e.getMessage());
                }, cancel);
        checkCancel();

        if (job.type() == BackupType.MIRROR) {
            if (failed.get() > 0) {
                log(LogLevel.WARN, "Mirror deletion skipped because some files failed");
                partial = true;
            } else mirrorDeletes(st, inventory.isEmpty(), keep);
        }
        cb.progress(new Progress("finish", total, total, bytes.get(), totalBytes, null));
        return summary(failed.get() > 0 || partial ? Outcome.PARTIAL : Outcome.SUCCESS,
                failed.get() > 0 ? failed.get() + " files failed" : partial ? "deletion step skipped" : "");
    }

    private void mirrorDeletes(SessionSettings st, boolean inventoryEmpty, Set<String> keep) throws IOException {
        cb.progress(new Progress("delete", 0, 0, 0, 0, null));
        ExcludeMatcher ex = new ExcludeMatcher(st.excludePatterns());
        List<LocalFile> existing = sink.listExisting();
        List<String> extra = new ArrayList<>();
        for (LocalFile lf : existing) {
            if (PathUtil.containsReserved(lf.path())) continue;
            if (ex.matches(lf.path())) continue;
            if (!keep.contains(key(lf.path()))) extra.add(lf.path());
        }
        String reason = DeletionGuard.check(inventoryEmpty, existing.size(), extra.size(), st);
        if (reason != null) {
            boolean ok = job.overrideGuard() || cb.confirm("Mirror restore guard: " + reason + ". Delete anyway?");
            if (!ok) {
                log(LogLevel.ERROR, "Local deletion step aborted: " + reason);
                partial = true;
                return;
            }
            log(LogLevel.WARN, "Deletion guard overridden: " + reason);
        }
        for (String p : extra) {
            checkCancel();
            try {
                if (control.dryRun()) {
                    deleted++;
                    cb.fileEvent(p, "WOULD_DELETE", "dry run: would move to trash");
                    continue;
                }
                sink.moveToTrash(p);
                deleted++;
                cb.fileEvent(p, "DELETED", "moved to trash");
            } catch (IOException e) {
                log(LogLevel.ERROR, "Cannot move to trash: " + p + ": " + e.getMessage());
                partial = true;
            }
        }
    }

    private void download(kbackup.common.protocol.MessageChannel ch, Dl d, int total, long totalBytes) throws Exception {
        ch.send(new DownloadRequest(d.entry.path()));
        Message m = ch.receive();
        if (m instanceof ErrorMessage e) { fail(d, total, e.message()); return; }
        if (m instanceof FileAbort a) { fail(d, total, a.reason()); return; }
        FileBegin fb = MessageChannelCast.begin(m);
        FileTransfer.ReceiveResult rr;
        boolean dry = control.dryRun();
        OutputStream os = dry ? OutputStream.nullOutputStream() : sink.openTemp(d.local);
        try {
            rr = FileTransfer.receive(ch, fb, os, cancel::isCancelled,
                    n -> cb.progress(new Progress("transfer", done.get(), total, bytes.addAndGet(n), totalBytes, d.entry.path())));
            os.close();
        } catch (IOException e) {
            try { os.close(); } catch (IOException ignored) { }
            throw e;
        }
        if (rr.ok() && fb.size() == d.entry.size()) {
            if (!dry) sink.commit(d.local, d.entry.createdMs(), d.entry.modifiedMs());
            uploaded.incrementAndGet();
            done.incrementAndGet();
            if (dry) cb.fileEvent(d.entry.path(), "WOULD_DOWNLOAD", "dry run: verified, would restore to " + d.local);
            else cb.fileEvent(d.entry.path(), "DOWNLOADED", d.local);
        } else {
            if (!dry) sink.discardTemp(d.local);
            fail(d, total, rr.ok() ? "size differs from inventory" : rr.error());
        }
    }

    private void fail(Dl d, int total, String msg) {
        failed.incrementAndGet();
        done.incrementAndGet();
        log(LogLevel.ERROR, "Download failed: " + d.entry.path() + ": " + msg);
        cb.fileEvent(d.entry.path(), "FAILED", msg);
    }

    private static final class MessageChannelCast {
        static FileBegin begin(Message m) throws IOException {
            return kbackup.common.protocol.MessageChannel.cast(m, FileBegin.class);
        }
    }
}
