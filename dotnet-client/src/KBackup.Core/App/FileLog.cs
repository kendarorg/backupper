using KBackup.Core.Engine;

namespace KBackup.Core.App;

/// <summary>One text log file, rotated when it reaches <c>maxBytes</c> (keeps <c>keep</c> older files: .1, .2, ...).</summary>
public sealed class FileLog
{
    private readonly string _path;
    private readonly long _maxBytes;
    private readonly int _keep;
    private readonly object _lock = new();
    public FileLog(string path, long maxBytes = 1_000_000, int keep = 3) { _path = path; _maxBytes = maxBytes; _keep = keep; }
    public string Path => _path;

    public void Write(LogLevel level, string message)
    {
        var line = $"{DateTime.Now:yyyy-MM-dd HH:mm:ss} {level.ToString().ToUpperInvariant(),-5} {message}{Environment.NewLine}";
        lock (_lock)
        {
            try
            {
                if (File.Exists(_path) && new FileInfo(_path).Length + line.Length > _maxBytes) Rotate();
                File.AppendAllText(_path, line);
            }
            catch (IOException) { /* logging must never break a run */ }
        }
    }

    private void Rotate()
    {
        for (int i = _keep; i >= 1; i--)
        {
            string from = i == 1 ? _path : $"{_path}.{i - 1}", to = $"{_path}.{i}";
            if (!File.Exists(from)) continue;
            if (i == _keep && File.Exists(to)) File.Delete(to);
            File.Move(from, to, true);
        }
    }
}
