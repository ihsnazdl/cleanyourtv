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
    private final Paint innerRefraction = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bottomBounce = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tintVeil = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint innerEdge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final RectF rimRect = new RectF();
    private final RectF innerRimRect = new RectF();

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
    /** The band's bounds the glass gradients were made for; rebuilt only when they move or theme flips. */
    private float shaderLeft = Float.NaN, shaderRight = Float.NaN;
    private float shaderTop = Float.NaN, shaderBottom = Float.NaN;
    private int lastTintColor;
    private boolean lastDarkGlass;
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
        innerEdge.setStyle(Paint.Style.STROKE);
        innerEdge.setStrokeWidth(Math.max(0.85f * density, 1.0f));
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
            if (card.isFocused()) dockFocused = true;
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
        boolean liteMode = PerfMode.isLite(parent.getContext());
        if (liteMode) {
            currentNamesRoom = wantRoom;
            animFromRoom = wantRoom;
            animTargetRoom = wantRoom;
            animInitialized = true;
        } else {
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
        }
        rect.bottom += currentNamesRoom;
        if (!lightGlass) {
            c.drawRoundRect(rect, radius, radius, band);
            c.drawRoundRect(rect, radius, radius, edge);
            return;
        }

        // Live switch between Light Liquid Glass and Dark Liquid Glass (Control Center toggle)
        boolean darkGlass = GlassTheme.isDark(parent.getContext());
        if (darkGlass != lastDarkGlass) {
            lastDarkGlass = darkGlass;
            shaderTop = Float.NaN;
        }
        float half = edge.getStrokeWidth() * 0.5f;
        rimRect.set(rect.left + half, rect.top + half, rect.right - half, rect.bottom - half);
        float iInset = 1.6f * density + innerEdge.getStrokeWidth() * 0.5f;
        innerRimRect.set(rect.left + iInset, rect.top + iInset, rect.right - iInset, rect.bottom - iInset);
        if (rect.top != shaderTop || rect.bottom != shaderBottom
                || rect.left != shaderLeft || rect.right != shaderRight) {
            if (darkGlass) {
                band.setShader(new LinearGradient(0, rect.top, 0, rect.bottom,
                        new int[]{0x7A0A0F1A, 0x62070B13, 0x6B060910},
                        new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
                innerRefraction.setShader(new RadialGradient(
                        rect.centerX(), rect.top + rect.height() * 0.10f, rect.width() * 0.48f,
                        new int[]{0x12FFFFFF, 0x04FFFFFF, 0x00FFFFFF},
                        new float[]{0f, 0.50f, 1f}, Shader.TileMode.CLAMP));
                sheen.setShader(new LinearGradient(0, rect.top, 0, rect.bottom,
                        new int[]{0x18FFFFFF, 0x05FFFFFF, 0x00FFFFFF, 0x00FFFFFF},
                        new float[]{0f, 0.22f, 0.46f, 1f}, Shader.TileMode.CLAMP));
                bottomBounce.setShader(new LinearGradient(0, rect.top, 0, rect.bottom,
                        new int[]{0x00FFFFFF, 0x00FFFFFF, 0x0CFFFFFF},
                        new float[]{0f, 0.70f, 1f}, Shader.TileMode.CLAMP));
                edge.setShader(new LinearGradient(0, rimRect.top, rimRect.right * 0.35f, rimRect.bottom,
                        new int[]{0x50FFFFFF, 0x1AFFFFFF, 0x2EFFFFFF},
                        new float[]{0f, 0.46f, 1f}, Shader.TileMode.CLAMP));
                innerEdge.setShader(new LinearGradient(0, innerRimRect.bottom, innerRimRect.right * 0.25f, innerRimRect.top,
                        new int[]{0x1CFFFFFF, 0x06FFFFFF, 0x18FFFFFF},
                        new float[]{0f, 0.50f, 1f}, Shader.TileMode.CLAMP));
            } else {
                band.setShader(new LinearGradient(0, rect.top, 0, rect.bottom,
                        new int[]{0x30FFFFFF, 0x1AFFFFFF, 0x20FFFFFF},
                        new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
                innerRefraction.setShader(new RadialGradient(
                        rect.centerX(), rect.top + rect.height() * 0.10f, rect.width() * 0.48f,
                        new int[]{0x18FFFFFF, 0x06FFFFFF, 0x00FFFFFF},
                        new float[]{0f, 0.50f, 1f}, Shader.TileMode.CLAMP));
                sheen.setShader(new LinearGradient(0, rect.top, 0, rect.bottom,
                        new int[]{0x2AFFFFFF, 0x0AFFFFFF, 0x00FFFFFF, 0x00FFFFFF},
                        new float[]{0f, 0.22f, 0.46f, 1f}, Shader.TileMode.CLAMP));
                bottomBounce.setShader(new LinearGradient(0, rect.top, 0, rect.bottom,
                        new int[]{0x00FFFFFF, 0x00FFFFFF, 0x16FFFFFF},
                        new float[]{0f, 0.70f, 1f}, Shader.TileMode.CLAMP));
                edge.setShader(new LinearGradient(0, rimRect.top, rimRect.right * 0.35f, rimRect.bottom,
                        new int[]{0x7CFFFFFF, 0x2CFFFFFF, 0x4EFFFFFF},
                        new float[]{0f, 0.46f, 1f}, Shader.TileMode.CLAMP));
                innerEdge.setShader(new LinearGradient(0, innerRimRect.bottom, innerRimRect.right * 0.25f, innerRimRect.top,
                        new int[]{0x24FFFFFF, 0x08FFFFFF, 0x26FFFFFF},
                        new float[]{0f, 0.50f, 1f}, Shader.TileMode.CLAMP));
            }
            shaderLeft = rect.left;
            shaderRight = rect.right;
            shaderTop = rect.top;
            shaderBottom = rect.bottom;
        }
        if (liteMode) {
            // Lite profile: 2 simple draw calls (band + outer hairline rim), zero BitmapShader/refraction passes
            c.drawRoundRect(rect, radius, radius, band);
            c.drawRoundRect(rimRect, Math.max(0f, radius - half), Math.max(0f, radius - half), edge);
            return;
        }
        // 1. Single-pass GPU frosted backdrop via BitmapShader (zero clipPath!)
        GlassBackdrop.drawRoundSlice(c, parent, rect, radius, darkGlass ? 78 : 92);

        // 2. Glass body + adaptive tint + inner refraction
        c.drawRoundRect(rect, radius, radius, band);
        int tint = GlassBackdrop.getTintArgb(darkGlass ? 0x15 : 0x10);
        if (tint != lastTintColor) {
            lastTintColor = tint;
            tintVeil.setColor(tint);
        }
        c.drawRoundRect(rect, radius, radius, tintVeil);
        c.drawRoundRect(rect, radius, radius, innerRefraction);

        // Curved top specular sheen + bottom bounce reflection without clipRect save/restore state switches
        c.drawRoundRect(rect, radius, radius, sheen);
        c.drawRoundRect(rect, radius, radius, bottomBounce);

        // 3. Double rim specular (outer sharp hairline + recessed inner bevel)
        c.drawRoundRect(innerRimRect, Math.max(0f, radius - iInset), Math.max(0f, radius - iInset), innerEdge);
        c.drawRoundRect(rimRect, Math.max(0f, radius - half), Math.max(0f, radius - half), edge);
    }
}
