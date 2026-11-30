package kbackup.common.crypto;

/** No encryption (default). */
public final class PlainEncryption implements Encryption {
    public static final PlainEncryption INSTANCE = new PlainEncryption();
    @Override public String id() { return "plain"; }
    @Override public byte[] encrypt(byte[] plain) { return plain; }
    @Override public byte[] decrypt(byte[] encrypted) { return encrypted; }
}
