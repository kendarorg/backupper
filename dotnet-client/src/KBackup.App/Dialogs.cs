using System.Diagnostics;
using KBackup.Core.App;
using KBackup.Core.Protocol;

namespace KBackup.App;

internal abstract class FormBase : Form
{
    protected readonly TableLayoutPanel Grid = new() { Dock = DockStyle.Fill, ColumnCount = 2, Padding = new Padding(10), AutoSize = true };
    private readonly FlowLayoutPanel _buttons = new() { Dock = DockStyle.Bottom, FlowDirection = FlowDirection.RightToLeft, Height = 40, Padding = new Padding(6) };

    protected FormBase(string title)
    {
        Text = title; FormBorderStyle = FormBorderStyle.FixedDialog; MaximizeBox = false; MinimizeBox = false;
        StartPosition = FormStartPosition.CenterParent; Width = 520; AutoSize = true; AutoSizeMode = AutoSizeMode.GrowAndShrink;
        Grid.ColumnStyles.Add(new ColumnStyle(SizeType.Absolute, 130));
        Grid.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 100));
        var cancel = new Button { Text = "Cancel", DialogResult = DialogResult.Cancel };
        var ok = new Button { Text = "OK" };
        ok.Click += (_, _) => { if (Validate_()) DialogResult = DialogResult.OK; };
        _buttons.Controls.Add(cancel); _buttons.Controls.Add(ok);
        AcceptButton = ok; CancelButton = cancel;
        Controls.Add(Grid); Controls.Add(_buttons);
    }

    protected T Row<T>(string label, T control) where T : Control
    {
        Grid.RowCount++;
        Grid.Controls.Add(new Label { Text = label, AutoSize = true, Anchor = AnchorStyles.Left, Margin = new Padding(0, 6, 0, 6) });
        control.Dock = DockStyle.Fill;
        Grid.Controls.Add(control);
        return control;
    }

    protected abstract bool Validate_();

    protected static List<TargetInfo>? LoadTargets(IWin32Window owner, AppConfig cfg)
    {
        try
        {
            using var c = ControlConnection.Open(cfg.Endpoint());
            return c.ListTargets();
        }
        catch (Exception e) { MessageBox.Show(owner, "Cannot read the target list: " + e.Message, "KBackup"); return null; }
    }
}

internal sealed class SettingsForm : FormBase
{
    private readonly AppConfig _cfg;
    private readonly TextBox _server = new(), _user = new(), _device = new(), _pass = new() { UseSystemPasswordChar = true };
    private readonly NumericUpDown _port = new() { Minimum = 1, Maximum = 65535 };
    private readonly CheckBox _auto = new() { Text = "Start with Windows" };

    public SettingsForm(AppConfig cfg) : base("Settings")
    {
        _cfg = cfg;
        Row("Server", _server).Text = cfg.Server;
        _port.Value = cfg.Port; Row("Port", _port);
        Row("User", _user).Text = cfg.User;
        Row("Password", _pass).Text = cfg.Password;
        Row("Device id", _device).Text = cfg.DeviceId;
        _auto.Checked = Autostart.IsEnabled(); Row("", _auto);
        var test = new Button { Text = "Test connection", AutoSize = true };
        test.Click += (_, _) =>
        {
            var t = LoadTargets(this, Tmp());
            if (t != null) MessageBox.Show(this, "Connected. Targets: " + (t.Count == 0 ? "(none)" : string.Join(", ", t.Select(x => x.Name))), "KBackup");
        };
        Row("", test);
    }

    private AppConfig Tmp() => new() { Server = _server.Text.Trim(), Port = (int)_port.Value, User = _user.Text.Trim(), Password = _pass.Text, DeviceId = _device.Text.Trim() };

    protected override bool Validate_()
    {
        if (string.IsNullOrWhiteSpace(_server.Text) || string.IsNullOrWhiteSpace(_user.Text) || string.IsNullOrWhiteSpace(_device.Text))
        { MessageBox.Show(this, "Server, user and device id are required.", "KBackup"); return false; }
        _cfg.Server = _server.Text.Trim(); _cfg.Port = (int)_port.Value; _cfg.User = _user.Text.Trim();
        _cfg.Password = _pass.Text; _cfg.DeviceId = _device.Text.Trim();
        try { Autostart.Set(_auto.Checked); } catch (Exception e) { MessageBox.Show(this, "Cannot change autostart: " + e.Message, "KBackup"); }
        return true;
    }
}

internal sealed class JobForm : FormBase
{
    private readonly JobConfig _job;
    private readonly AppConfig _cfg;
    private readonly TextBox _name = new(), _folder = new();
    private readonly ComboBox _target = new() { DropDownStyle = ComboBoxStyle.DropDown };
    private readonly ComboBox _type = new() { DropDownStyle = ComboBoxStyle.DropDownList };
    private readonly ComboBox _sched = new() { DropDownStyle = ComboBoxStyle.DropDownList };
    private readonly DateTimePicker _time = new() { Format = DateTimePickerFormat.Custom, CustomFormat = "HH:mm", ShowUpDown = true };
    private readonly NumericUpDown _hours = new() { Minimum = 1, Maximum = 168 };
    private readonly CheckBox _enabled = new() { Text = "Enabled" };

    public JobForm(JobConfig job, AppConfig cfg) : base(job.Name == "" ? "New job" : "Edit job")
    {
        _job = job; _cfg = cfg;
        Row("Name", _name).Text = job.Name;
        var fp = new FlowLayoutPanel { AutoSize = true, FlowDirection = FlowDirection.LeftToRight };
        _folder.Width = 300; _folder.Text = job.Folder;
        var browse = new Button { Text = "...", AutoSize = true };
        browse.Click += (_, _) => { using var d = new FolderBrowserDialog { SelectedPath = _folder.Text }; if (d.ShowDialog(this) == DialogResult.OK) _folder.Text = d.SelectedPath; };
        fp.Controls.Add(_folder); fp.Controls.Add(browse);
        Row("Folder", fp);
        var tp = new FlowLayoutPanel { AutoSize = true };
        _target.Width = 250; _target.Text = job.Target;
        var load = new Button { Text = "Load from server", AutoSize = true };
        load.Click += (_, _) => { var t = LoadTargets(this, _cfg); if (t != null) { _target.Items.Clear(); foreach (var x in t) _target.Items.Add(x.Name); } };
        tp.Controls.Add(_target); tp.Controls.Add(load);
        Row("Target", tp);
        _type.Items.AddRange(new object[] { "Standard", "Date Ordered", "Mirror" });
        _type.SelectedIndex = (int)job.Type; Row("Type", _type);
        _sched.Items.AddRange(new object[] { "Daily at", "Every N hours" });
        _sched.SelectedIndex = (int)job.Schedule; Row("Schedule", _sched);
        _time.Value = DateTime.Today + SchedulePolicy.ParseTime(job.DailyTime); Row("Time (daily)", _time);
        _hours.Value = Math.Clamp(job.EveryHours, 1, 168); Row("Hours", _hours);
        _enabled.Checked = job.Enabled; Row("", _enabled);
    }

    protected override bool Validate_()
    {
        if (string.IsNullOrWhiteSpace(_name.Text) || string.IsNullOrWhiteSpace(_target.Text)) { MessageBox.Show(this, "Name and target are required.", "KBackup"); return false; }
        if (!Directory.Exists(_folder.Text)) { MessageBox.Show(this, "The folder does not exist.", "KBackup"); return false; }
        if (_type.SelectedIndex == (int)BackupType.Mirror && (_job.Type != BackupType.Mirror) &&
            MessageBox.Show(this, "Mirror: files on the server that are not in this folder are moved to the server's trash. One device per mirror target. Continue?", "KBackup", MessageBoxButtons.YesNo) != DialogResult.Yes) return false;
        _job.Name = _name.Text.Trim(); _job.Folder = _folder.Text.Trim(); _job.Target = _target.Text.Trim();
        _job.Type = (BackupType)_type.SelectedIndex; _job.Schedule = (ScheduleKind)_sched.SelectedIndex;
        _job.DailyTime = _time.Value.ToString("HH:mm"); _job.EveryHours = (int)_hours.Value; _job.Enabled = _enabled.Checked;
        return true;
    }
}

internal sealed class RestoreForm : FormBase
{
    private readonly AppConfig _cfg;
    private readonly ComboBox _target = new() { DropDownStyle = ComboBoxStyle.DropDown };
    private readonly ComboBox _type = new() { DropDownStyle = ComboBoxStyle.DropDownList };
    private readonly TextBox _folder = new();
    public string Target => _target.Text.Trim();
    public BackupType Type => (BackupType)_type.SelectedIndex;
    public string Folder => _folder.Text.Trim();

    public RestoreForm(AppConfig cfg) : base("Restore")
    {
        _cfg = cfg;
        var tp = new FlowLayoutPanel { AutoSize = true };
        _target.Width = 250;
        var load = new Button { Text = "Load from server", AutoSize = true };
        load.Click += (_, _) => { var t = LoadTargets(this, _cfg); if (t != null) { _target.Items.Clear(); foreach (var x in t) _target.Items.Add(x.Name); if (_target.Items.Count > 0) _target.SelectedIndex = 0; } };
        tp.Controls.Add(_target); tp.Controls.Add(load);
        Row("Target", tp);
        _type.Items.AddRange(new object[] { "Standard", "Date Ordered", "Mirror" }); _type.SelectedIndex = 0; Row("Type", _type);
        var fp = new FlowLayoutPanel { AutoSize = true };
        _folder.Width = 300;
        var browse = new Button { Text = "...", AutoSize = true };
        browse.Click += (_, _) => { using var d = new FolderBrowserDialog(); if (d.ShowDialog(this) == DialogResult.OK) _folder.Text = d.SelectedPath; };
        fp.Controls.Add(_folder); fp.Controls.Add(browse);
        Row("Restore into", fp);
    }

    protected override bool Validate_()
    {
        if (Target.Length == 0 || Folder.Length == 0) { MessageBox.Show(this, "Target and folder are required.", "KBackup"); return false; }
        return true;
    }
}

/// <summary>Autostart through a shortcut in the user's Startup folder (no installer, no registry).</summary>
internal static class Autostart
{
    private static string LinkPath => Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Startup), "KBackup.lnk");

    public static bool IsEnabled() => File.Exists(LinkPath);

    public static void Set(bool enabled)
    {
        if (!enabled) { if (File.Exists(LinkPath)) File.Delete(LinkPath); return; }
        var exe = Environment.ProcessPath ?? throw new InvalidOperationException("unknown exe path");
        var shellType = Type.GetTypeFromProgID("WScript.Shell") ?? throw new InvalidOperationException("WScript.Shell not available");
        dynamic shell = Activator.CreateInstance(shellType)!;
        dynamic link = shell.CreateShortcut(LinkPath);
        link.TargetPath = exe;
        link.WorkingDirectory = Path.GetDirectoryName(exe);
        link.Save();
    }
}
