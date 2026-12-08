using System.Collections.Concurrent;
using System.Net.Sockets;

namespace KBackup.Core.Protocol;

public sealed class ServerEndpoint
{
    public string Host = "localhost";
    public int Port = Proto.DefaultPort;
    public string User = "";
    public string Password = "";
    public string DeviceId = "";
    public string Software = "kbackup-dotnet";
    public int ConnectTimeoutMs = 15_000;
    public int WorkerReadTimeoutMs = 5 * 60_000;
    /// <summary>Ping interval on the control connection.</summary>
    public int PingIntervalMs = 30_000;
    /// <summary>The server is dead when nothing at all arrived on the control connection for this long.</summary>
    public int ServerDeadMs = 3 * 60_000;
}

/// <summary>
/// Control connection: Hello, Login, Settings, target selection, inventory, plan, finish. A reader thread queues incoming
/// messages (Pong is swallowed) and records when anything last arrived; a timer pings every 30 s and declares the server dead
/// after 3 minutes of silence.
/// </summary>
public sealed class ControlConnection : IDisposable
{
    private static readonly object Eof = new();
    private readonly MessageChannel _ch;
    private readonly BlockingCollection<object> _queue = new();
    private readonly Timer _pinger;
    private readonly int _deadMs;
    private long _lastReceivedTicks = Environment.TickCount64;
    private volatile Exception? _readerFailure;
    private volatile bool _disposed;

    public SessionSettings Settings { get; private set; } = SessionSettings.Defaults();
    public byte[] Token { get; private set; } = Array.Empty<byte>();
    public bool DryRun { get; private set; }

    private ControlConnection(MessageChannel ch, int pingMs, int deadMs)
    {
        _ch = ch;
        _deadMs = deadMs;
        new Thread(ReadLoop) { IsBackground = true, Name = "kbackup-control-reader" }.Start();
        _pinger = new Timer(_ => Tick(), null, pingMs, pingMs);
    }

    internal static (MessageChannel Channel, TcpClient Client) Connect(ServerEndpoint cfg, int readTimeoutMs)
    {
        var client = new TcpClient { NoDelay = true };
        try
        {
            var connect = client.ConnectAsync(cfg.Host, cfg.Port);
            if (!connect.Wait(cfg.ConnectTimeoutMs)) throw new IOException($"cannot connect to {cfg.Host}:{cfg.Port}: timeout");
            client.ReceiveTimeout = readTimeoutMs;
            var stream = client.GetStream();
            var ch = new MessageChannel(stream, stream, client);
            ch.Send(new Hello(Proto.Version, cfg.Software));
            var h = ch.Expect<Hello>();
            if (h.Version != Proto.Version) throw new ProtocolException($"protocol version mismatch: server {h.Version}, client {Proto.Version}");
            return (ch, client);
        }
        catch (AggregateException e) { client.Dispose(); throw new IOException($"cannot connect to {cfg.Host}:{cfg.Port}: {e.GetBaseException().Message}", e.GetBaseException()); }
        catch { client.Dispose(); throw; }
    }

    public static ControlConnection Open(ServerEndpoint cfg)
    {
        var (ch, _) = Connect(cfg, 0);
        try
        {
            ch.Send(new Login(cfg.User, cfg.Password, cfg.DeviceId));
            var r = ch.Expect<LoginResult>();
            if (!r.Ok) throw new LoginFailedException("login failed: " + r.Message);
            var s = ch.Expect<Settings>();
            return new ControlConnection(ch, cfg.PingIntervalMs, cfg.ServerDeadMs) { Settings = s.Value };
        }
        catch { ch.Dispose(); throw; }
    }

    private void ReadLoop()
    {
        try
        {
            while (true)
            {
                var m = _ch.Receive();
                Interlocked.Exchange(ref _lastReceivedTicks, Environment.TickCount64);
                if (m is Pong) continue;
                _queue.Add(m);
            }
        }
        catch (Exception e)
        {
            _readerFailure ??= e;
            if (!_queue.IsAddingCompleted) try { _queue.Add(Eof); } catch (InvalidOperationException) { }
        }
    }

    private void Tick()
    {
        if (_disposed) return;
        if (Environment.TickCount64 - Interlocked.Read(ref _lastReceivedTicks) > _deadMs)
        {
            _readerFailure = new IOException($"server silent for {_deadMs / 1000}s, assuming it is dead");
            _ch.Dispose(); // the reader fails and wakes up whoever waits for a message
            return;
        }
        try { _ch.Send(new Ping()); } catch { /* the reader notices a broken connection */ }
    }

    public void Send(Message m) => _ch.Send(m);

    public T Expect<T>() where T : Message
    {
        var o = _queue.Take();
        if (ReferenceEquals(o, Eof))
        {
            _queue.Add(Eof);
            throw new IOException("control connection closed" + (_readerFailure != null ? ": " + _readerFailure.Message : ""));
        }
        return MessageChannel.Cast<T>((Message)o);
    }

    public List<TargetInfo> ListTargets()
    {
        Send(new ListTargets());
        return Expect<TargetList>().Targets.ToList();
    }

    public void SelectTarget(string name, SessionMode mode, BackupType type)
    {
        Send(new SelectTarget(name, mode, type));
        var r = Expect<TargetSelected>();
        if (!r.Ok) throw new TargetRefusedException("cannot select target: " + r.Message);
        Token = r.Token ?? Array.Empty<byte>();
        DryRun = r.DryRun;
    }

    public List<FileEntry> Inventory()
    {
        Send(new InventoryRequest());
        var all = new List<FileEntry>();
        while (true)
        {
            var c = Expect<InventoryChunk>();
            all.AddRange(c.Entries);
            if (c.Last) return all;
        }
    }

    public void SendPlan(IReadOnlyList<UpdateItem> items, IReadOnlyList<string> deletions, bool force)
    {
        int n = Proto.ChunkItems, i = 0, d = 0;
        do
        {
            var ci = items.Skip(i).Take(n).ToList();
            var cd = deletions.Skip(d).Take(n).ToList();
            i += ci.Count; d += cd.Count;
            bool last = i >= items.Count && d >= deletions.Count;
            Send(new PlanChunk(ci, cd, last, force));
        } while (i < items.Count || d < deletions.Count);
        var a = Expect<PlanAck>();
        if (!a.Ok) throw new ProtocolException("server rejected plan: " + a.Message);
    }

    public void SendCancel() { try { _ch.Send(new Cancel()); } catch { /* best effort */ } }

    public void Finish(RunSummary s)
    {
        try { Send(new Finish(s)); Expect<FinishAck>(); } catch (IOException) { /* ignored */ }
    }

    public void Dispose()
    {
        _disposed = true;
        _pinger.Dispose();
        _ch.Dispose();
        _queue.CompleteAdding();
    }
}

public sealed class LoginFailedException : ProtocolException { public LoginFailedException(string m) : base(m) { } }
/// <summary>The server refused SelectTarget (e.g. "target is in use by another session").</summary>
public sealed class TargetRefusedException : ProtocolException
{
    public TargetRefusedException(string m) : base(m) { }
    public bool InUse => Message.Contains("in use", StringComparison.OrdinalIgnoreCase);
}

/// <summary>Worker connection: Hello + WorkerHello(token), then one file at a time (upload or download).</summary>
public sealed class WorkerConnection : IDisposable
{
    public MessageChannel Channel { get; }
    private WorkerConnection(MessageChannel ch) { Channel = ch; }

    public static WorkerConnection Open(ServerEndpoint cfg, byte[] token)
    {
        var (ch, _) = ControlConnection.Connect(cfg, cfg.WorkerReadTimeoutMs);
        try
        {
            ch.Send(new WorkerHello(token));
            var r = ch.Expect<WorkerReady>();
            if (!r.Ok) throw new ProtocolException("worker rejected: " + r.Message);
            return new WorkerConnection(ch);
        }
        catch { ch.Dispose(); throw; }
    }

    public void Dispose() => Channel.Dispose();
}
