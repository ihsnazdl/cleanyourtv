package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;
import android.os.StatFs;

/**
 * Monitors internal STB storage health, alerts gently via a 10s Liquid Glass banner when free
 * space drops below 250 MB, and optionally runs weekly scheduled cache cleaning.
 */
final class StorageMonitor {
    private static final String PREFS = "tv_storage_monitor";
    private static final String KEY_WEEKLY = "weekly_auto_clean";
    private static final String KEY_LAST_CLEAN = "last_auto_clean_ms";
    private static final String KEY_LAST_ALERT = "last_low_alert_ms";
    private static final String KEY_AMBIENT_MUSIC = "ambient_music_enabled";
    private static final String KEY_AMBIENT_MUSIC_SEC = "ambient_music_sec";
    static final int DEFAULT_AMBIENT_MUSIC_SEC = 60;

    private static final long LOW_MB_THRESHOLD = 250L;
    private static final long ALERT_COOLDOWN_MS = 12L * 3_600_000L;
    private static final long WEEK_MS = 7L * 24L * 3_600_000L;

    private StorageMonitor() {}

    static long freeStorageMb() {
        try {
            StatFs sf = new StatFs(Environment.getDataDirectory().getPath());
            return sf.getAvailableBytes() / (1024L * 1024L);
        } catch (Throwable ignored) {
            return 999L;
        }
    }

    static boolean isWeeklyCleanEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_WEEKLY, false);
    }

    static void setWeeklyCleanEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_WEEKLY, enabled).apply();
    }

    static boolean isAmbientMusicEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_AMBIENT_MUSIC, true);
    }

    static void setAmbientMusicEnabled(Context ctx, boolean enabled) {
        SharedPreferences.Editor ed = prefs(ctx).edit().putBoolean(KEY_AMBIENT_MUSIC, enabled);
        if (enabled && prefs(ctx).getInt(KEY_AMBIENT_MUSIC_SEC, DEFAULT_AMBIENT_MUSIC_SEC) <= 0) {
            ed.putInt(KEY_AMBIENT_MUSIC_SEC, DEFAULT_AMBIENT_MUSIC_SEC);
        }
        ed.apply();
    }

    /** Configured idle seconds before Now Playing Hub auto-opens (0 when disabled). */
    static int getAmbientMusicSec(Context ctx) {
        if (!isAmbientMusicEnabled(ctx)) return 0;
        int sec = prefs(ctx).getInt(KEY_AMBIENT_MUSIC_SEC, DEFAULT_AMBIENT_MUSIC_SEC);
        return Math.max(10, Math.min(600, sec));
    }

    /** Stored non-zero duration seconds (for display when re-enabling). */
    static int getAmbientMusicConfiguredSec(Context ctx) {
        int sec = prefs(ctx).getInt(KEY_AMBIENT_MUSIC_SEC, DEFAULT_AMBIENT_MUSIC_SEC);
        return Math.max(10, Math.min(600, sec));
    }

    static void setAmbientMusicSec(Context ctx, int sec) {
        if (sec <= 0) {
            prefs(ctx).edit().putBoolean(KEY_AMBIENT_MUSIC, false).apply();
        } else {
            int clamped = Math.max(10, Math.min(600, sec));
            prefs(ctx).edit()
                    .putBoolean(KEY_AMBIENT_MUSIC, true)
                    .putInt(KEY_AMBIENT_MUSIC_SEC, clamped)
                    .apply();
        }
    }

    static String formatAmbientSec(Context ctx, int sec) {
        if (sec <= 0) return LauncherLocale.pick(ctx, "Mati", "Off");
        if (sec >= 60 && sec % 60 == 0) {
            return (sec / 60) + LauncherLocale.pick(ctx, " menit", " min");
        }
        return sec + LauncherLocale.pick(ctx, " detik", " sec");
    }

    static String formatAmbientShort(int sec) {
        if (sec <= 0) return "Off";
        if (sec >= 60 && sec % 60 == 0) return (sec / 60) + "m";
        return sec + "d";
    }

    static void checkOnHomeResume(Context ctx) {
        SharedPreferences p = prefs(ctx);
        long now = System.currentTimeMillis();
        long freeMb = freeStorageMb();

        if (isWeeklyCleanEnabled(ctx)) {
            long lastClean = p.getLong(KEY_LAST_CLEAN, 0L);
            if (now - lastClean >= WEEK_MS) {
                p.edit().putLong(KEY_LAST_CLEAN, now).apply();
                if (HomeKeyService.running != null) {
                    TvBooster.Result res = TvBooster.boost(ctx);
                    HomeKeyService.startAllAppsCacheClean(res.freedRamMb, res.killedApps);
                    return;
                }
            }
        }

        if (freeMb < LOW_MB_THRESHOLD) {
            long lastAlert = p.getLong(KEY_LAST_ALERT, 0L);
            if (now - lastAlert >= ALERT_COOLDOWN_MS) {
                p.edit().putLong(KEY_LAST_ALERT, now).apply();
                LiveScoreService.showCustomBanner(ctx, "Storage TV Menipis",
                        "Sisa " + freeMb + " MB · Buka Control Center → Boost RAM untuk bersihkan cache", 10);
            }
        }
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
