using System.Text.Json;
using System.Text.Json.Serialization;
using KBackup.Core.Protocol;

namespace KBackup.Core.App;

public enum ScheduleKind { Daily, EveryHours }

public sealed class JobConfig
{
    public string Id { get; set; } = Guid.NewGuid().ToString("N");
    public string Name { get; set; } = "";
    public string Folder { get; set; } = "";
    public string Target { get; set; } = "";
    public BackupType Type { get; set; } = BackupType.Standard;
    public ScheduleKind Schedule { get; set; } = ScheduleKind.Daily;
    /// <summary>Local time, "HH:mm", for daily jobs.</summary>
    public string DailyTime { get; set; } = "02:00";
    public int EveryHours { get; set; } = 6;
    public bool Enabled { get; set; } = true;

    // state
    public DateTime? LastStartUtc { get; set; }
    public DateTime? LastEndUtc { get; set; }
    public string? LastOutcome { get; set; }
    public string? LastMessage { get; set; }
    public DateTime? RetryAtUtc { get; set; }
}

public sealed class AppConfig
{
    public string Server { get; set; } = "";
    public int Port { get; set; } = Proto.DefaultPort;
    public string User { get; set; } = "";
    /// <summary>Plaintext, by design (private home use).</summary>
    public string Password { get; set; } = "";
    public string DeviceId { get; set; } = Environment.MachineName;
    public List<JobConfig> Jobs { get; set; } = new();

    public ServerEndpoint Endpoint() => new() { Host = Server, Port = Port, User = User, Password = Password, DeviceId = DeviceId };
}

public sealed class ConfigStore
{
    private static readonly JsonSerializerOptions Opt = new()
    {
        WriteIndented = true,
        Converters = { new JsonStringEnumConverter() },
    };

    public string Path { get; }
    private readonly object _lock = new();
    public ConfigStore(string path) { Path = path; }

    public static string DefaultPath() => System.IO.Path.Combine(AppContext.BaseDirectory, "kbackup.json");

    public AppConfig Load()
    {
        lock (_lock)
        {
            if (!File.Exists(Path)) return new AppConfig();
            return JsonSerializer.Deserialize<AppConfig>(File.ReadAllText(Path), Opt) ?? new AppConfig();
        }
    }

    public void Save(AppConfig cfg)
    {
        lock (_lock)
        {
            var tmp = Path + ".tmp";
            File.WriteAllText(tmp, JsonSerializer.Serialize(cfg, Opt));
            File.Move(tmp, Path, true);
        }
    }
}

public static class SchedulePolicy
{
    public static readonly TimeSpan RetryDelay = TimeSpan.FromMinutes(15);

    public static TimeSpan ParseTime(string s) =>
        TimeSpan.TryParseExact(s, @"h\:mm", null, out var t) || TimeSpan.TryParseExact(s, @"hh\:mm", null, out t) ? t : TimeSpan.FromHours(2);

    /// <summary>Most recent daily slot (local time) at or before <paramref name="nowLocal"/>.</summary>
    public static DateTime LastSlot(string dailyTime, DateTime nowLocal)
    {
        var slot = nowLocal.Date + ParseTime(dailyTime);
        return slot > nowLocal ? slot.AddDays(-1) : slot;
    }

    /// <summary>
    /// A job is due when its schedule slot passed since the last start (so runs missed while the PC was off are caught up at
    /// startup), or when a retry time (connection failure, target in use) has been reached. Never-run jobs are due at once.
    /// </summary>
    public static bool IsDue(JobConfig job, DateTime nowUtc)
    {
        if (!job.Enabled) return false;
        if (job.RetryAtUtc is { } retry) return nowUtc >= retry;
        if (job.LastStartUtc is not { } last) return true;
        var nowLocal = nowUtc.ToLocalTime();
        return job.Schedule switch
        {
            ScheduleKind.EveryHours => nowUtc - last >= TimeSpan.FromHours(Math.Max(1, job.EveryHours)),
            _ => last.ToLocalTime() < LastSlot(job.DailyTime, nowLocal),
        };
    }

    /// <summary>Records the end of a run on the job: result text, and the retry time for retryable failures.</summary>
    public static void ApplyResult(JobConfig job, KBackup.Core.Engine.RunReport report, DateTime nowUtc)
    {
        job.LastEndUtc = nowUtc;
        job.LastOutcome = report.Summary.Outcome.ToString();
        job.LastMessage = report.Summary.ToLine();
        job.RetryAtUtc = report.Summary.Outcome == Outcome.Failed && report.RetrySoon ? nowUtc + RetryDelay : null;
    }
}
