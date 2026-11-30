package kbackup.common.compress;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/** zip (deflate) compression. */
public final class ZipCompressor implements Compressor {
    public static final int ID = 1;
    @Override public int id() { return ID; }
    @Override public String name() { return "zip"; }

    @Override public byte[] compress(byte[] data) {
        Deflater d = new Deflater(Deflater.DEFAULT_COMPRESSION);
        try {
            d.setInput(data);
            d.finish();
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(64, data.length / 2));
            byte[] buf = new byte[8192];
            while (!d.finished()) out.write(buf, 0, d.deflate(buf));
            return out.toByteArray();
        } finally { d.end(); }
    }

    @Override public byte[] decompress(byte[] data, int maxSize) throws IOException {
        Inflater inf = new Inflater();
        try {
            inf.setInput(data);
            ByteArrayOutputStream out = new ByteArrayOutputStream(data.length * 2);
            byte[] buf = new byte[8192];
            while (!inf.finished()) {
                int n = inf.inflate(buf);
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) throw new IOException("truncated compressed data");
                out.write(buf, 0, n);
                if (out.size() > maxSize) throw new IOException("decompressed data too large");
            }
            return out.toByteArray();
        } catch (DataFormatException e) {
            throw new IOException("bad compressed data: " + e.getMessage(), e);
        } finally { inf.end(); }
    }
}
