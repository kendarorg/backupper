package kbackup.common.model;

/** Outcome of a run. PARTIAL = finished but some files failed or a deletion step was aborted. */
public enum Outcome {
    SUCCESS(0), PARTIAL(1), FAILED(2), CANCELLED(3);

    private final int id;
    Outcome(int id) { this.id = id; }
    public int id() { return id; }

    public static Outcome fromId(int id) {
        for (Outcome t : values()) if (t.id == id) return t;
        throw new IllegalArgumentException("Unknown outcome id " + id);
    }
}
