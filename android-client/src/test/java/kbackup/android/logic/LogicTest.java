package kbackup.android.logic;

import static org.junit.Assert.*;

import java.io.File;
import java.nio.file.Files;
import java.time.ZoneId;
import java.util.List;
import org.junit.Test;

public class LogicTest {
    private static final long H = 3_600_000L;

    private JobConfig job() {
        JobConfig j = new JobConfig();
        j.id = "a"; j.name = "n"; j.sourcePath = "/s"; j.targetName = "t";
        j.intervalMinutes = 24 * 60; j.createdMs = 0; j.requireWifi = true; j.requireCharging = true;
        return j;
    }

    @Test public void jobRoundTrip() {
        JobConfig j = job();
        j.name = "My = job: ü\nline2";
        j.lastSuccessMs = 123456789012L;
        JobConfig k = JobConfig.decode(j.encode());
        assertEquals(j.name, k.name);
        assertEquals(j.lastSuccessMs, k.lastSuccessMs);
        assertTrue(k.requireCharging);
        assertNull(k.validate());
        j.intervalMinutes = 5;
        assertNotNull(j.validate());
    }

    @Test public void missedPolicy() {
        JobConfig j = job();
        j.lastSuccessMs = 100 * H;
        MissedRunPolicy.Conditions ok = new MissedRunPolicy.Conditions(true, true);
        MissedRunPolicy.Conditions bad = new MissedRunPolicy.Conditions(true, false);
        assertEquals(MissedRunPolicy.Decision.NONE, MissedRunPolicy.decide(j, 110 * H, ok, false));      // not due
        assertEquals(MissedRunPolicy.Decision.RUN_NOW, MissedRunPolicy.decide(j, 125 * H, ok, false));   // due, ok
        assertEquals(MissedRunPolicy.Decision.NONE, MissedRunPolicy.decide(j, 125 * H, ok, true));       // running
        assertEquals(MissedRunPolicy.Decision.NONE, MissedRunPolicy.decide(j, 125 * H, bad, false));     // within grace
        assertEquals(MissedRunPolicy.Decision.NOTIFY_MISSED, MissedRunPolicy.decide(j, 140 * H, bad, false));
        j.lastMissedNotifiedMs = 140 * H;
        assertEquals(MissedRunPolicy.Decision.NONE, MissedRunPolicy.decide(j, 150 * H, bad, false));      // already notified
        j.lastAttemptMs = 149 * H + H * 3 / 4;
        assertEquals(MissedRunPolicy.Decision.NONE, MissedRunPolicy.decide(j, 150 * H, ok, false));       // retry backoff
        j.enabled = false;
        assertEquals(MissedRunPolicy.Decision.NONE, MissedRunPolicy.decide(j, 500 * H, ok, false));
    }

    @Test public void periodicGuard() {
        JobConfig j = job();
        j.lastSuccessMs = 100 * H;
        assertFalse(MissedRunPolicy.shouldRunPeriodic(j, 105 * H));
        assertTrue(MissedRunPolicy.shouldRunPeriodic(j, 113 * H));
        j.lastSuccessMs = 0;
        assertTrue(MissedRunPolicy.shouldRunPeriodic(j, 1));
    }

    @Test public void neverRunUsesCreatedTime() {
        JobConfig j = job();
        j.createdMs = 10 * H;
        assertEquals(34 * H, MissedRunPolicy.dueAt(j));
    }

    @Test public void planner() {
        JobConfig j = job();
        j.intervalMinutes = 15;
        SchedulePlanner.WorkPlan p = SchedulePlanner.plan(j);
        assertEquals(15, p.repeatMinutes);
        assertTrue(p.requireUnmetered && p.requireCharging);
        j.enabled = false;
        assertNull(SchedulePlanner.plan(j));
        assertFalse(SchedulePlanner.needsChargingTrigger(List.of(j)));
    }

    @Test public void vendor() {
        assertEquals("Samsung", VendorGuidance.forDevice("samsung", "samsung").vendor);
        assertTrue(VendorGuidance.forDevice("Xiaomi", "Redmi").vendor.startsWith("Xiaomi"));
        assertTrue(VendorGuidance.forDevice("HONOR", "honor").vendor.startsWith("Huawei"));
        assertEquals("Android", VendorGuidance.forDevice("Google", "google").vendor);
        assertEquals("Android", VendorGuidance.forDevice(null, null).vendor);
        assertTrue(VendorGuidance.forDevice("samsung", "x").asText().contains("1."));
    }

    @Test public void recentFiles() throws Exception {
        File d = Files.createTempDirectory("rf").toFile();
        for (int i = 0; i < 12; i++) {
            File f = new File(d, "f" + i);
            assertTrue(f.createNewFile());
            assertTrue(f.setLastModified(1_000_000L + i * 1000L));
        }
        new File(d, "sub").mkdir();
        new File(d, ".kbackup").mkdir();
        List<File> top = RecentFiles.topN(d, 10);
        assertEquals(10, top.size());
        assertEquals("f11", top.get(0).getName());
        assertEquals("f2", top.get(9).getName());
        assertEquals(1, RecentFiles.folders(d).size());
        assertTrue(RecentFiles.containsReserved(d, 0));
        assertEquals("1.5 KB", RecentFiles.humanSize(1536));
    }

    @Test public void throttleAndText() {
        ProgressThrottle t = new ProgressThrottle(1000);
        assertTrue(t.shouldEmit(5000));
        assertFalse(t.shouldEmit(5500));
        assertTrue(t.shouldEmit(6000));
        assertEquals(50, ProgressThrottle.percent(5, 10));
        assertEquals(-1, ProgressThrottle.percent(5, 0));
        assertEquals("Scanning local files", ProgressThrottle.text("scan", 0, 0, 0, 0));
    }

    @Test public void logRotation() {
        ZoneId z = ZoneId.of("UTC");
        long now = java.time.LocalDate.of(2026, 11, 30).atStartOfDay(z).toInstant().toEpochMilli();
        assertEquals("kbackup-2026-W49.log", LogRotation.fileName(now, z));
        assertFalse(LogRotation.isExpired("kbackup-2026-W48.log", now, z, 8));
        assertTrue(LogRotation.isExpired("kbackup-2026-W30.log", now, z, 8));
        assertFalse(LogRotation.isExpired("other.txt", now, z, 8));
    }

    @Test public void dryRunLabels() {
        assertEquals("DRY RUN - Backing up X", DryRunLabels.title("Backing up X", true));
        assertEquals("Backing up X", DryRunLabels.title("Backing up X", false));
        assertEquals("would upload", DryRunLabels.status("WOULD_UPLOAD"));
        assertEquals("would download", DryRunLabels.status("WOULD_DOWNLOAD"));
        assertEquals("UPLOADED", DryRunLabels.status("UPLOADED"));
        assertTrue(DryRunLabels.isWould("WOULD_DELETE"));
        assertFalse(DryRunLabels.isWould("DELETED"));
        assertEquals("[DRY RUN] would upload a/b.jpg: ok", DryRunLabels.fileLine("WOULD_UPLOAD", "a/b.jpg", "ok", true));
        assertEquals("FAILED a/b.jpg", DryRunLabels.fileLine("FAILED", "a/b.jpg", "", false));
        assertEquals("3/4 files (DRY RUN: nothing stored on the server)", DryRunLabels.progressText("3/4 files", false, true));
        assertTrue(DryRunLabels.progressText("x", true, true).contains("nothing written to this phone"));
        assertEquals("x", DryRunLabels.progressText("x", false, false));
        assertEquals("DRY RUN finished: J", DryRunLabels.resultTitle(false, "SUCCESS", "J", true));
        assertTrue(DryRunLabels.resultTitle(true, "FAILED", "J", true).startsWith("DRY RUN"));
        assertEquals("Backup failed: J", DryRunLabels.resultTitle(false, "FAILED", "J", false));
        assertTrue(DryRunLabels.resultText("1 new", false, true).contains("nothing was stored on the server"));
        assertEquals("DRY RUN SUCCESS", DryRunLabels.lastRun("SUCCESS", "", true));
        assertEquals("FAILED - boom", DryRunLabels.lastRun("FAILED", "boom", false));
        assertTrue(DryRunLabels.runningState(false, true, true).startsWith("DRY RUN"));
        assertEquals("Restoring...", DryRunLabels.runningState(true, false, false));
    }

    @Test public void lastDryRunRoundTrip() {
        JobConfig j = job();
        j.lastDryRun = true;
        assertTrue(JobConfig.decode(j.encode()).lastDryRun);
        assertFalse(JobConfig.decode(job().encode()).lastDryRun);
    }
}
