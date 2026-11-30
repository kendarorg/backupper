package kbackup.common.protocol;

import kbackup.common.model.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * All protocol messages.
 *
 * <pre>
 * Control connection (client -> server unless noted):
 *   Hello <-> Hello                     version exchange (both sides send first-thing; server answers Error on mismatch)
 *   Login                               -> LoginResult (server), then Settings (server) when ok
 *   ListTargets                         -> TargetList
 *   SelectTarget(name, mode, type)      -> TargetSelected (ok + 16-byte session token) ; lock acquired
 *   InventoryRequest                    -> InventoryChunk* (last=true on final chunk)
 *   PlanChunk* (last=true on final)     -> PlanAck            (backup only)
 *   Ping -> Pong ; Cancel -> Cancelled ; Finish(summary) -> FinishAck
 *   Cancelled may also arrive unsolicited (admin kill / timeout), Error on failures.
 * Worker connection (Hello exchange first):
 *   WorkerHello(token) -> WorkerReady
 *   upload:   FileBegin, FileBlock*, FileEnd  -> FileResult   (or FileAbort from client)
 *   download: DownloadRequest(path) -> FileBegin, FileBlock*, FileEnd   (or FileAbort/Error if it cannot be sent)
 * Dry run (TargetSelected.dryRun=true; required field): the wire traffic is IDENTICAL to a live
 *   run (all blocks are sent and verified); the server discards uploaded data instead of storing it, and the restoring client
 *   discards downloaded data instead of writing it. The flag is only used for labelling and for the client not writing locally.
 * </pre>
 */
public final class Messages {
    private Messages() {}

    public record Hello(int version, String software) implements Message {
        public MessageType type() { return MessageType.HELLO; }
        public void write(WireOut o) { o.writeInt(version).writeString(software); }
    }

    public record ErrorMessage(String code, String message) implements Message {
        public MessageType type() { return MessageType.ERROR; }
        public void write(WireOut o) { o.writeString(code).writeString(message); }
    }

    public record Login(String user, String password, String deviceId) implements Message {
        public MessageType type() { return MessageType.LOGIN; }
        public void write(WireOut o) { o.writeString(user).writeString(password).writeString(deviceId); }
    }

    public record LoginResult(boolean ok, String message) implements Message {
        public MessageType type() { return MessageType.LOGIN_RESULT; }
        public void write(WireOut o) { o.writeBool(ok).writeString(message); }
    }

    public record Settings(SessionSettings settings) implements Message {
        public MessageType type() { return MessageType.SETTINGS; }
        public void write(WireOut o) {
            SessionSettings s = settings;
            o.writeStrings(s.excludePatterns()).writeInt(s.parallelism()).writeString(s.compression()).writeString(s.encryption())
                    .writeBool(s.dateGrouping().year()).writeBool(s.dateGrouping().month()).writeBool(s.dateGrouping().day())
                    .writeInt(s.mirrorGuardPercent()).writeInt(s.mirrorGuardMinFiles()).writeInt(s.inactivityTimeoutSec())
                    .writeString(s.timezone());
        }
    }

    public record ListTargets() implements Message {
        public MessageType type() { return MessageType.LIST_TARGETS; }
        public void write(WireOut o) {}
    }

    public record TargetList(List<Target> targets) implements Message {
        public MessageType type() { return MessageType.TARGET_LIST; }
        public void write(WireOut o) {
            o.writeInt(targets.size());
            for (Target t : targets) o.writeString(t.name()).writeString(t.description());
        }
    }

    public record SelectTarget(String targetName, SessionMode mode, BackupType backupType) implements Message {
        public MessageType type() { return MessageType.SELECT_TARGET; }
        public void write(WireOut o) { o.writeString(targetName).writeInt(mode.id()).writeInt(backupType.id()); }
    }

    /**
     * @param token 16 random bytes for worker connections (null when not ok)
     * @param dryRun the server runs this session in DRY RUN mode,
     *               i.e. it verifies but discards uploaded data, stores nothing and only
     *               records the planned actions; file data is still transferred (restore: client verifies and discards it)
     */
    public record TargetSelected(boolean ok, String message, byte[] token, boolean dryRun) implements Message {
        public MessageType type() { return MessageType.TARGET_SELECTED; }
        public void write(WireOut o) { o.writeBool(ok).writeString(message).writeBytes(token == null ? new byte[0] : token).writeBool(dryRun); }
    }

    public record InventoryRequest() implements Message {
        public MessageType type() { return MessageType.INVENTORY_REQUEST; }
        public void write(WireOut o) {}
    }

    public record InventoryChunk(List<FileEntry> entries, boolean last) implements Message {
        public MessageType type() { return MessageType.INVENTORY_CHUNK; }
        public void write(WireOut o) {
            o.writeInt(entries.size());
            for (FileEntry e : entries) o.writeEntry(e);
            o.writeBool(last);
        }
    }

    /** Update list chunk: files to upload and (mirror) target paths to move to .kbackup/deleted. */
    public record PlanChunk(List<UpdateItem> items, List<String> deletions, boolean last, boolean forceDeletions) implements Message {
        public PlanChunk(List<UpdateItem> items, List<String> deletions, boolean last) { this(items, deletions, last, false); }
        public MessageType type() { return MessageType.PLAN_CHUNK; }
        public void write(WireOut o) {
            o.writeInt(items.size());
            for (UpdateItem i : items) o.writeString(i.path()).writeInt(i.action().id()).writeLong(i.size()).writeLong(i.createdMs()).writeLong(i.modifiedMs());
            o.writeStrings(deletions).writeBool(last).writeBool(forceDeletions);
        }
    }

    public record PlanAck(boolean ok, String message) implements Message {
        public MessageType type() { return MessageType.PLAN_ACK; }
        public void write(WireOut o) { o.writeBool(ok).writeString(message); }
    }

    public record Cancel() implements Message {
        public MessageType type() { return MessageType.CANCEL; }
        public void write(WireOut o) {}
    }

    public record Cancelled(String reason) implements Message {
        public MessageType type() { return MessageType.CANCELLED; }
        public void write(WireOut o) { o.writeString(reason); }
    }

    public record Finish(RunSummary summary) implements Message {
        public MessageType type() { return MessageType.FINISH; }
        public void write(WireOut o) {
            RunSummary s = summary;
            o.writeInt(s.outcome().id()).writeLong(s.startMs()).writeLong(s.endMs()).writeInt(s.uploaded()).writeInt(s.overwritten())
                    .writeInt(s.conflicts()).writeInt(s.skipped()).writeInt(s.deleted()).writeInt(s.failed()).writeLong(s.bytes())
                    .writeString(s.message()).writeBool(s.dryRun());
        }
    }

    public record FinishAck() implements Message {
        public MessageType type() { return MessageType.FINISH_ACK; }
        public void write(WireOut o) {}
    }

    public record Ping() implements Message {
        public MessageType type() { return MessageType.PING; }
        public void write(WireOut o) {}
    }

    public record Pong() implements Message {
        public MessageType type() { return MessageType.PONG; }
        public void write(WireOut o) {}
    }

    public record WorkerHello(byte[] token) implements Message {
        public MessageType type() { return MessageType.WORKER_HELLO; }
        public void write(WireOut o) { o.writeBytes(token); }
    }

    public record WorkerReady(boolean ok, String message) implements Message {
        public MessageType type() { return MessageType.WORKER_READY; }
        public void write(WireOut o) { o.writeBool(ok).writeString(message); }
    }

    /** First message of a file transfer: declares total size and block count. {@code path} is relative (source path for uploads, target path for downloads). */
    public record FileBegin(String path, long size, int blockCount, long createdMs, long modifiedMs) implements Message {
        public MessageType type() { return MessageType.FILE_BEGIN; }
        public void write(WireOut o) { o.writeString(path).writeLong(size).writeInt(blockCount).writeLong(createdMs).writeLong(modifiedMs); }
    }

    public record FileBlock(int index, long crc32, byte[] data) implements Message {
        public MessageType type() { return MessageType.FILE_BLOCK; }
        public void write(WireOut o) { o.writeInt(index).writeLong(crc32).writeBytes(data); }
    }

    /** Last message of a file transfer: whole-file CRC32. */
    public record FileEnd(long crc32) implements Message {
        public MessageType type() { return MessageType.FILE_END; }
        public void write(WireOut o) { o.writeLong(crc32); }
    }

    public record FileAbort(String reason) implements Message {
        public MessageType type() { return MessageType.FILE_ABORT; }
        public void write(WireOut o) { o.writeString(reason); }
    }

    /** Server's verdict for an uploaded file. */
    public record FileResult(boolean ok, String message) implements Message {
        public MessageType type() { return MessageType.FILE_RESULT; }
        public void write(WireOut o) { o.writeBool(ok).writeString(message); }
    }

    public record DownloadRequest(String path) implements Message {
        public MessageType type() { return MessageType.DOWNLOAD_REQUEST; }
        public void write(WireOut o) { o.writeString(path); }
    }

    /** Decodes a payload (starting at {@code off}) of the given type. */
    public static Message read(MessageType t, byte[] buf, int off) throws IOException {
        WireIn i = new WireIn(buf, off);
        switch (t) {
            case HELLO: return new Hello(i.readInt(), i.readString());
            case ERROR: return new ErrorMessage(i.readString(), i.readString());
            case LOGIN: return new Login(i.readString(), i.readString(), i.readString());
            case LOGIN_RESULT: return new LoginResult(i.readBool(), i.readString());
            case SETTINGS: {
                List<String> ex = i.readStrings();
                int par = i.readInt();
                String comp = i.readString(), enc = i.readString();
                boolean y = i.readBool(), m = i.readBool(), d = i.readBool();
                int pct = i.readInt(), min = i.readInt(), to = i.readInt();
                String tz = i.readString();
                if (!y && !m && !d) throw new ProtocolException("invalid date grouping");
                return new Settings(new SessionSettings(ex, par, comp, enc, new DateGrouping(y, m, d), pct, min, to, tz));
            }
            case LIST_TARGETS: return new ListTargets();
            case TARGET_LIST: {
                int n = i.readCount();
                List<Target> l = new ArrayList<>(n);
                for (int k = 0; k < n; k++) {
                    String name = i.readString(), desc = i.readString();
                    if (name == null || name.isEmpty()) throw new ProtocolException("bad target");
                    l.add(new Target(name, desc));
                }
                return new TargetList(l);
            }
            case SELECT_TARGET: return new SelectTarget(i.readString(), decodeMode(i.readInt()), decodeType(i.readInt()));
            case TARGET_SELECTED: {
                boolean ok = i.readBool();
                String msg = i.readString();
                byte[] tok = i.readBytes();
                return new TargetSelected(ok, msg, tok, i.readBool());
            }
            case INVENTORY_REQUEST: return new InventoryRequest();
            case INVENTORY_CHUNK: {
                int n = i.readCount();
                List<FileEntry> l = new ArrayList<>(n);
                for (int k = 0; k < n; k++) l.add(i.readEntry());
                return new InventoryChunk(l, i.readBool());
            }
            case PLAN_CHUNK: {
                int n = i.readCount();
                List<UpdateItem> l = new ArrayList<>(n);
                for (int k = 0; k < n; k++) {
                    String p = i.readString();
                    Action a;
                    try { a = Action.fromId(i.readInt()); } catch (IllegalArgumentException e) { throw new ProtocolException(e.getMessage()); }
                    l.add(new UpdateItem(p, a, i.readLong(), i.readLong(), i.readLong()));
                }
                List<String> del = i.readStrings();
                boolean lastChunk = i.readBool();
                return new PlanChunk(l, del, lastChunk, i.readBool());
            }
            case PLAN_ACK: return new PlanAck(i.readBool(), i.readString());
            case CANCEL: return new Cancel();
            case CANCELLED: return new Cancelled(i.readString());
            case FINISH: {
                Outcome oc;
                try { oc = Outcome.fromId(i.readInt()); } catch (IllegalArgumentException e) { throw new ProtocolException(e.getMessage()); }
                long st = i.readLong(), en = i.readLong();
                int up = i.readInt(), ov = i.readInt(), co = i.readInt(), sk = i.readInt(), de = i.readInt(), fa = i.readInt();
                long by = i.readLong();
                String msg = i.readString();
                return new Finish(new RunSummary(oc, st, en, up, ov, co, sk, de, fa, by, msg, i.readBool()));
            }
            case FINISH_ACK: return new FinishAck();
            case PING: return new Ping();
            case PONG: return new Pong();
            case WORKER_HELLO: return new WorkerHello(i.readBytes());
            case WORKER_READY: return new WorkerReady(i.readBool(), i.readString());
            case FILE_BEGIN: return new FileBegin(i.readString(), i.readLong(), i.readInt(), i.readLong(), i.readLong());
            case FILE_BLOCK: return new FileBlock(i.readInt(), i.readLong(), i.readBytes());
            case FILE_END: return new FileEnd(i.readLong());
            case FILE_ABORT: return new FileAbort(i.readString());
            case FILE_RESULT: return new FileResult(i.readBool(), i.readString());
            case DOWNLOAD_REQUEST: return new DownloadRequest(i.readString());
            default: throw new ProtocolException("unhandled type " + t);
        }
    }

    private static SessionMode decodeMode(int id) throws ProtocolException {
        try { return SessionMode.fromId(id); } catch (IllegalArgumentException e) { throw new ProtocolException(e.getMessage()); }
    }

    private static BackupType decodeType(int id) throws ProtocolException {
        try { return BackupType.fromId(id); } catch (IllegalArgumentException e) { throw new ProtocolException(e.getMessage()); }
    }
}
