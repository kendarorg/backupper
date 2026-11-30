package kbackup.server.service;

import kbackup.common.model.DateGrouping;
import kbackup.common.model.SessionSettings;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.*;

/** Admin-editable settings (plan 11.3), stored as key/value rows. */
@Service
public class SettingsService {
    /** Editable settings. Excludes are one pattern per entry. */
    public record AppSettings(List<String> excludePatterns, boolean dateYear, boolean dateMonth, boolean dateDay,
                              int parallelism, int inactivityTimeoutSec, int deletedRetentionDays,
                              int mirrorGuardPercent, int mirrorGuardMinFiles, String logLevel, boolean perFileLogging,
                              String timezone, String selfBackupSchedule, String selfBackupTime, int selfBackupDay,
                              boolean dryRunDefault) {
        public static AppSettings defaults() {
            return new AppSettings(List.of(), true, true, true, 4, 900, 30, 30, 50, "INFO", false, "UTC", "NONE", "03:00", 7, true);
        }
    }

    private final JdbcTemplate jdbc;
    private final LoggingSystem loggingSystem;
    private volatile AppSettings cache;

    public SettingsService(JdbcTemplate jdbc, LoggingSystem loggingSystem) {
        this.jdbc = jdbc;
        this.loggingSystem = loggingSystem;
    }

    public synchronized AppSettings get() {
        if (cache == null) { cache = load(); applyLogLevel(cache); }
        return cache;
    }

    private AppSettings load() {
        Map<String, String> m = new HashMap<>();
        jdbc.query("SELECT k, v FROM settings", rs -> { m.put(rs.getString(1), rs.getString(2)); });
        AppSettings d = AppSettings.defaults();
        List<String> ex = m.containsKey("exclude") ? Arrays.stream(m.get("exclude").split("\n")).filter(s -> !s.isBlank()).toList() : d.excludePatterns();
        return new AppSettings(ex,
                b(m, "dateYear", d.dateYear()), b(m, "dateMonth", d.dateMonth()), b(m, "dateDay", d.dateDay()),
                i(m, "parallelism", d.parallelism()), i(m, "inactivityTimeoutSec", d.inactivityTimeoutSec()),
                i(m, "deletedRetentionDays", d.deletedRetentionDays()), i(m, "mirrorGuardPercent", d.mirrorGuardPercent()),
                i(m, "mirrorGuardMinFiles", d.mirrorGuardMinFiles()), m.getOrDefault("logLevel", d.logLevel()),
                b(m, "perFileLogging", d.perFileLogging()), m.getOrDefault("timezone", d.timezone()),
                m.getOrDefault("selfBackupSchedule", d.selfBackupSchedule()), m.getOrDefault("selfBackupTime", d.selfBackupTime()),
                i(m, "selfBackupDay", d.selfBackupDay()), b(m, "dryRunDefault", true));
    }

    private static boolean b(Map<String, String> m, String k, boolean d) { return m.containsKey(k) ? Boolean.parseBoolean(m.get(k)) : d; }
    private static int i(Map<String, String> m, String k, int d) {
        try { return m.containsKey(k) ? Integer.parseInt(m.get(k)) : d; } catch (NumberFormatException e) { return d; }
    }

    public synchronized AppSettings update(AppSettings s) {
        if (!s.dateYear() && !s.dateMonth() && !s.dateDay()) throw new IllegalArgumentException("at least one date level must be enabled");
        if (s.parallelism() < 1 || s.parallelism() > 32) throw new IllegalArgumentException("parallelism must be 1..32");
        if (s.inactivityTimeoutSec() < 10) throw new IllegalArgumentException("inactivity timeout must be at least 10 seconds");
        if (s.deletedRetentionDays() < 0) throw new IllegalArgumentException("retention must be >= 0");
        if (s.mirrorGuardPercent() < 0 || s.mirrorGuardPercent() > 100 || s.mirrorGuardMinFiles() < 0) throw new IllegalArgumentException("invalid guard thresholds");
        try { ZoneId.of(s.timezone()); } catch (Exception e) { throw new IllegalArgumentException("unknown timezone"); }
        try { LogLevel.valueOf(s.logLevel().toUpperCase()); } catch (Exception e) { throw new IllegalArgumentException("unknown log level"); }
        if (!List.of("NONE", "DAILY", "WEEKLY").contains(s.selfBackupSchedule())) throw new IllegalArgumentException("schedule must be NONE, DAILY or WEEKLY");
        try { LocalTime.parse(s.selfBackupTime()); } catch (Exception e) { throw new IllegalArgumentException("time must be HH:mm"); }
        try { DayOfWeek.of(s.selfBackupDay()); } catch (Exception e) { throw new IllegalArgumentException("day must be 1..7"); }
        List<String> ex = s.excludePatterns() == null ? List.of() : s.excludePatterns().stream().map(String::trim).filter(x -> !x.isEmpty()).toList();
        s = new AppSettings(ex, s.dateYear(), s.dateMonth(), s.dateDay(), s.parallelism(), s.inactivityTimeoutSec(), s.deletedRetentionDays(),
                s.mirrorGuardPercent(), s.mirrorGuardMinFiles(), s.logLevel().toUpperCase(), s.perFileLogging(), s.timezone(),
                s.selfBackupSchedule(), s.selfBackupTime(), s.selfBackupDay(),
                s.dryRunDefault());
        put("dryRunDefault", s.dryRunDefault());
        put("exclude", String.join("\n", s.excludePatterns()));
        put("dateYear", s.dateYear()); put("dateMonth", s.dateMonth()); put("dateDay", s.dateDay());
        put("parallelism", s.parallelism()); put("inactivityTimeoutSec", s.inactivityTimeoutSec());
        put("deletedRetentionDays", s.deletedRetentionDays()); put("mirrorGuardPercent", s.mirrorGuardPercent());
        put("mirrorGuardMinFiles", s.mirrorGuardMinFiles()); put("logLevel", s.logLevel()); put("perFileLogging", s.perFileLogging());
        put("timezone", s.timezone()); put("selfBackupSchedule", s.selfBackupSchedule()); put("selfBackupTime", s.selfBackupTime());
        put("selfBackupDay", s.selfBackupDay());
        cache = s;
        applyLogLevel(s);
        return s;
    }

    public synchronized String getRaw(String key) {
        List<String> l = jdbc.queryForList("SELECT v FROM settings WHERE k = ?", String.class, key);
        return l.isEmpty() ? null : l.get(0);
    }

    public synchronized void putRaw(String key, String value) { put(key, value); }

    private void put(String k, Object v) {
        String s = String.valueOf(v);
        if (jdbc.update("UPDATE settings SET v = ? WHERE k = ?", s, k) == 0) jdbc.update("INSERT INTO settings (k, v) VALUES (?, ?)", k, s);
    }

    private void applyLogLevel(AppSettings s) {
        try { loggingSystem.setLogLevel("kbackup", LogLevel.valueOf(s.logLevel())); } catch (Exception ignored) { }
    }

    public boolean dryRunDefault() { return get().dryRunDefault(); }

    public ZoneId zone() { return ZoneId.of(get().timezone()); }

    public SessionSettings sessionSettings() {
        AppSettings s = get();
        return new SessionSettings(s.excludePatterns(), s.parallelism(), "zip", "plain",
                new DateGrouping(s.dateYear(), s.dateMonth(), s.dateDay()), s.mirrorGuardPercent(), s.mirrorGuardMinFiles(),
                s.inactivityTimeoutSec(), s.timezone());
    }
}
