package kbackup.server.service;

import org.springframework.stereotype.Service;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** Per-target exclusive lock: no concurrent backups, restores, scans or conflict resolutions on one target. */
@Service
public class LockManager {
    private final ConcurrentMap<Long, String> locks = new ConcurrentHashMap<>();

    public boolean tryLock(long targetId, String holder) { return locks.putIfAbsent(targetId, holder) == null; }

    public void unlock(long targetId, String holder) { locks.remove(targetId, holder); }

    public String holder(long targetId) { return locks.get(targetId); }
}
