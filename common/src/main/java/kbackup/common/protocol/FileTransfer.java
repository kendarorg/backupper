package kbackup.common.protocol;

import kbackup.common.protocol.Messages.*;
import kbackup.common.util.Checksums;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;
import java.util.zip.CRC32;

/**
 * Block-wise file transfer used identically for uploads (client sends) and downloads (server sends).
 * Sender: FileBegin(size, blockCount) , FileBlock(index, crc32, data)*, FileEnd(wholeFileCrc32).
 * Receiver accepts only if all block indices 0..n-1 arrived in order, each block CRC is right, size matches and
 * the whole-file CRC matches. On any integrity problem the receiver still drains to FileEnd/FileAbort so the
 * channel stays usable.
 */
public final class FileTransfer {
    private FileTransfer() {}

    /** Result of {@link #receive}. {@code error} is null when ok. */
    public record ReceiveResult(boolean ok, String error, long size, long crc32) {}

    /**
     * Sends exactly {@code size} bytes from {@code in}. If the stream ends early (file shrank) a FileAbort is sent
     * and an IOException thrown.
     *
     * @param cancelled polled between blocks; when true a FileAbort is sent and IOException("cancelled") thrown
     * @param progress  receives the number of bytes of each block sent (may be null)
     */
    public static void send(MessageChannel ch, String path, long size, long createdMs, long modifiedMs, InputStream in,
                            BooleanSupplier cancelled, LongConsumer progress) throws IOException {
        int blocks = Protocol.blockCount(size);
        ch.send(new FileBegin(path, size, blocks, createdMs, modifiedMs));
        CRC32 whole = new CRC32();
        long remaining = size;
        for (int idx = 0; idx < blocks; idx++) {
            if (cancelled != null && cancelled.getAsBoolean()) {
                ch.send(new FileAbort("cancelled"));
                throw new IOException("cancelled");
            }
            int want = (int) Math.min(Protocol.BLOCK_SIZE, remaining);
            byte[] data = new byte[want];
            int got = 0;
            try {
                while (got < want) {
                    int r = in.read(data, got, want - got);
                    if (r < 0) break;
                    got += r;
                }
            } catch (IOException e) {
                ch.send(new FileAbort("read error: " + e.getMessage()));
                throw e;
            }
            if (got < want) {
                ch.send(new FileAbort("file shorter than announced"));
                throw new IOException("file shorter than announced: " + path);
            }
            whole.update(data, 0, want);
            ch.send(new FileBlock(idx, Checksums.crc32(data), data));
            remaining -= want;
            if (progress != null) progress.accept(want);
        }
        ch.send(new FileEnd(whole.getValue()));
    }

    /**
     * Receives the rest of a transfer whose FileBegin was already read, writing data to {@code out}
     * (caller closes it, and must delete partial output when the result is not ok).
     */
    public static ReceiveResult receive(MessageChannel ch, FileBegin begin, OutputStream out, BooleanSupplier cancelled,
                                        LongConsumer progress) throws IOException {
        String error = null;
        if (begin.size() < 0 || begin.blockCount() != Protocol.blockCount(begin.size()))
            error = "inconsistent size/block count";
        CRC32 whole = new CRC32();
        long total = 0;
        int next = 0;
        while (true) {
            if (cancelled != null && cancelled.getAsBoolean()) throw new IOException("cancelled");
            Message m = ch.receive();
            if (m instanceof FileBlock b) {
                if (error != null) continue;
                if (b.index() != next) error = "block index " + b.index() + " but expected " + next;
                else if (b.data().length > Protocol.BLOCK_SIZE) error = "block too large";
                else if (Checksums.crc32(b.data()) != b.crc32()) error = "block " + b.index() + " CRC mismatch";
                else if (total + b.data().length > begin.size()) error = "more data than announced";
                if (error == null) {
                    out.write(b.data());
                    whole.update(b.data(), 0, b.data().length);
                    total += b.data().length;
                    next++;
                    if (progress != null) progress.accept(b.data().length);
                }
            } else if (m instanceof FileEnd e) {
                if (error == null) {
                    if (next != begin.blockCount()) error = "missing blocks: got " + next + " of " + begin.blockCount();
                    else if (total != begin.size()) error = "size mismatch";
                    else if (whole.getValue() != e.crc32()) error = "file CRC mismatch";
                }
                return new ReceiveResult(error == null, error, total, whole.getValue());
            } else if (m instanceof FileAbort a) {
                return new ReceiveResult(false, "aborted by sender: " + a.reason(), total, whole.getValue());
            } else {
                MessageChannel.cast(m, FileEnd.class); // throws for Error/Cancelled/unexpected
            }
        }
    }
}
