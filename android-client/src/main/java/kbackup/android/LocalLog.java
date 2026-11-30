package kbackup.android;

import android.content.Context;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import kbackup.android.logic.LogRotation;
import kbackup.common.client.LogLevel;
import kbackup.common.model.RunSummary;

/** Local logs (plan 14): weekly rotated log files plus run summaries kept for 6 months. */
public final class LocalLog {
    private static final int KEEP_WEEKS = 8;
    private static final long SUMMARY_KEEP_MS = 183L * 24 * 3600 * 1000;
    private static File dir;

    private LocalLog() {}

    public static synchronized void init(Context c) {
        dir = new File(c.getApplicationContext().getFilesDir(), "logs");
        dir.mkdirs();
    }

    public static synchronized void log(LogLevel level, String message) {
        if (dir == null) return;
        long now = System.currentTimeMillis();
        String name = LogRotation.fileName(now, ZoneId.systemDefault());
        File f = new File(dir, name);
        boolean fresh = !f.exists();
        try (Writer w = new OutputStreamWriter(new FileOutputStream(f, true), StandardCharsets.UTF_8)) {
            w.write(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date(now)));
            w.write(" " + level + " " + message + "\n");
        } catch (IOException ignored) { }
        if (fresh) purgeOld(now);
    }

    private static void purgeOld(long now) {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) if (LogRotation.isExpired(f.getName(), now, ZoneId.systemDefault(), KEEP_WEEKS)) f.delete();
    }

    /** Records a finished run; lines older than 6 months are dropped. */
    public static synchronized void runSummary(String jobName, boolean restore, RunSummary s) {
        if (dir == null) return;
        File f = new File(dir, "runs.log");
        long now = System.currentTimeMillis();
        List<String> keep = new ArrayList<>();
        if (f.exists()) {
            try (BufferedReader r = new BufferedReader(new FileReader(f, StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    int bar = line.indexOf('|');
                    if (bar < 0) continue;
                    try { if (now - Long.parseLong(line.substring(0, bar)) <= SUMMARY_KEEP_MS) keep.add(line); }
                    catch (NumberFormatException ignored) { }
                }
            } catch (IOException ignored) { }
        }
        String when = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(new Date(s.startMs()));
        keep.add(now + "|" + when + " " + (restore ? "RESTORE " : "BACKUP ") + jobName + " " + s.toLine());
        try (Writer w = new OutputStreamWriter(new FileOutputStream(f, false), StandardCharsets.UTF_8)) {
            for (String l : keep) w.write(l + "\n");
        } catch (IOException ignored) { }
    }

    /** Run summaries, newest first, without the timestamp prefix. */
    public static synchronized List<String> readSummaries() {
        List<String> out = new ArrayList<>();
        if (dir == null) return out;
        File f = new File(dir, "runs.log");
        if (!f.exists()) return out;
        try (BufferedReader r = new BufferedReader(new FileReader(f, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                int bar = line.indexOf('|');
                if (bar >= 0) out.add(0, line.substring(bar + 1));
            }
        } catch (IOException ignored) { }
        return out;
    }

    /** Last maxChars characters of the current week's log. */
    public static synchronized String readTail(int maxChars) {
        if (dir == null) return "";
        File f = new File(dir, LogRotation.fileName(System.currentTimeMillis(), ZoneId.systemDefault()));
        if (!f.exists()) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new FileReader(f, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                sb.append(line).append('\n');
                if (sb.length() > maxChars * 2) sb.delete(0, sb.length() - maxChars);
            }
        } catch (IOException ignored) { }
        return sb.length() > maxChars ? sb.substring(sb.length() - maxChars) : sb.toString();
    }
}
