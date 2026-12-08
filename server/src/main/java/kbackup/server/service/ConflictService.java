package kbackup.server.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Map;

/** Conflict storage and resolution (plan 8). */
@Service
public class ConflictService {
    public record Conflict(long id, long targetId, String existingPath, String sourcePath, String storedName, long size,
                           long createdMs, long modifiedMs, long refMs, String reason, String device, long detectedMs) {}

    private static final RowMapper<Conflict> MAP = (rs, i) -> new Conflict(rs.getLong("id"), rs.getLong("target_id"), rs.getString("existing_path"),
            rs.getString("source_path"), rs.getString("stored_name"), rs.getLong("size"), rs.getLong("created_ms"), rs.getLong("modified_ms"),
            rs.getLong("ref_ms"), rs.getString("reason"), rs.getString("device"), rs.getLong("detected_ms"));

    private final JdbcTemplate jdbc;
    private final InventoryStore files;

    public ConflictService(JdbcTemplate jdbc, InventoryStore files) {
        this.jdbc = jdbc;
        this.files = files;
    }

    /** Registers a conflict; moves {@code tmpFile} into .kbackup/conflicts. */
    public Conflict add(TargetService.Target t, Path tmpFile, String existingPath, String sourcePath, long size, long createdMs, long modifiedMs,
                        long refMs, String reason, String device) throws IOException {
        // a re-detected conflict for the same source file replaces the older, now superseded one
        for (Conflict old : jdbc.query("SELECT * FROM conflicts WHERE target_id = ? AND source_path = ?", MAP, t.id(), sourcePath)) {
            Files.deleteIfExists(t.conflicts().resolve(old.storedName()));
            jdbc.update("DELETE FROM conflicts WHERE id = ?", old.id());
        }
        String stored = Long.toHexString(System.nanoTime()) + "-" + Long.toHexString(Double.doubleToLongBits(Math.random())).substring(0, 6) + ".bin";
        Files.createDirectories(t.conflicts());
        Files.move(tmpFile, t.conflicts().resolve(stored), StandardCopyOption.REPLACE_EXISTING);
        jdbc.update("INSERT INTO conflicts (target_id, existing_path, source_path, stored_name, size, created_ms, modified_ms, ref_ms, reason, device, detected_ms) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                t.id(), existingPath, sourcePath, stored, size, createdMs, modifiedMs, refMs, reason, device, System.currentTimeMillis());
        return jdbc.query("SELECT * FROM conflicts WHERE target_id = ? AND stored_name = ?", MAP, t.id(), stored).get(0);
    }

    public List<Conflict> list(Long targetId) {
        if (targetId == null) return jdbc.query("SELECT * FROM conflicts ORDER BY detected_ms DESC", MAP);
        return jdbc.query("SELECT * FROM conflicts WHERE target_id = ? ORDER BY detected_ms DESC", MAP, targetId);
    }

    public Conflict get(long id) {
        return jdbc.query("SELECT * FROM conflicts WHERE id = ?", MAP, id).stream().findFirst().orElseThrow(() -> new IllegalArgumentException("no such conflict"));
    }

    /** Removes conflicts older than {@code beforeMs} with their files (retention). Caller guarantees the target is not locked. */
    public int purgeOlderThan(TargetService.Target t, long beforeMs) {
        int n = 0;
        for (Conflict c : jdbc.query("SELECT * FROM conflicts WHERE target_id = ? AND detected_ms < ?", MAP, t.id(), beforeMs)) {
            try { Files.deleteIfExists(t.conflicts().resolve(c.storedName())); } catch (IOException ignored) { }
            jdbc.update("DELETE FROM conflicts WHERE id = ?", c.id());
            n++;
        }
        return n;
    }

    /** Discards all conflicts of a target with their files (used when the target is removed). */
    public void discardAll(TargetService.Target t) {
        jdbc.update("DELETE FROM conflicts WHERE target_id = ?", t.id());
        try (var s = Files.list(t.conflicts())) {
            s.forEach(p -> { try { Files.deleteIfExists(p); } catch (IOException ignored) { } });
        } catch (IOException ignored) { }
    }

    /** Resolution: KEEP_EXISTING, USE_NEW or KEEP_BOTH. Caller guarantees the target is not locked. */
    public String resolve(TargetService.Target t, long id, String resolution) throws IOException {
        Conflict c = get(id);
        if (c.targetId() != t.id()) throw new IllegalArgumentException("conflict belongs to another target");
        Path stored = t.conflicts().resolve(c.storedName());
        String result;
        switch (resolution) {
            case "KEEP_EXISTING":
                Files.deleteIfExists(stored);
                result = "kept existing " + c.existingPath();
                break;
            case "USE_NEW": {
                Path dest = kbackup.common.util.PathUtil.resolveInside(t.dir(), c.existingPath());
                Files.createDirectories(dest.getParent());
                Files.move(stored, dest, StandardCopyOption.REPLACE_EXISTING);
                applyTimes(dest, c.createdMs(), c.modifiedMs());
                files.upsert(t.id(), c.existingPath(), c.sourcePath(), c.size(), c.createdMs(), c.modifiedMs(), c.refMs(), c.device());
                result = "replaced " + c.existingPath();
                break;
            }
            case "KEEP_BOTH": {
                String alt = alternativeName(t, c.existingPath(), c.id());
                Path dest = kbackup.common.util.PathUtil.resolveInside(t.dir(), alt);
                Files.createDirectories(dest.getParent());
                Files.move(stored, dest, StandardCopyOption.REPLACE_EXISTING);
                applyTimes(dest, c.createdMs(), c.modifiedMs());
                files.upsert(t.id(), alt, null, c.size(), c.createdMs(), c.modifiedMs(), c.refMs(), c.device());
                result = "stored as " + alt;
                break;
            }
            default: throw new IllegalArgumentException("resolution must be KEEP_EXISTING, USE_NEW or KEEP_BOTH");
        }
        jdbc.update("DELETE FROM conflicts WHERE id = ?", id);
        return result;
    }

    private String alternativeName(TargetService.Target t, String path, long id) {
        int slash = path.lastIndexOf('/');
        String dir = slash < 0 ? "" : path.substring(0, slash + 1);
        String name = path.substring(slash + 1);
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        String cand = dir + base + " (conflict " + id + ")" + ext;
        int n = 2;
        while (Files.exists(t.dir().resolve(cand))) cand = dir + base + " (conflict " + id + "-" + (n++) + ")" + ext;
        return cand;
    }

    public static void applyTimes(Path p, long createdMs, long modifiedMs) {
        try {
            Files.setLastModifiedTime(p, FileTime.fromMillis(modifiedMs));
            try {
                Files.getFileAttributeView(p, BasicFileAttributeView.class).setTimes(FileTime.fromMillis(modifiedMs), null, FileTime.fromMillis(createdMs));
            } catch (Exception ignored) { }
        } catch (IOException ignored) { }
    }

    public Map<Long, Integer> countsByTarget() {
        Map<Long, Integer> m = new java.util.HashMap<>();
        jdbc.query("SELECT target_id, COUNT(*) FROM conflicts GROUP BY target_id", rs -> { m.put(rs.getLong(1), rs.getInt(2)); });
        return m;
    }
}
