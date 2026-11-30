package kbackup.common.compress;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Registry of compression methods. Register additional {@link Compressor}s to plug in other methods. */
public final class Compressors {
    public static final int NONE_ID = 0;
    private static final Map<Integer, Compressor> BY_ID = new ConcurrentHashMap<>();
    private static final Map<String, Compressor> BY_NAME = new ConcurrentHashMap<>();
    public static final Compressor ZIP = new ZipCompressor();

    static { register(ZIP); }

    private Compressors() {}

    public static void register(Compressor c) { BY_ID.put(c.id(), c); BY_NAME.put(c.name(), c); }
    public static Compressor byId(int id) { return BY_ID.get(id); }
    /** @return the compressor or null for "none"/unknown */
    public static Compressor byName(String name) { return name == null ? null : BY_NAME.get(name); }
}
