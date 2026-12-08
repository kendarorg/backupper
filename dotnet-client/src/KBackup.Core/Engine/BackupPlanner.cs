using KBackup.Core.Protocol;
using KBackup.Core.Util;

namespace KBackup.Core.Engine;

/// <summary>Pure planning step of a backup (no I/O): scan + server inventory become the update plan and the deletions.</summary>
public sealed class BackupPlan
{
    public Dictionary<string, LocalFile> Local { get; } = new();
    public Dictionary<string, string> OriginalPaths { get; } = new();
    public List<UpdateItem> Items { get; } = new();
    public List<string> Deletions { get; } = new();
    public List<string> Skipped { get; } = new();
    public List<(LogLevel Level, string Message)> Notes { get; } = new();
    /// <summary>Deletions were withheld (guard, unreadable folders) or something else makes the run only partly complete.</summary>
    public bool Partial { get; set; }
}

public static class BackupPlanner
{
    public static BackupPlan Build(SourceScan scan, IReadOnlyList<FileEntry> inventory, BackupType type, SessionSettings st,
        bool ignoreCase, bool forceDeletions)
    {
        var plan = new BackupPlan();
        var ex = new ExcludeMatcher(st.ExcludePatterns, ignoreCase);
        var notBackedUp = new HashSet<string>(); // invalid paths: never delete their server copies
        foreach (var lf in scan.Files)
        {
            string wire = PathUtil.ToWire(lf.Path);
            if (PathUtil.ContainsReserved(wire))
                throw new IOException($"source folder contains reserved '{Proto.Reserved}' folder: {wire}; job rejected");
            var p = PathUtil.ValidateOrNull(wire);
            if (p == null) { notBackedUp.Add(wire); plan.Notes.Add((LogLevel.Warn, "Skipping file with invalid path: " + wire)); continue; }
            if (ex.Matches(p)) { plan.Notes.Add((LogLevel.Debug, "Excluded: " + p)); continue; }
            if (plan.Local.ContainsKey(p)) { plan.Notes.Add((LogLevel.Warn, "Duplicate path after normalization, skipped: " + wire)); continue; }
            if (p != lf.Path) plan.OriginalPaths[p] = lf.Path;
            plan.Local[p] = new LocalFile(p, lf.Size, lf.CreatedMs, lf.ModifiedMs);
        }

        bool dateOrdered = type == BackupType.DateOrdered;
        var index = new Dictionary<string, FileEntry>();
        foreach (var e in inventory)
        {
            var key = dateOrdered ? e.SourcePath : e.Path;
            if (!string.IsNullOrEmpty(key)) index.TryAdd(key, e);
        }
        foreach (var lf in plan.Local.Values)
        {
            index.TryGetValue(lf.Path, out var match);
            var a = FileComparator.Compare(lf.Size, lf.ModifiedMs, match);
            if (a == UpdateAction.Skip) plan.Skipped.Add(lf.Path);
            else plan.Items.Add(new UpdateItem(lf.Path, a, lf.Size, lf.CreatedMs, lf.ModifiedMs));
        }

        if (type == BackupType.Mirror)
        {
            var candidates = new List<string>();
            foreach (var e in inventory)
            {
                if (plan.Local.ContainsKey(e.Path) || notBackedUp.Contains(e.Path) || PathUtil.ContainsReserved(e.Path)) continue;
                candidates.Add(e.Path);
            }
            if (scan.UnreadableFolders.Count > 0)
            {
                // a folder we could not read looks empty: its server copies must not be treated as deleted
                if (candidates.Count > 0)
                    plan.Notes.Add((LogLevel.Error, $"Mirror deletion step skipped: {scan.UnreadableFolders.Count} folder(s) could not be read ({string.Join(", ", scan.UnreadableFolders.Take(3).Select(f => f.Length == 0 ? "<root>" : f))}...)"));
                plan.Partial = true;
            }
            else
            {
                var reason = DeletionGuard.Check(scan.Files.Count == 0, inventory.Count, candidates.Count, st);
                if (reason != null)
                {
                    if (forceDeletions) { plan.Notes.Add((LogLevel.Warn, "Deletion guard overridden: " + reason)); plan.Deletions.AddRange(candidates); }
                    else { plan.Notes.Add((LogLevel.Error, "Mirror deletion step aborted: " + reason)); plan.Partial = true; }
                }
                else plan.Deletions.AddRange(candidates);
            }
        }
        return plan;
    }
}
