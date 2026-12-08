using System.Net.Sockets;
using KBackup.Core.Protocol;
using KBackup.Core.Util;

namespace KBackup.Core.Engine;

public sealed record RestoreJobSpec(string TargetName, BackupType Type, bool OverrideGuard = false);

/// <summary>One file to restore: the server entry and the local path it is written to.</summary>
public sealed record Download(FileEntry Entry, string Local);

/// <summary>Pure restore planning: local paths, Windows renames, case collisions (the newest file wins).</summary>
public sealed class RestorePlan
{
    public List<Download> Downloads { get; } = new();
    public HashSet<string> Keep { get; } = new();
    public List<(LogLevel Level, string Message, string Path, string Status)> Notes { get; } = new();
    public int Invalid { get; set; }
    public int Collisions { get; set; }
}

public static class RestorePlanner
{
    public static string Key(string p, bool caseSensitive) => caseSensitive ? p : PathUtil.NormalizeNfc(p).ToLowerInvariant();

    public static RestorePlan Build(IEnumerable<FileEntry> inventory, bool needsWindowsNames, bool caseSensitive)
    {
        var plan = new RestorePlan();
        var byKey = new Dictionary<string, Download>();
        foreach (var e in inventory.OrderBy(x => x.Path, StringComparer.Ordinal))
        {
            var p = PathUtil.ValidateOrNull(e.RestorePath);
            if (p == null)
            {
                plan.Invalid++;
                plan.Notes.Add((LogLevel.Error, "Invalid restore path from server: " + e.RestorePath, e.Path, "FAILED"));
                continue;
            }
            if (needsWindowsNames)
            {
                var s = WindowsNames.SanitizePath(p);
                if (s != p)
                {
                    plan.Notes.Add((LogLevel.Info, $"Renamed for Windows: {p} -> {s}", p, "RENAMED"));
                    p = s;
                }
            }
            var k = Key(p, caseSensitive);
            plan.Keep.Add(k);
            if (byKey.TryGetValue(k, out var first))
            {
                plan.Collisions++;
                // keep the file with the newest modified time (a case-only rename leaves the old copy on the server)
                bool newer = e.ModifiedMs > first.Entry.ModifiedMs;
                var loser = newer ? first : new Download(e, p);
                plan.Notes.Add((LogLevel.Warn, $"Name collision on restore: '{loser.Entry.Path}' and '{(newer ? e : first.Entry).Path}' both map to {p}; keeping the newest, '{loser.Entry.Path}' not restored", p, "COLLISION"));
                if (newer) byKey[k] = new Download(e, p);
                continue;
            }
            byKey[k] = new Download(e, p);
        }
        plan.Downloads.AddRange(byKey.Values.OrderBy(d => d.Entry.Path, StringComparer.Ordinal));
        return plan;
    }
}

public sealed class RestoreEngine
{
    private readonly ServerEndpoint _cfg;
    private readonly RestoreJobSpec _job;
    private readonly IRestoreSink _sink;
    private readonly IRunCallbacks _cb;
    private readonly CancelToken _cancel;
    private readonly long _start = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
    private ControlConnection? _control;
    private WorkerConnection? _worker;
    private readonly object _workerLock = new();
    private int _downloaded, _conflicts, _deleted, _failed, _done;
    private long _bytes;
    private bool _partial;

    private RestoreEngine(ServerEndpoint cfg, RestoreJobSpec job, IRestoreSink sink, IRunCallbacks? cb, CancelToken? cancel)
    {
        _cfg = cfg; _job = job; _sink = sink; _cb = cb ?? NullCallbacks.Instance; _cancel = cancel ?? new CancelToken();
    }

    public static RunReport Run(ServerEndpoint cfg, RestoreJobSpec job, IRestoreSink sink, IRunCallbacks? cb = null, CancelToken? cancel = null) =>
        new RestoreEngine(cfg, job, sink, cb, cancel).Execute();

    private void Log(LogLevel l, string m) => _cb.Log(l, m);
    private void CheckCancel() { if (_cancel.IsCancelled) throw new CancelledException(); }

    private RunSummary Summary(Outcome o, string msg) =>
        new(o, _start, DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(), _downloaded, 0, _conflicts, 0, _deleted, _failed,
            Interlocked.Read(ref _bytes), msg, _control?.DryRun ?? false);

    private RunReport Execute()
    {
        RunSummary s;
        bool retry = false;
        try { s = DoRun(); }
        catch (Exception e) when (e is CancelledException or SessionAbortedException || _cancel.IsCancelled) { s = Summary(Outcome.Cancelled, e.Message); }
        catch (Exception e)
        {
            Log(LogLevel.Error, "Restore failed: " + e.Message);
            s = Summary(Outcome.Failed, e.Message);
            retry = RunClassifier.IsRetryable(e);
        }
        var c = _control;
        if (c != null)
        {
            if (s.Outcome != Outcome.Cancelled) c.Finish(s);
            c.Dispose();
        }
        lock (_workerLock) { _worker?.Dispose(); _worker = null; }
        Log(LogLevel.Info, "Restore ended: " + s.ToLine());
        return new RunReport(s, retry, Array.Empty<string>());
    }

    private RunSummary DoRun()
    {
        _cb.Progress(new Progress("connect", 0, 0, 0, 0, null));
        _control = ControlConnection.Open(_cfg);
        _cancel.OnCancel(() =>
        {
            _control?.SendCancel();
            lock (_workerLock) { _worker?.Dispose(); }
            var c = _control;
            if (c != null) new Thread(() => { Thread.Sleep(5000); c.Dispose(); }) { IsBackground = true }.Start();
        });
        var st = _control.Settings;
        _control.SelectTarget(_job.TargetName, SessionMode.Restore, _job.Type);
        Log(LogLevel.Info, $"Connected; target '{_job.TargetName}' locked for restore");
        _cb.SessionStarted(_control.DryRun);
        bool dry = _control.DryRun;
        if (dry) Log(LogLevel.Warn, "DRY RUN: file data is downloaded and verified but discarded; nothing is written locally");
        CheckCancel();

        _cb.Progress(new Progress("inventory", 0, 0, 0, 0, null));
        var inventory = _control.Inventory();
        CheckCancel();

        var plan = RestorePlanner.Build(inventory, _sink.NeedsWindowsNames, _sink.IsCaseSensitive);
        _failed += plan.Invalid;
        _conflicts = plan.Collisions;
        foreach (var (lvl, msg, path, status) in plan.Notes) { Log(lvl, msg); _cb.FileEvent(path, status, null); }

        long totalBytes = plan.Downloads.Sum(d => d.Entry.Size);
        int total = plan.Downloads.Count;
        foreach (var d in plan.Downloads)
        {
            CheckCancel();
            try { DownloadOne(d, total, totalBytes, dry); }
            catch (Exception e) when (e is IOException or SocketException or ObjectDisposedException && !_cancel.IsCancelled)
            {
                _failed++; _done++;
                CloseWorker();
                if (!dry) _sink.DiscardTemp(d.Local);
                Log(LogLevel.Error, $"Download failed: {d.Entry.Path}: {e.Message}");
                _cb.FileEvent(d.Entry.Path, "FAILED", e.Message);
                if (e is not RemoteException && !CanReconnect()) throw new IOException("connection to the server lost: " + e.Message, e);
            }
        }
        CheckCancel();

        if (_job.Type == BackupType.Mirror)
        {
            if (_failed > 0) { Log(LogLevel.Warn, "Mirror deletion skipped because some files failed"); _partial = true; }
            else MirrorDeletes(st, inventory.Count == 0, plan.Keep, dry);
        }
        _cb.Progress(new Progress("finish", total, total, Interlocked.Read(ref _bytes), totalBytes, null));
        return Summary(_failed > 0 || _partial ? Outcome.Partial : Outcome.Success,
            _failed > 0 ? $"{_failed} files failed" : _partial ? "deletion step skipped" : "");
    }

    private bool CanReconnect() { try { GetWorker(); return true; } catch (IOException) { return false; } }

    private WorkerConnection GetWorker()
    {
        lock (_workerLock)
        {
            if (_cancel.IsCancelled) throw new CancelledException();
            return _worker ??= WorkerConnection.Open(_cfg, _control!.Token);
        }
    }

    private void CloseWorker() { lock (_workerLock) { _worker?.Dispose(); _worker = null; } }

    private void Fail(Download d, string msg)
    {
        _failed++; _done++;
        Log(LogLevel.Error, $"Download failed: {d.Entry.Path}: {msg}");
        _cb.FileEvent(d.Entry.Path, "FAILED", msg);
    }

    private void DownloadOne(Download d, int total, long totalBytes, bool dry)
    {
        var ch = GetWorker().Channel;
        ch.Send(new DownloadRequest(d.Entry.Path));
        var m = ch.Receive();
        if (m is ErrorMessage er) { Fail(d, er.Message ?? er.Code); return; }
        if (m is FileAbort ab) { Fail(d, ab.Reason ?? "aborted"); return; }
        var fb = MessageChannel.Cast<FileBegin>(m);
        ReceiveResult rr;
        using (Stream os = dry ? Stream.Null : _sink.OpenTemp(d.Local))
        {
            rr = FileTransfer.Receive(ch, fb, os, () => _cancel.IsCancelled,
                n => _cb.Progress(new Progress("transfer", _done, total, Interlocked.Add(ref _bytes, n), totalBytes, d.Entry.Path)));
        }
        if (rr.Ok && fb.Size == d.Entry.Size)
        {
            if (!dry) _sink.Commit(d.Local, d.Entry.CreatedMs, d.Entry.ModifiedMs);
            _downloaded++; _done++;
            _cb.FileEvent(d.Entry.Path, dry ? "WOULD_DOWNLOAD" : "DOWNLOADED", dry ? $"dry run: verified, would restore to {d.Local}" : d.Local);
        }
        else
        {
            if (!dry) _sink.DiscardTemp(d.Local);
            Fail(d, rr.Ok ? "size differs from inventory" : rr.Error ?? "failed");
        }
    }

    private void MirrorDeletes(SessionSettings st, bool inventoryEmpty, HashSet<string> keep, bool dry)
    {
        _cb.Progress(new Progress("delete", 0, 0, 0, 0, null));
        var ex = new ExcludeMatcher(st.ExcludePatterns, !_sink.IsCaseSensitive);
        var existing = _sink.ListExisting();
        var extra = new List<string>();
        foreach (var lf in existing)
        {
            if (PathUtil.ContainsReserved(lf.Path) || ex.Matches(lf.Path)) continue;
            if (!keep.Contains(RestorePlanner.Key(lf.Path, _sink.IsCaseSensitive))) extra.Add(lf.Path);
        }
        var reason = DeletionGuard.Check(inventoryEmpty, existing.Count, extra.Count, st);
        if (reason != null)
        {
            if (!(_job.OverrideGuard || _cb.Confirm($"Mirror restore guard: {reason}. Delete anyway?")))
            {
                Log(LogLevel.Error, "Local deletion step aborted: " + reason);
                _partial = true;
                return;
            }
            Log(LogLevel.Warn, "Deletion guard overridden: " + reason);
        }
        else if (extra.Count > 0 && !dry
                 && !_cb.Confirm($"{extra.Count} local files are not on the server. Move them to the trash folder?"))
        {
            Log(LogLevel.Warn, "Local deletion step declined by the user");
            _partial = true;
            return;
        }
        foreach (var p in extra)
        {
            CheckCancel();
            try
            {
                if (dry) { _deleted++; _cb.FileEvent(p, "WOULD_DELETE", "dry run: would move to trash"); continue; }
                _sink.MoveToTrash(p);
                _deleted++;
                _cb.FileEvent(p, "DELETED", "moved to trash");
            }
            catch (IOException e)
            {
                Log(LogLevel.Error, $"Cannot move to trash: {p}: {e.Message}");
                _partial = true;
            }
        }
    }
}
