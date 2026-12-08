using KBackup.Core.Engine;
using KBackup.Core.Protocol;

namespace KBackup.Core.App;

public sealed record RunState(string? JobName, bool Restore, bool DryRun, string Phase, int Done, int Total, long Bytes, long TotalBytes, string? Current);

/// <summary>
/// Runs backups one at a time on a background thread, decides which jobs are due (scheduler tick), and keeps the per-job result
/// and retry time in the config. UI-free: the window and tray subscribe to <see cref="Changed"/>.
/// </summary>
public sealed class RunManager : IDisposable
{
    public delegate RunReport BackupRunner(AppConfig cfg, JobConfig job, IRunCallbacks cb, CancelToken cancel);

    private readonly ConfigStore _store;
    private readonly FileLog _log;
    private readonly BackupRunner _runner;
    private readonly Func<DateTime> _utcNow;
    private readonly object _lock = new();
    private readonly Queue<string> _queue = new();
    private readonly Timer _timer;
    private CancelToken? _current;
    private volatile bool _disposed;

    public AppConfig Config { get; private set; }
    public RunState? State { get; private set; }
    public bool IsRunning { get; private set; }
    public event Action? Changed;
    /// <summary>Asked for confirmation (mirror restore); set by the UI. Without a handler the answer is no.</summary>
    public Func<string, bool>? ConfirmHandler { get; set; }
    public List<string> RecentEvents { get; } = new();

    public RunManager(ConfigStore store, FileLog log, BackupRunner? runner = null, Func<DateTime>? utcNow = null, bool autoTick = true)
    {
        _store = store; _log = log;
        _utcNow = utcNow ?? (() => DateTime.UtcNow);
        Config = store.Load();
        _runner = runner ?? DefaultRunner;
        _timer = new Timer(_ => { if (autoTick) Tick(); }, null, TimeSpan.FromSeconds(5), TimeSpan.FromSeconds(30));
    }

    private static RunReport DefaultRunner(AppConfig cfg, JobConfig job, IRunCallbacks cb, CancelToken cancel) =>
        BackupEngine.Run(cfg.Endpoint(), new BackupJobSpec(job.Target, job.Type), new FolderSource(job.Folder), cb, cancel);

    public void ReloadConfig() { lock (_lock) Config = _store.Load(); Changed?.Invoke(); }
    public void SaveConfig() { lock (_lock) _store.Save(Config); Changed?.Invoke(); }

    /// <summary>Queues every job that is due (scheduled slot passed, or retry time reached).</summary>
    public void Tick()
    {
        if (_disposed) return;
        lock (_lock)
        {
            foreach (var j in Config.Jobs)
                if (SchedulePolicy.IsDue(j, _utcNow()) && !_queue.Contains(j.Id) && State?.JobName != j.Name) Enqueue(j.Id);
        }
    }

    public void RunNow(string jobId) { lock (_lock) { if (!_queue.Contains(jobId)) Enqueue(jobId); } }

    private void Enqueue(string id)
    {
        _queue.Enqueue(id);
        if (IsRunning) return;
        IsRunning = true;
        new Thread(Worker) { IsBackground = true, Name = "kbackup-runner" }.Start();
    }

    public void Cancel() { _current?.Cancel(); }

    private void Worker()
    {
        while (true)
        {
            JobConfig? job;
            lock (_lock)
            {
                job = null;
                while (_queue.Count > 0 && job == null)
                {
                    var id = _queue.Dequeue();
                    job = Config.Jobs.FirstOrDefault(j => j.Id == id);
                }
                if (job == null || _disposed) { IsRunning = false; State = null; break; }
            }
            RunJob(job);
        }
        Changed?.Invoke();
    }

    private void RunJob(JobConfig job)
    {
        var cancel = new CancelToken();
        _current = cancel;
        var cb = new Callbacks(this, job.Name, restore: false);
        lock (_lock)
        {
            job.LastStartUtc = _utcNow(); // saved before the run: a failed run waits for its retry time or the next slot
            job.RetryAtUtc = null;
            State = new RunState(job.Name, false, false, "connect", 0, 0, 0, 0, null);
            RecentEvents.Clear();
            _store.Save(Config);
        }
        Changed?.Invoke();
        _log.Write(LogLevel.Info, $"=== Backup '{job.Name}' ({job.Folder} -> {job.Target}, {job.Type})");
        RunReport report;
        try { report = _runner(Config, job, cb, cancel); }
        catch (Exception e)
        {
            _log.Write(LogLevel.Error, "Unexpected error: " + e);
            var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            report = new RunReport(new RunSummary(Outcome.Failed, now, now, 0, 0, 0, 0, 0, 0, 0, e.Message, false), false, Array.Empty<string>());
        }
        lock (_lock)
        {
            SchedulePolicy.ApplyResult(job, report, _utcNow());
            _store.Save(Config);
        }
        if (report.RetrySoon && report.Summary.Outcome == Outcome.Failed)
            _log.Write(LogLevel.Warn, $"Will retry '{job.Name}' in {SchedulePolicy.RetryDelay.TotalMinutes:0} minutes");
        foreach (var f in report.LockedFiles) _log.Write(LogLevel.Warn, "Locked, not backed up: " + f);
        _current = null;
    }

    /// <summary>Restore of a target into a folder, on its own background thread (not scheduled; does not touch job state).</summary>
    public void StartRestore(string target, BackupType type, string folder)
    {
        lock (_lock) { if (IsRunning) throw new InvalidOperationException("a run is already in progress"); IsRunning = true; }
        new Thread(() =>
        {
            var cancel = new CancelToken();
            _current = cancel;
            var cb = new Callbacks(this, "Restore " + target, restore: true);
            lock (_lock) { State = new RunState("Restore " + target, true, false, "connect", 0, 0, 0, 0, null); RecentEvents.Clear(); }
            Changed?.Invoke();
            _log.Write(LogLevel.Info, $"=== Restore '{target}' -> {folder}");
            try { RestoreEngine.Run(Config.Endpoint(), new RestoreJobSpec(target, type), new FolderRestoreSink(folder), cb, cancel); }
            catch (Exception e) { _log.Write(LogLevel.Error, "Unexpected error: " + e); }
            lock (_lock) { IsRunning = false; State = null; _current = null; }
            Changed?.Invoke();
        }) { IsBackground = true, Name = "kbackup-restore" }.Start();
    }

    private sealed class Callbacks : IRunCallbacks
    {
        private readonly RunManager _m;
        private readonly string _name;
        private readonly bool _restore;
        private bool _dry;
        private DateTime _lastUi = DateTime.MinValue;
        public Callbacks(RunManager m, string name, bool restore) { _m = m; _name = name; _restore = restore; }

        public void Log(LogLevel level, string message) => _m._log.Write(level, message);

        public void Progress(Progress p)
        {
            _m.State = new RunState(_name, _restore, _dry, p.Phase, p.Done, p.Total, p.Bytes, p.TotalBytes, p.Current);
            if ((DateTime.UtcNow - _lastUi).TotalMilliseconds < 250 && p.Phase == "transfer") return; // throttle UI updates
            _lastUi = DateTime.UtcNow;
            _m.Changed?.Invoke();
        }

        public void FileEvent(string path, string status, string? message)
        {
            if (status == "SKIPPED") return;
            _m._log.Write(LogLevel.Debug, $"{status} {path}{(message == null ? "" : " (" + message + ")")}");
            lock (_m._lock)
            {
                _m.RecentEvents.Add($"{status}  {path}");
                if (_m.RecentEvents.Count > 200) _m.RecentEvents.RemoveAt(0);
            }
        }

        public void SessionStarted(bool dryRun)
        {
            _dry = dryRun;
            if (dryRun) _m._log.Write(LogLevel.Warn, "DRY RUN: the server stores nothing");
        }

        public bool Confirm(string question) => _m.ConfirmHandler?.Invoke(question) ?? false;
    }

    public void Dispose() { _disposed = true; _timer.Dispose(); _current?.Cancel(); }
}
