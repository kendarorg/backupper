package kbackup.server.tcp;

import kbackup.server.service.LockManager;
import kbackup.server.service.LogService;
import kbackup.server.service.SettingsService;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class SessionManager {
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final Map<String, Session> byToken = new ConcurrentHashMap<>();
    private final LockManager locks;
    private final SettingsService settings;
    private final LogService log;

    public SessionManager(LockManager locks, SettingsService settings, LogService log) {
        this.locks = locks;
        this.settings = settings;
        this.log = log;
    }

    public void register(Session s) { sessions.put(s.id, s); byToken.put(s.tokenHex(), s); }

    /** Removes the session and releases the target lock. */
    public void unregister(Session s) {
        sessions.remove(s.id);
        byToken.remove(s.tokenHex());
        locks.unlock(s.target.id(), s.id);
    }

    public Session byToken(byte[] token) { return token == null ? null : byToken.get(java.util.HexFormat.of().formatHex(token)); }

    public List<Session> list() {
        List<Session> l = new ArrayList<>(sessions.values());
        l.sort(Comparator.comparingLong(s -> s.startMs));
        return l;
    }

    public boolean kill(String id, String reason) {
        Session s = sessions.get(id);
        if (s == null) return false;
        s.kill(reason);
        return true;
    }

    /** Inactivity timeout (plan 9.1): activity on any connection resets it. */
    @Scheduled(fixedDelay = 2000)
    public void sweep() {
        long limit = Math.max(10, settings.get().inactivityTimeoutSec()) * 1000L;
        long now = System.currentTimeMillis();
        for (Session s : sessions.values()) {
            if (!s.killed && now - s.lastActivity > limit) {
                log.warn(s.user.username(), s.device, s.target.name(), "session timed out after " + limit / 1000 + "s of inactivity");
                s.kill("inactivity timeout");
            }
        }
    }
}
