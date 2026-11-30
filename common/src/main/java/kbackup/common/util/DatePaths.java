package kbackup.common.util;

import kbackup.common.model.DateGrouping;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/** Date logic for date-ordered (date-grouped) backups (plan 5.2, 6). */
public final class DatePaths {
    private DatePaths() {}

    /**
     * Reference date: EXIF capture time if known, else creation time, else modification time.
     * (Creation is already stored as modification time where the source has no creation time.)
     *
     * @param exifMs null if not a photo / no EXIF
     */
    public static long referenceDate(Long exifMs, long createdMs, long modifiedMs) {
        if (exifMs != null && exifMs > 0) return exifMs;
        return createdMs > 0 ? createdMs : modifiedMs;
    }

    /** Date folder like "2026/11/05", "2026/11", "11/05", "2026" depending on the enabled levels, zero padded. */
    public static String folder(DateGrouping g, long epochMs, ZoneId zone) {
        ZonedDateTime t = Instant.ofEpochMilli(epochMs).atZone(zone);
        StringBuilder sb = new StringBuilder();
        if (g.year()) sb.append(String.format("%04d", t.getYear()));
        if (g.month()) { if (sb.length() > 0) sb.append('/'); sb.append(String.format("%02d", t.getMonthValue())); }
        if (g.day()) { if (sb.length() > 0) sb.append('/'); sb.append(String.format("%02d", t.getDayOfMonth())); }
        return sb.toString();
    }

    /** Destination path relative to the target root: date folder + "/" + source path (relative to source folder). */
    public static String destination(DateGrouping g, long referenceMs, ZoneId zone, String sourcePath) {
        return folder(g, referenceMs, zone) + "/" + sourcePath;
    }
}
