package kbackup.server.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;

import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Run summaries (kept 6 months). */
@Service
public class RunService {
    private final JdbcTemplate jdbc;

    public RunService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** One planned action of a dry run. action: UPLOAD, OVERWRITE, CONFLICT, SKIP, DELETE, DOWNLOAD. */
    public record PlanEntry(String action, String path, String dest, long size, String detail) {}

    /** Collected planned actions of one dry-run session: first {@link #MAX_ENTRIES} entries are kept, everything is counted. */
    public static final class PlanLog {
        public static final int MAX_ENTRIES = 10_000;
        private final List<PlanEntry> entries = new ArrayList<>();
        private final Map<String, Integer> counts = new java.util.TreeMap<>();
        private int total;

        public synchronized void add(String action, String path, String dest, long size, String detail) {
            total++;
            counts.merge(action, 1, Integer::sum);
            if (entries.size() < MAX_ENTRIES) entries.add(new PlanEntry(action, path, dest, size, detail));
        }
        public synchronized List<PlanEntry> entries() { return new ArrayList<>(entries); }
        public synchronized int total() { return total; }
        public synchronized Map<String, Integer> counts() { return new java.util.TreeMap<>(counts); }
    }

    public long record(String user, String device, String targetName, long targetId, String mode, String type, String outcome,
                       long startMs, long endMs, int uploaded, int overwritten, int conflicts, int skipped, int deleted, int failed,
                       long bytes, String msg) {
        return record(user, device, targetName, targetId, mode, type, outcome, startMs, endMs, uploaded, overwritten, conflicts, skipped,
                deleted, failed, bytes, msg, null);
    }

    /** @param plan non-null for dry runs: the run is flagged dry (run_dry row) and the planned actions are stored */
    public long record(String user, String device, String targetName, long targetId, String mode, String type, String outcome,
                       long startMs, long endMs, int uploaded, int overwritten, int conflicts, int skipped, int deleted, int failed,
                       long bytes, String msg, PlanLog plan) {
        KeyHolder kh = new GeneratedKeyHolder();
        String m = msg == null ? null : (msg.length() > 1000 ? msg.substring(0, 1000) : msg);
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO runs (username, device, target_name, target_id, run_mode, backup_type, outcome, start_ms, end_ms, uploaded, overwritten, conflicts, skipped, deleted, failed, bytes, msg) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    new String[]{"id"});
            Object[] a = {user, device, targetName, targetId, mode, type, outcome, startMs, endMs, uploaded, overwritten, conflicts, skipped, deleted, failed, bytes, m};
            for (int i = 0; i < a.length; i++) ps.setObject(i + 1, a[i]);
            return ps;
        }, kh);
        long id = kh.getKey().longValue();
        if (plan != null) {
            List<PlanEntry> es = plan.entries();
            jdbc.update("INSERT INTO run_dry (run_id, total_entries, stored_entries) VALUES (?,?,?)", id, plan.total(), es.size());
            jdbc.batchUpdate("INSERT INTO run_plan (run_id, action, path, dest, size, detail) VALUES (?,?,?,?,?,?)", es, 500, (ps, e) -> {
                ps.setLong(1, id);
                ps.setString(2, e.action());
                ps.setString(3, e.path());
                ps.setString(4, e.dest());
                ps.setLong(5, e.size());
                ps.setString(6, e.detail() == null ? null : e.detail().length() > 300 ? e.detail().substring(0, 300) : e.detail());
            });
        }
        return id;
    }

    /** Planned actions of a dry run (empty for live runs). */
    public Map<String, Object> plan(long runId, int offset, int limit) {
        List<Map<String, Object>> run = jdbc.queryForList("SELECT r.*, d.total_entries, d.stored_entries FROM runs r LEFT JOIN run_dry d ON d.run_id = r.id WHERE r.id = ?", runId);
        if (run.isEmpty()) throw new IllegalArgumentException("no such run");
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("run", run.get(0));
        out.put("dryRun", run.get(0).get("total_entries") != null);
        out.put("entries", jdbc.queryForList("SELECT action, path, dest, size, detail FROM run_plan WHERE run_id = ? ORDER BY id LIMIT " + Math.max(1, Math.min(limit, 5000)) + " OFFSET " + Math.max(0, offset), runId));
        Map<String, Integer> counts = new java.util.TreeMap<>();
        jdbc.query("SELECT action, COUNT(*) FROM run_plan WHERE run_id = ? GROUP BY action", rs -> { counts.put(rs.getString(1), rs.getInt(2)); }, runId);
        out.put("storedCounts", counts);
        return out;
    }

    /** @param user null for all users */
    public List<Map<String, Object>> list(String user, int limit) {
        List<Object> args = new ArrayList<>();
        String sql = "SELECT r.*, (d.run_id IS NOT NULL) AS dry_run, d.total_entries FROM runs r LEFT JOIN run_dry d ON d.run_id = r.id" + (user != null ? " WHERE r.username = ?" : "") + " ORDER BY r.start_ms DESC LIMIT " + Math.max(1, Math.min(limit, 1000));
        if (user != null) args.add(user);
        return jdbc.queryForList(sql, args.toArray());
    }

    public int countForTarget(long targetId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM runs WHERE target_id = ?", Integer.class, targetId);
        return n == null ? 0 : n;
    }

    public Map<String, Object> lastForTarget(long targetId) {
        List<Map<String, Object>> l = jdbc.queryForList("SELECT r.*, (d.run_id IS NOT NULL) AS dry_run FROM runs r LEFT JOIN run_dry d ON d.run_id = r.id WHERE r.target_id = ? ORDER BY r.start_ms DESC LIMIT 1", targetId);
        return l.isEmpty() ? null : l.get(0);
    }

    public String lastType(long targetId) {
        List<String> l = jdbc.queryForList("SELECT backup_type FROM runs WHERE target_id = ? AND run_mode = 'BACKUP' ORDER BY start_ms DESC LIMIT 1", String.class, targetId);
        return l.isEmpty() ? null : l.get(0);
    }

    public int purgeOlderThan(long ms) {
        jdbc.update("DELETE FROM run_plan WHERE run_id IN (SELECT id FROM runs WHERE start_ms < ?)", ms);
        jdbc.update("DELETE FROM run_dry WHERE run_id IN (SELECT id FROM runs WHERE start_ms < ?)", ms);
        return jdbc.update("DELETE FROM runs WHERE start_ms < ?", ms);
    }
}
