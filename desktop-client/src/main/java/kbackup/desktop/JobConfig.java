package kbackup.desktop;

import kbackup.common.model.BackupType;

import java.util.*;

/** One backup job: local source folder + server target + type + schedule. */
public final class JobConfig {
    public String id = UUID.randomUUID().toString().substring(0, 8);
    public String name = "";
    public String sourcePath = "";
    public String target = "";
    public BackupType type = BackupType.STANDARD;
    /** Mirror: override the deletion guard on scheduled/manual runs. */
    public boolean forceDeletions;
    public boolean enabled = true;
    public Schedule schedule = new Schedule();
    public long createdMs = System.currentTimeMillis();
    public long lastStartMs;
    public String lastOutcome = "";
    public String lastMessage = "";
    public boolean lastDryRun;

    @SuppressWarnings("unchecked")
    public static JobConfig fromMap(Map<String, Object> m, JobConfig base) {
        JobConfig j = base != null ? base : new JobConfig();
        if (m.get("id") != null && base == null) j.id = Json.str(m, "id", j.id);
        j.name = Json.str(m, "name", j.name).trim();
        j.sourcePath = Json.str(m, "sourcePath", j.sourcePath).trim();
        j.target = Json.str(m, "target", j.target).trim();
        try { j.type = BackupType.valueOf(Json.str(m, "type", j.type.name()).toUpperCase()); }
        catch (IllegalArgumentException e) { throw new IllegalArgumentException("bad backup type"); }
        j.forceDeletions = Json.bool(m, "forceDeletions", j.forceDeletions);
        j.enabled = Json.bool(m, "enabled", j.enabled);
        if (m.get("schedule") instanceof Map<?, ?> sm) j.schedule = Schedule.fromMap((Map<String, Object>) sm);
        j.createdMs = Json.lng(m, "createdMs", j.createdMs);
        j.lastStartMs = Json.lng(m, "lastStartMs", j.lastStartMs);
        j.lastOutcome = Json.str(m, "lastOutcome", j.lastOutcome);
        j.lastMessage = Json.str(m, "lastMessage", j.lastMessage);
        j.lastDryRun = Json.bool(m, "lastDryRun", j.lastDryRun);
        return j;
    }

    public void validate() {
        if (sourcePath.isEmpty()) throw new IllegalArgumentException("source folder required");
        if (target.isEmpty()) throw new IllegalArgumentException("server target required");
        if (name.isEmpty()) name = target;
    }

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("name", name);
        m.put("sourcePath", sourcePath);
        m.put("target", target);
        m.put("type", type.name());
        m.put("forceDeletions", forceDeletions);
        m.put("enabled", enabled);
        m.put("schedule", schedule.toMap());
        m.put("createdMs", createdMs);
        m.put("lastStartMs", lastStartMs);
        m.put("lastOutcome", lastOutcome);
        m.put("lastMessage", lastMessage);
        m.put("lastDryRun", lastDryRun);
        return m;
    }
}
