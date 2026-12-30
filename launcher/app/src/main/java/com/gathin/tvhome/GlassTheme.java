package com.gathin.tvhome;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.FrameLayout;

/**
 * Shared preference helper and unified Light / Dark Liquid Glass styling engine across
 * Home widgets, Dock, Control Center, floating popups (with bug-free Gaussian outer shadow),
 * dialogs, menus, and every full-screen Hub activity.
 */
final class GlassTheme {
    private static final String PREFS = "tvhome_glass";
    private static final String KEY_DARK = "dark_mode";
    static final String ACTION_PRAYER_GLASS_SYNC = "com.majnioui.tv.prayer.ACTION_SET_GLASS_THEME";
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
            syncExternalAddons(ctx, dark);
        }
    }

    static boolean toggle(Context ctx) {
        boolean next = !isDark(ctx);
        setDark(ctx, next);
        return next;
    }

    /** Keeps companion prayer-times overlay APK synced with the current Light/Dark Glass mode. */
    static void syncExternalAddons(Context ctx, boolean dark) {
        if (ctx == null) return;
        try {
            Intent i = new Intent(ACTION_PRAYER_GLASS_SYNC);
            i.setPackage("com.majnioui.tv.prayer");
            i.putExtra("dark_mode", dark);
            ctx.getApplicationContext().sendBroadcast(i);
        } catch (Throwable ignored) {}
    }

    static String label(Context ctx) {
        return isDark(ctx)
                ? LauncherLocale.pick(ctx, "Kaca Gelap (Dark)", "Dark Glass")
                : LauncherLocale.pick(ctx, "Kaca Terang (Light)", "Light Glass");
    }

    // ---- Shared adaptive palette helpers for Popups, Modals, Menus & Hubs -------------------------

    static int modalBackdropColor(Context ctx) {
        return isDark(ctx) ? 0xDC02050A : 0x760C1829;
    }

    static int overlayScrimColor(Context ctx) {
        return isDark(ctx) ? 0xB802050A : 0x5C122238;
    }

    static GradientDrawable modalPanelDrawable(Context ctx, float radiusPx) {
        boolean dark = isDark(ctx);
        float d = ctx.getResources().getDisplayMetrics().density;
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                dark ? new int[]{0xF60A0F1A, 0xFA050810}
                     : new int[]{0xE4395272, 0xEC2B415E});
        bg.setCornerRadius(radiusPx);
        bg.setStroke(Math.max(1, Math.round(1.15f * d)), dark ? 0x42FFFFFF : 0xB8FFFFFF);
        return bg;
    }

    static GradientDrawable popupMenuDrawable(Context ctx, float radiusPx) {
        boolean dark = isDark(ctx);
        float d = ctx.getResources().getDisplayMetrics().density;
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                dark ? new int[]{0xF00B101C, 0xF6060911}
                     : new int[]{0xDE3B5577, 0xE62C4260});
        bg.setCornerRadius(radiusPx);
        bg.setStroke(Math.max(1, Math.round(1.15f * d)), dark ? 0x42FFFFFF : 0xBEFFFFFF);
        return bg;
    }

    static GradientDrawable hubRootDrawable(Context ctx, int[] darkColors, int[] lightColors) {
        return new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                isDark(ctx) ? darkColors : lightColors);
    }

    static GradientDrawable hubSurfaceCard(Context ctx, float radiusPx, boolean focused) {
        boolean dark = isDark(ctx);
        float d = ctx.getResources().getDisplayMetrics().density;
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(radiusPx);
        if (focused) {
            bg.setColor(dark ? 0x30FFFFFF : 0x44FFFFFF);
            bg.setStroke(Math.max(1, Math.round(1.6f * d)), 0xFFFFFFFF);
        } else {
            bg.setColor(dark ? 0x14FFFFFF : 0x2E102138);
            bg.setStroke(Math.max(1, Math.round(1.05f * d)), dark ? 0x26FFFFFF : 0x70FFFFFF);
        }
        return bg;
    }

    static GradientDrawable hubPillDrawable(Context ctx, boolean focused) {
        boolean dark = isDark(ctx);
        float d = ctx.getResources().getDisplayMetrics().density;
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(99f * d);
        if (focused) {
            bg.setColor(0xF8FFFFFF);
        } else {
            bg.setColor(dark ? 0x20FFFFFF : 0x4210223A);
            bg.setStroke(Math.max(1, Math.round(1.05f * d)), dark ? 0x3CFFFFFF : 0x8CFFFFFF);
        }
        return bg;
    }

    static int idleRowFill(Context ctx) {
        return isDark(ctx) ? 0x14FFFFFF : 0x32102138;
    }

    static int idleRowStroke(Context ctx) {
        return isDark(ctx) ? 0x26FFFFFF : 0x72FFFFFF;
    }

    /**
     * Boosts text legibility across any View tree when Light Liquid Glass mode is active:
     * - Lifts low-opacity light text alphas (e.g. 0x80..0xCC white) up to crisp readable opacity (>= 0xEB)
     * - Adds a tight optical dark halo shadow on non-inverting light labels so text stays razor-sharp
     *   over frosted crystal glass & specular sheen from TV viewing distance.
     * - Never touches dark ink (luminance < 0.35) or focusable buttons that invert to dark text on white.
     */
    static void enhanceLightReadability(View root) {
        if (root == null) return;
        Context ctx = root.getContext();
        boolean light = !isDark(ctx);
        float d = ctx.getResources().getDisplayMetrics().density;
        walkReadability(root, light, d, false);
    }

    private static void walkReadability(View v, boolean light, float d, boolean insideFocusable) {
        if (v == null) return;
        boolean selfFocusable = v.isFocusable() || v.isClickable();
        if (v instanceof android.widget.TextView) {
            android.widget.TextView tv = (android.widget.TextView) v;
            int col = tv.getCurrentTextColor();
            int a = (col >>> 24) & 0xFF;
            int r = (col >> 16) & 0xFF;
            int g = (col >> 8) & 0xFF;
            int b = col & 0xFF;
            // Perceived luminance (0..255)
            int lum = (r * 299 + g * 587 + b * 114) / 1000;
            android.content.res.ColorStateList csl = tv.getTextColors();
            boolean isStateful = csl != null && csl.isStateful();
            if (light && lum >= 145) {
                // Lift dim translucent white/pastel text so captions & subtitles never wash out on light glass,
                // while NEVER overwriting a stateful ColorStateList (e.g. focused dark text on white row).
                if (!isStateful && !selfFocusable && !insideFocusable && a >= 0x55 && a < 0xE8) {
                    int boosted = Math.min(0xFF, Math.max(0xE8, a + 0x48));
                    tv.setTextColor((boosted << 24) | (col & 0x00FFFFFF));
                }
                // Apply crisp optical text shadow only on non-focusable labels (never on white-invert buttons)
                if (!selfFocusable && !insideFocusable) {
                    tv.setShadowLayer(2.6f * d, 0f, 1.0f * d, 0xA8040B16);
                }
            } else if (!light && !selfFocusable && !insideFocusable && lum >= 145) {
                // Keep subtle dark-mode shadow clean
                if (tv.getShadowRadius() > 0f && tv.getShadowColor() == 0xA8040B16) {
                    tv.setShadowLayer(0f, 0f, 0f, 0);
                }
            }
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup vg = (android.view.ViewGroup) v;
            boolean childInside = insideFocusable || selfFocusable;
            for (int i = 0; i < vg.getChildCount(); i++) {
                walkReadability(vg.getChildAt(i), light, d, childInside);
            }
        }
    }

    /**
     * Bug-free soft Gaussian drop-shadow host for floating TYPE_APPLICATION_OVERLAY popups.
     * Replaces Android's View.setElevation() which clips harshly at WindowManager surface edges
     * and bleeds opaque dark mud right through translucent Light Liquid Glass cards.
     * Uses generous padding + 1/3-scale offscreen Gaussian blur + PorterDuff.Mode.CLEAR punch-out
     * so the shadow only frames the outside of the rounded card and fades cleanly to 0% alpha.
     */
    static final class SoftShadowFrame extends FrameLayout {
        private final float cardRadiusPx;
        private final int padPx;
        private final float density;
        private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Rect fullBounds = new Rect();
        private Bitmap shadowBmp;
        private int lastW, lastH;
        private boolean lastDark;

        SoftShadowFrame(Context ctx, float cardRadiusPx) {
            super(ctx);
            this.density = ctx.getResources().getDisplayMetrics().density;
            this.cardRadiusPx = cardRadiusPx;
            this.padPx = Math.round(22f * density);
            setWillNotDraw(false);
            setClipChildren(false);
            setClipToPadding(false);
            setPadding(padPx, padPx, padPx, padPx);
        }

        int shadowPadPx() {
            return padPx;
        }

        private void ensureShadowBitmap(int w, int h) {
            boolean dark = isDark(getContext());
            if (shadowBmp != null && !shadowBmp.isRecycled()
                    && lastW == w && lastH == h && lastDark == dark) {
                return;
            }
            if (shadowBmp != null && !shadowBmp.isRecycled()) {
                shadowBmp.recycle();
            }
            float s = 0.34f;
            int bw = Math.max(24, Math.round(w * s));
            int bh = Math.max(24, Math.round(h * s));
            Bitmap bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);

            float pS = padPx * s;
            float rS = cardRadiusPx * s;
            float yOff = 4.5f * density * s;
            float blurR = Math.max(2f, 11.5f * density * s);

            // Soft outer Gaussian drop-shadow shifted subtly downward
            Paint sh = new Paint(Paint.ANTI_ALIAS_FLAG);
            sh.setColor(dark ? 0xA8000000 : 0x7A081324);
            sh.setMaskFilter(new BlurMaskFilter(blurR, BlurMaskFilter.Blur.NORMAL));
            RectF shRect = new RectF(pS, pS + yOff, bw - pS, bh - pS + yOff);
            c.drawRoundRect(shRect, rS, rS, sh);

            // Punch out exact card interior so ZERO shadow ever muddies translucent Light Glass
            Paint clear = new Paint(Paint.ANTI_ALIAS_FLAG);
            clear.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
            RectF cardRect = new RectF(pS, pS, bw - pS, bh - pS);
            c.drawRoundRect(cardRect, rS, rS, clear);

            shadowBmp = bmp;
            lastW = w;
            lastH = h;
            lastDark = dark;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w > padPx * 2 && h > padPx * 2) {
                ensureShadowBitmap(w, h);
                if (shadowBmp != null && !shadowBmp.isRecycled()) {
                    fullBounds.set(0, 0, w, h);
                    canvas.drawBitmap(shadowBmp, null, fullBounds, bmpPaint);
                }
            }
            super.onDraw(canvas);
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            if (shadowBmp != null && !shadowBmp.isRecycled()) {
                shadowBmp.recycle();
            }
            shadowBmp = null;
        }
    }
}
