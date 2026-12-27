package com.gathin.tvhome;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.LinearLayout;

/**
 * Apple tvOS / iOS 26 style Dark Liquid Glass card container for Home screen widgets
 * (Game Day on the left, Jadwal Sholat on the right). Renders translucent dark frosted glass
 * with top-half specular sheen, subtle inner radial refraction glow, and a crisp luminous rim.
 */
public class LiquidGlassWidgetLayout extends LinearLayout {
    private float radius;
    private float strokeWidth;
    private int glowPrimary = 0x2238BDF8;
    private int glowSecondary = 0x0C818CF8;
    private float glowCenterXRatio = 0.22f;
    private boolean highlightBorder;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint focusRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bounds = new RectF();
    private final RectF rimBounds = new RectF();
    private final RectF focusRimBounds = new RectF();

    public LiquidGlassWidgetLayout(Context context) {
        super(context);
        init(context);
    }

    public LiquidGlassWidgetLayout(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public LiquidGlassWidgetLayout(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context ctx) {
        float d = ctx.getResources().getDisplayMetrics().density;
        radius = 22f * d;
        strokeWidth = Math.max(1.5f, 1.15f * d);
        setWillNotDraw(false);
        rimPaint.setStyle(Paint.Style.STROKE);
        rimPaint.setStrokeWidth(strokeWidth);
        focusRimPaint.setStyle(Paint.Style.STROKE);
        focusRimPaint.setStrokeWidth(2.2f * d);
        focusRimPaint.setColor(0xFFFFFFFF);
        setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
            }
        });
        setClipToOutline(true);
    }

    public void setLiquidAccent(int primaryArgb, int secondaryArgb, float centerXRatio) {
        this.glowPrimary = primaryArgb;
        this.glowSecondary = secondaryArgb;
        this.glowCenterXRatio = centerXRatio;
        rebuildShaders(getWidth(), getHeight());
        invalidate();
    }

    public void setHighlightBorder(boolean on) {
        if (this.highlightBorder == on) return;
        this.highlightBorder = on;
        invalidate();
    }

    public void refreshGlassTheme() {
        rebuildShaders(getWidth(), getHeight());
        invalidate();
    }

    public static void refreshTree(View root) {
        if (root == null) return;
        if (root instanceof LiquidGlassWidgetLayout) {
            ((LiquidGlassWidgetLayout) root).refreshGlassTheme();
        }
        if (root instanceof android.view.ViewGroup) {
            android.view.ViewGroup vg = (android.view.ViewGroup) root;
            for (int i = 0; i < vg.getChildCount(); i++) {
                refreshTree(vg.getChildAt(i));
            }
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        rebuildShaders(w, h);
    }

    private void rebuildShaders(int w, int h) {
        if (w <= 0 || h <= 0) return;
        bounds.set(0, 0, w, h);
        float half = strokeWidth * 0.5f;
        rimBounds.set(half, half, w - half, h - half);
        float fHalf = focusRimPaint.getStrokeWidth() * 0.5f;
        focusRimBounds.set(fHalf, fHalf, w - fHalf, h - fHalf);

        boolean dark = GlassTheme.isDark(getContext());
        if (dark) {
            fillPaint.setShader(new LinearGradient(0, 0, 0, h,
                    new int[]{0xB30B101B, 0x99080C14, 0x8705080F},
                    new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP));

            glowPaint.setShader(new RadialGradient(w * glowCenterXRatio, h * 0.14f, Math.max(w, h) * 0.72f,
                    new int[]{scaleAlpha(glowPrimary, 0.58f), scaleAlpha(glowSecondary, 0.50f), 0x00000000},
                    new float[]{0f, 0.48f, 1f}, Shader.TileMode.CLAMP));

            sheenPaint.setShader(new LinearGradient(0, 0, 0, h * 0.50f,
                    new int[]{0x1AFFFFFF, 0x08FFFFFF, 0x00FFFFFF},
                    new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));

            rimPaint.setShader(new LinearGradient(0, 0, 0, h,
                    new int[]{0x4CFFFFFF, 0x22FFFFFF, 0x18FFFFFF, 0x30FFFFFF},
                    new float[]{0f, 0.28f, 0.78f, 1f}, Shader.TileMode.CLAMP));
        } else {
            fillPaint.setShader(new LinearGradient(0, 0, 0, h,
                    new int[]{0x32FFFFFF, 0x1EFFFFFF, 0x14FFFFFF},
                    new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP));

            glowPaint.setShader(new RadialGradient(w * glowCenterXRatio, h * 0.14f, Math.max(w, h) * 0.72f,
                    new int[]{glowPrimary, glowSecondary, 0x00000000},
                    new float[]{0f, 0.48f, 1f}, Shader.TileMode.CLAMP));

            sheenPaint.setShader(new LinearGradient(0, 0, 0, h * 0.50f,
                    new int[]{0x32FFFFFF, 0x10FFFFFF, 0x00FFFFFF},
                    new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));

            rimPaint.setShader(new LinearGradient(0, 0, 0, h,
                    new int[]{0x7AFFFFFF, 0x38FFFFFF, 0x28FFFFFF, 0x4EFFFFFF},
                    new float[]{0f, 0.28f, 0.78f, 1f}, Shader.TileMode.CLAMP));
        }
    }

    private static int scaleAlpha(int argb, float factor) {
        int a = Math.round(((argb >>> 24) & 0xFF) * factor);
        return (Math.max(0, Math.min(255, a)) << 24) | (argb & 0x00FFFFFF);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawRoundRect(bounds, radius, radius, fillPaint);
        canvas.drawRoundRect(bounds, radius, radius, glowPaint);
        canvas.drawRoundRect(bounds, radius, radius, sheenPaint);
        if (isFocused() || highlightBorder) {
            canvas.drawRoundRect(focusRimBounds, radius, radius, focusRimPaint);
        } else {
            canvas.drawRoundRect(rimBounds, radius, radius, rimPaint);
        }
        super.onDraw(canvas);
    }
}
