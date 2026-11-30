package kbackup.android.ui;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Environment;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import kbackup.android.logic.RecentFiles;

/** Custom folder browser: sub-folders plus a preview of the ten most recent files of the current folder (plan 12.3). */
public class FolderBrowserActivity extends Activity {
    public static final String EXTRA_START = "start";
    public static final String EXTRA_RESULT = "path";

    private File current;
    private TextView pathView;
    private LinearLayout list;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        setTitle("Choose folder");
        File root = Environment.getExternalStorageDirectory();
        String start = getIntent().getStringExtra(EXTRA_START);
        current = start != null && new File(start).isDirectory() ? new File(start) : root;

        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        LinearLayout header = UiUtil.column(this);
        pathView = UiUtil.text(this, "", 14, true);
        header.addView(pathView);
        LinearLayout buttons = UiUtil.row(this);
        buttons.addView(UiUtil.button(this, "Up", v -> up(root)), UiUtil.weight());
        buttons.addView(UiUtil.button(this, "Select this folder", v -> select()), UiUtil.weight());
        header.addView(buttons);
        outer.addView(header);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        int p = UiUtil.dp(this, 16);
        list.setPadding(p, 0, p, p);
        outer.addView(UiUtil.scroll(this, list), new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(outer);
        render();
    }

    private void up(File root) {
        File parent = current.getParentFile();
        if (parent != null && parent.canRead()) { current = parent; render(); }
    }

    private void select() {
        setResult(RESULT_OK, new Intent().putExtra(EXTRA_RESULT, current.getAbsolutePath()));
        finish();
    }

    private void render() {
        pathView.setText(current.getAbsolutePath());
        list.removeAllViews();
        File[] probe = current.listFiles();
        if (probe == null) {
            list.addView(UiUtil.text(this, "Cannot read this folder. Is all files access granted?", 14, false));
            return;
        }
        list.addView(UiUtil.label(this, "Folders"));
        List<File> folders = RecentFiles.folders(current);
        if (folders.isEmpty()) list.addView(UiUtil.text(this, "(no sub-folders)", 14, false));
        for (File f : folders) {
            TextView t = UiUtil.text(this, "📁 " + f.getName(), 16, false);
            int pad = UiUtil.dp(this, 10);
            t.setPadding(0, pad, 0, pad);
            t.setOnClickListener((View v) -> { current = f; render(); });
            list.addView(t);
        }
        list.addView(UiUtil.label(this, "Ten most recent files here"));
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT);
        List<File> recent = RecentFiles.topN(current, 10);
        if (recent.isEmpty()) list.addView(UiUtil.text(this, "(no files)", 14, false));
        for (File f : recent) {
            list.addView(UiUtil.text(this, f.getName() + "\n" + fmt.format(new Date(f.lastModified()))
                    + "  " + RecentFiles.humanSize(f.length()), 13, false));
        }
    }

    @Override public void onBackPressed() {
        File root = Environment.getExternalStorageDirectory();
        File parent = current.getParentFile();
        if (!current.equals(root) && parent != null && parent.canRead()) { current = parent; render(); }
        else super.onBackPressed();
    }
}
