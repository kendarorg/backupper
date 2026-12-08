using KBackup.Core.Engine;
using KBackup.Core.Protocol;

namespace KBackup.Tests;

public class PlannerTests
{
    private static readonly SessionSettings St = SessionSettings.Defaults() with { ExcludePatterns = new[] { "*.tmp" } };

    private static SourceScan Scan(params (string Path, long Size, long Mod)[] files)
    {
        var s = new SourceScan();
        foreach (var f in files) s.Files.Add(new LocalFile(f.Path, f.Size, f.Mod, f.Mod));
        return s;
    }

    private static FileEntry Inv(string path, long size, long mod, string? src = null) => new(path, src, size, mod, mod);

    [Fact]
    public void StandardUploadOverwriteSkipConflict()
    {
        var scan = Scan(("new.txt", 1, 1000), ("same.txt", 5, 1000), ("size.txt", 6, 1000), ("newer.txt", 5, 9000), ("conf.txt", 7, 1000));
        var inv = new[] { Inv("same.txt", 5, 1000), Inv("size.txt", 5, 1000), Inv("newer.txt", 5, 1000), Inv("conf.txt", 5, 9000) };
        var p = BackupPlanner.Build(scan, inv, BackupType.Standard, St, true, false);
        Assert.Equal(new[] { "same.txt" }, p.Skipped);
        var by = p.Items.ToDictionary(i => i.Path, i => i.Action);
        Assert.Equal(UpdateAction.Upload, by["new.txt"]);
        Assert.Equal(UpdateAction.Overwrite, by["size.txt"]);
        Assert.Equal(UpdateAction.Overwrite, by["newer.txt"]);
        Assert.Equal(UpdateAction.Conflict, by["conf.txt"]);
        Assert.Empty(p.Deletions); // never outside mirror
    }

    [Fact]
    public void ExcludedAndInvalidPathsAreNotSent()
    {
        var p = BackupPlanner.Build(Scan(("a.tmp", 1, 1), ("ok.txt", 1, 1), ("bad//x", 1, 1)), Array.Empty<FileEntry>(), BackupType.Standard, St, true, false);
        Assert.Equal(new[] { "ok.txt" }, p.Items.Select(i => i.Path));
    }

    [Fact]
    public void ExcludeIsCaseInsensitive()
    {
        var p = BackupPlanner.Build(Scan(("A.TMP", 1, 1)), Array.Empty<FileEntry>(), BackupType.Standard, St, true, false);
        Assert.Empty(p.Items);
    }

    [Fact]
    public void BackslashPathsAreConverted()
    {
        var p = BackupPlanner.Build(Scan(("dir\\f.txt", 1, 1)), Array.Empty<FileEntry>(), BackupType.Standard, St, true, false);
        Assert.Equal("dir/f.txt", p.Items.Single().Path);
        Assert.Equal("dir\\f.txt", p.OriginalPaths["dir/f.txt"]);
    }

    [Fact]
    public void ReservedFolderInSourceRejectsTheJob() =>
        Assert.Throws<IOException>(() => BackupPlanner.Build(Scan((".kbackup/x", 1, 1)), Array.Empty<FileEntry>(), BackupType.Standard, St, true, false));

    [Fact]
    public void DateOrderedMatchesBySourcePath()
    {
        var scan = Scan(("DCIM/IMG_1.jpg", 10, 1000), ("DCIM/IMG_2.jpg", 10, 1000));
        var inv = new[] { Inv("2026/11/05/DCIM/IMG_1.jpg", 10, 1000, "DCIM/IMG_1.jpg"), Inv("2026/11/05/DCIM/IMG_2.jpg", 10, 1000) /* no source path */ };
        var p = BackupPlanner.Build(scan, inv, BackupType.DateOrdered, St, true, false);
        Assert.Equal(new[] { "DCIM/IMG_1.jpg" }, p.Skipped);
        Assert.Equal("DCIM/IMG_2.jpg", p.Items.Single().Path);
        Assert.Empty(p.Deletions);
    }

    [Fact]
    public void MirrorDeletesServerFilesNotLocal()
    {
        var files = Enumerable.Range(0, 100).Select(i => ($"f{i}.txt", 1L, 1000L)).ToArray();
        var inv = Enumerable.Range(0, 105).Select(i => Inv($"f{i}.txt", 1, 1000)).ToArray();
        var p = BackupPlanner.Build(Scan(files), inv, BackupType.Mirror, St, true, false);
        Assert.Equal(5, p.Deletions.Count);
        Assert.Contains("f104.txt", p.Deletions);
        Assert.False(p.Partial);
    }

    [Fact]
    public void MirrorGuardWithholdsDeletionsUnlessForced()
    {
        var inv = Enumerable.Range(0, 200).Select(i => Inv($"f{i}.txt", 1, 1000)).ToArray();
        var scan = Scan(("f0.txt", 1, 1000));
        var p = BackupPlanner.Build(scan, inv, BackupType.Mirror, St, true, false);
        Assert.Empty(p.Deletions);
        Assert.True(p.Partial);
        var forced = BackupPlanner.Build(scan, inv, BackupType.Mirror, St, true, true);
        Assert.Equal(199, forced.Deletions.Count);
    }

    [Fact]
    public void MirrorWithEmptySourceNeverDeletes()
    {
        var inv = new[] { Inv("a.txt", 1, 1), Inv("b.txt", 1, 1) };
        var p = BackupPlanner.Build(new SourceScan(), inv, BackupType.Mirror, St, true, false);
        Assert.Empty(p.Deletions);
        Assert.True(p.Partial);
    }

    [Fact]
    public void UnreadableFolderMeansNoDeletionsAtAll()
    {
        var scan = Scan(("keep/a.txt", 1, 1000));
        scan.UnreadableFolders.Add("photos");
        var inv = new[] { Inv("keep/a.txt", 1, 1000), Inv("photos/x.jpg", 1, 1), Inv("gone.txt", 1, 1) };
        var p = BackupPlanner.Build(scan, inv, BackupType.Mirror, St, true, false);
        Assert.Empty(p.Deletions);
        Assert.True(p.Partial);
        Assert.Contains(p.Notes, n => n.Level == LogLevel.Error);
    }

    [Fact]
    public void MirrorDoesNotDeleteCopiesOfFilesWithInvalidPaths()
    {
        var scan = Scan(("ok.txt", 1, 1), ("bad//x.txt", 1, 1));
        var inv = new[] { Inv("ok.txt", 1, 1), Inv("bad//x.txt", 1, 1) };
        var p = BackupPlanner.Build(scan, inv, BackupType.Mirror, St, true, false);
        Assert.Empty(p.Deletions);
    }

    [Fact]
    public void ExcludedFilesAreRemovedFromAMirror()
    {
        var scan = Scan(("a.txt", 1, 1000), ("junk.tmp", 1, 1000));
        var inv = new[] { Inv("a.txt", 1, 1000), Inv("junk.tmp", 1, 1000) };
        var p = BackupPlanner.Build(scan, inv, BackupType.Mirror, St, true, false);
        Assert.Equal(new[] { "junk.tmp" }, p.Deletions);
    }
}

public class RestorePlannerTests
{
    private static FileEntry E(string path, string? src, long mod, long size = 1) => new(path, src, size, mod, mod);

    [Fact]
    public void LocalPathIsSourcePathElseServerPath()
    {
        var p = RestorePlanner.Build(new[] { E("2026/11/05/DCIM/a.jpg", "DCIM/a.jpg", 1), E("docs/b.txt", null, 1) }, false, true);
        Assert.Equal(new[] { "DCIM/a.jpg", "docs/b.txt" }, p.Downloads.Select(d => d.Local).OrderBy(x => x));
    }

    [Fact]
    public void WindowsForbiddenCharactersAreRenamed()
    {
        var p = RestorePlanner.Build(new[] { E("a:b.txt", null, 1), E("con", null, 1) }, true, false);
        Assert.Equal(new[] { "_con", "a_b.txt" }, p.Downloads.Select(d => d.Local).OrderBy(x => x));
        Assert.Equal(2, p.Notes.Count(n => n.Status == "RENAMED"));
    }

    [Fact]
    public void CaseCollisionKeepsTheNewestFile()
    {
        // Photo.JPG was renamed to photo.jpg on Windows; both copies are on the Linux server, the old one sorts first
        var p = RestorePlanner.Build(new[] { E("Photo.JPG", null, 1000), E("photo.jpg", null, 5000) }, true, false);
        var d = Assert.Single(p.Downloads);
        Assert.Equal("photo.jpg", d.Entry.Path);
        Assert.Equal(1, p.Collisions);
        Assert.Contains(p.Notes, n => n.Status == "COLLISION");
        // the other way round
        var q = RestorePlanner.Build(new[] { E("Photo.JPG", null, 9000), E("photo.jpg", null, 5000) }, true, false);
        Assert.Equal("Photo.JPG", Assert.Single(q.Downloads).Entry.Path);
    }

    [Fact]
    public void CaseSensitiveSinkKeepsBoth()
    {
        var p = RestorePlanner.Build(new[] { E("A.txt", null, 1), E("a.txt", null, 2) }, false, true);
        Assert.Equal(2, p.Downloads.Count);
    }

    [Fact]
    public void InvalidServerPathsFail()
    {
        var p = RestorePlanner.Build(new[] { E("../evil", null, 1), E("ok.txt", null, 1) }, false, true);
        Assert.Equal(1, p.Invalid);
        Assert.Single(p.Downloads);
    }
}
