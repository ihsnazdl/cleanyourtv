package com.gathin.tvhome;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Build;
import android.os.SystemClock;
import android.text.TextPaint;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.PathInterpolator;

/**
 * Apple Music style single-line mini lyric ticker for the Home Now Playing widget.
 * Matches the crisp pure-white feathered word-sweep + subtle trailing chevron ('›') +
 * silky vertical slide/crossfade line transition seen in Apple Music's mini player bar.
 */
public final class MiniLyricTickerView extends View {
    private static final PathInterpolator APPLE_EASE = new PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f);

    private final TextPaint litPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint dimPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint chevronPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private final float textPx;
    private final float chevronW;

    private LyricsFetcher.Line activeLine;
    private LyricsFetcher.Line prevLine;
    private String staticText = "";
    private float posMs;
    private long transitionStartMs = -1L;
    private static final long TRANSITION_MS = 380L;

    private float lineWidth;
    private float prevWidth;
    private float scrollX;
    private float curWordEndPx;
    private float[] wordWidths;
    private float[] wordXs;

    public MiniLyricTickerView(Context context) {
        this(context, null);
    }

    public MiniLyricTickerView(Context context, AttributeSet attrs) {
        super(context, attrs);
        density = context.getResources().getDisplayMetrics().density;
        textPx = 11.2f * context.getResources().getDisplayMetrics().scaledDensity;

        Typeface tf = loadInterFont(context, 700);
        litPaint.setTypeface(tf);
        litPaint.setTextSize(textPx);
        litPaint.setLetterSpacing(-0.018f);
        litPaint.setColor(0xFFFFFFFF);
        litPaint.setShadowLayer(4f * density, 0f, 0.5f * density, 0x66000000);

        dimPaint.setTypeface(tf);
        dimPaint.setTextSize(textPx);
        dimPaint.setLetterSpacing(-0.018f);
        dimPaint.setColor(0x6EFFFFFF);
        dimPaint.setShadowLayer(3f * density, 0f, 0.5f * density, 0x44000000);

        chevronPaint.setTypeface(loadInterFont(context, 600));
        chevronPaint.setTextSize(13f * context.getResources().getDisplayMetrics().scaledDensity);
        chevronPaint.setColor(0x99FFFFFF);
        chevronW = chevronPaint.measureText("  ›");
    }

    private static Typeface loadInterFont(Context ctx, int weight) {
        try {
            Typeface base = ctx.getResources().getFont(R.font.inter_apple);
            return Build.VERSION.SDK_INT >= 28 ? Typeface.create(base, weight, false) : base;
        } catch (Throwable ignored) {
            return Typeface.create(Typeface.SANS_SERIF, weight >= 600 ? Typeface.BOLD : Typeface.NORMAL);
        }
    }

    public void setStaticText(String text) {
        String clean = text == null ? "" : text.trim();
        if (activeLine == null && clean.equals(staticText)) return;
        prevLine = activeLine;
        prevWidth = lineWidth;
        activeLine = null;
        staticText = clean;
        lineWidth = litPaint.measureText(staticText);
        scrollX = 0f;
        wordWidths = null;
        wordXs = null;
        transitionStartMs = SystemClock.uptimeMillis();
        invalidate();
    }

    public void updateLine(LyricsFetcher.Line line, long posMs) {
        this.posMs = posMs;
        if (line == null || line.text == null || line.text.trim().isEmpty()) {
            setStaticText("");
            return;
        }
        boolean changed = activeLine == null || !line.text.equals(activeLine.text) || line.timeMs != activeLine.timeMs;
        if (changed) {
            prevLine = activeLine;
            prevWidth = lineWidth;
            activeLine = line;
            staticText = line.text.trim();
            measureActiveLine();
            scrollX = 0f;
            curWordEndPx = 0f;
            transitionStartMs = SystemClock.uptimeMillis();
        }
        computeSweepPosition(posMs);
        invalidate();
    }

    private void measureActiveLine() {
        if (activeLine == null || activeLine.text == null) {
            lineWidth = 0f;
            wordWidths = null;
            wordXs = null;
            return;
        }
        String txt = activeLine.text.trim();
        lineWidth = litPaint.measureText(txt);
        if (activeLine.words != null && !activeLine.words.isEmpty()) {
            int n = activeLine.words.size();
            wordXs = new float[n];
            wordWidths = new float[n];
            String raw = activeLine.text;
            for (int i = 0; i < n; i++) {
                LyricsFetcher.WordSpan ws = activeLine.words.get(i);
                int s = Math.max(0, Math.min(raw.length(), ws.startChar));
                int e = Math.max(s, Math.min(raw.length(), ws.endChar));
                float x = litPaint.measureText(raw, 0, s);
                float w = litPaint.measureText(raw, s, e);
                wordXs[i] = x;
                wordWidths[i] = w;
            }
        } else {
            wordXs = null;
            wordWidths = null;
        }
    }

    private void computeSweepPosition(long nowMs) {
        if (activeLine == null) {
            curWordEndPx = lineWidth;
            return;
        }
        long now = nowMs + 80L;
        if (wordXs != null && wordWidths != null && activeLine.words != null) {
            float target = 0f;
            for (int i = 0; i < activeLine.words.size(); i++) {
                LyricsFetcher.WordSpan ws = activeLine.words.get(i);
                if (now >= ws.endMs) {
                    target = wordXs[i] + wordWidths[i];
                } else if (now >= ws.startMs) {
                    float p = Math.max(0f, Math.min(1f,
                            (now - ws.startMs) / (float) Math.max(70L, ws.endMs - ws.startMs)));
                    target = wordXs[i] + wordWidths[i] * p;
                    break;
                } else {
                    break;
                }
            }
            curWordEndPx = target;
        } else {
            long dur = Math.max(600L, activeLine.endMs - activeLine.timeMs);
            float p = Math.max(0f, Math.min(1f, (now - activeLine.timeMs) / (float) dur));
            curWordEndPx = lineWidth * p;
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        int h = Math.round(textPx + 8f * density);
        setMeasuredDimension(w, resolveSize(h, heightMeasureSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float availW = Math.max(40f, w - chevronW - 2f * density);
        float baseline = (h + textPx * 0.72f) * 0.5f;

        // Auto smooth horizontal pan for long lyrics so the active singing word stays in view
        float targetScroll = 0f;
        if (lineWidth > availW) {
            targetScroll = Math.max(0f, Math.min(lineWidth - availW + 6f * density,
                    curWordEndPx - availW * 0.52f));
        }
        scrollX += (targetScroll - scrollX) * 0.16f;

        long nowUp = SystemClock.uptimeMillis();
        float transProg = 1f;
        if (transitionStartMs > 0L) {
            long elapsed = nowUp - transitionStartMs;
            if (elapsed < TRANSITION_MS) {
                transProg = APPLE_EASE.getInterpolation(Math.max(0f, elapsed / (float) TRANSITION_MS));
                postInvalidateOnAnimation();
            } else {
                transitionStartMs = -1L;
                prevLine = null;
            }
        }

        float slideDist = 11f * density;

        canvas.save();
        canvas.clipRect(0f, 0f, availW, h);

        // Outgoing line: glides gently upward & fades out
        if (prevLine != null && prevLine.text != null && transProg < 1f) {
            float outA = Math.max(0f, 1f - transProg * 1.15f);
            float outY = baseline - slideDist * transProg;
            litPaint.setShader(null);
            litPaint.setColor((Math.round(outA * 220f) << 24) | 0x00FFFFFF);
            canvas.drawText(prevLine.text.trim(), 0f, outY, litPaint);
        }

        // Incoming / active line: glides smoothly upward from +11dp with feathered Apple Music white sweep!
        if (!staticText.isEmpty()) {
            float inA = transProg;
            float inY = baseline + slideDist * (1f - transProg);
            canvas.save();
            canvas.translate(-scrollX, 0f);

            if (activeLine != null) {
                float feather = Math.max(18f * density, 26f * density);
                float sweepX = Math.max(0f, Math.min(lineWidth + feather, curWordEndPx));
                int brightCol = (Math.round(inA * 255f) << 24) | 0x00FFFFFF;
                int midCol = (Math.round(inA * 215f) << 24) | 0x00FFFFFF;
                int dimCol = (Math.round(inA * 108f) << 24) | 0x00FFFFFF;
                litPaint.setShader(new LinearGradient(
                        sweepX - feather * 0.6f, inY,
                        sweepX + feather * 0.6f, inY,
                        new int[]{brightCol, midCol, dimCol},
                        new float[]{0f, 0.48f, 1f},
                        Shader.TileMode.CLAMP
                ));
                litPaint.setShadowLayer(4f * density, 0f, 0.5f * density,
                        (Math.round(inA * 0x66) << 24));
                canvas.drawText(staticText, 0f, inY, litPaint);
                litPaint.setShader(null);
            } else {
                dimPaint.setColor((Math.round(inA * 190f) << 24) | 0x00FFFFFF);
                canvas.drawText(staticText, 0f, inY, dimPaint);
            }
            canvas.restore();
        }
        canvas.restore();

        // Trailing delicate Apple Music chevron ('›')
        if (!staticText.isEmpty()) {
            float chevX = Math.min(availW + 1f * density, Math.max(0f, lineWidth - scrollX + 1f * density));
            if (lineWidth > availW) chevX = availW + 1f * density;
            chevronPaint.setAlpha(Math.round(0xA6 * transProg));
            canvas.drawText("  ›", chevX - 2f * density, baseline + 0.5f * density, chevronPaint);
        }
    }
}
