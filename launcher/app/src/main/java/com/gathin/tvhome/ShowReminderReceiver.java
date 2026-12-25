package com.gathin.tvhome;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

public class ShowReminderReceiver extends BroadcastReceiver {
    private static final String TAG = "ShowReminders";

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent != null ? intent.getAction() : null;
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_TIME_CHANGED.equals(action)
                || Intent.ACTION_TIMEZONE_CHANGED.equals(action)) {
            ShowReminders.rescheduleAll(context);
            return;
        }
        if (ShowReminders.ACTION_FIRE.equals(action)) {
            int id = intent.getIntExtra(ShowReminders.EXTRA_ID, 0);
            String title = intent.getStringExtra(ShowReminders.EXTRA_TITLE);
            String channel = intent.getStringExtra(ShowReminders.EXTRA_CHANNEL);
            String time = intent.getStringExtra(ShowReminders.EXTRA_TIME);
            boolean silent = intent.getBooleanExtra(ShowReminders.EXTRA_SILENT, false);
            Log.i(TAG, "Firing show reminder #" + id + ": " + title + " (" + channel + ")");
            ShowReminderOverlayService.show(context, title, channel, time, silent);
            if (id > 0) ShowReminders.remove(context, id);
        }
    }
}
