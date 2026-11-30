package kbackup.desktop;

import kbackup.common.client.*;
import kbackup.common.model.*;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/** Runs backups and restores on background threads, tracks state, drive checks, cancel and confirmations. */
public final class RunManager {
    /** State of one run, shown in the UI. */
    public static final class Run {
        public final String id;
        public final String jobId, jobName, kind;
        public final long startMs;
        public volatile long endMs;
        public volatile String state = "RUNNING"; // RUNNING | FINISHED
        public volatile String outcome = "";      // SUCCESS PARTIAL FAILED CANCELLED SKIPPED
        public volatile String message = "";
        /** The server runs this session in DRY RUN: file data is sent/verified but nothing is stored (backup) or written (restore). */
        public volatile boolean dryRun;
        public volatile Progress progress;
        public volatile String question;           // pending confirmation
        long prevStart;
        final CancelToken cancel = new CancelToken();
        volatile CompletableFuture<Boolean> answer;
        final Future<?>[] future = new Future<?>[1];
        volatile RunSummary summary;

        Run(String id, JobConfig j, String kind) {
            this.id = id; this.jobId = j.id; this.jobName = j.name; this.kind = kind; this.startMs = System.currentTimeMillis();
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id); m.put("jobId", jobId); m.put("jobName", jobName); m.put("kind", kind);
            m.put("startMs", startMs); m.put("endMs", endMs); m.put("state", state); m.put("outcome", outcome);
            m.put("message", message);
            m.put("dryRun", dryRun);
            Progress p = progress;
            if (p != null) {
                Map<String, Object> pm = new LinkedHashMap<>();
                pm.put("phase", p.phase()); pm.put("filesDone", p.filesDone()); pm.put("filesTotal", p.filesTotal());
                pm.put("bytesDone", p.bytesDone()); pm.put("bytesTotal", p.bytesTotal()); pm.put("currentFile", p.currentFile());
                m.put("progress", pm);
            }
            m.put("question", question);
            RunSummary s = summary;
            if (s != null) {
                Map<String, Object> sm = new LinkedHashMap<>();
                sm.put("uploaded", s.uploaded()); sm.put("overwritten", s.overwritten()); sm.put("conflicts", s.conflicts());
                sm.put("skipped", s.skipped()); sm.put("deleted", s.deleted()); sm.put("failed", s.failed()); sm.put("bytes", s.bytes());
                m.put("summary", sm);
            }
            return m;
        }
    }

    private final AppConfig config;
    private final LocalLog log;
    private final Trash trash;
    private final ExecutorService pool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "kbackup-run");
        t.setDaemon(true);
        return t;
    });
    private final Map<String, Run> active = new ConcurrentHashMap<>();
    private final Deque<Run> history = new ConcurrentLinkedDeque<>();
    /** When a job's run was last skipped (drive missing); the scheduler retries after a short delay. */
    final Map<String, Long> skippedAt = new ConcurrentHashMap<>();
    private final AtomicLong seq = new AtomicLong();
    /** Question timeout for confirmations nobody answers. */
    long confirmTimeoutMs = 10 * 60_000L;

    public RunManager(AppConfig config, LocalLog log, Trash trash) {
        this.config = config; this.log = log; this.trash = trash;
    }

    public Collection<Run> activeRuns() { return new ArrayList<>(active.values()); }
    public List<Run> recentRuns() { return new ArrayList<>(history); }
    public boolean isRunning(String jobId) { return active.containsKey(jobId); }

    public Run find(String runId) {
        for (Run r : active.values()) if (r.id.equals(runId)) return r;
        for (Run r : history) if (r.id.equals(runId)) return r;
        return null;
    }

    /** Starts a backup run in the background; returns null if the job is already running. */
    public Run startBackup(JobConfig job, boolean forceDeletions) {
        return start(job, "backup", forceDeletions, false);
    }

    /** Starts a restore. For mirror jobs the caller must have obtained user confirmation (overrideGuard is separate). */
    public Run startRestore(JobConfig job, boolean overrideGuard) {
        return start(job, "restore", false, overrideGuard);
    }

    private Run start(JobConfig job, String kind, boolean force, boolean overrideGuard) {
        Run run = new Run(Long.toString(System.currentTimeMillis(), 36) + seq.incrementAndGet(), job, kind);
        if (active.putIfAbsent(job.id, run) != null) return null;
        synchronized (config) { run.prevStart = job.lastStartMs; job.lastStartMs = run.startMs; }
        run.future[0] = pool.submit(() -> execute(run, job, kind, force, overrideGuard));
        return run;
    }

    public boolean cancel(String runId) {
        Run r = find(runId);
        if (r == null || !"RUNNING".equals(r.state)) return false;
        r.cancel.cancel();
        CompletableFuture<Boolean> a = r.answer;
        if (a != null) a.complete(false);
        log.log(LogLevel.INFO, r.jobId, "Cancel requested by user");
        return true;
    }

    public boolean answer(String runId, boolean yes) {
        Run r = find(runId);
        if (r == null || r.answer == null) return false;
        return r.answer.complete(yes);
    }

    /** Waits for a run to finish (tests). */
    public void await(Run r, long timeoutMs) throws Exception {
        r.future[0].get(timeoutMs, TimeUnit.MILLISECONDS);
    }

    private void execute(Run run, JobConfig job, String kind, boolean force, boolean overrideGuard) {
        String jid = job.id;
        Consumer<String> info = m -> log.log(LogLevel.INFO, jid, m);
        RunSummary summary = null;
        try {
            info.accept("Starting " + kind + " of '" + job.name + "' (" + job.sourcePath + " <-> " + job.target + ", " + typeLabel(job.type) + ")");
            ClientConfig cc = config.client();
            Path src = Paths.get(job.sourcePath);
            String missing = DriveCheck.check(src, kind.equals("backup"));
            RunCallbacks cb = callbacks(run, jid);
            if (missing != null) {
                log.log(LogLevel.ERROR, jid, "Run skipped: " + missing);
                // backups report to the server where possible: the runner fails at the scan step and sends the summary (restores are not reported)
                BackupSource gone = new BackupSource() {
                    public List<LocalFile> list(Consumer<String> w) throws IOException { throw new IOException("Run skipped: " + missing); }
                    public InputStream open(String p) throws IOException { throw new IOException(missing); }
                };
                try {
                    if (kind.equals("backup")) BackupRunner.run(cc, new BackupJob(job.target, job.type), gone, RunCallbacks.NONE, new CancelToken());
                } catch (RuntimeException e) { log.log(LogLevel.WARN, jid, "Could not report skipped run to server: " + e); }
                run.outcome = "SKIPPED";
                run.message = missing;
            } else if (kind.equals("backup")) {
                summary = BackupRunner.run(cc, new BackupJob(job.target, job.type, force || job.forceDeletions),
                        new LocalSource(src), cb, run.cancel);
            } else {
                Path trashRun = trash.newRunDir();
                summary = RestoreRunner.run(cc, new RestoreJob(job.target, job.type, overrideGuard),
                        new LocalRestoreTarget(src, trashRun), cb, run.cancel);
            }
            if (summary != null) {
                run.summary = summary;
                if (summary.dryRun()) run.dryRun = true;
                run.outcome = summary.outcome().name();
                run.message = summary.message() == null ? "" : summary.message();
                log.log(summary.outcome() == Outcome.SUCCESS ? LogLevel.INFO : LogLevel.ERROR, jid,
                        (run.dryRun ? "[DRY RUN] " : "") + kind + " finished: " + summary.toLine());
            }
        } catch (Throwable t) {
            run.outcome = "FAILED";
            run.message = String.valueOf(t);
            log.log(LogLevel.ERROR, jid, kind + " crashed: " + t);
        } finally {
            run.endMs = System.currentTimeMillis();
            run.progress = null;
            run.question = null;
            run.state = "FINISHED";
            synchronized (config) {
                job.lastOutcome = run.outcome;
                job.lastMessage = run.message;
                job.lastDryRun = run.dryRun;
                if ("SKIPPED".equals(run.outcome)) { job.lastStartMs = run.prevStart; skippedAt.put(jid, run.endMs); }
            }
            try { config.save(); } catch (IOException e) { log.log(LogLevel.ERROR, jid, "Cannot save config: " + e); }
            history.addFirst(run);
            while (history.size() > 50) history.removeLast();
            active.remove(jid);
        }
    }

    private RunCallbacks callbacks(Run run, String jid) {
        return new RunCallbacks() {
            private volatile long lastProg;
            @Override public void sessionStarted(boolean dryRun) { run.dryRun = dryRun; }
            @Override public void log(LogLevel level, String message) { RunManager.this.log.log(level, jid, tag() + message); }
            private String tag() { return run.dryRun ? "[DRY RUN] " : ""; }
            @Override public void progress(Progress p) {
                long now = System.currentTimeMillis();
                if (now - lastProg > 250 || p.filesDone() == p.filesTotal()) { lastProg = now; run.progress = p; }
            }
            @Override public void fileEvent(String path, String status, String message) {
                LogLevel l = switch (status) {
                    case "FAILED" -> LogLevel.ERROR;
                    case "CONFLICT", "WOULD_CONFLICT", "COLLISION", "RENAMED" -> LogLevel.WARN;
                    case "DELETED", "WOULD_DELETE" -> LogLevel.INFO;
                    default -> LogLevel.DEBUG;
                };
                RunManager.this.log.log(l, jid, tag() + (status.startsWith("WOULD_") ? status.replace('_', ' ').toLowerCase(java.util.Locale.ROOT) : status) + " " + path + (message == null || message.isEmpty() ? "" : " - " + message));
            }
            @Override public boolean confirm(String question) {
                CompletableFuture<Boolean> f = new CompletableFuture<>();
                run.answer = f;
                run.question = question;
                RunManager.this.log.log(LogLevel.WARN, jid, "Confirmation needed: " + question);
                try { return f.get(confirmTimeoutMs, TimeUnit.MILLISECONDS); }
                catch (Exception e) { return false; }
                finally { run.question = null; run.answer = null; }
            }
        };
    }

    private static String typeLabel(kbackup.common.model.BackupType t) {
        return switch (t) { case STANDARD -> "Standard"; case DATE_ORDERED -> "Date Ordered"; case MIRROR -> "Mirror"; };
    }
}
