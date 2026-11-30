package kbackup.common.util;

import kbackup.common.model.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.*;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class UtilTest {
    // ---- paths
    @Test void validPathsAreNormalizedToNfc() {
        assertEquals("a/b.txt", PathUtil.validateRelative("a/b.txt"));
        assertEquals("\u00e9/x", PathUtil.validateRelative("e\u0301/x"));
    }

    @Test void invalidPathsRejected() {
        for (String bad : new String[]{"", "/abs", "\\win", "C:/x", "a//b", "a/", "a/../b", "..", ".", "./a", "a/.kbackup/b", ".kbackup",
                ".KBackup/x", "a\0b"})
            assertThrows(PathValidationException.class, () -> PathUtil.validateRelative(bad), bad);
        assertThrows(PathValidationException.class, () -> PathUtil.validateRelative(null));
        assertNull(PathUtil.validateOrNull("../x"));
        assertTrue(PathUtil.containsReserved("x/.kbackup/y"));
        assertFalse(PathUtil.containsReserved("x/.kbackup2/y"));
    }

    @Test void resolveInsideBlocksSymlinkEscape(@TempDir Path tmp) throws IOException {
        Path root = Files.createDirectories(tmp.resolve("root"));
        Path outside = Files.createDirectories(tmp.resolve("outside"));
        assertEquals(root.toRealPath().resolve("a/b.txt"), PathUtil.resolveInside(root, "a/b.txt"));
        try {
            Files.createSymbolicLink(root.resolve("link"), outside);
        } catch (UnsupportedOperationException | IOException e) {
            return; // symlinks unavailable
        }
        assertThrows(PathValidationException.class, () -> PathUtil.resolveInside(root, "link/evil.txt"));
        assertThrows(PathValidationException.class, () -> PathUtil.resolveInside(root, "../outside/x"));
    }

    // ---- windows names
    @Test void windowsSanitizing() {
        assertEquals("a_b_c_d_e_f_g_h", WindowsNames.sanitizeSegment("a<b>c:d\"e|f?g*h"));
        assertEquals("name_", WindowsNames.sanitizeSegment("name."));
        assertEquals("name__", WindowsNames.sanitizeSegment("name. "));
        assertEquals("ok/x_y/z_", WindowsNames.sanitizePath("ok/x:y/z."));
        assertEquals("fine.txt", WindowsNames.sanitizeSegment("fine.txt"));
    }

    // ---- excludes
    @Test void excludeWildcards() {
        ExcludeMatcher m = new ExcludeMatcher(List.of("*.tmp", "node_modules", "cache/*.bin", "a/**/z.txt", "file?.log"));
        assertTrue(m.matches("x.tmp"));
        assertTrue(m.matches("dir/sub/x.tmp"));
        assertTrue(m.matches("a/node_modules/b/c.js"));
        assertTrue(m.matches("cache/x.bin"));
        assertFalse(m.matches("cache/sub/x.bin"));
        assertFalse(m.matches("other/cache/x.bin"));
        assertTrue(m.matches("a/b/c/z.txt"));
        assertTrue(m.matches("file1.log"));
        assertFalse(m.matches("file12.log"));
        assertFalse(m.matches("readme.txt"));
    }

    @Test void windowsReservedNamesArePrefixed() {
        assertEquals("_con", WindowsNames.sanitizeSegment("con"));
        assertEquals("_AUX.txt", WindowsNames.sanitizeSegment("AUX.txt"));
        assertEquals("_com1.tar.gz", WindowsNames.sanitizeSegment("com1.tar.gz"));
        assertEquals("console.txt", WindowsNames.sanitizeSegment("console.txt"));
        assertEquals("dir/_nul", WindowsNames.sanitizePath("dir/nul"));
    }

    @Test void excludeRegexDoesNotMatchParentDirs() {
        ExcludeMatcher m = new ExcludeMatcher(List.of("regex:\\w+"));
        assertTrue(m.matches("rootfile"));
        assertFalse(m.matches("dir/file"));
    }

    @Test void excludeRegexAndParentDir() {
        ExcludeMatcher m = new ExcludeMatcher(List.of("regex:.*\\.(bak|old)", "tmp/work", " ", ""));
        assertTrue(m.matches("a/b.bak"));
        assertFalse(m.matches("a/b.bak2"));
        assertTrue(m.matches("tmp/work/file.txt"));
        assertFalse(m.matches("tmp/other"));
        assertTrue(new ExcludeMatcher(List.of()).isEmpty());
        assertThrows(Exception.class, () -> new ExcludeMatcher(List.of("regex:(")));
    }

    // ---- comparator (plan 7)
    private static FileEntry t(long size, long mod) { return new FileEntry("p", "p", size, mod, mod); }

    @Test void comparatorRules() {
        assertEquals(Action.UPLOAD, FileComparator.compare(10, 1000, null));
        assertEquals(Action.CONFLICT, FileComparator.compare(10, 1000, t(11, 10_000)));       // target newer, size differs
        assertEquals(Action.OVERWRITE, FileComparator.compare(10, 10_000, t(11, 1000)));      // size differs, source newer
        assertEquals(Action.OVERWRITE, FileComparator.compare(10, 1000, t(11, 2500)));        // size differs, within tolerance
        assertEquals(Action.OVERWRITE, FileComparator.compare(10, 10_000, t(10, 1000)));      // same size, source newer
        assertEquals(Action.SKIP, FileComparator.compare(10, 1000, t(10, 10_000)));           // same size, target newer
        assertEquals(Action.SKIP, FileComparator.compare(10, 1000, t(10, 1000)));
        assertEquals(Action.SKIP, FileComparator.compare(10, 3000, t(10, 1000)));             // exactly 2 s: equal
        assertEquals(Action.OVERWRITE, FileComparator.compare(10, 3001, t(10, 1000)));
        assertEquals(Action.SKIP, FileComparator.compare(10, 1000, t(10, 3000)));
        assertEquals(Action.CONFLICT, FileComparator.compare(10, 1000, t(12, 3001)));
    }

    // ---- dates
    @Test void dateFolders() {
        ZoneId z = ZoneId.of("Europe/Berlin");
        long ms = ZonedDateTime.of(2026, 3, 5, 23, 30, 0, 0, z).toInstant().toEpochMilli();
        assertEquals("2026/03/05", DatePaths.folder(DateGrouping.DEFAULT, ms, z));
        assertEquals("2026/03", DatePaths.folder(new DateGrouping(true, true, false), ms, z));
        assertEquals("03/05", DatePaths.folder(new DateGrouping(false, true, true), ms, z));
        assertEquals("2026", DatePaths.folder(new DateGrouping(true, false, false), ms, z));
        // timezone matters: 23:30 Berlin is next day in Auckland
        assertEquals("2026/03/06", DatePaths.folder(DateGrouping.DEFAULT, ms, ZoneId.of("Pacific/Auckland")));
        assertEquals("2026/03/05/Camera/img1.jpg", DatePaths.destination(DateGrouping.DEFAULT, ms, z, "Camera/img1.jpg"));
        assertThrows(IllegalArgumentException.class, () -> new DateGrouping(false, false, false));
    }

    @Test void referenceDate() {
        assertEquals(5, DatePaths.referenceDate(5L, 10, 20));
        assertEquals(10, DatePaths.referenceDate(null, 10, 20));
        assertEquals(20, DatePaths.referenceDate(null, 0, 20));
    }

    // ---- deletion guard
    @Test void deletionGuard() {
        assertNull(DeletionGuard.check(false, 1000, 0, 30, 50));
        assertNull(DeletionGuard.check(false, 1000, 300, 30, 50));      // exactly 30%
        assertNotNull(DeletionGuard.check(false, 1000, 301, 30, 50));
        assertNull(DeletionGuard.check(false, 100, 40, 30, 50));        // >30% but <=50 files
        assertNotNull(DeletionGuard.check(false, 100, 51, 30, 50));
        assertNotNull(DeletionGuard.check(true, 10, 1, 30, 50));        // empty source
        assertNull(DeletionGuard.check(true, 0, 0, 30, 50));
    }

    @Test void restorePathPrefersSourcePath() {
        assertEquals("Camera/a.jpg", new FileEntry("2026/01/01/Camera/a.jpg", "Camera/a.jpg", 1, 1, 1).restorePath());
        assertEquals("x/y", new FileEntry("x/y", null, 1, 1, 1).restorePath());
    }

    @Test void crc() {
        assertEquals(0xCBF43926L, Checksums.crc32("123456789".getBytes()));
    }
}
