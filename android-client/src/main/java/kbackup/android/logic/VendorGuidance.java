package kbackup.android.logic;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Vendor-specific advice to keep background backups alive (plan 12.3). */
public final class VendorGuidance {
    public static final String MORE_INFO_URL = "https://dontkillmyapp.com";

    public final String vendor;
    public final List<String> steps;
    /** True when vendor skins are known to kill background work beyond stock Android. */
    public final boolean aggressive;

    private VendorGuidance(String vendor, boolean aggressive, String... steps) {
        this.vendor = vendor; this.aggressive = aggressive; this.steps = Arrays.asList(steps);
    }

    public static VendorGuidance forDevice(String manufacturer, String brand) {
        String m = norm(manufacturer), b = norm(brand);
        String key = m.isEmpty() ? b : m;
        if (has(key, b, "samsung")) return new VendorGuidance("Samsung", true,
                "Settings > Battery (Device care) > Background usage limits: remove this app from 'Sleeping apps' and 'Deep sleeping apps'.",
                "Turn off 'Put unused apps to sleep' or add this app to 'Never sleeping apps'.",
                "Settings > Apps > this app > Battery: choose 'Unrestricted'.");
        if (has(key, b, "xiaomi", "redmi", "poco")) return new VendorGuidance("Xiaomi / Redmi / POCO (MIUI, HyperOS)", true,
                "Settings > Apps > Manage apps > this app > Autostart: enable.",
                "Same screen > Battery saver: choose 'No restrictions'.",
                "Open the Recents screen, long-press this app's card and tap the lock icon so it is not cleared.");
        if (has(key, b, "huawei", "honor")) return new VendorGuidance("Huawei / Honor (EMUI, MagicOS)", true,
                "Settings > Apps > App launch > this app: set to 'Manage manually' and enable Auto-launch, Secondary launch and Run in background.",
                "Settings > Battery: disable 'Power-intensive prompt' optimisations for this app.",
                "Lock the app in the Recents screen.");
        if (has(key, b, "oppo", "realme", "oneplus")) return new VendorGuidance("Oppo / Realme / OnePlus (ColorOS, OxygenOS)", true,
                "Settings > Apps > App management > this app > Battery usage: allow background activity.",
                "Same screen: enable 'Auto-launch' / 'Allow auto start'.",
                "Settings > Battery > disable 'Sleep standby optimisation' / 'Intelligent control' for this app. Lock the app in Recents.");
        if (has(key, b, "vivo", "iqoo")) return new VendorGuidance("Vivo / iQOO (Funtouch, OriginOS)", true,
                "Settings > Battery > Background power consumption management: set this app to 'Allow high power consumption'.",
                "i Manager > App manager > Autostart: enable for this app.");
        if (has(key, b, "asus")) return new VendorGuidance("Asus (ZenUI)", true,
                "Mobile Manager > Autostart manager: allow this app.",
                "Settings > Battery > PowerMaster: exclude this app from power saving.");
        if (has(key, b, "nokia", "hmd")) return new VendorGuidance("Nokia / HMD", true,
                "Settings > Battery > Adaptive battery: switch off, or set this app to Unrestricted.");
        if (has(key, b, "sony")) return new VendorGuidance("Sony", false,
                "Settings > Battery > STAMINA mode: add this app to the exceptions or turn STAMINA off.");
        if (has(key, b, "motorola", "lenovo")) return new VendorGuidance("Motorola / Lenovo", false,
                "Settings > Apps > this app > Battery: choose 'Unrestricted'.");
        return new VendorGuidance("Android", false,
                "Settings > Apps > this app > Battery: choose 'Unrestricted' (or 'Not optimised').",
                "If backups still do not run on schedule, see " + MORE_INFO_URL + " for your device.");
    }

    private static boolean has(String key, String brand, String... names) {
        for (String n : names) if (key.contains(n) || brand.contains(n)) return true;
        return false;
    }

    private static String norm(String s) { return s == null ? "" : s.toLowerCase(Locale.ROOT).trim(); }

    public String asText() {
        StringBuilder sb = new StringBuilder(vendor).append(":\n");
        for (int i = 0; i < steps.size(); i++) sb.append(i + 1).append(". ").append(steps.get(i)).append('\n');
        if (aggressive) sb.append("\nMore: ").append(MORE_INFO_URL);
        return sb.toString();
    }
}
