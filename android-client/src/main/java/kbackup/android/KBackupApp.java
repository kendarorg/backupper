package kbackup.android;

import android.app.Application;

public class KBackupApp extends Application {
    @Override public void onCreate() {
        super.onCreate();
        LocalLog.init(this);
        Notifier.createChannels(this);
        Scheduler.scheduleAll(this);
    }
}
