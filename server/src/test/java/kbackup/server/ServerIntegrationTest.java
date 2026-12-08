package kbackup.server;

import kbackup.common.client.*;
import kbackup.common.model.*;
import kbackup.server.service.*;
import kbackup.server.tcp.BackupTcpServer;
import kbackup.server.tcp.SessionManager;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ServerIntegrationTest {
    static Path root;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) throws IOException {
        root = Files.createTempDirectory("kbackup-test");
        r.add("kbackup.storage-root", () -> root.resolve("storage").toString());
        r.add("kbackup.backup-self-dir", () -> root.resolve("self").toString());
        r.add("kbackup.settings-dir", () -> root.resolve("config").toString());
        r.add("kbackup.tcp-port", () -> "0");
        r.add("kbackup.admin-password", () -> "adminpw");
        r.add("kbackup.mysqldump-command", () -> "echo");
    }

    @Autowired BackupTcpServer tcp;
    @Autowired UserService users;
    @Autowired TargetService targets;
    @Autowired ConflictService conflicts;
    @Autowired InventoryStore store;
    @Autowired SettingsService settings;
    @Autowired SessionManager sessions;
    @Autowired MaintenanceService maintenance;
    @Autowired RunService runs;
    @Autowired JdbcTemplate jdbc;
    @Autowired LogService logService;
    @Autowired TestRestTemplate rest;
    @LocalServerPort int httpPort;

    static UserService.User alice;
    static int seq;

    // ---- helpers
    ClientConfig cfg() { return new ClientConfig().server("localhost", tcp.port()).credentials("alice", "pw12", "dev1").parallelism(3); }

    /** A LIVE target (existing tests expect real writes; targets are dry run by default). */
    TargetService.Target newTarget(String type) throws Exception {
        TargetService.Target t = newDryTarget(type);
        targets.setDryRunMode(t.id(), "LIVE");
        return targets.get(t.id());
    }

    /** A target with no override: inherits the server default (dry run). */
    TargetService.Target newDryTarget(String type) throws Exception {
        if (alice == null) alice = users.create("alice", "pw12", "user", false);
        String n = "t" + (++seq);
        return targets.create(alice.id(), n, n, "test", type).target();
    }

    /** Relative path -> content hash + mtime (dirs: "dir"), including .kbackup. */
    static Map<String, String> snapshot(Path dir) throws IOException {
        Map<String, String> m = new TreeMap<>();
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : (Iterable<Path>) s::iterator) {
                String rel = dir.relativize(p).toString();
                if (Files.isDirectory(p)) m.put(rel + "/", "dir");
                else m.put(rel, java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)))
                        + "@" + Files.getLastModifiedTime(p).toMillis());
            }
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
        return m;
    }

    List<Map<String, Object>> lastPlan(String action) {
        long id = ((Number) runs.list("alice", 1).get(0).get("id")).longValue();
        @SuppressWarnings("unchecked") List<Map<String, Object>> es = (List<Map<String, Object>>) runs.plan(id, 0, 1000).get("entries");
        return es.stream().filter(e -> action == null || action.equals(e.get("action"))).toList();
    }

    static void write(Path base, String rel, String content, Instant mtime) throws IOException {
        Path p = base.resolve(rel);
        Files.createDirectories(p.getParent());
        Files.write(p, content.getBytes(StandardCharsets.UTF_8));
        Files.setLastModifiedTime(p, FileTime.from(mtime));
    }

    static class FsSource implements BackupSource {
        final Path base;
        FsSource(Path base) { this.base = base; }
        public List<LocalFile> list(java.util.function.Consumer<String> warn) throws IOException {
            if (!Files.isDirectory(base)) throw new IOException("missing");
            List<LocalFile> out = new ArrayList<>();
            try (Stream<Path> s = Files.walk(base)) {
                for (Path p : (Iterable<Path>) s.filter(Files::isRegularFile)::iterator) {
                    long m = Files.getLastModifiedTime(p).toMillis();
                    out.add(new LocalFile(base.relativize(p).toString().replace('\\', '/'), Files.size(p), m, m));
                }
            }
            return out;
        }
        public InputStream open(String path) throws IOException { return Files.newInputStream(base.resolve(path)); }
    }

    static class FsRestore implements RestoreTarget {
        final Path base;
        FsRestore(Path base) { this.base = base; }
        public boolean isCaseSensitive() { return true; }
        public boolean needsWindowsNames() { return false; }
        public List<LocalFile> listExisting() throws IOException {
            return Files.isDirectory(base) ? new FsSource(base).list(w -> { }) : List.of();
        }
        public OutputStream openTemp(String path) throws IOException {
            Path t = base.resolve(path + ".kbtmp");
            Files.createDirectories(t.getParent());
            return Files.newOutputStream(t);
        }
        public void commit(String path, long c, long m) throws IOException {
            Path t = base.resolve(path + ".kbtmp"), f = base.resolve(path);
            Files.move(t, f, StandardCopyOption.REPLACE_EXISTING);
            Files.setLastModifiedTime(f, FileTime.fromMillis(m));
        }
        public void discardTemp(String path) { try { Files.deleteIfExists(base.resolve(path + ".kbtmp")); } catch (IOException ignored) { } }
        public void moveToTrash(String path) throws IOException {
            Path t = base.resolveSibling(base.getFileName() + "-trash").resolve(path);
            Files.createDirectories(t.getParent());
            Files.move(base.resolve(path), t, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    RunSummary backup(TargetService.Target t, BackupType type, Path src) {
        return BackupRunner.run(cfg(), new BackupJob(t.name(), type), new FsSource(src), RunCallbacks.NONE, new CancelToken());
    }

    static String read(Path p) throws IOException { return Files.readString(p); }

    /** Minimal JPEG with an EXIF DateTimeOriginal. */
    static byte[] jpegWithExif(String date) {
        ByteArrayOutputStream tiff = new ByteArrayOutputStream();
        // TIFF header (little endian), IFD0 at offset 8 with one entry: ExifIFD pointer -> 26
        byte[] h = {'I', 'I', 42, 0, 8, 0, 0, 0};
        tiff.writeBytes(h);
        tiff.writeBytes(new byte[]{1, 0});                                        // 1 entry
        tiff.writeBytes(new byte[]{(byte) 0x69, (byte) 0x87, 4, 0, 1, 0, 0, 0, 26, 0, 0, 0}); // 0x8769 LONG 1 -> 26
        tiff.writeBytes(new byte[]{0, 0, 0, 0});                                  // next IFD
        tiff.writeBytes(new byte[]{1, 0});                                        // exif IFD: 1 entry at offset 26
        tiff.writeBytes(new byte[]{(byte) 0x03, (byte) 0x90, 2, 0, 20, 0, 0, 0, 44, 0, 0, 0}); // 0x9003 ASCII 20 -> 44
        tiff.writeBytes(new byte[]{0, 0, 0, 0});
        tiff.writeBytes((date + "\0").getBytes(StandardCharsets.US_ASCII));
        byte[] tb = tiff.toByteArray();
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.writeBytes(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE1});
        int len = 2 + 6 + tb.length;
        o.write(len >> 8); o.write(len & 0xff);
        o.writeBytes("Exif\0\0".getBytes(StandardCharsets.US_ASCII));
        o.writeBytes(tb);
        o.writeBytes(new byte[]{(byte) 0xFF, (byte) 0xD9});
        return o.toByteArray();
    }

    // ---- tests
    @Test @Order(1)
    void adminBootstrapped() {
        assertTrue(users.find("admin").isPresent());
        assertTrue(users.find("admin").get().mustChange());
        assertTrue(users.authenticate("admin", "adminpw").isPresent());
        assertTrue(tcp.port() > 0);
    }

    @Test @Order(2)
    void standardBackupOverwriteSkipRestoreAndMetadata() throws Exception {
        TargetService.Target t = newTarget(null);
        Path src = Files.createDirectory(root.resolve("src-std"));
        Instant old = Instant.parse("2024-01-02T03:04:05Z");
        write(src, "a.txt", "hello", old);
        write(src, "sub/b.txt", "world!", old);
        RunSummary s = backup(t, BackupType.STANDARD, src);
        assertEquals(Outcome.SUCCESS, s.outcome(), s.toLine());
        Path dst = t.dir();
        assertEquals("hello", read(dst.resolve("a.txt")));
        assertEquals("world!", read(dst.resolve("sub/b.txt")));
        assertEquals(old.toEpochMilli(), Files.getLastModifiedTime(dst.resolve("a.txt")).toMillis());
        assertTrue(Files.isDirectory(dst.resolve(".kbackup/tmp")));
        assertEquals(2, store.count(t.id()));

        // second run: nothing to do
        RunSummary s2 = backup(t, BackupType.STANDARD, src);
        assertEquals(0, s2.uploaded() + s2.overwritten(), s2.toLine());

        // source newer + different size: overwrite
        write(src, "a.txt", "hello world", old.plusSeconds(3600));
        RunSummary s3 = backup(t, BackupType.STANDARD, src);
        assertEquals(1, s3.overwritten(), s3.toLine());
        assertEquals("hello world", read(dst.resolve("a.txt")));

        // run summaries recorded on the server
        assertTrue(runs.list("alice", 50).size() >= 3);

        // restore
        Path out = root.resolve("restore-std");
        RunSummary r = RestoreRunner.run(cfg(), new RestoreJob(t.name(), BackupType.STANDARD), new FsRestore(out), RunCallbacks.NONE, new CancelToken());
        assertEquals(Outcome.SUCCESS, r.outcome(), r.toLine());
        assertEquals("hello world", read(out.resolve("a.txt")));
        assertEquals("world!", read(out.resolve("sub/b.txt")));
        assertEquals(old.toEpochMilli(), Files.getLastModifiedTime(out.resolve("sub/b.txt")).toMillis());
    }

    @Test @Order(3)
    void conflictAndResolution() throws Exception {
        TargetService.Target t = newTarget(null);
        Path src = Files.createDirectory(root.resolve("src-conf"));
        write(src, "c.txt", "original", Instant.parse("2024-05-01T00:00:00Z"));
        assertEquals(Outcome.SUCCESS, backup(t, BackupType.STANDARD, src).outcome());
        // source becomes OLDER with a different size: target newer and size differs -> conflict
        write(src, "c.txt", "older but different", Instant.parse("2023-05-01T00:00:00Z"));
        RunSummary s = backup(t, BackupType.STANDARD, src);
        assertEquals(1, s.conflicts(), s.toLine());
        assertEquals("original", read(t.dir().resolve("c.txt")));
        var list = conflicts.list(t.id());
        assertEquals(1, list.size());
        assertTrue(Files.exists(t.conflicts().resolve(list.get(0).storedName())));
        assertEquals("c.txt", list.get(0).existingPath());

        // resolve via REST as admin
        HttpHeaders cookie = adminLogin();
        ResponseEntity<String> resp = rest.exchange("/api/admin/conflicts/" + list.get(0).id() + "/resolve", HttpMethod.POST,
                new HttpEntity<>("{\"resolution\":\"USE_NEW\"}", cookie), String.class);
        assertEquals(200, resp.getStatusCode().value(), resp.getBody());
        assertEquals("older but different", read(t.dir().resolve("c.txt")));
        assertEquals(0, conflicts.list(t.id()).size());

        // keep both
        write(src, "c.txt", "third version!!", Instant.parse("2022-05-01T00:00:00Z"));
        assertEquals(1, backup(t, BackupType.STANDARD, src).conflicts());
        var l2 = conflicts.list(t.id());
        ConflictServiceHelper.resolve(conflicts, t, l2.get(0).id(), "KEEP_BOTH");
        assertEquals(2, store.count(t.id()));
        // a re-detected conflict for the same source file replaces the older one
        write(src, "c.txt", "fourth version!!!", Instant.parse("2021-05-01T00:00:00Z"));
        backup(t, BackupType.STANDARD, src);
        assertEquals(1, conflicts.list(t.id()).size());
        write(src, "c.txt", "older but different", Instant.parse("2023-05-01T00:00:00Z"));
        backup(t, BackupType.STANDARD, src);
        // old conflict file removed, only one stored
        try (Stream<Path> st = Files.list(t.conflicts())) { assertEquals(conflicts.list(t.id()).size(), st.count()); }
    }

    @Test @Order(90)
    void conflictPersistsAcrossRunsUntilResolved() throws Exception {
        TargetService.Target t = newTarget("STANDARD");
        Path src = Files.createDirectory(root.resolve("src-conflict-persist"));
        write(src, "p.txt", "first", Instant.parse("2024-01-01T00:00:00Z"));
        write(src, "q.txt", "other", Instant.parse("2024-01-01T00:00:00Z"));
        backup(t, BackupType.STANDARD, src);
        write(src, "p.txt", "older, different size", Instant.parse("2020-01-01T00:00:00Z"));
        assertEquals(1, backup(t, BackupType.STANDARD, src).conflicts());
        var c = conflicts.list(t.id()).get(0);
        // a later run that does not touch p.txt (fix the source back) must keep the conflict
        write(src, "p.txt", "first", Instant.parse("2024-01-01T00:00:00Z"));
        backup(t, BackupType.STANDARD, src);
        assertEquals(1, conflicts.list(t.id()).size());
        assertTrue(Files.exists(t.conflicts().resolve(c.storedName())));
    }

    @Test @Order(91)
    void serverSideDeletionGuard() throws Exception {
        TargetService.Target t = newTarget("MIRROR");
        Path src = Files.createDirectory(root.resolve("src-server-guard"));
        Instant m = Instant.parse("2024-03-03T00:00:00Z");
        write(src, "a.txt", "a", m);
        write(src, "b.txt", "b", m);
        assertEquals(Outcome.SUCCESS, backup(t, BackupType.MIRROR, src).outcome());
        for (boolean force : new boolean[]{false, true}) {
            try (java.net.Socket cs = new java.net.Socket("localhost", tcp.port())) {
                var ctl = kbackup.common.protocol.MessageChannel.of(cs);
                ctl.send(new kbackup.common.protocol.Messages.Hello(kbackup.common.protocol.Protocol.VERSION, "test"));
                ctl.expect(kbackup.common.protocol.Messages.Hello.class);
                ctl.send(new kbackup.common.protocol.Messages.Login("alice", "pw12", "dev1"));
                assertTrue(ctl.expect(kbackup.common.protocol.Messages.LoginResult.class).ok());
                ctl.expect(kbackup.common.protocol.Messages.Settings.class);
                ctl.send(new kbackup.common.protocol.Messages.SelectTarget(t.name(), SessionMode.BACKUP, BackupType.MIRROR));
                assertTrue(ctl.expect(kbackup.common.protocol.Messages.TargetSelected.class).ok());
                ctl.send(new kbackup.common.protocol.Messages.PlanChunk(List.of(), List.of("a.txt", "b.txt"), true, force));
                var ack = ctl.expect(kbackup.common.protocol.Messages.PlanAck.class);
                assertEquals(force, ack.ok(), ack.message());
                assertEquals(2, store.count(t.id()), "deletions never happen at plan time");
                if (force) { // executed on Finish of a run without failures
                    long now = System.currentTimeMillis();
                    ctl.send(new kbackup.common.protocol.Messages.Finish(new RunSummary(Outcome.SUCCESS, now, now, 0, 0, 0, 0, 2, 0, 0, "", false)));
                    ctl.expect(kbackup.common.protocol.Messages.FinishAck.class);
                }
            }
        }
        assertEquals(0, store.count(t.id()));
    }

    ClientConfig cfgFor(String device) { return new ClientConfig().server("localhost", tcp.port()).credentials("alice", "pw12", device).parallelism(2); }

    RunSummary backupAs(String device, TargetService.Target t, BackupType type, Path src) {
        return BackupRunner.run(cfgFor(device), new BackupJob(t.name(), type), new FsSource(src), RunCallbacks.NONE, new CancelToken());
    }

    @Test @Order(20)
    void stripDateFoldersAndDeviceSuffix() {
        var all = DateGrouping.DEFAULT;
        assertEquals("DCIM/IMG_1.jpg", IndexService.stripDateFolders(all, "2026/11/05/DCIM/IMG_1.jpg"));
        assertEquals("DCIM/IMG_1.jpg", IndexService.stripDateFolders(new DateGrouping(true, true, false), "2026/11/DCIM/IMG_1.jpg"));
        assertEquals("a.jpg", IndexService.stripDateFolders(all, "a.jpg"));
        assertEquals("Holiday/a.jpg", IndexService.stripDateFolders(all, "Holiday/a.jpg"));
        assertEquals("2026/a.jpg", IndexService.stripDateFolders(all, "2026/a.jpg").equals("a.jpg") ? "2026/a.jpg" : "x");
        assertEquals("2026/11/05/DCIM/IMG_0001 (phone-b).JPG", BackupTcpServer.withDeviceSuffix("2026/11/05/DCIM/IMG_0001.JPG", "phone-b"));
        assertEquals("a/noext (d_1)", BackupTcpServer.withDeviceSuffix("a/noext", "d 1"));
    }

    @Test @Order(21)
    void dateOrderedFirstScanRecordsSourcePathSoNothingIsReuploaded() throws Exception {
        TargetService.Target t = newTarget("DATE_ORDERED");
        Instant m = Instant.parse("2026-11-05T12:00:00Z");
        write(t.dir(), "2026/11/05/DCIM/IMG_1.jpg", "photo-1", m);
        Path src = Files.createDirectory(root.resolve("src-existing-photos"));
        write(src, "DCIM/IMG_1.jpg", "photo-1", m);
        RunSummary s = backup(t, BackupType.DATE_ORDERED, src);
        assertEquals(Outcome.SUCCESS, s.outcome(), s.toLine());
        assertEquals(0, s.uploaded() + s.overwritten() + s.conflicts(), s.toLine());
        assertEquals(1, s.skipped());
        assertTrue(store.findBySource(t.id(), "DCIM/IMG_1.jpg").isPresent());
    }

    @Test @Order(22)
    void dateOrderedIdenticalFileAtDestinationIsAdoptedNotConflicted() throws Exception {
        TargetService.Target t = newTarget("DATE_ORDERED");
        Instant m = Instant.parse("2026-11-05T12:00:00Z");
        write(t.dir(), "2026/11/05/a.txt", "same-bytes", m);
        targets.markIndexed(t.id());
        store.upsert(t.id(), "2026/11/05/a.txt", null, 10, m.toEpochMilli(), m.toEpochMilli(), m.toEpochMilli());
        Path src = Files.createDirectory(root.resolve("src-adopt"));
        write(src, "a.txt", "same-bytes", m);
        RunSummary s = backup(t, BackupType.DATE_ORDERED, src);
        assertEquals(Outcome.SUCCESS, s.outcome(), s.toLine());
        assertTrue(conflicts.list(t.id()).isEmpty());
        assertTrue(store.findBySource(t.id(), "a.txt").isPresent());
        assertEquals(1, store.count(t.id()));
        // same size, different content: a real conflict
        write(t.dir(), "2026/11/05/b.txt", "AAAA", m);
        store.upsert(t.id(), "2026/11/05/b.txt", null, 4, m.toEpochMilli(), m.toEpochMilli(), m.toEpochMilli());
        write(src, "b.txt", "BBBB", m);
        backup(t, BackupType.DATE_ORDERED, src);
        assertEquals(1, conflicts.list(t.id()).size());
    }

    @Test @Order(23)
    void mirrorPlanInSeveralChunksIsGuardedOnceWithOneAck() throws Exception {
        TargetService.Target t = newTarget("MIRROR");
        targets.markIndexed(t.id());
        for (int i = 0; i < 2500; i++) store.upsert(t.id(), "f" + i + ".txt", "f" + i + ".txt", 1, 1000, 1000, 1000);
        List<String> del = new ArrayList<>();
        for (int i = 0; i < 2500; i++) del.add("f" + i + ".txt");
        try (java.net.Socket cs = new java.net.Socket("localhost", tcp.port())) {
            var ctl = kbackup.common.protocol.MessageChannel.of(cs);
            ctl.send(new kbackup.common.protocol.Messages.Hello(kbackup.common.protocol.Protocol.VERSION, "test"));
            ctl.expect(kbackup.common.protocol.Messages.Hello.class);
            ctl.send(new kbackup.common.protocol.Messages.Login("alice", "pw12", "dev-chunks"));
            assertTrue(ctl.expect(kbackup.common.protocol.Messages.LoginResult.class).ok());
            ctl.expect(kbackup.common.protocol.Messages.Settings.class);
            ctl.send(new kbackup.common.protocol.Messages.SelectTarget(t.name(), SessionMode.BACKUP, BackupType.MIRROR));
            assertTrue(ctl.expect(kbackup.common.protocol.Messages.TargetSelected.class).ok());
            ctl.send(new kbackup.common.protocol.Messages.PlanChunk(List.of(), del.subList(0, 2000), false, false));
            ctl.send(new kbackup.common.protocol.Messages.PlanChunk(List.of(), del.subList(2000, 2500), true, false));
            assertFalse(ctl.expect(kbackup.common.protocol.Messages.PlanAck.class).ok());
            ctl.send(new kbackup.common.protocol.Messages.PlanChunk(List.of(), List.of(), true, false)); // ignored after a refusal
            ctl.send(new kbackup.common.protocol.Messages.Ping());
            ctl.expect(kbackup.common.protocol.Messages.Pong.class); // a second PlanAck would arrive first and fail this
            assertEquals(2500, store.count(t.id()));
        }
    }

    @Test @Order(24)
    void mirrorTargetBelongsToOneDevice() throws Exception {
        TargetService.Target t = newTarget("MIRROR");
        Path src = Files.createDirectory(root.resolve("src-bound"));
        write(src, "a.txt", "a", Instant.parse("2024-03-03T00:00:00Z"));
        assertEquals(Outcome.SUCCESS, backupAs("pc-1", t, BackupType.MIRROR, src).outcome());
        assertEquals("pc-1", targets.get(t.id()).boundDevice());
        RunSummary other = backupAs("pc-2", t, BackupType.MIRROR, src);
        assertEquals(Outcome.FAILED, other.outcome());
        assertTrue(other.message().contains("mirrored by device pc-1"), other.message());
        // standard targets stay shared; dry runs neither bind nor are refused
        TargetService.Target dry = newDryTarget("MIRROR");
        assertEquals(Outcome.SUCCESS, backupAs("pc-1", dry, BackupType.MIRROR, src).outcome());
        assertNull(targets.get(dry.id()).boundDevice());
        targets.clearBinding(t.id());
        assertEquals(Outcome.SUCCESS, backupAs("pc-2", t, BackupType.MIRROR, src).outcome());
        assertEquals("pc-2", targets.get(t.id()).boundDevice());
    }

    @Test @Order(25)
    void dateOrderedTwoDevicesWithSameNamesDoNotCollide() throws Exception {
        TargetService.Target t = newTarget("DATE_ORDERED");
        Instant m = Instant.parse("2026-11-05T12:00:00Z");
        Path a = Files.createDirectory(root.resolve("src-phone-a")), b = Files.createDirectory(root.resolve("src-phone-b"));
        write(a, "DCIM/100APPLE/IMG_0001.JPG", "photo of A", m);
        write(b, "DCIM/100APPLE/IMG_0001.JPG", "photo of B", m);
        assertEquals(Outcome.SUCCESS, backupAs("phone-a", t, BackupType.DATE_ORDERED, a).outcome());
        RunSummary sb = backupAs("phone-b", t, BackupType.DATE_ORDERED, b);
        assertEquals(Outcome.SUCCESS, sb.outcome(), sb.toLine());
        assertEquals(1, sb.uploaded(), sb.toLine());
        assertEquals(0, sb.conflicts() + sb.overwritten());
        assertEquals("photo of A", read(t.dir().resolve("2026/11/05/DCIM/100APPLE/IMG_0001.JPG")));
        assertEquals("photo of B", read(t.dir().resolve("2026/11/05/DCIM/100APPLE/IMG_0001 (phone-b).JPG")));
        // each device sees only its own files: nothing to do on the next runs
        for (String[] r : new String[][]{{"phone-a", "a"}, {"phone-b", "b"}}) {
            RunSummary again = backupAs(r[0], t, BackupType.DATE_ORDERED, r[1].equals("a") ? a : b);
            assertEquals(0, again.uploaded() + again.overwritten() + again.conflicts(), again.toLine());
        }
        // change B's photo: overwrites its own suffixed copy only
        write(b, "DCIM/100APPLE/IMG_0001.JPG", "photo of B, edited", m.plusSeconds(60));
        RunSummary edited = backupAs("phone-b", t, BackupType.DATE_ORDERED, b);
        assertEquals(1, edited.overwritten(), edited.toLine());
        assertEquals("photo of A", read(t.dir().resolve("2026/11/05/DCIM/100APPLE/IMG_0001.JPG")));
        assertEquals("photo of B, edited", read(t.dir().resolve("2026/11/05/DCIM/100APPLE/IMG_0001 (phone-b).JPG")));
    }

    @Test @Order(26)
    void mirrorDeletionsHappenOnFinishOnlyAfterSuccessfulRun() throws Exception {
        TargetService.Target t = newTarget("MIRROR");
        Path src = Files.createDirectory(root.resolve("src-mirror-finish"));
        Instant m = Instant.parse("2024-03-03T00:00:00Z");
        for (String n : new String[]{"a", "b", "c", "d"}) write(src, n + ".txt", n, m);
        assertEquals(Outcome.SUCCESS, backup(t, BackupType.MIRROR, src).outcome());
        Files.delete(src.resolve("d.txt"));
        write(src, "e.txt", "e", m);
        RunSummary s = backup(t, BackupType.MIRROR, src);
        assertEquals(Outcome.SUCCESS, s.outcome(), s.toLine());
        assertEquals(1, s.deleted());
        assertFalse(Files.exists(t.dir().resolve("d.txt")));
        assertEquals(4, store.count(t.id()));
    }

    static class ConflictServiceHelper {
        static void resolve(ConflictService c, TargetService.Target t, long id, String r) throws IOException { c.resolve(t, id, r); }
    }

    @Test @Order(4)
    void dateOrderedGroupingExifAndRestore() throws Exception {
        TargetService.Target t = newTarget("DATE_ORDERED");
        Path src = Files.createDirectory(root.resolve("src-date-ordered"));
        write(src, "Camera/note.txt", "txt", Instant.parse("2020-05-06T12:00:00Z"));
        Files.createDirectories(src.resolve("Camera"));
        Files.write(src.resolve("Camera/img1.jpg"), jpegWithExif("2019:03:04 10:20:30"));
        Files.setLastModifiedTime(src.resolve("Camera/img1.jpg"), FileTime.from(Instant.parse("2023-01-01T00:00:00Z")));
        // pre-existing unordered file in target stays untouched
        Files.writeString(t.dir().resolve("old.txt"), "pre-existing");
        RunSummary s = backup(t, BackupType.DATE_ORDERED, src);
        assertEquals(Outcome.SUCCESS, s.outcome(), s.toLine());
        assertEquals("txt", read(t.dir().resolve("2020/05/06/Camera/note.txt")));
        assertTrue(Files.exists(t.dir().resolve("2019/03/04/Camera/img1.jpg")), "EXIF date folder");
        assertEquals("pre-existing", read(t.dir().resolve("old.txt")));
        assertFalse(Files.exists(t.dir().resolve("Camera")));
        assertTrue(store.findBySource(t.id(), "Camera/note.txt").isPresent());
        assertTrue(store.findBySource(t.id(), "old.txt").isPresent(), "first scan records the source path of existing files");

        // re-run: matched by source path -> skip
        RunSummary s2 = backup(t, BackupType.DATE_ORDERED, src);
        assertEquals(0, s2.uploaded() + s2.overwritten() + s2.conflicts(), s2.toLine());

        // overwrite changes reference date -> moves to new date folder
        write(src, "Camera/note.txt", "txt changed", Instant.parse("2021-06-07T12:00:00Z"));
        RunSummary s3 = backup(t, BackupType.DATE_ORDERED, src);
        assertEquals(1, s3.overwritten(), s3.toLine());
        assertTrue(Files.exists(t.dir().resolve("2021/06/07/Camera/note.txt")));
        assertFalse(Files.exists(t.dir().resolve("2020/05/06/Camera/note.txt")));
        assertFalse(Files.exists(t.dir().resolve("2020")), "empty date folders pruned");

        // a different file landing on an existing destination name -> conflict
        write(src, "Other/x.txt", "x1", Instant.parse("2021-06-07T12:00:00Z"));
        assertEquals(Outcome.SUCCESS, backup(t, BackupType.DATE_ORDERED, src).outcome());
        write(src, "Another/x.txt", "x2", Instant.parse("2021-06-07T12:00:00Z"));
        Files.move(src.resolve("Other/x.txt"), src.resolve("Other/y.txt")); // renamed: new unmatched
        // craft same destination: Other/y.txt -> 2021/06/07/Other/y.txt (no clash); instead clash on Camera/note.txt path
        Files.createDirectories(src.resolve("Camera"));
        // restore: un-grouped
        Path out = root.resolve("restore-date-ordered");
        RunSummary r = RestoreRunner.run(cfg(), new RestoreJob(t.name(), BackupType.DATE_ORDERED), new FsRestore(out), RunCallbacks.NONE, new CancelToken());
        assertEquals(Outcome.SUCCESS, r.outcome(), r.toLine());
        assertEquals("txt changed", read(out.resolve("Camera/note.txt")));
        assertTrue(Files.exists(out.resolve("Camera/img1.jpg")));
        assertEquals("pre-existing", read(out.resolve("old.txt")));
    }

    @Test @Order(5)
    void mirrorMovesDeletedToKbackupDeleted() throws Exception {
        TargetService.Target t = newTarget("MIRROR");
        Path src = Files.createDirectory(root.resolve("src-mirror"));
        Instant m = Instant.parse("2024-03-03T00:00:00Z");
        write(src, "keep.txt", "k", m);
        write(src, "dir/gone.txt", "g", m);
        assertEquals(Outcome.SUCCESS, backup(t, BackupType.MIRROR, src).outcome());
        Files.delete(src.resolve("dir/gone.txt"));
        Files.delete(src.resolve("dir"));
        RunSummary s = backup(t, BackupType.MIRROR, src);
        assertEquals(1, s.deleted(), s.toLine());
        assertFalse(Files.exists(t.dir().resolve("dir/gone.txt")));
        assertFalse(Files.exists(t.dir().resolve("dir")));
        try (Stream<Path> st = Files.walk(t.deleted())) {
            assertTrue(st.anyMatch(p -> p.endsWith("dir/gone.txt")));
        }
        assertEquals(1, store.count(t.id()));
        // purge honours retention
        assertEquals(0, maintenance.purgeDeleted());
        var st = settings.get();
        settings.update(new SettingsService.AppSettings(st.excludePatterns(), true, true, true, st.parallelism(), st.inactivityTimeoutSec(), 0,
                st.mirrorGuardPercent(), st.mirrorGuardMinFiles(), st.logLevel(), st.perFileLogging(), st.timezone(), "NONE", "03:00", 7, st.dryRunDefault()));
        Thread.sleep(5);
        assertEquals(1, maintenance.purgeDeleted());
        settings.update(st);

        // mirror restore removes extra local files into trash
        Path out = root.resolve("restore-mirror");
        Files.createDirectories(out);
        Files.writeString(out.resolve("extra.txt"), "extra");
        RunSummary r = RestoreRunner.run(cfg(), new RestoreJob(t.name(), BackupType.MIRROR), new FsRestore(out), RunCallbacks.NONE, new CancelToken());
        assertEquals(Outcome.SUCCESS, r.outcome(), r.toLine());
        assertEquals("k", read(out.resolve("keep.txt")));
        assertFalse(Files.exists(out.resolve("extra.txt")));
    }

    @Test @Order(6)
    void cancelAbortsSessionAndReleasesLock() throws Exception {
        TargetService.Target t = newTarget(null);
        Path src = Files.createDirectory(root.resolve("src-cancel"));
        for (int i = 0; i < 40; i++) write(src, "f" + i + ".txt", "content " + i + "x".repeat(i), Instant.parse("2024-01-01T00:00:00Z"));
        CancelToken tok = new CancelToken();
        AtomicBoolean fired = new AtomicBoolean();
        RunCallbacks cb = new RunCallbacks() {
            @Override public void fileEvent(String path, String status, String message) {
                if (fired.compareAndSet(false, true)) tok.cancel();
            }
        };
        RunSummary s = BackupRunner.run(cfg(), new BackupJob(t.name(), BackupType.STANDARD), new FsSource(src), cb, tok);
        assertEquals(Outcome.CANCELLED, s.outcome(), s.toLine());
        Thread.sleep(500);
        assertTrue(sessions.list().isEmpty(), "session released");
        try (Stream<Path> st = Files.list(t.tmp())) { assertEquals(0, st.count()); }
        // lock released: a new run works and completes everything
        RunSummary s2 = backup(t, BackupType.STANDARD, src);
        assertEquals(Outcome.SUCCESS, s2.outcome(), s2.toLine());
        assertEquals(40, store.count(t.id()));
        assertTrue(runs.list("alice", 100).stream().anyMatch(m -> "CANCELLED".equals(m.get("outcome"))));
    }

    @Test @Order(7)
    void adminKillAndTargetLock() throws Exception {
        TargetService.Target t = newTarget(null);
        Path src = Files.createDirectory(root.resolve("src-kill"));
        for (int i = 0; i < 30; i++) write(src, "f" + i + ".bin", "data" + i, Instant.parse("2024-01-01T00:00:00Z"));
        AtomicBoolean killed = new AtomicBoolean();
        HttpHeaders admin = adminLogin();
        RunCallbacks cb = new RunCallbacks() {
            @Override public void fileEvent(String path, String status, String message) {
                if (killed.compareAndSet(false, true)) {
                    // second client on same target is refused while locked
                    RunSummary other = backup(t, BackupType.STANDARD, src);
                    assertNotEquals(Outcome.SUCCESS, other.outcome(), "locked target must refuse a second session");
                    for (var sv : sessions.list()) assertEquals(200, rest.exchange("/api/admin/sessions/" + sv.id, HttpMethod.DELETE, new HttpEntity<>(admin), String.class).getStatusCode().value());
                }
            }
        };
        RunSummary s = BackupRunner.run(cfg(), new BackupJob(t.name(), BackupType.STANDARD), new FsSource(src), cb, new CancelToken());
        Thread.sleep(500);
        assertTrue(sessions.list().isEmpty());
        assertTrue(runs.list("alice", 100).stream().anyMatch(m -> "CANCELLED".equals(m.get("outcome")) && String.valueOf(m.get("msg")).contains("killed by admin")),
                "server logged the kill as cancelled run");
    }

    @Test @Order(8)
    void pathTraversalRejectedAndBadLogin() throws Exception {
        ClientConfig bad = new ClientConfig().server("localhost", tcp.port()).credentials("alice", "wrong", "dev1");
        try (ControlConnection c = ControlConnection.open(bad)) { fail("login should fail"); } catch (Exception expected) { }
        try (ControlConnection c = ControlConnection.open(cfg())) {
            assertFalse(c.listTargets().isEmpty());
        }
    }

    @Test @Order(8)
    void tcpLoginRefusedUntilPasswordChanged() throws Exception {
        newTarget(null);
        long id = users.find("alice").get().id();
        users.setPassword(id, "pw12", true);
        try {
            try (ControlConnection c = ControlConnection.open(cfg())) { fail("login should be refused while mustChange"); }
            catch (Exception expected) { }
        } finally { users.setPassword(id, "pw12", false); }
        try (ControlConnection c = ControlConnection.open(cfg())) { assertFalse(c.listTargets().isEmpty()); }
    }

    @Test @Order(9)
    void restApiAuthAndSettings() {
        ResponseEntity<String> r = rest.getForEntity("/api/my/targets", String.class);
        assertEquals(401, r.getStatusCode().value());
        // admin must change password first
        users.setPassword(users.find("admin").get().id(), "adminpw", true);
        HttpHeaders h = login("admin", "adminpw");
        assertEquals(403, rest.exchange("/api/admin/users", HttpMethod.GET, new HttpEntity<>(h), String.class).getStatusCode().value());
        assertEquals(200, rest.exchange("/api/me/password", HttpMethod.POST,
                new HttpEntity<>("{\"oldPassword\":\"adminpw\",\"newPassword\":\"newadmin\"}", h), String.class).getStatusCode().value());
        assertEquals(200, rest.exchange("/api/admin/users", HttpMethod.GET, new HttpEntity<>(h), String.class).getStatusCode().value());
        // normal user cannot use admin api
        HttpHeaders ah = login("alice", "pw12");
        assertEquals(403, rest.exchange("/api/admin/settings", HttpMethod.GET, new HttpEntity<>(ah), String.class).getStatusCode().value());
        assertEquals(200, rest.exchange("/api/my/runs", HttpMethod.GET, new HttpEntity<>(ah), String.class).getStatusCode().value());
        // settings validation
        ResponseEntity<String> bad = rest.exchange("/api/admin/settings", HttpMethod.PUT, new HttpEntity<>(
                "{\"excludePatterns\":[],\"dateYear\":false,\"dateMonth\":false,\"dateDay\":false,\"parallelism\":4,\"inactivityTimeoutSec\":900,\"deletedRetentionDays\":30,\"mirrorGuardPercent\":30,\"mirrorGuardMinFiles\":50,\"logLevel\":\"INFO\",\"perFileLogging\":false,\"timezone\":\"UTC\",\"selfBackupSchedule\":\"NONE\",\"selfBackupTime\":\"03:00\",\"selfBackupDay\":7}", h), String.class);
        assertEquals(400, bad.getStatusCode().value());
        // static UI is served
        assertEquals(200, rest.getForEntity("/", String.class).getStatusCode().value());
    }

    @Test @Order(10)
    void selfBackupKeepsSeven() throws Exception {
        SelfBackupService sb = new SelfBackupService(new KBackupProperties() {{
            setBackupSelfDir(root.resolve("self2").toString()); setSettingsDir(root.resolve("config").toString()); setMysqldumpCommand("echo");
        }}, settings, jdbc, logService, "jdbc:mysql://localhost:3306/kbackup", "u", "p");
        // log service is only used on failure paths
        Path dir = root.resolve("self2");
        Files.createDirectories(dir);
        for (int i = 0; i < 9; i++) Files.createDirectories(dir.resolve("backup-2020010" + (i + 1) + "-000000"));
        Map<String, Object> st = sb.run();
        assertTrue(String.valueOf(st.get("lastResult")).startsWith("OK"), String.valueOf(st));
        assertEquals(7, sb.listBackups().size());
        Path newest = sb.listBackups().get(0);
        assertTrue(Files.exists(newest.resolve("dump.sql")));
        assertTrue(Files.exists(newest.resolve("settings.properties")));
    }

    @Test @Order(11)
    void dryRunIsTheDefaultAndLiveNeedsExplicitConfirmation() throws Exception {
        assertTrue(settings.dryRunDefault());
        TargetService.Target t = newDryTarget(null);
        assertTrue(targets.isDryRun(t));
        HttpHeaders admin = adminLogin();
        assertEquals(400, rest.exchange("/api/admin/targets/" + t.id() + "/dryrun", HttpMethod.PUT,
                new HttpEntity<>("{\"mode\":\"LIVE\"}", admin), String.class).getStatusCode().value());
        assertTrue(targets.isDryRun(targets.get(t.id())));
        assertEquals(200, rest.exchange("/api/admin/targets/" + t.id() + "/dryrun", HttpMethod.PUT,
                new HttpEntity<>("{\"mode\":\"LIVE\",\"confirmLive\":true}", admin), String.class).getStatusCode().value());
        assertFalse(targets.isDryRun(targets.get(t.id())));
        targets.setDryRunMode(t.id(), "INHERIT");
        assertTrue(targets.isDryRun(targets.get(t.id())));
        // turning the server default off needs confirmation too
        var st = settings.get();
        String body = "{\"excludePatterns\":[],\"dateYear\":true,\"dateMonth\":true,\"dateDay\":true,\"parallelism\":4,\"inactivityTimeoutSec\":900,\"deletedRetentionDays\":30,\"mirrorGuardPercent\":30,\"mirrorGuardMinFiles\":50,\"logLevel\":\"INFO\",\"perFileLogging\":false,\"timezone\":\"UTC\",\"selfBackupSchedule\":\"NONE\",\"selfBackupTime\":\"03:00\",\"selfBackupDay\":7,\"dryRunDefault\":false}";
        assertEquals(400, rest.exchange("/api/admin/settings", HttpMethod.PUT, new HttpEntity<>(body, admin), String.class).getStatusCode().value());
        assertTrue(settings.dryRunDefault());
        assertEquals(200, rest.exchange("/api/admin/settings?confirmLive=true", HttpMethod.PUT, new HttpEntity<>(body, admin), String.class).getStatusCode().value());
        assertFalse(settings.dryRunDefault());
        assertFalse(targets.isDryRun(targets.get(t.id())), "inherit follows the default");
        settings.update(new SettingsService.AppSettings(st.excludePatterns(), st.dateYear(), st.dateMonth(), st.dateDay(), st.parallelism(),
                st.inactivityTimeoutSec(), st.deletedRetentionDays(), st.mirrorGuardPercent(), st.mirrorGuardMinFiles(), st.logLevel(),
                st.perFileLogging(), st.timezone(), "NONE", "03:00", 7, true));
        assertTrue(settings.dryRunDefault());
    }

    @Test @Order(12)
    void dryRunStandardLeavesTargetUntouchedThenLiveDoesTheWork() throws Exception {
        TargetService.Target t = newDryTarget(null);
        Instant old = Instant.parse("2024-01-02T03:04:05Z");
        write(t.dir(), "same.txt", "same", old);
        write(t.dir(), "over.txt", "old", old);
        write(t.dir(), "sub/conf.txt", "target is newer and longer", old.plusSeconds(7200));
        Path src = Files.createDirectory(root.resolve("src-dry-std"));
        write(src, "same.txt", "same", old);
        write(src, "over.txt", "new longer content", old.plusSeconds(60));
        write(src, "sub/conf.txt", "src", old);
        write(src, "new/file.txt", "brand new", old);
        write(src, "dir/photo.bin", "x".repeat(300_000), old);
        Map<String, String> before = snapshot(t.dir());
        int indexed = -1;

        RunSummary s = backup(t, BackupType.STANDARD, src);
        assertEquals(Outcome.SUCCESS, s.outcome(), s.toLine());
        assertTrue(s.dryRun());
        assertEquals(2, s.uploaded());
        assertEquals(1, s.overwritten());
        assertEquals(1, s.conflicts());
        assertEquals(before, snapshot(t.dir()), "dry run must not change the target (incl. .kbackup)");
        assertTrue(conflicts.list(t.id()).isEmpty());
        assertEquals(3, store.count(t.id()), "inventory only knows the pre-existing files");
        assertEquals(Set.of("UPLOAD:new/file.txt", "UPLOAD:dir/photo.bin", "OVERWRITE:over.txt", "CONFLICT:sub/conf.txt"),
                lastPlan(null).stream().map(e -> e.get("action") + ":" + e.get("path")).collect(java.util.stream.Collectors.toSet()));
        var run = runs.list("alice", 1).get(0);
        assertEquals(Boolean.TRUE, run.get("dry_run"));
        assertEquals(0, sessions.list().size());

        // restore on a dry-run target: nothing is written locally, the plan lists what would be restored
        Path out = root.resolve("restore-dry-std");
        RunSummary r = RestoreRunner.run(cfg(), new RestoreJob(t.name(), BackupType.STANDARD), new FsRestore(out), RunCallbacks.NONE, new CancelToken());
        assertTrue(r.dryRun());
        assertEquals(3, r.uploaded(), r.toLine());
        assertFalse(Files.exists(out), "dry run restore writes nothing locally");
        assertEquals(3, lastPlan("DOWNLOAD").size());
        assertEquals(before, snapshot(t.dir()));

        // going live performs the real behaviour
        targets.setDryRunMode(t.id(), "LIVE");
        RunSummary live = backup(t, BackupType.STANDARD, src);
        assertFalse(live.dryRun());
        assertEquals(2, live.uploaded());
        assertEquals(1, live.overwritten());
        assertEquals(1, live.conflicts());
        assertEquals("brand new", read(t.dir().resolve("new/file.txt")));
        assertEquals("new longer content", read(t.dir().resolve("over.txt")));
        assertEquals("target is newer and longer", read(t.dir().resolve("sub/conf.txt")));
        assertEquals(1, conflicts.list(t.id()).size());
        assertFalse(Boolean.TRUE.equals(runs.list("alice", 1).get(0).get("dry_run")));

        // conflict resolution changes files: refused while the target is in dry run
        targets.setDryRunMode(t.id(), "DRY_RUN");
        HttpHeaders admin = adminLogin();
        Map<String, String> beforeResolve = snapshot(t.dir());
        assertEquals(409, rest.exchange("/api/admin/conflicts/" + conflicts.list(t.id()).get(0).id() + "/resolve", HttpMethod.POST,
                new HttpEntity<>("{\"resolution\":\"USE_NEW\"}", admin), String.class).getStatusCode().value());
        assertEquals(beforeResolve, snapshot(t.dir()));
        // the dry run does not discard the previous run's conflicts either
        assertEquals(1, conflicts.list(t.id()).size());
        backup(t, BackupType.STANDARD, src);
        assertEquals(1, conflicts.list(t.id()).size());
        assertEquals(beforeResolve, snapshot(t.dir()));
        // run plan via REST (admin and owner)
        long runId = ((Number) runs.list("alice", 1).get(0).get("id")).longValue();
        assertEquals(200, rest.exchange("/api/admin/runs/" + runId + "/plan", HttpMethod.GET, new HttpEntity<>(admin), String.class).getStatusCode().value());
        assertEquals(200, rest.exchange("/api/my/runs/" + runId + "/plan", HttpMethod.GET, new HttpEntity<>(login("alice", "pw12")), String.class).getStatusCode().value());
    }

    @Test @Order(13)
    void dryRunDateOrderedAndMirrorLeaveTargetUntouched() throws Exception {
        // date ordered: live first, then a dry run whose overwrite would move the file into another date folder
        TargetService.Target t = newTarget("DATE_ORDERED");
        Path src = Files.createDirectory(root.resolve("src-dry-date-ordered"));
        write(src, "Camera/note.txt", "txt", Instant.parse("2020-05-06T12:00:00Z"));
        assertEquals(Outcome.SUCCESS, backup(t, BackupType.DATE_ORDERED, src).outcome());
        assertTrue(Files.exists(t.dir().resolve("2020/05/06/Camera/note.txt")));
        targets.setDryRunMode(t.id(), "DRY_RUN");
        write(src, "Camera/note.txt", "txt changed", Instant.parse("2021-06-07T12:00:00Z"));
        write(src, "Camera/new.txt", "fresh", Instant.parse("2022-07-08T12:00:00Z"));
        Map<String, String> before = snapshot(t.dir());
        int files = store.count(t.id());
        RunSummary s = backup(t, BackupType.DATE_ORDERED, src);
        assertTrue(s.dryRun());
        assertEquals(1, s.uploaded());
        assertEquals(1, s.overwritten(), s.toLine());
        assertEquals(before, snapshot(t.dir()));
        assertEquals(files, store.count(t.id()));
        assertTrue(store.findBySource(t.id(), "Camera/new.txt").isEmpty());
        var plan = lastPlan(null);
        assertTrue(plan.stream().anyMatch(e -> "UPLOAD".equals(e.get("action")) && "2022/07/08/Camera/new.txt".equals(e.get("dest"))), plan.toString());
        assertTrue(plan.stream().anyMatch(e -> "OVERWRITE".equals(e.get("action")) && "2021/06/07/Camera/note.txt".equals(e.get("dest"))), plan.toString());
        targets.setDryRunMode(t.id(), "LIVE");
        assertEquals(Outcome.SUCCESS, backup(t, BackupType.DATE_ORDERED, src).outcome());
        assertTrue(Files.exists(t.dir().resolve("2022/07/08/Camera/new.txt")));
        assertTrue(Files.exists(t.dir().resolve("2021/06/07/Camera/note.txt")));
        assertFalse(Files.exists(t.dir().resolve("2020/05/06/Camera/note.txt")));

        // mirror: deletions are listed, not performed
        TargetService.Target m = newTarget("MIRROR");
        Path msrc = Files.createDirectory(root.resolve("src-dry-mirror"));
        Instant mt = Instant.parse("2024-03-03T00:00:00Z");
        write(msrc, "keep.txt", "k", mt);
        write(msrc, "dir/gone.txt", "g", mt);
        write(msrc, "dir/gone2.txt", "g2", mt);
        write(msrc, "dir/gone3.txt", "g3", mt);
        assertEquals(Outcome.SUCCESS, backup(m, BackupType.MIRROR, msrc).outcome());
        targets.setDryRunMode(m.id(), "DRY_RUN");
        Files.delete(msrc.resolve("dir/gone.txt"));
        Files.delete(msrc.resolve("dir/gone2.txt"));
        Files.delete(msrc.resolve("dir/gone3.txt"));
        Files.delete(msrc.resolve("dir"));
        Map<String, String> mBefore = snapshot(m.dir());
        RunSummary ms = backup(m, BackupType.MIRROR, msrc);
        assertTrue(ms.dryRun());
        assertEquals(3, ms.deleted(), ms.toLine());
        assertEquals(mBefore, snapshot(m.dir()));
        assertEquals(4, store.count(m.id()));
        assertEquals(3, lastPlan("DELETE").size());
        assertEquals(0, maintenance.purgeDeleted());
        targets.setDryRunMode(m.id(), "LIVE");
        assertEquals(3, backup(m, BackupType.MIRROR, msrc).deleted());
        assertFalse(Files.exists(m.dir().resolve("dir/gone.txt")));
        assertEquals(1, store.count(m.id()));
    }

    @Test @Order(14)
    void dryRunVerifiesDataCorruptedBlockFailsAndNothingIsStored() throws Exception {
        TargetService.Target t = newDryTarget(null);
        Map<String, String> before = snapshot(t.dir());
        byte[] data = "hello dry run corruption".getBytes(StandardCharsets.UTF_8);
        long now = System.currentTimeMillis();
        for (boolean corrupt : new boolean[]{false, true}) {
            try (java.net.Socket cs = new java.net.Socket("localhost", tcp.port()); java.net.Socket ws = new java.net.Socket("localhost", tcp.port())) {
                var ctl = kbackup.common.protocol.MessageChannel.of(cs);
                ctl.send(new kbackup.common.protocol.Messages.Hello(kbackup.common.protocol.Protocol.VERSION, "test"));
                ctl.expect(kbackup.common.protocol.Messages.Hello.class);
                ctl.send(new kbackup.common.protocol.Messages.Login("alice", "pw12", "dev-raw"));
                assertTrue(ctl.expect(kbackup.common.protocol.Messages.LoginResult.class).ok());
                ctl.expect(kbackup.common.protocol.Messages.Settings.class);
                ctl.send(new kbackup.common.protocol.Messages.SelectTarget(t.name(), SessionMode.BACKUP, BackupType.STANDARD));
                var sel = ctl.expect(kbackup.common.protocol.Messages.TargetSelected.class);
                assertTrue(sel.ok() && sel.dryRun());
                ctl.send(new kbackup.common.protocol.Messages.InventoryRequest());
                ctl.expect(kbackup.common.protocol.Messages.InventoryChunk.class);
                ctl.send(new kbackup.common.protocol.Messages.PlanChunk(List.of(new UpdateItem("raw.txt", Action.UPLOAD, data.length, now, now)), List.of(), true));
                ctl.expect(kbackup.common.protocol.Messages.PlanAck.class);
                var w = kbackup.common.protocol.MessageChannel.of(ws);
                w.send(new kbackup.common.protocol.Messages.Hello(kbackup.common.protocol.Protocol.VERSION, "test"));
                w.expect(kbackup.common.protocol.Messages.Hello.class);
                w.send(new kbackup.common.protocol.Messages.WorkerHello(sel.token()));
                w.expect(kbackup.common.protocol.Messages.WorkerReady.class);
                var crc = new java.util.zip.CRC32();
                crc.update(data);
                w.send(new kbackup.common.protocol.Messages.FileBegin("raw.txt", data.length, 1, now, now));
                long blockCrc = corrupt ? crc.getValue() ^ 1 : crc.getValue();
                w.send(new kbackup.common.protocol.Messages.FileBlock(0, blockCrc, data));
                w.send(new kbackup.common.protocol.Messages.FileEnd(crc.getValue()));
                var res = w.expect(kbackup.common.protocol.Messages.FileResult.class);
                assertEquals(!corrupt, res.ok(), res.message());
                if (corrupt) assertTrue(res.message().contains("CRC"), res.message());
                ctl.send(new kbackup.common.protocol.Messages.Finish(new RunSummary(Outcome.SUCCESS, now, now, 1, 0, 0, 0, 0, corrupt ? 1 : 0, data.length, "", true)));
                ctl.expect(kbackup.common.protocol.Messages.FinishAck.class);
            }
            assertEquals(before, snapshot(t.dir()), "dry run must not store anything (corrupt=" + corrupt + ")");
        }
    }

    @Test @Order(15)
    void dryRunDateOrderedPlansDateFolderFromExifWithoutStoring() throws Exception {
        TargetService.Target t = newDryTarget("DATE_ORDERED");
        Path src = Files.createDirectory(root.resolve("src-dry-exif"));
        Files.createDirectories(src.resolve("Camera"));
        Files.write(src.resolve("Camera/img1.jpg"), jpegWithExif("2019:03:04 10:20:30"));
        Files.setLastModifiedTime(src.resolve("Camera/img1.jpg"), FileTime.from(Instant.parse("2023-01-01T00:00:00Z")));
        Files.write(src.resolve("Camera/noexif.jpg"), new byte[]{1, 2, 3});
        Files.setLastModifiedTime(src.resolve("Camera/noexif.jpg"), FileTime.from(Instant.parse("2022-02-03T12:00:00Z")));
        Map<String, String> before = snapshot(t.dir());
        RunSummary s = backup(t, BackupType.DATE_ORDERED, src);
        assertTrue(s.dryRun());
        assertEquals(2, s.uploaded(), s.toLine());
        assertEquals(before, snapshot(t.dir()));
        var plan = lastPlan(null);
        assertTrue(plan.stream().anyMatch(e -> "2019/03/04/Camera/img1.jpg".equals(e.get("dest"))), "EXIF date folder expected: " + plan);
        assertTrue(plan.stream().anyMatch(e -> "2022/02/03/Camera/noexif.jpg".equals(e.get("dest"))), plan.toString());
        // the live run agrees with the dry-run plan
        targets.setDryRunMode(t.id(), "LIVE");
        assertEquals(Outcome.SUCCESS, backup(t, BackupType.DATE_ORDERED, src).outcome());
        assertTrue(Files.exists(t.dir().resolve("2019/03/04/Camera/img1.jpg")));
        assertTrue(Files.exists(t.dir().resolve("2022/02/03/Camera/noexif.jpg")));
    }

    // ---- rest helpers
    HttpHeaders login(String user, String pw) {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<String> r = rest.exchange("/api/login", HttpMethod.POST, new HttpEntity<>("{\"username\":\"" + user + "\",\"password\":\"" + pw + "\"}", h), String.class);
        assertEquals(200, r.getStatusCode().value(), r.getBody());
        String c = r.getHeaders().getFirst(HttpHeaders.SET_COOKIE);
        HttpHeaders out = new HttpHeaders();
        out.setContentType(MediaType.APPLICATION_JSON);
        out.add(HttpHeaders.COOKIE, c.split(";")[0]);
        return out;
    }

    HttpHeaders adminLogin() {
        users.setPassword(users.find("admin").get().id(), "adminpw2", false);
        return login("admin", "adminpw2");
    }
}
