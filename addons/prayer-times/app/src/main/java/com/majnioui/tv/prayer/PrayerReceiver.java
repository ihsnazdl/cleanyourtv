package com.majnioui.tv.prayer;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

public class PrayerReceiver extends BroadcastReceiver {
    private static final String TAG = "PrayerReceiver";
    public static final String ACTION_PREVIEW_ALARM = "com.majnioui.tv.prayer.ACTION_PREVIEW_ALARM";
    public static final String ACTION_SET_LOCATION = "com.majnioui.tv.prayer.ACTION_SET_LOCATION";

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent != null ? intent.getAction() : null;
        Log.i(TAG, "onReceive: " + action);

        if (ACTION_SET_LOCATION.equals(action)) {
            double lat = intent.getDoubleExtra("lat", Double.NaN);
            double lon = intent.getDoubleExtra("lon", Double.NaN);
            String place = intent.getStringExtra("place");
            if (!Double.isNaN(lat) && !Double.isNaN(lon) && place != null && !place.trim().isEmpty()) {
                PrayerScheduler.setLocation(context, lat, lon, place);
                PrayerScheduler.fetchTimingsAndSchedule(context);
            }
            return;
        }

        if (ACTION_PREVIEW_ALARM.equals(action)) {
            String name = intent.getStringExtra(PrayerScheduler.EXTRA_PRAYER_NAME);
            String time = intent.getStringExtra(PrayerScheduler.EXTRA_PRAYER_TIME);
            String place = intent.getStringExtra(PrayerScheduler.EXTRA_PLACE);
            PrayerOverlayService.show(context, name, time, place, true);
            return;
        }

        if (!context.getResources().getBoolean(R.bool.reminders)) {
            Log.i(TAG, "Reminders are disabled in config.xml");
            PrayerScheduler.cancel(context);
            return;
        }

        if (PrayerScheduler.ACTION_REFRESH_ALARM.equals(action)) {
            PrayerScheduler.fetchTimingsAndSchedule(context);
            return;
        }

        if (PrayerScheduler.ACTION_PRAYER_ALARM.equals(action)) {
            String name = intent.getStringExtra(PrayerScheduler.EXTRA_PRAYER_NAME);
            String time = intent.getStringExtra(PrayerScheduler.EXTRA_PRAYER_TIME);
            String place = intent.getStringExtra(PrayerScheduler.EXTRA_PLACE);
            if (name == null) name = "Fajr";
            if (time == null) time = "";
            if (place == null) place = context.getString(R.string.place);

            // Launch non-intrusive dark frosted / liquid glass overlay popup (45s, bottom-right)
            // Works reliably over Sparkle TV / YouTube / Netflix without stealing focus or pausing playback.
            try {
                PrayerOverlayService.show(context, name, time, place, false);
            } catch (Exception e) {
                Log.w(TAG, "Overlay service start failed, falling back to activity: " + e);
                try {
                    Intent popup = new Intent(context, PrayerAlertActivity.class);
                    popup.putExtra(PrayerScheduler.EXTRA_PRAYER_NAME, name);
                    popup.putExtra(PrayerScheduler.EXTRA_PRAYER_TIME, time);
                    popup.putExtra(PrayerScheduler.EXTRA_PLACE, place);
                    popup.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    context.startActivity(popup);
                } catch (Exception ex) {
                    Log.w(TAG, "Fallback alert activity error: " + ex);
                }
            }

            // Schedule next prayer
            PrayerScheduler.scheduleNext(context);
        }
    }
}
