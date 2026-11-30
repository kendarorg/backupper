package kbackup.common.crypto;

import java.io.IOException;

/**
 * Pluggable encryption layer applied to every frame body (after compression). Must be symmetric and
 * thread-safe. Both sides must use the same implementation; the default is {@link PlainEncryption}.
 */
public interface Encryption {
    String id();
    byte[] encrypt(byte[] plain) throws IOException;
    byte[] decrypt(byte[] encrypted) throws IOException;
}
