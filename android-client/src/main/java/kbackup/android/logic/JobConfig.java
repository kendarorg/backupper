package kbackup.android.logic;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.Properties;

/** A backup job configured on the device plus its run state. Plain Java; (de)serialised via {@link Properties}. */
public final class JobConfig {
    public static final String[] TYPES = {"STANDARD", "DATE_ORDERED", "MIRROR"};

    /** Display text for a type value. */
    public static String typeLabel(String type) { return "DATE_ORDERED".equals(type) ? "Date Ordered" : type; }

    public static String[] typeLabels() {
        String[] l = new String[TYPES.length];
        for (int i = 0; i < l.length; i++) l[i] = typeLabel(TYPES[i]);
        return l;
    }

    public String id;
    public String name = "";
    /** Absolute local source folder. */
    public String sourcePath = "";
    public String targetName = "";
    /** One of {@link #TYPES}. */
    public String type = "STANDARD";
    public boolean forceDeletions;
    public boolean enabled = true;
    /** Desired interval between runs. */
    public long intervalMinutes = 24 * 60;
    public boolean requireWifi = true;
    public boolean requireCharging;
    public long createdMs;
    public long lastSuccessMs;
    public long lastAttemptMs;
    public long lastMissedNotifiedMs;
    /** Last run outcome name (SUCCESS, PARTIAL, FAILED, CANCELLED) or empty. */
    public String lastOutcome = "";
    public String lastMessage = "";
    /** The last run was a server dry run (nothing stored). */
    public boolean lastDryRun;

    public JobConfig copy() { return decode(encode()); }

    public boolean isMirror() { return "MIRROR".equals(type); }

    public String encode() {
        Properties p = new Properties();
        p.setProperty("id", id == null ? "" : id);
        p.setProperty("name", name);
        p.setProperty("sourcePath", sourcePath);
        p.setProperty("targetName", targetName);
        p.setProperty("type", type);
        p.setProperty("forceDeletions", Boolean.toString(forceDeletions));
        p.setProperty("enabled", Boolean.toString(enabled));
        p.setProperty("intervalMinutes", Long.toString(intervalMinutes));
        p.setProperty("requireWifi", Boolean.toString(requireWifi));
        p.setProperty("requireCharging", Boolean.toString(requireCharging));
        p.setProperty("createdMs", Long.toString(createdMs));
        p.setProperty("lastSuccessMs", Long.toString(lastSuccessMs));
        p.setProperty("lastAttemptMs", Long.toString(lastAttemptMs));
        p.setProperty("lastMissedNotifiedMs", Long.toString(lastMissedNotifiedMs));
        p.setProperty("lastOutcome", lastOutcome);
        p.setProperty("lastMessage", lastMessage);
        p.setProperty("lastDryRun", Boolean.toString(lastDryRun));
        StringWriter w = new StringWriter();
        try { p.store(w, null); } catch (IOException e) { throw new IllegalStateException(e); }
        return w.toString();
    }

    public static JobConfig decode(String s) {
        Properties p = new Properties();
        try { p.load(new StringReader(s)); } catch (IOException e) { throw new IllegalArgumentException(e); }
        JobConfig j = new JobConfig();
        j.id = p.getProperty("id");
        j.name = p.getProperty("name", "");
        j.sourcePath = p.getProperty("sourcePath", "");
        j.targetName = p.getProperty("targetName", "");
        j.type = p.getProperty("type", "STANDARD");
        j.forceDeletions = Boolean.parseBoolean(p.getProperty("forceDeletions", "false"));
        j.enabled = Boolean.parseBoolean(p.getProperty("enabled", "true"));
        j.intervalMinutes = parseLong(p.getProperty("intervalMinutes"), 24 * 60);
        j.requireWifi = Boolean.parseBoolean(p.getProperty("requireWifi", "true"));
        j.requireCharging = Boolean.parseBoolean(p.getProperty("requireCharging", "false"));
        j.createdMs = parseLong(p.getProperty("createdMs"), 0);
        j.lastSuccessMs = parseLong(p.getProperty("lastSuccessMs"), 0);
        j.lastAttemptMs = parseLong(p.getProperty("lastAttemptMs"), 0);
        j.lastMissedNotifiedMs = parseLong(p.getProperty("lastMissedNotifiedMs"), 0);
        j.lastOutcome = p.getProperty("lastOutcome", "");
        j.lastMessage = p.getProperty("lastMessage", "");
        j.lastDryRun = Boolean.parseBoolean(p.getProperty("lastDryRun", "false"));
        return j;
    }

    private static long parseLong(String s, long dflt) {
        try { return s == null ? dflt : Long.parseLong(s.trim()); } catch (NumberFormatException e) { return dflt; }
    }

    /** Validation message for the job editor, or null when valid. */
    public String validate() {
        if (name == null || name.trim().isEmpty()) return "Name required";
        if (sourcePath == null || sourcePath.isEmpty()) return "Source folder required";
        if (targetName == null || targetName.isEmpty()) return "Server target required";
        boolean ok = false;
        for (String t : TYPES) ok |= t.equals(type);
        if (!ok) return "Unknown backup type";
        if (intervalMinutes < 15) return "Interval must be at least 15 minutes";
        return null;
    }
}
