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
            int preMin = intent.getIntExtra(ShowReminders.EXTRA_PRE_MINUTES, 0);
            boolean autoSwitch = intent.getBooleanExtra(ShowReminders.EXTRA_AUTO_SWITCH,
                    PopupDurations.autoSwitchChannel(context));
            Log.i(TAG, "Firing show reminder #" + id + " (pre=" + preMin + "m, auto=" + autoSwitch + "): " + title + " (" + channel + ")");
            ShowReminderOverlayService.show(context, title, channel, time, silent, preMin, autoSwitch);
            // Keep the reminder alive after the pre-alert (-5m) so the exact showtime alert still fires!
            if (id > 0 && preMin <= 0) ShowReminders.remove(context, id);
        }
    }
}
