package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Runtime performance profile switcher ("Regular" vs "Lite") for 2 GB RAM / Mali-G31 MP2 STBs.
 *
 * Regular: Full multi-pass Liquid Glass (frosted BitmapShader, radial glow, sheen, double rim),
 *          TopFade hardware layer, 20-ring focus glow, and Now Playing animated Canvas.
 * Lite:    Fast 2-pass glass card/dock rendering (fill + crisp rim), zero full-screen TopFade
 *          offscreen FBO, compact 4-ring focus glow, and static album art inside Now Playing Hub.
 */
final class PerfMode {
    private static final String KEY_LITE = "perf_lite_mode";
    private static volatile Boolean cached;

    private PerfMode() {}

    static boolean isLite(Context ctx) {
        Boolean c = cached;
        if (c != null) return c;
        if (ctx == null) return false;
        boolean val = ctx.getApplicationContext()
                .getSharedPreferences(Config.SETTINGS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_LITE, false);
        cached = val;
        return val;
    }

    static boolean toggle(Context ctx) {
        boolean next = !isLite(ctx);
        setLite(ctx, next);
        return next;
    }

    static void setLite(Context ctx, boolean lite) {
        cached = lite;
        if (ctx == null) return;
        ctx.getApplicationContext()
                .getSharedPreferences(Config.SETTINGS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_LITE, lite)
                .apply();
    }

    static String label(Context ctx) {
        return isLite(ctx)
                ? LauncherLocale.pick(ctx, "Lite (Ringan)", "Lite (Fast)")
                : "Regular";
    }
}
