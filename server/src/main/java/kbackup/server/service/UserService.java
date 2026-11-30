package kbackup.server.service;

import kbackup.server.KBackupProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.util.List;
import java.util.Optional;

@Service
public class UserService {
    private static final Logger log = LoggerFactory.getLogger("kbackup.server");

    public record User(long id, String username, String role, boolean mustChange, long createdMs) {
        public boolean admin() { return "admin".equals(role); }
    }

    private static final RowMapper<User> MAP = (rs, i) -> new User(rs.getLong("id"), rs.getString("username"), rs.getString("role"),
            rs.getBoolean("must_change"), rs.getLong("created_ms"));

    private final JdbcTemplate jdbc;
    private final KBackupProperties props;
    private final BCryptPasswordEncoder enc = new BCryptPasswordEncoder();

    public UserService(JdbcTemplate jdbc, KBackupProperties props) {
        this.jdbc = jdbc;
        this.props = props;
    }

    /** Default admin bootstrap (plan 4): env password if set, else generated and logged. */
    @EventListener(ApplicationReadyEvent.class)
    public void bootstrap() {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM users", Integer.class);
        if (n != null && n > 0) return;
        String pw = props.getAdminPassword();
        boolean generated = pw == null || pw.isBlank();
        if (generated) pw = randomPassword();
        create("admin", pw, "admin", true);
        if (generated) log.warn("=== Default admin created. username: admin  password: {}  (change it after first login) ===", pw);
        else log.warn("Default admin created with the password from KBACKUP_ADMIN_PASSWORD; it must be changed after first login.");
    }

    static String randomPassword() {
        String alphabet = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789";
        SecureRandom r = new SecureRandom();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 16; i++) sb.append(alphabet.charAt(r.nextInt(alphabet.length())));
        return sb.toString();
    }

    public User create(String username, String password, String role, boolean mustChange) {
        String u = normalize(username);
        if (u.isEmpty() || u.length() > 100 || !u.matches("[\\p{L}\\p{N}._@-]+")) throw new IllegalArgumentException("invalid username");
        if (password == null || password.length() < 4) throw new IllegalArgumentException("password too short (min 4)");
        if (!"admin".equals(role) && !"user".equals(role)) throw new IllegalArgumentException("role must be user or admin");
        try {
            jdbc.update("INSERT INTO users (username, password_hash, role, must_change, created_ms) VALUES (?,?,?,?,?)",
                    u, enc.encode(password), role, mustChange, System.currentTimeMillis());
        } catch (DuplicateKeyException e) {
            throw new IllegalArgumentException("user already exists");
        }
        return find(u).orElseThrow();
    }

    static String normalize(String u) { return u == null ? "" : u.trim().toLowerCase(); }

    public Optional<User> find(String username) {
        return jdbc.query("SELECT * FROM users WHERE username = ?", MAP, normalize(username)).stream().findFirst();
    }

    public Optional<User> find(long id) {
        return jdbc.query("SELECT * FROM users WHERE id = ?", MAP, id).stream().findFirst();
    }

    public List<User> list() { return jdbc.query("SELECT * FROM users ORDER BY username", MAP); }

    /** @return the user when the credentials are valid. */
    public Optional<User> authenticate(String username, String password) {
        if (username == null || password == null) return Optional.empty();
        List<String> h = jdbc.queryForList("SELECT password_hash FROM users WHERE username = ?", String.class, normalize(username));
        if (h.isEmpty()) { enc.matches(password, "$2a$10$7EqJtq98hPqEX7fNZaFWoOa8lOl7Bqn6KQe1tQ9sPaCyDUh1P9Ntu"); return Optional.empty(); }
        if (!enc.matches(password, h.get(0))) return Optional.empty();
        return find(username);
    }

    public void setPassword(long id, String password, boolean mustChange) {
        if (password == null || password.length() < 4) throw new IllegalArgumentException("password too short (min 4)");
        jdbc.update("UPDATE users SET password_hash = ?, must_change = ? WHERE id = ?", enc.encode(password), mustChange, id);
    }

    public void setRole(long id, String role) {
        if (!"admin".equals(role) && !"user".equals(role)) throw new IllegalArgumentException("role must be user or admin");
        User u = find(id).orElseThrow(() -> new IllegalArgumentException("no such user"));
        if (u.admin() && "user".equals(role) && adminCount() <= 1) throw new IllegalArgumentException("cannot demote the last admin");
        jdbc.update("UPDATE users SET role = ? WHERE id = ?", role, id);
    }

    public void delete(long id) {
        User u = find(id).orElseThrow(() -> new IllegalArgumentException("no such user"));
        if (u.admin() && adminCount() <= 1) throw new IllegalArgumentException("cannot delete the last admin");
        Integer t = jdbc.queryForObject("SELECT COUNT(*) FROM targets WHERE user_id = ?", Integer.class, id);
        if (t != null && t > 0) throw new IllegalArgumentException("user still owns targets; delete them first");
        jdbc.update("DELETE FROM devices WHERE user_id = ?", id);
        jdbc.update("DELETE FROM users WHERE id = ?", id);
    }

    private int adminCount() {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE role = 'admin'", Integer.class);
        return n == null ? 0 : n;
    }

    public void touchDevice(long userId, String deviceId) {
        long now = System.currentTimeMillis();
        if (jdbc.update("UPDATE devices SET last_seen_ms = ? WHERE user_id = ? AND device_id = ?", now, userId, deviceId) == 0) {
            try { jdbc.update("INSERT INTO devices (user_id, device_id, first_seen_ms, last_seen_ms) VALUES (?,?,?,?)", userId, deviceId, now, now); }
            catch (DuplicateKeyException ignored) { }
        }
    }

    public List<java.util.Map<String, Object>> devices(long userId) {
        return jdbc.queryForList("SELECT device_id, first_seen_ms, last_seen_ms FROM devices WHERE user_id = ? ORDER BY last_seen_ms DESC", userId);
    }
}
