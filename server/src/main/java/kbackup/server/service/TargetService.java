package kbackup.server.service;

import kbackup.common.model.BackupType;
import kbackup.server.KBackupProperties;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.*;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/** Backup locations (targets): per-user folders under the storage root (plan 4). */
@Service
public class TargetService {
    public record Target(long id, long userId, String name, String path, String description, String typeHint, boolean indexed, long indexedMs, String dryRunMode, String boundDevice) {
        /** Stored override: null = inherit the server default, "DRY_RUN" = always dry run, "LIVE" = real writes. */
        public String mode() { return dryRunMode == null ? "INHERIT" : dryRunMode; }
        public Path dir() { return Paths.get(path); }
        public Path kbackup() { return dir().resolve(".kbackup"); }
        public Path tmp() { return kbackup().resolve("tmp"); }
        public Path conflicts() { return kbackup().resolve("conflicts"); }
        public Path deleted() { return kbackup().resolve("deleted"); }
    }

    private static final RowMapper<Target> MAP = (rs, i) -> new Target(rs.getLong("id"), rs.getLong("user_id"), rs.getString("name"),
            rs.getString("path"), rs.getString("description"), rs.getString("type_hint"), rs.getBoolean("indexed"), rs.getLong("indexed_ms"), rs.getString("dry_mode"), rs.getString("bound_device"));

    private static final String SEL = "SELECT t.*, d.mode AS dry_mode FROM targets t LEFT JOIN target_dry d ON d.target_id = t.id";
    private final JdbcTemplate jdbc;
    private SettingsService settings;
    private final KBackupProperties props;
    private final InventoryStore files;
    private final ConflictService conflicts;

    public TargetService(JdbcTemplate jdbc, KBackupProperties props, InventoryStore files, ConflictService conflicts) {
        this.jdbc = jdbc;
        this.props = props;
        this.files = files;
        this.conflicts = conflicts;
        Migrations.ensureColumn(jdbc, "targets", "bound_device", "VARCHAR(100) NULL");
    }

    @org.springframework.beans.factory.annotation.Autowired
    public void setSettings(@org.springframework.context.annotation.Lazy SettingsService settings) { this.settings = settings; }

    /** Effective dry-run state: per-target override, else the server default (dry run unless the admin switched it off). */
    public boolean isDryRun(Target t) {
        if ("LIVE".equals(t.dryRunMode())) return false;
        if ("DRY_RUN".equals(t.dryRunMode())) return true;
        return settings == null || settings.dryRunDefault();
    }

    /** @param mode INHERIT, DRY_RUN or LIVE */
    public void setDryRunMode(long id, String mode) {
        get(id);
        if (!List.of("INHERIT", "DRY_RUN", "LIVE").contains(mode)) throw new IllegalArgumentException("mode must be INHERIT, DRY_RUN or LIVE");
        jdbc.update("DELETE FROM target_dry WHERE target_id = ?", id);
        if (!"INHERIT".equals(mode)) jdbc.update("INSERT INTO target_dry (target_id, mode) VALUES (?, ?)", id, mode);
    }

    /** Mirror targets belong to one device: bound on the first live mirror backup. */
    public void bindDevice(long id, String device) { jdbc.update("UPDATE targets SET bound_device = ? WHERE id = ?", device, id); }

    public void clearBinding(long id) { get(id); jdbc.update("UPDATE targets SET bound_device = NULL WHERE id = ?", id); }

    public Path storageRoot() { return Paths.get(props.getStorageRoot()).toAbsolutePath().normalize(); }

    /** Result of a create: the target and a warning (non-empty mirror target etc.), may be null. */
    public record Created(Target target, String warning) {}

    public Created create(long userId, String name, String folder, String description, String typeHint) {
        if (name == null || name.isBlank() || name.length() > 100) throw new IllegalArgumentException("invalid target name");
        if (folder == null || folder.isBlank()) throw new IllegalArgumentException("folder required");
        if (typeHint != null && !typeHint.isBlank()) BackupType.valueOf(typeHint);
        else typeHint = null;
        Path root = storageRoot();
        Path p = root.resolve(folder.trim()).normalize();
        if (!p.startsWith(root) || p.equals(root)) throw new IllegalArgumentException("folder must be below the storage root " + root);
        if (p.toString().contains(".kbackup")) throw new IllegalArgumentException("reserved name .kbackup");
        for (Target t : list()) {
            Path o = t.dir();
            if (o.startsWith(p) || p.startsWith(o)) throw new IllegalArgumentException("folder overlaps target '" + t.name() + "'");
        }
        try {
            Files.createDirectories(p);
            Files.createDirectories(p.resolve(".kbackup/tmp"));
            Files.createDirectories(p.resolve(".kbackup/conflicts"));
            Files.createDirectories(p.resolve(".kbackup/deleted"));
        } catch (IOException e) {
            throw new IllegalArgumentException("cannot create folder: " + e.getMessage());
        }
        try {
            jdbc.update("INSERT INTO targets (user_id, name, path, description, type_hint) VALUES (?,?,?,?,?)", userId, name.trim(), p.toString(),
                    description == null ? "" : description, typeHint);
        } catch (DuplicateKeyException e) {
            throw new IllegalArgumentException("target name or folder already in use");
        }
        Target t = find(userId, name.trim()).orElseThrow();
        String warning = null;
        if ("MIRROR".equals(typeHint) && !isEmptyIgnoringKbackup(p))
            warning = "Folder is not empty: a MIRROR job will move every file that is not on the source into .kbackup/deleted.";
        return new Created(t, warning);
    }

    static boolean isEmptyIgnoringKbackup(Path p) {
        try (Stream<Path> s = Files.list(p)) {
            return s.noneMatch(x -> !x.getFileName().toString().equals(".kbackup"));
        } catch (IOException e) { return true; }
    }

    public void update(long id, String description, String typeHint) {
        if (typeHint != null && !typeHint.isBlank()) BackupType.valueOf(typeHint); else typeHint = null;
        jdbc.update("UPDATE targets SET description = ?, type_hint = ? WHERE id = ?", description == null ? "" : description, typeHint, id);
    }

    /** Removes the target record and its index, not the stored files. */
    public void delete(long id) {
        conflicts.discardAll(get(id));
        files.deleteAll(id);
        jdbc.update("DELETE FROM target_dry WHERE target_id = ?", id);
        jdbc.update("DELETE FROM targets WHERE id = ?", id);
    }

    public Target get(long id) { return jdbc.query(SEL + " WHERE t.id = ?", MAP, id).stream().findFirst()
            .orElseThrow(() -> new IllegalArgumentException("no such target")); }

    public Optional<Target> find(long userId, String name) {
        return jdbc.query(SEL + " WHERE t.user_id = ? AND t.name = ?", MAP, userId, name).stream().findFirst();
    }

    public List<Target> list() { return jdbc.query(SEL + " ORDER BY t.user_id, t.name", MAP); }

    public List<Target> listForUser(long userId) { return jdbc.query(SEL + " WHERE t.user_id = ? ORDER BY t.name", MAP, userId); }

    public void markIndexed(long id) { jdbc.update("UPDATE targets SET indexed = TRUE, indexed_ms = ? WHERE id = ?", System.currentTimeMillis(), id); }

    public void ensureDirs(Target t) throws IOException {
        Files.createDirectories(t.tmp());
        Files.createDirectories(t.conflicts());
        Files.createDirectories(t.deleted());
    }

    /** Empties .kbackup/tmp. */
    public void cleanTmp(Target t) {
        try (Stream<Path> s = Files.list(t.tmp())) {
            s.forEach(p -> { try { Files.deleteIfExists(p); } catch (IOException ignored) { } });
        } catch (IOException ignored) { }
    }
}
