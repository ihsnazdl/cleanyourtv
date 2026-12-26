package com.gathin.tvhome;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

/** Draws the tvOS style lighter band behind the first (dock) row and adds a gap below it. */
public class DockDecoration extends RecyclerView.ItemDecoration {

    private final int dockSize;
    private final float density;
    private final Paint band = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint innerGlow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outerGlow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bottomBounce = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final RectF rimRect = new RectF();

    /** Focused tile glow tracking state (smoothly slides and fades inside the Light Liquid Glass dock). */
    private int focusAccentRgb = 0x7DD3FC;
    private int targetAccentRgb = 0x7DD3FC;
    private float focusGlowAlpha;
    private float glowCenterX = Float.NaN;
    private float targetGlowCenterX = Float.NaN;
    private long lastFrameMs;
    private static final long GLOW_FADE_MS = 220L;

    /** Extra band below the tiles for their names (always_show_names or focused dock tile), in px. */
    private final float maxNamesRoom;
    private final boolean alwaysNames;
    private float currentNamesRoom;
    private float animFromRoom;
    private float animTargetRoom;
    private long animStartMs;
    private boolean animInitialized;
    private static final long ROOM_ANIM_MS = 190L;
    /** Light glass like the top bar's pills (config.xml dock_glass): a white tint that fades downwards. */
    private final boolean lightGlass;
    /** Padding all round the tiles equal to the gap between them (config.xml dock_even_padding). */
    private final boolean evenPadding;
    /** The band's top and bottom the glass gradient was made for; it is remade when they move. */
    private float shaderTop = Float.NaN, shaderBottom = Float.NaN;
    /** Draw the band and its edge (config.xml dock_band); false leaves the tiles floating on the wallpaper. */
    private final boolean bandVisible;
    /** single_row: the tiles after the dock share its row, so they take the same offsets to stay level with it. */
    private final boolean singleRow;
    /** dock_band_all: in a single row, the band runs behind every app instead of the dock apps only. */
    private final boolean bandAll;

    /**
     * @param translucent the cinematic shelf's band: the artwork and the glow show through it.
     * @param names       the dock tiles show their names, so the band reaches down over them.
     * @param opacity     the plain band's opacity in percent (dock_opacity), so a wallpaper can show through it.
     * @param lightGlass  a light frosted band like the pills, for a sky or wallpaper behind it.
     * @param evenPadding the band's padding is the gap between the tiles on all four sides (dock_even_padding).
     * @param bandVisible false skips the band and its edge, so the tiles float on the wallpaper (dock_band).
     * @param singleRow   every app sits in the dock's row (single_row); the band covers the dock apps only, unless bandAll.
     * @param bandAll     with singleRow, the band runs behind every app in the row (dock_band_all).
     */
    DockDecoration(int dockSize, float density, boolean translucent, boolean names, int opacity, boolean lightGlass,
                   boolean evenPadding, boolean bandVisible, boolean singleRow, boolean bandAll) {
        this.dockSize = dockSize;
        this.singleRow = singleRow;
        this.bandAll = singleRow && bandAll;
        this.density = density;
        this.alwaysNames = names;
        this.maxNamesRoom = 22 * density;
        this.currentNamesRoom = names ? this.maxNamesRoom : 0f;
        this.animTargetRoom = this.currentNamesRoom;
        this.lightGlass = lightGlass;
        this.evenPadding = evenPadding;
        this.bandVisible = bandVisible;
        band.setColor(translucent ? 0x8C121014 : (Math.round(opacity * 2.55f) << 24) | 0x141416);
        edge.setStyle(Paint.Style.STROKE);
        edge.setStrokeWidth(Math.max(1.2f * density, 1.5f));
        edge.setColor(lightGlass ? 0x88FFFFFF : translucent ? 0x26FFFFFF : 0x1FFFFFFF);
        outerGlow.setStyle(Paint.Style.STROKE);
    }

    /** Updates the tinted glow color used inside and behind the Light Liquid Glass dock when a dock tile is focused. */
    void setFocusColor(int argb) {
        int rgb = argb & 0xFFFFFF;
        // Blend slightly with white so dark/saturated brand colors still read as luminous liquid-glass light.
        int r = (((rgb >> 16) & 0xFF) * 3 + 255) / 4;
        int g = (((rgb >> 8) & 0xFF) * 3 + 255) / 4;
        int b = ((rgb & 0xFF) * 3 + 255) / 4;
        targetAccentRgb = (r << 16) | (g << 8) | b;
        if (focusGlowAlpha <= 0.01f) {
            focusAccentRgb = targetAccentRgb;
        }
    }

    private static int mixRgb(int fromRgb, int toRgb, float t) {
        int fr = (fromRgb >> 16) & 0xFF, fg = (fromRgb >> 8) & 0xFF, fb = fromRgb & 0xFF;
        int tr = (toRgb >> 16) & 0xFF, tg = (toRgb >> 8) & 0xFF, tb = toRgb & 0xFF;
        int r = Math.round(fr + (tr - fr) * t);
        int g = Math.round(fg + (tg - fg) * t);
        int b = Math.round(fb + (tb - fb) * t);
        return (r << 16) | (g << 8) | b;
    }

    /** Concentric corners: the band's radius is the tiles' radius plus the band's padding around them. */
    static float radiusPx(float tileRadiusPx, float paddingPx) {
        return tileRadiusPx + paddingPx;
    }

    /**
     * The band's padding on every side for dock_even_padding: the gap between two dock tiles (a cell minus its tile, as
     * AppAdapter.tileWidthPx lays them out), capped by the room the grid leaves at its edges.
     */
    static float evenPaddingPx(int innerWidthPx, int columns, int tileWidthPx, float roomPx) {
        float gap = columns > 0 ? innerWidthPx / (float) columns - tileWidthPx : 0f;
        return Math.max(0f, Math.min(gap, roomPx));
    }

    @Override
    public void getItemOffsets(@NonNull Rect outRect, @NonNull View view, @NonNull RecyclerView parent,
                               @NonNull RecyclerView.State state) {
        int pos = parent.getChildAdapterPosition(view);
        if (pos >= 0 && (singleRow || pos < dockSize)) {
            outRect.top = (int) (6 * density);
            outRect.bottom = (int) (12 * density);
        }
    }

    @Override
    public void onDraw(@NonNull Canvas c, @NonNull RecyclerView parent, @NonNull RecyclerView.State state) {
        if (!bandVisible) return;
        boolean any = false;
        boolean dockFocused = false;
        int cardWidth = 0;
        float focusedCx = Float.NaN;
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            int pos = parent.getChildAdapterPosition(child);
            if (pos < 0 || (!bandAll && pos >= dockSize)) continue;
            RecyclerView.ViewHolder vh = parent.getChildViewHolder(child);
            View card = vh instanceof AppAdapter.Holder ? ((AppAdapter.Holder) vh).card : child.findViewById(R.id.card);
            if (card == null) continue;
            float l = child.getLeft() + card.getLeft();
            float t = child.getTop() + card.getTop() + child.getTranslationY();
            float r = l + card.getWidth();
            float b = t + card.getHeight();
            cardWidth = card.getWidth();
            if (card.isFocused()) {
                dockFocused = true;
                focusedCx = (l + r) * 0.5f;
            }
            if (!any) {
                rect.set(l, t, r, b);
                any = true;
            } else {
                rect.union(l, t, r, b);
            }
        }
        if (!any) return;
        float pad = 14 * density;
        // The band can only draw inside the grid, and the first and last dock tiles sit 12dp in from its
        // edges: a full 14dp at the sides sliced the rounded ends flat (#454). Keep the sides, with the
        // 1dp edge line, inside the grid; the top and bottom have room.
        // 22dp at the sides (the grid's 10dp padding makes room): a focused first or last tile grows about 7dp
        // outwards and still keeps about the band's top margin from its rounded end.
        float sidePad = 22 * density;
        float side = Math.max(0f, Math.min(sidePad, Math.min(rect.left, parent.getWidth() - rect.right) - density));
        float radius = AppAdapter.cornerRadius(cardWidth, density);
        if (evenPadding) {
            // The same padding on all four sides, so the band's corners are concentric with the tiles' everywhere.
            int inner = parent.getWidth() - parent.getPaddingLeft() - parent.getPaddingRight();
            // A single row's tiles can run off the screen, so only its top limits the padding; its ends are clamped below.
            float room = (singleRow ? rect.top : Math.min(rect.top, Math.min(rect.left, parent.getWidth() - rect.right))) - density;
            float even = evenPaddingPx(inner, dockSize, cardWidth, room);
            rect.inset(-even, -even);
            radius = radiusPx(radius, even);
        } else {
            // dock_even_padding off: the band as before, with its fixed 26 dp corners.
            rect.inset(singleRow ? -sidePad : -side, -pad);
            radius = 26 * density;
        }
        if (singleRow) {
            // Tiles past the screen's edge: the band stops at the grid's edge with its rounded end instead of being
            // sliced square there.
            rect.left = Math.max(rect.left, density);
            rect.right = Math.min(rect.right, parent.getWidth() - density);
        }
        float wantRoom = (alwaysNames || dockFocused) ? maxNamesRoom : 0f;
        long now = SystemClock.uptimeMillis();
        if (!animInitialized) {
            animInitialized = true;
            currentNamesRoom = wantRoom;
            animFromRoom = wantRoom;
            animTargetRoom = wantRoom;
        } else if (wantRoom != animTargetRoom) {
            animFromRoom = currentNamesRoom;
            animTargetRoom = wantRoom;
            animStartMs = now;
        }
        if (currentNamesRoom != animTargetRoom) {
            float t = Math.min(1f, (now - animStartMs) / (float) ROOM_ANIM_MS);
            float ease = 1f - (1f - t) * (1f - t) * (1f - t);
            currentNamesRoom = animFromRoom + (animTargetRoom - animFromRoom) * ease;
            if (t < 1f) {
                parent.postInvalidateOnAnimation();
            } else {
                currentNamesRoom = animTargetRoom;
            }
        }
        rect.bottom += currentNamesRoom;
        if (!lightGlass) {
            c.drawRoundRect(rect, radius, radius, band);
            c.drawRoundRect(rect, radius, radius, edge);
            return;
        }

        // Smooth focus glow fade & horizontal tracking animation
        float dt = lastFrameMs == 0L ? 0.016f : Math.min(0.05f, (now - lastFrameMs) / 1000f);
        lastFrameMs = now;
        float wantAlpha = dockFocused ? 1f : 0f;
        float alphaStep = dt / (GLOW_FADE_MS / 1000f);
        boolean animMore = false;
        if (Math.abs(focusGlowAlpha - wantAlpha) > 0.01f) {
            focusGlowAlpha = focusGlowAlpha < wantAlpha
                    ? Math.min(wantAlpha, focusGlowAlpha + alphaStep)
                    : Math.max(wantAlpha, focusGlowAlpha - alphaStep);
            animMore = true;
        } else {
            focusGlowAlpha = wantAlpha;
        }

        if (!Float.isNaN(focusedCx)) {
            targetGlowCenterX = focusedCx;
        } else if (Float.isNaN(targetGlowCenterX)) {
            targetGlowCenterX = rect.centerX();
        }
        if (Float.isNaN(glowCenterX)) {
            glowCenterX = targetGlowCenterX;
        } else if (Math.abs(glowCenterX - targetGlowCenterX) > 1.0f) {
            glowCenterX += (targetGlowCenterX - glowCenterX) * Math.min(1f, dt * 11f);
            animMore = true;
        } else {
            glowCenterX = targetGlowCenterX;
        }

        if (focusAccentRgb != targetAccentRgb) {
            focusAccentRgb = mixRgb(focusAccentRgb, targetAccentRgb, Math.min(1f, dt * 10f));
            if (Math.abs(((focusAccentRgb >> 16) & 0xFF) - ((targetAccentRgb >> 16) & 0xFF)) > 2
                    || Math.abs(((focusAccentRgb >> 8) & 0xFF) - ((targetAccentRgb >> 8) & 0xFF)) > 2
                    || Math.abs((focusAccentRgb & 0xFF) - (targetAccentRgb & 0xFF)) > 2) {
                animMore = true;
            } else {
                focusAccentRgb = targetAccentRgb;
            }
        }
        if (animMore) parent.postInvalidateOnAnimation();

        // 1. Soft outer ambient halo behind the dock capsule when a dock tile is focused
        if (focusGlowAlpha > 0.01f) {
            float maxHalo = Math.max(0f, Math.min(10f * density,
                    Math.min(rect.top, Math.min(rect.left, parent.getWidth() - rect.right)) - density));
            int rings = 8;
            if (maxHalo > 1f) {
                float step = maxHalo / rings;
                outerGlow.setStrokeWidth(step + 0.8f);
                int baseAlpha = Math.round(0x4A * focusGlowAlpha);
                for (int i = 0; i < rings; i++) {
                    float o = step * (i + 0.5f);
                    float falloff = (1f - (float) i / rings);
                    int a = Math.round(baseAlpha * falloff * falloff);
                    outerGlow.setColor((a << 24) | focusAccentRgb);
                    c.drawRoundRect(rect.left - o, rect.top - o, rect.right + o, rect.bottom + o,
                            radius + o, radius + o, outerGlow);
                }
            }
        }

        // 2. Luminous Light Liquid Glass frosted white body (slightly brighter when focused)
        if (rect.top != shaderTop || rect.bottom != shaderBottom) {
            band.setShader(new LinearGradient(0, rect.top, 0, rect.bottom,
                    new int[]{0x4EFFFFFF, 0x2BFFFFFF, 0x36FFFFFF},
                    new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
            sheen.setShader(new LinearGradient(0, rect.top, 0, rect.top + rect.height() * 0.46f,
                    new int[]{0x48FFFFFF, 0x12FFFFFF, 0x00FFFFFF},
                    new float[]{0f, 0.48f, 1f}, Shader.TileMode.CLAMP));
            bottomBounce.setShader(new LinearGradient(0, rect.bottom - rect.height() * 0.30f, 0, rect.bottom,
                    new int[]{0x00FFFFFF, 0x26FFFFFF},
                    null, Shader.TileMode.CLAMP));
            shaderTop = rect.top;
            shaderBottom = rect.bottom;
        }
        c.drawRoundRect(rect, radius, radius, band);

        // 3. Dynamic inner radial glow behind the focused app inside the glass slab
        if (focusGlowAlpha > 0.01f) {
            float glowRadius = Math.max(rect.height() * 1.95f, rect.width() * 0.36f);
            int centerCol = (Math.round(0x66 * focusGlowAlpha) << 24) | focusAccentRgb;
            int midCol = (Math.round(0x2A * focusGlowAlpha) << 24) | focusAccentRgb;
            innerGlow.setShader(new RadialGradient(
                    glowCenterX, rect.top + rect.height() * 0.44f, glowRadius,
                    new int[]{centerCol, midCol, 0x00000000},
                    new float[]{0f, 0.48f, 1f}, Shader.TileMode.CLAMP));
            c.drawRoundRect(rect, radius, radius, innerGlow);
        } else {
            // Subtle cool-white refraction even at rest so it unmistakably reads as Liquid Glass
            float glowRadius = rect.width() * 0.48f;
            innerGlow.setShader(new RadialGradient(
                    rect.centerX(), rect.top + rect.height() * 0.10f, glowRadius,
                    new int[]{0x28FFFFFF, 0x0CFFFFFF, 0x00FFFFFF},
                    new float[]{0f, 0.50f, 1f}, Shader.TileMode.CLAMP));
            c.drawRoundRect(rect, radius, radius, innerGlow);
        }

        // 4. Curved top specular sheen + bottom bounce reflection (GPU clipRect only)
        c.save();
        c.clipRect(rect.left, rect.top, rect.right, rect.top + rect.height() * 0.46f);
        c.drawRoundRect(rect, radius, radius, sheen);
        c.restore();

        c.save();
        c.clipRect(rect.left, rect.bottom - rect.height() * 0.30f, rect.right, rect.bottom);
        c.drawRoundRect(rect, radius, radius, bottomBounce);
        c.restore();

        // 5. Crisp Light Liquid Glass rim (shifts luminous with focus glow)
        float half = edge.getStrokeWidth() * 0.5f;
        rimRect.set(rect.left + half, rect.top + half, rect.right - half, rect.bottom - half);
        int topRimAlpha = Math.round(0x8E + (0xD8 - 0x8E) * focusGlowAlpha);
        int midRim = focusGlowAlpha > 0.05f
                ? ((Math.round(0x46 + 0x44 * focusGlowAlpha) << 24) | focusAccentRgb)
                : 0x46FFFFFF;
        int botRimAlpha = Math.round(0x62 + (0x92 - 0x62) * focusGlowAlpha);
        edge.setShader(new LinearGradient(0, rimRect.top, 0, rimRect.bottom,
                new int[]{(topRimAlpha << 24) | 0xFFFFFF, midRim, (botRimAlpha << 24) | 0xFFFFFF},
                new float[]{0f, 0.46f, 1f}, Shader.TileMode.CLAMP));
        c.drawRoundRect(rimRect, Math.max(0f, radius - half), Math.max(0f, radius - half), edge);
    }
}
