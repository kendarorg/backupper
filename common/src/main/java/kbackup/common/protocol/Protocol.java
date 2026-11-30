package kbackup.common.protocol;

/** Protocol constants. */
public final class Protocol {
    private Protocol() {}

    /** Protocol version; peers must announce the same version in Hello. */
    public static final int VERSION = 2;
    /** Max bytes of file data per block (100 KB). */
    public static final int BLOCK_SIZE = 100 * 1024;
    /** Frame bodies larger than this are compressed (if the compressor makes them smaller). */
    public static final int COMPRESSION_THRESHOLD = 10 * 1024;
    /** Max size of a frame body on the wire (also limits decompressed size). */
    public static final int MAX_FRAME = 16 * 1024 * 1024;
    /** Entries per InventoryChunk / items per PlanChunk. */
    public static final int CHUNK_ITEMS = 2000;
    /** Default TCP port suggestion. */
    public static final int DEFAULT_PORT = 8765;
    public static final int TOKEN_LENGTH = 16;

    public static int blockCount(long size) { return (int) ((size + BLOCK_SIZE - 1) / BLOCK_SIZE); }
}
