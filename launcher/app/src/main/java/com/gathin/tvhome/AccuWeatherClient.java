package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Official AccuWeather API client (dataservice.accuweather.com) with smart local caching
 * so free developer keys (50 calls/day from developer.accuweather.com) stay well under quota.
 * API key is stored strictly locally in SharedPreferences (never embedded in source/APK).
 */
final class AccuWeatherClient {
    private static final String TAG = "TvHomeAccuWeather";
    private static final String PREFS = "tvhome_accuweather";
    private static final String KEY_API = "api_key";
    private static final String KEY_LOC_COORD = "loc_coord";
    private static final String KEY_LOC_KEY = "loc_key";
    private static final String KEY_LOC_NAME = "loc_name";
    private static final String KEY_CUR_JSON = "cur_json";
    private static final String KEY_CUR_TS = "cur_ts";
    private static final String KEY_DAILY_JSON = "daily_json";
    private static final String KEY_DAILY_TS = "daily_ts";
    private static final String KEY_HOURLY_JSON = "hourly_json";
    private static final String KEY_HOURLY_TS = "hourly_ts";

    private static final long CURRENT_TTL_MS = 45L * 60L * 1000L; // 45 min
    private static final long HOURLY_TTL_MS = 2L * 60L * 60L * 1000L; // 2 hours
    private static final long DAILY_TTL_MS = 4L * 60L * 60L * 1000L; // 4 hours

    static final class Current {
        final String place;
        final int tempC;
        final int feelsLikeC;
        final int humidity;
        final int windKmh;
        final int wmoCode;
        final String textId;
        final boolean isDay;

        Current(String place, int tempC, int feelsLikeC, int humidity, int windKmh,
                int wmoCode, String textId, boolean isDay) {
            this.place = place;
            this.tempC = tempC;
            this.feelsLikeC = feelsLikeC;
            this.humidity = humidity;
            this.windKmh = windKmh;
            this.wmoCode = wmoCode;
            this.textId = textId == null ? "" : textId;
            this.isDay = isDay;
        }
    }

    static String getApiKey(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_API, "").trim();
    }

    static boolean hasApiKey(Context ctx) {
        return !getApiKey(ctx).isEmpty();
    }

    static void setApiKey(Context ctx, String key) {
        ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_API, key == null ? "" : key.trim())
                .remove(KEY_CUR_TS)
                .remove(KEY_DAILY_TS)
                .remove(KEY_HOURLY_TS)
                .apply();
    }

    static void clearCache(Context ctx) {
        ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_CUR_TS)
                .remove(KEY_DAILY_TS)
                .remove(KEY_HOURLY_TS)
                .apply();
    }

    static String resolveLocationKey(Context ctx, double lat, double lon) {
        String key = getApiKey(ctx);
        if (key.isEmpty()) return null;
        SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String coordTag = String.format(Locale.US, "%.2f,%.2f", lat, lon);
        String cachedCoord = sp.getString(KEY_LOC_COORD, "");
        String cachedLocKey = sp.getString(KEY_LOC_KEY, "");
        if (coordTag.equals(cachedCoord) && !cachedLocKey.isEmpty()) {
            return cachedLocKey;
        }
        String url = String.format(Locale.US,
                "https://dataservice.accuweather.com/locations/v1/cities/geoposition/search?apikey=%s&q=%.4f,%.4f&language=id-id",
                key, lat, lon);
        String body = httpGet(url);
        if (body == null) return null;
        try {
            JSONObject obj = new JSONObject(body);
            String lk = obj.optString("Key", "").trim();
            String ln = obj.optString("LocalizedName", "").trim();
            if (!lk.isEmpty()) {
                sp.edit()
                        .putString(KEY_LOC_COORD, coordTag)
                        .putString(KEY_LOC_KEY, lk)
                        .putString(KEY_LOC_NAME, ln)
                        .apply();
                return lk;
            }
        } catch (Throwable t) {
            Log.w(TAG, "resolveLocationKey error: " + t.getMessage());
        }
        return null;
    }

    static Current fetchCurrent(Context ctx, double lat, double lon, String fallbackPlace) {
        String key = getApiKey(ctx);
        if (key.isEmpty()) return null;
        String lk = resolveLocationKey(ctx, lat, lon);
        if (lk == null || lk.isEmpty()) return null;

        SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String locName = sp.getString(KEY_LOC_NAME, "");
        if (locName.isEmpty()) locName = fallbackPlace == null ? "" : fallbackPlace;

        long now = System.currentTimeMillis();
        String jsonStr = null;
        if (now - sp.getLong(KEY_CUR_TS, 0L) < CURRENT_TTL_MS) {
            jsonStr = sp.getString(KEY_CUR_JSON, null);
        }
        if (jsonStr == null) {
            String url = "https://dataservice.accuweather.com/currentconditions/v1/" + lk
                    + "?apikey=" + key + "&language=id-id&details=true";
            jsonStr = httpGet(url);
            if (jsonStr != null) {
                sp.edit().putString(KEY_CUR_JSON, jsonStr).putLong(KEY_CUR_TS, now).apply();
            } else {
                jsonStr = sp.getString(KEY_CUR_JSON, null);
            }
        }
        if (jsonStr == null) return null;
        try {
            JSONArray arr = new JSONArray(jsonStr);
            if (arr.length() == 0) return null;
            JSONObject cur = arr.getJSONObject(0);
            JSONObject tempObj = cur.optJSONObject("Temperature");
            JSONObject tempM = tempObj != null ? tempObj.optJSONObject("Metric") : null;
            int tempC = tempM != null ? (int) Math.round(tempM.optDouble("Value", 0)) : 0;

            JSONObject rfObj = cur.optJSONObject("RealFeelTemperature");
            JSONObject rfM = rfObj != null ? rfObj.optJSONObject("Metric") : null;
            int feelsC = rfM != null ? (int) Math.round(rfM.optDouble("Value", tempC)) : tempC;

            int hum = cur.optInt("RelativeHumidity", -1);
            JSONObject wind = cur.optJSONObject("Wind");
            JSONObject wspd = wind != null ? wind.optJSONObject("Speed") : null;
            JSONObject wM = wspd != null ? wspd.optJSONObject("Metric") : null;
            int windKmh = wM != null ? (int) Math.round(wM.optDouble("Value", 0)) : 0;

            int iconNum = cur.optInt("WeatherIcon", 7);
            boolean isDay = cur.optBoolean("IsDayTime", true);
            String weatherText = cur.optString("WeatherText", "").trim();
            return new Current(locName, tempC, feelsC, hum, windKmh,
                    mapAccuIconToWmo(iconNum), weatherText, isDay);
        } catch (Throwable t) {
            Log.w(TAG, "parseCurrent error: " + t.getMessage());
            return null;
        }
    }

    static JSONArray fetchHourly12Json(Context ctx, double lat, double lon) {
        String key = getApiKey(ctx);
        if (key.isEmpty()) return null;
        String lk = resolveLocationKey(ctx, lat, lon);
        if (lk == null) return null;
        SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        String jsonStr = (now - sp.getLong(KEY_HOURLY_TS, 0L) < HOURLY_TTL_MS)
                ? sp.getString(KEY_HOURLY_JSON, null) : null;
        if (jsonStr == null) {
            String url = "https://dataservice.accuweather.com/forecasts/v1/hourly/12hour/" + lk
                    + "?apikey=" + key + "&language=id-id&metric=true";
            jsonStr = httpGet(url);
            if (jsonStr != null) {
                sp.edit().putString(KEY_HOURLY_JSON, jsonStr).putLong(KEY_HOURLY_TS, now).apply();
            } else {
                jsonStr = sp.getString(KEY_HOURLY_JSON, null);
            }
        }
        if (jsonStr == null) return null;
        try { return new JSONArray(jsonStr); } catch (Throwable ignored) { return null; }
    }

    static JSONObject fetchDaily5Json(Context ctx, double lat, double lon) {
        String key = getApiKey(ctx);
        if (key.isEmpty()) return null;
        String lk = resolveLocationKey(ctx, lat, lon);
        if (lk == null) return null;
        SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        String jsonStr = (now - sp.getLong(KEY_DAILY_TS, 0L) < DAILY_TTL_MS)
                ? sp.getString(KEY_DAILY_JSON, null) : null;
        if (jsonStr == null) {
            String url = "https://dataservice.accuweather.com/forecasts/v1/daily/5day/" + lk
                    + "?apikey=" + key + "&language=id-id&metric=true&details=true";
            jsonStr = httpGet(url);
            if (jsonStr != null) {
                sp.edit().putString(KEY_DAILY_JSON, jsonStr).putLong(KEY_DAILY_TS, now).apply();
            } else {
                jsonStr = sp.getString(KEY_DAILY_JSON, null);
            }
        }
        if (jsonStr == null) return null;
        try { return new JSONObject(jsonStr); } catch (Throwable ignored) { return null; }
    }

    /** Maps AccuWeather WeatherIcon (1..44) into equivalent WMO weather codes used across our UI. */
    static int mapAccuIconToWmo(int accuIcon) {
        switch (accuIcon) {
            case 1: case 2: case 30: case 33: case 34: return 0; // Sunny / Clear
            case 3: case 4: case 35: case 36: return 1; // Partly sunny / clear
            case 5: case 6: case 37: case 38: return 2; // Mostly cloudy / hazy
            case 7: case 8: return 3; // Cloudy / Dreary
            case 11: return 45; // Fog
            case 12: case 13: case 14: case 39: case 40: return 61; // Showers
            case 15: case 16: case 17: case 41: case 42: return 95; // Thunderstorms
            case 18: return 63; // Rain
            case 25: case 26: return 65; // Heavy rain / sleet
            default: return 2;
        }
    }

    private static String httpGet(String urlStr) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(7000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("User-Agent", "CleanYourTV/3.0");
            if (conn.getResponseCode() != 200) return null;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                char[] buf = new char[4096];
                int n;
                while ((n = br.read(buf)) >= 0) sb.append(buf, 0, n);
            }
            return sb.toString();
        } catch (Throwable t) {
            Log.w(TAG, "HTTP error: " + t.getMessage());
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
