package com.majnioui.tv.prayer;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Read-only provider exposing today's cached prayer times to the CleanYourTV Home screen.
 * No secrets or private data: only city name, date, and the five daily prayer times.
 */
public class PrayerProvider extends ContentProvider {
    public static final String AUTHORITY = "com.majnioui.tv.prayer.provider";
    public static final Uri CONTENT_URI = Uri.parse("content://" + AUTHORITY + "/today");

    private static final String[] COLUMNS = {
            "place", "date", "hijri",
            "fajr", "sunrise", "dhuhr", "asr", "maghrib", "isha",
            "min_fajr", "min_sunrise", "min_dhuhr", "min_asr", "min_maghrib", "min_isha",
            "accent"
    };

    private static volatile long lastFetchAttempt;

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        Context ctx = getContext();
        MatrixCursor cursor = new MatrixCursor(COLUMNS);
        if (ctx == null) return cursor;

        SharedPreferences prefs = ctx.getSharedPreferences("prayer_prefs", Context.MODE_PRIVATE);
        String savedDate = prefs.getString("cached_date", "");
        String today = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date());

        if (!today.equals(savedDate)) {
            long now = System.currentTimeMillis();
            if (now - lastFetchAttempt > 60_000L) {
                lastFetchAttempt = now;
                PrayerScheduler.fetchTimingsAndSchedule(ctx);
            }
        }

        String fajr = prefs.getString("time_Fajr", "");
        if (!fajr.isEmpty()) {
            cursor.addRow(new Object[] {
                    prefs.getString("place", ctx.getString(R.string.place)),
                    savedDate,
                    prefs.getString("hijri_str", ""),
                    fajr,
                    prefs.getString("time_Sunrise", ""),
                    prefs.getString("time_Dhuhr", ""),
                    prefs.getString("time_Asr", ""),
                    prefs.getString("time_Maghrib", ""),
                    prefs.getString("time_Isha", ""),
                    prefs.getInt("min_Fajr", -1),
                    prefs.getInt("min_Sunrise", -1),
                    prefs.getInt("min_Dhuhr", -1),
                    prefs.getInt("min_Asr", -1),
                    prefs.getInt("min_Maghrib", -1),
                    prefs.getInt("min_Isha", -1),
                    ctx.getColor(R.color.accent)
            });
        }
        return cursor;
    }

    @Override
    public String getType(Uri uri) {
        return "vnd.android.cursor.item/vnd." + AUTHORITY + ".today";
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }
}
