package kbackup.desktop;

import kbackup.common.client.LogLevel;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.time.temporal.IsoFields;
import java.util.*;
import java.util.stream.Stream;

/** Local log: weekly rotated files (kbackup-YYYY-Www.log, 26 weeks kept) plus an in-memory tail for the web UI. */
public final class LocalLog {
    private static final int MEM = 1000;
    private final Path dir;
    private final Deque<Map<String, Object>> tail = new ArrayDeque<>();
    private volatile LogLevel min = LogLevel.INFO;

    public LocalLog(Path dir) {
        this.dir = dir;
        try { Files.createDirectories(dir); } catch (IOException ignored) { }
        loadTail();
        prune();
    }

    public void setMinLevel(LogLevel l) { min = l; }

    public void log(LogLevel level, String job, String msg) {
        if (level.ordinal() < min.ordinal()) return;
        long now = System.currentTimeMillis();
        String m = msg == null ? "" : msg.replace('\r', ' ').replace('\n', ' ');
        synchronized (this) {
            add(now, level.name(), job == null ? "" : job, m);
            LocalDate d = LocalDate.now();
            Path f = dir.resolve(String.format("kbackup-%d-W%02d.log", d.get(IsoFields.WEEK_BASED_YEAR), d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)));
            String line = now + "\t" + level + "\t" + (job == null ? "" : job.replace('\t', ' ')) + "\t" + m + "\n";
            try { Files.writeString(f, line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND); }
            catch (IOException e) { System.err.println("log write failed: " + e); }
        }
    }

    private void add(long ts, String level, String job, String msg) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("ts", ts);
        e.put("level", level);
        e.put("job", job);
        e.put("message", msg);
        tail.addLast(e);
        while (tail.size() > MEM) tail.removeFirst();
    }

    /** Newest first, optionally filtered by job id and minimum level. */
    public synchronized List<Map<String, Object>> recent(int limit, String job, LogLevel minLevel) {
        List<Map<String, Object>> out = new ArrayList<>();
        Iterator<Map<String, Object>> it = tail.descendingIterator();
        while (it.hasNext() && out.size() < limit) {
            Map<String, Object> e = it.next();
            if (job != null && !job.isEmpty() && !job.equals(e.get("job"))) continue;
            if (minLevel != null && LogLevel.valueOf((String) e.get("level")).ordinal() < minLevel.ordinal()) continue;
            out.add(e);
        }
        return out;
    }

    private void loadTail() {
        try (Stream<Path> s = Files.list(dir)) {
            List<Path> files = new ArrayList<>(s.filter(p -> p.getFileName().toString().startsWith("kbackup-")).sorted().toList());
            for (int i = Math.max(0, files.size() - 2); i < files.size(); i++)
                for (String line : Files.readAllLines(files.get(i), StandardCharsets.UTF_8)) {
                    String[] p = line.split("\t", 4);
                    if (p.length == 4) try { add(Long.parseLong(p[0]), p[1], p[2], p[3]); } catch (NumberFormatException ignored) { }
                }
        } catch (IOException | RuntimeException ignored) { }
    }

    private void prune() {
        long limit = System.currentTimeMillis() - 26L * 7 * 86_400_000;
        try (Stream<Path> s = Files.list(dir)) {
            for (Path p : (Iterable<Path>) s::iterator)
                if (p.getFileName().toString().startsWith("kbackup-") && Files.getLastModifiedTime(p).toMillis() < limit) Files.delete(p);
        } catch (IOException ignored) { }
    }
}
