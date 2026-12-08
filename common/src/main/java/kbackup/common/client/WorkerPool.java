package kbackup.common.client;

import kbackup.common.protocol.MessageChannel;
import kbackup.common.protocol.Messages.WorkerHello;
import kbackup.common.protocol.Messages.WorkerReady;
import kbackup.common.protocol.ProtocolException;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;

/**
 * Parallel transfer engine: N threads, each owning one worker connection (opened lazily with the session token),
 * pulling items from a shared list and handling one file at a time. A connection that fails is dropped and reopened
 * for the next item. Public so desktop/android can reuse it for custom flows, but normally used via the runners.
 */
public final class WorkerPool {
    /** Handles one item over an open worker channel. Throw to fail the item (channel is then discarded). */
    public interface Handler<T> { void handle(MessageChannel channel, T item) throws Exception; }

    private final ClientConfig cfg;
    private final byte[] token;
    private final int workers;
    private final Set<MessageChannel> open = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;
    private volatile kbackup.common.compress.Compressor compressor = kbackup.common.compress.Compressors.ZIP;

    /** Compression for control-type messages on worker connections ("none" disables); file blocks are never compressed. */
    public WorkerPool compression(String name) { this.compressor = kbackup.common.compress.Compressors.byName(name); return this; }

    public WorkerPool(ClientConfig cfg, byte[] token, int workers) {
        this.cfg = cfg;
        this.token = token;
        this.workers = Math.max(1, workers);
    }

    private MessageChannel openWorker() throws IOException {
        MessageChannel ch = ControlConnection.connect(cfg, cfg.workerReadTimeoutMs);
        ch.setCompressor(compressor);
        try {
            ch.send(new WorkerHello(token));
            WorkerReady r = ch.expect(WorkerReady.class);
            if (!r.ok()) throw new ProtocolException("worker rejected: " + r.message());
        } catch (IOException | RuntimeException e) {
            ch.close();
            throw e;
        }
        open.add(ch);
        if (closed) { ch.close(); throw new CancelledException(); }
        return ch;
    }

    /** Runs all items; returns when done or when {@code cancel} is cancelled (remaining items are not started). */
    public <T> void run(List<T> items, Handler<T> handler, BiConsumer<T, Exception> onError, CancelToken cancel) throws InterruptedException {
        AtomicInteger next = new AtomicInteger();
        int n = Math.min(workers, Math.max(1, items.size()));
        Thread[] threads = new Thread[n];
        for (int w = 0; w < n; w++) {
            threads[w] = new Thread(() -> {
                MessageChannel ch = null;
                try {
                    while (!cancel.isCancelled()) {
                        int i = next.getAndIncrement();
                        if (i >= items.size()) break;
                        T item = items.get(i);
                        try {
                            if (ch == null) ch = openWorker();
                            handler.handle(ch, item);
                        } catch (Exception e) {
                            if (ch != null) { open.remove(ch); ch.close(); ch = null; }
                            if (!cancel.isCancelled()) onError.accept(item, e);
                        }
                    }
                } finally {
                    if (ch != null) { open.remove(ch); ch.close(); }
                }
            }, "kbackup-worker-" + w);
            threads[w].setDaemon(true);
            threads[w].start();
        }
        for (Thread t : threads) t.join();
    }

    /** Closes all open worker connections (used on cancel). */
    public void closeAll() {
        closed = true;
        for (MessageChannel c : open) c.close();
        open.clear();
    }
}
