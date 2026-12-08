using KBackup.Core.App;

namespace KBackup.App;

internal static class Program
{
    [STAThread]
    private static void Main()
    {
        using var mutex = new Mutex(true, "KBackup.DotNet.SingleInstance", out bool first);
        if (!first) return; // already running in the tray
        ApplicationConfiguration.Initialize();
        var store = new ConfigStore(ConfigStore.DefaultPath());
        var log = new FileLog(Path.Combine(AppContext.BaseDirectory, "kbackup.log"));
        using var runs = new RunManager(store, log);
        Application.Run(new TrayContext(runs, store, log));
    }
}
