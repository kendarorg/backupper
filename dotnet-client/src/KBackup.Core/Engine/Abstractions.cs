using KBackup.Core.Protocol;

namespace KBackup.Core.Engine;

public sealed record LocalFile(string Path, long Size, long CreatedMs, long ModifiedMs);

public enum LogLevel { Debug, Info, Warn, Error }

public sealed record Progress(string Phase, int Done, int Total, long Bytes, long TotalBytes, string? Current);

public sealed class CancelToken
{
    private volatile bool _cancelled;
    private readonly List<Action> _handlers = new();
    public bool IsCancelled => _cancelled;

    public void Cancel()
    {
        List<Action> h;
        lock (_handlers) { if (_cancelled) return; _cancelled = true; h = _handlers.ToList(); }
        foreach (var a in h) try { a(); } catch { /* ignore */ }
    }

    public void OnCancel(Action a)
    {
        bool now;
        lock (_handlers) { now = _cancelled; if (!now) _handlers.Add(a); }
        if (now) a();
    }
}

public interface IRunCallbacks
{
    void Log(LogLevel level, string message);
    void Progress(Progress p);
    /// <summary>status: UPLOADED, OVERWRITTEN, WOULD_UPLOAD, SKIPPED, DELETED, FAILED, LOCKED, ...</summary>
    void FileEvent(string path, string status, string? message);
    void SessionStarted(bool dryRun);
    bool Confirm(string question);
}

public sealed class NullCallbacks : IRunCallbacks
{
    public static readonly NullCallbacks Instance = new();
    public void Log(LogLevel level, string message) { }
    public void Progress(Progress p) { }
    public void FileEvent(string path, string status, string? message) { }
    public void SessionStarted(bool dryRun) { }
    public bool Confirm(string question) => false;
}

/// <summary>What a folder scan found: files (wire paths), folders that could not be read (wire paths, "" = the root).</summary>
public sealed class SourceScan
{
    public List<LocalFile> Files { get; } = new();
    public List<string> UnreadableFolders { get; } = new();
}

public interface IBackupSource
{
    SourceScan Scan(Action<string> warn);
    /// <summary>Opens a file for reading (shared, so files other programs have open can usually be read).</summary>
    Stream Open(string wirePath);
    /// <summary>Current length of the file (to detect a file that grew or shrank while it was read).</summary>
    long CurrentLength(string wirePath);
}

public interface IRestoreSink
{
    bool NeedsWindowsNames { get; }
    bool IsCaseSensitive { get; }
    List<LocalFile> ListExisting();
    Stream OpenTemp(string path);
    void Commit(string path, long createdMs, long modifiedMs);
    void DiscardTemp(string path);
    void MoveToTrash(string path);
}

/// <summary>Result of a run. <see cref="RetrySoon"/>: connection failure or target in use; the scheduler retries after 15 minutes.</summary>
public sealed record RunReport(RunSummary Summary, bool RetrySoon, IReadOnlyList<string> LockedFiles);
