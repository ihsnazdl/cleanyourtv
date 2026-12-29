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
    private float innerStrokeWidth;
    private float innerInset;
    private int glowPrimary = 0x2238BDF8;
    private int glowSecondary = 0x0C818CF8;
    private float glowCenterXRatio = 0.22f;
    private boolean highlightBorder;
    private final boolean useHomeBackdrop;
    private int lastBackdropVersion = -1;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint innerRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint focusRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bounds = new RectF();
    private final RectF rimBounds = new RectF();
    private final RectF innerRimBounds = new RectF();
    private final RectF focusRimBounds = new RectF();

    public LiquidGlassWidgetLayout(Context context) {
        super(context);
        this.useHomeBackdrop = context instanceof MainActivity;
        init(context);
    }

    public LiquidGlassWidgetLayout(Context context, AttributeSet attrs) {
        super(context, attrs);
        this.useHomeBackdrop = context instanceof MainActivity;
        init(context);
    }

    public LiquidGlassWidgetLayout(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        this.useHomeBackdrop = context instanceof MainActivity;
        init(context);
    }

    private void init(Context ctx) {
        float d = ctx.getResources().getDisplayMetrics().density;
        radius = 22f * d;
        strokeWidth = Math.max(1.5f, 1.1f * d);
        innerStrokeWidth = Math.max(1.0f, 0.85f * d);
        innerInset = 1.6f * d;
        setWillNotDraw(false);
        rimPaint.setStyle(Paint.Style.STROKE);
        rimPaint.setStrokeWidth(strokeWidth);
        innerRimPaint.setStyle(Paint.Style.STROKE);
        innerRimPaint.setStrokeWidth(innerStrokeWidth);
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
        GlassTheme.enhanceLightReadability(this);
        invalidate();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (!GlassTheme.isDark(getContext())) {
            post(() -> GlassTheme.enhanceLightReadability(this));
        }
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
        float ih = innerInset + innerStrokeWidth * 0.5f;
        innerRimBounds.set(ih, ih, w - ih, h - ih);
        float fHalf = focusRimPaint.getStrokeWidth() * 0.5f;
        focusRimBounds.set(fHalf, fHalf, w - fHalf, h - fHalf);

        boolean dark = GlassTheme.isDark(getContext());
        lastBackdropVersion = GlassBackdrop.getVersion();
        int adaptTint = GlassBackdrop.getTintArgb(dark ? 0x18 : 0x12);
        tintPaint.setColor(adaptTint);

        if (dark) {
            fillPaint.setShader(new LinearGradient(0, 0, 0, h,
                    new int[]{0x7C0B101B, 0x64080C14, 0x5605080F},
                    new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP));

            glowPaint.setShader(new RadialGradient(w * glowCenterXRatio, h * 0.14f, Math.max(w, h) * 0.72f,
                    new int[]{scaleAlpha(glowPrimary, 0.42f), scaleAlpha(glowSecondary, 0.34f), 0x00000000},
                    new float[]{0f, 0.48f, 1f}, Shader.TileMode.CLAMP));

            sheenPaint.setShader(new LinearGradient(0, 0, 0, h * 0.50f,
                    new int[]{0x15FFFFFF, 0x05FFFFFF, 0x00FFFFFF},
                    new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));

            // Double rim specular (balanced subtle outer hairline + recessed inner bevel)
            rimPaint.setShader(new LinearGradient(0, 0, w * 0.35f, h,
                    new int[]{0x54FFFFFF, 0x1AFFFFFF, 0x12FFFFFF, 0x30FFFFFF},
                    new float[]{0f, 0.28f, 0.76f, 1f}, Shader.TileMode.CLAMP));
            innerRimPaint.setShader(new LinearGradient(0, h, w * 0.25f, 0,
                    new int[]{0x1EFFFFFF, 0x06FFFFFF, 0x18FFFFFF},
                    new float[]{0f, 0.50f, 1f}, Shader.TileMode.CLAMP));
        } else {
            if (useHomeBackdrop) {
                fillPaint.setShader(new LinearGradient(0, 0, 0, h,
                        new int[]{0x22FFFFFF, 0x12FFFFFF, 0x0DFFFFFF},
                        new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
            } else {
                // Hub Light Liquid Glass cards: luminous frosted crystal tint with rich dark backing for crisp white ink
                fillPaint.setShader(new LinearGradient(0, 0, 0, h,
                        new int[]{0x3810233B, 0x2A0C1B30, 0x24091526},
                        new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
            }

            glowPaint.setShader(new RadialGradient(w * glowCenterXRatio, h * 0.14f, Math.max(w, h) * 0.72f,
                    new int[]{scaleAlpha(glowPrimary, 0.62f), scaleAlpha(glowSecondary, 0.56f), 0x00000000},
                    new float[]{0f, 0.48f, 1f}, Shader.TileMode.CLAMP));

            sheenPaint.setShader(new LinearGradient(0, 0, 0, h * 0.48f,
                    new int[]{useHomeBackdrop ? 0x24FFFFFF : 0x2EFFFFFF, 0x0AFFFFFF, 0x00FFFFFF},
                    new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));

            // Double rim specular (balanced crystalline hairline + recessed inner bevel)
            rimPaint.setShader(new LinearGradient(0, 0, w * 0.35f, h,
                    new int[]{useHomeBackdrop ? 0x7CFFFFFF : 0xA8FFFFFF, 0x36FFFFFF, 0x24FFFFFF, 0x5EFFFFFF},
                    new float[]{0f, 0.28f, 0.76f, 1f}, Shader.TileMode.CLAMP));
            innerRimPaint.setShader(new LinearGradient(0, h, w * 0.25f, 0,
                    new int[]{0x2CFFFFFF, 0x0AFFFFFF, 0x30FFFFFF},
                    new float[]{0f, 0.50f, 1f}, Shader.TileMode.CLAMP));
        }
    }

    private static int scaleAlpha(int argb, float factor) {
        int a = Math.round(((argb >>> 24) & 0xFF) * factor);
        return (Math.max(0, Math.min(255, a)) << 24) | (argb & 0x00FFFFFF);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (PerfMode.isLite(getContext())) {
            // Lite profile: 2 simple draw calls (translucent fill + crisp rim) — huge Mali-G31 speedup!
            canvas.drawRoundRect(bounds, radius, radius, fillPaint);
            if (isFocused() || highlightBorder) {
                canvas.drawRoundRect(focusRimBounds, radius, radius, focusRimPaint);
            } else {
                canvas.drawRoundRect(rimBounds, radius, radius, rimPaint);
            }
            super.onDraw(canvas);
            return;
        }
        if (useHomeBackdrop && GlassBackdrop.getVersion() != lastBackdropVersion) {
            boolean dark = GlassTheme.isDark(getContext());
            tintPaint.setColor(GlassBackdrop.getTintArgb(dark ? 0x18 : 0x12));
            lastBackdropVersion = GlassBackdrop.getVersion();
        }
        // 1. Single-pass GPU frosted backdrop via BitmapShader (zero clipPath!)
        if (useHomeBackdrop) {
            boolean dark = GlassTheme.isDark(getContext());
            GlassBackdrop.drawRoundSlice(canvas, this, bounds, radius, dark ? 82 : 96);
        }
        // 2. Translucent glass fill + adaptive backdrop tint + radial refraction + specular sheen
        canvas.drawRoundRect(bounds, radius, radius, fillPaint);
        if (useHomeBackdrop) {
            canvas.drawRoundRect(bounds, radius, radius, tintPaint);
        }
        canvas.drawRoundRect(bounds, radius, radius, glowPaint);
        canvas.drawRoundRect(bounds, radius, radius, sheenPaint);
        // 3. Double rim specular (outer hairline + recessed inner bevel) or crisp focus rim
        if (isFocused() || highlightBorder) {
            canvas.drawRoundRect(focusRimBounds, radius, radius, focusRimPaint);
        } else {
            canvas.drawRoundRect(innerRimBounds, Math.max(0f, radius - innerInset), Math.max(0f, radius - innerInset), innerRimPaint);
            canvas.drawRoundRect(rimBounds, radius, radius, rimPaint);
        }
        super.onDraw(canvas);
    }
}
