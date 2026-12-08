using System.Text;
using System.Text.RegularExpressions;
using KBackup.Core.Protocol;

namespace KBackup.Core.Util;

/// <summary>Wire paths: relative, '/' separated, NFC. Backslashes are converted, anything touching ".kbackup" is rejected.</summary>
public static class PathUtil
{
    public static string NormalizeNfc(string s) => s.Normalize(NormalizationForm.FormC);

    public static bool ContainsReserved(string path) =>
        path.Split('/').Any(seg => seg.Equals(Proto.Reserved, StringComparison.OrdinalIgnoreCase));

    /// <summary>Validated, NFC-normalized wire path, or null when invalid.</summary>
    public static string? ValidateOrNull(string? path)
    {
        if (string.IsNullOrEmpty(path) || path.Contains('\0')) return null;
        if (path.StartsWith('/') || path.StartsWith('\\')) return null;
        if (path.Length >= 2 && path[1] == ':' && char.IsLetter(path[0]) && (path.Length == 2 || path[2] == '/' || path[2] == '\\')) return null;
        var n = NormalizeNfc(path);
        foreach (var seg in n.Split('/'))
        {
            if (seg.Length == 0 || seg == "." || seg == "..") return null;
            if (seg.Equals(Proto.Reserved, StringComparison.OrdinalIgnoreCase)) return null;
        }
        return n;
    }

    /// <summary>Converts a Windows relative path to the wire form (backslash to slash).</summary>
    public static string ToWire(string relative) => relative.Replace('\\', '/');
}

public static class WindowsNames
{
    private static readonly HashSet<string> Reserved = new(StringComparer.Ordinal)
    {
        "CON", "PRN", "AUX", "NUL", "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
        "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9",
    };

    private static bool Forbidden(char c) => c is '<' or '>' or ':' or '"' or '|' or '?' or '*' or '\\' || c < 32;

    public static string SanitizeSegment(string seg)
    {
        var sb = new StringBuilder(seg.Length);
        foreach (var c in seg) sb.Append(Forbidden(c) ? '_' : c);
        int end = sb.Length;
        while (end > 0 && (sb[end - 1] == '.' || sb[end - 1] == ' ')) { sb[end - 1] = '_'; end--; }
        var name = sb.ToString();
        int dot = name.IndexOf('.');
        if (Reserved.Contains((dot < 0 ? name : name[..dot]).ToUpperInvariant())) name = "_" + name;
        return name;
    }

    public static string SanitizePath(string path) => string.Join("/", path.Split('/').Select(SanitizeSegment));
}

public static class FileComparator
{
    public const long ToleranceMs = 2000;

    /// <summary>First matching rule wins; times within 2 seconds are equal.</summary>
    public static UpdateAction Compare(long sourceSize, long sourceModifiedMs, FileEntry? target)
    {
        if (target == null) return UpdateAction.Upload;
        bool sizeDiffers = sourceSize != target.Size;
        bool targetNewer = target.ModifiedMs - sourceModifiedMs > ToleranceMs;
        bool sourceNewer = sourceModifiedMs - target.ModifiedMs > ToleranceMs;
        if (targetNewer && sizeDiffers) return UpdateAction.Conflict;
        if (sizeDiffers || sourceNewer) return UpdateAction.Overwrite;
        return UpdateAction.Skip;
    }
}

public static class DeletionGuard
{
    /// <returns>null if the deletions are allowed, else the reason they must not happen.</returns>
    public static string? Check(bool referenceEmpty, int totalFiles, int deletions, int percent, int minFiles)
    {
        if (deletions <= 0) return null;
        if (referenceEmpty) return $"source is empty or unreadable; refusing to delete {deletions} files";
        if (totalFiles > 0 && deletions >= totalFiles) return $"deleting all {totalFiles} files exceeds guard (never delete everything without override)";
        if ((long)deletions * 100 > (long)percent * totalFiles && deletions > minFiles)
            return $"deleting {deletions} of {totalFiles} files exceeds guard ({percent}% and {minFiles} files)";
        return null;
    }

    public static string? Check(bool referenceEmpty, int totalFiles, int deletions, SessionSettings s) =>
        Check(referenceEmpty, totalFiles, deletions, s.MirrorGuardPercent, s.MirrorGuardMinFiles);
}

/// <summary>
/// Exclude patterns on '/' separated relative paths: "regex:re" (whole path); wildcard without '/' matches the file name or any
/// directory segment; wildcard with '/' matches the whole path or a parent directory path. '*' = no '/', '**' = anything, '?' = one char.
/// </summary>
public sealed class ExcludeMatcher
{
    private sealed record Rule(Regex Re, bool Segment, bool IsRegex);
    private readonly List<Rule> _rules = new();

    public ExcludeMatcher(IEnumerable<string?> patterns, bool ignoreCase)
    {
        var opt = RegexOptions.CultureInvariant | (ignoreCase ? RegexOptions.IgnoreCase : RegexOptions.None);
        foreach (var raw in patterns)
        {
            var s = raw?.Trim();
            if (string.IsNullOrEmpty(s)) continue;
            if (s.StartsWith("regex:")) _rules.Add(new Rule(new Regex("^(?:" + s[6..] + ")$", opt), false, true));
            else _rules.Add(new Rule(new Regex("^" + WildcardToRegex(s) + "$", opt), !s.Contains('/'), false));
        }
    }

    internal static string WildcardToRegex(string w)
    {
        var sb = new StringBuilder();
        for (int i = 0; i < w.Length; i++)
        {
            char c = w[i];
            if (c == '*')
            {
                if (i + 1 < w.Length && w[i + 1] == '*') { sb.Append(".*"); i++; }
                else sb.Append("[^/]*");
            }
            else if (c == '?') sb.Append("[^/]");
            else sb.Append(Regex.Escape(c.ToString()));
        }
        return sb.ToString();
    }

    public bool Matches(string relPath)
    {
        foreach (var r in _rules)
        {
            if (r.Segment)
            {
                if (relPath.Split('/').Any(seg => r.Re.IsMatch(seg))) return true;
            }
            else
            {
                if (r.Re.IsMatch(relPath)) return true;
                if (r.IsRegex) continue;
                int i = relPath.IndexOf('/');
                while (i >= 0)
                {
                    if (r.Re.IsMatch(relPath[..i])) return true;
                    i = relPath.IndexOf('/', i + 1);
                }
            }
        }
        return false;
    }
}
