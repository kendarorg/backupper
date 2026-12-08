package kbackup.common.client;

import kbackup.common.compress.Compressors;
import kbackup.common.model.*;
import kbackup.common.protocol.*;
import kbackup.common.protocol.Messages.*;

import java.io.Closeable;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

/**
 * Client side of the control connection: version exchange, login, settings, target selection, inventory,
 * plan, cancel, finish. A reader thread queues incoming messages (Pong is swallowed) and a timer sends pings.
 * Use from one thread at a time, except {@link #sendCancel()} which may be called from any thread.
 */
public final class ControlConnection implements Closeable {
    private static final Message EOF = new Pong(); // sentinel, compared by identity

    private final MessageChannel ch;
    private final BlockingQueue<Object> queue = new LinkedBlockingQueue<>();
    private final ScheduledExecutorService pinger;
    private volatile SessionSettings settings;
    private volatile byte[] token;
    private volatile boolean dryRun;
    private volatile IOException readerFailure;
    private volatile long lastReceivedMs = System.currentTimeMillis();

    private ControlConnection(MessageChannel ch, int pingMs, int deadMs) {
        this.ch = ch;
        Thread t = new Thread(this::readLoop, "kbackup-control-reader");
        t.setDaemon(true);
        t.start();
        pinger = Executors.newSingleThreadScheduledExecutor(r -> { Thread th = new Thread(r, "kbackup-pinger"); th.setDaemon(true); return th; });
        pinger.scheduleWithFixedDelay(() -> {
            if (System.currentTimeMillis() - lastReceivedMs > deadMs) {
                readerFailure = new IOException("server silent for " + deadMs / 1000 + "s, assuming it is dead");
                ch.close(); // the reader fails and wakes up whoever waits for a message
                return;
            }
            try { ch.send(new Ping()); } catch (IOException ignored) { }
        }, pingMs, pingMs, TimeUnit.MILLISECONDS);
    }

    /** Opens a socket, exchanges Hello. Used for control and worker connections. */
    static MessageChannel connect(ClientConfig cfg, int readTimeoutMs) throws IOException {
        Socket s = cfg.socketFactory.createSocket();
        try {
            s.connect(new InetSocketAddress(cfg.host, cfg.port), cfg.connectTimeoutMs);
            s.setSoTimeout(readTimeoutMs);
            MessageChannel ch = MessageChannel.of(s);
            ch.setEncryption(cfg.encryption);
            ch.send(new Hello(Protocol.VERSION, cfg.software));
            Hello h = ch.expect(Hello.class);
            if (h.version() != Protocol.VERSION)
                throw new ProtocolException("protocol version mismatch: server " + h.version() + ", client " + Protocol.VERSION);
            return ch;
        } catch (IOException | RuntimeException e) {
            try { s.close(); } catch (IOException ignored) { }
            throw e;
        }
    }

    /** Connects, logs in and receives the session settings. */
    public static ControlConnection open(ClientConfig cfg) throws IOException {
        MessageChannel ch = connect(cfg, 0);
        try {
            ch.send(new Login(cfg.user, cfg.password, cfg.deviceId));
            LoginResult r = ch.expect(LoginResult.class);
            if (!r.ok()) throw new ProtocolException("login failed: " + r.message());
            Settings s = ch.expect(Settings.class);
            ch.setCompressor(Compressors.byName(s.settings().compression()));
            ControlConnection c = new ControlConnection(ch, cfg.pingIntervalMs, cfg.serverDeadMs);
            c.settings = s.settings();
            return c;
        } catch (IOException | RuntimeException e) {
            ch.close();
            throw e;
        }
    }

    private void readLoop() {
        try {
            while (true) {
                Message m = ch.receive();
                lastReceivedMs = System.currentTimeMillis();
                if (m instanceof Pong) continue;
                queue.add(m);
            }
        } catch (IOException e) {
            if (readerFailure == null) readerFailure = e;
            queue.add(EOF);
        }
    }

    public SessionSettings settings() { return settings; }
    public byte[] token() { return token; }

    /** True when the server runs the selected session in dry run (file data is transferred and verified but not stored; a restoring client must write nothing locally). */
    public boolean dryRun() { return dryRun; }

    public void send(Message m) throws IOException { ch.send(m); }

    /** Waits for the next message of class {@code cls}; Error/Cancelled/closed connection raise IOExceptions. */
    public <T extends Message> T expect(Class<T> cls) throws IOException {
        Object o;
        try { o = queue.take(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException("interrupted"); }
        if (o == EOF) {
            queue.add(EOF);
            throw new IOException("control connection closed" + (readerFailure != null ? ": " + readerFailure.getMessage() : ""));
        }
        return MessageChannel.cast((Message) o, cls);
    }

    public List<Target> listTargets() throws IOException {
        send(new ListTargets());
        return expect(TargetList.class).targets();
    }

    /** Selects the target (acquires the server lock) and stores the worker token. */
    public void selectTarget(String name, SessionMode mode, BackupType type) throws IOException {
        send(new SelectTarget(name, mode, type));
        TargetSelected r = expect(TargetSelected.class);
        if (!r.ok()) throw new ProtocolException("cannot select target: " + r.message());
        token = r.token();
        dryRun = r.dryRun();
    }

    public List<FileEntry> inventory() throws IOException {
        send(new InventoryRequest());
        List<FileEntry> all = new ArrayList<>();
        while (true) {
            InventoryChunk c = expect(InventoryChunk.class);
            all.addAll(c.entries());
            if (c.last()) return all;
        }
    }

    public void sendPlan(List<UpdateItem> items, List<String> deletions, boolean forceDeletions) throws IOException {
        int n = Protocol.CHUNK_ITEMS;
        int i = 0, d = 0;
        do {
            List<UpdateItem> ci = items.subList(i, Math.min(items.size(), i + n));
            List<String> cd = deletions.subList(d, Math.min(deletions.size(), d + n));
            i += ci.size();
            d += cd.size();
            boolean last = i >= items.size() && d >= deletions.size();
            send(new PlanChunk(new ArrayList<>(ci), new ArrayList<>(cd), last, forceDeletions));
        } while (i < items.size() || d < deletions.size());
        PlanAck a = expect(PlanAck.class);
        if (!a.ok()) throw new ProtocolException("server rejected plan: " + a.message());
    }

    /** Best effort; callable from any thread. */
    public void sendCancel() {
        try { ch.send(new Cancel()); } catch (IOException ignored) { }
    }

    /** Sends the run summary and waits briefly for the ack; failures are ignored. */
    public void finish(RunSummary summary) {
        try {
            send(new Finish(summary));
            expect(FinishAck.class);
        } catch (IOException ignored) { }
    }

    @Override public void close() {
        pinger.shutdownNow();
        ch.close();
    }
}
