package kbackup.android;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Handles the Cancel action of the progress notification. */
public class CancelReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) { RunCoordinator.cancelCurrent(); }
}
