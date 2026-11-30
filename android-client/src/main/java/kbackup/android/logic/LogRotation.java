package kbackup.android.logic;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.IsoFields;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Weekly log file naming and retention (plan 14: logs rotate weekly). */
public final class LogRotation {
    private static final Pattern NAME = Pattern.compile("kbackup-(\\d{4})-W(\\d{2})\\.log");
    private LogRotation() {}

    public static String fileName(long nowMs, ZoneId zone) {
        LocalDate d = java.time.Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate();
        return String.format("kbackup-%04d-W%02d.log", d.get(IsoFields.WEEK_BASED_YEAR), d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
    }

    /** True if the file (by name) is older than keepWeeks full weeks before now. Unknown names are never expired. */
    public static boolean isExpired(String name, long nowMs, ZoneId zone, int keepWeeks) {
        Matcher m = NAME.matcher(name);
        if (!m.matches()) return false;
        LocalDate monday = LocalDate.of(Integer.parseInt(m.group(1)), 1, 4)
                .with(IsoFields.WEEK_OF_WEEK_BASED_YEAR, Integer.parseInt(m.group(2)))
                .with(java.time.temporal.ChronoField.DAY_OF_WEEK, DayOfWeek.MONDAY.getValue());
        LocalDate today = java.time.Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate();
        return monday.plusWeeks(keepWeeks).isBefore(today);
    }
}
