using KBackup.Core.Protocol;

namespace KBackup.Tests;

/// <summary>Frames in java-frames.txt were produced by the Java MessageChannel (compression off); ours must match byte for byte.</summary>
public class ProtocolTests
{
    private static readonly byte[] Token = Enumerable.Range(0, 16).Select(i => (byte)(i * 7 + 1)).ToArray();

    private static Dictionary<string, string> Golden() =>
        File.ReadAllLines("java-frames.txt").Where(l => l.Contains('=')).ToDictionary(l => l[..l.IndexOf('=')], l => l[(l.IndexOf('=') + 1)..].Trim());

    private static Dictionary<string, Message> Samples()
    {
        var ss = new SessionSettings(new[] { "*.tmp", "Thumbs.db" }, 4, "zip", "plain", new DateGrouping(true, true, false), 30, 50, 900, "Europe/Rome");
        return new()
        {
            ["hello"] = new Hello(2, "kbackup-client"),
            ["error"] = new ErrorMessage("VERSION", null),
            ["login"] = new Login("alice", "pässword", "dev-1"),
            ["loginResult"] = new LoginResult(false, "nope"),
            ["settings"] = new Settings(ss),
            ["listTargets"] = new ListTargets(),
            ["targetList"] = new TargetList(new[] { new TargetInfo("images", "Pics"), new TargetInfo("docs", "") }),
            ["selectTarget"] = new SelectTarget("images", SessionMode.Restore, BackupType.DateOrdered),
            ["targetSelected"] = new TargetSelected(true, null, Token, true),
            ["inventoryRequest"] = new InventoryRequest(),
            ["inventoryChunk"] = new InventoryChunk(new[]
            {
                new FileEntry("2026/11/05/a.jpg", "DCIM/a.jpg", 123456789012L, 1700000000000L, 1700000001234L),
                new FileEntry("b.txt", null, 0, -1, 5),
            }, true),
            ["planChunk"] = new PlanChunk(new[]
            {
                new UpdateItem("x/y.txt", UpdateAction.Overwrite, 42, 1000, 2000),
                new UpdateItem("é.txt", UpdateAction.Conflict, 1, 2, 3),
            }, new[] { "old/gone.txt" }, false, true),
            ["planAck"] = new PlanAck(true, null),
            ["cancel"] = new Cancel(),
            ["cancelled"] = new Cancelled("admin"),
            ["finish"] = new Finish(new RunSummary(Outcome.Partial, 1000, 2000, 1, 2, 3, 4, 5, 6, 7000000000L, "msg", true)),
            ["finishAck"] = new FinishAck(),
            ["ping"] = new Ping(),
            ["pong"] = new Pong(),
            ["workerHello"] = new WorkerHello(Token),
            ["workerReady"] = new WorkerReady(true, null),
            ["fileBegin"] = new FileBegin("a/b.bin", 250000, 3, 1111, 2222),
            ["fileBlock"] = new FileBlock(2, 0xDEADBEEFL, new byte[] { 1, 2, 3, 4, 5 }),
            ["fileEnd"] = new FileEnd(0xCAFEBABEL),
            ["fileAbort"] = new FileAbort("shrank"),
            ["fileResult"] = new FileResult(true, "stored"),
            ["downloadRequest"] = new DownloadRequest("d/e.txt"),
        };
    }

    private static string Encode(Message m)
    {
        var ms = new MemoryStream();
        new MessageChannel(Stream.Null, ms).Send(m);
        return Convert.ToHexString(ms.ToArray()).ToLowerInvariant();
    }

    private static Message Decode(string hex) =>
        new MessageChannel(new MemoryStream(Convert.FromHexString(hex)), Stream.Null).Receive();

    [Fact]
    public void EverySampleHasAGoldenFrame() =>
        Assert.Equal(Golden().Keys.Where(k => k != "zipInventory").OrderBy(x => x), Samples().Keys.OrderBy(x => x));

    [Fact]
    public void EncodingMatchesJavaByteForByte()
    {
        var golden = Golden();
        foreach (var (name, msg) in Samples()) Assert.True(golden[name] == Encode(msg), $"{name}: expected {golden[name]} but was {Encode(msg)}");
    }

    [Fact]
    public void DecodingJavaFramesAndReEncodingGivesTheSameBytes()
    {
        foreach (var (name, hex) in Golden().Where(g => g.Key != "zipInventory"))
        {
            var m = Decode(hex);
            Assert.Equal(Samples()[name].Type, m.Type);
            Assert.True(hex == Encode(m), name);
        }
    }

    [Fact]
    public void DecodedFieldsAreRight()
    {
        var inv = (InventoryChunk)Decode(Golden()["inventoryChunk"]);
        Assert.True(inv.Last);
        Assert.Equal(new FileEntry("2026/11/05/a.jpg", "DCIM/a.jpg", 123456789012L, 1700000000000L, 1700000001234L), inv.Entries[0]);
        Assert.Null(inv.Entries[1].SourcePath);
        Assert.Equal("b.txt", inv.Entries[1].RestorePath);
        var s = ((Settings)Decode(Golden()["settings"])).Value;
        Assert.Equal(new[] { "*.tmp", "Thumbs.db" }, s.ExcludePatterns);
        Assert.Equal(new DateGrouping(true, true, false), s.DateGrouping);
        Assert.Equal("Europe/Rome", s.Timezone);
        var login = (Login)Decode(Golden()["login"]);
        Assert.Equal("pässword", login.Password);
        var ts = (TargetSelected)Decode(Golden()["targetSelected"]);
        Assert.Equal(Token, ts.Token);
        Assert.True(ts.DryRun);
        Assert.Equal("", ((TargetList)Decode(Golden()["targetList"])).Targets[1].Description); // Java turns a null description into ""
        var fin = ((Finish)Decode(Golden()["finish"])).Summary;
        Assert.Equal(7000000000L, fin.Bytes);
        Assert.Equal(Outcome.Partial, fin.Outcome);
    }

    [Fact]
    public void ZlibFrameFromJavaIsAccepted()
    {
        var m = (InventoryChunk)Decode(Golden()["zipInventory"]);
        Assert.Equal(300, m.Entries.Count);
        Assert.Equal("some/folder/file-299.txt", m.Entries[299].Path);
        Assert.Equal(10 + 299, m.Entries[299].Size);
    }

    [Fact]
    public void SendingNeverCompresses()
    {
        var ms = new MemoryStream();
        new MessageChannel(Stream.Null, ms).Send(new FileBlock(0, 1, new byte[50_000]));
        Assert.Equal(0, ms.ToArray()[4]);
        Assert.True(ms.Length > 50_000);
    }

    [Fact]
    public void BadFramesAreRejected()
    {
        Assert.Throws<ProtocolException>(() => new MessageChannel(new MemoryStream(new byte[] { 0, 0, 0, 1, 0 }), Stream.Null).Receive());
        Assert.Throws<ProtocolException>(() => new MessageChannel(new MemoryStream(new byte[] { 0x7f, 0, 0, 0, 0, 1 }), Stream.Null).Receive());
        Assert.Throws<ProtocolException>(() => new MessageChannel(new MemoryStream(new byte[] { 0, 0, 0, 2, 9, 1 }), Stream.Null).Receive()); // compression 9
        Assert.Throws<ProtocolException>(() => new MessageChannel(new MemoryStream(new byte[] { 0, 0, 0, 2, 0, 99 }), Stream.Null).Receive()); // type 99
        Assert.Throws<EndOfStreamException>(() => new MessageChannel(new MemoryStream(new byte[] { 0, 0, 0, 9, 0, 1 }), Stream.Null).Receive());
    }

    [Fact]
    public void Crc32MatchesTheStandardCheckValue()
    {
        Assert.Equal(0xCBF43926L, Crc32.Of("123456789"u8.ToArray()));
        var c = new Crc32();
        c.Update("1234"u8.ToArray(), 0, 4);
        c.Update("56789"u8.ToArray(), 0, 5);
        Assert.Equal(0xCBF43926L, c.Value);
        Assert.Equal(0L, new Crc32().Value);
    }

    [Fact]
    public void ErrorAndCancelledBecomeExceptions()
    {
        Assert.Throws<RemoteException>(() => MessageChannel.Cast<PlanAck>(new ErrorMessage("X", "y")));
        Assert.Throws<SessionAbortedException>(() => MessageChannel.Cast<PlanAck>(new Cancelled("admin")));
        Assert.Throws<ProtocolException>(() => MessageChannel.Cast<PlanAck>(new Pong()));
    }
}
