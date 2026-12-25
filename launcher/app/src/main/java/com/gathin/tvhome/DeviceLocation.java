package com.gathin.tvhome;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

/**
 * Hybrid Auto (STB GPS/Network Location -> Reverse Geocode -> IP Geo fallback) + Manual City
 * location manager for CleanYourTV. Automatically syncs coordinates and city name to:
 * - WeatherForecastActivity (5-day & hourly forecast)
 * - BmkgQuakeMonitor (real distance in km to earthquake epicenter)
 * - Weather add-on (io.github.sumyabazar1.weather)
 * - Prayer Times add-on (com.majnioui.tv.prayer)
 */
final class DeviceLocation {
    private static final String TAG = "TvHomeLocation";
    private static final String PREFS = "device_location_prefs";
    private static final String KEY_AUTO = "auto_mode";
    private static final String KEY_LAT = "lat";
    private static final String KEY_LON = "lon";
    private static final String KEY_CITY = "city";
    private static final String KEY_REGION = "region";
    private static final String KEY_SOURCE = "source";
    private static final String KEY_UPDATED = "updated_ms";

    static final double DEFAULT_LAT = 2.9595;
    static final double DEFAULT_LON = 99.0687;
    static final String DEFAULT_CITY = "Pematangsiantar";
    static final String DEFAULT_REGION = "Sumatera Utara";

    private static final String ACTION_WEATHER_SET_LOC = "io.github.sumyabazar1.weather.ACTION_SET_LOCATION";
    private static final String ACTION_PRAYER_SET_LOC = "com.majnioui.tv.prayer.ACTION_SET_LOCATION";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile boolean refreshing;

    static final class Info {
        final boolean auto;
        final double lat;
        final double lon;
        final String city;
        final String region;
        final String source;

        Info(boolean auto, double lat, double lon, String city, String region, String source) {
            this.auto = auto;
            this.lat = lat;
            this.lon = lon;
            this.city = (city == null || city.trim().isEmpty()) ? DEFAULT_CITY : city.trim();
            this.region = region == null ? "" : region.trim();
            this.source = (source == null || source.isEmpty()) ? (auto ? "GPS/Lokasi STB" : "Manual") : source;
        }

        String displayPlace() {
            return region.isEmpty() || region.equalsIgnoreCase(city) ? city : city + ", " + region;
        }

        String modeLabel() {
            return auto ? "Otomatis (" + source + ")" : "Manual";
        }
    }

    interface Callback {
        void onResult(Info info, boolean ok, String message);
    }

    static Info get(Context ctx) {
        SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        boolean auto = sp.getBoolean(KEY_AUTO, true);
        double lat = Double.longBitsToDouble(sp.getLong(KEY_LAT, Double.doubleToRawLongBits(DEFAULT_LAT)));
        double lon = Double.longBitsToDouble(sp.getLong(KEY_LON, Double.doubleToRawLongBits(DEFAULT_LON)));
        String city = sp.getString(KEY_CITY, DEFAULT_CITY);
        String region = sp.getString(KEY_REGION, DEFAULT_REGION);
        String source = sp.getString(KEY_SOURCE, auto ? "GPS/Lokasi STB" : "Manual");
        return new Info(auto, lat, lon, city, region, source);
    }

    static boolean isAuto(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO, true);
    }

    private static void save(Context ctx, Info info) {
        ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_AUTO, info.auto)
                .putLong(KEY_LAT, Double.doubleToRawLongBits(info.lat))
                .putLong(KEY_LON, Double.doubleToRawLongBits(info.lon))
                .putString(KEY_CITY, info.city)
                .putString(KEY_REGION, info.region)
                .putString(KEY_SOURCE, info.source)
                .putLong(KEY_UPDATED, System.currentTimeMillis())
                .apply();
        broadcastToAddons(ctx.getApplicationContext(), info);
    }

    /** Sends the resolved coordinates & city name to both Weather and Prayer Times add-ons. */
    static void broadcastToAddons(Context ctx, Info info) {
        try {
            Intent w = new Intent(ACTION_WEATHER_SET_LOC);
            w.setPackage("io.github.sumyabazar1.weather");
            w.putExtra("lat", info.lat);
            w.putExtra("lon", info.lon);
            w.putExtra("place", info.city);
            w.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            ctx.sendBroadcast(w);
        } catch (Throwable ignored) {
        }
        try {
            Intent p = new Intent(ACTION_PRAYER_SET_LOC);
            p.setPackage("com.majnioui.tv.prayer");
            p.putExtra("lat", info.lat);
            p.putExtra("lon", info.lon);
            p.putExtra("place", info.city);
            p.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            ctx.sendBroadcast(p);
        } catch (Throwable ignored) {
        }
        Log.i(TAG, "Synced location -> " + info.city + " (" + info.lat + "," + info.lon + ") [" + info.modeLabel() + "]");
    }

    /** Called on Home startup: if in Auto mode, detects current device location and syncs add-ons. */
    static void syncOnStartup(Context ctx) {
        Context app = ctx.getApplicationContext();
        Info cur = get(app);
        if (!cur.auto) {
            broadcastToAddons(app, cur);
            return;
        }
        refreshAuto(app, null);
    }

    /** Switches to Auto mode, reads STB GPS/Network Location (with IP fallback), saves and syncs everywhere. */
    static void refreshAuto(Context ctx, Callback cb) {
        Context app = ctx.getApplicationContext();
        if (refreshing) {
            if (cb != null) MAIN.post(() -> cb.onResult(get(app), true, "Memperbarui lokasi..."));
            return;
        }
        refreshing = true;
        new Thread(() -> {
            try {
                Info resolved = detectAutoLocation(app);
                if (resolved != null) {
                    save(app, resolved);
                    if (cb != null) {
                        MAIN.post(() -> cb.onResult(resolved, true,
                                "Lokasi otomatis: " + resolved.displayPlace() + " (" + resolved.source + ")"));
                    }
                } else {
                    Info prev = get(app);
                    Info fallback = new Info(true, prev.lat, prev.lon, prev.city, prev.region, "Tersimpan");
                    save(app, fallback);
                    if (cb != null) {
                        MAIN.post(() -> cb.onResult(fallback, false,
                                "Lokasi STB tidak tersedia, memakai lokasi tersimpan: " + fallback.city));
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "Auto location error: " + t);
                if (cb != null) {
                    Info cur = get(app);
                    MAIN.post(() -> cb.onResult(cur, false, "Gagal mendeteksi lokasi otomatis"));
                }
            } finally {
                refreshing = false;
            }
        }, "tvhome-location-auto").start();
    }

    /** Switches to Manual mode, geocodes the requested city name via Open-Meteo, saves and syncs everywhere. */
    static void setManualCity(Context ctx, String cityQuery, Callback cb) {
        Context app = ctx.getApplicationContext();
        String q = cityQuery == null ? "" : cityQuery.trim();
        if (q.isEmpty()) {
            if (cb != null) MAIN.post(() -> cb.onResult(get(app), false, "Nama kota kosong"));
            return;
        }
        new Thread(() -> {
            try {
                String url = "https://geocoding-api.open-meteo.com/v1/search?name="
                        + URLEncoder.encode(q, "UTF-8") + "&count=1&language=id";
                String body = httpGet(url);
                if (body != null) {
                    JSONArray results = new JSONObject(body).optJSONArray("results");
                    if (results != null && results.length() > 0) {
                        JSONObject r = results.getJSONObject(0);
                        String name = r.optString("name", q);
                        String region = r.optString("admin1", r.optString("country", ""));
                        region = cleanRegion(region);
                        double lat = r.getDouble("latitude");
                        double lon = r.getDouble("longitude");
                        Info info = new Info(false, lat, lon, name, region, "Manual");
                        save(app, info);
                        if (cb != null) {
                            MAIN.post(() -> cb.onResult(info, true,
                                    "Lokasi manual disetel: " + info.displayPlace()));
                        }
                        return;
                    }
                }
                if (cb != null) {
                    MAIN.post(() -> cb.onResult(get(app), false, "Kota \"" + q + "\" tidak ditemukan"));
                }
            } catch (Throwable t) {
                if (cb != null) {
                    MAIN.post(() -> cb.onResult(get(app), false, "Gagal mencari kota · periksa Wi-Fi"));
                }
            }
        }, "tvhome-location-manual").start();
    }

    /** Sets a known manual city directly (instant, works even if offline). */
    static void setManualPreset(Context ctx, String city, String region, double lat, double lon, Callback cb) {
        Info info = new Info(false, lat, lon, city, region, "Manual");
        save(ctx.getApplicationContext(), info);
        if (cb != null) {
            MAIN.post(() -> cb.onResult(info, true, "Lokasi manual disetel: " + info.displayPlace()));
        }
    }

    private static Info detectAutoLocation(Context app) {
        // Tier 1: STB's native Android LocationManager (GPS / Network / Passive fused)
        Location best = queryBestSystemLocation(app);
        if (best != null && (Math.abs(best.getLatitude()) > 0.001 || Math.abs(best.getLongitude()) > 0.001)) {
            double lat = best.getLatitude();
            double lon = best.getLongitude();
            String[] place = reverseGeocode(app, lat, lon);
            String city = place != null && !place[0].isEmpty() ? place[0] : get(app).city;
            String region = place != null ? place[1] : "";
            String src = LocationManager.GPS_PROVIDER.equals(best.getProvider()) ? "GPS STB" : "Lokasi STB";
            return new Info(true, lat, lon, city, region, src);
        }

        // Tier 2: Zero-key IP geolocation fallback (when STB Location service is off / unavailable)
        Info ipLoc = fetchIpLocation();
        if (ipLoc != null) return ipLoc;
        return null;
    }

    @SuppressWarnings("MissingPermission")
    private static Location queryBestSystemLocation(Context app) {
        try {
            LocationManager lm = (LocationManager) app.getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) return null;
            String[] providers = {
                    LocationManager.GPS_PROVIDER,
                    LocationManager.NETWORK_PROVIDER,
                    LocationManager.PASSIVE_PROVIDER
            };
            Location best = null;
            for (String p : providers) {
                try {
                    Location loc = lm.getLastKnownLocation(p);
                    if (loc == null) continue;
                    if (best == null
                            || (loc.hasAccuracy() && (!best.hasAccuracy() || loc.getAccuracy() < best.getAccuracy()))
                            || loc.getTime() > best.getTime() + 10 * 60_000L) {
                        best = loc;
                    }
                } catch (Throwable ignored) {
                }
            }
            return best;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String[] reverseGeocode(Context app, double lat, double lon) {
        // 1. Android built-in Geocoder (Google Play Services on TV)
        try {
            if (Geocoder.isPresent()) {
                Geocoder gc = new Geocoder(app, new Locale("id", "ID"));
                List<Address> list = gc.getFromLocation(lat, lon, 1);
                if (list != null && !list.isEmpty()) {
                    Address a = list.get(0);
                    String city = pickFirst(a.getSubAdminArea(), a.getLocality(), a.getAdminArea());
                    String region = cleanRegion(a.getAdminArea());
                    city = cleanCity(city);
                    if (!city.isEmpty()) return new String[]{city, region};
                }
            }
        } catch (Throwable ignored) {
        }
        // 2. Free zero-key BigDataCloud reverse geocode fallback
        try {
            String url = String.format(Locale.US,
                    "https://api.bigdatacloud.net/data/reverse-geocode-client?latitude=%.5f&longitude=%.5f&localityLanguage=id",
                    lat, lon);
            String body = httpGet(url);
            if (body != null) {
                JSONObject j = new JSONObject(body);
                String city = cleanCity(pickFirst(j.optString("city"), j.optString("locality"), j.optString("principalSubdivision")));
                String region = cleanRegion(j.optString("principalSubdivision"));
                if (!city.isEmpty()) return new String[]{city, region};
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Info fetchIpLocation() {
        try {
            String body = httpGet("https://ipwho.is/");
            if (body != null) {
                JSONObject j = new JSONObject(body);
                if (j.optBoolean("success", false)) {
                    double lat = j.optDouble("latitude", Double.NaN);
                    double lon = j.optDouble("longitude", Double.NaN);
                    String city = cleanCity(j.optString("city", ""));
                    String region = cleanRegion(j.optString("region", ""));
                    if (!Double.isNaN(lat) && !Double.isNaN(lon) && !city.isEmpty()) {
                        return new Info(true, lat, lon, city, region, "Jaringan IP");
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            String body = httpGet("https://get.geojs.io/v1/ip/geo.json");
            if (body != null) {
                JSONObject j = new JSONObject(body);
                double lat = Double.parseDouble(j.optString("latitude", "NaN"));
                double lon = Double.parseDouble(j.optString("longitude", "NaN"));
                String city = cleanCity(j.optString("city", ""));
                String region = cleanRegion(j.optString("region", ""));
                if (!Double.isNaN(lat) && !Double.isNaN(lon) && !city.isEmpty()) {
                    return new Info(true, lat, lon, city, region, "Jaringan IP");
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    static double distanceKm(double lat1, double lon1, double lat2, double lon2) {
        double r = 6371.0;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 2 * r * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    private static String pickFirst(String... vals) {
        for (String v : vals) {
            if (v != null && !v.trim().isEmpty()) return v.trim();
        }
        return "";
    }

    private static String cleanCity(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        s = s.replaceFirst("(?i)^(Kota Administrasi|Kotamadya|Kota|Kabupaten|Kab\\.)\\s+", "");
        if ("Pematang Siantar".equalsIgnoreCase(s)) return "Pematangsiantar";
        return s.trim();
    }

    private static String cleanRegion(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        s = s.replaceFirst("(?i)^(Daerah Tingkat I|Provinsi|Province of)\\s+", "");
        return s.trim();
    }

    private static String httpGet(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(6000);
        conn.setReadTimeout(6000);
        conn.setRequestProperty("User-Agent", "CleanYourTV-Location/1.0");
        try {
            if (conn.getResponseCode() != 200) return null;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
            }
            return sb.toString();
        } finally {
            conn.disconnect();
        }
    }
}
