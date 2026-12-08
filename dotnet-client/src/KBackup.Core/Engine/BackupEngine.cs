using System.Net.Sockets;
using KBackup.Core.Protocol;
using KBackup.Core.Util;

namespace KBackup.Core.Engine;

public sealed record BackupJobSpec(string TargetName, BackupType Type, bool ForceDeletions = false);

/// <summary>Runs one backup. Never throws for run failures: the outcome is in the report (and sent to the server).</summary>
public sealed class BackupEngine
{
    private readonly ServerEndpoint _cfg;
    private readonly BackupJobSpec _job;
    private readonly IBackupSource _source;
    private readonly IRunCallbacks _cb;
    private readonly CancelToken _cancel;
    private readonly long _start = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
    private ControlConnection? _control;
    private WorkerConnection? _worker;
    private readonly object _workerLock = new();
    private int _uploaded, _overwritten, _conflicts, _skipped, _deleted, _failed, _done;
    private long _bytes;
    private bool _partial;
    private readonly List<string> _locked = new(), _changed = new();

    private BackupEngine(ServerEndpoint cfg, BackupJobSpec job, IBackupSource source, IRunCallbacks? cb, CancelToken? cancel)
    {
        _cfg = cfg; _job = job; _source = source; _cb = cb ?? NullCallbacks.Instance; _cancel = cancel ?? new CancelToken();
    }

    public static RunReport Run(ServerEndpoint cfg, BackupJobSpec job, IBackupSource source, IRunCallbacks? cb = null, CancelToken? cancel = null) =>
        new BackupEngine(cfg, job, source, cb, cancel).Execute();

    private void Log(LogLevel l, string m) => _cb.Log(l, m);
    private void CheckCancel() { if (_cancel.IsCancelled) throw new CancelledException(); }

    private RunSummary Summary(Outcome o, string msg) =>
        new(o, _start, DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(), _uploaded, _overwritten, _conflicts, _skipped, _deleted, _failed,
            Interlocked.Read(ref _bytes), msg, _control?.DryRun ?? false);

    private RunReport Execute()
    {
        RunSummary s;
        bool retry = false;
        try { s = DoRun(); }
        catch (Exception e) when (e is CancelledException or SessionAbortedException || _cancel.IsCancelled)
        {
            s = Summary(Outcome.Cancelled, e.Message);
        }
        catch (Exception e)
        {
            Log(LogLevel.Error, "Run failed: " + e.Message);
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
        Log(LogLevel.Info, "Run ended: " + s.ToLine());
        return new RunReport(s, retry, _locked);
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
        _control.SelectTarget(_job.TargetName, SessionMode.Backup, _job.Type);
        Log(LogLevel.Info, $"Connected; target '{_job.TargetName}' locked, type {_job.Type}");
        _cb.SessionStarted(_control.DryRun);
        if (_control.DryRun) Log(LogLevel.Warn, "DRY RUN: file data is sent and verified but the server stores nothing; counts show what WOULD happen");
        CheckCancel();

        _cb.Progress(new Progress("scan", 0, 0, 0, 0, null));
        var scan = _source.Scan(w => Log(LogLevel.Warn, w));
        CheckCancel();

        _cb.Progress(new Progress("inventory", 0, 0, 0, 0, null));
        var inventory = _control.Inventory();
        CheckCancel();

        _cb.Progress(new Progress("compare", 0, scan.Files.Count, 0, 0, null));
        var plan = BackupPlanner.Build(scan, inventory, _job.Type, st, ignoreCase: true, _job.ForceDeletions);
        foreach (var (lvl, msg) in plan.Notes) Log(lvl, msg);
        _partial |= plan.Partial;
        _skipped = plan.Skipped.Count;
        foreach (var p in plan.Skipped) _cb.FileEvent(p, "SKIPPED", null);
        Log(LogLevel.Info, $"Plan: {plan.Items.Count} to send, {_skipped} unchanged, {plan.Deletions.Count} deletions");
        CheckCancel();

        _cb.Progress(new Progress("plan", 0, plan.Items.Count, 0, 0, null));
        _control.SendPlan(plan.Items, plan.Deletions, _job.ForceDeletions);
        // the server deletes when the run finishes without failures
        _deleted = plan.Deletions.Count;
        foreach (var d in plan.Deletions) _cb.FileEvent(d, _control.DryRun ? "WOULD_DELETE" : "DELETED", null);

        long totalBytes = plan.Items.Sum(i => i.Size);
        for (int idx = 0; idx < plan.Items.Count; idx++)
        {
            CheckCancel();
            var it = plan.Items[idx];
            try { Upload(plan, it, plan.Items.Count, totalBytes); }
            catch (Exception e) when (e is IOException or SocketException or ObjectDisposedException && !_cancel.IsCancelled)
            {
                _failed++; _done++;
                CloseWorker();
                Log(LogLevel.Error, $"Upload failed: {it.Path}: {e.Message}");
                _cb.FileEvent(it.Path, "FAILED", e.Message);
                if (e is not RemoteException && !CanReconnect()) throw new IOException("connection to the server lost: " + e.Message, e);
            }
        }
        CheckCancel();

        _cb.Progress(new Progress("finish", plan.Items.Count, plan.Items.Count, Interlocked.Read(ref _bytes), totalBytes, null));
        var notes = new List<string>();
        if (_failed > 0) notes.Add($"{_failed} files failed");
        if (_locked.Count > 0) notes.Add($"{_locked.Count} locked files skipped");
        if (_changed.Count > 0) notes.Add($"{_changed.Count} files changed while being read, retried next run");
        if (plan.Partial) notes.Add("deletion step skipped");
        bool partial = _failed > 0 || _partial || _locked.Count > 0;
        return Summary(partial ? Outcome.Partial : Outcome.Success, string.Join("; ", notes));
    }

    private bool CanReconnect()
    {
        try { GetWorker(); return true; } catch (IOException) { return false; }
    }

    private WorkerConnection GetWorker()
    {
        lock (_workerLock)
        {
            if (_cancel.IsCancelled) throw new CancelledException();
            return _worker ??= WorkerConnection.Open(_cfg, _control!.Token);
        }
    }

    private void CloseWorker() { lock (_workerLock) { _worker?.Dispose(); _worker = null; } }

    private void Upload(BackupPlan plan, UpdateItem it, int total, long totalBytes)
    {
        string orig = plan.OriginalPaths.TryGetValue(it.Path, out var o) ? o : it.Path;
        Stream input;
        try { input = _source.Open(PathUtil.ToWire(orig)); }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            // locked by another program (e.g. an open Outlook data file): nothing was sent, carry on
            _locked.Add(it.Path); _done++;
            Log(LogLevel.Warn, $"Skipped locked file {it.Path}: {e.Message}");
            _cb.FileEvent(it.Path, "LOCKED", e.Message);
            return;
        }
        var ch = GetWorker().Channel;
        using (input)
        {
            try
            {
                FileTransfer.Send(ch, it.Path, it.Size, it.CreatedMs, it.ModifiedMs, input, () => _cancel.IsCancelled,
                    n => _cb.Progress(new Progress("transfer", _done, total, Interlocked.Add(ref _bytes, n), totalBytes, it.Path)),
                    () => _source.CurrentLength(PathUtil.ToWire(orig)));
            }
            catch (FileChangedException e)
            {
                // we sent FileAbort: the server answers with a FileResult; the connection stays usable
                ch.Expect<FileResult>();
                _changed.Add(it.Path); _done++;
                Log(LogLevel.Warn, $"File changed while being read, retried next run: {it.Path}");
                _cb.FileEvent(it.Path, "CHANGED", e.Message);
                return;
            }
        }
        var r = ch.Expect<FileResult>();
        _done++;
        if (r.Ok)
        {
            bool dry = _control!.DryRun;
            string status;
            switch (it.Action)
            {
                case UpdateAction.Overwrite: _overwritten++; status = dry ? "WOULD_OVERWRITE" : "OVERWRITTEN"; break;
                case UpdateAction.Conflict: _conflicts++; status = dry ? "WOULD_CONFLICT" : "CONFLICT"; break;
                default: _uploaded++; status = dry ? "WOULD_UPLOAD" : "UPLOADED"; break;
            }
            _cb.FileEvent(it.Path, status, r.Message);
        }
        else
        {
            _failed++;
            Log(LogLevel.Error, $"Server rejected {it.Path}: {r.Message}");
            _cb.FileEvent(it.Path, "FAILED", r.Message);
        }
        _cb.Progress(new Progress("transfer", _done, total, Interlocked.Read(ref _bytes), totalBytes, it.Path));
    }
}

public static class RunClassifier
{
    /// <summary>Connection failures and "target in use" are retried after 15 minutes; login/protocol errors are not.</summary>
    public static bool IsRetryable(Exception e)
    {
        if (e is TargetRefusedException t) return t.InUse;
        if (e is LoginFailedException or RemoteException) return false;
        if (e is ProtocolException) return false;
        return e is IOException or SocketException or TimeoutException or ObjectDisposedException;
    }
}
