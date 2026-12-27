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
 * Auto-shows when content overflows or scrolls, sizes thumb proportionally, and gently fades when idle.
 */
final class GlassScrollBar extends View {
    private final ScrollView scrollView;
    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF trackRect = new RectF();
    private final RectF thumbRect = new RectF();
    private final float density;
    private final boolean keepHintWhenFocused;
    private final Runnable fadeOutTask;

    private GlassScrollBar(Context ctx, ScrollView sv, boolean keepHintWhenFocused) {
        super(ctx);
        this.scrollView = sv;
        this.keepHintWhenFocused = keepHintWhenFocused;
        this.density = ctx.getResources().getDisplayMetrics().density;
        this.fadeOutTask = () -> {
            float target = (this.keepHintWhenFocused && this.scrollView.isFocused() && canScroll()) ? 0.45f : 0f;
            animate().alpha(target).setDuration(380L).start();
        };
        setAlpha(0f);
        setClickable(false);
        setFocusable(false);
        trackPaint.setColor(0x28FFFFFF);
        thumbPaint.setColor(0xBDFFFFFF);
    }

    static GlassScrollBar attach(FrameLayout parent, ScrollView sv, int endMarginDp, boolean keepHintWhenFocused) {
        GlassScrollBar bar = new GlassScrollBar(parent.getContext(), sv, keepHintWhenFocused);
        float d = parent.getResources().getDisplayMetrics().density;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                Math.round(5f * d), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.END);
        lp.topMargin = Math.round(6f * d);
        lp.bottomMargin = Math.round(6f * d);
        lp.rightMargin = Math.round(endMarginDp * d);
        parent.addView(bar, lp);

        sv.getViewTreeObserver().addOnScrollChangedListener(bar::revealAndInvalidate);
        sv.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> bar.updateHint());
        sv.setOnFocusChangeListener((v, f) -> bar.updateHint());
        return bar;
    }

    private boolean canScroll() {
        if (scrollView.getChildCount() == 0) return false;
        int vh = scrollView.getHeight() - scrollView.getPaddingTop() - scrollView.getPaddingBottom();
        int ch = scrollView.getChildAt(0).getHeight();
        return vh > 0 && ch > vh + Math.round(4f * density);
    }

    void revealAndInvalidate() {
        if (!canScroll()) {
            removeCallbacks(fadeOutTask);
            if (getAlpha() > 0f) setAlpha(0f);
            return;
        }
        animate().cancel();
        setAlpha(1f);
        invalidate();
        removeCallbacks(fadeOutTask);
        postDelayed(fadeOutTask, 1900L);
    }

    void updateHint() {
        if (!canScroll()) {
            removeCallbacks(fadeOutTask);
            setAlpha(0f);
            return;
        }
        invalidate();
        if (keepHintWhenFocused && scrollView.isFocused()) {
            revealAndInvalidate();
        } else {
            removeCallbacks(fadeOutTask);
            postDelayed(fadeOutTask, 1400L);
            animate().alpha(0.38f).setDuration(220L).start();
        }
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
