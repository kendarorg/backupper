using System.Buffers.Binary;
using System.IO.Compression;

namespace KBackup.Core.Protocol;

/// <summary>
/// Framed transport: int bodyLength + body(byte compressionId, byte type, payload). Always sends uncompressed (id 0);
/// receives id 0 and id 1 (zlib stream, as java.util.zip.Deflater). One reader and one writer thread may share a channel.
/// </summary>
public sealed class MessageChannel : IDisposable
{
    private readonly Stream _in, _out;
    private readonly IDisposable? _closer;
    private readonly object _sendLock = new(), _recvLock = new();
    private volatile bool _closed;

    public MessageChannel(Stream input, Stream output, IDisposable? closer = null)
    {
        _in = input; _out = output; _closer = closer;
    }

    public bool IsClosed => _closed;

    public void Send(Message m)
    {
        var w = new WireWriter();
        m.Write(w);
        var payload = w.ToArray();
        if (payload.Length + 2 > Proto.MaxFrame) throw new ProtocolException("message too large: " + (payload.Length + 2));
        var frame = new byte[4 + 2 + payload.Length];
        BinaryPrimitives.WriteInt32BigEndian(frame, payload.Length + 2);
        frame[4] = 0;
        frame[5] = (byte)m.Type;
        Buffer.BlockCopy(payload, 0, frame, 6, payload.Length);
        lock (_sendLock)
        {
            _out.Write(frame, 0, frame.Length);
            _out.Flush();
        }
    }

    public Message Receive()
    {
        byte[] body;
        lock (_recvLock)
        {
            var lenBuf = new byte[4];
            ReadFully(lenBuf, 4);
            int len = BinaryPrimitives.ReadInt32BigEndian(lenBuf);
            if (len < 2 || len > Proto.MaxFrame) throw new ProtocolException("bad frame length " + len);
            body = new byte[len];
            ReadFully(body, len);
        }
        int compId = body[0];
        var type = (MessageType)body[1];
        if (!Enum.IsDefined(type)) throw new ProtocolException("unknown message type " + body[1]);
        if (compId == 0) return Message.Read(type, body, 2);
        if (compId != 1) throw new ProtocolException("unknown compression " + compId);
        return Message.Read(type, Inflate(body, 2), 0);
    }

    private static byte[] Inflate(byte[] data, int off)
    {
        try
        {
            using var input = new MemoryStream(data, off, data.Length - off);
            using var z = new ZLibStream(input, CompressionMode.Decompress);
            using var output = new MemoryStream();
            var buf = new byte[8192];
            int n;
            while ((n = z.Read(buf, 0, buf.Length)) > 0)
            {
                output.Write(buf, 0, n);
                if (output.Length > Proto.MaxFrame) throw new ProtocolException("decompressed data too large");
            }
            return output.ToArray();
        }
        catch (InvalidDataException e) { throw new ProtocolException("bad compressed data: " + e.Message); }
    }

    private void ReadFully(byte[] buf, int count)
    {
        int got = 0;
        while (got < count)
        {
            int r = _in.Read(buf, got, count - got);
            if (r <= 0) throw new EndOfStreamException("connection closed");
            got += r;
        }
    }

    /// <summary>Receives a message of type T; Error becomes RemoteException, Cancelled becomes SessionAbortedException.</summary>
    public T Expect<T>() where T : Message => Cast<T>(Receive());

    public static T Cast<T>(Message m) where T : Message
    {
        if (m is T t) return t;
        if (m is ErrorMessage e) throw new RemoteException(e.Code, e.Message);
        if (m is Cancelled c) throw new SessionAbortedException(c.Reason);
        throw new ProtocolException($"unexpected message {m.Type}, expected {typeof(T).Name}");
    }

    public void Dispose()
    {
        _closed = true;
        try { _closer?.Dispose(); } catch { /* ignore */ }
    }
}
