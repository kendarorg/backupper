namespace KBackup.Core.Protocol;

/// <summary>CRC-32 (IEEE, as java.util.zip.CRC32). Values are unsigned 32-bit held in a long.</summary>
public sealed class Crc32
{
    private static readonly uint[] Table = BuildTable();
    private uint _crc = 0xFFFFFFFF;

    private static uint[] BuildTable()
    {
        var t = new uint[256];
        for (uint i = 0; i < 256; i++)
        {
            uint c = i;
            for (int k = 0; k < 8; k++) c = (c & 1) != 0 ? 0xEDB88320 ^ (c >> 1) : c >> 1;
            t[i] = c;
        }
        return t;
    }

    public void Update(byte[] data, int off, int len)
    {
        uint c = _crc;
        for (int i = off; i < off + len; i++) c = Table[(c ^ data[i]) & 0xFF] ^ (c >> 8);
        _crc = c;
    }

    public long Value => (~_crc) & 0xFFFFFFFFL;

    public static long Of(byte[] data) => Of(data, 0, data.Length);
    public static long Of(byte[] data, int off, int len) { var c = new Crc32(); c.Update(data, off, len); return c.Value; }
}
