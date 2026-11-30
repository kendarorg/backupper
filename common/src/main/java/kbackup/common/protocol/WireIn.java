package kbackup.common.protocol;

import kbackup.common.model.FileEntry;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Binary reader matching {@link WireOut}. All methods throw {@link ProtocolException} on malformed data. */
public final class WireIn {
    private final byte[] buf;
    private int pos;

    public WireIn(byte[] buf, int off) { this.buf = buf; this.pos = off; }

    private void need(int n) throws ProtocolException {
        if (n < 0 || pos + n > buf.length) throw new ProtocolException("truncated message");
    }

    public int readByte() throws ProtocolException { need(1); return buf[pos++] & 0xff; }
    public boolean readBool() throws ProtocolException { return readByte() != 0; }

    public int readInt() throws ProtocolException {
        need(4);
        int v = ((buf[pos] & 0xff) << 24) | ((buf[pos + 1] & 0xff) << 16) | ((buf[pos + 2] & 0xff) << 8) | (buf[pos + 3] & 0xff);
        pos += 4;
        return v;
    }

    public long readLong() throws ProtocolException {
        long hi = readInt() & 0xffffffffL;
        long lo = readInt() & 0xffffffffL;
        return (hi << 32) | lo;
    }

    public String readString() throws ProtocolException {
        int n = readInt();
        if (n == -1) return null;
        need(n);
        String s = new String(buf, pos, n, StandardCharsets.UTF_8);
        pos += n;
        return s;
    }

    public byte[] readBytes() throws ProtocolException {
        int n = readInt();
        need(n);
        byte[] b = new byte[n];
        System.arraycopy(buf, pos, b, 0, n);
        pos += n;
        return b;
    }

    public List<String> readStrings() throws ProtocolException {
        int n = readInt();
        if (n < 0 || n > buf.length) throw new ProtocolException("bad list size");
        List<String> l = new ArrayList<>(n);
        for (int i = 0; i < n; i++) l.add(readString());
        return l;
    }

    public FileEntry readEntry() throws ProtocolException {
        return new FileEntry(readString(), readString(), readLong(), readLong(), readLong());
    }

    int readCount() throws IOException {
        int n = readInt();
        if (n < 0 || n > buf.length) throw new ProtocolException("bad list size");
        return n;
    }
}
