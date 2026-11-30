package kbackup.server.service;

import kbackup.server.KBackupProperties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/** Self-backup (plan 11.4): settings + mysqldump into backup-self/, last 7 kept. */
@Service
public class SelfBackupService {
    public static final int KEEP = 7;

    private final KBackupProperties props;
    private final SettingsService settings;
    private final JdbcTemplate jdbc;
    private final LogService log;
    private final String dbUrl, dbUser, dbPassword;

    public SelfBackupService(KBackupProperties props, SettingsService settings, JdbcTemplate jdbc, LogService log,
                             @Value("${spring.datasource.url}") String dbUrl, @Value("${spring.datasource.username:}") String dbUser,
                             @Value("${spring.datasource.password:}") String dbPassword) {
        this.props = props;
        this.settings = settings;
        this.jdbc = jdbc;
        this.log = log;
        this.dbUrl = dbUrl;
        this.dbUser = dbUser;
        this.dbPassword = dbPassword;
    }

    public synchronized Map<String, Object> run() {
        long start = System.currentTimeMillis();
        String name = "backup-" + DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(LocalDateTime.now(settings.zone()));
        Path dir = Paths.get(props.getBackupSelfDir()).resolve(name);
        String result;
        boolean ok;
        try {
            Files.createDirectories(dir);
            StringBuilder sb = new StringBuilder();
            jdbc.query("SELECT k, v FROM settings ORDER BY k", rs -> {
                sb.append(rs.getString(1)).append('=').append(rs.getString(2).replace("\\", "\\\\").replace("\n", "\\n")).append('\n');
            });
            Files.writeString(dir.resolve("settings.properties"), sb.toString(), StandardCharsets.UTF_8);
            copySettingsDir(dir.resolve("config"));
            dump(dir.resolve("dump.sql"));
            prune();
            ok = true;
            result = "OK: " + name;
        } catch (Exception e) {
            ok = false;
            try { deleteTree(dir); } catch (IOException | RuntimeException ignored) { } // never keep a partial backup
            result = "FAILED: " + e.getMessage();
            log.error(null, null, null, "self-backup failed: " + e);
        }
        settings.putRaw("selfBackup.lastMs", Long.toString(start));
        settings.putRaw("selfBackup.lastResult", result);
        if (ok) log.info(null, null, null, "self-backup " + result);
        return status();
    }

    private void copySettingsDir(Path to) throws IOException {
        Path from = Paths.get(props.getSettingsDir());
        if (!Files.isDirectory(from)) return;
        try (Stream<Path> s = Files.walk(from)) {
            for (Path p : (Iterable<Path>) s::iterator) {
                Path d = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) Files.createDirectories(d);
                else if (Files.isRegularFile(p)) { Files.createDirectories(d.getParent()); Files.copy(p, d, StandardCopyOption.REPLACE_EXISTING); }
            }
        }
    }

    private void dump(Path out) throws IOException, InterruptedException {
        if (!dbUrl.startsWith("jdbc:mysql:")) throw new IOException("database is not MySQL, no dump possible");
        URI u = URI.create(dbUrl.substring(5));
        String db = u.getPath() == null ? "" : u.getPath().replaceFirst("^/", "");
        List<String> cmd = new ArrayList<>(List.of(props.getMysqldumpCommand(), "--host=" + u.getHost(), "--port=" + (u.getPort() > 0 ? u.getPort() : 3306),
                "--user=" + dbUser, "--single-transaction", "--routines", db));
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.environment().put("MYSQL_PWD", dbPassword);
        pb.redirectOutput(out.toFile());
        Path err = out.resolveSibling("dump.err");
        pb.redirectError(err.toFile());
        Process p = pb.start();
        if (!p.waitFor(15, TimeUnit.MINUTES)) { p.destroyForcibly(); throw new IOException("mysqldump timed out"); }
        if (p.exitValue() != 0) {
            String msg = Files.exists(err) ? Files.readString(err).trim() : "";
            throw new IOException("mysqldump exit code " + p.exitValue() + (msg.isEmpty() ? "" : ": " + msg));
        }
        Files.deleteIfExists(err);
    }

    private void prune() throws IOException {
        List<Path> dirs = listBackups();
        for (int i = KEEP; i < dirs.size(); i++) deleteTree(dirs.get(i));
    }

    /** Newest first. */
    public List<Path> listBackups() throws IOException {
        Path root = Paths.get(props.getBackupSelfDir());
        if (!Files.isDirectory(root)) return List.of();
        try (Stream<Path> s = Files.list(root)) {
            return s.filter(p -> Files.isDirectory(p) && p.getFileName().toString().startsWith("backup-"))
                    .sorted(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed()).toList();
        }
    }

    static void deleteTree(Path p) throws IOException {
        try (Stream<Path> s = Files.walk(p)) {
            for (Path x : (Iterable<Path>) s.sorted(Comparator.reverseOrder())::iterator) Files.deleteIfExists(x);
        }
    }

    public Map<String, Object> status() {
        Map<String, Object> m = new LinkedHashMap<>();
        String last = settings.getRaw("selfBackup.lastMs");
        m.put("lastRunMs", last == null ? null : Long.parseLong(last));
        m.put("lastResult", settings.getRaw("selfBackup.lastResult"));
        try { m.put("backups", listBackups().stream().map(p -> p.getFileName().toString()).toList()); }
        catch (IOException e) { m.put("backups", List.of()); }
        return m;
    }

    @Scheduled(fixedDelay = 30_000, initialDelay = 30_000)
    public void tick() {
        SettingsService.AppSettings s = settings.get();
        if ("NONE".equals(s.selfBackupSchedule())) return;
        ZoneId zone = settings.zone();
        ZonedDateTime now = ZonedDateTime.now(zone);
        LocalTime time = LocalTime.parse(s.selfBackupTime());
        ZonedDateTime due = now.with(time);
        if ("WEEKLY".equals(s.selfBackupSchedule())) {
            due = due.with(java.time.temporal.TemporalAdjusters.previousOrSame(DayOfWeek.of(s.selfBackupDay())));
            if (due.isAfter(now)) due = due.minusWeeks(1);
        } else if (due.isAfter(now)) due = due.minusDays(1);
        String last = settings.getRaw("selfBackup.lastMs");
        long lastMs = last == null ? 0 : Long.parseLong(last);
        if (lastMs < due.toInstant().toEpochMilli()) run();
    }
}
