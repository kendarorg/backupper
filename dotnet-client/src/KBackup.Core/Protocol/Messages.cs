namespace KBackup.Core.Protocol;

public abstract record Message
{
    public abstract MessageType Type { get; }
    public abstract void Write(WireWriter o);

    public static Message Read(MessageType t, byte[] buf, int off)
    {
        var i = new WireReader(buf, off);
        switch (t)
        {
            case MessageType.Hello: return new Hello(i.Int(), i.String());
            case MessageType.Error: return new ErrorMessage(i.String() ?? "", i.String());
            case MessageType.Login: return new Login(i.String(), i.String(), i.String());
            case MessageType.LoginResult: return new LoginResult(i.Bool(), i.String());
            case MessageType.Settings:
            {
                var ex = i.Strings();
                int par = i.Int();
                string comp = i.String() ?? "", enc = i.String() ?? "";
                bool y = i.Bool(), m = i.Bool(), d = i.Bool();
                int pct = i.Int(), min = i.Int(), to = i.Int();
                string tz = i.String() ?? "UTC";
                if (!y && !m && !d) throw new ProtocolException("invalid date grouping");
                return new Settings(new SessionSettings(ex.Where(s => s != null).Select(s => s!).ToList(), par, comp, enc, new DateGrouping(y, m, d), pct, min, to, tz));
            }
            case MessageType.ListTargets: return new ListTargets();
            case MessageType.TargetList:
            {
                int n = i.Count();
                var l = new List<TargetInfo>(n);
                for (int k = 0; k < n; k++)
                {
                    var name = i.String(); var desc = i.String();
                    if (string.IsNullOrEmpty(name)) throw new ProtocolException("bad target");
                    l.Add(new TargetInfo(name, desc));
                }
                return new TargetList(l);
            }
            case MessageType.SelectTarget: return ReadSelect(buf, off);
            case MessageType.TargetSelected: return new TargetSelected(i.Bool(), i.String(), i.Bytes(), i.Bool());
            case MessageType.InventoryRequest: return new InventoryRequest();
            case MessageType.InventoryChunk:
            {
                int n = i.Count();
                var l = new List<FileEntry>(n);
                for (int k = 0; k < n; k++) l.Add(i.Entry());
                return new InventoryChunk(l, i.Bool());
            }
            case MessageType.PlanChunk:
            {
                int n = i.Count();
                var l = new List<UpdateItem>(n);
                for (int k = 0; k < n; k++)
                {
                    var p = i.String() ?? "";
                    int a = i.Int();
                    if (a < 0 || a > 3) throw new ProtocolException("unknown action id " + a);
                    l.Add(new UpdateItem(p, (UpdateAction)a, i.Long(), i.Long(), i.Long()));
                }
                var del = i.Strings().Select(s => s ?? "").ToList();
                bool last = i.Bool();
                return new PlanChunk(l, del, last, i.Bool());
            }
            case MessageType.PlanAck: return new PlanAck(i.Bool(), i.String());
            case MessageType.Cancel: return new Cancel();
            case MessageType.Cancelled: return new Cancelled(i.String());
            case MessageType.Finish:
            {
                int oc = i.Int();
                if (oc < 0 || oc > 3) throw new ProtocolException("unknown outcome id " + oc);
                long st = i.Long(), en = i.Long();
                int up = i.Int(), ov = i.Int(), co = i.Int(), sk = i.Int(), de = i.Int(), fa = i.Int();
                long by = i.Long();
                var msg = i.String();
                return new Finish(new RunSummary((Outcome)oc, st, en, up, ov, co, sk, de, fa, by, msg, i.Bool()));
            }
            case MessageType.FinishAck: return new FinishAck();
            case MessageType.Ping: return new Ping();
            case MessageType.Pong: return new Pong();
            case MessageType.WorkerHello: return new WorkerHello(i.Bytes());
            case MessageType.WorkerReady: return new WorkerReady(i.Bool(), i.String());
            case MessageType.FileBegin: return new FileBegin(i.String() ?? "", i.Long(), i.Int(), i.Long(), i.Long());
            case MessageType.FileBlock: return new FileBlock(i.Int(), i.Long(), i.Bytes());
            case MessageType.FileEnd: return new FileEnd(i.Long());
            case MessageType.FileAbort: return new FileAbort(i.String());
            case MessageType.FileResult: return new FileResult(i.Bool(), i.String());
            case MessageType.DownloadRequest: return new DownloadRequest(i.String() ?? "");
            default: throw new ProtocolException("unhandled type " + t);
        }
    }

    /// <summary>Decodes the mode/type ids of SelectTarget (needs the reader, so kept out of the switch).</summary>
    internal static SelectTarget ReadSelect(byte[] buf, int off)
    {
        var i = new WireReader(buf, off);
        string name = i.String() ?? "";
        int m = i.Int(), t = i.Int();
        if (m < 0 || m > 1) throw new ProtocolException("unknown session mode id " + m);
        if (t < 0 || t > 2) throw new ProtocolException("unknown backup type id " + t);
        return new SelectTarget(name, (SessionMode)m, (BackupType)t);
    }
}

public sealed record Hello(int Version, string? Software) : Message
{
    public override MessageType Type => MessageType.Hello;
    public override void Write(WireWriter o) => o.Int(Version).String(Software);
}
public sealed record ErrorMessage(string Code, string? Message) : Message
{
    public override MessageType Type => MessageType.Error;
    public override void Write(WireWriter o) => o.String(Code).String(Message);
}
public sealed record Login(string? User, string? Password, string? DeviceId) : Message
{
    public override MessageType Type => MessageType.Login;
    public override void Write(WireWriter o) => o.String(User).String(Password).String(DeviceId);
}
public sealed record LoginResult(bool Ok, string? Message) : Message
{
    public override MessageType Type => MessageType.LoginResult;
    public override void Write(WireWriter o) => o.Bool(Ok).String(Message);
}
public sealed record Settings(SessionSettings Value) : Message
{
    public override MessageType Type => MessageType.Settings;
    public override void Write(WireWriter o)
    {
        var s = Value;
        o.Strings(s.ExcludePatterns.ToList()).Int(s.Parallelism).String(s.Compression).String(s.Encryption)
            .Bool(s.DateGrouping.Year).Bool(s.DateGrouping.Month).Bool(s.DateGrouping.Day)
            .Int(s.MirrorGuardPercent).Int(s.MirrorGuardMinFiles).Int(s.InactivityTimeoutSec).String(s.Timezone);
    }
}
public sealed record ListTargets : Message
{
    public override MessageType Type => MessageType.ListTargets;
    public override void Write(WireWriter o) { }
}
public sealed record TargetList(IReadOnlyList<TargetInfo> Targets) : Message
{
    public override MessageType Type => MessageType.TargetList;
    public override void Write(WireWriter o)
    {
        o.Int(Targets.Count);
        foreach (var t in Targets) o.String(t.Name).String(t.Description);
    }
}
public sealed record SelectTarget(string TargetName, SessionMode Mode, BackupType BackupType) : Message
{
    public override MessageType Type => MessageType.SelectTarget;
    public override void Write(WireWriter o) => o.String(TargetName).Int((int)Mode).Int((int)BackupType);
}
public sealed record TargetSelected(bool Ok, string? Message, byte[]? Token, bool DryRun) : Message
{
    public override MessageType Type => MessageType.TargetSelected;
    public override void Write(WireWriter o) => o.Bool(Ok).String(Message).Bytes(Token ?? Array.Empty<byte>()).Bool(DryRun);
}
public sealed record InventoryRequest : Message
{
    public override MessageType Type => MessageType.InventoryRequest;
    public override void Write(WireWriter o) { }
}
public sealed record InventoryChunk(IReadOnlyList<FileEntry> Entries, bool Last) : Message
{
    public override MessageType Type => MessageType.InventoryChunk;
    public override void Write(WireWriter o)
    {
        o.Int(Entries.Count);
        foreach (var e in Entries) o.String(e.Path).String(e.SourcePath).Long(e.Size).Long(e.CreatedMs).Long(e.ModifiedMs);
        o.Bool(Last);
    }
}
public sealed record PlanChunk(IReadOnlyList<UpdateItem> Items, IReadOnlyList<string> Deletions, bool Last, bool ForceDeletions) : Message
{
    public override MessageType Type => MessageType.PlanChunk;
    public override void Write(WireWriter o)
    {
        o.Int(Items.Count);
        foreach (var i in Items) o.String(i.Path).Int((int)i.Action).Long(i.Size).Long(i.CreatedMs).Long(i.ModifiedMs);
        o.Strings(Deletions).Bool(Last).Bool(ForceDeletions);
    }
}
public sealed record PlanAck(bool Ok, string? Message) : Message
{
    public override MessageType Type => MessageType.PlanAck;
    public override void Write(WireWriter o) => o.Bool(Ok).String(Message);
}
public sealed record Cancel : Message
{
    public override MessageType Type => MessageType.Cancel;
    public override void Write(WireWriter o) { }
}
public sealed record Cancelled(string? Reason) : Message
{
    public override MessageType Type => MessageType.Cancelled;
    public override void Write(WireWriter o) => o.String(Reason);
}
public sealed record Finish(RunSummary Summary) : Message
{
    public override MessageType Type => MessageType.Finish;
    public override void Write(WireWriter o)
    {
        var s = Summary;
        o.Int((int)s.Outcome).Long(s.StartMs).Long(s.EndMs).Int(s.Uploaded).Int(s.Overwritten).Int(s.Conflicts).Int(s.Skipped)
            .Int(s.Deleted).Int(s.Failed).Long(s.Bytes).String(s.Message).Bool(s.DryRun);
    }
}
public sealed record FinishAck : Message
{
    public override MessageType Type => MessageType.FinishAck;
    public override void Write(WireWriter o) { }
}
public sealed record Ping : Message
{
    public override MessageType Type => MessageType.Ping;
    public override void Write(WireWriter o) { }
}
public sealed record Pong : Message
{
    public override MessageType Type => MessageType.Pong;
    public override void Write(WireWriter o) { }
}
public sealed record WorkerHello(byte[] Token) : Message
{
    public override MessageType Type => MessageType.WorkerHello;
    public override void Write(WireWriter o) => o.Bytes(Token);
}
public sealed record WorkerReady(bool Ok, string? Message) : Message
{
    public override MessageType Type => MessageType.WorkerReady;
    public override void Write(WireWriter o) => o.Bool(Ok).String(Message);
}
public sealed record FileBegin(string Path, long Size, int BlockCount, long CreatedMs, long ModifiedMs) : Message
{
    public override MessageType Type => MessageType.FileBegin;
    public override void Write(WireWriter o) => o.String(Path).Long(Size).Int(BlockCount).Long(CreatedMs).Long(ModifiedMs);
}
public sealed record FileBlock(int Index, long Crc32, byte[] Data) : Message
{
    public override MessageType Type => MessageType.FileBlock;
    public override void Write(WireWriter o) => o.Int(Index).Long(Crc32).Bytes(Data);
}
public sealed record FileEnd(long Crc32) : Message
{
    public override MessageType Type => MessageType.FileEnd;
    public override void Write(WireWriter o) => o.Long(Crc32);
}
public sealed record FileAbort(string? Reason) : Message
{
    public override MessageType Type => MessageType.FileAbort;
    public override void Write(WireWriter o) => o.String(Reason);
}
public sealed record FileResult(bool Ok, string? Message) : Message
{
    public override MessageType Type => MessageType.FileResult;
    public override void Write(WireWriter o) => o.Bool(Ok).String(Message);
}
public sealed record DownloadRequest(string Path) : Message
{
    public override MessageType Type => MessageType.DownloadRequest;
    public override void Write(WireWriter o) => o.String(Path);
}
