package kbackup.common.model;

/**
 * A file on the device. {@code createdMs} should equal {@code modifiedMs} where the OS has no creation time.
 *
 * @param path relative path to the source folder, '/' separated (client runners normalize to NFC)
 */
public record LocalFile(String path, long size, long createdMs, long modifiedMs) {}
