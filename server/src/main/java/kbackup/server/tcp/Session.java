package kbackup.server.tcp;

import kbackup.common.model.BackupType;
import kbackup.common.model.SessionMode;
import kbackup.common.model.UpdateItem;
import kbackup.common.protocol.MessageChannel;
import kbackup.common.protocol.Messages;
import kbackup.server.service.TargetService;
import kbackup.server.service.UserService;

import java.io.IOException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** A backup/restore session: owns the target lock, token and worker connections. */
public class Session {
    public final String id;
    public final UserService.User user;
    public final String device;
    public final TargetService.Target target;
    public final SessionMode mode;
    public final BackupType type;
    public final byte[] token;
    public final long startMs = System.currentTimeMillis();
    public final MessageChannel control;
    /** Dry run (fixed at session start): nothing is stored, planned actions are collected in {@link #dryLog}. */
    public final boolean dryRun;
    public final kbackup.server.service.RunService.PlanLog dryLog = new kbackup.server.service.RunService.PlanLog();
    public final Set<MessageChannel> workers = ConcurrentHashMap.newKeySet();
    public final Map<String, UpdateItem> plan = new ConcurrentHashMap<>();
    public final AtomicInteger uploaded = new AtomicInteger(), overwritten = new AtomicInteger(), conflicts = new AtomicInteger(),
            deleted = new AtomicInteger(), skipped = new AtomicInteger(), failed = new AtomicInteger(), tmpCounter = new AtomicInteger();
    public final AtomicLong bytes = new AtomicLong();
    public final Object finalizeLock = new Object();
    public volatile int planned;
    /** Mirror deletions collected from all plan chunks; executed on Finish when the run had no failures. */
    public final java.util.List<String> pendingDeletions = new java.util.ArrayList<>();
    /** The plan was refused: further plan chunks are ignored (exactly one PlanAck is sent). */
    public volatile boolean planRefused;
    /** Files on the target when the first plan chunk arrived (basis of the server-side deletion guard); -1 = not yet set. */
    public volatile int guardTotal = -1;
    public volatile int inventorySize;
    public volatile long lastActivity = System.currentTimeMillis();
    public volatile boolean killed;
    public volatile boolean cancelled;
    public volatile boolean runRecorded;
    public volatile String endReason;

    public Session(String id, UserService.User user, String device, TargetService.Target target, SessionMode mode, BackupType type,
                   byte[] token, MessageChannel control, boolean dryRun) {
        this.dryRun = dryRun;
        this.id = id;
        this.user = user;
        this.device = device;
        this.target = target;
        this.mode = mode;
        this.type = type;
        this.token = token;
        this.control = control;
    }

    public void touch() { lastActivity = System.currentTimeMillis(); }

    public String tokenHex() { return HexFormat.of().formatHex(token); }

    public boolean aborted() { return killed || cancelled; }

    /** Admin kill / timeout: tell the client, drop all connections. */
    public void kill(String reason) {
        if (killed) return;
        killed = true;
        endReason = reason;
        try { control.send(new Messages.Cancelled(reason)); } catch (IOException | RuntimeException ignored) { }
        closeAll();
    }

    public void closeWorkers() {
        for (MessageChannel w : workers) w.close();
        workers.clear();
    }

    public void closeAll() {
        closeWorkers();
        control.close();
    }

    public Map<String, Object> view() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("user", user.username());
        m.put("device", device);
        m.put("target", target.name());
        m.put("mode", mode.name());
        m.put("type", type.name());
        m.put("dryRun", dryRun);
        m.put("startMs", startMs);
        m.put("lastActivityMs", lastActivity);
        m.put("uploaded", uploaded.get());
        m.put("overwritten", overwritten.get());
        m.put("conflicts", conflicts.get());
        m.put("deleted", deleted.get());
        m.put("failed", failed.get());
        m.put("planned", mode == SessionMode.BACKUP ? planned : inventorySize);
        m.put("bytes", bytes.get());
        m.put("workers", workers.size());
        return m;
    }
}
