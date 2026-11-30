package kbackup.common.model;

import java.util.List;

/**
 * Settings the server sends to the client after login (plan 9.3 step 3).
 *
 * @param excludePatterns      wildcard or {@code regex:} patterns, see {@link kbackup.common.util.ExcludeMatcher}
 * @param parallelism          server worker-connection limit; client uses min(this, its own)
 * @param compression          compression method id the client should use when sending ("zip" or "none")
 * @param encryption           encryption id ("plain" by default)
 * @param dateGrouping         date-ordered backup grouping (informational for the client)
 * @param mirrorGuardPercent   deletion guard percent (default 30)
 * @param mirrorGuardMinFiles  deletion guard minimum file count (default 50)
 * @param inactivityTimeoutSec server inactivity timeout (default 900)
 * @param timezone             server timezone id
 */
public record SessionSettings(List<String> excludePatterns, int parallelism, String compression, String encryption,
                              DateGrouping dateGrouping, int mirrorGuardPercent, int mirrorGuardMinFiles,
                              int inactivityTimeoutSec, String timezone) {
    public SessionSettings {
        excludePatterns = excludePatterns == null ? List.of() : List.copyOf(excludePatterns);
    }

    public static SessionSettings defaults() {
        return new SessionSettings(List.of(), 4, "zip", "plain", DateGrouping.DEFAULT, 30, 50, 900, "UTC");
    }
}
