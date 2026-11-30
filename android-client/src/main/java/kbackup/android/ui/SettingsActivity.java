package kbackup.android.ui;

import android.app.Activity;
import android.os.Bundle;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.List;
import kbackup.android.Settings;
import kbackup.common.client.ClientConfig;
import kbackup.common.client.ControlConnection;
import kbackup.common.model.Target;

/** Server / user / device ID settings with a login test (plan 12.1). */
public class SettingsActivity extends Activity {
    private EditText host, port, user, password, device;
    private TextView status;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        setTitle("Server settings");
        Settings s = new Settings(this);
        LinearLayout col = UiUtil.column(this);
        col.addView(UiUtil.label(this, "Server host"));
        host = UiUtil.edit(this, s.host(), "backup.example.lan");
        col.addView(host);
        col.addView(UiUtil.label(this, "Port"));
        port = UiUtil.edit(this, Integer.toString(s.port()), "8765");
        port.setInputType(InputType.TYPE_CLASS_NUMBER);
        col.addView(port);
        col.addView(UiUtil.label(this, "User"));
        user = UiUtil.edit(this, s.user(), "user");
        col.addView(user);
        col.addView(UiUtil.label(this, "Password"));
        password = UiUtil.edit(this, s.password(), "password");
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        col.addView(password);
        col.addView(UiUtil.label(this, "Device ID (identifies this phone on the server)"));
        device = UiUtil.edit(this, s.deviceId(), "device id");
        col.addView(device);
        col.addView(UiUtil.button(this, "Save and test login", v -> saveAndTest()));
        status = UiUtil.text(this, "", 14, false);
        col.addView(status);
        setContentView(UiUtil.scroll(this, col));
    }

    private void saveAndTest() {
        int p;
        try { p = Integer.parseInt(port.getText().toString().trim()); } catch (NumberFormatException e) { status.setText("Invalid port"); return; }
        if (host.getText().toString().trim().isEmpty() || user.getText().toString().trim().isEmpty()
                || device.getText().toString().trim().isEmpty()) { status.setText("Host, user and device ID are required"); return; }
        Settings s = new Settings(this);
        s.save(host.getText().toString(), p, user.getText().toString(), password.getText().toString(), device.getText().toString());
        status.setText("Saved. Testing login...");
        final ClientConfig cfg = s.toClientConfig();
        new Thread(() -> {
            String result;
            try (ControlConnection c = ControlConnection.open(cfg)) {
                List<Target> ts = c.listTargets();
                result = "Login OK. " + ts.size() + " target(s) available.";
            } catch (Exception e) {
                result = "Login failed: " + e.getMessage();
            }
            final String r = result;
            runOnUiThread(() -> status.setText(r));
        }, "kbackup-login-test").start();
    }
}
