package kbackup.server.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import kbackup.server.KBackupProperties;
import kbackup.server.service.LogService;
import kbackup.server.service.UserService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

@RestController
@RequestMapping("/api")
public class AuthController {
    private final UserService users;
    private final KBackupProperties props;
    private final LogService log;

    public AuthController(UserService users, KBackupProperties props, LogService log) {
        this.users = users;
        this.props = props;
        this.log = log;
    }

    public record LoginRequest(String username, String password) {}
    public record PasswordRequest(String oldPassword, String newPassword) {}

    static Map<String, Object> view(UserService.User u) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", u.id());
        m.put("username", u.username());
        m.put("role", u.role());
        m.put("mustChangePassword", u.mustChange());
        return m;
    }

    @PostMapping("/login")
    public ResponseEntity<?> login(@RequestBody LoginRequest r, HttpServletRequest req) {
        Optional<UserService.User> u = users.authenticate(r.username(), r.password());
        if (u.isEmpty()) {
            try { Thread.sleep(props.getLoginFailDelayMs()); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            log.warn(r.username(), null, null, "failed web login");
            return ResponseEntity.status(401).body(Map.of("error", "invalid user or password"));
        }
        HttpSession old = req.getSession(false);
        if (old != null) old.invalidate();
        req.getSession(true).setAttribute(WebConfig.USER_ATTR, u.get().id());
        return ResponseEntity.ok(view(u.get()));
    }

    @PostMapping("/logout")
    public Map<String, Object> logout(HttpServletRequest req) {
        HttpSession s = req.getSession(false);
        if (s != null) s.invalidate();
        return Map.of("ok", true);
    }

    @GetMapping("/me")
    public Map<String, Object> me(@RequestAttribute("kbackup.user") UserService.User u) { return view(u); }

    @PostMapping("/me/password")
    public Map<String, Object> password(@RequestAttribute("kbackup.user") UserService.User u, @RequestBody PasswordRequest r) {
        if (users.authenticate(u.username(), r.oldPassword()).isEmpty()) throw new IllegalArgumentException("old password is wrong");
        users.setPassword(u.id(), r.newPassword(), false);
        return Map.of("ok", true);
    }
}
