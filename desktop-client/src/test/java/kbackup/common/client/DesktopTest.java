package kbackup.common.client;

import kbackup.common.model.BackupType;
import kbackup.common.model.Outcome;
import kbackup.desktop.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.time.ZoneId;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class DesktopTest {
    @TempDir Path tmp;
    FakeServer server;
    AppConfig config;
    LocalLog log;
    Trash trash;
    RunManager runs;
    long t0 = 1_700_000_000_000L;

    @BeforeEach void up() throws IOException {
        server = new FakeServer();
        config = new AppConfig(tmp.resolve("data/config.json"));
        config.serverHost = "127.0.0.1";
        config.serverPort = server.port();
        config.user = "u";
        config.password = "pw";
        config.deviceId = "dev1";
        log = new LocalLog(tmp.resolve("data/logs"));
        log.setMinLevel(LogLevel.DEBUG);
        trash = new Trash(tmp.resolve("data/trash"));
        runs = new RunManager(config, log, trash);
    }

    @AfterEach void down() throws IOException { server.close(); }

    JobConfig job(Path src, BackupType type) {
        JobConfig j = new JobConfig();
        j.name = "j"; j.sourcePath = src.toString(); j.target = "t1"; j.type = type;
        config.jobs.add(j);
        return j;
    }

    RunManager.Run finish(RunManager.Run r) throws Exception {
        assertNotNull(r);
        runs.await(r, 30_000);
        return r;
    }

    void write(Path p, String content, long mtime) throws IOException {
        Files.createDirectories(p.getParent());
        Files.writeString(p, content);
        Files.setLastModifiedTime(p, FileTime.fromMillis(mtime));
    }

    @Test void backupUploadsFilesAndSkipsSymlinksAndExcludes() throws Exception {
        Path src = Files.createDirectories(tmp.resolve("src"));
        write(src.resolve("a.txt"), "hello", t0);
        write(src.resolve("sub/b.txt"), "world", t0);
        write(src.resolve("skip.tmp"), "x", t0);
        boolean linked = true; // creating symlinks needs a privilege on Windows; without it only the symlink check is skipped
        try { Files.createSymbolicLink(src.resolve("link.txt"), src.resolve("a.txt")); } catch (IOException | UnsupportedOperationException e) { linked = false; }
        JobConfig j = job(src, BackupType.STANDARD);
        RunManager.Run r = finish(runs.startBackup(j, false));
        assertEquals("SUCCESS", r.outcome, r.message);
        assertEquals(Set.of("a.txt", "sub/b.txt"), server.files.keySet());
        assertEquals("hello", new String(server.files.get("a.txt").data()));
        assertEquals(t0, server.files.get("a.txt").modified());
        if (linked) assertTrue(log.recent(100, j.id, null).stream().anyMatch(e -> e.get("message").toString().contains("Skipping symlink")));
        assertEquals("SUCCESS", j.lastOutcome);
        assertTrue(Files.exists(tmp.resolve("data/config.json")));
        assertEquals(1, server.summaries.size());
    }

    @Test void restoreWritesFilesWithDatesAndMirrorMovesExtrasToTrash() throws Exception {
        server.put("a.txt", null, "AAA".getBytes(), t0);
        server.put("d/b.txt", null, "BBB".getBytes(), t0 + 5000);
        Path dst = Files.createDirectories(tmp.resolve("dst"));
        write(dst.resolve("extra.txt"), "old", t0);
        write(dst.resolve("a.txt"), "overwritten", t0);
        JobConfig j = job(dst, BackupType.MIRROR);
        RunManager.Run r = finish(runs.startRestore(j, false));
        assertEquals("SUCCESS", r.outcome, r.message);
        assertEquals("AAA", Files.readString(dst.resolve("a.txt")));
        assertEquals("BBB", Files.readString(dst.resolve("d/b.txt")));
        assertEquals(t0 + 5000, Files.getLastModifiedTime(dst.resolve("d/b.txt")).toMillis());
        assertFalse(Files.exists(dst.resolve("extra.txt")));
        try (var s = Files.walk(tmp.resolve("data/trash"))) {
            assertTrue(s.anyMatch(p -> p.getFileName().toString().equals("extra.txt")));
        }
        try (var s = Files.walk(dst)) { assertTrue(s.noneMatch(p -> p.toString().endsWith(".kbtmp"))); }
    }

    @Test void missingDriveSkipsRunAndReportsToServer() throws Exception {
        JobConfig j = job(tmp.resolve("not-there"), BackupType.STANDARD);
        RunManager.Run r = finish(runs.startBackup(j, false));
        assertEquals("SKIPPED", r.outcome);
        assertTrue(log.recent(10, j.id, LogLevel.ERROR).stream().anyMatch(e -> e.get("message").toString().contains("skipped")));
        assertEquals(1, server.summaries.size());
        assertNotEquals(Outcome.SUCCESS, server.summaries.get(0).outcome());
        assertTrue(server.summaries.get(0).message().contains("skipped"));
        assertEquals(0, j.lastStartMs); // retried later, not counted as done
    }

    @Test void mirrorRestoreGuardAsksForConfirmationAndCancelAnswers() throws Exception {
        for (int i = 0; i < 60; i++) server.put("f" + i, null, new byte[]{1}, t0); // server inventory small
        Path dst = Files.createDirectories(tmp.resolve("dst"));
        for (int i = 0; i < 100; i++) write(dst.resolve("local" + i), "x", t0);
        JobConfig j = job(dst, BackupType.MIRROR);
        RunManager.Run r = runs.startRestore(j, false);
        long end = System.currentTimeMillis() + 20_000;
        while (r.toMap().get("question") == null && System.currentTimeMillis() < end) Thread.sleep(20);
        assertNotNull(r.toMap().get("question"));
        assertTrue(runs.answer(r.id, false));
        finish(r);
        assertTrue(Files.exists(dst.resolve("local0")));
    }

    @Test void cancelStopsRun() throws Exception {
        server.slowMillis = 300;
        Path src = Files.createDirectories(tmp.resolve("src"));
        for (int i = 0; i < 40; i++) write(src.resolve("f" + i), "data" + i, t0);
        JobConfig j = job(src, BackupType.STANDARD);
        RunManager.Run r = runs.startBackup(j, false);
        assertNull(runs.startBackup(j, false)); // already running
        Thread.sleep(600);
        assertTrue(runs.cancel(r.id));
        finish(r);
        assertEquals("CANCELLED", r.outcome);
    }

    @Test void schedulerStartsDueJob() throws Exception {
        Path src = Files.createDirectories(tmp.resolve("src"));
        write(src.resolve("a"), "1", t0);
        JobConfig j = job(src, BackupType.STANDARD);
        j.schedule.mode = "interval";
        j.schedule.intervalMinutes = 10;
        j.createdMs = System.currentTimeMillis() - 11 * 60_000;
        Scheduler s = new Scheduler(config, runs, log, trash);
        s.tick(System.currentTimeMillis());
        long end = System.currentTimeMillis() + 20_000;
        while (server.files.isEmpty() && System.currentTimeMillis() < end) Thread.sleep(20);
        assertTrue(server.files.containsKey("a"));
        Thread.sleep(300);
        s.tick(System.currentTimeMillis()); // not due again
        Thread.sleep(300);
        assertEquals(1, server.summaries.size());
    }

    @Test void webApiEndToEnd() throws Exception {
        WebServer web = new WebServer(config, runs, log);
        int port = web.start(0);
        try {
            HttpClient c = HttpClient.newHttpClient();
            String base = "http://127.0.0.1:" + port;
            assertEquals(200, c.send(HttpRequest.newBuilder(URI.create(base + "/")).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(200, c.send(HttpRequest.newBuilder(URI.create(base + "/vue.global.prod.js")).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
            // POST without custom header is refused
            assertEquals(403, c.send(HttpRequest.newBuilder(URI.create(base + "/api/config")).PUT(HttpRequest.BodyPublishers.ofString("{}")).build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode());
            Path src = Files.createDirectories(tmp.resolve("src"));
            write(src.resolve("w.txt"), "web", t0);
            String body = "{\"name\":\"web\",\"sourcePath\":" + kbackup.desktop.Json.write(src.toString()) + ",\"target\":\"t1\",\"type\":\"STANDARD\"}";
            HttpResponse<String> cr = send(c, "POST", base + "/api/jobs", body);
            assertEquals(200, cr.statusCode(), cr.body());
            String id = (String) Json.parseObject(cr.body()).get("id");
            assertEquals(200, send(c, "GET", base + "/api/targets", null).statusCode());
            // restore needs confirmation
            assertEquals(409, send(c, "POST", base + "/api/jobs/" + id + "/restore", "{}").statusCode());
            assertEquals(200, send(c, "POST", base + "/api/jobs/" + id + "/run", "{}").statusCode());
            long end = System.currentTimeMillis() + 20_000;
            while (!server.files.containsKey("w.txt") && System.currentTimeMillis() < end) Thread.sleep(20);
            assertTrue(server.files.containsKey("w.txt"));
            String st = send(c, "GET", base + "/api/state", null).body();
            assertFalse(st.contains("\"pw\""), "password must not be exposed");
            assertEquals(200, send(c, "GET", base + "/api/logs", null).statusCode());
            assertEquals(200, send(c, "GET", base + "/api/fs?path=" + java.net.URLEncoder.encode(tmp.toString(), StandardCharsets.UTF_8), null).statusCode());
            assertEquals(400, send(c, "POST", base + "/api/jobs", "{\"name\":\"x\"}").statusCode());
        } finally { web.stop(); }
    }

    static HttpResponse<String> send(HttpClient c, String method, String url, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).header("X-KBackup", "1").header("Content-Type", "application/json");
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return c.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    // ---- unit tests ----

    @Test void scheduleDailyAndWeekly() {
        ZoneId z = ZoneId.of("UTC");
        Schedule s = new Schedule();
        s.mode = "daily"; s.time = "02:00";
        long last = java.time.ZonedDateTime.of(2026, 11, 30, 3, 0, 0, 0, z).toInstant().toEpochMilli();
        assertEquals(java.time.ZonedDateTime.of(2026, 12, 1, 2, 0, 0, 0, z).toInstant().toEpochMilli(), s.nextDue(last, z));
        s.mode = "weekly"; s.days = new ArrayList<>(List.of(5)); // Friday; 2026-11-30 is Monday
        assertEquals(java.time.ZonedDateTime.of(2026, 12, 4, 2, 0, 0, 0, z).toInstant().toEpochMilli(), s.nextDue(last, z));
        s.mode = "manual";
        assertEquals(Long.MAX_VALUE, s.nextDue(last, z));
    }

    @Test void jsonTruncatedInputIsAnIllegalArgument() {
        for (String bad : new String[]{"{", "{\"a\"", "{\"a\":", "[1,", "{\"a\":\"x"})
            assertThrows(IllegalArgumentException.class, () -> Json.parseObject(bad), bad);
    }

    @Test void jsonRoundTrip() {
        Map<String, Object> m = Json.parseObject("{\"a\":[1,2.5,\"x\\n\\u00e9\"],\"b\":null,\"c\":true,\"d\":{\"e\":\"\\\"q\\\"\"}}");
        assertEquals(m, Json.parseObject(Json.write(m)));
    }

    @Test void trashPurgesOldRuns() throws Exception {
        Path old = Files.createDirectories(tmp.resolve("data/trash/old"));
        Files.writeString(old.resolve("f"), "x");
        Files.setLastModifiedTime(old, FileTime.fromMillis(System.currentTimeMillis() - 31L * 86_400_000));
        Path fresh = Files.createDirectories(tmp.resolve("data/trash/fresh"));
        assertEquals(1, trash.purge(30, System.currentTimeMillis()));
        assertFalse(Files.exists(old));
        assertTrue(Files.exists(fresh));
    }

    @Test void restoreTargetBlocksEscapeAndSetsTimes() throws Exception {
        LocalRestoreTarget t = new LocalRestoreTarget(tmp.resolve("r"), tmp.resolve("tr"), true, false);
        try (var o = t.openTemp("x/y.txt")) { o.write(1); }
        assertTrue(t.listExisting().isEmpty()); // temp files are not listed
        t.commit("x/y.txt", t0, t0);
        assertEquals(t0, Files.getLastModifiedTime(tmp.resolve("r/x/y.txt")).toMillis());
        assertEquals(1, t.listExisting().size());
        assertThrows(RuntimeException.class, () -> t.openTemp("../evil"));
        t.discardTemp("nothing/here");
    }

    @Test void driveCheck() {
        assertNotNull(DriveCheck.check(tmp.resolve("nope"), true));
        assertNull(DriveCheck.check(tmp.resolve("nope"), false));
        assertNull(DriveCheck.check(tmp, true));
    }
}
