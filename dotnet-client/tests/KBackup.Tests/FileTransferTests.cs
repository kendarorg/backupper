using KBackup.Core.Protocol;

namespace KBackup.Tests;

public class FileTransferTests
{
    private static (MemoryStream Wire, MessageChannel Sender) NewWire()
    {
        var ms = new MemoryStream();
        return (ms, new MessageChannel(Stream.Null, ms));
    }

    private static MessageChannel Reader(MemoryStream wire) => new(new MemoryStream(wire.ToArray()), Stream.Null);

    private static byte[] Data(int n) { var d = new byte[n]; new Random(7).NextBytes(d); return d; }

    [Theory]
    [InlineData(0)]
    [InlineData(1)]
    [InlineData(Proto.BlockSize)]
    [InlineData(Proto.BlockSize + 1)]
    [InlineData(3 * Proto.BlockSize + 17)]
    public void RoundTrip(int size)
    {
        var data = Data(size);
        var (wire, sender) = NewWire();
        FileTransfer.Send(sender, "a/b.bin", size, 1, 2, new MemoryStream(data));
        var r = Reader(wire);
        var begin = r.Expect<FileBegin>();
        Assert.Equal(Proto.BlockCount(size), begin.BlockCount);
        var o = new MemoryStream();
        var res = FileTransfer.Receive(r, begin, o);
        Assert.True(res.Ok, res.Error);
        Assert.Equal(data, o.ToArray());
        Assert.Equal(Crc32.Of(data), res.Crc32);
    }

    [Fact]
    public void BlocksAreAtMost100KB()
    {
        var (wire, sender) = NewWire();
        FileTransfer.Send(sender, "x", 250_000, 0, 0, new MemoryStream(Data(250_000)));
        var r = Reader(wire);
        r.Expect<FileBegin>();
        Assert.Equal(Proto.BlockSize, r.Expect<FileBlock>().Data.Length);
        Assert.Equal(Proto.BlockSize, r.Expect<FileBlock>().Data.Length);
        Assert.Equal(250_000 - 2 * Proto.BlockSize, r.Expect<FileBlock>().Data.Length);
        r.Expect<FileEnd>();
    }

    [Fact]
    public void FileThatShrinksIsAborted()
    {
        var (wire, sender) = NewWire();
        Assert.Throws<FileChangedException>(() => FileTransfer.Send(sender, "x", 1000, 0, 0, new MemoryStream(Data(500))));
        var r = Reader(wire);
        r.Expect<FileBegin>();
        Assert.IsType<FileAbort>(r.Receive());
    }

    [Fact]
    public void FileWhoseLengthChangedWhileReadingIsAbortedInsteadOfEnded()
    {
        var (wire, sender) = NewWire();
        Assert.Throws<FileChangedException>(() => FileTransfer.Send(sender, "x", 1000, 0, 0, new MemoryStream(Data(2000)), currentLength: () => 2000));
        var r = Reader(wire);
        r.Expect<FileBegin>();
        r.Expect<FileBlock>();
        Assert.IsType<FileAbort>(r.Receive());
    }

    [Fact]
    public void CancelSendsAbort()
    {
        var (wire, sender) = NewWire();
        Assert.Throws<CancelledException>(() => FileTransfer.Send(sender, "x", 10, 0, 0, new MemoryStream(Data(10)), () => true));
        var r = Reader(wire);
        r.Expect<FileBegin>();
        Assert.IsType<FileAbort>(r.Receive());
    }

    [Fact]
    public void CorruptBlockIsReportedAndStreamIsDrainedToFileEnd()
    {
        var (wire, sender) = NewWire();
        FileTransfer.Send(sender, "x", 250_000, 0, 0, new MemoryStream(Data(250_000)));
        sender.Send(new Pong()); // marks the position after the transfer
        var r = Reader(wire);
        var begin = r.Expect<FileBegin>();
        // rebuild the stream with a wrong CRC on block 0
        var bad = new MemoryStream();
        var w = new MessageChannel(Stream.Null, bad);
        w.Send(begin);
        var b0 = r.Expect<FileBlock>();
        w.Send(b0 with { Crc32 = b0.Crc32 ^ 1 });
        w.Send(r.Expect<FileBlock>());
        w.Send(r.Expect<FileBlock>());
        w.Send(r.Expect<FileEnd>());
        w.Send(new Pong());
        var rd = new MessageChannel(new MemoryStream(bad.ToArray()), Stream.Null);
        var res = FileTransfer.Receive(rd, rd.Expect<FileBegin>(), Stream.Null);
        Assert.False(res.Ok);
        Assert.Contains("CRC", res.Error);
        Assert.IsType<Pong>(rd.Receive()); // the channel is positioned right after FileEnd
    }

    [Fact]
    public void WholeFileCrcMismatchIsDetected()
    {
        var (wire, sender) = NewWire();
        sender.Send(new FileBegin("x", 3, 1, 0, 0));
        sender.Send(new FileBlock(0, Crc32.Of(new byte[] { 1, 2, 3 }), new byte[] { 1, 2, 3 }));
        sender.Send(new FileEnd(12345));
        var r = Reader(wire);
        var res = FileTransfer.Receive(r, r.Expect<FileBegin>(), Stream.Null);
        Assert.False(res.Ok);
        Assert.Contains("file CRC", res.Error);
    }

    [Fact]
    public void AbortByTheSenderIsAnErrorResult()
    {
        var (wire, sender) = NewWire();
        sender.Send(new FileBegin("x", 3, 1, 0, 0));
        sender.Send(new FileAbort("disk"));
        var r = Reader(wire);
        var res = FileTransfer.Receive(r, r.Expect<FileBegin>(), Stream.Null);
        Assert.False(res.Ok);
        Assert.Contains("disk", res.Error);
    }

    [Fact]
    public void ErrorDuringReceiveThrows()
    {
        var (wire, sender) = NewWire();
        sender.Send(new FileBegin("x", 3, 1, 0, 0));
        sender.Send(new ErrorMessage("NOT_FOUND", "x"));
        var r = Reader(wire);
        Assert.Throws<RemoteException>(() => FileTransfer.Receive(r, r.Expect<FileBegin>(), Stream.Null));
    }
}
