package com.gathin.tvhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.View;

/**
 * Translucent glass focus highlight with a soft, wide Gaussian-blurred color gradient aura that
 * adapts to the focused app or channel's palette. The bloom is pre-rendered into a tiny 1/3-scale
 * bitmap whenever size or color changes, so spring moves cost a single GPU bilinear blit per frame.
 */
public class GlassView extends View {
    /** Generous inset around the card so the blurred radial gradient diffuses smoothly to 0% alpha. */
    static final float GLOW_INSET_DP = 34f;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint specular = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF rect = new RectF();
    private final Rect fullBounds = new Rect();
    private final float density;
    private float radius;
    /** Glow colour as 0xRRGGBB: dynamically adapts to the focused app or channel. */
    private int glowRgb = 0xFFFFFF;
    /** Whether a vivid adaptive color is active (true for apps/channels, false for plain white). */
    private boolean hasAccent;
    /** glass_style rim or halo: no sheen and no fill, only the crisp rim (and, for halo, softer bloom). */
    private boolean flat;
    private boolean halo;

    private Bitmap bloomBmp;
    private int bloomW, bloomH, bloomRgb;
    private float bloomRadius;
    private boolean bloomHasAccent, bloomFlat, bloomHalo;

    public GlassView(Context context, AttributeSet attrs) {
        super(context, attrs);
        density = getResources().getDisplayMetrics().density;
        radius = 20f * density;
        rim.setStyle(Paint.Style.STROKE);
        rim.setStrokeWidth(1.5f * density);
        rim.setColor(0xD8FFFFFF);
        // Hardware layer caches the entire focus slab so spring translation stays 60 FPS on Mali-G52.
        setLayerType(LAYER_TYPE_HARDWARE, null);
    }

    /** Tints the blurred gradient bloom and glass rim; 0 restores soft white glass. */
    void setAccent(int argb) {
        if (argb == 0) {
            glowRgb = 0xFFFFFF;
            hasAccent = false;
            rim.setColor(0xD8FFFFFF);
        } else {
            glowRgb = argb & 0xFFFFFF;
            hasAccent = true;
            // Lift accent 68% toward white so the edge stays glassy and crisp over dark & light tiles.
            int r = (((glowRgb >> 16) & 0xFF) + 255 * 2) / 3;
            int g = (((glowRgb >> 8) & 0xFF) + 255 * 2) / 3;
            int b = ((glowRgb & 0xFF) + 255 * 2) / 3;
            rim.setColor(0xE0000000 | (r << 16) | (g << 8) | b);
        }
        invalidate();
    }

    /** One of Config's GLASS_* styles. */
    void setStyle(String style) {
        flat = Config.GLASS_RIM.equals(style) || Config.GLASS_HALO.equals(style);
        halo = Config.GLASS_HALO.equals(style);
        rim.setStrokeWidth((flat ? 2f : 1.5f) * density);
        invalidate();
    }

    void setRadius(float px) {
        radius = px;
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        fullBounds.set(0, 0, w, h);
        fill.setShader(new LinearGradient(0, 0, 0, h, 0x24FFFFFF, 0x08FFFFFF, Shader.TileMode.CLAMP));
        specular.setShader(new LinearGradient(0, 0, 0, h * 0.42f, 0x48FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
    }

    private void ensureBloomBitmap(int w, int h) {
        if (w <= 0 || h <= 0) return;
        if (bloomBmp != null && !bloomBmp.isRecycled()
                && bloomW == w && bloomH == h && bloomRgb == glowRgb
                && bloomHasAccent == hasAccent && bloomFlat == flat && bloomHalo == halo
                && Math.abs(bloomRadius - radius) < 0.5f) {
            return;
        }
        if (bloomBmp != null && !bloomBmp.isRecycled()) {
            bloomBmp.recycle();
        }
        // 1/3 scale (~1/4 in Lite mode): tiny RAM (~50-70 KB), zero banding after bilinear GPU upscale.
        float scale = PerfMode.isLite(getContext()) ? 0.25f : 0.34f;
        int bw = Math.max(24, Math.round(w * scale));
        int bh = Math.max(24, Math.round(h * scale));
        Bitmap bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);

        float insetS = GLOW_INSET_DP * density * scale;
        float radS = radius * scale;
        RectF cardS = new RectF(insetS, insetS, bw - insetS, bh - insetS);
        float cx = bw * 0.5f;
        float cy = bh * 0.5f;

        // Strength calibrated: rich atmospheric color aura for apps/channels, gentler for plain white/halo.
        float strength = flat ? 0.55f : (hasAccent ? 1.0f : 0.62f);

        // Pass 1: Wide elliptical spreading radial gradient fading organically to 0% at edges.
        int a0 = Math.round(0x8A * strength);
        int a1 = Math.round(0x64 * strength);
        int a2 = Math.round(0x36 * strength);
        int a3 = Math.round(0x16 * strength);
        int a4 = Math.round(0x05 * strength);
        RadialGradient rg = new RadialGradient(
                0f, 0f, 1f,
                new int[]{
                        (a0 << 24) | glowRgb,
                        (a1 << 24) | glowRgb,
                        (a2 << 24) | glowRgb,
                        (a3 << 24) | glowRgb,
                        (a4 << 24) | glowRgb,
                        glowRgb // 0x00 alpha
                },
                new float[]{0f, 0.36f, 0.56f, 0.74f, 0.89f, 1f},
                Shader.TileMode.CLAMP);
        Matrix m = new Matrix();
        m.setScale(bw * 0.50f, bh * 0.50f);
        m.postTranslate(cx, cy);
        rg.setLocalMatrix(m);
        Paint radPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        radPaint.setShader(rg);
        c.drawRect(0, 0, bw, bh, radPaint);

        // Pass 2: True Gaussian blur halo hugging the rounded card contour (software canvas = silky blur).
        float blurR = Math.max(2f, insetS * 0.62f);
        Paint blurPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        int haloAlpha = Math.round((hasAccent ? 0xA8 : 0x6E) * (flat ? 0.55f : 1f));
        blurPaint.setColor((haloAlpha << 24) | glowRgb);
        blurPaint.setMaskFilter(new BlurMaskFilter(blurR, BlurMaskFilter.Blur.NORMAL));
        // Expand slightly past the card edge so the Gaussian tail wraps evenly around every corner.
        float expand = Math.max(0.5f, insetS * 0.08f);
        c.drawRoundRect(
                cardS.left - expand, cardS.top - expand,
                cardS.right + expand, cardS.bottom + expand,
                radS + expand, radS + expand, blurPaint);

        // Pass 3: Punch out the card interior so the colored blur only radiates around/behind the tile
        // and never fogs or washes out the app/channel artwork inside.
        Paint clearPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        clearPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
        c.drawRoundRect(cardS, radS, radS, clearPaint);

        bloomBmp = bmp;
        bloomW = w;
        bloomH = h;
        bloomRgb = glowRgb;
        bloomHasAccent = hasAccent;
        bloomFlat = flat;
        bloomHalo = halo;
        bloomRadius = radius;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        float inset = GLOW_INSET_DP * density;
        rect.set(inset, inset, w - inset, h - inset);

        if (!flat || halo) {
            ensureBloomBitmap(w, h);
            if (bloomBmp != null && !bloomBmp.isRecycled()) {
                fullBounds.set(0, 0, w, h);
                canvas.drawBitmap(bloomBmp, null, fullBounds, bmpPaint);
            }
        }
        if (flat) {
            canvas.drawRoundRect(rect, radius, radius, rim);
            return;
        }

        // Subtle glass sheen & crisp accent-tinted rim on the focused tile edge.
        canvas.drawRoundRect(rect, radius, radius, fill);
        canvas.save();
        canvas.clipRect(rect.left, rect.top, rect.right, rect.top + rect.height() * 0.42f);
        canvas.drawRoundRect(rect, radius, radius, specular);
        canvas.restore();
        canvas.drawRoundRect(rect, radius, radius, rim);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (bloomBmp != null && !bloomBmp.isRecycled()) {
            bloomBmp.recycle();
        }
        bloomBmp = null;
    }
}
