package kbackup.android;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import java.util.UUID;
import kbackup.common.client.ClientConfig;
import kbackup.common.protocol.Protocol;

/** Server / login settings persisted locally (plan 12.1). */
public final class Settings {
    private final SharedPreferences p;

    public Settings(Context c) { p = c.getApplicationContext().getSharedPreferences("kbackup-settings", Context.MODE_PRIVATE); }

    public String host() { return p.getString("host", ""); }
    public int port() { return p.getInt("port", Protocol.DEFAULT_PORT); }
    public String user() { return p.getString("user", ""); }
    public String password() { return p.getString("password", ""); }

    /** Device ID, generated from the model name on first use and then persisted. */
    public synchronized String deviceId() {
        String id = p.getString("deviceId", "");
        if (id.isEmpty()) {
            String model = Build.MODEL == null ? "android" : Build.MODEL.replaceAll("[^A-Za-z0-9_-]", "-");
            id = model + "-" + UUID.randomUUID().toString().substring(0, 4);
            p.edit().putString("deviceId", id).apply();
        }
        return id;
    }

    public void save(String host, int port, String user, String password, String deviceId) {
        p.edit().putString("host", host.trim()).putInt("port", port).putString("user", user.trim())
                .putString("password", password).putString("deviceId", deviceId.trim()).apply();
    }

    public boolean isConfigured() { return !host().isEmpty() && !user().isEmpty(); }

    public boolean batteryPromptShown() { return p.getBoolean("batteryPromptShown", false); }
    public void setBatteryPromptShown() { p.edit().putBoolean("batteryPromptShown", true).apply(); }

    public ClientConfig toClientConfig() {
        return new ClientConfig().server(host(), port()).credentials(user(), password(), deviceId()).parallelism(4);
    }
}
