package com.gathin.tvhome;

import android.content.Context;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Reads current weather from the Weather add-on's read-only ContentProvider
 * (content://io.github.sumyabazar1.weather.provider/current) on a background thread
 * so the launcher never requests network access.
 */
final class WeatherHome {
    static final Uri CONTENT_URI = Uri.parse("content://io.github.sumyabazar1.weather.provider/current");

    static final class Data {
        final String place;
        final int tempC;
        final int code;
        final boolean isDay;
        final int humidity;
        final int windKmh;
        final String customCondition;
        final int usAqi;

        Data(String place, int tempC, int code, boolean isDay, int humidity, int windKmh) {
            this(place, tempC, code, isDay, humidity, windKmh, "", -1);
        }

        Data(String place, int tempC, int code, boolean isDay, int humidity, int windKmh, String customCondition) {
            this(place, tempC, code, isDay, humidity, windKmh, customCondition, -1);
        }

        Data(String place, int tempC, int code, boolean isDay, int humidity, int windKmh, String customCondition, int usAqi) {
            this.place = place;
            this.tempC = tempC;
            this.code = code;
            this.isDay = isDay;
            this.humidity = humidity;
            this.windKmh = windKmh;
            this.customCondition = customCondition == null ? "" : customCondition;
            this.usAqi = usAqi;
        }
    }

    private final Context appContext;
    private final Handler mainHandler;
    private final Runnable onChange;
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tvhome-weather");
        t.setDaemon(true);
        return t;
    });
    private final ContentObserver observer;
    private volatile Data cached;
    private boolean observing;

    WeatherHome(Context ctx, Handler handler, Runnable onChange) {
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
            DeviceLocation.Info loc = DeviceLocation.get(appContext);
            String src = KeylessWeatherClient.getSource(appContext);
            // 1. AccuWeather when explicitly selected or configured with a private API key
            if ((KeylessWeatherClient.SRC_ACCUWEATHER.equals(src) || KeylessWeatherClient.SRC_AUTO.equals(src))
                    && AccuWeatherClient.hasApiKey(appContext)) {
                AccuWeatherClient.Current cur = AccuWeatherClient.fetchCurrent(
                        appContext, loc.lat, loc.lon, loc.city);
                if (cur != null) {
                    loaded = new Data(cur.place, cur.tempC, cur.wmoCode, cur.isDay,
                            cur.humidity, cur.windKmh, cur.textId);
                }
            }
            // 2. Keyless BMKG Resmi Indonesia / MET Norway (Yr.no) — zero API key required!
            if (loaded == null && !KeylessWeatherClient.SRC_OPENMETEO.equals(src)) {
                KeylessWeatherClient.Snapshot snap = KeylessWeatherClient.fetchCurrentCached(
                        appContext, loc.lat, loc.lon, loc.city);
                if (snap != null) {
                    loaded = new Data(snap.place, snap.tempC, snap.wmoCode, snap.isDay,
                            snap.humidity, snap.windKmh, snap.condText);
                }
            }
            // 3. Fallback seamlessly to built-in Weather add-on ContentProvider (Open-Meteo)
            if (loaded == null) {
                try (Cursor c = appContext.getContentResolver().query(CONTENT_URI, null, null, null, null)) {
                    if (c != null && c.moveToFirst()) {
                        String place = getStr(c, "place", "");
                        int tempC = getInt(c, "temp_c", Integer.MIN_VALUE);
                        int code = getInt(c, "code", 0);
                        boolean isDay = getInt(c, "is_day", 1) == 1;
                        int humidity = getInt(c, "humidity", -1);
                        int windKmh = getInt(c, "wind_kmh", -1);
                        if (tempC != Integer.MIN_VALUE) {
                            loaded = new Data(place, tempC, code, isDay, humidity, windKmh);
                        }
                    }
                } catch (Exception ignored) {
                }
            }
            if (loaded != null) {
                KeylessWeatherClient.AqiData aqi = KeylessWeatherClient.fetchAqiCached(
                        appContext, loc.lat, loc.lon);
                if (aqi != null && aqi.usAqi >= 0) {
                    loaded = new Data(loaded.place, loaded.tempC, loaded.code, loaded.isDay,
                            loaded.humidity, loaded.windKmh, loaded.customCondition, aqi.usAqi);
                }
            }
            cached = loaded;
            mainHandler.post(onChange);
        });
    }

    static String formatHeaderLine(Data d) {
        if (d == null) return "";
        StringBuilder sb = new StringBuilder();
        String cond = (d.customCondition != null && !d.customCondition.isEmpty())
                ? d.customCondition : conditionId(d.code, d.isDay);
        sb.append(d.tempC).append("°C · ").append(cond);
        if (d.humidity >= 0) sb.append(" · ").append(d.humidity).append('%');
        if (!d.place.isEmpty()) sb.append(" · ").append(d.place);
        return sb.toString();
    }

    /** Compact 2-line format with live color-coded AQI aligned symmetrically beside the Home date block. */
    static CharSequence formatTwoLineHeader(Data d) {
        if (d == null) return "";
        String cond = (d.customCondition != null && !d.customCondition.isEmpty())
                ? d.customCondition : conditionId(d.code, d.isDay);
        android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder();
        sb.append(String.valueOf(d.tempC)).append("°C · ").append(cond);
        if (d.usAqi >= 0) {
            sb.append(" · ");
            int start = sb.length();
            sb.append("AQI ").append(String.valueOf(d.usAqi));
            sb.setSpan(new android.text.style.ForegroundColorSpan(
                    KeylessWeatherClient.aqiColor(d.usAqi)),
                    start, sb.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        StringBuilder line2 = new StringBuilder();
        if (d.humidity >= 0) line2.append(d.humidity).append('%');
        if (!d.place.isEmpty()) {
            if (line2.length() > 0) line2.append(" · ");
            line2.append(d.place);
        }
        if (line2.length() > 0) {
            sb.append('\n').append(line2);
        }
        return sb;
    }

    static int iconRes(Data d) {
        if (d == null) return R.drawable.ic_weather_cloud;
        if (d.code == 0 || d.code == 1) return R.drawable.ic_weather_sun;
        if (d.code >= 51) return R.drawable.ic_weather_rain;
        return R.drawable.ic_weather_cloud;
    }

    private static String conditionId(int code, boolean day) {
        switch (code) {
            case 0: return day ? "Cerah" : "Cerah";
            case 1: return "Cerah berawan";
            case 2: return "Berawan sebagian";
            case 3: return "Mendung";
            case 45: case 48: return "Berkabut";
            case 51: case 53: case 55: case 56: case 57: return "Gerimis";
            case 61: case 80: return "Hujan ringan";
            case 63: case 81: return "Hujan";
            case 65: case 82: return "Hujan lebat";
            default: return code >= 95 ? "Badai petir" : "Berawan";
        }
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
