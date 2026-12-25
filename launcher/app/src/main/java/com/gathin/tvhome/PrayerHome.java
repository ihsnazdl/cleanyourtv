package com.gathin.tvhome;

import android.content.Context;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;

import java.util.Calendar;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Reads today's prayer times from the Prayer Times add-on's read-only ContentProvider
 * (content://com.majnioui.tv.prayer.provider/today) on a background thread and updates
 * the right-side Home panel without giving the launcher network access.
 */
final class PrayerHome {
    static final Uri CONTENT_URI = Uri.parse("content://com.majnioui.tv.prayer.provider/today");
    private static final String[] LABELS_ID = {"Subuh", "Syuruq", "Dzuhur", "Ashar", "Maghrib", "Isya"};
    private static final int[] FIVE_PRAYERS = {0, 2, 3, 4, 5};
    private static final int DEFAULT_ACCENT = 0xFF2BB673;

    private static final String[] HIJRI_MONTHS_ID = {
            "", "Muharram", "Safar", "Rabiul Awal", "Rabiul Akhir",
            "Jumadil Awal", "Jumadil Akhir", "Rajab", "Sya'ban",
            "Ramadhan", "Syawal", "Zulkaidah", "Zulhijjah"
    };

    static final class Data {
        final String place;
        final String date;
        final String hijri;
        final String[] times;
        final int[] minutes;
        final int accent;

        Data(String place, String date, String hijri, String[] times, int[] minutes, int accent) {
            this.place = place;
            this.date = date;
            this.hijri = hijri;
            this.times = times;
            this.minutes = minutes;
            this.accent = accent;
        }
    }

    private final Context appContext;
    private final Handler mainHandler;
    private final Runnable onChange;
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tvhome-prayer");
        t.setDaemon(true);
        return t;
    });
    private final ContentObserver observer;
    private volatile Data cached;
    private boolean observing;

    PrayerHome(Context ctx, Handler handler, Runnable onChange) {
        this.appContext = ctx.getApplicationContext();
        this.mainHandler = handler;
        this.onChange = onChange;
        this.observer = new ContentObserver(handler) {
            @Override
            public void onChange(boolean selfChange) {
                read();
            }
        };
    }

    Data data() {
        return cached;
    }

    void start() {
        if (!observing) {
            try {
                appContext.getContentResolver().registerContentObserver(CONTENT_URI, true, observer);
                observing = true;
            } catch (Exception ignored) {
            }
        }
        read();
    }

    void stop() {
        if (observing) {
            try {
                appContext.getContentResolver().unregisterContentObserver(observer);
            } catch (Exception ignored) {
            }
            observing = false;
        }
    }

    void shutdown() {
        stop();
        io.shutdownNow();
    }

    void read() {
        if (io.isShutdown()) return;
        io.execute(() -> {
            Data loaded = null;
            try (Cursor c = appContext.getContentResolver().query(CONTENT_URI, null, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    String place = getStr(c, "place", "");
                    String date = getStr(c, "date", "");
                    String hijri = getStr(c, "hijri", "");
                    String[] times = {
                            getStr(c, "fajr", ""),
                            getStr(c, "sunrise", ""),
                            getStr(c, "dhuhr", ""),
                            getStr(c, "asr", ""),
                            getStr(c, "maghrib", ""),
                            getStr(c, "isha", "")
                    };
                    int[] minutes = {
                            getInt(c, "min_fajr", -1),
                            getInt(c, "min_sunrise", -1),
                            getInt(c, "min_dhuhr", -1),
                            getInt(c, "min_asr", -1),
                            getInt(c, "min_maghrib", -1),
                            getInt(c, "min_isha", -1)
                    };
                    int accent = getInt(c, "accent", DEFAULT_ACCENT);
                    if (!times[0].isEmpty()) {
                        loaded = new Data(place, date, hijri, times, minutes, accent);
                    }
                }
            } catch (Exception ignored) {
            }
            cached = loaded;
            mainHandler.post(onChange);
        });
    }

    static final int IMSAK_INDEX = -2;

    static String imsakTime(Data d) {
        if (d == null || d.minutes == null || d.minutes.length == 0 || d.minutes[0] < 10) return "";
        int im = d.minutes[0] - 10;
        return String.format(java.util.Locale.ROOT, "%02d:%02d", im / 60, im % 60);
    }

    static int nextPrayerIndex(Data d, int nowMinute) {
        if (d.minutes[0] >= 10 && (d.minutes[0] - 10) > nowMinute) return IMSAK_INDEX;
        for (int idx : FIVE_PRAYERS) {
            if (d.minutes[idx] > nowMinute) return idx;
        }
        return -1;
    }

    static String label(int idx) {
        if (idx == IMSAK_INDEX) return "Imsak";
        return idx >= 0 && idx < LABELS_ID.length ? LABELS_ID[idx] : "";
    }

    static String countdownText(Data d, int nowMinute) {
        int nextIdx = nextPrayerIndex(d, nowMinute);
        if (nextIdx == IMSAK_INDEX) {
            int left = (d.minutes[0] - 10) - nowMinute;
            if (left >= 60) {
                int h = left / 60;
                int m = left % 60;
                return m == 0 ? "dalam " + h + " jam" : "dalam " + h + "j " + m + "m";
            }
            return "dalam " + left + " menit";
        }
        if (nextIdx >= 0) {
            int left = d.minutes[nextIdx] - nowMinute;
            if (left >= 60) {
                int h = left / 60;
                int m = left % 60;
                return m == 0 ? "dalam " + h + " jam" : "dalam " + h + "j " + m + "m";
            }
            return "dalam " + left + " menit";
        }
        String im = imsakTime(d);
        return im.isEmpty() ? "Subuh besok · " + d.times[0] : "Imsak besok · " + im + " · Subuh " + d.times[0];
    }

    static String headlineText(Data d, int nowMinute) {
        int nextIdx = nextPrayerIndex(d, nowMinute);
        if (nextIdx == IMSAK_INDEX) {
            return "Imsak  " + imsakTime(d);
        }
        if (nextIdx >= 0) {
            return label(nextIdx) + "  " + d.times[nextIdx];
        }
        return "Subuh  " + d.times[0];
    }

    static CharSequence formatRow(Data d, int[] indices, int highlightIdx) {
        return formatRow(d, indices, highlightIdx, false, d.accent != 0 ? d.accent : DEFAULT_ACCENT);
    }

    static CharSequence formatRow(Data d, int[] indices, int highlightIdx, boolean darkInk) {
        return formatRow(d, indices, highlightIdx, darkInk,
                darkInk ? 0xFF035431 : (d.accent != 0 ? d.accent : DEFAULT_ACCENT));
    }

    static CharSequence formatRow(Data d, int[] indices, int highlightIdx, boolean darkInk, int accentColor) {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        int dim = darkInk ? 0xD90B0F17 : 0xE6FFFFFF;
        int sep = darkInk ? 0x660B0F17 : 0x73FFFFFF;
        int bright = accentColor != 0 ? accentColor : (darkInk ? 0xFF035431 : DEFAULT_ACCENT);
        for (int i = 0; i < indices.length; i++) {
            int idx = indices[i];
            if (i > 0) {
                int sepStart = sb.length();
                sb.append("  ·  ");
                sb.setSpan(new ForegroundColorSpan(sep), sepStart, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            int start = sb.length();
            String tm = (idx == IMSAK_INDEX) ? imsakTime(d) : d.times[idx];
            sb.append(label(idx)).append(' ').append(tm);
            int color = (idx == highlightIdx) ? bright : dim;
            sb.setSpan(new ForegroundColorSpan(color), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return sb;
    }

    static String hijriToday(Data d) {
        if (d != null && d.hijri != null && !d.hijri.isEmpty()) {
            return d.hijri;
        }
        try {
            java.time.chrono.HijrahDate h = java.time.chrono.HijrahDate.now();
            int day = h.get(java.time.temporal.ChronoField.DAY_OF_MONTH);
            int month = h.get(java.time.temporal.ChronoField.MONTH_OF_YEAR);
            int year = h.get(java.time.temporal.ChronoField.YEAR_OF_ERA);
            String m = (month >= 1 && month <= 12) ? HIJRI_MONTHS_ID[month] : String.valueOf(month);
            return day + " " + m + " " + year + " H";
        } catch (Exception e) {
            return "";
        }
    }

    static int currentMinute() {
        Calendar c = Calendar.getInstance();
        return c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE);
    }

    private static String getStr(Cursor c, String col, String def) {
        int idx = c.getColumnIndex(col);
        if (idx < 0 || c.isNull(idx)) return def;
        return c.getString(idx);
    }

    private static int getInt(Cursor c, String col, int def) {
        int idx = c.getColumnIndex(col);
        if (idx < 0 || c.isNull(idx)) return def;
        return c.getInt(idx);
    }
}
