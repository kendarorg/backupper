package kbackup.android.ui;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import kbackup.android.JobStore;
import kbackup.android.Scheduler;
import kbackup.android.Settings;
import kbackup.android.logic.JobConfig;
import kbackup.android.logic.RecentFiles;
import kbackup.common.client.ControlConnection;
import kbackup.common.model.Target;

/** Create or edit a backup job: source folder, server target, type, schedule and conditions. */
public class JobEditActivity extends Activity {
    public static final String EXTRA_JOB_ID = "jobId";
    private static final int REQ_FOLDER = 1;
    private static final String[] INTERVAL_LABELS = {"Every hour", "Every 6 hours", "Every 12 hours", "Daily", "Weekly"};
    private static final long[] INTERVAL_MINUTES = {60, 360, 720, 1440, 10080};

    private JobConfig job;
    private EditText name;
    private TextView source, targetStatus, mirrorWarning;
    private Spinner target, type, interval;
    private CheckBox wifi, charging, enabled, force;
    private final List<String> targetNames = new ArrayList<>();
    private ArrayAdapter<String> targetAdapter;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        String id = getIntent().getStringExtra(EXTRA_JOB_ID);
        job = id == null ? new JobConfig() : JobStore.get(this, id);
        if (job == null) job = new JobConfig();
        setTitle(job.id == null ? "New backup job" : "Edit backup job");

        LinearLayout col = UiUtil.column(this);
        col.addView(UiUtil.label(this, "Name"));
        name = UiUtil.edit(this, job.name, "e.g. Camera photos");
        col.addView(name);

        col.addView(UiUtil.label(this, "Local source folder"));
        source = UiUtil.text(this, job.sourcePath.isEmpty() ? "(none chosen)" : job.sourcePath, 14, false);
        col.addView(source);
        col.addView(UiUtil.button(this, "Choose folder...", v -> {
            Intent i = new Intent(this, FolderBrowserActivity.class);
            if (!job.sourcePath.isEmpty()) i.putExtra(FolderBrowserActivity.EXTRA_START, job.sourcePath);
            startActivityForResult(i, REQ_FOLDER);
        }));

        col.addView(UiUtil.label(this, "Server target"));
        targetAdapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, targetNames);
        target = new Spinner(this);
        target.setAdapter(targetAdapter);
        col.addView(target);
        targetStatus = UiUtil.text(this, "", 12, false);
        col.addView(targetStatus);
        col.addView(UiUtil.button(this, "Reload targets from server", v -> loadTargets()));
        if (!job.targetName.isEmpty()) { targetNames.add(job.targetName); targetAdapter.notifyDataSetChanged(); }

        col.addView(UiUtil.label(this, "Backup type"));
        type = new Spinner(this);
        type.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, JobConfig.typeLabels()));
        for (int i = 0; i < JobConfig.TYPES.length; i++) if (JobConfig.TYPES[i].equals(job.type)) type.setSelection(i);
        col.addView(type);
        mirrorWarning = UiUtil.text(this, "Mirror: files on the server that no longer exist on this phone are moved to the "
                + "server's deleted folder, including data already in the target that is not on this phone.", 12, false);
        col.addView(mirrorWarning);
        force = UiUtil.check(this, "Override the mirror deletion guard on every run", job.forceDeletions);
        col.addView(force);
        type.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) { updateMirrorViews(); }
            @Override public void onNothingSelected(AdapterView<?> p) { }
        });
        updateMirrorViews();

        col.addView(UiUtil.label(this, "Schedule"));
        interval = new Spinner(this);
        interval.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, INTERVAL_LABELS));
        int sel = 3;
        for (int i = 0; i < INTERVAL_MINUTES.length; i++) if (INTERVAL_MINUTES[i] == job.intervalMinutes) sel = i;
        interval.setSelection(sel);
        col.addView(interval);
        wifi = UiUtil.check(this, "Only on Wi-Fi (unmetered network)", job.requireWifi);
        charging = UiUtil.check(this, "Only while charging", job.requireCharging);
        enabled = UiUtil.check(this, "Scheduled backups enabled", job.enabled);
        col.addView(wifi);
        col.addView(charging);
        col.addView(enabled);

        col.addView(UiUtil.button(this, "Save", v -> save()));
        setContentView(UiUtil.scroll(this, col));
        loadTargets();
    }

    private void updateMirrorViews() {
        boolean mirror = "MIRROR".equals(JobConfig.TYPES[type.getSelectedItemPosition()]);
        mirrorWarning.setVisibility(mirror ? View.VISIBLE : View.GONE);
        force.setVisibility(mirror ? View.VISIBLE : View.GONE);
    }

    private void loadTargets() {
        targetStatus.setText("Loading targets...");
        final Settings s = new Settings(this);
        new Thread(() -> {
            List<String> names = new ArrayList<>();
            String err = null;
            if (!s.isConfigured()) err = "Configure the server first";
            else try (ControlConnection c = ControlConnection.open(s.toClientConfig())) {
                for (Target t : c.listTargets()) names.add(t.name());
            } catch (Exception e) { err = "Could not load targets: " + e.getMessage(); }
            final String error = err;
            runOnUiThread(() -> {
                String keep = selectedTarget();
                if (error == null) {
                    targetNames.clear();
                    targetNames.addAll(names);
                    if (keep != null && !targetNames.contains(keep)) targetNames.add(keep);
                    targetAdapter.notifyDataSetChanged();
                    int idx = keep == null ? 0 : targetNames.indexOf(keep);
                    target.setSelection(Math.max(0, idx));
                }
                targetStatus.setText(error == null ? names.size() + " target(s)" : error);
            });
        }, "kbackup-targets").start();
    }

    private String selectedTarget() { return target.getSelectedItem() == null ? null : target.getSelectedItem().toString(); }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        if (req == REQ_FOLDER && res == RESULT_OK && data != null) {
            job.sourcePath = data.getStringExtra(FolderBrowserActivity.EXTRA_RESULT);
            source.setText(job.sourcePath);
        }
    }

    private void save() {
        job.name = name.getText().toString().trim();
        job.targetName = selectedTarget() == null ? "" : selectedTarget();
        job.type = JobConfig.TYPES[type.getSelectedItemPosition()];
        job.forceDeletions = "MIRROR".equals(job.type) && force.isChecked();
        job.intervalMinutes = INTERVAL_MINUTES[interval.getSelectedItemPosition()];
        job.requireWifi = wifi.isChecked();
        job.requireCharging = charging.isChecked();
        job.enabled = enabled.isChecked();
        String err = job.validate();
        if (err == null && RecentFiles.containsReserved(new File(job.sourcePath), 8)) {
            err = "The source contains a reserved '.kbackup' folder; choose another source";
        }
        if (err != null) { targetStatus.setText(err); android.widget.Toast.makeText(this, err, android.widget.Toast.LENGTH_LONG).show(); return; }
        JobStore.save(this, job);
        Scheduler.apply(this, job);
        setResult(RESULT_OK);
        finish();
    }
}
