package kbackup.server.tcp;

import kbackup.common.compress.Compressors;
import kbackup.common.model.*;
import kbackup.common.protocol.*;
import kbackup.common.protocol.Messages.*;
import kbackup.common.util.DatePaths;
import kbackup.common.util.DeletionGuard;
import kbackup.common.util.PathUtil;
import kbackup.server.service.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import jakarta.annotation.PreDestroy;
import java.io.*;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.*;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/** TCP backup service (plan 9): control and worker connections. */
@Component
public class BackupTcpServer {
    private static final Logger slog = LoggerFactory.getLogger("kbackup.server.tcp");

    private final kbackup.server.KBackupProperties props;
    private final UserService users;
    private final TargetService targets;
    private final InventoryStore files;
    private final ConflictService conflicts;
    private final IndexService index;
    private final RunService runs;
    private final SettingsService settings;
    private final LogService log;
    private final LockManager locks;
    private final SessionManager sessions;
    private final ExecutorService pool = Executors.newCachedThreadPool(r -> { Thread t = new Thread(r, "tcp-conn"); t.setDaemon(true); return t; });
    private final AtomicLong sessionSeq = new AtomicLong();
    private final java.security.SecureRandom rnd = new java.security.SecureRandom();
    private volatile ServerSocket serverSocket;


    public BackupTcpServer(kbackup.server.KBackupProperties props, UserService users, TargetService targets, InventoryStore files,
                           ConflictService conflicts, IndexService index, RunService runs, SettingsService settings, LogService log,
                           LockManager locks, SessionManager sessions) {
        this.props = props;
        this.users = users;
        this.targets = targets;
        this.files = files;
        this.conflicts = conflicts;
        this.index = index;
        this.runs = runs;
        this.settings = settings;
        this.log = log;
        this.locks = locks;
        this.sessions = sessions;
    }

    public int port() { return serverSocket == null ? -1 : serverSocket.getLocalPort(); }

    @EventListener(ApplicationReadyEvent.class)
    public void start() throws IOException {
        if (serverSocket != null) return;
        serverSocket = new ServerSocket(props.getTcpPort());
        Thread t = new Thread(this::acceptLoop, "tcp-accept");
        t.setDaemon(true);
        t.start();
        slog.info("backup TCP service listening on port {}", serverSocket.getLocalPort());
    }

    @PreDestroy
    public void stop() {
        try { if (serverSocket != null) serverSocket.close(); } catch (IOException ignored) { }
        for (Session s : sessions.list()) s.kill("server shutting down");
        pool.shutdownNow();
    }

    private void acceptLoop() {
        while (!serverSocket.isClosed()) {
            try {
                Socket s = serverSocket.accept();
                pool.submit(() -> handle(s));
            } catch (IOException e) { return; }
        }
    }

    // ------------------------------------------------------------------ connection

    private void handle(Socket socket) {
        try (MessageChannel ch = MessageChannel.of(socket)) {
            socket.setSoTimeout(60_000); // handshake / login
            Hello h = ch.expect(Hello.class);
            ch.send(new Hello(Protocol.VERSION, "kbackup-server"));
            if (h.version() != Protocol.VERSION) {
                ch.send(new ErrorMessage("VERSION", "unsupported protocol version " + h.version() + ", server speaks " + Protocol.VERSION));
                return;
            }
            Message first = ch.receive();
            if (first instanceof Login l) control(socket, ch, l);
            else if (first instanceof WorkerHello w) worker(socket, ch, w);
            else ch.send(new ErrorMessage("PROTOCOL", "expected Login or WorkerHello"));
        } catch (IOException | RuntimeException e) {
            slog.debug("connection ended: {}", e.toString());
        }
    }

    // ------------------------------------------------------------------ control

    private void control(Socket socket, MessageChannel ch, Login l) throws IOException {
        Optional<UserService.User> auth = Optional.empty();
        if (l.deviceId() != null && !l.deviceId().isBlank() && l.deviceId().length() <= 100) auth = users.authenticate(l.user(), l.password());
        if (auth.isEmpty()) {
            sleep(props.getLoginFailDelayMs());
            log.warn(l.user(), l.deviceId(), null, "failed TCP login");
            ch.send(new LoginResult(false, "invalid user, password or device id"));
            return;
        }
        UserService.User user = auth.get();
        if (user.mustChange()) {
            log.warn(user.username(), l.deviceId(), null, "TCP login refused: password must be changed in the web UI first");
            ch.send(new LoginResult(false, "password must be changed in the web UI first"));
            return;
        }
        String device = l.deviceId().trim();
        users.touchDevice(user.id(), device);
        SessionSettings ss = settings.sessionSettings();
        ch.setCompressor("none".equals(ss.compression()) ? null : Compressors.ZIP);
        ch.send(new LoginResult(true, null));
        ch.send(new Settings(ss));
        socket.setSoTimeout(Math.max(10, ss.inactivityTimeoutSec()) * 1000);
        log.info(user.username(), device, null, "login");

        Session session = null;
        try {
            while (true) {
                Message m = ch.receive();
                if (session != null) session.touch();
                if (m instanceof Ping) {
                    ch.send(new Pong());
                } else if (m instanceof ListTargets) {
                    List<Target> l2 = new ArrayList<>();
                    for (TargetService.Target t : targets.listForUser(user.id())) l2.add(new Target(t.name(), t.description()));
                    ch.send(new TargetList(l2));
                } else if (m instanceof SelectTarget st) {
                    if (session != null) { ch.send(new ErrorMessage("PROTOCOL", "target already selected")); continue; }
                    session = select(socket, ch, user, device, st);
                } else if (session == null) {
                    ch.send(new ErrorMessage("PROTOCOL", "select a target first"));
                } else if (m instanceof InventoryRequest) {
                    sendInventory(ch, session);
                } else if (m instanceof PlanChunk p) {
                    handlePlan(ch, session, p);
                } else if (m instanceof Cancel) {
                    session.cancelled = true;
                    session.endReason = "cancelled by client";
                    ch.send(new Cancelled("cancelled by client"));
                    return;
                } else if (m instanceof Finish f) {
                    finish(session, f.summary());
                    ch.send(new FinishAck());
                    return;
                } else {
                    ch.send(new ErrorMessage("PROTOCOL", "unexpected message " + m.type()));
                }
            }
        } catch (IOException | RuntimeException e) {
            if (session != null && !session.killed) {
                session.endReason = "connection lost: " + e.getMessage();
                log.warn(user.username(), device, session.target.name(), session.endReason);
            }
        } finally {
            if (session != null) endSession(session);
        }
    }

    private Session select(Socket socket, MessageChannel ch, UserService.User user, String device, SelectTarget st) throws IOException {
        Optional<TargetService.Target> ot = targets.find(user.id(), st.targetName());
        if (ot.isEmpty()) { ch.send(new TargetSelected(false, "unknown target '" + st.targetName() + "'", null, false)); return null; }
        TargetService.Target t = ot.get();
        byte[] token = new byte[Protocol.TOKEN_LENGTH];
        rnd.nextBytes(token);
        Session s = new Session("s" + sessionSeq.incrementAndGet() + "-" + Long.toHexString(System.currentTimeMillis()), user, device, t,
                st.mode(), st.backupType(), token, ch, targets.isDryRun(t));
        if (!locks.tryLock(t.id(), s.id)) {
            ch.send(new TargetSelected(false, "target is in use by another session (" + locks.holder(t.id()) + ")", null, false));
            return null;
        }
        sessions.register(s);
        try {
            socket.setSoTimeout(0); // the session watchdog takes over
            if (!s.dryRun) { // dry run never touches the target folder (not even .kbackup)
                targets.ensureDirs(t);
                targets.cleanTmp(t);
            }
            if (!t.indexed()) index.scan(t, st.backupType());
            else if (st.backupType() == BackupType.MIRROR && runs.countForTarget(t.id()) == 0 && files.count(t.id()) > 0)
                log.warn(user.username(), device, t.name(), "mirror backup on a target that already contains " + files.count(t.id()) + " files; files not on the source will be moved to .kbackup/deleted");
            s.touch();
        } catch (Exception e) {
            log.error(user.username(), device, t.name(), "cannot start session: " + e);
            s.runRecorded = true;
            sessions.unregister(s);
            ch.send(new TargetSelected(false, "cannot prepare target: " + e.getMessage(), null, false));
            return null;
        }
        log.info(user.username(), device, t.name(), st.mode() + " session started (" + st.backupType() + ")" + (s.dryRun ? " DRY RUN: nothing will be stored" : ""));
        ch.send(new TargetSelected(true, null, token, s.dryRun));
        return s;
    }

    private void sendInventory(MessageChannel ch, Session s) throws IOException {
        long after = 0;
        int total = 0;
        while (true) {
            List<InventoryStore.FileRec> page = files.page(s.target.id(), after, Protocol.CHUNK_ITEMS);
            List<FileEntry> entries = new ArrayList<>(page.size());
            for (InventoryStore.FileRec r : page) { entries.add(r.toEntry()); after = r.id(); }
            total += page.size();
            boolean last = page.size() < Protocol.CHUNK_ITEMS;
            ch.send(new InventoryChunk(entries, last));
            if (last) break;
        }
        s.inventorySize = total;
    }

    private void handlePlan(MessageChannel ch, Session s, PlanChunk p) throws IOException {
        if (s.mode != SessionMode.BACKUP) { ch.send(new ErrorMessage("PROTOCOL", "plan only in backup sessions")); return; }
        if (!p.deletions().isEmpty()) {
            if (s.type != BackupType.MIRROR) {
                s.plan.clear();
                ch.send(new PlanAck(false, "deletions are only allowed for mirror backups"));
                return;
            }
            if (s.guardTotal < 0) s.guardTotal = files.count(s.target.id());
            if (!p.forceDeletions()) {
                SessionSettings ss = settings.sessionSettings();
                String reason = DeletionGuard.check(false, s.guardTotal, s.deleted.get() + p.deletions().size(), ss);
                if (reason != null) {
                    s.plan.clear();
                    log.error(s.user.username(), s.device, s.target.name(), "server deletion guard: " + reason);
                    ch.send(new PlanAck(false, "deletion guard: " + reason));
                    return;
                }
            }
        }
        for (UpdateItem u : p.items()) {
            String path = PathUtil.validateOrNull(u.path());
            if (path == null) { log.warn(s.user.username(), s.device, s.target.name(), "plan item with invalid path rejected: " + u.path()); continue; }
            if (u.action() == Action.SKIP) continue;
            s.plan.put(path, u);
        }
        s.planned = s.plan.size();
        if (!p.deletions().isEmpty()) deleteFiles(s, p.deletions());
        if (p.last()) ch.send(new PlanAck(true, null));
    }

    /** Mirror: moves files to .kbackup/deleted/&lt;epoch&gt;/path (purged after the retention period). */
    private void deleteFiles(Session s, List<String> paths) {
        if (s.dryRun) {
            for (String raw : paths) {
                String p = PathUtil.validateOrNull(raw);
                if (p == null) { log.warn(s.user.username(), s.device, s.target.name(), "deletion with invalid path rejected: " + raw); continue; }
                long size = files.find(s.target.id(), p).map(InventoryStore.FileRec::size).orElse(0L);
                s.dryLog.add("DELETE", p, ".kbackup/deleted/<run>/" + p, size, "would be moved to .kbackup/deleted");
                s.deleted.incrementAndGet();
            }
            return;
        }
        Path batch = s.target.deleted().resolve(Long.toString(s.startMs));
        for (String raw : paths) {
            String p = PathUtil.validateOrNull(raw);
            if (p == null) { log.warn(s.user.username(), s.device, s.target.name(), "deletion with invalid path rejected: " + raw); continue; }
            try {
                Path src = PathUtil.resolveInside(s.target.dir(), p);
                if (Files.isRegularFile(src, LinkOption.NOFOLLOW_LINKS)) {
                    Path dst = batch.resolve(p);
                    Files.createDirectories(dst.getParent());
                    Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING);
                    pruneEmptyParents(s.target.dir(), src.getParent());
                }
                files.delete(s.target.id(), p);
                s.deleted.incrementAndGet();
                log.file(s.user.username(), s.device, s.target.name(), "DELETED " + p);
            } catch (IOException | RuntimeException e) {
                s.failed.incrementAndGet();
                log.error(s.user.username(), s.device, s.target.name(), "cannot delete " + p + ": " + e);
            }
        }
    }

    private static void pruneEmptyParents(Path root, Path dir) {
        try {
            Path realRoot = root.toRealPath();
            while (dir != null && !dir.equals(realRoot) && dir.startsWith(realRoot)) {
                try (var st = Files.list(dir)) { if (st.findAny().isPresent()) return; }
                Files.delete(dir);
                dir = dir.getParent();
            }
        } catch (IOException ignored) { }
    }

    private void finish(Session s, RunSummary sum) {
        s.runRecorded = true;
        runs.record(s.user.username(), s.device, s.target.name(), s.target.id(), s.mode.name(), s.type.name(), sum.outcome().name(),
                sum.startMs(), sum.endMs(), sum.uploaded(), sum.overwritten(), sum.conflicts(), sum.skipped(), sum.deleted(), sum.failed(), sum.bytes(),
                s.dryRun ? ("DRY RUN (nothing changed)" + (sum.message() == null || sum.message().isEmpty() ? "" : "; " + sum.message())) : sum.message(),
                s.dryRun ? s.dryLog : null);
        log.info(s.user.username(), s.device, s.target.name(), s.mode + " finished: " + sum.toLine());
    }

    private void endSession(Session s) {
        s.closeWorkers();
        try {
            if (!s.dryRun) try (var st = Files.list(s.target.tmp())) {
                st.filter(p -> p.getFileName().toString().startsWith(s.id + "-")).forEach(p -> { try { Files.deleteIfExists(p); } catch (IOException ignored) { } });
            } catch (IOException ignored) { }
            if (!s.runRecorded) {
                s.runRecorded = true;
                Outcome o = s.aborted() ? Outcome.CANCELLED : Outcome.FAILED;
                String msg = s.endReason == null ? "session ended without summary" : s.endReason;
                runs.record(s.user.username(), s.device, s.target.name(), s.target.id(), s.mode.name(), s.type.name(), o.name(), s.startMs,
                        System.currentTimeMillis(), s.uploaded.get(), s.overwritten.get(), s.conflicts.get(), 0, s.deleted.get(), s.failed.get(), s.bytes.get(),
                        s.dryRun ? "DRY RUN (nothing changed); " + msg : msg, s.dryRun ? s.dryLog : null);
                log.warn(s.user.username(), s.device, s.target.name(), s.mode + " " + o + ": " + msg);
            }
        } finally {
            sessions.unregister(s);
        }
    }

    // ------------------------------------------------------------------ worker

    private void worker(Socket socket, MessageChannel ch, WorkerHello w) throws IOException {
        Session s = sessions.byToken(w.token());
        if (s == null || s.killed) { ch.send(new WorkerReady(false, "invalid or expired session token")); return; }
        socket.setSoTimeout(0);
        s.workers.add(ch);
        try {
            s.touch();
            ch.send(new WorkerReady(true, null));
            while (true) {
                Message m = ch.receive();
                s.touch();
                if (m instanceof FileBegin fb) {
                    if (s.mode != SessionMode.BACKUP) {
                        FileTransfer.receive(ch, fb, OutputStream.nullOutputStream(), s::aborted, null);
                        ch.send(new FileResult(false, "uploads not allowed in a restore session"));
                    } else ch.send(s.dryRun ? dryUpload(s, ch, fb) : upload(s, ch, fb));
                } else if (m instanceof DownloadRequest d) {
                    if (s.mode != SessionMode.RESTORE) ch.send(new ErrorMessage("PROTOCOL", "downloads only in restore sessions"));
                    else download(s, ch, d);
                } else if (m instanceof Ping) ch.send(new Pong());
                else ch.send(new ErrorMessage("PROTOCOL", "unexpected message " + m.type()));
            }
        } finally {
            s.workers.remove(ch);
        }
    }

    /** Dry-run capture: keeps only the first {@link #DRY_HEAD_MAX} bytes in memory (for EXIF), counts and discards the rest. */
    static final int DRY_HEAD_MAX = 4 * 1024 * 1024;

    static final class HeadBuffer extends OutputStream {
        private final java.io.ByteArrayOutputStream head = new java.io.ByteArrayOutputStream();
        long total;
        @Override public void write(int b) { if (head.size() < DRY_HEAD_MAX) head.write(b); total++; }
        @Override public void write(byte[] b, int off, int len) {
            int keep = Math.min(len, DRY_HEAD_MAX - head.size());
            if (keep > 0) head.write(b, off, keep);
            total += len;
        }
        byte[] head() { return head.toByteArray(); }
    }

    /**
     * Dry run upload: the data is received and fully verified (block CRCs, size, whole-file CRC) but discarded; only the head
     * (up to 4 MB) is kept in memory for EXIF. Decides what the real run would do (same rules as {@link #place}, read-only)
     * and records it. Nothing is written under the target.
     */
    private FileResult dryUpload(Session s, MessageChannel ch, FileBegin fb) throws IOException {
        String path = PathUtil.validateOrNull(fb.path());
        UpdateItem item = path == null ? null : s.plan.get(path);
        HeadBuffer buf = new HeadBuffer();
        FileTransfer.ReceiveResult r = FileTransfer.receive(ch, fb, buf, s::aborted, null);
        if (item == null) {
            s.failed.incrementAndGet();
            String why = path == null ? "invalid path" : "file not in update plan";
            log.warn(s.user.username(), s.device, s.target.name(), "dry run upload rejected (" + why + "): " + fb.path());
            return new FileResult(false, why);
        }
        if (!r.ok()) {
            s.failed.incrementAndGet();
            log.warn(s.user.username(), s.device, s.target.name(), "dry run upload failed verification: " + path + ": " + r.error());
            return new FileResult(false, r.error());
        }
        try {
            TargetService.Target t = s.target;
            long created = fb.createdMs(), mod = fb.modifiedMs();
            String dest = path, detail = null;
            InventoryStore.FileRec matched;
            if (s.type == BackupType.DATE_ORDERED) {
                matched = files.findBySource(t.id(), path).orElse(null);
                Long exif = ExifReader.captureMs(buf.head(), path, settings.zone());
                long ref = DatePaths.referenceDate(exif, created, mod);
                dest = DatePaths.destination(settings.sessionSettings().dateGrouping(), ref, settings.zone(), path);
                if (exif != null) detail = "date folder from EXIF";
                else if (ExifReader.isImage(path) && buf.total > DRY_HEAD_MAX)
                    detail = "date folder from file time (image larger than " + (DRY_HEAD_MAX >> 20) + " MB, EXIF not read in dry run; a live run may differ)";
                else detail = "date folder from file time";
            } else matched = files.find(t.id(), dest).orElse(null);
            String conflict = null;
            if (item.action() == Action.CONFLICT) conflict = "target is newer and size differs";
            else {
                boolean destExists = Files.exists(PathUtil.resolveInside(t.dir(), dest), LinkOption.NOFOLLOW_LINKS);
                if (s.type == BackupType.DATE_ORDERED) {
                    boolean sameFile = matched != null && matched.path().equals(dest);
                    if (!sameFile && (destExists || files.find(t.id(), dest).isPresent())) conflict = "a different file with this name exists in the destination date folder";
                } else if (matched == null && destExists) conflict = "file exists on the server but was not known";
            }
            if (conflict != null) {
                s.dryLog.add("CONFLICT", path, matched != null ? matched.path() : dest, fb.size(), conflict);
                s.conflicts.incrementAndGet();
                return new FileResult(true, "dry run: would be stored as conflict (" + conflict + ")");
            }
            boolean overwrite = matched != null;
            if (overwrite && !matched.path().equals(dest)) detail = (detail == null ? "" : detail + "; ") + "would move from " + matched.path();
            s.dryLog.add(overwrite ? "OVERWRITE" : "UPLOAD", path, dest, fb.size(), detail);
            if (overwrite) s.overwritten.incrementAndGet(); else s.uploaded.incrementAndGet();
            s.bytes.addAndGet(fb.size());
            log.file(s.user.username(), s.device, t.name(), "DRY RUN " + (overwrite ? "would OVERWRITE " : "would UPLOAD ") + path + " -> " + dest);
            return new FileResult(true, "dry run: would " + (overwrite ? "overwrite" : "upload"));
        } catch (RuntimeException e) {
            s.failed.incrementAndGet();
            return new FileResult(false, "dry run check failed: " + e.getMessage());
        }
    }

    private FileResult upload(Session s, MessageChannel ch, FileBegin fb) throws IOException {
        String path = PathUtil.validateOrNull(fb.path());
        UpdateItem item = path == null ? null : s.plan.get(path);
        if (item == null) {
            FileTransfer.receive(ch, fb, OutputStream.nullOutputStream(), s::aborted, null);
            s.failed.incrementAndGet();
            String why = path == null ? "invalid path" : "file not in update plan";
            log.warn(s.user.username(), s.device, s.target.name(), "upload rejected (" + why + "): " + fb.path());
            return new FileResult(false, why);
        }
        Path tmp = s.target.tmp().resolve(s.id + "-" + s.tmpCounter.incrementAndGet() + ".part");
        try {
            FileTransfer.ReceiveResult r;
            try (OutputStream o = new BufferedOutputStream(Files.newOutputStream(tmp))) {
                r = FileTransfer.receive(ch, fb, o, s::aborted, null);
            }
            if (!r.ok()) {
                s.failed.incrementAndGet();
                log.warn(s.user.username(), s.device, s.target.name(), "upload failed: " + path + ": " + r.error());
                return new FileResult(false, r.error());
            }
            if (s.aborted()) return new FileResult(false, "session aborted");
            try {
                synchronized (s.finalizeLock) {
                    return place(s, item, path, tmp, fb);
                }
            } catch (IOException | RuntimeException e) {
                s.failed.incrementAndGet();
                log.error(s.user.username(), s.device, s.target.name(), "cannot store " + path + ": " + e);
                return new FileResult(false, "cannot store file: " + e.getMessage());
            }
        } finally {
            try { Files.deleteIfExists(tmp); } catch (IOException ignored) { }
        }
    }

    /** Final placement (plan 9.3 step 9) with conflict decisions (plan 7, 8). */
    private FileResult place(Session s, UpdateItem item, String path, Path tmp, FileBegin fb) throws IOException {
        TargetService.Target t = s.target;
        long created = fb.createdMs(), mod = fb.modifiedMs(), size = fb.size();
        ZoneId zone = settings.zone();
        String dest;
        long ref = mod;
        InventoryStore.FileRec matched = null;
        if (s.type == BackupType.DATE_ORDERED) {
            matched = files.findBySource(t.id(), path).orElse(null);
            Long exif = ExifReader.captureMs(tmp, path, zone);
            ref = DatePaths.referenceDate(exif, created, mod);
            SessionSettings ss = settings.sessionSettings();
            dest = DatePaths.destination(ss.dateGrouping(), ref, zone, path);
        } else {
            dest = path;
            matched = files.find(t.id(), dest).orElse(null);
        }
        String conflictReason = null;
        String conflictExisting = dest;
        if (item.action() == Action.CONFLICT) {
            conflictReason = "target is newer and size differs";
            if (matched != null) conflictExisting = matched.path();
        } else {
            Path destFile = PathUtil.resolveInside(t.dir(), dest);
            boolean destExists = Files.exists(destFile, LinkOption.NOFOLLOW_LINKS);
            boolean destIndexed = files.find(t.id(), dest).isPresent();
            if (s.type == BackupType.DATE_ORDERED) {
                boolean sameFile = matched != null && matched.path().equals(dest);
                if (!sameFile && (destExists || destIndexed)) conflictReason = "a different file with this name exists in the destination date folder";
            } else if (matched == null && destExists) {
                conflictReason = "file exists on the server but was not known";
            }
        }
        if (conflictReason != null) {
            conflicts.add(t, tmp, conflictExisting, path, size, created, mod, ref, conflictReason, s.device);
            s.conflicts.incrementAndGet();
            log.warn(s.user.username(), s.device, t.name(), "conflict: " + path + " (" + conflictReason + ")");
            return new FileResult(true, "conflict");
        }
        Path destFile = PathUtil.resolveInside(t.dir(), dest);
        Files.createDirectories(destFile.getParent());
        try {
            Files.move(tmp, destFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, destFile, StandardCopyOption.REPLACE_EXISTING);
        }
        ConflictService.applyTimes(destFile, created, mod);
        files.upsert(t.id(), dest, path, size, created, mod, ref);
        boolean overwrite = matched != null;
        if (matched != null && !matched.path().equals(dest)) { // reference date changed: file moved to the new date folder
            try {
                Path old = PathUtil.resolveInside(t.dir(), matched.path());
                Files.deleteIfExists(old);
                pruneEmptyParents(t.dir(), old.getParent());
            } catch (IOException | RuntimeException e) {
                log.warn(s.user.username(), s.device, t.name(), "cannot remove old copy " + matched.path() + ": " + e);
            }
            files.delete(t.id(), matched.path());
        }
        if (overwrite) s.overwritten.incrementAndGet(); else s.uploaded.incrementAndGet();
        s.bytes.addAndGet(size);
        log.file(s.user.username(), s.device, t.name(), (overwrite ? "OVERWRITTEN " : "UPLOADED ") + path + " -> " + dest);
        return new FileResult(true, overwrite ? "overwritten" : "stored");
    }

    private void download(Session s, MessageChannel ch, DownloadRequest d) throws IOException {
        String p = PathUtil.validateOrNull(d.path());
        if (p == null) { ch.send(new ErrorMessage("BAD_PATH", "invalid path")); return; }
        Optional<InventoryStore.FileRec> rec = files.find(s.target.id(), p);
        Path f = null;
        if (rec.isPresent()) {
            try { f = PathUtil.resolveInside(s.target.dir(), p); } catch (RuntimeException e) { f = null; }
        }
        if (f == null || !Files.isRegularFile(f)) { ch.send(new ErrorMessage("NOT_FOUND", p)); s.failed.incrementAndGet(); return; }
        long size = Files.size(f);
        try (InputStream in = new BufferedInputStream(Files.newInputStream(f))) {
            FileTransfer.send(ch, p, size, rec.get().createdMs(), rec.get().modifiedMs(), in, s::aborted, s.bytes::addAndGet);
        } catch (IOException e) {
            s.failed.incrementAndGet();
            throw e;
        }
        s.uploaded.incrementAndGet(); // downloaded files
        if (s.dryRun) { // data was really sent (the client verifies and discards it)
            s.dryLog.add("DOWNLOAD", p, rec.get().toEntry().restorePath(), size, null);
            return;
        }
        log.file(s.user.username(), s.device, s.target.name(), "DOWNLOADED " + p);
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
