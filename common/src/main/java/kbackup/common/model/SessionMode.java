package kbackup.common.model;

/** What a session on a target does. Both take the target lock. */
public enum SessionMode {
    BACKUP(0), RESTORE(1);

    private final int id;
    SessionMode(int id) { this.id = id; }
    public int id() { return id; }

    public static SessionMode fromId(int id) {
        for (SessionMode t : values()) if (t.id == id) return t;
        throw new IllegalArgumentException("Unknown session mode id " + id);
    }
}
