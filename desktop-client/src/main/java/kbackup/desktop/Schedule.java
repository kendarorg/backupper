package kbackup.desktop;

import java.time.*;
import java.util.*;

/**
 * Job schedule. mode: manual | interval (every N minutes) | daily (at HH:mm) | weekly (ISO days 1..7 at HH:mm).
 * {@link #nextDue(long)} gives the first slot strictly after the last run start, so a run missed while the
 * machine was off is caught up at the next check.
 */
public final class Schedule {
    public String mode = "manual";
    public int intervalMinutes = 60;
    public String time = "02:00";
    public List<Integer> days = new ArrayList<>(List.of(1, 2, 3, 4, 5, 6, 7));

    public static Schedule fromMap(Map<String, Object> m) {
        Schedule s = new Schedule();
        if (m == null) return s;
        s.mode = Json.str(m, "mode", "manual");
        if (!List.of("manual", "interval", "daily", "weekly").contains(s.mode)) throw new IllegalArgumentException("bad schedule mode");
        s.intervalMinutes = (int) Math.max(1, Json.lng(m, "intervalMinutes", 60));
        s.time = Json.str(m, "time", "02:00");
        try { LocalTime.parse(s.time); } catch (Exception e) { throw new IllegalArgumentException("bad time (HH:mm)"); }
        if (m.get("days") instanceof List<?> l) {
            s.days = new ArrayList<>();
            for (Object o : l) if (o instanceof Number n && n.intValue() >= 1 && n.intValue() <= 7) s.days.add(n.intValue());
            if (s.days.isEmpty()) s.days = new ArrayList<>(List.of(1, 2, 3, 4, 5, 6, 7));
        }
        return s;
    }

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mode", mode);
        m.put("intervalMinutes", intervalMinutes);
        m.put("time", time);
        m.put("days", days);
        return m;
    }

    /** Epoch ms of the next due slot after {@code lastStartMs}, or Long.MAX_VALUE for manual. */
    public long nextDue(long lastStartMs, ZoneId zone) {
        switch (mode) {
            case "interval": return lastStartMs + intervalMinutes * 60_000L;
            case "daily":
            case "weekly": {
                LocalTime t = LocalTime.parse(time);
                LocalDate d = Instant.ofEpochMilli(lastStartMs).atZone(zone).toLocalDate();
                for (int k = 0; k < 9; k++, d = d.plusDays(1)) {
                    if (mode.equals("weekly") && !days.contains(d.getDayOfWeek().getValue())) continue;
                    long ms = ZonedDateTime.of(d, t, zone).toInstant().toEpochMilli();
                    if (ms > lastStartMs) return ms;
                }
                return Long.MAX_VALUE;
            }
            default: return Long.MAX_VALUE;
        }
    }
}
