using KBackup.Core.Protocol;
using KBackup.Core.Util;

namespace KBackup.Tests;

public class UtilTests
{
    [Theory]
    [InlineData("a/b.txt", "a/b.txt")]
    [InlineData("Ünï/cödé.txt", "Ünï/cödé.txt")]
    public void ValidPaths(string p, string expected) => Assert.Equal(expected, PathUtil.ValidateOrNull(p));

    [Fact]
    public void PathsAreNfcNormalized() => Assert.Equal("\u00e9.txt", PathUtil.ValidateOrNull("e\u0301.txt"));

    [Theory]
    [InlineData("")]
    [InlineData("/abs")]
    [InlineData("\\abs")]
    [InlineData("C:\\x")]
    [InlineData("C:/x")]
    [InlineData("a//b")]
    [InlineData("a/")]
    [InlineData("a/../b")]
    [InlineData("./a")]
    [InlineData(".kbackup/x")]
    [InlineData("a/.KBACKUP/x")]
    [InlineData("a\0b")]
    public void InvalidPaths(string p) => Assert.Null(PathUtil.ValidateOrNull(p));

    [Fact]
    public void BackslashesAreConvertedToWire() => Assert.Equal("a/b/c.txt", PathUtil.ToWire("a\\b\\c.txt"));

    [Fact]
    public void ReservedFolderDetection()
    {
        Assert.True(PathUtil.ContainsReserved("x/.kbackup/y"));
        Assert.True(PathUtil.ContainsReserved(".KBackup"));
        Assert.False(PathUtil.ContainsReserved("x/.kbackup2/y"));
    }

    [Theory]
    [InlineData("a:b?.txt", "a_b_.txt")]
    [InlineData("trailing.", "trailing_")]
    [InlineData("trail ", "trail_")]
    [InlineData("con", "_con")]
    [InlineData("AUX.txt", "_AUX.txt")]
    [InlineData("ok.txt", "ok.txt")]
    public void WindowsSegments(string seg, string expected) => Assert.Equal(expected, WindowsNames.SanitizeSegment(seg));

    [Fact]
    public void WindowsPathKeepsSeparators() => Assert.Equal("a/b_c/d.txt", WindowsNames.SanitizePath("a/b|c/d.txt"));

    private static FileEntry E(long size, long mod) => new("p", null, size, mod, mod);

    [Fact]
    public void ComparatorRulesFirstMatchWins()
    {
        Assert.Equal(UpdateAction.Upload, FileComparator.Compare(10, 1000, null));
        Assert.Equal(UpdateAction.Skip, FileComparator.Compare(10, 1000, E(10, 1000)));
        Assert.Equal(UpdateAction.Skip, FileComparator.Compare(10, 1000, E(10, 3000))); // within 2 s
        Assert.Equal(UpdateAction.Skip, FileComparator.Compare(10, 3000, E(10, 1000)));
        Assert.Equal(UpdateAction.Overwrite, FileComparator.Compare(10, 3001, E(10, 1000))); // local newer
        Assert.Equal(UpdateAction.Overwrite, FileComparator.Compare(11, 1000, E(10, 1000))); // size differs
        Assert.Equal(UpdateAction.Conflict, FileComparator.Compare(11, 1000, E(10, 3001))); // server newer and size differs
        Assert.Equal(UpdateAction.Skip, FileComparator.Compare(10, 1000, E(10, 99999))); // server newer, same size
    }

    [Fact]
    public void DeletionGuard()
    {
        Assert.Null(KBackup.Core.Util.DeletionGuard.Check(false, 100, 0, 30, 50));
        Assert.Null(KBackup.Core.Util.DeletionGuard.Check(false, 1000, 100, 30, 50));
        Assert.NotNull(KBackup.Core.Util.DeletionGuard.Check(false, 1000, 400, 30, 50)); // >30% and >50
        Assert.Null(KBackup.Core.Util.DeletionGuard.Check(false, 100, 40, 30, 50)); // >30% but not >50 files
        Assert.NotNull(KBackup.Core.Util.DeletionGuard.Check(true, 100, 1, 30, 50)); // empty source
        Assert.NotNull(KBackup.Core.Util.DeletionGuard.Check(false, 10, 10, 30, 50)); // everything
    }

    [Fact]
    public void ExcludePatterns()
    {
        var m = new ExcludeMatcher(new[] { "*.tmp", "node_modules", "cache/*.bin", "regex:logs/\\d+\\.txt", "" }, ignoreCase: false);
        Assert.True(m.Matches("a/b.tmp"));
        Assert.True(m.Matches("x/node_modules/y/z.js"));
        Assert.True(m.Matches("cache/a.bin"));
        Assert.False(m.Matches("other/cache/a.bin"));
        Assert.True(m.Matches("logs/123.txt"));
        Assert.False(m.Matches("logs/abc.txt"));
        Assert.False(m.Matches("a/b.txt"));
        Assert.False(m.Matches("a/b.TMP"));
    }

    [Fact]
    public void ExcludeIsCaseInsensitiveOnWindows()
    {
        var m = new ExcludeMatcher(new[] { "*.tmp", "Thumbs.db" }, ignoreCase: true);
        Assert.True(m.Matches("a/B.TMP"));
        Assert.True(m.Matches("pics/thumbs.DB"));
    }

    [Fact]
    public void ExcludeDirectoryPatternWithSlashExcludesChildren()
    {
        var m = new ExcludeMatcher(new[] { "build/out" }, false);
        Assert.True(m.Matches("build/out/x.o"));
        Assert.False(m.Matches("src/build/out/x.o"));
    }
}
