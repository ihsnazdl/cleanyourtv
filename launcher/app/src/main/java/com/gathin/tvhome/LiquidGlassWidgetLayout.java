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
    private final android.graphics.Path clipPath = new android.graphics.Path();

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
        clipPath.reset();
        clipPath.addRoundRect(bounds, radius, radius, android.graphics.Path.Direction.CW);
        float half = strokeWidth * 0.5f;
        rimBounds.set(half, half, w - half, h - half);
        float ih = innerInset + innerStrokeWidth * 0.5f;
        innerRimBounds.set(ih, ih, w - ih, h - ih);
        float fHalf = focusRimPaint.getStrokeWidth() * 0.5f;
        focusRimBounds.set(fHalf, fHalf, w - fHalf, h - fHalf);

        boolean dark = GlassTheme.isDark(getContext());
        lastBackdropVersion = GlassBackdrop.getVersion();
        int adaptTint = GlassBackdrop.getTintArgb(dark ? 0x26 : 0x1C);
        tintPaint.setColor(adaptTint);

        if (dark) {
            fillPaint.setShader(new LinearGradient(0, 0, 0, h,
                    new int[]{0xAC0B101B, 0x94080C14, 0x8205080F},
                    new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP));

            glowPaint.setShader(new RadialGradient(w * glowCenterXRatio, h * 0.14f, Math.max(w, h) * 0.72f,
                    new int[]{scaleAlpha(glowPrimary, 0.55f), scaleAlpha(glowSecondary, 0.45f), 0x00000000},
                    new float[]{0f, 0.48f, 1f}, Shader.TileMode.CLAMP));

            sheenPaint.setShader(new LinearGradient(0, 0, 0, h * 0.50f,
                    new int[]{0x1FFFFFFF, 0x08FFFFFF, 0x00FFFFFF},
                    new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));

            // Double rim specular (outer sharp specular + recessed inner refraction bevel)
            rimPaint.setShader(new LinearGradient(0, 0, w * 0.35f, h,
                    new int[]{0x6EFFFFFF, 0x24FFFFFF, 0x1AFFFFFF, 0x42FFFFFF},
                    new float[]{0f, 0.28f, 0.76f, 1f}, Shader.TileMode.CLAMP));
            innerRimPaint.setShader(new LinearGradient(0, h, w * 0.25f, 0,
                    new int[]{0x28FFFFFF, 0x08FFFFFF, 0x22FFFFFF},
                    new float[]{0f, 0.50f, 1f}, Shader.TileMode.CLAMP));
        } else {
            fillPaint.setShader(new LinearGradient(0, 0, 0, h,
                    new int[]{0x32FFFFFF, 0x1CFFFFFF, 0x14FFFFFF},
                    new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP));

            glowPaint.setShader(new RadialGradient(w * glowCenterXRatio, h * 0.14f, Math.max(w, h) * 0.72f,
                    new int[]{glowPrimary, glowSecondary, 0x00000000},
                    new float[]{0f, 0.48f, 1f}, Shader.TileMode.CLAMP));

            sheenPaint.setShader(new LinearGradient(0, 0, 0, h * 0.50f,
                    new int[]{0x38FFFFFF, 0x10FFFFFF, 0x00FFFFFF},
                    new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));

            // Double rim specular (outer luminous hairline + recessed inner bevel)
            rimPaint.setShader(new LinearGradient(0, 0, w * 0.35f, h,
                    new int[]{0xAEFFFFFF, 0x3EFFFFFF, 0x2AFFFFFF, 0x6CFFFFFF},
                    new float[]{0f, 0.28f, 0.76f, 1f}, Shader.TileMode.CLAMP));
            innerRimPaint.setShader(new LinearGradient(0, h, w * 0.25f, 0,
                    new int[]{0x34FFFFFF, 0x0CFFFFFF, 0x3CFFFFFF},
                    new float[]{0f, 0.50f, 1f}, Shader.TileMode.CLAMP));
        }
    }

    private static int scaleAlpha(int argb, float factor) {
        int a = Math.round(((argb >>> 24) & 0xFF) * factor);
        return (Math.max(0, Math.min(255, a)) << 24) | (argb & 0x00FFFFFF);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (useHomeBackdrop && GlassBackdrop.getVersion() != lastBackdropVersion) {
            boolean dark = GlassTheme.isDark(getContext());
            tintPaint.setColor(GlassBackdrop.getTintArgb(dark ? 0x26 : 0x1C));
            lastBackdropVersion = GlassBackdrop.getVersion();
        }
        // 1. Downsampled pre-blurred frosted backdrop slice (Android 10 compatible, ~5 KB RAM!)
        if (useHomeBackdrop) {
            boolean dark = GlassTheme.isDark(getContext());
            canvas.save();
            canvas.clipPath(clipPath);
            GlassBackdrop.drawSlice(canvas, this, bounds, dark ? 115 : 155);
            canvas.restore();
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
