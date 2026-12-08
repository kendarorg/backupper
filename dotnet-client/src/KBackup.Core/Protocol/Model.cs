namespace KBackup.Core.Protocol;

public enum SessionMode { Backup = 0, Restore = 1 }
public enum BackupType { Standard = 0, DateOrdered = 1, Mirror = 2 }
public enum UpdateAction { Upload = 0, Overwrite = 1, Conflict = 2, Skip = 3 }
public enum Outcome { Success = 0, Partial = 1, Failed = 2, Cancelled = 3 }

public enum MessageType : byte
{
    Hello = 1, Error = 2, Login = 3, LoginResult = 4, Settings = 5, ListTargets = 6, TargetList = 7,
    SelectTarget = 8, TargetSelected = 9, InventoryRequest = 10, InventoryChunk = 11, PlanChunk = 12, PlanAck = 13,
    Cancel = 14, Cancelled = 15, Finish = 16, FinishAck = 17, Ping = 18, Pong = 19,
    WorkerHello = 30, WorkerReady = 31, FileBegin = 32, FileBlock = 33, FileEnd = 34, FileAbort = 35,
    FileResult = 36, DownloadRequest = 37,
}

public static class Proto
{
    public const int Version = 2;
    public const int BlockSize = 100 * 1024;
    public const int CompressionThreshold = 10 * 1024;
    public const int MaxFrame = 16 * 1024 * 1024;
    public const int ChunkItems = 2000;
    public const int DefaultPort = 8765;
    public const int TokenLength = 16;
    public const string Reserved = ".kbackup";
    public static int BlockCount(long size) => (int)((size + BlockSize - 1) / BlockSize);
}

public sealed record DateGrouping(bool Year, bool Month, bool Day)
{
    public static readonly DateGrouping Default = new(true, true, true);
}

public sealed record SessionSettings(IReadOnlyList<string> ExcludePatterns, int Parallelism, string Compression, string Encryption,
    DateGrouping DateGrouping, int MirrorGuardPercent, int MirrorGuardMinFiles, int InactivityTimeoutSec, string Timezone)
{
    public static SessionSettings Defaults() => new(Array.Empty<string>(), 4, "zip", "plain", DateGrouping.Default, 30, 50, 900, "UTC");
}

public sealed record FileEntry(string Path, string? SourcePath, long Size, long CreatedMs, long ModifiedMs)
{
    /// <summary>Path on the device after restore: the recorded source path, else the server path.</summary>
    public string RestorePath => string.IsNullOrEmpty(SourcePath) ? Path : SourcePath;
}

public sealed record UpdateItem(string Path, UpdateAction Action, long Size, long CreatedMs, long ModifiedMs);

public sealed record TargetInfo(string Name, string? Description);

public sealed record RunSummary(Outcome Outcome, long StartMs, long EndMs, int Uploaded, int Overwritten, int Conflicts,
    int Skipped, int Deleted, int Failed, long Bytes, string? Message, bool DryRun)
{
    public string ToLine() =>
        (DryRun ? "DRY RUN, nothing was changed, counts are what WOULD happen: " : "") + Outcome.ToString().ToUpperInvariant()
        + $": new/downloaded={Uploaded} overwritten={Overwritten} conflicts={Conflicts} skipped={Skipped} deleted={Deleted} failed={Failed} bytes={Bytes}"
        + (string.IsNullOrEmpty(Message) ? "" : $" ({Message})");
}

public class ProtocolException : IOException { public ProtocolException(string m) : base(m) { } }
public sealed class RemoteException : IOException
{
    public string Code { get; }
    public RemoteException(string code, string? message) : base($"{code}: {message}") { Code = code; }
}
public sealed class SessionAbortedException : IOException { public SessionAbortedException(string? reason) : base(reason ?? "session aborted") { } }
public sealed class CancelledException : OperationCanceledException { public CancelledException() : base("cancelled") { } }
