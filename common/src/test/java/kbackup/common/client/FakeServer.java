package kbackup.common.client;

import kbackup.common.model.*;
import kbackup.common.protocol.*;
import kbackup.common.protocol.Messages.*;
import kbackup.common.util.PathUtil;

import java.io.*;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.*;
import java.util.concurrent.*;

/** Minimal in-memory protocol server used to test the client runners end to end (also a protocol reference). */
class FakeServer implements Closeable {
    record Stored(byte[] data, long created, long modified) {}

    final ServerSocket ss;
    final ConcurrentHashMap<String, Stored> files = new ConcurrentHashMap<>();
    final ConcurrentHashMap<String, String> sourcePaths = new ConcurrentHashMap<>();
    final Set<String> deleted = ConcurrentHashMap.newKeySet();
    final List<RunSummary> summaries = new CopyOnWriteArrayList<>();
    final List<String> planUploads = new CopyOnWriteArrayList<>();
    final List<String> planDeletions = new CopyOnWriteArrayList<>();
    final Set<String> rejectPaths = ConcurrentHashMap.newKeySet();
    volatile SessionSettings settings = new SessionSettings(List.of("*.tmp"), 3, "zip", "plain", DateGrouping.DEFAULT, 30, 50, 900, "UTC");
    volatile byte[] token;
    volatile boolean cancelled;
    volatile int maxConcurrent;
    private final java.util.concurrent.atomic.AtomicInteger concurrent = new java.util.concurrent.atomic.AtomicInteger();
    volatile long slowMillis;
    volatile boolean dryRun;
    final java.util.concurrent.atomic.AtomicInteger blockMessages = new java.util.concurrent.atomic.AtomicInteger();
    final java.util.concurrent.atomic.AtomicLong bytesReceived = new java.util.concurrent.atomic.AtomicLong();
    final List<String> dryFiles = new CopyOnWriteArrayList<>();
    volatile BackupType type = BackupType.STANDARD;

    FakeServer() throws IOException {
        ss = new ServerSocket(0);
        Thread t = new Thread(() -> {
            while (!ss.isClosed()) {
                try { Socket s = ss.accept(); Thread h = new Thread(() -> handle(s)); h.setDaemon(true); h.start(); }
                catch (IOException e) { return; }
            }
        });
        t.setDaemon(true);
        t.start();
    }

    int port() { return ss.getLocalPort(); }

    void put(String path, String sourcePath, byte[] data, long mod) {
        files.put(path, new Stored(data, mod, mod));
        if (sourcePath != null) sourcePaths.put(path, sourcePath);
    }

    private void handle(Socket s) {
        try (MessageChannel ch = MessageChannel.of(s)) {
            ch.expect(Hello.class);
            ch.send(new Hello(Protocol.VERSION, "fake"));
            Message first = ch.receive();
            if (first instanceof Login l) control(ch, l); else if (first instanceof WorkerHello w) worker(ch, w);
        } catch (IOException ignored) { }
    }

    private void control(MessageChannel ch, Login l) throws IOException {
        if (!"pw".equals(l.password())) { ch.send(new LoginResult(false, "bad password")); return; }
        ch.send(new LoginResult(true, null));
        ch.send(new Settings(settings));
        while (true) {
            Message m = ch.receive();
            if (m instanceof ListTargets) ch.send(new TargetList(List.of(new Target("t1", "test"))));
            else if (m instanceof SelectTarget st) {
                token = new byte[16];
                new Random().nextBytes(token);
                ch.send(new TargetSelected(true, null, token, dryRun));
            } else if (m instanceof InventoryRequest) {
                List<FileEntry> all = new ArrayList<>();
                for (var e : new TreeMap<>(files).entrySet())
                    all.add(new FileEntry(e.getKey(), sourcePaths.get(e.getKey()), e.getValue().data.length, e.getValue().created, e.getValue().modified));
                for (int i = 0; i < all.size() || i == 0; i += 2) // tiny chunks to test chunking
                    ch.send(new InventoryChunk(new ArrayList<>(all.subList(i, Math.min(all.size(), i + 2))), i + 2 >= all.size()));
            } else if (m instanceof PlanChunk p) {
                for (UpdateItem u : p.items()) planUploads.add(u.path() + ":" + u.action());
                planDeletions.addAll(p.deletions());
                for (String d : p.deletions()) { files.remove(d); deleted.add(d); }
                if (p.last()) ch.send(new PlanAck(true, null));
            } else if (m instanceof Ping) ch.send(new Pong());
            else if (m instanceof Cancel) { cancelled = true; ch.send(new Cancelled("cancelled by client")); return; }
            else if (m instanceof Finish f) { summaries.add(f.summary()); ch.send(new FinishAck()); return; }
        }
    }

    private void worker(MessageChannel ch, WorkerHello w) throws IOException {
        if (!Arrays.equals(token, w.token())) { ch.send(new WorkerReady(false, "bad token")); return; }
        ch.send(new WorkerReady(true, null));
        while (true) {
            Message m = ch.receive();
            int c = concurrent.incrementAndGet();
            maxConcurrent = Math.max(maxConcurrent, c);
            try {
                if (slowMillis > 0) try { Thread.sleep(slowMillis); } catch (InterruptedException ignored) { }
                if (m instanceof FileBlock || m instanceof FileEnd) blockMessages.incrementAndGet();
                else if (m instanceof FileBegin fb) {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    FileTransfer.ReceiveResult r = FileTransfer.receive(ch, fb, bos, null, null);
                    bytesReceived.addAndGet(bos.size());
                    String p = PathUtil.validateOrNull(fb.path());
                    if (!r.ok()) ch.send(new FileResult(false, r.error()));
                    else if (p == null || rejectPaths.contains(p)) ch.send(new FileResult(false, "rejected"));
                    else if (dryRun) { dryFiles.add(p); ch.send(new FileResult(true, "dry run: would store")); } // verified, discarded
                    else { put(p, p, bos.toByteArray(), fb.modifiedMs()); ch.send(new FileResult(true, "stored")); }
                } else if (m instanceof DownloadRequest d) {
                    Stored s = files.get(d.path());
                    if (s == null) ch.send(new ErrorMessage("NOT_FOUND", d.path()));
                    else FileTransfer.send(ch, d.path(), s.data.length, s.created, s.modified, new ByteArrayInputStream(s.data), null, null);
                }
            } finally { concurrent.decrementAndGet(); }
        }
    }

    @Override public void close() throws IOException { ss.close(); }
}
