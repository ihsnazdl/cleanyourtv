package com.gathin.tvhome;

import android.content.Context;

/**
 * Shared preference helper for toggling Home Liquid Glass between Light Glass (default)
 * and Dark Glass (Apple tvOS smoked obsidian) from Control Center.
 * Cached in RAM after first read so onDraw() never hits SharedPreferences.
 */
final class GlassTheme {
    private static final String PREFS = "tvhome_glass";
    private static final String KEY_DARK = "dark_mode";
    private static volatile Boolean cachedDark;

    private GlassTheme() {}

    static boolean isDark(Context ctx) {
        Boolean v = cachedDark;
        if (v != null) return v;
        boolean loaded = false;
        if (ctx != null) {
            try {
                loaded = ctx.getApplicationContext()
                        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .getBoolean(KEY_DARK, false);
            } catch (Throwable ignored) {}
        }
        cachedDark = loaded;
        return loaded;
    }

    static boolean toggle(Context ctx) {
        boolean next = !isDark(ctx);
        cachedDark = next;
        if (ctx != null) {
            try {
                ctx.getApplicationContext()
                        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .edit().putBoolean(KEY_DARK, next).apply();
            } catch (Throwable ignored) {}
        }
        return next;
    }

    static String label(Context ctx) {
        return isDark(ctx) ? "Dark Glass" : "Light Glass";
    }
}
