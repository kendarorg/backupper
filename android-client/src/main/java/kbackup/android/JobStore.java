package kbackup.android;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import kbackup.android.logic.JobConfig;

/** Persists jobs (one SharedPreferences entry per job). All access is synchronized on the class. */
public final class JobStore {
    private static final String FILE = "kbackup-jobs";
    private JobStore() {}

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static synchronized List<JobConfig> all(Context c) {
        List<JobConfig> out = new ArrayList<>();
        for (Map.Entry<String, ?> e : prefs(c).getAll().entrySet()) {
            try { out.add(JobConfig.decode((String) e.getValue())); } catch (RuntimeException ex) { /* skip corrupt entry */ }
        }
        out.sort(Comparator.comparing((JobConfig j) -> j.name.toLowerCase()).thenComparing(j -> j.id));
        return out;
    }

    public static synchronized JobConfig get(Context c, String id) {
        String s = prefs(c).getString(id, null);
        return s == null ? null : JobConfig.decode(s);
    }

    /** Saves the job; assigns an id and creation time when new. */
    public static synchronized void save(Context c, JobConfig j) {
        if (j.id == null || j.id.isEmpty()) j.id = UUID.randomUUID().toString();
        if (j.createdMs == 0) j.createdMs = System.currentTimeMillis();
        prefs(c).edit().putString(j.id, j.encode()).apply();
    }

    public static synchronized void delete(Context c, String id) { prefs(c).edit().remove(id).apply(); }

    /** Atomic read-modify-write of the run state; no-op if the job was deleted meanwhile. */
    public static synchronized void update(Context c, String id, Consumer<JobConfig> change) {
        JobConfig j = get(c, id);
        if (j == null) return;
        change.accept(j);
        prefs(c).edit().putString(id, j.encode()).apply();
    }
}
