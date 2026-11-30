package kbackup.common.util;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;

/** Wire path normalization and validation (plan 9.1). Wire paths: UTF-8, relative, '/' separated, NFC. */
public final class PathUtil {
    public static final String RESERVED_DIR = ".kbackup";

    private PathUtil() {}

    public static String normalizeNfc(String s) { return Normalizer.normalize(s, Normalizer.Form.NFC); }

    /** True if any segment equals ".kbackup" (case-insensitive). Safe for any string, no validation. */
    public static boolean containsReserved(String path) {
        for (String seg : path.split("/", -1)) if (seg.equalsIgnoreCase(RESERVED_DIR)) return true;
        return false;
    }

    /**
     * Validates a client/wire path and returns it NFC-normalized.
     * Rejects: null/empty, absolute ('/' start, Windows drive or backslash start), NUL, empty segments (incl. trailing '/'),
     * "." and ".." segments, and any ".kbackup" segment.
     */
    public static String validateRelative(String path) {
        if (path == null || path.isEmpty()) throw new PathValidationException("empty path");
        if (path.indexOf('\0') >= 0) throw new PathValidationException("NUL in path");
        if (path.startsWith("/") || path.startsWith("\\")) throw new PathValidationException("absolute path: " + path);
        if (path.length() >= 2 && path.charAt(1) == ':' && Character.isLetter(path.charAt(0))
                && (path.length() == 2 || path.charAt(2) == '/' || path.charAt(2) == '\\'))
            throw new PathValidationException("absolute path: " + path);
        String n = normalizeNfc(path);
        for (String seg : n.split("/", -1)) {
            if (seg.isEmpty()) throw new PathValidationException("empty segment: " + path);
            if (seg.equals(".") || seg.equals("..")) throw new PathValidationException("'.' or '..' segment: " + path);
            if (seg.equalsIgnoreCase(RESERVED_DIR)) throw new PathValidationException("reserved name " + RESERVED_DIR + ": " + path);
        }
        return n;
    }

    /** Non-throwing variant of {@link #validateRelative}; returns null when invalid. */
    public static String validateOrNull(String path) {
        try { return validateRelative(path); } catch (PathValidationException e) { return null; }
    }

    /**
     * Resolves a wire path under {@code root} and verifies the result stays inside the root, also after
     * following symlinks of existing path components (symlink escape).
     */
    public static Path resolveInside(Path root, String relative) {
        String valid = validateRelative(relative);
        try {
            Path realRoot = root.toRealPath();
            Path resolved = realRoot.resolve(valid).normalize();
            if (!resolved.startsWith(realRoot)) throw new PathValidationException("escapes root: " + relative);
            Path existing = resolved;
            while (existing != null && !Files.exists(existing, java.nio.file.LinkOption.NOFOLLOW_LINKS)) existing = existing.getParent();
            if (existing != null) {
                Path real = existing.toRealPath();
                if (!real.startsWith(realRoot)) throw new PathValidationException("symlink escapes root: " + relative);
            }
            return resolved;
        } catch (IOException e) {
            throw new PathValidationException("cannot resolve " + relative + ": " + e.getMessage());
        }
    }
}
