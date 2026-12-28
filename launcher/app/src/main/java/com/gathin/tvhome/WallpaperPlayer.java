package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.Drawable;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import java.io.File;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Displays and rotates theme wallpapers, automatic online wallpapers (Bing HD / Picsum),
 * and manual wallpapers (static image, animated GIF, or muted looping video) while Home is visible.
 */
final class WallpaperPlayer {
    private final FrameLayout root;
    private final Context appContext;
    private final ImageView image;
    private final ImageView customImage;
    private final TextureView videoView;
    private final View mediaScrim;
    private MediaPlayer mediaPlayer;
    private Surface videoSurface;
    private String activeMediaKey = "";
    private String activeKind = "none";
    private Drawable activeGif;
    private Bitmap customCurrent;
    private boolean customActive;
    private final Handler autoHandler = new Handler(Looper.getMainLooper());
    private final Runnable autoTick = new Runnable() {
        @Override public void run() {
            if (closed || !active) return;
            if (AutoWallpaperManager.isDue(appContext)) {
                AutoWallpaperManager.rotateAsync(appContext, false, WallpaperPlayer.this::reloadCustomWallpaper);
            }
            autoHandler.postDelayed(this, 60_000L);
        }
    };
    private final int backgroundColor;
    private final List<File> files;
    private final long interval;
    private final String order;
    private final SharedPreferences preferences;
    private final ExecutorService decoder = Executors.newSingleThreadExecutor();
    private final Random random = new Random();
    private final int width;
    /** config wallpaper_true_color: ARGB_8888 instead of RGB_565. */
    private final Bitmap.Config bitmapConfig;
    private final int height;
    /** wallpaper_dim as an ARGB black, painted into each picture once instead of a full-screen shade view. */
    private final int dimColor;
    /** The picture on screen, released once the next one has been drawn. */
    private Bitmap current;
    private boolean active;
    private boolean closed;
    private boolean loading;
    private String displayed = "";
    /** wallpaper_captions: the shown picture's name from wallpapers/captions.txt; null when off or there are none. */
    private final TextView caption;
    private final Map<String, String> names;
    /** The grid is scrolled away from the dock, so the caption is faded out (scrolledAway). */
    private boolean captionAway;
    /** wallpaper_moods: the collection's groups by time of day; empty rotates through all of it. */
    private final Map<String, Set<String>> moods;
    /** config.xml latitude and longitude for the sun's times, and today's {sunrise, sunset} once worked out. */
    private final String latitude, longitude;
    private LocalDate sunDay;
    private int[] sun;

    WallpaperPlayer(Context context, FrameLayout root, Config config) {
        this.root = root;
        this.appContext = context.getApplicationContext();
        backgroundColor = config.backgroundColor;
        files = new ArrayList<>(config.wallpapers);
        interval = config.wallpaperRotationMinutes * 60_000L;
        bitmapConfig = config.wallpaperTrueColor ? Bitmap.Config.ARGB_8888 : Bitmap.Config.RGB_565;
        dimColor = config.wallpaperDim > 0 ? (config.wallpaperDim * 255 / 100) << 24 : 0;
        order = config.wallpaperOrder;
        preferences = context.getSharedPreferences("wallpaper_rotation", Context.MODE_PRIVATE);
        moods = config.wallpaperMoods;
        latitude = moods.isEmpty() ? "" : context.getString(R.string.latitude);
        longitude = moods.isEmpty() ? "" : context.getString(R.string.longitude);
        String collection = collectionKey(files);
        if (!collection.equals(preferences.getString("collection", ""))) {
            preferences.edit().putString("collection", collection)
                    .remove("image").remove("changed").apply();
        }
        DisplayMetrics metrics = context.getResources().getDisplayMetrics();
        width = metrics.widthPixels;
        height = metrics.heightPixels;
        image = new ImageView(context);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        customImage = new ImageView(context);
        customImage.setScaleType(ImageView.ScaleType.CENTER_CROP);
        customImage.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        videoView = new TextureView(context);
        videoView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        mediaScrim = new View(context);
        mediaScrim.setBackgroundColor(0x47000000);
        mediaScrim.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        names = config.wallpaperCaptions && config.wallpaperEnabled && !files.isEmpty()
                ? WallpaperCaptions.read(files.get(0).getParentFile()) : Collections.emptyMap();
        caption = names.isEmpty() ? null : makeCaption(context, root);
        if (config.wallpaperEnabled && !files.isEmpty()) {
            root.addView(image, 0, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            showFirst();
        }
        reloadCustomWallpaper();
    }

    static File customFile(Context ctx) {
        File existing = AutoWallpaperManager.uploadedMediaFile(ctx);
        if (existing != null) return existing;
        return new File(ctx.getApplicationContext().getFilesDir(), "custom_wallpaper.jpg");
    }

    boolean hasCustomWallpaper() {
        return customActive;
    }

    void setCustomWallpaperHidden(boolean hidden) {
        if (!customActive) return;
        int vis = hidden ? View.GONE : View.VISIBLE;
        if ("video".equals(activeKind)) {
            videoView.setVisibility(vis);
            mediaScrim.setVisibility(vis);
            try {
                if (mediaPlayer != null) {
                    if (hidden && mediaPlayer.isPlaying()) mediaPlayer.pause();
                    else if (!hidden && active && !mediaPlayer.isPlaying()) mediaPlayer.start();
                }
            } catch (Throwable ignored) {}
        } else {
            customImage.setVisibility(vis);
            mediaScrim.setVisibility("gif".equals(activeKind) ? vis : View.GONE);
        }
    }

    void reloadCustomWallpaper() {
        AutoWallpaperManager.clearLegacyCache(appContext);
        File f = AutoWallpaperManager.activeFile(appContext);
        if (f != null && f.exists() && f.length() >= 200) {
            String key = f.getAbsolutePath() + ":" + f.length() + ":" + f.lastModified();
            if (customActive && key.equals(activeMediaKey)) return;
            String kind = AutoWallpaperManager.kindOf(f);
            if ("video".equals(kind)) {
                showVideoWallpaper(f, key);
            } else if ("gif".equals(kind)) {
                showGifWallpaper(f, key);
            } else {
                showImageWallpaper(f, key);
            }
            return;
        }
        String onlineUrl = AutoWallpaperManager.activeOnlineUrl(appContext);
        if (onlineUrl != null && !onlineUrl.isEmpty()) {
            String key = "url:" + onlineUrl;
            if (customActive && key.equals(activeMediaKey)) return;
            showOnlineImageWallpaper(onlineUrl, key);
            return;
        }
        clearCustomViews();
        if (current == null) root.setBackgroundColor(backgroundColor);
        if (AutoWallpaperManager.isAutoEnabled(appContext)) {
            AutoWallpaperManager.rotateAsync(appContext, false, this::reloadCustomWallpaper);
        }
    }

    private void showOnlineImageWallpaper(String urlStr, String key) {
        activeMediaKey = key;
        decoder.execute(() -> {
            Bitmap bmp = decodeOnlineBitmap(urlStr);
            root.post(() -> {
                if (closed || !key.equals(activeMediaKey)) {
                    if (bmp != null) bmp.recycle();
                    return;
                }
                if (bmp == null) {
                    // Online fetch failed: fall back cleanly and try rotating past the broken URL (max 2 retries).
                    clearCustomViews();
                    if (current == null) root.setBackgroundColor(backgroundColor);
                    AutoWallpaperManager.skipBadUrlAndRotate(appContext, urlStr, this::reloadCustomWallpaper);
                    return;
                }
                AutoWallpaperManager.markOnlineWallpaperSuccess();
                stopVideo();
                stopGif();
                if (videoView.getParent() != null) root.removeView(videoView);
                if (mediaScrim.getParent() != null) root.removeView(mediaScrim);
                ensureAttached(customImage, false);
                Bitmap old = customCurrent;
                customCurrent = bmp;
                customActive = true;
                activeKind = "image";
                customImage.setVisibility(View.VISIBLE);
                customImage.setImageBitmap(bmp);
                if (old != null && old != bmp) customImage.postDelayed(old::recycle, 400);
            });
        });
    }

    private static final int MAX_WALLPAPER_W = 1920;
    private static final int MAX_WALLPAPER_H = 1080;

    private Bitmap finalizeWallpaperBitmap(Bitmap decoded) {
        if (decoded == null) return null;
        Bitmap working = decoded;
        int bw = working.getWidth();
        int bh = working.getHeight();
        if (bw > MAX_WALLPAPER_W || bh > MAX_WALLPAPER_H) {
            float sc = Math.min((float) MAX_WALLPAPER_W / bw, (float) MAX_WALLPAPER_H / bh);
            int tw = Math.max(1, Math.round(bw * sc));
            int th = Math.max(1, Math.round(bh * sc));
            Bitmap scaled = Bitmap.createScaledBitmap(working, tw, th, true);
            if (scaled != working) {
                working.recycle();
                working = scaled;
            }
        }
        // Subtle 28% dark veil painted directly onto the bitmap so zero extra shade layer is composited.
        if (!working.isMutable()) {
            Bitmap mut = working.copy(Bitmap.Config.RGB_565, true);
            if (mut != null) {
                working.recycle();
                working = mut;
            }
        }
        if (working.isMutable()) {
            new Canvas(working).drawColor(0x47000000);
        }
        // Single GPU copy instead of CPU+GPU duplicate buffers.
        Bitmap gpu = working.copy(Bitmap.Config.HARDWARE, false);
        if (gpu != null) {
            working.recycle();
            return gpu;
        }
        return working;
    }

    private static int calcSampleSize(int w, int h) {
        int sample = 1;
        while (w / sample > MAX_WALLPAPER_W * 1.5 || h / sample > MAX_WALLPAPER_H * 1.5) {
            sample *= 2;
        }
        return sample;
    }

    private Bitmap decodeOnlineBitmap(String urlStr) {
        java.net.HttpURLConnection c = null;
        try {
            c = (java.net.HttpURLConnection) new java.net.URL(urlStr).openConnection();
            c.setInstanceFollowRedirects(true);
            c.setConnectTimeout(8000);
            c.setReadTimeout(12000);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 10)");
            if (c.getResponseCode() != 200) return null;
            String ct = c.getContentType();
            if (ct != null && !ct.toLowerCase(java.util.Locale.ROOT).startsWith("image/")) {
                Log.w("TvHome.Wallpaper", "Rejected non-image Content-Type: " + ct + " url=" + urlStr);
                return null;
            }
            byte[] data;
            try (java.io.InputStream is = c.getInputStream();
                 java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream()) {
                byte[] buf = new byte[16384];
                int n, total = 0;
                while ((n = is.read(buf)) > 0) {
                    total += n;
                    if (total > 8 * 1024 * 1024) return null;
                    bos.write(buf, 0, n);
                }
                data = bos.toByteArray();
            }
            if (data.length < 10_000) return null;
            // Reject HTML / JSON / XML / plain-text payloads disguised with image extensions
            byte b0 = data[0];
            if (b0 == '<' || b0 == '{' || b0 == '[') return null;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            if (o.outWidth <= 0 || o.outHeight <= 0) return null;
            o.inJustDecodeBounds = false;
            o.inSampleSize = calcSampleSize(o.outWidth, o.outHeight);
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            o.inPreferredColorSpace = android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB);
            o.inMutable = true;
            Bitmap decoded = BitmapFactory.decodeByteArray(data, 0, data.length, o);
            return finalizeWallpaperBitmap(decoded);
        } catch (Throwable t) {
            Log.w("TvHome.Wallpaper", "Online wallpaper stream failed, falling back to gradient: " + t.getMessage());
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private void clearCustomViews() {
        activeMediaKey = "";
        activeKind = "none";
        customActive = false;
        stopVideo();
        stopGif();
        if (videoView.getParent() != null) root.removeView(videoView);
        if (customImage.getParent() != null) root.removeView(customImage);
        if (mediaScrim.getParent() != null) root.removeView(mediaScrim);
        Bitmap old = customCurrent;
        customCurrent = null;
        customImage.setImageDrawable(null);
        if (old != null) customImage.postDelayed(old::recycle, 400);
    }

    private int insertIndexUnderScrim() {
        // Stay UNDER appBackdropPrev so app representation backdrops always sit cleanly on top of wallpaper.
        View backdrop = root.findViewById(R.id.appBackdropPrev);
        if (backdrop != null) return Math.max(0, root.indexOfChild(backdrop));
        View scrim = root.findViewById(R.id.heroScrim);
        return scrim != null ? Math.max(0, root.indexOfChild(scrim)) : 0;
    }

    private void ensureAttached(View v, boolean addScrimAfter) {
        if (v.getParent() == null) {
            root.addView(v, insertIndexUnderScrim(), new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        if (addScrimAfter && mediaScrim.getParent() == null) {
            int idx = root.indexOfChild(v);
            root.addView(mediaScrim, Math.max(0, idx + 1), new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
    }

    private void showImageWallpaper(File f, String key) {
        decoder.execute(() -> {
            Bitmap bmp = decodeCustom(f);
            root.post(() -> {
                if (closed) {
                    if (bmp != null) bmp.recycle();
                    return;
                }
                if (bmp == null) return;
                stopVideo();
                stopGif();
                if (videoView.getParent() != null) root.removeView(videoView);
                if (mediaScrim.getParent() != null) root.removeView(mediaScrim);
                ensureAttached(customImage, false);
                Bitmap old = customCurrent;
                customCurrent = bmp;
                customActive = true;
                activeKind = "image";
                activeMediaKey = key;
                customImage.setVisibility(View.VISIBLE);
                customImage.setImageBitmap(bmp);
                if (old != null && old != bmp) customImage.postDelayed(old::recycle, 400);
            });
        });
    }

    private void showGifWallpaper(File f, String key) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            showImageWallpaper(f, key);
            return;
        }
        decoder.execute(() -> {
            Drawable dr = null;
            try {
                ImageDecoder.Source src = ImageDecoder.createSource(f);
                dr = ImageDecoder.decodeDrawable(src, (decoder1, info, s) -> {
                    int tw = Math.max(640, width);
                    int th = Math.max(360, height);
                    int iw = info.getSize().getWidth();
                    int ih = info.getSize().getHeight();
                    if (iw > tw * 1.2 || ih > th * 1.2) {
                        float scale = Math.min((float) tw / iw, (float) th / ih);
                        decoder1.setTargetSize(Math.max(1, Math.round(iw * scale)), Math.max(1, Math.round(ih * scale)));
                    }
                });
            } catch (Throwable t) {
                Log.w("TvHome.Wallpaper", "GIF decode failed: " + t.getMessage());
            }
            Drawable finalDr = dr;
            root.post(() -> {
                if (closed) {
                    if (finalDr instanceof AnimatedImageDrawable) ((AnimatedImageDrawable) finalDr).stop();
                    return;
                }
                if (finalDr == null) {
                    showImageWallpaper(f, key);
                    return;
                }
                stopVideo();
                stopGif();
                if (videoView.getParent() != null) root.removeView(videoView);
                ensureAttached(customImage, true);
                Bitmap old = customCurrent;
                customCurrent = null;
                activeGif = finalDr;
                customActive = true;
                activeKind = "gif";
                activeMediaKey = key;
                customImage.setVisibility(View.VISIBLE);
                mediaScrim.setVisibility(View.VISIBLE);
                customImage.setImageDrawable(finalDr);
                if (finalDr instanceof AnimatedImageDrawable && active) {
                    ((AnimatedImageDrawable) finalDr).setRepeatCount(AnimatedImageDrawable.REPEAT_INFINITE);
                    ((AnimatedImageDrawable) finalDr).start();
                }
                if (old != null) customImage.postDelayed(old::recycle, 400);
            });
        });
    }

    private void showVideoWallpaper(File f, String key) {
        root.post(() -> {
            if (closed) return;
            stopGif();
            stopVideo();
            if (customImage.getParent() != null) root.removeView(customImage);
            Bitmap old = customCurrent;
            customCurrent = null;
            customImage.setImageDrawable(null);
            if (old != null) customImage.postDelayed(old::recycle, 400);
            ensureAttached(videoView, true);
            videoView.setVisibility(View.VISIBLE);
            mediaScrim.setVisibility(View.VISIBLE);
            customActive = true;
            activeKind = "video";
            activeMediaKey = key;

            videoView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
                @Override
                public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
                    startMediaPlayer(f, st, w, h);
                }
                @Override
                public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {
                    if (mediaPlayer != null) {
                        applyCenterCrop(w, h, mediaPlayer.getVideoWidth(), mediaPlayer.getVideoHeight());
                    }
                }
                @Override
                public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                    stopVideo();
                    return true;
                }
                @Override
                public void onSurfaceTextureUpdated(SurfaceTexture st) {}
            });
            if (videoView.isAvailable() && videoView.getSurfaceTexture() != null) {
                startMediaPlayer(f, videoView.getSurfaceTexture(), videoView.getWidth(), videoView.getHeight());
            }
        });
    }

    private void startMediaPlayer(File f, SurfaceTexture st, int vw, int vh) {
        stopVideo();
        try {
            videoSurface = new Surface(st);
            MediaPlayer mp = new MediaPlayer();
            mp.setSurface(videoSurface);
            mp.setVolume(0f, 0f);
            mp.setLooping(true);
            mp.setDataSource(f.getAbsolutePath());
            mp.setOnVideoSizeChangedListener((p, w, h) -> applyCenterCrop(videoView.getWidth(), videoView.getHeight(), w, h));
            mp.setOnPreparedListener(p -> {
                if (closed || mp != mediaPlayer) return;
                applyCenterCrop(vw > 0 ? vw : width, vh > 0 ? vh : height, p.getVideoWidth(), p.getVideoHeight());
                if (active) p.start();
            });
            mp.setOnErrorListener((p, what, extra) -> {
                Log.w("TvHome.Wallpaper", "Video wallpaper error " + what + "/" + extra);
                return true;
            });
            mediaPlayer = mp;
            mp.prepareAsync();
        } catch (Throwable t) {
            Log.w("TvHome.Wallpaper", "Failed to start video wallpaper: " + t.getMessage());
        }
    }

    private void applyCenterCrop(int viewW, int viewH, int videoW, int videoH) {
        if (viewW <= 0 || viewH <= 0 || videoW <= 0 || videoH <= 0) return;
        float sx = (float) viewW / videoW;
        float sy = (float) viewH / videoH;
        float scale = Math.max(sx, sy);
        float scaledW = videoW * scale;
        float scaledH = videoH * scale;
        Matrix m = new Matrix();
        m.setScale(scaledW / viewW, scaledH / viewH, viewW / 2f, viewH / 2f);
        videoView.setTransform(m);
    }

    private void stopVideo() {
        MediaPlayer mp = mediaPlayer;
        mediaPlayer = null;
        if (mp != null) {
            try { mp.stop(); } catch (Throwable ignored) {}
            try { mp.reset(); } catch (Throwable ignored) {}
            try { mp.release(); } catch (Throwable ignored) {}
        }
        Surface s = videoSurface;
        videoSurface = null;
        if (s != null) {
            try { s.release(); } catch (Throwable ignored) {}
        }
    }

    private void stopGif() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && activeGif instanceof AnimatedImageDrawable) {
            try { ((AnimatedImageDrawable) activeGif).stop(); } catch (Throwable ignored) {}
        }
        activeGif = null;
    }

    private Bitmap decodeCustom(File file) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getPath(), o);
            if (o.outWidth <= 0 || o.outHeight <= 0) return null;
            o.inJustDecodeBounds = false;
            o.inSampleSize = calcSampleSize(o.outWidth, o.outHeight);
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            o.inPreferredColorSpace = android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB);
            o.inMutable = true;
            Bitmap decoded = BitmapFactory.decodeFile(file.getPath(), o);
            return finalizeWallpaperBitmap(decoded);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void showFirst() {
        String previous = preferences.getString("image", "");
        List<File> playable = playable();
        File first = WallpaperRotation.find(playable, previous);
        if (first == null) first = WallpaperRotation.pick(playable, previous, order, random);
        while (first != null) {
            Bitmap bitmap = decode(first);
            if (bitmap != null) {
                show(bitmap);
                root.setBackground(null);
                displayed = first.getName();
                showCaption(false);
                if (!displayed.equals(previous)) {
                    preferences.edit().putString("image", displayed)
                            .putLong("changed", System.currentTimeMillis()).apply();
                }
                return;
            }
            files.remove(first);
            playable = playable();
            first = WallpaperRotation.pick(playable, previous, order, random);
        }
    }

    void start() {
        active = true;
        update();
        reloadCustomWallpaper();
        try {
            if ("video".equals(activeKind) && mediaPlayer != null && videoView.getVisibility() == View.VISIBLE) {
                mediaPlayer.start();
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && activeGif instanceof AnimatedImageDrawable) {
                ((AnimatedImageDrawable) activeGif).start();
            }
        } catch (Throwable ignored) {}
        autoHandler.removeCallbacks(autoTick);
        autoHandler.postDelayed(autoTick, 30_000L);
        if (AutoWallpaperManager.isDue(appContext)) {
            AutoWallpaperManager.rotateAsync(appContext, false, this::reloadCustomWallpaper);
        }
    }

    void stop() {
        active = false;
        autoHandler.removeCallbacks(autoTick);
        try {
            if (mediaPlayer != null && mediaPlayer.isPlaying()) mediaPlayer.pause();
        } catch (Throwable ignored) {}
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && activeGif instanceof AnimatedImageDrawable) {
            try { ((AnimatedImageDrawable) activeGif).stop(); } catch (Throwable ignored) {}
        }
    }

    void releaseForMemoryPressure() {
        if (current != null) {
            image.setImageDrawable(null);
            current = null;
            displayed = "";
        }
        if (customActive || customCurrent != null || mediaPlayer != null || activeGif != null) {
            clearCustomViews();
        }
        root.setBackgroundColor(backgroundColor);
    }

    private List<File> playable() {
        if (moods.isEmpty()) return files;
        LocalDateTime now = LocalDateTime.now();
        if (!now.toLocalDate().equals(sunDay)) {
            sunDay = now.toLocalDate();
            sun = WallpaperMood.sun(sunDay, latitude, longitude, ZoneId.systemDefault());
        }
        return WallpaperMood.select(files, moods, WallpaperMood.timeOfDay(now.getHour() * 60 + now.getMinute(), sun[0], sun[1]));
    }

    void close() {
        active = false;
        closed = true;
        autoHandler.removeCallbacks(autoTick);
        stopVideo();
        stopGif();
        decoder.shutdownNow();
    }

    void update() {
        if (!active || closed || loading || files.isEmpty()) return;
        String previous = preferences.getString("image", "");
        List<File> playable = playable();
        File selected = WallpaperRotation.find(playable, previous);
        long changed = preferences.getLong("changed", 0);
        if (selected == null || WallpaperRotation.due(changed, System.currentTimeMillis(), interval)) {
            selected = WallpaperRotation.pick(playable, previous, order, random);
        }
        if (selected == null || selected.getName().equals(displayed)) return;
        File next = selected;
        loading = true;
        decoder.execute(() -> {
            Bitmap bitmap = decode(next);
            root.post(() -> {
                loading = false;
                if (closed || !active) {
                    if (bitmap != null) bitmap.recycle();
                    return;
                }
                if (bitmap == null) {
                    files.remove(next);
                    Log.w("TvHome.Wallpaper", "Skipping unreadable image: " + next.getName());
                    update();
                    return;
                }
                show(bitmap);
                displayed = next.getName();
                showCaption(true);
                if (!displayed.equals(previous) || changed == 0) {
                    preferences.edit().putString("image", displayed)
                            .putLong("changed", System.currentTimeMillis()).apply();
                }
            });
        });
    }

    private static TextView makeCaption(Context context, FrameLayout root) {
        float dp = context.getResources().getDisplayMetrics().density;
        TextView text = new TextView(context);
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        text.setTextColor(0xD9FFFFFF);
        text.setShadowLayer(6 * dp, 0, dp, 0xCC000000);
        int pad = Math.round(8 * dp);
        text.setPadding(pad, pad, pad, pad);
        text.setSingleLine(true);
        Marquee.apply(text);
        text.setMaxWidth(Math.round(520 * dp) + 2 * pad);
        text.setFocusable(false);
        text.setAlpha(0f);
        try {
            text.setTypeface(UiFont.get(context, R.string.font_regular));
        } catch (Exception ignored) {
        }
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        params.topMargin = Math.round(137 * dp) - pad;
        params.setMarginEnd(Math.round(62 * dp) - pad);
        FrameLayout holder = new FrameLayout(context);
        holder.addView(text, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(holder, params);
        return text;
    }

    void scrolledAway(boolean away) {
        if (caption == null || away == captionAway) return;
        captionAway = away;
        View holder = (View) caption.getParent();
        holder.animate().cancel();
        holder.animate().alpha(away ? 0f : 1f).setDuration(away ? 150 : 300).start();
    }

    private void showCaption(boolean fade) {
        if (caption == null) return;
        String name = names.get(displayed);
        caption.animate().cancel();
        if (name == null) {
            caption.setAlpha(0f);
            return;
        }
        caption.setContentDescription(name);
        if (!fade || caption.getAlpha() == 0f) {
            caption.setText(name);
            caption.setAlpha(1f);
            return;
        }
        caption.animate().alpha(0f).setDuration(250).withEndAction(() -> {
            caption.setText(name);
            caption.animate().alpha(1f).setDuration(350).start();
        }).start();
    }

    private static String collectionKey(List<File> images) {
        StringBuilder key = new StringBuilder();
        for (File file : images) key.append(file.getName()).append(':').append(file.length()).append(';');
        return key.toString();
    }

    private void show(Bitmap bitmap) {
        Bitmap old = current;
        current = bitmap;
        root.setBackground(null);
        image.setImageBitmap(bitmap);
        if (old != null && old != bitmap) image.postDelayed(old::recycle, 500);
    }

    private Bitmap decode(File file) {
        try {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getPath(), options);
            int width = options.outWidth, height = options.outHeight;
            if (width <= 0 || height <= 0) return null;
            int sample = WallpaperSize.sampleSize(width, height, this.width, this.height);
            if (!WallpaperSize.accepted(width / sample, height / sample)) return null;
            options.inJustDecodeBounds = false;
            options.inSampleSize = sample;
            int[] scale = WallpaperSize.coverScale(width / sample, height / sample, this.width, this.height);
            if (scale != null) {
                options.inScaled = true;
                options.inDensity = scale[0];
                options.inTargetDensity = scale[1];
            }
            options.inPreferredConfig = bitmapConfig;
            options.inPreferredColorSpace = android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB);
            options.inMutable = dimColor != 0;
            Bitmap decoded = BitmapFactory.decodeFile(file.getPath(), options);
            if (decoded == null) return null;
            if (dimColor != 0) new Canvas(decoded).drawColor(dimColor);
            Bitmap gpu = decoded.copy(Bitmap.Config.HARDWARE, false);
            if (gpu == null) return decoded;
            decoded.recycle();
            return gpu;
        } catch (Exception | OutOfMemoryError failure) {
            return null;
        }
    }
}
