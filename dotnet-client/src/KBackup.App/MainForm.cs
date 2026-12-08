using KBackup.Core.App;
using KBackup.Core.Protocol;

namespace KBackup.App;

internal sealed class MainForm : Form
{
    private readonly RunManager _runs;
    private readonly ConfigStore _store;
    private readonly ListView _list = new() { View = View.Details, FullRowSelect = true, Dock = DockStyle.Fill, MultiSelect = false, HideSelection = false };
    private readonly Label _banner = new() { Dock = DockStyle.Top, Height = 26, TextAlign = ContentAlignment.MiddleCenter, ForeColor = Color.White, BackColor = Color.DarkOrange, Visible = false, Font = new Font(SystemFonts.DefaultFont, FontStyle.Bold) };
    private readonly Label _status = new() { Dock = DockStyle.Top, Height = 22, Text = "Idle" };
    private readonly ProgressBar _bar = new() { Dock = DockStyle.Top, Height = 18 };
    private readonly ListBox _events = new() { Dock = DockStyle.Fill, IntegralHeight = false };
    private readonly Button _cancel = new() { Text = "Cancel run", Enabled = false, AutoSize = true };
    public bool AllowClose { get; set; }

    public MainForm(RunManager runs, ConfigStore store, FileLog log)
    {
        _runs = runs; _store = store;
        Text = "KBackup"; Width = 980; Height = 640; StartPosition = FormStartPosition.CenterScreen;
        foreach (var (n, w) in new[] { ("Name", 130), ("Folder", 220), ("Target", 110), ("Type", 90), ("Schedule", 110), ("Last result", 290) }) _list.Columns.Add(n, w);
        _list.DoubleClick += (_, _) => EditJob();

        var buttons = new FlowLayoutPanel { Dock = DockStyle.Top, Height = 36, Padding = new Padding(4) };
        void AddBtn(string t, Action a) { var b = new Button { Text = t, AutoSize = true }; b.Click += (_, _) => a(); buttons.Controls.Add(b); }
        AddBtn("Add job...", AddJob); AddBtn("Edit...", EditJob); AddBtn("Remove", RemoveJob);
        AddBtn("Run now", () => { if (Selected() is { } j) _runs.RunNow(j.Id); });
        AddBtn("Restore...", OpenRestore); AddBtn("Settings...", OpenSettings);
        _cancel.Click += (_, _) => _runs.Cancel();
        buttons.Controls.Add(_cancel);

        var bottom = new Panel { Dock = DockStyle.Bottom, Height = 230 };
        bottom.Controls.Add(_events);
        bottom.Controls.Add(_bar);
        bottom.Controls.Add(_status);
        bottom.Controls.Add(_banner);
        Controls.Add(_list);
        Controls.Add(buttons);
        Controls.Add(bottom);

        _runs.Changed += () => { if (IsHandleCreated && !IsDisposed) BeginInvoke(Refresh_); };
        var t = new System.Windows.Forms.Timer { Interval = 5000 };
        t.Tick += (_, _) => Refresh_();
        t.Start();
        FormClosing += (_, e) => { if (!AllowClose) { e.Cancel = true; Hide(); } }; // closing the window keeps the tray app running
        Shown += (_, _) => Refresh_();
        VisibleChanged += (_, _) => { if (Visible) Refresh_(); };
    }

    private JobConfig? Selected() => _list.SelectedItems.Count == 0 ? null : _runs.Config.Jobs.FirstOrDefault(j => j.Id == (string)_list.SelectedItems[0].Tag!);

    private static string When(DateTime? utc) => utc?.ToLocalTime().ToString("yyyy-MM-dd HH:mm") ?? "never";

    private static string Describe(JobConfig j) => j.Schedule == ScheduleKind.Daily ? $"daily {j.DailyTime}" : $"every {j.EveryHours} h";

    private void Refresh_()
    {
        var sel = _list.SelectedItems.Count > 0 ? (string)_list.SelectedItems[0].Tag! : null;
        _list.BeginUpdate();
        _list.Items.Clear();
        foreach (var j in _runs.Config.Jobs.ToList())
        {
            var last = j.LastOutcome == null ? "not run yet" : $"{When(j.LastEndUtc)}  {j.LastMessage}";
            if (j.RetryAtUtc is { } r) last += $"  (retry at {When(r)})";
            var it = new ListViewItem(new[] { j.Name + (j.Enabled ? "" : " (off)"), j.Folder, j.Target, j.Type.ToString(), Describe(j), last }) { Tag = j.Id, Selected = j.Id == sel };
            _list.Items.Add(it);
        }
        _list.EndUpdate();

        var s = _runs.State;
        _cancel.Enabled = s != null;
        _banner.Visible = s?.DryRun == true;
        _banner.Text = "DRY RUN: nothing is stored. Counts show what WOULD be uploaded / overwritten / deleted.";
        if (s == null) { _status.Text = "Idle"; _bar.Value = 0; }
        else
        {
            _status.Text = $"{s.JobName}: {s.Phase} {s.Done}/{s.Total}  {s.Bytes / 1048576} / {s.TotalBytes / 1048576} MB  {s.Current}";
            _bar.Maximum = 1000;
            _bar.Value = s.TotalBytes > 0 ? (int)Math.Min(1000, s.Bytes * 1000 / s.TotalBytes) : s.Total > 0 ? (int)Math.Min(1000, s.Done * 1000L / s.Total) : 0;
        }
        string[] ev;
        lock (_runs) { ev = _runs.RecentEvents.TakeLast(100).ToArray(); }
        _events.BeginUpdate();
        _events.Items.Clear();
        foreach (var e in ev) _events.Items.Add(e.Replace("WOULD_UPLOAD", "would upload").Replace("WOULD_OVERWRITE", "would overwrite").Replace("WOULD_DELETE", "would delete").Replace("WOULD_DOWNLOAD", "would download").Replace("WOULD_CONFLICT", "would store as conflict"));
        if (_events.Items.Count > 0) _events.TopIndex = _events.Items.Count - 1;
        _events.EndUpdate();
    }

    private void AddJob()
    {
        var j = new JobConfig();
        using var f = new JobForm(j, _runs.Config);
        if (f.ShowDialog(this) != DialogResult.OK) return;
        _runs.Config.Jobs.Add(j);
        _runs.SaveConfig();
    }

    private void EditJob()
    {
        if (Selected() is not { } j) return;
        using var f = new JobForm(j, _runs.Config);
        if (f.ShowDialog(this) == DialogResult.OK) _runs.SaveConfig();
    }

    private void RemoveJob()
    {
        if (Selected() is not { } j) return;
        if (MessageBox.Show($"Remove job '{j.Name}'? Files already on the server are kept.", "KBackup", MessageBoxButtons.YesNo) != DialogResult.Yes) return;
        _runs.Config.Jobs.Remove(j);
        _runs.SaveConfig();
    }

    public void OpenSettings()
    {
        using var f = new SettingsForm(_runs.Config);
        if (f.ShowDialog(this) == DialogResult.OK) _runs.SaveConfig();
    }

    public void OpenRestore()
    {
        if (_runs.IsRunning) { MessageBox.Show(this, "A run is in progress.", "KBackup"); return; }
        using var f = new RestoreForm(_runs.Config);
        if (f.ShowDialog(this) != DialogResult.OK) return;
        if (f.Type == BackupType.Mirror &&
            MessageBox.Show(this, "Mirror restore: local files that are not on the server will be offered for moving to a trash folder after the download. Continue?", "KBackup", MessageBoxButtons.YesNo) != DialogResult.Yes) return;
        _runs.StartRestore(f.Target, f.Type, f.Folder);
    }
}
