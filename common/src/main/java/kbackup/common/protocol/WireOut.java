package kbackup.common.protocol;

import kbackup.common.model.FileEntry;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Binary writer for message payloads (big endian, strings = int length + UTF-8, -1 = null). */
public final class WireOut {
    private final ByteArrayOutputStream bos = new ByteArrayOutputStream();
    private final DataOutputStream out = new DataOutputStream(bos);

    public WireOut writeByte(int v) { try { out.writeByte(v); } catch (IOException e) { throw new UncheckedIOException(e); } return this; }
    public WireOut writeBool(boolean v) { return writeByte(v ? 1 : 0); }
    public WireOut writeInt(int v) { try { out.writeInt(v); } catch (IOException e) { throw new UncheckedIOException(e); } return this; }
    public WireOut writeLong(long v) { try { out.writeLong(v); } catch (IOException e) { throw new UncheckedIOException(e); } return this; }

    public WireOut writeString(String s) {
        if (s == null) return writeInt(-1);
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        writeInt(b.length);
        bos.write(b, 0, b.length);
        return this;
    }

    public WireOut writeBytes(byte[] b) { return writeBytes(b, 0, b.length); }

    public WireOut writeBytes(byte[] b, int off, int len) {
        writeInt(len);
        bos.write(b, off, len);
        return this;
    }

    public WireOut writeStrings(List<String> l) {
        writeInt(l.size());
        for (String s : l) writeString(s);
        return this;
    }

    public WireOut writeEntry(FileEntry e) {
        return writeString(e.path()).writeString(e.sourcePath()).writeLong(e.size()).writeLong(e.createdMs()).writeLong(e.modifiedMs());
    }

    public byte[] toByteArray() { return bos.toByteArray(); }
}
