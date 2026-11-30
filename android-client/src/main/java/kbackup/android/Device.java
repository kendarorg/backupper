package kbackup.android;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.BatteryManager;
import android.os.Environment;
import android.os.PowerManager;
import kbackup.android.logic.MissedRunPolicy;

/** Queries of current device state. */
public final class Device {
    private Device() {}

    /** "On Wi-Fi" is evaluated as an unmetered network, the same notion WorkManager's UNMETERED constraint uses. */
    public static boolean onUnmetered(Context c) {
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        Network n = cm.getActiveNetwork();
        if (n == null) return false;
        NetworkCapabilities caps = cm.getNetworkCapabilities(n);
        return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
    }

    public static boolean isCharging(Context c) {
        return c.getSystemService(BatteryManager.class).isCharging();
    }

    public static MissedRunPolicy.Conditions conditions(Context c) {
        return new MissedRunPolicy.Conditions(onUnmetered(c), isCharging(c));
    }

    public static boolean hasAllFilesAccess() { return Environment.isExternalStorageManager(); }

    public static boolean ignoresBatteryOptimizations(Context c) {
        return c.getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(c.getPackageName());
    }
}
