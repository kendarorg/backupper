package kbackup.server.service;

import kbackup.common.model.FileEntry;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

/** File inventory table (plan 11.2). */
@Repository
public class InventoryStore {
    public record FileRec(long id, String path, String sourcePath, long size, long createdMs, long modifiedMs, long refMs, String device) {
        public FileEntry toEntry() { return new FileEntry(path, sourcePath, size, createdMs, modifiedMs); }
    }

    private static final RowMapper<FileRec> MAP = (rs, i) -> new FileRec(rs.getLong("id"), rs.getString("path"), rs.getString("source_path"),
            rs.getLong("size"), rs.getLong("created_ms"), rs.getLong("modified_ms"), rs.getLong("ref_ms"), rs.getString("device"));

    private final JdbcTemplate jdbc;

    public InventoryStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        Migrations.ensureColumn(jdbc, "files", "device", "VARCHAR(100) NULL");
    }

    static String hash(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    public Optional<FileRec> find(long targetId, String path) {
        return jdbc.query("SELECT * FROM files WHERE target_id = ? AND path_hash = ?", MAP, targetId, hash(path)).stream()
                .filter(f -> f.path().equals(path)).findFirst();
    }

    /** Any device (used where the device does not matter). */
    public Optional<FileRec> findBySource(long targetId, String sourcePath) { return findBySource(targetId, null, sourcePath); }

    /** Entry with this source path that belongs to {@code device} or to no device (found by the index scan); own entries win. */
    public Optional<FileRec> findBySource(long targetId, String device, String sourcePath) {
        List<FileRec> l = jdbc.query("SELECT * FROM files WHERE target_id = ? AND source_hash = ?", MAP, targetId, hash(sourcePath)).stream()
                .filter(f -> sourcePath.equals(f.sourcePath())).toList();
        if (device == null) return l.stream().findFirst();
        Optional<FileRec> own = l.stream().filter(f -> device.equals(f.device())).findFirst();
        if (own.isPresent()) return own;
        return l.stream().filter(f -> f.device() == null).findFirst();
    }

    public void upsert(long targetId, String path, String sourcePath, long size, long createdMs, long modifiedMs, long refMs) {
        upsert(targetId, path, sourcePath, size, createdMs, modifiedMs, refMs, null);
    }

    public void upsert(long targetId, String path, String sourcePath, long size, long createdMs, long modifiedMs, long refMs, String device) {
        String sh = sourcePath == null ? null : hash(sourcePath);
        int n = jdbc.update("UPDATE files SET source_path = ?, source_hash = ?, size = ?, created_ms = ?, modified_ms = ?, ref_ms = ?, device = ? WHERE target_id = ? AND path_hash = ?",
                sourcePath, sh, size, createdMs, modifiedMs, refMs, device, targetId, hash(path));
        if (n == 0) jdbc.update("INSERT INTO files (target_id, path, path_hash, source_path, source_hash, size, created_ms, modified_ms, ref_ms, device) VALUES (?,?,?,?,?,?,?,?,?,?)",
                targetId, path, hash(path), sourcePath, sh, size, createdMs, modifiedMs, refMs, device);
    }

    /** One row for {@link #insertBatch}: new file, none existing at this path. */
    public record NewFile(String path, String sourcePath, long size, long modifiedMs) {}

    public void insertBatch(long targetId, List<NewFile> rows) {
        if (rows.isEmpty()) return;
        jdbc.batchUpdate("INSERT INTO files (target_id, path, path_hash, source_path, source_hash, size, created_ms, modified_ms, ref_ms, device) VALUES (?,?,?,?,?,?,?,?,?,NULL)",
                rows, 1000, (ps, r) -> {
                    ps.setLong(1, targetId);
                    ps.setString(2, r.path());
                    ps.setString(3, hash(r.path()));
                    ps.setString(4, r.sourcePath());
                    ps.setString(5, r.sourcePath() == null ? null : hash(r.sourcePath()));
                    ps.setLong(6, r.size());
                    ps.setLong(7, r.modifiedMs());
                    ps.setLong(8, r.modifiedMs());
                    ps.setLong(9, r.modifiedMs());
                });
    }

    /** Records the source path (and device) on an entry that was found by the index scan. */
    public void setSource(long id, String sourcePath, String device) {
        jdbc.update("UPDATE files SET source_path = ?, source_hash = ?, device = ? WHERE id = ?", sourcePath, hash(sourcePath), device, id);
    }

    public void updateStat(long id, long size, long modifiedMs) {
        jdbc.update("UPDATE files SET size = ?, modified_ms = ? WHERE id = ?", size, modifiedMs, id);
    }

    public void delete(long targetId, String path) {
        jdbc.update("DELETE FROM files WHERE target_id = ? AND path_hash = ?", targetId, hash(path));
    }

    public void deleteById(long id) { jdbc.update("DELETE FROM files WHERE id = ?", id); }

    public void deleteAll(long targetId) { jdbc.update("DELETE FROM files WHERE target_id = ?", targetId); }

    public List<FileRec> page(long targetId, long afterId, int limit) {
        return jdbc.query("SELECT * FROM files WHERE target_id = ? AND id > ? ORDER BY id LIMIT " + limit, MAP, targetId, afterId);
    }

    /** Date Ordered inventory of one device: its own files plus files without a device. */
    public List<FileRec> pageForDevice(long targetId, String device, long afterId, int limit) {
        return jdbc.query("SELECT * FROM files WHERE target_id = ? AND id > ? AND (device IS NULL OR device = ?) ORDER BY id LIMIT " + limit, MAP, targetId, afterId, device);
    }

    public int count(long targetId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM files WHERE target_id = ?", Integer.class, targetId);
        return n == null ? 0 : n;
    }
}
