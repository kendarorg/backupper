package kbackup.common.client;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Cooperative cancel flag. Call {@link #cancel()} from any thread (e.g. the UI "cancel" button). */
public final class CancelToken {
    private volatile boolean cancelled;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    public boolean isCancelled() { return cancelled; }

    public void cancel() {
        if (cancelled) return;
        cancelled = true;
        for (Runnable r : listeners) { try { r.run(); } catch (RuntimeException ignored) { } }
    }

    void onCancel(Runnable r) {
        listeners.add(r);
        if (cancelled) r.run();
    }
}
