package kbackup.common.util;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Exclude pattern matching against relative paths ('/' separated).
 * <ul>
 *   <li>{@code regex:<re>} - Java regex that must match the whole relative path.</li>
 *   <li>Wildcard without '/': matches the file name or ANY directory segment of the path
 *       (e.g. {@code *.tmp}, {@code node_modules}, {@code Thumbs.db}).</li>
 *   <li>Wildcard with '/': matches the whole relative path (anchored at the root); a match on a parent
 *       directory path also excludes everything below it.</li>
 *   <li>{@code *} = any chars except '/', {@code **} = any chars including '/', {@code ?} = one char except '/'.
 *       Matching is case-sensitive.</li>
 * </ul>
 */
public final class ExcludeMatcher {
    private record Rule(Pattern p, boolean segment, boolean regex) {}
    private final List<Rule> rules = new ArrayList<>();

    public ExcludeMatcher(List<String> patterns) {
        for (String raw : patterns) {
            if (raw == null) continue;
            String s = raw.trim();
            if (s.isEmpty()) continue;
            if (s.startsWith("regex:")) {
                rules.add(new Rule(Pattern.compile(s.substring(6)), false, true));
            } else {
                rules.add(new Rule(Pattern.compile(wildcardToRegex(s)), !s.contains("/"), false));
            }
        }
    }

    static String wildcardToRegex(String w) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < w.length(); i++) {
            char c = w.charAt(i);
            if (c == '*') {
                if (i + 1 < w.length() && w.charAt(i + 1) == '*') { sb.append(".*"); i++; }
                else sb.append("[^/]*");
            } else if (c == '?') sb.append("[^/]");
            else sb.append(Pattern.quote(String.valueOf(c)));
        }
        return sb.toString();
    }

    public boolean isEmpty() { return rules.isEmpty(); }

    public boolean matches(String relPath) {
        for (Rule r : rules) {
            if (r.segment) {
                for (String seg : relPath.split("/")) if (r.p.matcher(seg).matches()) return true;
            } else {
                if (r.p.matcher(relPath).matches()) return true;
                if (r.regex) continue; // regex rules match the whole path only
                // parent directory match for wildcard rules
                int i = relPath.indexOf('/');
                while (i >= 0) {
                    if (r.p.matcher(relPath.substring(0, i)).matches()) return true;
                    i = relPath.indexOf('/', i + 1);
                }
            }
        }
        return false;
    }
}
