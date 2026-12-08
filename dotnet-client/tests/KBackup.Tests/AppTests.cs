using System.Net;
using System.Net.Sockets;
using KBackup.Core.App;
using KBackup.Core.Engine;
using KBackup.Core.Protocol;

namespace KBackup.Tests;

public class SchedulerTests
{
    private static JobConfig Daily(string time = "02:00") => new() { Name = "j", Schedule = ScheduleKind.Daily, DailyTime = time };

    [Fact]
    public void NeverRunJobIsDueAtOnce() => Assert.True(SchedulePolicy.IsDue(Daily(), DateTime.UtcNow));

    [Fact]
    public void DisabledJobIsNeverDue() { var j = Daily(); j.Enabled = false; Assert.False(SchedulePolicy.IsDue(j, DateTime.UtcNow)); }

    [Fact]
    public void DailyJobIsDueOnlyAfterTheNextSlot()
    {
        var j = Daily("02:00");
        var now = new DateTime(2026, 12, 8, 12, 0, 0, DateTimeKind.Local);
        j.LastStartUtc = new DateTime(2026, 12, 8, 2, 0, 30, DateTimeKind.Local).ToUniversalTime(); // ran at today's slot
        Assert.False(SchedulePolicy.IsDue(j, now.ToUniversalTime()));
        Assert.True(SchedulePolicy.IsDue(j, new DateTime(2026, 12, 9, 2, 0, 1, DateTimeKind.Local).ToUniversalTime()));
        Assert.False(SchedulePolicy.IsDue(j, new DateTime(2026, 12, 9, 1, 59, 0, DateTimeKind.Local).ToUniversalTime()));
    }

    [Fact]
    public void MissedRunIsCaughtUpWhenThePcStarts()
    {
        var j = Daily("02:00");
        j.LastStartUtc = new DateTime(2026, 12, 5, 2, 0, 5, DateTimeKind.Local).ToUniversalTime();
        var startup = new DateTime(2026, 12, 8, 9, 30, 0, DateTimeKind.Local).ToUniversalTime(); // PC was off for days
        Assert.True(SchedulePolicy.IsDue(j, startup));
    }

    [Fact]
    public void LastSlotIsYesterdayBeforeTheTimeOfDay()
    {
        var now = new DateTime(2026, 12, 8, 1, 0, 0);
        Assert.Equal(new DateTime(2026, 12, 7, 2, 0, 0), SchedulePolicy.LastSlot("02:00", now));
        Assert.Equal(new DateTime(2026, 12, 8, 2, 0, 0), SchedulePolicy.LastSlot("02:00", new DateTime(2026, 12, 8, 2, 0, 0)));
    }

    [Fact]
    public void EveryHoursJob()
    {
        var j = new JobConfig { Schedule = ScheduleKind.EveryHours, EveryHours = 6 };
        var t0 = new DateTime(2026, 12, 8, 8, 0, 0, DateTimeKind.Utc);
        j.LastStartUtc = t0;
        Assert.False(SchedulePolicy.IsDue(j, t0.AddHours(5.9)));
        Assert.True(SchedulePolicy.IsDue(j, t0.AddHours(6)));
    }

    private static RunReport Report(Outcome o, bool retry) =>
        new(new RunSummary(o, 0, 0, 0, 0, 0, 0, 0, o == Outcome.Failed ? 1 : 0, 0, "m", false), retry, Array.Empty<string>());

    [Fact]
    public void RetryableFailureRetriesAfter15MinutesAndOthersWaitForTheNextSlot()
    {
        var now = new DateTime(2026, 12, 8, 3, 0, 0, DateTimeKind.Utc);
        var j = Daily();
        j.LastStartUtc = now;
        SchedulePolicy.ApplyResult(j, Report(Outcome.Failed, true), now);
        Assert.Equal(now.AddMinutes(15), j.RetryAtUtc);
        Assert.False(SchedulePolicy.IsDue(j, now.AddMinutes(14)));
        Assert.True(SchedulePolicy.IsDue(j, now.AddMinutes(15)));

        SchedulePolicy.ApplyResult(j, Report(Outcome.Failed, false), now);
        Assert.Null(j.RetryAtUtc);
        SchedulePolicy.ApplyResult(j, Report(Outcome.Success, true), now);
        Assert.Null(j.RetryAtUtc);
        Assert.Equal("Success", j.LastOutcome);
    }
}

public class RunManagerTests : IDisposable
{
    private readonly string _dir = Path.Combine(Path.GetTempPath(), "kb-" + Guid.NewGuid().ToString("N"));
    public RunManagerTests() => Directory.CreateDirectory(_dir);
    public void Dispose() { try { Directory.Delete(_dir, true); } catch { } }

    private RunManager Make(RunManager.BackupRunner runner, Func<DateTime> now, params JobConfig[] jobs)
    {
        var store = new ConfigStore(Path.Combine(_dir, "c.json"));
        store.Save(new AppConfig { Server = "s", Jobs = jobs.ToList() });
        return new RunManager(store, new FileLog(Path.Combine(_dir, "l.log")), runner, now, autoTick: false);
    }

    private static void WaitIdle(RunManager m)
    {
        var end = DateTime.UtcNow.AddSeconds(10);
        while (DateTime.UtcNow < end) { Thread.Sleep(20); if (!m.IsRunning) return; }
        throw new TimeoutException();
    }

    private static RunReport Rep(Outcome o, bool retry) =>
        new(new RunSummary(o, 0, 0, 1, 0, 0, 0, 0, 0, 0, "", false), retry, Array.Empty<string>());

    [Fact]
    public void DueJobRunsOnceAndResultIsSaved()
    {
        var now = new DateTime(2026, 12, 8, 10, 0, 0, DateTimeKind.Utc);
        int runs = 0;
        var job = new JobConfig { Name = "docs", Folder = "x", Target = "t" };
        var m = Make((c, j, cb, ct) => { runs++; return Rep(Outcome.Success, false); }, () => now, job);
        m.Tick();
        WaitIdle(m);
        Assert.Equal(1, runs);
        m.Tick(); // slot already served
        WaitIdle(m);
        Assert.Equal(1, runs);
        var saved = new ConfigStore(Path.Combine(_dir, "c.json")).Load().Jobs.Single();
        Assert.Equal("Success", saved.LastOutcome);
        Assert.Equal(now, saved.LastStartUtc);
    }

    [Fact]
    public void ConnectionFailureIsRetriedAfter15Minutes()
    {
        var now = new DateTime(2026, 12, 8, 10, 0, 0, DateTimeKind.Utc);
        int runs = 0;
        var job = new JobConfig { Name = "docs", Folder = "x", Target = "t" };
        var m = Make((c, j, cb, ct) => { runs++; return runs == 1 ? Rep(Outcome.Failed, true) : Rep(Outcome.Success, false); }, () => now, job);
        m.Tick(); WaitIdle(m);
        Assert.Equal(1, runs);
        Assert.NotNull(m.Config.Jobs[0].RetryAtUtc);
        now = now.AddMinutes(10); m.Tick(); WaitIdle(m);
        Assert.Equal(1, runs); // too early
        now = now.AddMinutes(6); m.Tick(); WaitIdle(m);
        Assert.Equal(2, runs);
        Assert.Null(m.Config.Jobs[0].RetryAtUtc);
    }

    [Fact]
    public void RunNowQueuesAndRunsJobsOneAtATime()
    {
        int concurrent = 0, max = 0, runs = 0;
        var a = new JobConfig { Name = "a", Folder = "x", Target = "t", LastStartUtc = DateTime.UtcNow };
        var b = new JobConfig { Name = "b", Folder = "x", Target = "t", LastStartUtc = DateTime.UtcNow };
        var m = Make((c, j, cb, ct) =>
        {
            max = Math.Max(max, Interlocked.Increment(ref concurrent));
            Thread.Sleep(50); runs++;
            Interlocked.Decrement(ref concurrent);
            return Rep(Outcome.Success, false);
        }, () => DateTime.UtcNow, a, b);
        m.RunNow(a.Id); m.RunNow(b.Id);
        WaitIdle(m);
        Assert.Equal(2, runs);
        Assert.Equal(1, max);
    }

    [Fact]
    public void RunnerCrashBecomesAFailedResult()
    {
        var job = new JobConfig { Name = "a", Folder = "x", Target = "t" };
        var m = Make((c, j, cb, ct) => throw new InvalidOperationException("boom"), () => DateTime.UtcNow, job);
        m.RunNow(job.Id);
        WaitIdle(m);
        Assert.Equal("Failed", m.Config.Jobs[0].LastOutcome);
    }
}

public class StorageTests : IDisposable
{
    private readonly string _dir = Path.Combine(Path.GetTempPath(), "kb-" + Guid.NewGuid().ToString("N"));
    public StorageTests() => Directory.CreateDirectory(_dir);
    public void Dispose() { try { Directory.Delete(_dir, true); } catch { } }

    [Fact]
    public void ConfigRoundTrip()
    {
        var store = new ConfigStore(Path.Combine(_dir, "c.json"));
        Assert.Empty(store.Load().Jobs);
        var cfg = new AppConfig { Server = "nas", Port = 9000, User = "u", Password = "p", DeviceId = "pc" };
        cfg.Jobs.Add(new JobConfig { Name = "Docs", Folder = @"C:\Docs", Target = "docs", Type = BackupType.Mirror, Schedule = ScheduleKind.EveryHours, EveryHours = 3 });
        store.Save(cfg);
        Assert.Contains("\"Mirror\"", File.ReadAllText(store.Path));
        var back = store.Load();
        Assert.Equal("nas", back.Server);
        Assert.Equal(BackupType.Mirror, back.Jobs[0].Type);
        Assert.Equal(3, back.Jobs[0].EveryHours);
        Assert.Equal("nas", back.Endpoint().Host);
    }

    [Fact]
    public void LogRotates()
    {
        var log = new FileLog(Path.Combine(_dir, "k.log"), maxBytes: 200, keep: 2);
        for (int i = 0; i < 30; i++) log.Write(LogLevel.Info, "line number " + i);
        Assert.True(File.Exists(log.Path));
        Assert.True(File.Exists(log.Path + ".1"));
        Assert.True(File.Exists(log.Path + ".2"));
        Assert.False(File.Exists(log.Path + ".3"));
        Assert.True(new FileInfo(log.Path).Length <= 260);
    }

    [Fact]
    public void FolderSourceScansFilesAndReadsThem()
    {
        var src = Path.Combine(_dir, "src");
        Directory.CreateDirectory(Path.Combine(src, "sub"));
        File.WriteAllText(Path.Combine(src, "a.txt"), "hello");
        File.WriteAllText(Path.Combine(src, "sub", "b.txt"), "world!");
        var s = new FolderSource(src);
        var scan = s.Scan(_ => { });
        Assert.Equal(new[] { "a.txt", "sub/b.txt" }, scan.Files.Select(f => f.Path).OrderBy(x => x));
        Assert.Equal(6, scan.Files.Single(f => f.Path == "sub/b.txt").Size);
        Assert.Empty(scan.UnreadableFolders);
        using (var r = new StreamReader(s.Open("sub/b.txt"))) Assert.Equal("world!", r.ReadToEnd());
        Assert.Equal(5, s.CurrentLength("a.txt"));
        Assert.Throws<IOException>(() => new FolderSource(Path.Combine(_dir, "missing")).Scan(_ => { }));
    }

    [Fact]
    public void FolderSourceReadsAFileOtherProgramsHaveOpenForWriting()
    {
        var f = Path.Combine(_dir, "open.dat");
        using var writer = new FileStream(f, FileMode.Create, FileAccess.Write, FileShare.ReadWrite);
        writer.Write(new byte[] { 1, 2, 3 });
        writer.Flush();
        using var r = new FolderSource(_dir).Open("open.dat");
        Assert.Equal(3, r.Length);
    }

    [Fact]
    public void RestoreSinkCommitsAtomicallySetsTimesAndTrashesExtras()
    {
        var root = Path.Combine(_dir, "restore");
        var sink = new FolderRestoreSink(root);
        using (var o = sink.OpenTemp("d/f.txt")) o.Write("data"u8);
        Assert.True(File.Exists(Path.Combine(root, "d", "f.txt.kbtmp")));
        long mod = new DateTimeOffset(2020, 5, 6, 7, 8, 9, TimeSpan.Zero).ToUnixTimeMilliseconds();
        sink.Commit("d/f.txt", mod - 1000, mod);
        var f = Path.Combine(root, "d", "f.txt");
        Assert.Equal("data", File.ReadAllText(f));
        Assert.False(File.Exists(f + ".kbtmp"));
        Assert.Equal(mod, new DateTimeOffset(File.GetLastWriteTimeUtc(f), TimeSpan.Zero).ToUnixTimeMilliseconds());

        // an old file is replaced
        using (var o = sink.OpenTemp("d/f.txt")) o.Write("new"u8);
        sink.Commit("d/f.txt", mod, mod);
        Assert.Equal("new", File.ReadAllText(f));

        File.WriteAllText(Path.Combine(root, "extra.txt"), "x");
        var existing = sink.ListExisting();
        Assert.Equal(new[] { "d/f.txt", "extra.txt" }, existing.Select(e => e.Path).OrderBy(p => p));
        sink.MoveToTrash("extra.txt");
        Assert.False(File.Exists(Path.Combine(root, "extra.txt")));
        Assert.DoesNotContain(sink.ListExisting(), e => e.Path.Contains(FolderRestoreSink.TrashDir));
        Assert.Single(Directory.GetFiles(Path.Combine(root, FolderRestoreSink.TrashDir), "extra.txt", SearchOption.AllDirectories));
    }

    [Fact]
    public void DiscardTempRemovesPartialFile()
    {
        var sink = new FolderRestoreSink(Path.Combine(_dir, "r2"));
        using (var o = sink.OpenTemp("x.bin")) o.WriteByte(1);
        sink.DiscardTemp("x.bin");
        Assert.False(File.Exists(Path.Combine(_dir, "r2", "x.bin.kbtmp")));
    }
}

public class ConnectionTests
{
    private sealed class Server : IDisposable
    {
        public readonly TcpListener Listener = new(IPAddress.Loopback, 0);
        public int Port => ((IPEndPoint)Listener.LocalEndpoint).Port;
        public Server(bool answerPings)
        {
            Listener.Start();
            new Thread(() =>
            {
                try
                {
                    using var c = Listener.AcceptTcpClient();
                    var s = c.GetStream();
                    var ch = new MessageChannel(s, s);
                    ch.Expect<Hello>();
                    ch.Send(new Hello(2, "fake"));
                    ch.Expect<Login>();
                    ch.Send(new LoginResult(true, null));
                    ch.Send(new Settings(SessionSettings.Defaults()));
                    while (true) { if (ch.Receive() is Ping && answerPings) ch.Send(new Pong()); }
                }
                catch (Exception) { }
            }) { IsBackground = true }.Start();
        }
        public void Dispose() => Listener.Stop();
    }

    private static ServerEndpoint Endpoint(int port) => new()
    {
        Host = "127.0.0.1", Port = port, User = "u", Password = "p", DeviceId = "d", PingIntervalMs = 50, ServerDeadMs = 500,
    };

    [Fact]
    public void SilentServerIsDeclaredDeadAndTheRunFailsCleanly()
    {
        using var srv = new Server(answerPings: false);
        var t0 = DateTime.UtcNow;
        using var c = ControlConnection.Open(Endpoint(srv.Port));
        var e = Assert.Throws<IOException>(() => c.Expect<TargetList>());
        Assert.Contains("silent", e.Message);
        Assert.True((DateTime.UtcNow - t0).TotalSeconds < 10);
        Assert.True(RunClassifier.IsRetryable(e));
    }

    [Fact]
    public void AnsweredPingsKeepTheConnectionAlive()
    {
        using var srv = new Server(answerPings: true);
        using var c = ControlConnection.Open(Endpoint(srv.Port));
        Thread.Sleep(1500); // three times the dead limit
        c.Send(new ListTargets()); // would throw if the connection had been dropped
    }

    [Fact]
    public void LoginFailureIsNotRetryable()
    {
        var l = new TcpListener(IPAddress.Loopback, 0);
        l.Start();
        new Thread(() =>
        {
            try
            {
                using var c = l.AcceptTcpClient();
                var s = c.GetStream();
                var ch = new MessageChannel(s, s);
                ch.Expect<Hello>(); ch.Send(new Hello(2, "fake"));
                ch.Expect<Login>(); ch.Send(new LoginResult(false, "invalid user"));
                Thread.Sleep(200);
            }
            catch (Exception) { }
        }) { IsBackground = true }.Start();
        var e = Assert.Throws<LoginFailedException>(() => ControlConnection.Open(Endpoint(((IPEndPoint)l.LocalEndpoint).Port)));
        Assert.False(RunClassifier.IsRetryable(e));
        l.Stop();
    }

    [Fact]
    public void VersionMismatchIsRejected()
    {
        var l = new TcpListener(IPAddress.Loopback, 0);
        l.Start();
        new Thread(() =>
        {
            try
            {
                using var c = l.AcceptTcpClient();
                var s = c.GetStream();
                var ch = new MessageChannel(s, s);
                ch.Expect<Hello>(); ch.Send(new Hello(1, "old"));
                Thread.Sleep(200);
            }
            catch (Exception) { }
        }) { IsBackground = true }.Start();
        Assert.Throws<ProtocolException>(() => ControlConnection.Open(Endpoint(((IPEndPoint)l.LocalEndpoint).Port)));
        l.Stop();
    }

    [Fact]
    public void UnreachableServerIsRetryable()
    {
        var l = new TcpListener(IPAddress.Loopback, 0);
        l.Start();
        int port = ((IPEndPoint)l.LocalEndpoint).Port;
        l.Stop();
        var e = Assert.ThrowsAny<Exception>(() => ControlConnection.Open(Endpoint(port)));
        Assert.True(RunClassifier.IsRetryable(e), e.GetType().Name);
    }

    [Fact]
    public void TargetInUseIsRetryableOtherRefusalsAreNot()
    {
        Assert.True(RunClassifier.IsRetryable(new TargetRefusedException("cannot select target: target is in use by another session (x)")));
        Assert.False(RunClassifier.IsRetryable(new TargetRefusedException("cannot select target: target is mirrored by device pc-1")));
        Assert.False(RunClassifier.IsRetryable(new TargetRefusedException("cannot select target: unknown target 'x'")));
    }
}
