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

    static void setDark(Context ctx, boolean dark) {
        cachedDark = dark;
        if (ctx != null) {
            try {
                ctx.getApplicationContext()
                        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .edit().putBoolean(KEY_DARK, dark).apply();
            } catch (Throwable ignored) {}
        }
    }

    static boolean toggle(Context ctx) {
        boolean next = !isDark(ctx);
        setDark(ctx, next);
        return next;
    }

    static String label(Context ctx) {
        return isDark(ctx)
                ? LauncherLocale.pick(ctx, "Kaca Gelap (Dark)", "Dark Glass")
                : LauncherLocale.pick(ctx, "Kaca Terang (Light)", "Light Glass");
    }
}
