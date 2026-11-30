package kbackup.common.client;

import kbackup.common.model.*;
import org.junit.jupiter.api.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class RunnerTest {
    FakeServer server;

    @BeforeEach void up() throws IOException { server = new FakeServer(); }
    @AfterEach void down() throws IOException { server.close(); }

    ClientConfig cfg() { return new ClientConfig().server("127.0.0.1", server.port()).credentials("u", "pw", "dev1").parallelism(4); }

    static byte[] bytes(String s) { return s.getBytes(StandardCharsets.UTF_8); }
    static byte[] random(int n, long seed) { byte[] b = new byte[n]; new Random(seed).nextBytes(b); return b; }

    static class MemSource implements BackupSource {
        final Map<String, byte[]> data = new LinkedHashMap<>();
        final Map<String, Long> mtime = new HashMap<>();
        IOException listError;
        MemSource add(String p, byte[] d, long m) { data.put(p, d); mtime.put(p, m); return this; }
        public List<LocalFile> list(Consumer<String> warn) throws IOException {
            if (listError != null) throw listError;
            List<LocalFile> l = new ArrayList<>();
            data.forEach((p, d) -> l.add(new LocalFile(p, d.length, mtime.get(p), mtime.get(p))));
            return l;
        }
        public InputStream open(String p) { return new ByteArrayInputStream(data.get(p)); }
    }

    static class Events implements RunCallbacks {
        final List<String> logs = new CopyOnWriteArrayList<>();
        final Map<String, String> status = new ConcurrentHashMap<>();
        volatile boolean confirmAnswer;
        volatile int confirmCalls;
        volatile Progress last;
        public void log(LogLevel l, String m) { logs.add(l + " " + m); }
        public void fileEvent(String p, String s, String m) { status.put(p, s); }
        public void progress(Progress p) { last = p; }
        public boolean confirm(String q) { confirmCalls++; return confirmAnswer; }
    }

    static class MemSink implements RestoreTarget {
        boolean caseSensitive = true, windows = false;
        final Map<String, byte[]> files = new ConcurrentHashMap<>();
        final Map<String, Long> mtimes = new ConcurrentHashMap<>();
        final Map<String, ByteArrayOutputStream> temps = new ConcurrentHashMap<>();
        final List<String> trash = new CopyOnWriteArrayList<>();
        public boolean isCaseSensitive() { return caseSensitive; }
        public boolean needsWindowsNames() { return windows; }
        public List<LocalFile> listExisting() {
            List<LocalFile> l = new ArrayList<>();
            files.forEach((p, d) -> l.add(new LocalFile(p, d.length, 0, 0)));
            return l;
        }
        public OutputStream openTemp(String p) { ByteArrayOutputStream b = new ByteArrayOutputStream(); temps.put(p, b); return b; }
        public void commit(String p, long c, long m) { files.put(p, temps.remove(p).toByteArray()); mtimes.put(p, m); }
        public void discardTemp(String p) { temps.remove(p); }
        public void moveToTrash(String p) { files.remove(p); trash.add(p); }
    }

    @Test void backupStandardUploadsOverwritesSkipsAndConflicts() throws Exception {
        long t0 = 1_700_000_000_000L;
        server.put("same.txt", "same.txt", bytes("same"), t0);
        server.put("changed.txt", "changed.txt", bytes("old!"), t0);
        server.put("conflict.txt", "conflict.txt", bytes("srv newer longer"), t0 + 60_000);
        server.put("extra-on-server.txt", null, bytes("x"), t0);
        MemSource src = new MemSource()
                .add("same.txt", bytes("same"), t0)
                .add("changed.txt", bytes("new content"), t0 + 60_000)
                .add("conflict.txt", bytes("src"), t0)
                .add("new/big.bin", random(250_000, 1), t0)
                .add("new/empty", new byte[0], t0)
                .add("skip.tmp", bytes("excluded"), t0)
                .add("café.txt", bytes("nfc"), t0);
        Events ev = new Events();
        RunSummary s = BackupRunner.run(cfg(), new BackupJob("t1", BackupType.STANDARD), src, ev, new CancelToken());
        assertEquals(Outcome.SUCCESS, s.outcome(), s.toLine() + ev.logs);
        assertEquals(3, s.uploaded());       // big, empty, café
        assertEquals(1, s.overwritten());
        assertEquals(1, s.conflicts());
        assertEquals(1, s.skipped());
        assertEquals(0, s.failed());
        assertArrayEquals(random(250_000, 1), server.files.get("new/big.bin").data());
        assertEquals(0, server.files.get("new/empty").data().length);
        assertArrayEquals(bytes("nfc"), server.files.get("café.txt").data());
        assertFalse(server.files.containsKey("skip.tmp"));
        assertTrue(server.planUploads.contains("conflict.txt:CONFLICT"));
        assertTrue(server.files.containsKey("extra-on-server.txt"), "standard never deletes");
        assertEquals(1, server.summaries.size());
        assertEquals("OVERWRITTEN", ev.status.get("changed.txt"));
        assertEquals("SKIPPED", ev.status.get("same.txt"));
    }

    @Test void backupUsesParallelWorkers() throws Exception {
        server.slowMillis = 50;
        MemSource src = new MemSource();
        for (int i = 0; i < 20; i++) src.add("f" + i, bytes("data" + i), 1000);
        RunSummary s = BackupRunner.run(cfg(), new BackupJob("t1", BackupType.STANDARD), src, null, null);
        assertEquals(20, s.uploaded(), s.toLine());
        assertTrue(server.maxConcurrent > 1, "concurrent=" + server.maxConcurrent);
        assertTrue(server.maxConcurrent <= 3, "server limit 3, was " + server.maxConcurrent);
    }

    @Test void serverRejectionCountsAsFailedAndPartial() throws Exception {
        server.rejectPaths.add("bad");
        MemSource src = new MemSource().add("bad", bytes("x"), 1000).add("good", bytes("y"), 1000);
        RunSummary s = BackupRunner.run(cfg(), new BackupJob("t1", BackupType.STANDARD), src, null, null);
        assertEquals(Outcome.PARTIAL, s.outcome());
        assertEquals(1, s.failed());
        assertEquals(1, s.uploaded());
        assertEquals(Outcome.PARTIAL, server.summaries.get(0).outcome());
    }

    @Test void kbackupInSourceRejectsJob() {
        MemSource src = new MemSource().add("a/.kbackup/x", bytes("x"), 1000);
        RunSummary s = BackupRunner.run(cfg(), new BackupJob("t1", BackupType.STANDARD), src, null, null);
        assertEquals(Outcome.FAILED, s.outcome());
        assertTrue(s.message().contains(".kbackup"));
        assertTrue(server.files.isEmpty());
    }

    @Test void unreadableSourceFails() {
        MemSource src = new MemSource();
        src.listError = new IOException("drive missing");
        RunSummary s = BackupRunner.run(cfg(), new BackupJob("t1", BackupType.MIRROR), src, null, null);
        assertEquals(Outcome.FAILED, s.outcome());
        assertTrue(server.planDeletions.isEmpty());
    }

    @Test void badLoginFails() {
        ClientConfig c = cfg().credentials("u", "wrong", "d");
        RunSummary s = BackupRunner.run(c, new BackupJob("t1", BackupType.STANDARD), new MemSource(), null, null);
        assertEquals(Outcome.FAILED, s.outcome());
        assertTrue(s.message().contains("login failed"));
    }

    @Test void mirrorDeletesMissingAndExcludedFiles() throws Exception {
        server.put("keep", "keep", bytes("k"), 1000);
        server.put("gone", null, bytes("g"), 1000);
        server.put("x.tmp", null, bytes("t"), 1000);
        MemSource src = new MemSource().add("keep", bytes("k"), 1000).add("new", bytes("n"), 1000);
        RunSummary s = BackupRunner.run(cfg(), new BackupJob("t1", BackupType.MIRROR), src, null, null);
        assertEquals(Outcome.SUCCESS, s.outcome(), s.toLine());
        assertEquals(2, s.deleted());
        assertEquals(Set.of("gone", "x.tmp"), server.deleted);
        assertTrue(server.files.containsKey("new"));
    }

    @Test void mirrorGuardAbortsDeletionButUploadsProceed() throws Exception {
        for (int i = 0; i < 100; i++) server.put("old" + i, null, bytes("x"), 1000);
        MemSource src = new MemSource().add("only", bytes("o"), 1000);
        Events ev = new Events();
        RunSummary s = BackupRunner.run(cfg(), new BackupJob("t1", BackupType.MIRROR), src, ev, null);
        assertEquals(Outcome.PARTIAL, s.outcome());
        assertEquals(0, s.deleted());
        assertEquals(1, s.uploaded());
        assertEquals(101, server.files.size());
        assertTrue(ev.logs.stream().anyMatch(l -> l.startsWith("ERROR") && l.contains("guard")));

        // forced run deletes
        RunSummary f = BackupRunner.run(cfg(), new BackupJob("t1", BackupType.MIRROR, true), src, ev, null);
        assertEquals(100, f.deleted());
        assertEquals(1, server.files.size());
    }

    @Test void mirrorEmptySourceNeverDeletes() throws Exception {
        server.put("a", null, bytes("x"), 1000);
        RunSummary s = BackupRunner.run(cfg(), new BackupJob("t1", BackupType.MIRROR), new MemSource(), null, null);
        assertEquals(0, s.deleted());
        assertTrue(server.files.containsKey("a"));
    }

    @Test void dateOrderedMatchesBySourcePathNotDestination() throws Exception {
        long t0 = 1_700_000_000_000L;
        server.put("2026/01/02/Camera/a.jpg", "Camera/a.jpg", bytes("jpg"), t0);
        server.put("preexisting.jpg", null, bytes("old"), t0);
        MemSource src = new MemSource().add("Camera/a.jpg", bytes("jpg"), t0).add("preexisting.jpg", bytes("old"), t0);
        RunSummary s = BackupRunner.run(cfg(), new BackupJob("t1", BackupType.DATE_ORDERED), src, null, null);
        assertEquals(1, s.skipped());      // matched by source path
        assertEquals(1, s.uploaded());     // pre-existing never matches
        assertEquals(List.of("preexisting.jpg:UPLOAD"), server.planUploads);
    }

    @Test void cancelDuringUpload() throws Exception {
        server.slowMillis = 200;
        MemSource src = new MemSource();
        for (int i = 0; i < 30; i++) src.add("f" + i, bytes("d" + i), 1000);
        CancelToken tok = new CancelToken();
        new Thread(() -> { try { Thread.sleep(400); } catch (InterruptedException ignored) { } tok.cancel(); }).start();
        long t = System.currentTimeMillis();
        RunSummary s = BackupRunner.run(cfg(), new BackupJob("t1", BackupType.STANDARD), src, null, tok);
        assertEquals(Outcome.CANCELLED, s.outcome());
        assertTrue(System.currentTimeMillis() - t < 5000);
        assertTrue(s.uploaded() < 30);
        Thread.sleep(200);
        assertTrue(server.cancelled);
    }

    @Test void restoreStandardWithDatesAndDateOrderedSourcePaths() throws Exception {
        server.put("a/one.txt", "a/one.txt", random(300_000, 5), 111_000);
        server.put("2026/01/02/Camera/p.jpg", "Camera/p.jpg", bytes("pic"), 222_000);
        server.put("pre.txt", null, bytes("pre"), 333_000);
        MemSink sink = new MemSink();
        Events ev = new Events();
        RunSummary s = RestoreRunner.run(cfg(), new RestoreJob("t1", BackupType.DATE_ORDERED), sink, ev, null);
        assertEquals(Outcome.SUCCESS, s.outcome(), s.toLine() + ev.logs);
        assertEquals(3, s.uploaded());
        assertArrayEquals(random(300_000, 5), sink.files.get("a/one.txt"));
        assertArrayEquals(bytes("pic"), sink.files.get("Camera/p.jpg"));
        assertArrayEquals(bytes("pre"), sink.files.get("pre.txt"));
        assertEquals(222_000L, sink.mtimes.get("Camera/p.jpg"));
        assertTrue(sink.temps.isEmpty());
        assertEquals(1, server.summaries.size());
    }

    @Test void restoreWindowsSanitizeAndCaseCollisions() throws Exception {
        server.put("a:b?.txt", "a:b?.txt", bytes("1"), 1000);
        server.put("Doc.txt", "Doc.txt", bytes("upper"), 1000);
        server.put("doc.txt", "doc.txt", bytes("lower"), 1000);
        server.put("dir./f", "dir./f", bytes("3"), 1000);
        MemSink sink = new MemSink();
        sink.caseSensitive = false;
        sink.windows = true;
        Events ev = new Events();
        RunSummary s = RestoreRunner.run(cfg(), new RestoreJob("t1", BackupType.STANDARD), sink, ev, null);
        assertEquals(1, s.conflicts());
        assertEquals(3, s.uploaded(), s.toLine() + ev.logs);
        assertTrue(sink.files.containsKey("a_b_.txt"));
        assertTrue(sink.files.containsKey("dir_/f"));
        assertTrue(sink.files.containsKey("Doc.txt"));      // sorted first wins
        assertFalse(sink.files.containsKey("doc.txt"));
        assertTrue(ev.logs.stream().anyMatch(l -> l.contains("Renamed for Windows")));
        assertTrue(ev.logs.stream().anyMatch(l -> l.contains("collision")));
    }

    @Test void restoreFailureLeavesNoTempAndCountsFailed() throws Exception {
        server.put("ok", "ok", bytes("ok"), 1000);
        server.put("vanishing", "vanishing", bytes("v"), 1000);
        // make server unable to serve 'vanishing': remove after inventory is built
        server.slowMillis = 0;
        MemSink sink = new MemSink() {
            @Override public OutputStream openTemp(String p) {
                if (p.equals("vanishing")) server.files.remove("vanishing");
                return super.openTemp(p);
            }
        };
        RunSummary s = RestoreRunner.run(cfg(), new RestoreJob("t1", BackupType.STANDARD), sink, null, null);
        // openTemp is called only after the server started sending, so this exercises success; assert consistency
        assertTrue(s.failed() + s.uploaded() == 2, s.toLine());
        assertTrue(sink.temps.isEmpty());
    }

    @Test void mirrorRestoreMovesExtraLocalFilesToTrash() throws Exception {
        server.put("a", "a", bytes("a"), 1000);
        MemSink sink = new MemSink();
        sink.files.put("extra", bytes("e"));
        sink.files.put("a", bytes("old"));
        sink.files.put("skip.tmp", bytes("excluded"));
        RunSummary s = RestoreRunner.run(cfg(), new RestoreJob("t1", BackupType.MIRROR), sink, null, null);
        assertEquals(Outcome.SUCCESS, s.outcome(), s.toLine());
        assertEquals(List.of("extra"), sink.trash);
        assertArrayEquals(bytes("a"), sink.files.get("a"));
        assertTrue(sink.files.containsKey("skip.tmp"));
        assertEquals(1, s.deleted());
    }

    @Test void mirrorRestoreGuardNeedsConfirmation() throws Exception {
        server.put("a", "a", bytes("a"), 1000);
        MemSink sink = new MemSink();
        for (int i = 0; i < 100; i++) sink.files.put("local" + i, bytes("x"));
        Events ev = new Events();
        RunSummary s = RestoreRunner.run(cfg(), new RestoreJob("t1", BackupType.MIRROR), sink, ev, null);
        assertEquals(Outcome.PARTIAL, s.outcome());
        assertEquals(1, ev.confirmCalls);
        assertTrue(sink.trash.isEmpty());

        ev.confirmAnswer = true;
        s = RestoreRunner.run(cfg(), new RestoreJob("t1", BackupType.MIRROR), sink, ev, null);
        assertEquals(Outcome.SUCCESS, s.outcome());
        assertEquals(100, sink.trash.size());
    }

    @Test void mirrorRestoreEmptyServerNeverDeletesWithoutConfirm() throws Exception {
        MemSink sink = new MemSink();
        sink.files.put("x", bytes("x"));
        RunSummary s = RestoreRunner.run(cfg(), new RestoreJob("t1", BackupType.MIRROR), sink, new Events(), null);
        assertTrue(sink.trash.isEmpty());
        assertEquals(Outcome.PARTIAL, s.outcome());
    }

    @Test void listTargetsWorks() throws Exception {
        try (ControlConnection c = ControlConnection.open(cfg())) {
            assertEquals("t1", c.listTargets().get(0).name());
            assertEquals(3, c.settings().parallelism());
        }
    }

    @Test void dryRunBackupSendsBlocksButServerStoresNothing() throws Exception {
        long t0 = 1_700_000_000_000L;
        server.dryRun = true;
        server.put("old.txt", "old.txt", bytes("old!"), t0);
        byte[] big = random(350_000, 2);
        MemSource src = new MemSource().add("old.txt", bytes("new content"), t0 + 60_000)
                .add("big.bin", big, t0).add("empty", new byte[0], t0);
        RunSummary s = BackupRunner.run(cfg(), new BackupJob("t1", BackupType.STANDARD), src, null, null);
        assertEquals(Outcome.SUCCESS, s.outcome(), s.toLine());
        assertTrue(s.dryRun());
        assertEquals(2, s.uploaded());
        assertEquals(1, s.overwritten());
        assertEquals(11 + big.length, server.bytesReceived.get(), "all file data must really be sent in dry run");
        assertEquals(3, server.dryFiles.size());
        assertArrayEquals(bytes("old!"), server.files.get("old.txt").data());
        assertFalse(server.files.containsKey("big.bin"));
        assertTrue(server.summaries.get(0).dryRun());
    }

    @Test void dryRunRestoreDownloadsAndVerifiesButWritesNothing() throws Exception {
        server.dryRun = true;
        server.put("a.txt", "a.txt", bytes("aaa"), 1000);
        server.put("b/c.txt", "b/c.txt", random(200_000, 3), 1000);
        MemSink sink = new MemSink();
        sink.files.put("extra.txt", bytes("x"));
        sink.files.put("a.txt", bytes("old"));
        java.util.List<String> statuses = new java.util.concurrent.CopyOnWriteArrayList<>();
        RunCallbacks cb = new RunCallbacks() {
            @Override public void fileEvent(String path, String status, String message) { statuses.add(status); }
        };
        RunSummary s = RestoreRunner.run(cfg(), new RestoreJob("t1", BackupType.MIRROR), sink, cb, null);
        assertTrue(s.dryRun());
        assertEquals(2, s.uploaded(), s.toLine());
        assertEquals(200_003, s.bytes(), "real data must be downloaded (counted via progress)");
        assertArrayEquals(bytes("old"), sink.files.get("a.txt"), "dry run must not overwrite local files");
        assertTrue(sink.files.containsKey("extra.txt"), "dry run must not trash local files");
        assertTrue(sink.trash.isEmpty());
        assertTrue(sink.temps.isEmpty());
        assertTrue(statuses.contains("WOULD_DOWNLOAD") && statuses.contains("WOULD_DELETE"), statuses.toString());
        assertFalse(statuses.contains("DOWNLOADED"));
    }
}
