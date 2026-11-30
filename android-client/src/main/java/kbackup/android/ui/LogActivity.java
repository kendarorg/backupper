package kbackup.android.ui;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.List;
import kbackup.android.LocalLog;

/** Local run history (6 months) and the current week's log. */
public class LogActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        setTitle("Logs");
        LinearLayout col = UiUtil.column(this);
        col.addView(UiUtil.text(this, "Run history", 16, true));
        List<String> runs = LocalLog.readSummaries();
        col.addView(UiUtil.text(this, runs.isEmpty() ? "(none)" : String.join("\n\n", runs), 12, false));
        col.addView(UiUtil.label(this, "Log of this week"));
        TextView log = UiUtil.text(this, LocalLog.readTail(30000), 11, false);
        log.setTypeface(Typeface.MONOSPACE);
        log.setTextIsSelectable(true);
        col.addView(log);
        setContentView(UiUtil.scroll(this, col));
    }
}
