package com.gathin.tvhome;

import android.content.ComponentCallbacks2;
import android.content.Context;

/**
 * Memory that affects the picture is released only when Home is not on screen.
 * Also persists the user-configurable "Auto RAM Trim" toggle in Menu Home: when enabled,
 * RAM bitmap caches are evicted immediately on backgrounding (leaving disk cache intact)
 * so streaming apps like Sparkle TV / YouTube get maximum free RAM on 2 GB STBs.
 */
final class MemoryTrimPolicy {
    private static final String KEY_AUTO_TRIM = "auto_ram_trim_bg";
    private static volatile Boolean cachedAutoTrim;

    private MemoryTrimPolicy() {
    }

    static boolean isAutoTrimEnabled(Context ctx) {
        Boolean c = cachedAutoTrim;
        if (c != null) return c;
        if (ctx == null) return false;
        boolean val = ctx.getApplicationContext()
                .getSharedPreferences(Config.SETTINGS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_TRIM, false);
        cachedAutoTrim = val;
        return val;
    }

    static boolean toggleAutoTrim(Context ctx) {
        boolean next = !isAutoTrimEnabled(ctx);
        setAutoTrimEnabled(ctx, next);
        return next;
    }

    static void setAutoTrimEnabled(Context ctx, boolean enabled) {
        cachedAutoTrim = enabled;
        if (ctx == null) return;
        ctx.getApplicationContext()
                .getSharedPreferences(Config.SETTINGS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_AUTO_TRIM, enabled)
                .apply();
    }

    static String label(Context ctx) {
        return isAutoTrimEnabled(ctx)
                ? LauncherLocale.pick(ctx, "Aktif", "On")
                : LauncherLocale.pick(ctx, "Mati", "Off");
    }

    static boolean shouldRelease(int level, boolean homeStarted) {
        if (homeStarted) return false;
        return level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
                || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
                || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL;
    }
}
