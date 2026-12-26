package com.majnioui.tv.prayer;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

public class PrayerScheduler {
    private static final String TAG = "PrayerScheduler";
    public static final String ACTION_PRAYER_ALARM = "com.majnioui.tv.prayer.ACTION_PRAYER_ALARM";
    public static final String ACTION_REFRESH_ALARM = "com.majnioui.tv.prayer.ACTION_REFRESH_ALARM";

    public static final String EXTRA_PRAYER_NAME = "prayer_name";
    public static final String EXTRA_PRAYER_TIME = "prayer_time";
    public static final String EXTRA_PLACE = "place";

    private static final String PREFS_NAME = "prayer_prefs";
    private static final String KEY_DATE = "cached_date";
    private static final String KEY_PLACE = "place";
    private static final String KEY_LOC_LAT = "override_lat";
    private static final String KEY_LOC_LON = "override_lon";
    private static final String KEY_LOC_PLACE = "override_place";
    private static final String KEY_KEMENAG_SYNCED_DATE = "kemenag_synced_date";

    public static void setLocation(Context ctx, double lat, double lon, String place) {
        SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String clean = place == null ? "" : place.trim();
        String prevPlace = prefs.getString(KEY_LOC_PLACE, "");
        String prevBase = prevPlace.replace(" · Kemenag", "").trim();
        boolean cityChanged = !clean.equalsIgnoreCase(prevPlace) && !clean.equalsIgnoreCase(prevBase);
        SharedPreferences.Editor ed = prefs.edit()
                .putString(KEY_LOC_LAT, String.format(Locale.US, "%.5f", lat))
                .putString(KEY_LOC_LON, String.format(Locale.US, "%.5f", lon))
                .putString(KEY_LOC_PLACE, clean);
        if (cityChanged) {
            ed.putString(KEY_PLACE, clean)
                    .remove(KEY_DATE)
                    .remove(KEY_KEMENAG_SYNCED_DATE);
        }
        ed.apply();
        ctx.getApplicationContext().getContentResolver().notifyChange(PrayerProvider.CONTENT_URI, null);
    }

    public static boolean hasSyncedKemenagToday(Context ctx) {
        SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String today = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date());
        return today.equals(prefs.getString(KEY_KEMENAG_SYNCED_DATE, ""));
    }

    public static void markSyncedKemenagDate(Context ctx, String day) {
        ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_KEMENAG_SYNCED_DATE, day == null ? "" : day).apply();
    }

    public static String latitude(Context ctx) {
        SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String v = prefs.getString(KEY_LOC_LAT, "");
        return v.isEmpty() ? ctx.getString(R.string.latitude) : v;
    }

    public static String longitude(Context ctx) {
        SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String v = prefs.getString(KEY_LOC_LON, "");
        return v.isEmpty() ? ctx.getString(R.string.longitude) : v;
    }

    public static String place(Context ctx) {
        SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String v = prefs.getString(KEY_LOC_PLACE, "");
        return v.isEmpty() ? ctx.getString(R.string.place) : v;
    }

    public static final String[] NAMES = {"Fajr", "Sunrise", "Dhuhr", "Asr", "Maghrib", "Isha"};
    public static final int[] NAME_RES = {
            R.string.prayer_fajr,
            R.string.prayer_sunrise,
            R.string.prayer_dhuhr,
            R.string.prayer_asr,
            R.string.prayer_maghrib,
            R.string.prayer_isha
    };
    public static final String[] ARABIC = {"الفجر", "الشروق", "الظهر", "العصر", "المغرب", "العشاء"};
    public static final int[] ICONS = {
            R.drawable.ic_fajr,
            R.drawable.ic_sunrise,
            R.drawable.ic_dhuhr,
            R.drawable.ic_asr,
            R.drawable.ic_maghrib,
            R.drawable.ic_isha
    };

    private static final String[] HIJRI_MONTHS_ID = {
            "", "Muharram", "Safar", "Rabiul Awal", "Rabiul Akhir",
            "Jumadil Awal", "Jumadil Akhir", "Rajab", "Sya'ban",
            "Ramadhan", "Syawal", "Zulkaidah", "Zulhijjah"
    };

    public static String formatHijriId(String day, int monthNum, String fallbackMonth, String year) {
        String month = (monthNum >= 1 && monthNum <= 12) ? HIJRI_MONTHS_ID[monthNum] : fallbackMonth;
        return day + " " + month + " " + year + " H";
    }

    public static void saveHijri(Context ctx, String hijriStr) {
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        prefs.edit().putString("hijri_str", hijriStr).apply();
        ctx.getContentResolver().notifyChange(PrayerProvider.CONTENT_URI, null);
    }

    public static int getPrayerIndex(String name) {
        if (name == null) return -1;
        for (int i = 0; i < NAMES.length; i++) {
            if (NAMES[i].equalsIgnoreCase(name)) return i;
        }
        return -1;
    }

    public static void saveTimingsAndSchedule(Context ctx, String day, String[] names, String[] times, int[] minutes, String place) {
        saveTimingsAndSchedule(ctx, day, names, times, minutes, place, null, -1);
    }

    public static void saveTimingsAndSchedule(Context ctx, String day, String[] names, String[] times, int[] minutes,
                                              String place, String exactImsak, int exactImsakMin) {
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        SharedPreferences.Editor editor = prefs.edit();
        editor.putString(KEY_DATE, day);
        editor.putString(KEY_PLACE, place);
        for (int i = 0; i < names.length; i++) {
            editor.putString("time_" + names[i], times[i]);
            editor.putInt("min_" + names[i], minutes[i]);
        }
        if (exactImsak != null && !exactImsak.isEmpty() && exactImsakMin >= 0) {
            editor.putString("time_Imsak", exactImsak);
            editor.putInt("min_Imsak", exactImsakMin);
        } else {
            editor.remove("time_Imsak");
            editor.remove("min_Imsak");
        }
        editor.apply();
        ctx.getContentResolver().notifyChange(PrayerProvider.CONTENT_URI, null);

        if (ctx.getResources().getBoolean(R.bool.reminders)) {
            scheduleNext(ctx);
        } else {
            cancel(ctx);
        }
    }

    public static void cancel(Context ctx) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;

        Intent pIntent = new Intent(ctx, PrayerReceiver.class);
        pIntent.setAction(ACTION_PRAYER_ALARM);
        PendingIntent pPi = PendingIntent.getBroadcast(
                ctx,
                1001,
                pIntent,
                PendingIntent.FLAG_NO_CREATE | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0)
        );
        if (pPi != null) {
            am.cancel(pPi);
            pPi.cancel();
        }

        Intent rIntent = new Intent(ctx, PrayerReceiver.class);
        rIntent.setAction(ACTION_REFRESH_ALARM);
        PendingIntent rPi = PendingIntent.getBroadcast(
                ctx,
                1002,
                rIntent,
                PendingIntent.FLAG_NO_CREATE | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0)
        );
        if (rPi != null) {
            am.cancel(rPi);
            rPi.cancel();
        }
        Log.i(TAG, "All prayer reminder alarms cancelled");
    }

    public static void scheduleNext(Context ctx) {
        if (!ctx.getResources().getBoolean(R.bool.reminders)) {
            cancel(ctx);
            return;
        }

        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String savedDate = prefs.getString(KEY_DATE, "");
        String today = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date());

        if (!today.equals(savedDate)) {
            // Data for today is not available yet, fetch in background
            fetchTimingsAndSchedule(ctx);
            return;
        }

        String place = prefs.getString(KEY_PLACE, ctx.getString(R.string.place));
        int[] minutes = new int[NAMES.length];
        String[] times = new String[NAMES.length];
        for (int i = 0; i < NAMES.length; i++) {
            minutes[i] = prefs.getInt("min_" + NAMES[i], -1);
            times[i] = prefs.getString("time_" + NAMES[i], "");
        }

        Calendar now = Calendar.getInstance();
        int nowMinute = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE);
        int nextIdx = -1;
        boolean nextIsImsak = false;
        int savedImsakMin = prefs.getInt("min_Imsak", -1);
        String savedImsakTime = prefs.getString("time_Imsak", "");
        int imsakMin = savedImsakMin >= 0 ? savedImsakMin : (minutes[0] >= 10 ? minutes[0] - 10 : -1);

        if (imsakMin > nowMinute) {
            nextIsImsak = true;
        } else {
            // Skip index 1 (Sunrise), only check prayer times
            for (int i = 0; i < NAMES.length; i++) {
                if (i == 1) continue;
                if (minutes[i] > nowMinute) {
                    nextIdx = i;
                    break;
                }
            }
        }

        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;

        if (nextIsImsak || nextIdx >= 0) {
            int targetMin = nextIsImsak ? imsakMin : minutes[nextIdx];
            String targetName = nextIsImsak ? "Imsak" : NAMES[nextIdx];
            String targetTime = nextIsImsak
                    ? (!savedImsakTime.isEmpty() ? savedImsakTime
                        : String.format(Locale.ROOT, "%02d:%02d", imsakMin / 60, imsakMin % 60))
                    : times[nextIdx];

            Calendar target = (Calendar) now.clone();
            target.set(Calendar.HOUR_OF_DAY, targetMin / 60);
            target.set(Calendar.MINUTE, targetMin % 60);
            target.set(Calendar.SECOND, 0);
            target.set(Calendar.MILLISECOND, 0);

            long triggerAtMillis = target.getTimeInMillis();
            Log.i(TAG, "Scheduling alarm for " + targetName + " (" + targetTime + ") at " + target.getTime());

            Intent intent = new Intent(ctx, PrayerReceiver.class);
            intent.setAction(ACTION_PRAYER_ALARM);
            intent.putExtra(EXTRA_PRAYER_NAME, targetName);
            intent.putExtra(EXTRA_PRAYER_TIME, targetTime);
            intent.putExtra(EXTRA_PLACE, place);

            PendingIntent pi = PendingIntent.getBroadcast(
                    ctx,
                    1001,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0)
            );

            setAlarm(am, triggerAtMillis, pi);
        } else {
            // All prayers for today have passed. Schedule refresh at 00:05 tomorrow morning
            Calendar target = (Calendar) now.clone();
            target.add(Calendar.DAY_OF_YEAR, 1);
            target.set(Calendar.HOUR_OF_DAY, 0);
            target.set(Calendar.MINUTE, 5);
            target.set(Calendar.SECOND, 0);
            target.set(Calendar.MILLISECOND, 0);

            Log.i(TAG, "All prayers passed for today. Scheduling daily refresh at " + target.getTime());

            Intent intent = new Intent(ctx, PrayerReceiver.class);
            intent.setAction(ACTION_REFRESH_ALARM);

            PendingIntent pi = PendingIntent.getBroadcast(
                    ctx,
                    1002,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0)
            );

            setAlarm(am, target.getTimeInMillis(), pi);
        }
    }

    private static void setAlarm(AlarmManager am, long triggerAtMillis, PendingIntent pi) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (am.canScheduleExactAlarms()) {
                try {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi);
                    return;
                } catch (SecurityException e) {
                    Log.w(TAG, "Exact alarm disallowed at runtime, falling back: " + e);
                }
            }
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi);
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi);
        } else {
            am.setExact(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi);
        }
    }

    /** A failed fetch tries again in 15 minutes; without it reminders stop until the app is opened. */
    private static void retryRefresh(Context ctx) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Intent intent = new Intent(ctx, PrayerReceiver.class);
        intent.setAction(ACTION_REFRESH_ALARM);
        PendingIntent pi = PendingIntent.getBroadcast(
                ctx,
                1002,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0)
        );
        setAlarm(am, System.currentTimeMillis() + 15 * 60_000L, pi);
    }

    public static void fetchTimingsAndSchedule(Context ctx) {
        if (!ctx.getResources().getBoolean(R.bool.reminders)) {
            cancel(ctx);
            return;
        }
        if (hasSyncedKemenagToday(ctx)) {
            Log.i(TAG, "Skipping AlAdhan fetch because official Kemenag times are already synced for today");
            scheduleNext(ctx);
            return;
        }

        new Thread(() -> {
            try {
                Context appContext = ctx.getApplicationContext();
                if (hasSyncedKemenagToday(appContext)) {
                    scheduleNext(appContext);
                    return;
                }
                String day = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date());
                String dayParam = new SimpleDateFormat("dd-MM-yyyy", Locale.ROOT).format(new Date());
                String method = "20"; // Official Kemenag RI calculation method
                String url = "https://api.aladhan.com/v1/timings/" + dayParam
                        + "?latitude=" + latitude(appContext)
                        + "&longitude=" + longitude(appContext)
                        + "&method=" + method
                        + "&school=" + appContext.getString(R.string.school);

                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(10000);
                c.setReadTimeout(10000);
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                try (InputStream in = c.getInputStream()) {
                    byte[] buf = new byte[4096];
                    for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                } finally {
                    c.disconnect();
                }

                JSONObject json = new JSONObject(out.toString("UTF-8"));
                JSONObject data = json.getJSONObject("data");
                JSONObject t = data.getJSONObject("timings");

                int[] minutes = new int[NAMES.length];
                String[] times = new String[NAMES.length];
                for (int i = 0; i < NAMES.length; i++) {
                    String v = t.getString(NAMES[i]).trim();
                    int sp = v.indexOf(' ');
                    if (sp > 0) v = v.substring(0, sp);
                    times[i] = v;
                    minutes[i] = Integer.parseInt(v.substring(0, 2)) * 60 + Integer.parseInt(v.substring(3, 5));
                }

                if (hasSyncedKemenagToday(appContext)) {
                    Log.i(TAG, "Ignoring AlAdhan result; official Kemenag sync arrived while fetching");
                    scheduleNext(appContext);
                    return;
                }
                saveTimingsAndSchedule(appContext, day, NAMES, times, minutes, place(appContext));
                try {
                    JSONObject hijri = data.getJSONObject("date").getJSONObject("hijri");
                    int hm = hijri.getJSONObject("month").optInt("number", 0);
                    saveHijri(appContext, formatHijriId(hijri.getString("day"), hm,
                            hijri.getJSONObject("month").getString("en"), hijri.getString("year")));
                } catch (Exception ignored) {
                }
                Log.i(TAG, "Background fetch and schedule successful for " + day);
            } catch (Exception e) {
                Log.w(TAG, "Background fetch error: " + e);
                retryRefresh(ctx.getApplicationContext());
            }
        }).start();
    }
}
