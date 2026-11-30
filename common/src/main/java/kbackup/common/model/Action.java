package kbackup.common.model;

/** Result of comparing a source file with the target (plan section 7). */
public enum Action {
    UPLOAD(0), OVERWRITE(1), CONFLICT(2), SKIP(3);

    private final int id;
    Action(int id) { this.id = id; }
    public int id() { return id; }

    public static Action fromId(int id) {
        for (Action t : values()) if (t.id == id) return t;
        throw new IllegalArgumentException("Unknown action id " + id);
    }
}
