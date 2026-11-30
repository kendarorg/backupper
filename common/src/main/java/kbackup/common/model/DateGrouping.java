package kbackup.common.model;

/** Which date folder levels the date-ordered backup uses. Order is fixed year/month/day; at least one level required. */
public record DateGrouping(boolean year, boolean month, boolean day) {
    public static final DateGrouping DEFAULT = new DateGrouping(true, true, true);

    public DateGrouping {
        if (!year && !month && !day) throw new IllegalArgumentException("at least one date level must be enabled");
    }
}
