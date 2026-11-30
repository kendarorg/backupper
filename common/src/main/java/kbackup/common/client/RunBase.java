package kbackup.common.client;

import kbackup.common.model.Outcome;
import kbackup.common.model.RunSummary;
import kbackup.common.protocol.SessionAbortedException;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** Shared plumbing of the backup and restore runners. */
abstract class RunBase {
    protected final ClientConfig cfg;
    protected final RunCallbacks cb;
    protected final CancelToken cancel;
    protected volatile ControlConnection control;
    protected volatile WorkerPool pool;
    protected final AtomicInteger uploaded = new AtomicInteger(), overwritten = new AtomicInteger(),
            conflicts = new AtomicInteger(), failed = new AtomicInteger(), done = new AtomicInteger();
    protected int skipped, deleted;
    protected final AtomicLong bytes = new AtomicLong();
    protected boolean partial;
    protected final long start = System.currentTimeMillis();

    RunBase(ClientConfig cfg, RunCallbacks cb, CancelToken cancel) {
        this.cfg = cfg;
        this.cb = cb == null ? RunCallbacks.NONE : cb;
        this.cancel = cancel == null ? new CancelToken() : cancel;
    }

    protected void log(LogLevel l, String m) { cb.log(l, m); }

    protected void checkCancel() throws CancelledException {
        if (cancel.isCancelled()) throw new CancelledException();
    }

    protected void registerCancel() {
        cancel.onCancel(() -> {
            ControlConnection c = control;
            WorkerPool p = pool;
            if (c != null) c.sendCancel();
            if (p != null) p.closeAll();
            if (c != null) {
                Thread t = new Thread(() -> {
                    try { Thread.sleep(5000); } catch (InterruptedException ignored) { }
                    c.close();
                }, "kbackup-cancel-closer");
                t.setDaemon(true);
                t.start();
            }
        });
    }

    protected abstract RunSummary doRun() throws Exception;

    protected RunSummary summary(Outcome o, String msg) {
        return new RunSummary(o, start, System.currentTimeMillis(), uploaded.get(), overwritten.get(), conflicts.get(),
                skipped, deleted, failed.get(), bytes.get(), msg, control != null && control.dryRun());
    }

    protected final RunSummary execute() {
        RunSummary s;
        try {
            s = doRun();
        } catch (CancelledException | SessionAbortedException e) {
            s = summary(Outcome.CANCELLED, e.getMessage());
        } catch (Exception e) {
            if (cancel.isCancelled()) s = summary(Outcome.CANCELLED, "cancelled");
            else {
                log(LogLevel.ERROR, "Run failed: " + e.getMessage());
                s = summary(Outcome.FAILED, String.valueOf(e.getMessage()));
            }
        }
        ControlConnection c = control;
        if (c != null) {
            if (s.outcome() != Outcome.CANCELLED) c.finish(s);
            c.close();
        }
        log(LogLevel.INFO, "Run ended: " + s.toLine());
        return s;
    }
}
