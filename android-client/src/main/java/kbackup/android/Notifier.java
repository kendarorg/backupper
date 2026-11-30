package kbackup.android;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import kbackup.android.ui.MainActivity;

/** Notification channels and builders (plan 12.3 / 14). */
public final class Notifier {
    public static final String CH_PROGRESS = "progress";
    public static final String CH_ALERT = "alerts";
    public static final int ID_PROGRESS = 1001;

    private Notifier() {}

    public static void createChannels(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CH_PROGRESS, "Backup progress", NotificationManager.IMPORTANCE_LOW));
        nm.createNotificationChannel(new NotificationChannel(CH_ALERT, "Failed or missed backups", NotificationManager.IMPORTANCE_DEFAULT));
    }

    private static PendingIntent openApp(Context c) {
        Intent i = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(c, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** Ongoing progress notification with a Cancel action. percent &lt; 0 means indeterminate. */
    public static Notification progress(Context c, String title, String text, int percent) {
        Intent cancel = new Intent(c, CancelReceiver.class);
        PendingIntent pi = PendingIntent.getBroadcast(c, 1, cancel, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(c, CH_PROGRESS)
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openApp(c));
        b.addAction(0, "Cancel", pi);
        if (percent >= 0) b.setProgress(100, percent, false); else b.setProgress(0, 0, true);
        return b.build();
    }

    public static void updateProgress(Context c, String title, String text, int percent) {
        c.getSystemService(NotificationManager.class).notify(ID_PROGRESS, progress(c, title, text, percent));
    }

    /** Failed / missed notification. Same key replaces the previous one for a job. */
    public static void alert(Context c, String key, String title, String text) {
        Notification n = new Notification.Builder(c, CH_ALERT)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(openApp(c))
                .build();
        try {
            c.getSystemService(NotificationManager.class).notify(key.hashCode(), n);
        } catch (SecurityException ignored) { /* POST_NOTIFICATIONS denied */ }
    }
}
