package kbackup.android;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

/** Periodic and condition-triggered missed-run check (charging started / unmetered network connected). */
public class MissedRunWorker extends Worker {
    public MissedRunWorker(@NonNull Context context, @NonNull WorkerParameters params) { super(context, params); }

    @NonNull @Override public Result doWork() {
        Context c = getApplicationContext();
        MissedRunChecker.check(c);
        Scheduler.rearmTriggers(c);
        return Result.success();
    }
}
