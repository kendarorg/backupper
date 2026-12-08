package kbackup.server.web;

import kbackup.server.service.*;
import kbackup.server.tcp.Session;
import kbackup.server.tcp.SessionManager;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.*;

@RestController
@RequestMapping("/api/admin")
public class AdminController {
    private final UserService users;
    private final TargetService targets;
    private final InventoryStore files;
    private final IndexService index;
    private final ConflictService conflicts;
    private final SettingsService settings;
    private final SessionManager sessions;
    private final RunService runs;
    private final LogService log;
    private final LockManager locks;
    private final SelfBackupService selfBackup;
    private final MaintenanceService maintenance;

    public AdminController(UserService users, TargetService targets, InventoryStore files, IndexService index, ConflictService conflicts,
                           SettingsService settings, SessionManager sessions, RunService runs, LogService log, LockManager locks,
                           SelfBackupService selfBackup, MaintenanceService maintenance) {
        this.users = users;
        this.targets = targets;
        this.files = files;
        this.index = index;
        this.conflicts = conflicts;
        this.settings = settings;
        this.sessions = sessions;
        this.runs = runs;
        this.log = log;
        this.locks = locks;
        this.selfBackup = selfBackup;
        this.maintenance = maintenance;
    }

    // ---- users
    public record CreateUser(String username, String password, String role) {}
    public record RoleBody(String role) {}
    public record PasswordBody(String password) {}

    @GetMapping("/users")
    public List<Map<String, Object>> users() { return users.list().stream().map(AuthController::view).toList(); }

    @PostMapping("/users")
    public Map<String, Object> createUser(@RequestBody CreateUser r) {
        UserService.User u = users.create(r.username(), r.password(), r.role() == null ? "user" : r.role(), true);
        log.info(null, null, null, "user created: " + u.username() + " (" + u.role() + ")");
        return AuthController.view(u);
    }

    @PutMapping("/users/{id}/role")
    public Map<String, Object> role(@PathVariable long id, @RequestBody RoleBody r) { users.setRole(id, r.role()); return Map.of("ok", true); }

    @PutMapping("/users/{id}/password")
    public Map<String, Object> resetPassword(@PathVariable long id, @RequestBody PasswordBody r) { users.setPassword(id, r.password(), true); return Map.of("ok", true); }

    @DeleteMapping("/users/{id}")
    public Map<String, Object> deleteUser(@PathVariable long id, @RequestAttribute("kbackup.user") UserService.User me) {
        if (me.id() == id) throw new IllegalArgumentException("cannot delete yourself");
        users.delete(id);
        return Map.of("ok", true);
    }

    @GetMapping("/users/{id}/devices")
    public List<Map<String, Object>> devices(@PathVariable long id) { return users.devices(id); }

    // ---- targets
    public record TargetBody(Long userId, String name, String folder, String description, String typeHint) {}

    private Map<String, Object> view(TargetService.Target t, Map<Long, String> owners, Map<Long, Integer> cc) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", t.id());
        m.put("userId", t.userId());
        m.put("owner", owners.get(t.userId()));
        m.put("name", t.name());
        m.put("path", t.path());
        m.put("description", t.description());
        m.put("typeHint", t.typeHint());
        m.put("indexed", t.indexed());
        m.put("indexedMs", t.indexedMs());
        m.put("files", files.count(t.id()));
        m.put("conflicts", cc.getOrDefault(t.id(), 0));
        m.put("lockedBy", locks.holder(t.id()));
        m.put("boundDevice", t.boundDevice());
        m.put("dryRunMode", t.mode());
        m.put("dryRun", targets.isDryRun(t));
        m.put("scan", index.status(t.id()));
        return m;
    }

    private Map<Long, String> owners() {
        Map<Long, String> o = new HashMap<>();
        for (UserService.User u : users.list()) o.put(u.id(), u.username());
        return o;
    }

    @GetMapping("/targets")
    public List<Map<String, Object>> targets() {
        Map<Long, String> o = owners();
        Map<Long, Integer> cc = conflicts.countsByTarget();
        return targets.list().stream().map(t -> view(t, o, cc)).toList();
    }

    @PostMapping("/targets")
    public Map<String, Object> createTarget(@RequestBody TargetBody b) {
        if (b.userId() == null || users.find(b.userId()).isEmpty()) throw new IllegalArgumentException("unknown user");
        TargetService.Created c = targets.create(b.userId(), b.name(), b.folder(), b.description(), b.typeHint());
        index.startAsync(c.target().id());
        log.info(null, null, c.target().name(), "target created at " + c.target().path());
        Map<String, Object> m = view(c.target(), owners(), Map.of());
        m.put("warning", c.warning());
        return m;
    }

    @PutMapping("/targets/{id}")
    public Map<String, Object> updateTarget(@PathVariable long id, @RequestBody TargetBody b) {
        targets.update(id, b.description(), b.typeHint());
        return Map.of("ok", true);
    }

    public record DryRunBody(String mode, Boolean confirmLive) {}

    /** mode INHERIT, DRY_RUN or LIVE. Going live (LIVE) is an explicit action and needs confirmLive=true. Running sessions keep their state. */
    @PutMapping("/targets/{id}/dryrun")
    public Map<String, Object> setDryRun(@PathVariable long id, @RequestBody DryRunBody b) {
        TargetService.Target t = targets.get(id);
        if ("LIVE".equals(b.mode()) && !Boolean.TRUE.equals(b.confirmLive()))
            throw new IllegalArgumentException("switching a target live must be confirmed explicitly (confirmLive=true)");
        targets.setDryRunMode(id, b.mode());
        TargetService.Target n = targets.get(id);
        log.warn(null, null, t.name(), "dry run mode set to " + n.mode() + " (effective: " + (targets.isDryRun(n) ? "DRY RUN" : "LIVE") + ")");
        return Map.of("ok", true, "dryRunMode", n.mode(), "dryRun", targets.isDryRun(n));
    }

    @PostMapping("/targets/{id}/unbind")
    public Map<String, Object> unbindDevice(@PathVariable long id) {
        TargetService.Target t = targets.get(id);
        targets.clearBinding(id);
        log.warn(null, null, t.name(), "mirror device binding cleared (was " + t.boundDevice() + ")");
        return Map.of("ok", true);
    }

    @DeleteMapping("/targets/{id}")
    public Map<String, Object> deleteTarget(@PathVariable long id) {
        TargetService.Target t = targets.get(id);
        if (!locks.tryLock(id, "delete")) throw new IllegalStateException("target is in use");
        try { targets.delete(id); } finally { locks.unlock(id, "delete"); }
        log.info(null, null, t.name(), "target removed (files on disk are kept)");
        return Map.of("ok", true);
    }

    @PostMapping("/targets/{id}/scan")
    public Map<String, Object> scan(@PathVariable long id) {
        index.startAsync(id);
        return Map.of("started", true);
    }

    // ---- settings
    @GetMapping("/settings")
    public SettingsService.AppSettings settings() { return settings.get(); }

    @PutMapping("/settings")
    public SettingsService.AppSettings updateSettings(@RequestBody SettingsService.AppSettings s, @RequestParam(defaultValue = "false") boolean confirmLive) {
        if (!s.dryRunDefault() && settings.dryRunDefault() && !confirmLive)
            throw new IllegalArgumentException("turning dry run off by default must be confirmed explicitly (confirmLive=true)");
        SettingsService.AppSettings n = settings.update(s);
        log.info(null, null, null, "settings updated");
        return n;
    }

    // ---- sessions
    @GetMapping("/sessions")
    public List<Map<String, Object>> sessions() { return sessions.list().stream().map(Session::view).toList(); }

    @DeleteMapping("/sessions/{id}")
    public ResponseEntity<?> kill(@PathVariable String id, @RequestAttribute("kbackup.user") UserService.User me) {
        if (!sessions.kill(id, "killed by admin " + me.username())) return ResponseEntity.status(404).body(Map.of("error", "no such session"));
        log.warn(me.username(), null, null, "session " + id + " killed");
        return ResponseEntity.ok(Map.of("ok", true));
    }

    // ---- conflicts
    public record ResolveBody(String resolution) {}

    @GetMapping("/conflicts")
    public List<Map<String, Object>> conflicts(@RequestParam(required = false) Long targetId) {
        Map<Long, String> names = new HashMap<>();
        for (TargetService.Target t : targets.list()) names.put(t.id(), t.name());
        List<Map<String, Object>> out = new ArrayList<>();
        for (ConflictService.Conflict c : conflicts.list(targetId)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", c.id());
            m.put("targetId", c.targetId());
            m.put("target", names.get(c.targetId()));
            m.put("existingPath", c.existingPath());
            m.put("sourcePath", c.sourcePath());
            m.put("size", c.size());
            m.put("modifiedMs", c.modifiedMs());
            m.put("reason", c.reason());
            m.put("device", c.device());
            m.put("detectedMs", c.detectedMs());
            files.find(c.targetId(), c.existingPath()).ifPresent(f -> { m.put("existingSize", f.size()); m.put("existingModifiedMs", f.modifiedMs()); });
            out.add(m);
        }
        return out;
    }

    @PostMapping("/conflicts/{id}/resolve")
    public Map<String, Object> resolve(@PathVariable long id, @RequestBody ResolveBody b) throws IOException {
        ConflictService.Conflict c = conflicts.get(id);
        TargetService.Target t = targets.get(c.targetId());
        if (targets.isDryRun(t)) throw new IllegalStateException("target is in dry run: conflicts cannot be resolved (they change files); switch the target live first");
        if (!locks.tryLock(t.id(), "conflict-resolve")) throw new IllegalStateException("target is in use by a session");
        try {
            String r = conflicts.resolve(t, id, b.resolution());
            log.info(null, null, t.name(), "conflict " + id + " resolved: " + r);
            return Map.of("ok", true, "result", r);
        } finally {
            locks.unlock(t.id(), "conflict-resolve");
        }
    }

    // ---- runs, logs
    @GetMapping("/runs")
    public List<Map<String, Object>> runs(@RequestParam(defaultValue = "200") int limit) { return runs.list(null, limit); }

    @GetMapping("/runs/{id}/plan")
    public Map<String, Object> runPlan(@PathVariable long id, @RequestParam(defaultValue = "0") int offset, @RequestParam(defaultValue = "1000") int limit) {
        return runs.plan(id, offset, limit);
    }

    @GetMapping("/logs")
    public List<Map<String, Object>> logs(@RequestParam(required = false) String level, @RequestParam(required = false) String q,
                                          @RequestParam(required = false) String user, @RequestParam(defaultValue = "300") int limit) {
        return log.query(level, q, user, limit);
    }

    // ---- self-backup, maintenance
    @GetMapping("/selfbackup")
    public Map<String, Object> selfBackupStatus() { return selfBackup.status(); }

    @PostMapping("/selfbackup/run")
    public Map<String, Object> selfBackupRun() { return selfBackup.run(); }

    @PostMapping("/maintenance/purge-deleted")
    public Map<String, Object> purge() { return Map.of("purged", maintenance.purgeDeleted()); }
}
