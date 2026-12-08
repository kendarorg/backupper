namespace KBackup.Core.Protocol;

public sealed class FileChangedException : IOException { public FileChangedException(string m) : base(m) { } }

public readonly record struct ReceiveResult(bool Ok, string? Error, long Size, long Crc32);

/// <summary>Block-wise transfer used for uploads (client sends) and downloads (client receives).</summary>
public static class FileTransfer
{
    /// <summary>
    /// Sends exactly <paramref name="size"/> bytes. If the file shrank, or <paramref name="currentLength"/> reports a different
    /// size after reading, a FileAbort is sent and <see cref="FileChangedException"/> thrown (the connection stays usable:
    /// the server answers with a FileResult).
    /// </summary>
    public static void Send(MessageChannel ch, string path, long size, long createdMs, long modifiedMs, Stream input,
        Func<bool>? cancelled = null, Action<int>? progress = null, Func<long>? currentLength = null)
    {
        int blocks = Proto.BlockCount(size);
        ch.Send(new FileBegin(path, size, blocks, createdMs, modifiedMs));
        var whole = new Crc32();
        long remaining = size;
        for (int idx = 0; idx < blocks; idx++)
        {
            if (cancelled?.Invoke() == true)
            {
                ch.Send(new FileAbort("cancelled"));
                throw new CancelledException();
            }
            int want = (int)Math.Min(Proto.BlockSize, remaining);
            var data = new byte[want];
            int got = 0;
            try
            {
                while (got < want)
                {
                    int r = input.Read(data, got, want - got);
                    if (r <= 0) break;
                    got += r;
                }
            }
            catch (IOException e)
            {
                ch.Send(new FileAbort("read error: " + e.Message));
                throw;
            }
            if (got < want)
            {
                ch.Send(new FileAbort("file shorter than announced"));
                throw new FileChangedException("file shorter than announced: " + path);
            }
            whole.Update(data, 0, want);
            ch.Send(new FileBlock(idx, Crc32.Of(data), data));
            remaining -= want;
            progress?.Invoke(want);
        }
        if (currentLength != null && currentLength() != size)
        {
            ch.Send(new FileAbort("file changed while reading"));
            throw new FileChangedException("file changed while reading: " + path);
        }
        ch.Send(new FileEnd(whole.Value));
    }

    /// <summary>
    /// Receives the rest of a transfer whose FileBegin was already read. On any integrity problem it still drains to
    /// FileEnd/FileAbort so the channel stays usable; the caller deletes partial output when the result is not ok.
    /// </summary>
    public static ReceiveResult Receive(MessageChannel ch, FileBegin begin, Stream output, Func<bool>? cancelled = null, Action<int>? progress = null)
    {
        string? error = null;
        if (begin.Size < 0 || begin.BlockCount != Proto.BlockCount(begin.Size)) error = "inconsistent size/block count";
        var whole = new Crc32();
        long total = 0;
        int next = 0;
        while (true)
        {
            if (cancelled?.Invoke() == true) throw new CancelledException();
            var m = ch.Receive();
            switch (m)
            {
                case FileBlock b:
                    if (error != null) continue;
                    if (b.Index != next) error = $"block index {b.Index} but expected {next}";
                    else if (b.Data.Length > Proto.BlockSize) error = "block too large";
                    else if (Crc32.Of(b.Data) != b.Crc32) error = $"block {b.Index} CRC mismatch";
                    else if (total + b.Data.Length > begin.Size) error = "more data than announced";
                    if (error == null)
                    {
                        output.Write(b.Data, 0, b.Data.Length);
                        whole.Update(b.Data, 0, b.Data.Length);
                        total += b.Data.Length;
                        next++;
                        progress?.Invoke(b.Data.Length);
                    }
                    break;
                case FileEnd e:
                    if (error == null)
                    {
                        if (next != begin.BlockCount) error = $"missing blocks: got {next} of {begin.BlockCount}";
                        else if (total != begin.Size) error = "size mismatch";
                        else if (whole.Value != e.Crc32) error = "file CRC mismatch";
                    }
                    return new ReceiveResult(error == null, error, total, whole.Value);
                case FileAbort a:
                    return new ReceiveResult(false, "aborted by sender: " + a.Reason, total, whole.Value);
                default:
                    MessageChannel.Cast<FileEnd>(m); // throws for Error/Cancelled/unexpected
                    break;
            }
        }
    }
}
