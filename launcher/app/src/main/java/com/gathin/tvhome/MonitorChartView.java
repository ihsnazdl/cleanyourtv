package com.gathin.tvhome;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;

/**
 * Compact anti-aliased Donut / Pie chart view used inside the Home Monitor TV widget.
 * Draws up to 4 color-coded slices with crisp segment gaps and a centered metric label.
 */
public final class MonitorChartView extends View {
    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint slicePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint centerTopPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint centerSubPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arcRect = new RectF();

    private float[] fractions = new float[0];
    private int[] colors = new int[0];
    private String centerTop = "--";
    private String centerSub = "";
    private final float dp;

    public MonitorChartView(Context context) {
        this(context, null);
    }

    public MonitorChartView(Context context, AttributeSet attrs) {
        super(context, attrs);
        dp = context.getResources().getDisplayMetrics().density;

        trackPaint.setStyle(Paint.Style.STROKE);
        trackPaint.setColor(0x28FFFFFF);
        trackPaint.setStrokeCap(Paint.Cap.BUTT);

        slicePaint.setStyle(Paint.Style.STROKE);
        slicePaint.setStrokeCap(Paint.Cap.BUTT);

        centerTopPaint.setColor(0xFFFFFFFF);
        centerTopPaint.setTextAlign(Paint.Align.CENTER);
        centerTopPaint.setTextSize(11.5f * dp);
        try {
            Typeface base = context.getResources().getFont(R.font.google_sans_flex);
            centerTopPaint.setTypeface(Typeface.create(base, 700, false));
            centerSubPaint.setTypeface(Typeface.create(base, 500, false));
        } catch (Throwable ignored) {
            centerTopPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
            centerSubPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));
        }

        centerSubPaint.setColor(0xA6FFFFFF);
        centerSubPaint.setTextAlign(Paint.Align.CENTER);
        centerSubPaint.setTextSize(8f * dp);
    }

    public void setData(float[] fractions, int[] colors, String centerTop, String centerSub) {
        this.fractions = fractions != null ? fractions : new float[0];
        this.colors = colors != null ? colors : new int[0];
        this.centerTop = centerTop != null ? centerTop : "--";
        this.centerSub = centerSub != null ? centerSub : "";
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float size = Math.min(w, h);
        float stroke = Math.max(7.5f * dp, size * 0.145f);
        trackPaint.setStrokeWidth(stroke);
        slicePaint.setStrokeWidth(stroke);

        float cx = w * 0.5f;
        float cy = h * 0.5f;
        float r = (size - stroke) * 0.5f - 1f * dp;
        arcRect.set(cx - r, cy - r, cx + r, cy + r);

        // Soft glass background track
        canvas.drawOval(arcRect, trackPaint);

        int count = Math.min(fractions.length, colors.length);
        int nonZero = 0;
        float total = 0f;
        for (int i = 0; i < count; i++) {
            if (fractions[i] > 0.005f) {
                nonZero++;
                total += fractions[i];
            }
        }

        if (nonZero > 0 && total > 0f) {
            float gapDeg = nonZero > 1 ? 3.2f : 0f;
            float availableDeg = 360f - (gapDeg * nonZero);
            float startAngle = -90f;
            for (int i = 0; i < count; i++) {
                float f = fractions[i];
                if (f <= 0.005f) continue;
                float sweep = Math.max(4f, (f / total) * availableDeg);
                slicePaint.setColor(colors[i]);
                canvas.drawArc(arcRect, startAngle, sweep, false, slicePaint);
                startAngle += sweep + gapDeg;
            }
        }

        // Fit center top text cleanly inside donut hole
        float holeW = (r * 2f) - stroke * 1.15f;
        float topSize = 11.5f * dp;
        centerTopPaint.setTextSize(topSize);
        float measured = centerTopPaint.measureText(centerTop);
        if (measured > holeW && measured > 1f) {
            centerTopPaint.setTextSize(Math.max(8.5f * dp, topSize * (holeW / measured)));
        }

        if (centerSub.isEmpty()) {
            Paint.FontMetrics fm = centerTopPaint.getFontMetrics();
            float y = cy - (fm.ascent + fm.descent) * 0.5f;
            canvas.drawText(centerTop, cx, y, centerTopPaint);
        } else {
            canvas.drawText(centerTop, cx, cy + 1f * dp, centerTopPaint);
            canvas.drawText(centerSub, cx, cy + 10.5f * dp, centerSubPaint);
        }
    }
}
