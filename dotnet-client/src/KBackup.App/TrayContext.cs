using System.Diagnostics;
using KBackup.Core.App;

namespace KBackup.App;

/// <summary>Tray icon and menu: Run now, Restore, Open log, Settings, Exit.</summary>
internal sealed class TrayContext : ApplicationContext
{
    private readonly RunManager _runs;
    private readonly ConfigStore _store;
    private readonly FileLog _log;
    private readonly NotifyIcon _icon;
    private readonly MainForm _main;
    private readonly Form _ui = new() { ShowInTaskbar = false, WindowState = FormWindowState.Minimized, FormBorderStyle = FormBorderStyle.None, Opacity = 0 };

    public TrayContext(RunManager runs, ConfigStore store, FileLog log)
    {
        _runs = runs; _store = store; _log = log;
        _ui.Show(); _ui.Hide(); // gives us a UI thread handle for marshalling
        _main = new MainForm(runs, store, log);
        _runs.ConfirmHandler = q => (bool)_ui.Invoke(() => MessageBox.Show(q, "KBackup", MessageBoxButtons.YesNo, MessageBoxIcon.Question) == DialogResult.Yes);

        var menu = new ContextMenuStrip();
        menu.Items.Add("Open window", null, (_, _) => ShowMain());
        var runNow = new ToolStripMenuItem("Run now");
        menu.Opening += (_, _) =>
        {
            runNow.DropDownItems.Clear();
            foreach (var j in _runs.Config.Jobs) { var id = j.Id; runNow.DropDownItems.Add(j.Name, null, (_, _) => _runs.RunNow(id)); }
            runNow.Enabled = runNow.DropDownItems.Count > 0;
        };
        menu.Items.Add(runNow);
        menu.Items.Add("Restore...", null, (_, _) => { ShowMain(); _main.OpenRestore(); });
        menu.Items.Add("Open log", null, (_, _) => OpenLog());
        menu.Items.Add("Settings...", null, (_, _) => { ShowMain(); _main.OpenSettings(); });
        menu.Items.Add(new ToolStripSeparator());
        menu.Items.Add("Exit", null, (_, _) => ExitApp());

        _icon = new NotifyIcon { Icon = SystemIcons.Application, Text = "KBackup", Visible = true, ContextMenuStrip = menu };
        _icon.DoubleClick += (_, _) => ShowMain();
        _runs.Changed += UpdateTooltip;
        if (string.IsNullOrWhiteSpace(_runs.Config.Server)) ShowMain(); // first start: show the window so the user can set up the server
    }

    private void UpdateTooltip()
    {
        var s = _runs.State;
        var text = s == null ? "KBackup" : $"KBackup: {s.JobName} ({s.Phase})";
        _icon.Text = text.Length > 63 ? text[..63] : text;
    }

    private void ShowMain()
    {
        _main.Show();
        _main.WindowState = FormWindowState.Normal;
        _main.Activate();
    }

    private void OpenLog()
    {
        if (!File.Exists(_log.Path)) File.WriteAllText(_log.Path, "");
        Process.Start(new ProcessStartInfo(_log.Path) { UseShellExecute = true });
    }

    private void ExitApp()
    {
        if (_runs.IsRunning && MessageBox.Show("A backup is running. Cancel it and exit?", "KBackup", MessageBoxButtons.YesNo) != DialogResult.Yes) return;
        _runs.Cancel();
        _icon.Visible = false;
        _main.AllowClose = true;
        _main.Close();
        ExitThread();
    }
}
