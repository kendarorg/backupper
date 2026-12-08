using KBackup.Core.Util;

namespace KBackup.Core.Engine;

/// <summary>Windows folder as backup source: skips symlinks and junctions, records folders that cannot be read.</summary>
public sealed class FolderSource : IBackupSource
{
    private readonly string _root;
    public FolderSource(string root) { _root = Path.GetFullPath(root); }

    public SourceScan Scan(Action<string> warn)
    {
        var scan = new SourceScan();
        if (!Directory.Exists(_root)) throw new IOException("source folder does not exist: " + _root);
        Walk(_root, "", scan, warn);
        return scan;
    }

    private static bool IsLink(FileSystemInfo i) => (i.Attributes & FileAttributes.ReparsePoint) != 0;

    private void Walk(string dir, string rel, SourceScan scan, Action<string> warn)
    {
        DirectoryInfo di = new(dir);
        FileSystemInfo[] entries;
        try { entries = di.GetFileSystemInfos(); }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            scan.UnreadableFolders.Add(rel);
            warn($"Cannot read folder {dir}: {e.Message}");
            return;
        }
        foreach (var e in entries)
        {
            if (IsLink(e)) continue;
            string childRel = rel.Length == 0 ? e.Name : rel + "/" + e.Name;
            if (e is DirectoryInfo d) Walk(d.FullName, childRel, scan, warn);
            else if (e is FileInfo f)
            {
                long mod = new DateTimeOffset(f.LastWriteTimeUtc, TimeSpan.Zero).ToUnixTimeMilliseconds();
                long created = new DateTimeOffset(f.CreationTimeUtc, TimeSpan.Zero).ToUnixTimeMilliseconds();
                scan.Files.Add(new LocalFile(childRel, f.Length, created, mod));
            }
        }
    }

    private string Full(string wirePath) => Path.Combine(_root, wirePath.Replace('/', Path.DirectorySeparatorChar));

    public Stream Open(string wirePath) =>
        new FileStream(Full(wirePath), FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete, 64 * 1024, FileOptions.SequentialScan);

    public long CurrentLength(string wirePath) => new FileInfo(Full(wirePath)).Length;
}

/// <summary>Restore into a local folder: writes name.kbtmp, renames over the old file, moves extra files to a trash folder.</summary>
public sealed class FolderRestoreSink : IRestoreSink
{
    public const string TrashDir = ".kbackup-trash";
    private readonly string _root;
    private readonly string _trash;

    public FolderRestoreSink(string root, bool windows = true)
    {
        _root = Path.GetFullPath(root);
        _trash = Path.Combine(_root, TrashDir, DateTime.Now.ToString("yyyyMMdd-HHmmss"));
        NeedsWindowsNames = windows;
        IsCaseSensitive = !windows;
    }

    public bool NeedsWindowsNames { get; }
    public bool IsCaseSensitive { get; }

    private string Full(string p) => Path.Combine(_root, p.Replace('/', Path.DirectorySeparatorChar));

    public List<LocalFile> ListExisting()
    {
        var l = new List<LocalFile>();
        if (!Directory.Exists(_root)) return l;
        foreach (var f in new DirectoryInfo(_root).EnumerateFiles("*", SearchOption.AllDirectories))
        {
            string rel = Path.GetRelativePath(_root, f.FullName).Replace('\\', '/');
            if (rel.StartsWith(TrashDir + "/", StringComparison.OrdinalIgnoreCase) || rel.EndsWith(".kbtmp", StringComparison.OrdinalIgnoreCase)) continue;
            l.Add(new LocalFile(rel, f.Length, 0, new DateTimeOffset(f.LastWriteTimeUtc, TimeSpan.Zero).ToUnixTimeMilliseconds()));
        }
        return l;
    }

    public Stream OpenTemp(string path)
    {
        var t = Full(path) + ".kbtmp";
        Directory.CreateDirectory(Path.GetDirectoryName(t)!);
        return new FileStream(t, FileMode.Create, FileAccess.Write, FileShare.None, 64 * 1024);
    }

    public void Commit(string path, long createdMs, long modifiedMs)
    {
        string t = Full(path) + ".kbtmp", f = Full(path);
        File.Move(t, f, true);
        if (createdMs > 0) File.SetCreationTimeUtc(f, DateTimeOffset.FromUnixTimeMilliseconds(createdMs).UtcDateTime);
        File.SetLastWriteTimeUtc(f, DateTimeOffset.FromUnixTimeMilliseconds(modifiedMs).UtcDateTime);
    }

    public void DiscardTemp(string path) { try { File.Delete(Full(path) + ".kbtmp"); } catch (IOException) { } }

    public void MoveToTrash(string path)
    {
        var dst = Path.Combine(_trash, path.Replace('/', Path.DirectorySeparatorChar));
        Directory.CreateDirectory(Path.GetDirectoryName(dst)!);
        File.Move(Full(path), dst, true);
    }
}
