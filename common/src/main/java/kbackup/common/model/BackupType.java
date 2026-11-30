package kbackup.common.model;

/** Backup type of a job (plan section 5). */
public enum BackupType {
    STANDARD(0), DATE_ORDERED(1), MIRROR(2);

    private final int id;
    BackupType(int id) { this.id = id; }
    public int id() { return id; }

    public static BackupType fromId(int id) {
        for (BackupType t : values()) if (t.id == id) return t;
        throw new IllegalArgumentException("Unknown backup type id " + id);
    }
}
