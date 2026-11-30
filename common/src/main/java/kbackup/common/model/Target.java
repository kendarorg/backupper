package kbackup.common.model;

/** A backup location exposed by the server to a user. */
public record Target(String name, String description) {
    public Target {
        if (name == null || name.isEmpty()) throw new IllegalArgumentException("target name required");
        if (description == null) description = "";
    }
}
