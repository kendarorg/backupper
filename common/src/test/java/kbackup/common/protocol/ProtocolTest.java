package kbackup.common.protocol;

import kbackup.common.compress.Compressors;
import kbackup.common.crypto.Encryption;
import kbackup.common.model.*;
import kbackup.common.protocol.Messages.*;
import kbackup.common.util.Checksums;
import org.junit.jupiter.api.Test;

import java.io.*;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class ProtocolTest {

    private static Message transfer(Message m) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        MessageChannel w = new MessageChannel(new ByteArrayInputStream(new byte[0]), bos, () -> {});
        w.send(m);
        MessageChannel r = new MessageChannel(new ByteArrayInputStream(bos.toByteArray()), new ByteArrayOutputStream(), () -> {});
        return r.receive();
    }

    @Test void allMessagesRoundTrip() throws IOException {
        List<Message> msgs = List.of(
                new Hello(1, "x"), new ErrorMessage("E", "msg \u00e4"), new Login("u", "p", "dev"), new LoginResult(true, null),
                new Settings(new SessionSettings(List.of("*.tmp"), 3, "zip", "plain", new DateGrouping(true, false, true), 30, 50, 900, "Europe/Berlin")),
                new ListTargets(), new TargetList(List.of(new Target("images", "Pics"), new Target("docs", null))),
                new SelectTarget("images", SessionMode.RESTORE, BackupType.MIRROR),
                new TargetSelected(true, "ok", new byte[]{1, 2, 3}, false),
                new InventoryRequest(),
                new InventoryChunk(List.of(new FileEntry("a/b", null, 5, 6, 7), new FileEntry("c", "d", 1L << 40, 2, 3)), true),
                new PlanChunk(List.of(new UpdateItem("a", Action.OVERWRITE, 1, 2, 3)), List.of("x", "y"), false),
                new PlanAck(false, "no"), new Cancel(), new Cancelled("killed"),
                new Finish(new RunSummary(Outcome.PARTIAL, 1, 2, 3, 4, 5, 6, 7, 8, 9, "m", false)), new FinishAck(), new Ping(), new Pong(),
                new WorkerHello(new byte[16]), new WorkerReady(true, null), new FileBegin("p", 123, 1, 4, 5),
                new FileBlock(0, 99, new byte[]{9, 8}), new FileEnd(0xFFFFFFFFL), new FileAbort("r"), new FileResult(true, "stored"),
                new DownloadRequest("p"));
        for (Message m : msgs) {
            Message back = transfer(m);
            assertEquals(m.type(), back.type());
            if (m instanceof TargetSelected || m instanceof WorkerHello || m instanceof FileBlock) {
                // records with arrays: compare re-encoded bytes
                WireOut a = new WireOut(), b = new WireOut();
                m.write(a); back.write(b);
                assertArrayEquals(a.toByteArray(), b.toByteArray());
            } else assertEquals(m, back, m.type().toString());
        }
    }

    @Test void dryRunFieldsRoundTrip() throws IOException {
        assertTrue(((TargetSelected) transfer(new TargetSelected(true, null, new byte[]{1}, true))).dryRun());
        assertFalse(((TargetSelected) transfer(new TargetSelected(true, null, new byte[]{1}, false))).dryRun());
        assertTrue(((Finish) transfer(new Finish(new RunSummary(Outcome.SUCCESS, 1, 2, 3, 4, 5, 6, 7, 8, 9, "m", true)))).summary().dryRun());
    }

    @Test void largeMessagesAreCompressedWhenItHelps() throws IOException {
        byte[] data = new byte[50_000]; // zeros compress very well
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        new MessageChannel(new ByteArrayInputStream(new byte[0]), bos, () -> {}).send(new FileBlock(0, 1, data));
        assertTrue(bos.size() > 50_000, "file blocks are never compressed, frame size " + bos.size());
        assertEquals(0, bos.toByteArray()[4]);
        bos.reset();
        java.util.List<kbackup.common.model.FileEntry> entries = new java.util.ArrayList<>();
        for (int i = 0; i < 500; i++) entries.add(new kbackup.common.model.FileEntry("some/folder/file-" + i + ".txt", null, 10, 1, 2));
        new MessageChannel(new ByteArrayInputStream(new byte[0]), bos, () -> {}).send(new InventoryChunk(entries, true));
        assertTrue(bos.size() < 5000, "frame size " + bos.size());
        byte[] frame = bos.toByteArray();
        assertEquals(Compressors.ZIP.id(), frame[4]);
        InventoryChunk back = (InventoryChunk) new MessageChannel(new ByteArrayInputStream(frame), new ByteArrayOutputStream(), () -> {}).receive();
        assertEquals(entries, back.entries());

        // small message: not compressed
        bos.reset();
        new MessageChannel(new ByteArrayInputStream(new byte[0]), bos, () -> {}).send(new FileBlock(0, 1, new byte[100]));
        assertEquals(0, bos.toByteArray()[4]);

        // incompressible: stays uncompressed
        byte[] rnd = new byte[50_000];
        new Random(1).nextBytes(rnd);
        bos.reset();
        new MessageChannel(new ByteArrayInputStream(new byte[0]), bos, () -> {}).send(new FileBlock(0, 1, rnd));
        assertEquals(0, bos.toByteArray()[4]);
    }

    @Test void compressionDisabled() throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        MessageChannel w = new MessageChannel(new ByteArrayInputStream(new byte[0]), bos, () -> {});
        w.setCompressor(null);
        w.send(new FileBlock(0, 1, new byte[50_000]));
        assertEquals(0, bos.toByteArray()[4]);
    }

    @Test void pluggableEncryption() throws IOException {
        Encryption xor = new Encryption() {
            public String id() { return "xor"; }
            public byte[] encrypt(byte[] p) { byte[] r = p.clone(); for (int i = 0; i < r.length; i++) r[i] ^= 0x5a; return r; }
            public byte[] decrypt(byte[] e) { return encrypt(e); }
        };
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        MessageChannel w = new MessageChannel(new ByteArrayInputStream(new byte[0]), bos, () -> {});
        w.setEncryption(xor);
        w.send(new Login("alice", "secret", "d"));
        assertFalse(new String(bos.toByteArray()).contains("secret"));
        MessageChannel r = new MessageChannel(new ByteArrayInputStream(bos.toByteArray()), new ByteArrayOutputStream(), () -> {});
        r.setEncryption(xor);
        assertEquals(new Login("alice", "secret", "d"), r.receive());
    }

    @Test void badFramesRejected() {
        assertThrows(ProtocolException.class, () -> new MessageChannel(new ByteArrayInputStream(new byte[]{0x7f, 0, 0, 0}), new ByteArrayOutputStream(), () -> {}).receive());
        assertThrows(ProtocolException.class, () -> new MessageChannel(new ByteArrayInputStream(new byte[]{0, 0, 0, 2, 0, 99}), new ByteArrayOutputStream(), () -> {}).receive());
        assertThrows(EOFException.class, () -> new MessageChannel(new ByteArrayInputStream(new byte[]{0, 0, 0, 9, 0}), new ByteArrayOutputStream(), () -> {}).receive());
        assertThrows(ProtocolException.class, () -> new MessageChannel(new ByteArrayInputStream(new byte[]{0, 0, 0, 3, 0, 1, 5}), new ByteArrayOutputStream(), () -> {}).receive()); // truncated Hello
    }

    @Test void expectMapsErrors() {
        assertThrows(RemoteException.class, () -> MessageChannel.cast(new ErrorMessage("X", "y"), Pong.class));
        assertThrows(SessionAbortedException.class, () -> MessageChannel.cast(new Cancelled("k"), Pong.class));
        assertThrows(ProtocolException.class, () -> MessageChannel.cast(new Ping(), Pong.class));
    }

    // ---- file transfer
    /** Records messages sent into a list via a loopback channel pair. */
    private static List<Message> capture(byte[] content, long declaredSize) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        MessageChannel w = new MessageChannel(new ByteArrayInputStream(new byte[0]), bos, () -> {});
        FileTransfer.send(w, "f", declaredSize, 1, 2, new ByteArrayInputStream(content), null, null);
        MessageChannel r = new MessageChannel(new ByteArrayInputStream(bos.toByteArray()), new ByteArrayOutputStream(), () -> {});
        java.util.ArrayList<Message> l = new java.util.ArrayList<>();
        while (true) {
            try { l.add(r.receive()); } catch (EOFException e) { return l; }
        }
    }

    private static MessageChannel feed(List<Message> msgs) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        MessageChannel w = new MessageChannel(new ByteArrayInputStream(new byte[0]), bos, () -> {});
        for (Message m : msgs) w.send(m);
        return new MessageChannel(new ByteArrayInputStream(bos.toByteArray()), new ByteArrayOutputStream(), () -> {});
    }

    private static FileTransfer.ReceiveResult recv(List<Message> msgs, ByteArrayOutputStream sink) throws IOException {
        MessageChannel r = feed(msgs.subList(1, msgs.size()));
        return FileTransfer.receive(r, (FileBegin) msgs.get(0), sink, null, null);
    }

    @Test void multiBlockTransfer() throws IOException {
        byte[] data = new byte[Protocol.BLOCK_SIZE * 2 + 5];
        new Random(2).nextBytes(data);
        List<Message> msgs = capture(data, data.length);
        FileBegin b = (FileBegin) msgs.get(0);
        assertEquals(3, b.blockCount());
        assertEquals(data.length, b.size());
        assertEquals(5, msgs.size());
        assertEquals(Checksums.crc32(data), ((FileEnd) msgs.get(4)).crc32());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        FileTransfer.ReceiveResult rr = recv(msgs, out);
        assertTrue(rr.ok(), rr.error());
        assertArrayEquals(data, out.toByteArray());
    }

    @Test void emptyAndExactBlockFiles() throws IOException {
        for (int n : new int[]{0, 1, Protocol.BLOCK_SIZE, Protocol.BLOCK_SIZE + 1}) {
            byte[] d = new byte[n];
            new Random(n).nextBytes(d);
            List<Message> msgs = capture(d, n);
            assertEquals(Protocol.blockCount(n), ((FileBegin) msgs.get(0)).blockCount());
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            assertTrue(recv(msgs, out).ok());
            assertArrayEquals(d, out.toByteArray());
        }
    }

    @Test void corruptionDetected() throws IOException {
        byte[] data = new byte[Protocol.BLOCK_SIZE + 10];
        new Random(3).nextBytes(data);
        List<Message> good = capture(data, data.length);

        // corrupted block data
        List<Message> m = new java.util.ArrayList<>(good);
        FileBlock b1 = (FileBlock) m.get(1);
        byte[] bad = b1.data().clone(); bad[0] ^= 1;
        m.set(1, new FileBlock(b1.index(), b1.crc32(), bad));
        assertFalse(recv(m, new ByteArrayOutputStream()).ok());

        // missing block
        m = new java.util.ArrayList<>(good);
        m.remove(1);
        FileTransfer.ReceiveResult rr = recv(m, new ByteArrayOutputStream());
        assertFalse(rr.ok());

        // wrong whole-file crc
        m = new java.util.ArrayList<>(good);
        m.set(3, new FileEnd(12345));
        assertFalse(recv(m, new ByteArrayOutputStream()).ok());

        // wrong declared size
        m = new java.util.ArrayList<>(good);
        FileBegin fb = (FileBegin) m.get(0);
        m.set(0, new FileBegin(fb.path(), fb.size() - 1, fb.blockCount(), 0, 0));
        assertFalse(recv(m, new ByteArrayOutputStream()).ok());

        // abort
        m = new java.util.ArrayList<>(good.subList(0, 2));
        m.add(new FileAbort("x"));
        assertFalse(recv(m, new ByteArrayOutputStream()).ok());
    }

    @Test void drainsAfterErrorSoChannelStaysInSync() throws IOException {
        byte[] data = new byte[Protocol.BLOCK_SIZE * 2];
        List<Message> m = new java.util.ArrayList<>(capture(data, data.length));
        FileBlock b0 = (FileBlock) m.get(1);
        m.set(1, new FileBlock(0, b0.crc32() + 1, b0.data()));
        m.add(new Ping());
        MessageChannel r = feed(m.subList(1, m.size()));
        assertFalse(FileTransfer.receive(r, (FileBegin) m.get(0), new ByteArrayOutputStream(), null, null).ok());
        assertInstanceOf(Ping.class, r.receive());
    }

    @Test void senderAbortsWhenFileShrinks() throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        MessageChannel w = new MessageChannel(new ByteArrayInputStream(new byte[0]), bos, () -> {});
        assertThrows(IOException.class, () -> FileTransfer.send(w, "f", 1000, 0, 0, new ByteArrayInputStream(new byte[10]), null, null));
        MessageChannel r = new MessageChannel(new ByteArrayInputStream(bos.toByteArray()), new ByteArrayOutputStream(), () -> {});
        assertInstanceOf(FileBegin.class, r.receive());
        assertInstanceOf(FileAbort.class, r.receive());
    }
}
