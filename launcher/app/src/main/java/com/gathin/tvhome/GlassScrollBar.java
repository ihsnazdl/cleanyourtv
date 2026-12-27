package com.gathin.tvhome;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ScrollView;

/**
 * Lightweight Apple-style vertical translucent pill scrollbar overlay for ScrollViews.
 * Auto-dims completely to 0 when idle or when content does not overflow.
 * When {@code manualOnly} is true (e.g. Now Playing Hub auto-scrolling lyrics), it stays hidden
 * during automatic scrolls and appears only when {@link #revealManual()} is called.
 */
final class GlassScrollBar extends View {
    private static final long AUTO_HIDE_MS = 1600L;

    private final ScrollView scrollView;
    private final boolean manualOnly;
    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF trackRect = new RectF();
    private final RectF thumbRect = new RectF();
    private final float density;
    private final Runnable fadeOutTask;

    private GlassScrollBar(Context ctx, ScrollView sv, boolean manualOnly) {
        super(ctx);
        this.scrollView = sv;
        this.manualOnly = manualOnly;
        this.density = ctx.getResources().getDisplayMetrics().density;
        this.fadeOutTask = () -> animate().alpha(0f).setDuration(380L).start();
        setAlpha(0f);
        setClickable(false);
        setFocusable(false);
        trackPaint.setColor(0x26FFFFFF);
        thumbPaint.setColor(0xB8FFFFFF);
    }

    static GlassScrollBar attach(FrameLayout parent, ScrollView sv, int endMarginDp, boolean manualOnly) {
        GlassScrollBar bar = new GlassScrollBar(parent.getContext(), sv, manualOnly);
        float d = parent.getResources().getDisplayMetrics().density;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                Math.round(4.5f * d), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.END);
        lp.topMargin = Math.round(6f * d);
        lp.bottomMargin = Math.round(6f * d);
        lp.rightMargin = Math.round(endMarginDp * d);
        parent.addView(bar, lp);

        sv.getViewTreeObserver().addOnScrollChangedListener(() -> {
            if (!bar.canScroll()) {
                bar.hideImmediate();
                return;
            }
            if (!bar.manualOnly) {
                bar.revealAndScheduleFade();
            } else if (bar.getAlpha() > 0.02f) {
                bar.invalidate();
            }
        });
        sv.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (!bar.canScroll()) bar.hideImmediate();
        });
        return bar;
    }

    private boolean canScroll() {
        if (scrollView.getChildCount() == 0) return false;
        int vh = scrollView.getHeight() - scrollView.getPaddingTop() - scrollView.getPaddingBottom();
        int ch = scrollView.getChildAt(0).getHeight();
        return vh > 0 && ch > vh + Math.round(4f * density);
    }

    private void hideImmediate() {
        removeCallbacks(fadeOutTask);
        animate().cancel();
        if (getAlpha() > 0f) setAlpha(0f);
    }

    /** Reveals the scrollbar (used for manual scroll actions in manualOnly mode, e.g. LyricsActivity). */
    void revealManual() {
        if (!canScroll()) {
            hideImmediate();
            return;
        }
        revealAndScheduleFade();
    }

    private void revealAndScheduleFade() {
        animate().cancel();
        if (getAlpha() < 0.99f) {
            animate().alpha(1f).setDuration(140L).start();
        }
        invalidate();
        removeCallbacks(fadeOutTask);
        postDelayed(fadeOutTask, AUTO_HIDE_MS);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (scrollView.getChildCount() == 0) return;
        int w = getWidth();
        int h = getHeight();
        int vh = scrollView.getHeight() - scrollView.getPaddingTop() - scrollView.getPaddingBottom();
        int ch = scrollView.getChildAt(0).getHeight();
        if (w <= 0 || h <= 0 || vh <= 0 || ch <= vh) return;

        float r = w * 0.5f;
        trackRect.set(0f, 0f, w, h);
        canvas.drawRoundRect(trackRect, r, r, trackPaint);

        float thumbH = Math.max(26f * density, h * (vh / (float) ch));
        float maxScroll = Math.max(1f, ch - vh);
        float frac = Math.max(0f, Math.min(1f, scrollView.getScrollY() / maxScroll));
        float top = (h - thumbH) * frac;
        thumbRect.set(0f, top, w, top + thumbH);
        canvas.drawRoundRect(thumbRect, r, r, thumbPaint);
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(fadeOutTask);
        super.onDetachedFromWindow();
    }
}
