package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Locale;

/**
 * Lightweight real-time BMKG earthquake monitor (https://data.bmkg.go.id/DataMKG/TEWS/autogempa.json).
 * Polls gently every 5 minutes when enabled and triggers a Liquid Glass overlay popup
 * ONLY when a brand-new felt earthquake occurs in Indonesia (within the last 6 hours).
 * Also supports 1-click "Check Latest BMKG Quake" from Control Center or Web Remote.
 */
final class BmkgQuakeMonitor {
    private static final String API_URL = "https://data.bmkg.go.id/DataMKG/TEWS/autogempa.json";
    private static final String PREFS = "bmkg_quake_prefs";
    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_LAST_DT = "last_datetime";
    private static final long POLL_MS = 5 * 60_000L;
    private static final long FRESH_MAX_MS = 6 * 3_600_000L;

    private static final Handler HANDLER = new Handler(Looper.getMainLooper());
    private static volatile boolean started;

    static final class Quake {
        final String dateTime;
        final String tanggal;
        final String jam;
        final String magnitude;
        final String kedalaman;
        final String wilayah;
        final String potensi;
        final String dirasakan;
        final double qLat;
        final double qLon;

        Quake(String dateTime, String tanggal, String jam, String magnitude,
              String kedalaman, String wilayah, String potensi, String dirasakan,
              double qLat, double qLon) {
            this.dateTime = dateTime;
            this.tanggal = tanggal;
            this.jam = jam;
            this.magnitude = magnitude;
            this.kedalaman = kedalaman;
            this.wilayah = wilayah;
            this.potensi = potensi;
            this.dirasakan = dirasakan;
            this.qLat = qLat;
            this.qLon = qLon;
        }

        String bannerTitle(Context ctx) {
            DeviceLocation.Info loc = DeviceLocation.get(ctx);
            if (!Double.isNaN(qLat) && !Double.isNaN(qLon)) {
                int km = (int) Math.round(DeviceLocation.distanceKm(loc.lat, loc.lon, qLat, qLon));
                if (km <= 350) {
                    return "INFO GEMPA BMKG · M " + magnitude + " · DEKAT " + loc.city.toUpperCase(Locale.ROOT) + " (~" + km + " km)";
                }
                return "INFO GEMPA BMKG · M " + magnitude + " · ~" + km + " km dari " + loc.city;
            }
            return "INFO GEMPA BMKG · M " + magnitude;
        }

        String bannerBody() {
            StringBuilder sb = new StringBuilder();
            sb.append(wilayah);
            if (!kedalaman.isEmpty()) sb.append(" · Kedalaman ").append(kedalaman);
            if (!tanggal.isEmpty() || !jam.isEmpty()) sb.append(" · ").append(tanggal).append(" ").append(jam);
            if (!dirasakan.isEmpty() && !"-".equals(dirasakan)) sb.append(" · Dirasakan: ").append(dirasakan);
            else if (!potensi.isEmpty()) sb.append(" · ").append(potensi);
            return sb.toString();
        }
    }

    static boolean isEnabled(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_ENABLED, true);
    }

    static void setEnabled(Context ctx, boolean on) {
        ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_ENABLED, on).apply();
        if (on) start(ctx);
    }

    static synchronized void start(Context ctx) {
        if (started) return;
        started = true;
        final Context app = ctx.getApplicationContext();
        Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (isEnabled(app)) {
                    checkAsync(app, false);
                }
                HANDLER.postDelayed(this, POLL_MS);
            }
        };
        HANDLER.postDelayed(tick, 15_000L);
    }

    /** Manually fetches and shows the latest BMKG earthquake popup on TV right now. */
    static void showLatestNow(Context ctx) {
        checkAsync(ctx.getApplicationContext(), true);
    }

    private static void checkAsync(Context app, boolean forceShow) {
        new Thread(() -> {
            Quake q = fetchLatest();
            if (q == null) {
                if (forceShow) {
                    LiveScoreService.showCustomBanner(app, "INFO GEMPA BMKG",
                            "Gagal mengambil data BMKG. Periksa koneksi Wi-Fi TV.", 10);
                }
                return;
            }
            SharedPreferences sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String prev = sp.getString(KEY_LAST_DT, "");
            if (forceShow) {
                if (!q.dateTime.isEmpty()) sp.edit().putString(KEY_LAST_DT, q.dateTime).apply();
                LiveScoreService.showCustomBanner(app, q.bannerTitle(app), q.bannerBody(), 20);
                return;
            }
            if (q.dateTime.isEmpty() || q.dateTime.equals(prev)) return;
            // On first ever run (prev empty), record current quake silently unless it happened within last 90 minutes
            long ageMs = ageMillis(q.dateTime);
            sp.edit().putString(KEY_LAST_DT, q.dateTime).apply();
            if (prev.isEmpty() && ageMs > 90 * 60_000L) return;
            if (ageMs > FRESH_MAX_MS) return;
            LiveScoreService.showCustomBanner(app, q.bannerTitle(app), q.bannerBody(), 24);
        }, "tvhome-bmkg").start();
    }

    private static long ageMillis(String iso) {
        try {
            return Math.max(0L, System.currentTimeMillis() - Instant.parse(iso).toEpochMilli());
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    static Quake fetchLatest() {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(API_URL).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(6000);
            conn.setRequestProperty("User-Agent", "CleanYourTV-BMKG/1.0");
            if (conn.getResponseCode() != 200) return null;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
            }
            JSONObject g = new JSONObject(sb.toString())
                    .getJSONObject("Infogempa")
                    .getJSONObject("gempa");
            double qLat = Double.NaN, qLon = Double.NaN;
            String coords = g.optString("Coordinates", "");
            int comma = coords.indexOf(',');
            if (comma > 0) {
                try {
                    qLat = Double.parseDouble(coords.substring(0, comma).trim());
                    qLon = Double.parseDouble(coords.substring(comma + 1).trim());
                } catch (Throwable ignored) {
                }
            }
            return new Quake(
                    g.optString("DateTime", ""),
                    g.optString("Tanggal", ""),
                    g.optString("Jam", ""),
                    g.optString("Magnitude", ""),
                    g.optString("Kedalaman", ""),
                    g.optString("Wilayah", ""),
                    g.optString("Potensi", ""),
                    g.optString("Dirasakan", ""),
                    qLat, qLon
            );
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
