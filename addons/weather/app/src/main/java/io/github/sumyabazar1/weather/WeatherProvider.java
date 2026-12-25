package io.github.sumyabazar1.weather;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;

/**
 * Read-only provider exposing current weather for the saved city (defaulting to Pematangsiantar)
 * to CleanYourTV's Home screen without giving the launcher network access.
 */
public final class WeatherProvider extends ContentProvider {
    public static final String AUTHORITY = "io.github.sumyabazar1.weather.provider";
    public static final Uri CONTENT_URI = Uri.parse("content://" + AUTHORITY + "/current");

    static final String DEFAULT_CITY = "Pematangsiantar";
    static final double DEFAULT_LAT = 2.9595;
    static final double DEFAULT_LON = 99.0687;

    private static final String CACHE_PREFS = "weather_cache";
    private static final long STALE_MS = 20 * 60_000L;
    private static final long MIN_RETRY_MS = 60_000L;

    private static final String[] COLUMNS = {
            "place", "temp_c", "code", "is_day", "humidity", "wind_kmh", "updated_ms"
    };

    private static volatile long lastFetchAttempt;

    static void saveCache(Context ctx, String place, Forecast.Report r) {
        SharedPreferences cache = ctx.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE);
        cache.edit()
                .putString("place", place)
                .putInt("temp_c", (int) Math.round(r.tempC))
                .putInt("code", r.code)
                .putInt("is_day", r.day ? 1 : 0)
                .putInt("humidity", r.humidity)
                .putInt("wind_kmh", r.windKmh)
                .putLong("updated_ms", System.currentTimeMillis())
                .apply();
        ctx.getContentResolver().notifyChange(CONTENT_URI, null);
    }

    static void ensureDefaultPlace(SharedPreferences placePrefs) {
        if (!placePrefs.contains("name")) {
            placePrefs.edit()
                    .putString("name", DEFAULT_CITY)
                    .putLong("lat", Double.doubleToRawLongBits(DEFAULT_LAT))
                    .putLong("lon", Double.doubleToRawLongBits(DEFAULT_LON))
                    .apply();
        }
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        Context ctx = getContext();
        MatrixCursor cursor = new MatrixCursor(COLUMNS);
        if (ctx == null) return cursor;

        SharedPreferences placePrefs = ctx.getSharedPreferences("place", Context.MODE_PRIVATE);
        ensureDefaultPlace(placePrefs);
        String city = placePrefs.getString("name", DEFAULT_CITY);
        double lat = Double.longBitsToDouble(placePrefs.getLong("lat", Double.doubleToRawLongBits(DEFAULT_LAT)));
        double lon = Double.longBitsToDouble(placePrefs.getLong("lon", Double.doubleToRawLongBits(DEFAULT_LON)));

        SharedPreferences cache = ctx.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE);
        long updated = cache.getLong("updated_ms", 0L);
        long now = System.currentTimeMillis();
        String cachedCity = cache.getString("place", "");

        if (updated == 0L || !city.equals(cachedCity) || now - updated > STALE_MS) {
            if (now - lastFetchAttempt > MIN_RETRY_MS) {
                lastFetchAttempt = now;
                Context appCtx = ctx.getApplicationContext();
                new Thread(() -> {
                    try {
                        Forecast.Report report = Forecast.fetch(lat, lon, 3);
                        if (report != null) {
                            saveCache(appCtx, city, report);
                        }
                    } catch (Exception ignored) {
                    }
                }, "weather-provider-fetch").start();
            }
        }

        if (updated > 0L) {
            cursor.addRow(new Object[] {
                    cachedCity.isEmpty() ? city : cachedCity,
                    cache.getInt("temp_c", 0),
                    cache.getInt("code", 0),
                    cache.getInt("is_day", 1),
                    cache.getInt("humidity", 0),
                    cache.getInt("wind_kmh", 0),
                    updated
            });
        }
        return cursor;
    }

    @Override
    public String getType(Uri uri) {
        return "vnd.android.cursor.item/vnd." + AUTHORITY + ".current";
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
