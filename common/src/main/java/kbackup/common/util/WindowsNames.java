package kbackup.common.util;

/** Windows filename sanitising for restore (plan 10). */
public final class WindowsNames {
    private WindowsNames() {}

    private static boolean forbidden(char c) {
        return c == '<' || c == '>' || c == ':' || c == '"' || c == '|' || c == '?' || c == '*' || c == '\\' || c < 32;
    }

    /** Replaces forbidden characters (and backslash, control chars) and trailing dots/spaces with '_'; reserved device names get a '_' prefix. */
    public static String sanitizeSegment(String seg) {
        StringBuilder sb = new StringBuilder(seg.length());
        for (int i = 0; i < seg.length(); i++) {
            char c = seg.charAt(i);
            sb.append(forbidden(c) ? '_' : c);
        }
        int end = sb.length();
        while (end > 0 && (sb.charAt(end - 1) == '.' || sb.charAt(end - 1) == ' ')) { sb.setCharAt(end - 1, '_'); end--; }
        String name = sb.toString();
        int dot = name.indexOf('.');
        if (RESERVED.contains((dot < 0 ? name : name.substring(0, dot)).toUpperCase(java.util.Locale.ROOT))) name = "_" + name;
        return name;
    }

    /** Device names Windows refuses as file names, with or without extension (CON, aux.txt, ...). */
    private static final java.util.Set<String> RESERVED = java.util.Set.of("CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9");

    /** Sanitizes each '/' separated segment. */
    public static String sanitizePath(String path) {
        String[] segs = path.split("/", -1);
        for (int i = 0; i < segs.length; i++) segs[i] = sanitizeSegment(segs[i]);
        return String.join("/", segs);
    }
}
