package kbackup.android.ui;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.text.DateFormat;
import java.util.Date;
import java.util.List;
import kbackup.android.BackupService;
import kbackup.android.Device;
import kbackup.android.JobStore;
import kbackup.android.MissedRunChecker;
import kbackup.android.RunCoordinator;
import kbackup.android.Scheduler;
import kbackup.android.logic.JobConfig;
import kbackup.android.logic.VendorGuidance;

/** Home screen: permission/battery setup, job list with run/restore/edit/delete, entry to settings and logs. */
public class MainActivity extends Activity {
    private LinearLayout content;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        setTitle("Family Backup");
        content = UiUtil.column(this);
        setContentView(UiUtil.scroll(this, content));
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        render();
        MissedRunChecker.check(this); // app-open trigger (plan 12.3)
        maybePromptBattery();
    }

    private void render() {
        content.removeAllViews();
        kbackup.android.Settings cfg = new kbackup.android.Settings(this);

        if (!cfg.isConfigured()) {
            content.addView(UiUtil.text(this, "Set up the server connection first.", 15, true));
        } else {
            content.addView(UiUtil.text(this, cfg.user() + " @ " + cfg.host() + ":" + cfg.port()
                    + "  (device " + cfg.deviceId() + ")", 13, false));
        }
        LinearLayout top = UiUtil.row(this);
        top.addView(UiUtil.button(this, "Server settings", v -> startActivity(new Intent(this, SettingsActivity.class))), UiUtil.weight());
        top.addView(UiUtil.button(this, "Logs", v -> startActivity(new Intent(this, LogActivity.class))), UiUtil.weight());
        content.addView(top);

        if (!Device.hasAllFilesAccess()) {
            content.addView(UiUtil.label(this, "All files access is required"));
            content.addView(UiUtil.text(this, "The app must read and write your folders. Grant 'Allow access to manage all files'.", 13, false));
            content.addView(UiUtil.button(this, "Grant all files access", v -> requestAllFilesAccess()));
        }
        if (!Device.ignoresBatteryOptimizations(this)) {
            content.addView(UiUtil.label(this, "Battery optimisation is active"));
            content.addView(UiUtil.text(this, "Scheduled backups may be delayed or killed.", 13, false));
            LinearLayout r = UiUtil.row(this);
            r.addView(UiUtil.button(this, "Allow background running", v -> requestBatteryExemption()), UiUtil.weight());
            r.addView(UiUtil.button(this, "Vendor tips", v -> showVendorGuidance()), UiUtil.weight());
            content.addView(r);
        } else {
            content.addView(UiUtil.button(this, "Vendor battery tips", v -> showVendorGuidance()));
        }

        content.addView(UiUtil.label(this, "Backup jobs"));
        content.addView(UiUtil.button(this, "Add backup job", v -> startActivity(new Intent(this, JobEditActivity.class))));
        List<JobConfig> jobs = JobStore.all(this);
        if (jobs.isEmpty()) content.addView(UiUtil.text(this, "No jobs yet.", 14, false));
        for (JobConfig j : jobs) content.addView(jobCard(j));
    }

    private LinearLayout jobCard(JobConfig j) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        int p = UiUtil.dp(this, 8);
        card.setPadding(0, p * 2, 0, p);
        card.addView(UiUtil.text(this, j.name, 17, true));
        card.addView(UiUtil.text(this, j.sourcePath + "  ->  " + j.targetName + " (" + JobConfig.typeLabel(j.type) + ")", 13, false));
        String last = j.lastAttemptMs == 0 ? "never run"
                : DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(new Date(j.lastAttemptMs))
                + " " + kbackup.android.logic.DryRunLabels.lastRun(j.lastOutcome, j.lastMessage, j.lastDryRun);
        String sched = j.enabled ? "every " + (j.intervalMinutes >= 1440 ? j.intervalMinutes / 1440 + " d" : j.intervalMinutes / 60 + " h")
                + (j.requireWifi ? ", Wi-Fi" : "") + (j.requireCharging ? ", charging" : "") : "schedule off";
        card.addView(UiUtil.text(this, "Last: " + last + " | " + sched, 12, false));
        boolean busy = RunCoordinator.isRunning();
        if (busy && j.id.equals(RunCoordinator.currentJobId())) {
            card.addView(UiUtil.text(this, kbackup.android.logic.DryRunLabels.runningState(RunCoordinator.isRestore(),
                    RunCoordinator.isDryRunKnown(), RunCoordinator.isDryRun()), 13, true));
        }
        LinearLayout r = UiUtil.row(this);
        r.addView(UiUtil.button(this, "Run now", v -> runNow(j)), UiUtil.weight());
        r.addView(UiUtil.button(this, "Restore", v -> confirmRestore(j)), UiUtil.weight());
        card.addView(r);
        LinearLayout r2 = UiUtil.row(this);
        r2.addView(UiUtil.button(this, "Edit", v -> startActivity(new Intent(this, JobEditActivity.class)
                .putExtra(JobEditActivity.EXTRA_JOB_ID, j.id))), UiUtil.weight());
        r2.addView(UiUtil.button(this, "Delete", v -> new AlertDialog.Builder(this).setTitle("Delete job?")
                .setMessage("Removes '" + j.name + "' from this phone. Backed-up files on the server are kept.")
                .setPositiveButton("Delete", (d, w) -> { JobStore.delete(this, j.id); Scheduler.remove(this, j.id); render(); })
                .setNegativeButton("Cancel", null).show()), UiUtil.weight());
        if (busy && j.id.equals(RunCoordinator.currentJobId())) {
            r2.addView(UiUtil.button(this, "Cancel run", v -> RunCoordinator.cancelCurrent()), UiUtil.weight());
        }
        card.addView(r2);
        return card;
    }

    private boolean prerequisites() {
        if (!new kbackup.android.Settings(this).isConfigured()) { toast("Configure the server first"); return false; }
        if (!Device.hasAllFilesAccess()) { toast("Grant all files access first"); return false; }
        if (RunCoordinator.isRunning()) { toast("Another backup or restore is running"); return false; }
        return true;
    }

    private void runNow(JobConfig j) {
        if (!prerequisites()) return;
        BackupService.start(this, j.id, false, false);
        toast("Backup started (see notification)");
    }

    /** Manual restore; mirror targets always get an explicit confirmation (plan 10). */
    private void confirmRestore(JobConfig j) {
        if (!prerequisites()) return;
        boolean mirror = j.isMirror();
        LinearLayout box = UiUtil.column(this);
        box.addView(UiUtil.text(this, "Restores everything from server target '" + j.targetName + "' into\n" + j.sourcePath
                + "\n\nExisting local files with the same path are overwritten.", 14, false));
        CheckBox override = UiUtil.check(this, "Override the deletion safety guard (server empty or many local files affected)", false);
        if (mirror) {
            box.addView(UiUtil.text(this, "\nMIRROR restore: local files in this folder that are NOT on the server will be moved to the "
                    + "app's trash (kept 30 days) after all downloads succeed.", 14, true));
            box.addView(override);
        }
        new AlertDialog.Builder(this).setTitle(mirror ? "Confirm mirror restore" : "Confirm restore").setView(box)
                .setPositiveButton("Restore", (d, w) -> {
                    if (!prerequisites()) return;
                    BackupService.start(this, j.id, true, mirror && override.isChecked());
                    toast("Restore started (see notification)");
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void requestAllFilesAccess() {
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName())));
        } catch (RuntimeException e) {
            startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
        }
    }

    @SuppressWarnings("BatteryLife")
    private void requestBatteryExemption() {
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName())));
        } catch (RuntimeException e) {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        }
    }

    private void showVendorGuidance() {
        VendorGuidance g = VendorGuidance.forDevice(Build.MANUFACTURER, Build.BRAND);
        new AlertDialog.Builder(this).setTitle("Keep backups running").setMessage(g.asText())
                .setPositiveButton("OK", null).show();
    }

    /** First time a job exists and the exemption is missing: ask once, with vendor guidance. */
    private void maybePromptBattery() {
        kbackup.android.Settings s = new kbackup.android.Settings(this);
        if (s.batteryPromptShown() || JobStore.all(this).isEmpty() || Device.ignoresBatteryOptimizations(this)) return;
        s.setBatteryPromptShown();
        VendorGuidance g = VendorGuidance.forDevice(Build.MANUFACTURER, Build.BRAND);
        new AlertDialog.Builder(this).setTitle("Allow background running")
                .setMessage("For reliable scheduled backups, exempt this app from battery optimisation.\n\n" + g.asText())
                .setPositiveButton("Allow", (d, w) -> requestBatteryExemption())
                .setNegativeButton("Later", null).show();
    }

    private void toast(String m) { Toast.makeText(this, m, Toast.LENGTH_SHORT).show(); }
}
