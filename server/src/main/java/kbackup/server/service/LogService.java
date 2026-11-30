package kbackup.server.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Writes log entries to the DB (viewable in the UI) and to the application log. */
@Service
public class LogService {
    private static final Logger log = LoggerFactory.getLogger("kbackup.server");
    private static final List<String> LEVELS = List.of("TRACE", "DEBUG", "INFO", "WARN", "ERROR");

    private final JdbcTemplate jdbc;
    private final SettingsService settings;

    public LogService(JdbcTemplate jdbc, SettingsService settings) {
        this.jdbc = jdbc;
        this.settings = settings;
    }

    public void info(String user, String device, String target, String msg) { write("INFO", user, device, target, msg); }
    public void warn(String user, String device, String target, String msg) { write("WARN", user, device, target, msg); }
    public void error(String user, String device, String target, String msg) { write("ERROR", user, device, target, msg); }

    /** Per-file entries: only when enabled in settings. */
    public void file(String user, String device, String target, String msg) {
        if (settings.get().perFileLogging()) write("DEBUG", user, device, target, msg);
    }

    public void write(String level, String user, String device, String target, String msg) {
        String line = (user == null ? "" : user + "/" + (device == null ? "" : device) + " ") + (target == null ? "" : "[" + target + "] ") + msg;
        switch (level) {
            case "ERROR" -> log.error(line);
            case "WARN" -> log.warn(line);
            case "DEBUG", "TRACE" -> log.debug(line);
            default -> log.info(line);
        }
        int min = LEVELS.indexOf(settings.get().logLevel());
        if (min < 0) min = 2;
        boolean fileEntry = "DEBUG".equals(level) && settings.get().perFileLogging();
        if (LEVELS.indexOf(level) < min && !fileEntry) return;
        try {
            jdbc.update("INSERT INTO logs (ts_ms, log_level, username, device, target_name, msg) VALUES (?,?,?,?,?,?)",
                    System.currentTimeMillis(), level, user, device, target, msg.length() > 2000 ? msg.substring(0, 2000) : msg);
        } catch (Exception e) {
            log.warn("cannot write log entry: {}", e.toString());
        }
    }

    public List<Map<String, Object>> query(String level, String text, String user, int limit) {
        StringBuilder sql = new StringBuilder("SELECT id, ts_ms, log_level, username, device, target_name, msg FROM logs WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (level != null && !level.isBlank()) {
            int idx = LEVELS.indexOf(level.toUpperCase());
            if (idx >= 0) {
                sql.append(" AND log_level IN (");
                for (int i = idx; i < LEVELS.size(); i++) { sql.append(i > idx ? ",?" : "?"); args.add(LEVELS.get(i)); }
                sql.append(")");
            }
        }
        if (text != null && !text.isBlank()) { sql.append(" AND msg LIKE ?"); args.add("%" + text + "%"); }
        if (user != null && !user.isBlank()) { sql.append(" AND username = ?"); args.add(user); }
        sql.append(" ORDER BY id DESC LIMIT ").append(Math.max(1, Math.min(limit, 2000)));
        return jdbc.queryForList(sql.toString(), args.toArray());
    }

    public int purgeOlderThan(long ms) { return jdbc.update("DELETE FROM logs WHERE ts_ms < ?", ms); }
}
