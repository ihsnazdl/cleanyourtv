package com.gathin.tvhome;

import android.app.Activity;
import android.app.ActivityOptions;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;

import java.lang.ref.WeakReference;

/**
 * Zero-stutter, GPU-friendly tvOS / altvOS-style icon-originated motion & transition helper.
 *
 * Designed specifically for 2 GB RAM / Mali-G31 MP2 Android TV boxes:
 *  - Open: hardware SurfaceFlinger ActivityOptions.makeScaleUpAnimation(sourceTile, ...)
 *    expands the incoming app/Hub directly from the exact icon/card rectangle.
 *  - Return: NEVER scales the 1920x1080 root hierarchy and NEVER allocates a 1920x1080 FBO or
 *    triggers addView/removeView layout passes during onResume(). Instead, reuses a single
 *    tiny 320x180 (~0.22 MB) hardware-layer rounded glass card that smoothly collapses into the
 *    exact source icon rectangle on postOnAnimation, paired with a gentle catch-bounce on the icon.
 */
final class MotionFX {
    private static final String KEY_ENABLED = "tvos_motion_enabled";
    private static final int OVERLAY_BASE_W = 320;
    private static final int OVERLAY_BASE_H = 180;
    private static volatile Boolean cachedEnabled;

    private static WeakReference<View> lastSourceRef = new WeakReference<>(null);
    private static final int[] lastSourceRect = new int[4]; // left, top, width, height in window coords
    private static boolean hasLastRect;
    private static boolean pendingReturn;
    private static long lastLaunchUptimeMs;
    private static WeakReference<View> pooledOverlayRef = new WeakReference<>(null);
    private static WeakReference<ViewGroup> pooledRootRef = new WeakReference<>(null);

    private MotionFX() {}

    static boolean isEnabled(Context ctx) {
        Boolean c = cachedEnabled;
        if (c != null) return c;
        if (ctx == null) return true;
        boolean val = ctx.getApplicationContext()
                .getSharedPreferences(Config.SETTINGS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_ENABLED, true);
        cachedEnabled = val;
        return val;
    }

    static boolean toggle(Context ctx) {
        boolean next = !isEnabled(ctx);
        setEnabled(ctx, next);
        return next;
    }

    static void setEnabled(Context ctx, boolean enabled) {
        cachedEnabled = enabled;
        if (ctx == null) return;
        ctx.getApplicationContext()
                .getSharedPreferences(Config.SETTINGS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_ENABLED, enabled)
                .apply();
    }

    static String label(Context ctx) {
        return isEnabled(ctx)
                ? LauncherLocale.pick(ctx, "Aktif", "On")
                : LauncherLocale.pick(ctx, "Mati", "Off");
    }

    private static void rememberSource(View source) {
        lastSourceRef = new WeakReference<>(source);
        lastLaunchUptimeMs = SystemClock.uptimeMillis();
        hasLastRect = false;
        if (source != null && source.getWidth() > 0 && source.getHeight() > 0 && source.isAttachedToWindow()) {
            int[] loc = new int[2];
            source.getLocationInWindow(loc);
            lastSourceRect[0] = loc[0];
            lastSourceRect[1] = loc[1];
            lastSourceRect[2] = source.getWidth();
            lastSourceRect[3] = source.getHeight();
            hasLastRect = true;
            pendingReturn = true;
        } else {
            pendingReturn = false;
        }
    }

    static Bundle appOpenBundle(Context ctx, View sourceTile) {
        if (ctx == null || !isEnabled(ctx)) return null;
        try {
            if (sourceTile != null && sourceTile.getWidth() > 0 && sourceTile.getHeight() > 0
                    && sourceTile.isAttachedToWindow()) {
                return ActivityOptions.makeScaleUpAnimation(
                        sourceTile, 0, 0, sourceTile.getWidth(), sourceTile.getHeight()).toBundle();
            }
            boolean lite = PerfMode.isLite(ctx);
            int enter = lite ? R.anim.tvos_hub_enter : R.anim.tvos_app_enter;
            int hold = lite ? R.anim.tvos_hub_hold : R.anim.tvos_launcher_hold;
            return ActivityOptions.makeCustomAnimation(ctx, enter, hold).toBundle();
        } catch (Throwable ignored) {
            return null;
        }
    }

    static Bundle appOpenBundle(Context ctx) {
        return appOpenBundle(ctx, null);
    }

    static Bundle hubOpenBundle(Context ctx, View sourceView) {
        if (ctx == null || !isEnabled(ctx)) return null;
        try {
            if (sourceView != null && sourceView.getWidth() > 0 && sourceView.getHeight() > 0
                    && sourceView.isAttachedToWindow()) {
                return ActivityOptions.makeScaleUpAnimation(
                        sourceView, 0, 0, sourceView.getWidth(), sourceView.getHeight()).toBundle();
            }
            return ActivityOptions.makeCustomAnimation(ctx, R.anim.tvos_hub_enter, R.anim.tvos_hub_hold).toBundle();
        } catch (Throwable ignored) {
            return null;
        }
    }

    static Bundle hubOpenBundle(Context ctx) {
        return hubOpenBundle(ctx, null);
    }

    /** Launches an external app or Live TV channel originating directly from its icon/card tile. */
    static void openApp(Context ctx, Intent intent, View sourceTile, Runnable onError) {
        if (ctx == null || intent == null) return;
        rememberSource(sourceTile);
        if (!isEnabled(ctx) || sourceTile == null || PerfMode.isLite(ctx)) {
            startWithBundle(ctx, intent, appOpenBundle(ctx, sourceTile), onError);
            return;
        }
        final float restScale = sourceTile.isFocused() ? Math.max(1.0f, sourceTile.getScaleX()) : 1.0f;
        final float dipScale = Math.max(0.93f, restScale * 0.95f);
        sourceTile.animate().cancel();
        sourceTile.animate()
                .scaleX(dipScale).scaleY(dipScale)
                .setDuration(42L)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> {
                    startWithBundle(ctx, intent, appOpenBundle(ctx, sourceTile), onError);
                    sourceTile.animate()
                            .scaleX(restScale).scaleY(restScale)
                            .setDuration(95L)
                            .setInterpolator(new DecelerateInterpolator())
                            .start();
                })
                .start();
    }

    /** Launches an internal CleanYourTV Hub expanding smoothly from the clicked widget/button. */
    static void openHub(Activity act, Intent intent, View sourceView) {
        if (act == null || intent == null) return;
        rememberSource(sourceView);
        if (!isEnabled(act) || sourceView == null || PerfMode.isLite(act)) {
            startWithBundle(act, intent, hubOpenBundle(act, sourceView), null);
            return;
        }
        final float restScale = sourceView.isFocused() ? Math.max(1.0f, sourceView.getScaleX()) : 1.0f;
        sourceView.animate().cancel();
        sourceView.animate()
                .scaleX(restScale * 0.96f).scaleY(restScale * 0.96f)
                .setDuration(40L)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> {
                    startWithBundle(act, intent, hubOpenBundle(act, sourceView), null);
                    sourceView.animate()
                            .scaleX(restScale).scaleY(restScale)
                            .setDuration(100L)
                            .setInterpolator(new DecelerateInterpolator())
                            .start();
                })
                .start();
    }

    /** Applies clean exit transition when closing an internal Hub back to Home. */
    static void finishHub(Activity act) {
        if (act == null || !isEnabled(act)) return;
        try {
            act.overridePendingTransition(R.anim.tvos_home_return, R.anim.tvos_hub_exit);
        } catch (Throwable ignored) {}
    }

    private static View obtainPooledOverlay(ViewGroup root) {
        View ov = pooledOverlayRef.get();
        ViewGroup prevRoot = pooledRootRef.get();
        if (ov != null && prevRoot == root && ov.getParent() == root) {
            return ov;
        }
        ov = new View(root.getContext());
        ov.setFocusable(false);
        ov.setClickable(false);
        ov.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        ov.setPivotX(0f);
        ov.setPivotY(0f);
        ov.setVisibility(View.GONE);
        // Tiny 320x180 base size (~225 KB GPU texture vs 8.3 MB for 1920x1080) -> locked 60fps on Mali-G31!
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(OVERLAY_BASE_W, OVERLAY_BASE_H);
        root.addView(ov, lp);
        pooledOverlayRef = new WeakReference<>(ov);
        pooledRootRef = new WeakReference<>(root);
        return ov;
    }

    /**
     * Smooth 60fps return-to-icon animation called from MainActivity.onResume():
     * waits 1 vsync via postOnAnimation so onResume() finishes first, then collapses a tiny 320x180
     * GPU-composited glass card straight into the exact source icon box without ever scaling root!
     */
    static void animateReturnIfNeeded(ViewGroup root) {
        if (!pendingReturn) return;
        pendingReturn = false;
        if (root == null || !isEnabled(root.getContext())) return;
        if (SystemClock.uptimeMillis() - lastLaunchUptimeMs > 6L * 3_600_000L) return;

        final View overlay = obtainPooledOverlay(root);
        final View source = lastSourceRef.get();

        // Style overlay cleanly before vsync
        boolean dark = GlassTheme.isDark(root.getContext());
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(dark ? 0xB8101B2D : 0xC4ECF3FF);
        gd.setCornerRadius(16f);
        gd.setStroke(2, dark ? 0x55E2E8F0 : 0x8838BDF8);
        overlay.setBackground(gd);
        overlay.bringToFront();

        root.postOnAnimation(() -> {
            if (!root.isAttachedToWindow()) return;
            final int rootW = root.getWidth();
            final int rootH = root.getHeight();
            if (rootW <= 0 || rootH <= 0) return;

            int tx, ty, tw, th;
            int[] rootLoc = new int[2];
            root.getLocationInWindow(rootLoc);
            if (source != null && source.isAttachedToWindow() && source.getWidth() > 0 && source.getHeight() > 0) {
                int[] srcLoc = new int[2];
                source.getLocationInWindow(srcLoc);
                tx = srcLoc[0] - rootLoc[0];
                ty = srcLoc[1] - rootLoc[1];
                tw = source.getWidth();
                th = source.getHeight();
            } else if (hasLastRect) {
                tx = lastSourceRect[0] - rootLoc[0];
                ty = lastSourceRect[1] - rootLoc[1];
                tw = lastSourceRect[2];
                th = lastSourceRect[3];
            } else {
                overlay.setVisibility(View.GONE);
                return;
            }
            if (tw < 20 || th < 20 || tx + tw < 0 || ty + th < 0 || tx > rootW || ty > rootH) {
                overlay.setVisibility(View.GONE);
                return;
            }

            final boolean lite = PerfMode.isLite(root.getContext());
            final long dur = lite ? 165L : 215L;

            // 1. GPU-scaled 320x180 card collapsing from fullscreen -> exact icon rect (zero root re-draw!)
            overlay.animate().cancel();
            overlay.setLayerType(View.LAYER_TYPE_HARDWARE, null);
            overlay.setVisibility(View.VISIBLE);
            overlay.setAlpha(0.68f);
            overlay.setTranslationX(0f);
            overlay.setTranslationY(0f);
            overlay.setScaleX((float) rootW / (float) OVERLAY_BASE_W);
            overlay.setScaleY((float) rootH / (float) OVERLAY_BASE_H);

            float endSx = Math.max(0.05f, (float) tw / (float) OVERLAY_BASE_W);
            float endSy = Math.max(0.05f, (float) th / (float) OVERLAY_BASE_H);
            overlay.animate()
                    .scaleX(endSx)
                    .scaleY(endSy)
                    .translationX(tx)
                    .translationY(ty)
                    .alpha(0f)
                    .setDuration(dur)
                    .setInterpolator(new DecelerateInterpolator(2.3f))
                    .withEndAction(() -> {
                        overlay.setVisibility(View.GONE);
                        overlay.setLayerType(View.LAYER_TYPE_NONE, null);
                    })
                    .start();

            // 2. Smooth tactile catch-bounce on the icon/card as the shrinking card lands inside it
            if (source != null && source.isAttachedToWindow()) {
                final float restScale = source.isFocused() ? Math.max(1.0f, source.getScaleX()) : 1.0f;
                source.animate().cancel();
                source.setScaleX(restScale * 1.09f);
                source.setScaleY(restScale * 1.09f);
                source.animate()
                        .scaleX(restScale)
                        .scaleY(restScale)
                        .setDuration(lite ? 150L : 200L)
                        .setInterpolator(new OvershootInterpolator(1.2f))
                        .start();
            }
        });
    }

    /** Cleans up any in-flight return overlay immediately if Home pauses mid-animation. */
    static void cancelReturnOverlay(ViewGroup root) {
        View ov = pooledOverlayRef.get();
        if (ov != null) {
            ov.animate().cancel();
            ov.setVisibility(View.GONE);
            ov.setLayerType(View.LAYER_TYPE_NONE, null);
        }
    }

    /** Subtle zero-scale wake-from-sleep fade-in for Home (never scales 1920x1080 root). */
    static void animateHomeWake(View root) {
        if (root == null || !isEnabled(root.getContext()) || PerfMode.isLite(root.getContext())) return;
        root.animate().cancel();
        root.setAlpha(0.65f);
        root.animate()
                .alpha(1.0f)
                .setDuration(220L)
                .setInterpolator(new DecelerateInterpolator(1.6f))
                .start();
    }

    private static void startWithBundle(Context ctx, Intent intent, Bundle bundle, Runnable onError) {
        try {
            if (bundle != null) {
                ctx.startActivity(intent, bundle);
            } else {
                ctx.startActivity(intent);
            }
        } catch (Throwable t) {
            if (onError != null) onError.run();
        }
    }
}
