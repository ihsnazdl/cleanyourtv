package io.github.sumyabazar1.weather;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;

/**
 * Receives automatic/manual location updates from CleanYourTV Launcher so the Weather add-on
 * and its Home header provider stay in sync without requiring manual re-entry.
 */
public final class LocationReceiver extends BroadcastReceiver {
    public static final String ACTION_SET_LOCATION = "io.github.sumyabazar1.weather.ACTION_SET_LOCATION";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION_SET_LOCATION.equals(intent.getAction())) return;
        double lat = intent.getDoubleExtra("lat", Double.NaN);
        double lon = intent.getDoubleExtra("lon", Double.NaN);
        String place = intent.getStringExtra("place");
        if (Double.isNaN(lat) || Double.isNaN(lon) || place == null || place.trim().isEmpty()) return;

        final String city = place.trim();
        final Context app = context.getApplicationContext();
        SharedPreferences placePrefs = app.getSharedPreferences("place", Context.MODE_PRIVATE);
        placePrefs.edit()
                .putString("name", city)
                .putLong("lat", Double.doubleToRawLongBits(lat))
                .putLong("lon", Double.doubleToRawLongBits(lon))
                .apply();

        // Update cached place immediately so UI reflects new city while fresh temp downloads
        SharedPreferences cache = app.getSharedPreferences("weather_cache", Context.MODE_PRIVATE);
        cache.edit().putString("place", city).putLong("updated_ms", 0L).apply();
        app.getContentResolver().notifyChange(WeatherProvider.CONTENT_URI, null);

        final PendingResult pr = goAsync();
        new Thread(() -> {
            try {
                Forecast.Report report = Forecast.fetch(lat, lon, 3);
                if (report != null) {
                    WeatherProvider.saveCache(app, city, report);
                    Log.i("WeatherLoc", "Updated weather for " + city + " (" + lat + "," + lon + "): " + report.tempC + "C");
                }
            } catch (Throwable ignored) {
            } finally {
                pr.finish();
            }
        }, "weather-loc-sync").start();
    }
}
