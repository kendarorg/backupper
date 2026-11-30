package kbackup.android.ui;

import android.app.Activity;
import android.content.Context;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Tiny helpers for building the (code-only) UI. */
final class UiUtil {
    private UiUtil() {}

    static int dp(Context c, int v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }

    static LinearLayout column(Activity a) {
        LinearLayout l = new LinearLayout(a);
        l.setOrientation(LinearLayout.VERTICAL);
        int p = dp(a, 16);
        l.setPadding(p, p, p, p);
        return l;
    }

    static ScrollView scroll(Activity a, View content) {
        ScrollView s = new ScrollView(a);
        s.setFillViewport(true);
        s.addView(content);
        return s;
    }

    static TextView text(Context c, String t, float sp, boolean bold) {
        TextView v = new TextView(c);
        v.setText(t);
        v.setTextSize(sp);
        if (bold) v.setTypeface(v.getTypeface(), android.graphics.Typeface.BOLD);
        return v;
    }

    static TextView label(Context c, String t) {
        TextView v = text(c, t, 13, true);
        v.setPadding(0, dp(c, 12), 0, 0);
        return v;
    }

    static Button button(Context c, String t, View.OnClickListener l) {
        Button b = new Button(c);
        b.setText(t);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
    }

    static EditText edit(Context c, String value, String hint) {
        EditText e = new EditText(c);
        e.setSingleLine(true);
        e.setText(value);
        e.setHint(hint);
        return e;
    }

    static CheckBox check(Context c, String t, boolean on) {
        CheckBox b = new CheckBox(c);
        b.setText(t);
        b.setChecked(on);
        return b;
    }

    static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        return l;
    }

    static LinearLayout.LayoutParams weight() { return new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f); }
}
