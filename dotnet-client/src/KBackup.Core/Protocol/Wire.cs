using System.Buffers.Binary;
using System.Text;

namespace KBackup.Core.Protocol;

/// <summary>Big-endian writer: strings = int length + UTF-8 (-1 = null), bools = 1 byte, bytes = int length + data.</summary>
public sealed class WireWriter
{
    private readonly MemoryStream _ms = new();

    public WireWriter Byte(int v) { _ms.WriteByte((byte)v); return this; }
    public WireWriter Bool(bool v) => Byte(v ? 1 : 0);
    public WireWriter Int(int v) { Span<byte> b = stackalloc byte[4]; BinaryPrimitives.WriteInt32BigEndian(b, v); _ms.Write(b); return this; }
    public WireWriter Long(long v) { Span<byte> b = stackalloc byte[8]; BinaryPrimitives.WriteInt64BigEndian(b, v); _ms.Write(b); return this; }
    public WireWriter String(string? s)
    {
        if (s == null) return Int(-1);
        var b = Encoding.UTF8.GetBytes(s);
        Int(b.Length);
        _ms.Write(b);
        return this;
    }
    public WireWriter Bytes(byte[] b) { Int(b.Length); _ms.Write(b); return this; }
    public WireWriter Strings(IReadOnlyList<string> l) { Int(l.Count); foreach (var s in l) String(s); return this; }
    public byte[] ToArray() => _ms.ToArray();
}

public sealed class WireReader
{
    private readonly byte[] _buf;
    private int _pos;
    public WireReader(byte[] buf, int off) { _buf = buf; _pos = off; }

    private void Need(int n) { if (n < 0 || _pos + n > _buf.Length) throw new ProtocolException("truncated message"); }
    public int Byte() { Need(1); return _buf[_pos++]; }
    public bool Bool() => Byte() != 0;
    public int Int() { Need(4); var v = BinaryPrimitives.ReadInt32BigEndian(_buf.AsSpan(_pos)); _pos += 4; return v; }
    public long Long() { Need(8); var v = BinaryPrimitives.ReadInt64BigEndian(_buf.AsSpan(_pos)); _pos += 8; return v; }
    public string? String()
    {
        int n = Int();
        if (n == -1) return null;
        Need(n);
        var s = Encoding.UTF8.GetString(_buf, _pos, n);
        _pos += n;
        return s;
    }
    public byte[] Bytes()
    {
        int n = Int();
        Need(n);
        var b = new byte[n];
        Buffer.BlockCopy(_buf, _pos, b, 0, n);
        _pos += n;
        return b;
    }
    public List<string?> Strings()
    {
        int n = Count();
        var l = new List<string?>(n);
        for (int i = 0; i < n; i++) l.Add(String());
        return l;
    }
    public int Count()
    {
        int n = Int();
        if (n < 0 || n > _buf.Length) throw new ProtocolException("bad list size");
        return n;
    }
    public FileEntry Entry() => new(String() ?? "", String(), Long(), Long(), Long());
}
