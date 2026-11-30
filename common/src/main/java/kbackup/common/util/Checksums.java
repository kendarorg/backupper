package kbackup.common.util;

import java.util.zip.CRC32;

/** CRC32 helpers. Values are unsigned 32-bit stored in a long. */
public final class Checksums {
    private Checksums() {}

    public static long crc32(byte[] data) { return crc32(data, 0, data.length); }

    public static long crc32(byte[] data, int off, int len) {
        CRC32 c = new CRC32();
        c.update(data, off, len);
        return c.getValue();
    }
}
