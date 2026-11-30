package kbackup.common.compress;

import java.io.IOException;

/** Pluggable compression method. {@code id()} is a unique byte (1..255; 0 = none) written in every frame. */
public interface Compressor {
    int id();
    String name();
    byte[] compress(byte[] data) throws IOException;
    /** @param maxSize refuse to inflate beyond this many bytes */
    byte[] decompress(byte[] data, int maxSize) throws IOException;
}
