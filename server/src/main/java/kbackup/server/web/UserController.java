package kbackup.server.web;

import kbackup.server.service.*;
import kbackup.server.tcp.Session;
import kbackup.server.tcp.SessionManager;
import org.springframework.web.bind.annotation.*;

import java.util.*;

/** Endpoints for every logged-in user: own backups, run summaries, active sessions (plan 13). */
@RestController
@RequestMapping("/api/my")
public class UserController {
    private final TargetService targets;
    private final InventoryStore files;
    private final RunService runs;
    private final ConflictService conflicts;
    private final LockManager locks;
    private final SessionManager sessions;
    private final UserService users;

    public UserController(TargetService targets, InventoryStore files, RunService runs, ConflictService conflicts, LockManager locks,
                          SessionManager sessions, UserService users) {
        this.targets = targets;
        this.files = files;
        this.runs = runs;
        this.conflicts = conflicts;
        this.locks = locks;
        this.sessions = sessions;
        this.users = users;
    }

    @GetMapping("/targets")
    public List<Map<String, Object>> targets(@RequestAttribute("kbackup.user") UserService.User u) {
        List<Map<String, Object>> out = new ArrayList<>();
        Map<Long, Integer> cc = conflicts.countsByTarget();
        for (TargetService.Target t : targets.listForUser(u.id())) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", t.id());
            m.put("name", t.name());
            m.put("description", t.description());
            m.put("typeHint", t.typeHint());
            m.put("files", files.count(t.id()));
            m.put("conflicts", cc.getOrDefault(t.id(), 0));
            m.put("dryRun", targets.isDryRun(t));
            m.put("busy", locks.holder(t.id()) != null);
            m.put("lastRun", runs.lastForTarget(t.id()));
            out.add(m);
        }
        return out;
    }

    @GetMapping("/runs")
    public List<Map<String, Object>> runs(@RequestAttribute("kbackup.user") UserService.User u, @RequestParam(defaultValue = "100") int limit) {
        return runs.list(u.username(), limit);
    }

    @GetMapping("/runs/{id}/plan")
    public Map<String, Object> runPlan(@RequestAttribute("kbackup.user") UserService.User u, @PathVariable long id,
                                       @RequestParam(defaultValue = "0") int offset, @RequestParam(defaultValue = "1000") int limit) {
        Map<String, Object> p = runs.plan(id, offset, limit);
        if (!u.username().equals(((Map<?, ?>) p.get("run")).get("username"))) throw new IllegalArgumentException("no such run");
        return p;
    }

    @GetMapping("/sessions")
    public List<Map<String, Object>> sessions(@RequestAttribute("kbackup.user") UserService.User u) {
        return sessions.list().stream().filter(s -> s.user.id() == u.id()).map(Session::view).toList();
    }

    @GetMapping("/devices")
    public List<Map<String, Object>> devices(@RequestAttribute("kbackup.user") UserService.User u) { return users.devices(u.id()); }
}
