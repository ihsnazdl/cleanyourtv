package com.gathin.tvhome;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Handler;
import android.os.SystemClock;
import android.util.LruCache;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;
import android.widget.TextView;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Watches active Android TV MediaSessions (Spotify, YouTube, Netflix, Vidio, Sparkle TV, PiP players, etc.)
 * through GuardRevival's NotificationListenerService and renders a tvOS frosted-glass Now Playing card.
 */
final class NowPlaying {
    private static final long PAUSED_KEEP_MS = 15 * 60_000L;

    interface VisibilityListener {
        void onNowPlayingChanged(boolean visible);
    }

    private final Context ctx;
    private final Handler main;
    private final VisibilityListener listener;
    private final View card;
    private final ImageView artView;
    private final ImageView appIconView;
    private final TextView sourceView;
    private final EqualizerView eqView;
    private final TextView titleView;
    private final TextView subtitleView;
    private final TextView lyricView;
    private final ImageView btnPrev;
    private final ImageView btnPlayPause;
    private final ImageView btnNext;
    private final TextView btnLyrics;
    private final ImageView btnOpen;
    private final View progressTrack;
    private final View progressFill;
    private final float density;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ExecutorService lyricExec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tvhome-np-lyrics");
        t.setDaemon(true);
        return t;
    });
    private final LruCache<String, Bitmap> artCache = new LruCache<String, Bitmap>(8) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return 1;
        }
    };

    private MediaSessionManager sessionManager;
    private ComponentName listenerComponent;
    private MediaController activeController;
    private boolean watching;
    private boolean visible;
    private String lastArtKey = "";
    private String lastPkgIcon = "";
    private String lastLyricKey = "";
    private String lastDisplayedLyric = "";
    private android.text.SpannableString activeLyricSpan;
    private android.text.style.ForegroundColorSpan activeLitSpan;
    private android.text.style.ForegroundColorSpan activeUnlitSpan;
    private int lastLitUpTo = -1;
    private LyricsFetcher.Result currentLyrics;

    private final MediaSessionManager.OnActiveSessionsChangedListener sessionsListener =
            new MediaSessionManager.OnActiveSessionsChangedListener() {
                @Override
                public void onActiveSessionsChanged(List<MediaController> controllers) {
                    main.post(() -> bindBest(controllers));
                }
            };

    private final MediaController.Callback controllerCallback = new MediaController.Callback() {
        @Override
        public void onPlaybackStateChanged(PlaybackState state) {
            main.post(NowPlaying.this::renderCurrent);
        }

        @Override
        public void onMetadataChanged(MediaMetadata metadata) {
            main.post(NowPlaying.this::renderCurrent);
        }

        @Override
        public void onSessionDestroyed() {
            main.post(NowPlaying.this::refreshSessions);
        }
    };

    private final Runnable progressTick = new Runnable() {
        @Override
        public void run() {
            if (!watching || !visible) return;
            updateProgressAndPauseExpiry();
            long delay = (currentLyrics != null && currentLyrics.synced) ? 110L : 1000L;
            main.postDelayed(this, delay);
        }
    };

    NowPlaying(Context ctx, Handler main, View card, VisibilityListener listener) {
        this.ctx = ctx;
        this.main = main;
        this.card = card;
        this.listener = listener;
        this.density = ctx.getResources().getDisplayMetrics().density;

        this.artView = card.findViewById(R.id.nowPlayingArt);
        this.appIconView = card.findViewById(R.id.nowPlayingAppIcon);
        this.sourceView = card.findViewById(R.id.nowPlayingSource);
        this.eqView = card.findViewById(R.id.nowPlayingEq);
        this.titleView = card.findViewById(R.id.nowPlayingTitle);
        this.subtitleView = card.findViewById(R.id.nowPlayingSubtitle);
        this.lyricView = card.findViewById(R.id.nowPlayingLyric);
        this.btnPrev = card.findViewById(R.id.btnNpPrev);
        this.btnPlayPause = card.findViewById(R.id.btnNpPlayPause);
        this.btnNext = card.findViewById(R.id.btnNpNext);
        this.btnLyrics = card.findViewById(R.id.btnNpLyrics);
        this.btnOpen = card.findViewById(R.id.btnNpOpen);
        this.progressTrack = card.findViewById(R.id.nowPlayingTrack);
        this.progressFill = card.findViewById(R.id.nowPlayingFill);

        if (card instanceof LiquidGlassWidgetLayout) {
            ((LiquidGlassWidgetLayout) card).setLiquidAccent(0x201DB954, 0x0A38BDF8, 0.80f);
        }

        clipRounded(artView, 10f * density);
        clipRounded(appIconView, 7f * density);
        clipRounded(progressTrack, 2f * density);
        clipRounded(progressFill, 2f * density);

        if (btnPrev != null) {
            btnPrev.setOnClickListener(v -> skipPrevious());
            btnPrev.setOnLongClickListener(v -> { seekBy(-10_000L); return true; });
        }
        if (btnPlayPause != null) btnPlayPause.setOnClickListener(v -> togglePlayPause());
        if (btnNext != null) {
            btnNext.setOnClickListener(v -> skipNext());
            btnNext.setOnLongClickListener(v -> { seekBy(10_000L); return true; });
        }
        if (btnLyrics != null) btnLyrics.setOnClickListener(v -> openLyricsScreen());
        if (btnOpen != null) btnOpen.setOnClickListener(v -> openActiveApp());

        sessionManager = ctx.getSystemService(MediaSessionManager.class);
        listenerComponent = new ComponentName(ctx, GuardRevival.class);
    }

    View preferredFocusTarget() {
        return btnPlayPause != null ? btnPlayPause : card;
    }

    View[] controlButtons() {
        return new View[]{btnPrev, btnPlayPause, btnNext, btnLyrics, btnOpen};
    }

    private static void clipRounded(View v, float radiusPx) {
        if (v == null) return;
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radiusPx);
            }
        });
        v.setClipToOutline(true);
    }

    boolean isVisible() {
        return visible;
    }

    /** True only when a music/audio session is actively playing (used for idle Ambient Music Mode). */
    boolean isActivelyPlayingMusic() {
        if (!visible || activeController == null) return false;
        PlaybackState st = activeController.getPlaybackState();
        if (st == null || st.getState() != PlaybackState.STATE_PLAYING) return false;
        String pkg = activeController.getPackageName();
        if (pkg == null) return false;
        String l = pkg.toLowerCase(Locale.ROOT);
        if (l.contains("sparkle") || l.contains("netflix") || l.contains("vidio")
                || l.contains("visionplus") || l.contains("ottnavigator") || l.contains("viu")
                || l.contains("bstar") || l.contains("movie")) {
            return false;
        }
        return l.contains("spotify") || l.contains("music") || l.contains("soundcloud")
                || l.contains("tidal") || l.contains("deezer") || l.contains("apple")
                || l.contains("audiomack") || l.contains("resso") || l.contains("joox")
                || l.contains("youtube");
    }

    void start() {
        if (watching || sessionManager == null) return;
        watching = true;
        try {
            sessionManager.addOnActiveSessionsChangedListener(sessionsListener, listenerComponent, main);
            refreshSessions();
        } catch (SecurityException ignored) {
            // Notification listener not enabled yet; hide cleanly.
            setVisible(false);
        }
    }

    void stop() {
        if (!watching) return;
        watching = false;
        main.removeCallbacks(progressTick);
        eqView.setPlaying(false);
        try {
            if (sessionManager != null) sessionManager.removeOnActiveSessionsChangedListener(sessionsListener);
        } catch (Exception ignored) {
        }
        detachController();
    }

    void shutdown() {
        stop();
        io.shutdownNow();
        lyricExec.shutdownNow();
    }

    void refreshSessions() {
        if (!watching || sessionManager == null) return;
        try {
            bindBest(sessionManager.getActiveSessions(listenerComponent));
        } catch (SecurityException ignored) {
            setVisible(false);
        }
    }

    private void detachController() {
        if (activeController != null) {
            try {
                activeController.unregisterCallback(controllerCallback);
            } catch (Exception ignored) {
            }
            activeController = null;
        }
    }

    private void bindBest(List<MediaController> list) {
        MediaController best = pickBest(list);
        if (best == null) {
            detachController();
            setVisible(false);
            return;
        }
        boolean same = activeController != null
                && activeController.getSessionToken().equals(best.getSessionToken());
        if (!same) {
            detachController();
            activeController = best;
            try {
                activeController.registerCallback(controllerCallback, main);
            } catch (Exception ignored) {
            }
        }
        renderCurrent();
    }

    private MediaController pickBest(List<MediaController> list) {
        if (list == null || list.isEmpty()) return null;
        MediaController pausedCandidate = null;
        for (MediaController c : list) {
            if (c == null) continue;
            if (ctx.getPackageName().equals(c.getPackageName())) continue;
            PlaybackState st = c.getPlaybackState();
            MediaMetadata md = c.getMetadata();
            if (st == null || !hasTitle(md)) continue;
            int s = st.getState();
            if (s == PlaybackState.STATE_PLAYING || s == PlaybackState.STATE_BUFFERING) {
                return c;
            }
            if (s == PlaybackState.STATE_PAUSED && pausedCandidate == null && !isStalePause(st)) {
                pausedCandidate = c;
            }
        }
        return pausedCandidate;
    }

    private static boolean isStalePause(PlaybackState st) {
        if (st == null) return true;
        long updated = st.getLastPositionUpdateTime();
        if (updated <= 0) return false;
        return SystemClock.elapsedRealtime() - updated > PAUSED_KEEP_MS;
    }

    private static boolean hasTitle(MediaMetadata md) {
        return !extractTitle(md).isEmpty();
    }

    private static String extractTitle(MediaMetadata md) {
        if (md == null) return "";
        String t = md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
        if (t == null || t.trim().isEmpty()) t = md.getString(MediaMetadata.METADATA_KEY_TITLE);
        return t == null ? "" : t.trim();
    }

    private static String extractSubtitle(MediaMetadata md) {
        if (md == null) return "";
        String s = md.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
        if (s == null || s.trim().isEmpty()) s = md.getString(MediaMetadata.METADATA_KEY_ARTIST);
        if (s == null || s.trim().isEmpty()) s = md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
        if (s == null || s.trim().isEmpty()) s = md.getString(MediaMetadata.METADATA_KEY_ALBUM);
        return s == null ? "" : s.trim();
    }

    private void renderCurrent() {
        if (activeController == null) {
            setVisible(false);
            return;
        }
        PlaybackState st = activeController.getPlaybackState();
        MediaMetadata md = activeController.getMetadata();
        if (st == null || !hasTitle(md)) {
            refreshSessions();
            return;
        }
        int s = st.getState();
        boolean playing = (s == PlaybackState.STATE_PLAYING || s == PlaybackState.STATE_BUFFERING);
        boolean paused = (s == PlaybackState.STATE_PAUSED && !isStalePause(st));
        if (!playing && !paused) {
            setVisible(false);
            return;
        }

        String pkg = activeController.getPackageName();
        String appName = appLabel(pkg);
        int accent = brandAccent(pkg);

        sourceView.setText(LauncherLocale.pick(ctx,
                playing ? "SEDANG DIPUTAR" : "DIJEDA",
                playing ? "NOW PLAYING" : "PAUSED") + " · " + appName.toUpperCase(Locale.ROOT));
        eqView.setAccentColor(accent);
        eqView.setPlaying(playing);
        eqView.setAlpha(playing ? 1f : 0.55f);
        eqView.setVisibility(View.VISIBLE);

        String title = extractTitle(md);
        String sub = extractSubtitle(md);
        titleView.setText(title);
        subtitleView.setText(sub);
        subtitleView.setVisibility(sub.isEmpty() ? View.GONE : View.VISIBLE);
        if (btnPlayPause != null) {
            btnPlayPause.setImageResource(playing ? R.drawable.ic_np_pause : R.drawable.ic_np_play);
        }

        bindAppIcon(pkg);
        bindArtwork(pkg, md);
        String album = md.getString(MediaMetadata.METADATA_KEY_ALBUM);
        ensureLyricsLoaded(title, sub, album == null ? "" : album, md.getLong(MediaMetadata.METADATA_KEY_DURATION));

        setVisible(true);
        updateProgressAndPauseExpiry();
        main.removeCallbacks(progressTick);
        main.postDelayed(progressTick, (currentLyrics != null && currentLyrics.synced) ? 350L : 1000L);
    }

    private void ensureLyricsLoaded(String title, String artist, String album, long durMs) {
        String key = LyricsFetcher.trackKey(title, artist);
        if (key.equals("|") || key.equals(lastLyricKey)) return;
        lastLyricKey = key;
        lastDisplayedLyric = "";
        activeLyricSpan = null;
        activeLitSpan = null;
        activeUnlitSpan = null;
        lastLitUpTo = -1;
        currentLyrics = LyricsFetcher.getCached(title, artist);
        if (currentLyrics != null) {
            updateLyricTicker(0L);
            return;
        }
        if (lyricView != null) lyricView.setVisibility(View.GONE);
        if (lyricExec.isShutdown()) return;
        lyricExec.execute(() -> {
            LyricsFetcher.Result res = LyricsFetcher.fetchBlocking(title, artist, album, durMs);
            main.post(() -> {
                if (key.equals(lastLyricKey)) {
                    currentLyrics = res;
                    updateProgressAndPauseExpiry();
                }
            });
        });
    }

    private void updateLyricTicker(long posMs) {
        if (lyricView == null) return;
        if (currentLyrics == null || currentLyrics.isEmpty()) {
            if (lyricView.getVisibility() != View.GONE) lyricView.setVisibility(View.GONE);
            return;
        }
        if (currentLyrics.instrumental) {
            if (!"Instrumental".equals(lastDisplayedLyric)) {
                lastDisplayedLyric = "Instrumental";
                activeLyricSpan = null;
                lastLitUpTo = -1;
                lyricView.setText("Instrumental");
            }
            if (lyricView.getVisibility() != View.VISIBLE) lyricView.setVisibility(View.VISIBLE);
            return;
        }
        LyricsFetcher.Line ln = currentLyrics.activeLineAt(posMs);
        if (ln == null || ln.text == null || ln.text.isEmpty()) {
            if (lyricView.getVisibility() != View.GONE) lyricView.setVisibility(View.GONE);
            return;
        }
        if (currentLyrics.synced && !ln.words.isEmpty()) {
            int len = ln.text.length();
            int litUpTo = 0;
            long now = posMs + 120L;
            for (LyricsFetcher.WordSpan ws : ln.words) {
                if (now >= ws.startMs) {
                    litUpTo = Math.max(litUpTo, Math.min(len, ws.endChar));
                } else {
                    break;
                }
            }
            boolean lineChanged = !ln.text.equals(lastDisplayedLyric) || activeLyricSpan == null;
            if (lineChanged) {
                // Call setText ONLY ONCE per new line so Android's Marquee scroll never resets mid-sentence!
                lastDisplayedLyric = ln.text;
                activeLyricSpan = new android.text.SpannableString(ln.text);
                activeUnlitSpan = new android.text.style.ForegroundColorSpan(0x7AFFFFFF);
                activeLitSpan = new android.text.style.ForegroundColorSpan(0xFF7DD3FC);
                activeLyricSpan.setSpan(activeUnlitSpan, 0, len, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                if (litUpTo > 0) {
                    activeLyricSpan.setSpan(activeLitSpan, 0, litUpTo, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                lastLitUpTo = litUpTo;
                lyricView.setText(activeLyricSpan, TextView.BufferType.SPANNABLE);
            } else if (litUpTo != lastLitUpTo) {
                // Mutate span in-place on the live Spannable text: updates karaoke color WITHOUT resetting marquee!
                lastLitUpTo = litUpTo;
                CharSequence cur = lyricView.getText();
                if (cur instanceof android.text.Spannable) {
                    android.text.Spannable sp = (android.text.Spannable) cur;
                    if (activeLitSpan == null) {
                        activeLitSpan = new android.text.style.ForegroundColorSpan(0xFF7DD3FC);
                    }
                    sp.removeSpan(activeLitSpan);
                    if (litUpTo > 0) {
                        sp.setSpan(activeLitSpan, 0, Math.min(sp.length(), litUpTo),
                                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                    lyricView.invalidate();
                }
            }
        } else {
            if (!ln.text.equals(lastDisplayedLyric)) {
                lastDisplayedLyric = ln.text;
                activeLyricSpan = null;
                lastLitUpTo = -1;
                lyricView.setText(ln.text);
            }
        }
        if (lyricView.getVisibility() != View.VISIBLE) lyricView.setVisibility(View.VISIBLE);
    }

    private void updateProgressAndPauseExpiry() {
        if (activeController == null) return;
        PlaybackState st = activeController.getPlaybackState();
        MediaMetadata md = activeController.getMetadata();
        if (st == null) return;
        if (st.getState() == PlaybackState.STATE_PAUSED && isStalePause(st)) {
            setVisible(false);
            return;
        }
        long duration = md != null ? md.getLong(MediaMetadata.METADATA_KEY_DURATION) : 0L;
        long pos = st.getPosition();
        float frac;
        int fillColor;
        if (duration > 0 && pos >= 0) {
            if (st.getState() == PlaybackState.STATE_PLAYING) {
                long delta = Math.max(0L, SystemClock.elapsedRealtime() - st.getLastPositionUpdateTime());
                float speed = st.getPlaybackSpeed() > 0f ? st.getPlaybackSpeed() : 1f;
                pos += Math.round(delta * speed);
            }
            frac = Math.max(0.02f, Math.min(1f, pos / (float) duration));
            fillColor = 0xF2FFFFFF;
        } else {
            // Live stream (e.g. Sparkle TV / IPTV): subtle brand-tinted bar.
            frac = 1f;
            fillColor = (brandAccent(activeController.getPackageName()) & 0x00FFFFFF) | 0xB3000000;
        }
        progressFill.setBackgroundColor(fillColor);
        int trackW = progressTrack.getWidth();
        if (trackW <= 0) trackW = Math.round(212 * density);
        int targetW = Math.max(Math.round(4 * density), Math.round(trackW * frac));
        if (progressFill.getLayoutParams().width != targetW) {
            progressFill.getLayoutParams().width = targetW;
            progressFill.requestLayout();
        }
        updateLyricTicker(Math.max(0L, pos));
    }

    private void bindAppIcon(String pkg) {
        if (pkg == null || pkg.equals(lastPkgIcon)) return;
        lastPkgIcon = pkg;
        try {
            Drawable icon = ctx.getPackageManager().getApplicationIcon(pkg);
            appIconView.setImageDrawable(icon);
            appIconView.setVisibility(View.VISIBLE);
        } catch (Exception e) {
            appIconView.setVisibility(View.GONE);
        }
    }

    private void bindArtwork(String pkg, MediaMetadata md) {
        Bitmap bmp = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
        if (bmp == null) bmp = md.getBitmap(MediaMetadata.METADATA_KEY_ART);
        if (bmp == null) bmp = md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
        if (bmp != null) {
            lastArtKey = "bmp:" + bmp.getGenerationId();
            artView.setScaleType(ImageView.ScaleType.CENTER_CROP);
            artView.setPadding(0, 0, 0, 0);
            artView.setBackgroundColor(0xFF141821);
            artView.setImageBitmap(bmp);
            return;
        }
        String uri = md.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI);
        if (uri == null || uri.trim().isEmpty()) uri = md.getString(MediaMetadata.METADATA_KEY_ART_URI);
        if (uri == null || uri.trim().isEmpty()) uri = md.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI);
        if (uri != null && !uri.trim().isEmpty()) {
            final String artUri = uri.trim();
            if (artUri.equals(lastArtKey)) return;
            lastArtKey = artUri;
            Bitmap cached = artCache.get(artUri);
            if (cached != null) {
                artView.setScaleType(ImageView.ScaleType.CENTER_CROP);
                artView.setPadding(0, 0, 0, 0);
                artView.setBackgroundColor(0xFF141821);
                artView.setImageBitmap(cached);
                return;
            }
            setFallbackAppArt(pkg);
            if (io.isShutdown()) return;
            io.execute(() -> {
                Bitmap loaded = loadBitmapFromUri(artUri);
                if (loaded != null) {
                    artCache.put(artUri, loaded);
                    main.post(() -> {
                        if (artUri.equals(lastArtKey)) {
                            artView.setScaleType(ImageView.ScaleType.CENTER_CROP);
                            artView.setPadding(0, 0, 0, 0);
                            artView.setBackgroundColor(0xFF141821);
                            artView.setImageBitmap(loaded);
                        }
                    });
                }
            });
            return;
        }
        String fallbackKey = "pkg:" + pkg;
        if (fallbackKey.equals(lastArtKey)) return;
        lastArtKey = fallbackKey;
        setFallbackAppArt(pkg);
    }

    private void setFallbackAppArt(String pkg) {
        int pad = Math.round(12 * density);
        artView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        artView.setPadding(pad, pad, pad, pad);
        artView.setBackgroundColor((brandAccent(pkg) & 0x00FFFFFF) | 0x33000000);
        try {
            artView.setImageDrawable(ctx.getPackageManager().getApplicationIcon(pkg));
        } catch (Exception e) {
            artView.setImageDrawable(null);
        }
    }

    private Bitmap loadBitmapFromUri(String uriStr) {
        try {
            if (uriStr.startsWith("http://") || uriStr.startsWith("https://")) {
                HttpURLConnection conn = (HttpURLConnection) new URL(uriStr).openConnection();
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(6000);
                conn.setRequestProperty("User-Agent", "CleanYourTV/1");
                try {
                    if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) return null;
                    try (InputStream in = conn.getInputStream()) {
                        return decodeSampled(in);
                    }
                } finally {
                    conn.disconnect();
                }
            }
            Uri uri = Uri.parse(uriStr);
            try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
                return in == null ? null : decodeSampled(in);
            }
        } catch (Exception ignored) {
            return null;
        }
    }

    private static Bitmap decodeSampled(InputStream in) {
        Bitmap raw = BitmapFactory.decodeStream(in);
        if (raw == null) return null;
        int max = 256;
        if (raw.getWidth() <= max && raw.getHeight() <= max) return raw;
        float scale = Math.min(max / (float) raw.getWidth(), max / (float) raw.getHeight());
        Bitmap scaled = Bitmap.createScaledBitmap(raw,
                Math.max(1, Math.round(raw.getWidth() * scale)),
                Math.max(1, Math.round(raw.getHeight() * scale)), true);
        if (scaled != raw) raw.recycle();
        return scaled;
    }

    private void openActiveApp() {
        if (activeController == null) return;
        try {
            PendingIntent pi = activeController.getSessionActivity();
            if (pi != null) {
                pi.send();
                return;
            }
        } catch (Exception ignored) {
        }
        String pkg = activeController.getPackageName();
        if (pkg == null) return;
        PackageManager pm = ctx.getPackageManager();
        Intent intent = pm.getLeanbackLaunchIntentForPackage(pkg);
        if (intent == null) intent = pm.getLaunchIntentForPackage(pkg);
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            MotionFX.openApp(ctx, intent, card, null);
        }
    }

    void togglePlayPause() {
        try {
            if (activeController != null) {
                PlaybackState st = activeController.getPlaybackState();
                if (st != null && st.getState() == PlaybackState.STATE_PLAYING) {
                    activeController.getTransportControls().pause();
                } else {
                    activeController.getTransportControls().play();
                }
                return;
            }
        } catch (Exception ignored) {
        }
        dispatchFallbackMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
    }

    void skipPrevious() {
        try {
            if (activeController != null) {
                activeController.getTransportControls().skipToPrevious();
                return;
            }
        } catch (Exception ignored) {
        }
        dispatchFallbackMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS);
    }

    void seekBy(long deltaMs) {
        if (activeController == null) return;
        PlaybackState st = activeController.getPlaybackState();
        MediaMetadata md = activeController.getMetadata();
        if (st == null) return;
        long dur = md != null ? md.getLong(MediaMetadata.METADATA_KEY_DURATION) : 0L;
        long pos = Math.max(0L, st.getPosition());
        if (st.getState() == PlaybackState.STATE_PLAYING && st.getLastPositionUpdateTime() > 0) {
            long delta = Math.max(0L, SystemClock.elapsedRealtime() - st.getLastPositionUpdateTime());
            float speed = st.getPlaybackSpeed() > 0f ? st.getPlaybackSpeed() : 1f;
            pos += Math.round(delta * speed);
        }
        long target = Math.max(0L, pos + deltaMs);
        if (dur > 0) target = Math.min(dur - 500L, target);
        try {
            activeController.getTransportControls().seekTo(target);
        } catch (Throwable ignored) {
        }
    }

    void skipNext() {
        try {
            if (activeController != null) {
                activeController.getTransportControls().skipToNext();
                return;
            }
        } catch (Exception ignored) {
        }
        dispatchFallbackMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT);
    }

    private void dispatchFallbackMediaKey(int keyCode) {
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        long now = SystemClock.uptimeMillis();
        am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
        am.dispatchMediaKeyEvent(new KeyEvent(now, now + 20, KeyEvent.ACTION_UP, keyCode, 0));
    }

    void openLyricsScreen() {
        Intent i = new Intent(ctx, LyricsActivity.class);
        if (activeController != null) {
            MediaMetadata md = activeController.getMetadata();
            if (md != null) {
                i.putExtra(LyricsActivity.EXTRA_TITLE, extractTitle(md));
                i.putExtra(LyricsActivity.EXTRA_ARTIST, extractSubtitle(md));
            }
        }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        android.os.Bundle b = MotionFX.hubOpenBundle(ctx);
        try {
            if (b != null) ctx.startActivity(i, b);
            else ctx.startActivity(i);
        } catch (Throwable ignored) {
        }
    }

    private void setVisible(boolean show) {
        if (visible == show) return;
        visible = show;
        card.setVisibility(show ? View.VISIBLE : View.GONE);
        if (!show) {
            main.removeCallbacks(progressTick);
            eqView.setPlaying(false);
        }
        if (listener != null) listener.onNowPlayingChanged(show);
    }

    private String appLabel(String pkg) {
        if (pkg == null) return "MEDIA";
        if (pkg.contains("spotify")) return "SPOTIFY";
        if (pkg.contains("youtube.tvmusic") || pkg.contains("youtube.music")) return "YT MUSIC";
        if (pkg.contains("youtube")) return "YOUTUBE";
        if (pkg.contains("netflix")) return "NETFLIX";
        if (pkg.contains("sparkle")) return "SPARKLE TV";
        if (pkg.contains("vidio")) return "VIDIO";
        if (pkg.contains("visionplus")) return "VISION+";
        try {
            PackageManager pm = ctx.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence label = pm.getApplicationLabel(ai);
            if (label != null && label.length() > 0) return label.toString();
        } catch (Exception ignored) {
        }
        return "MEDIA";
    }

    private static int brandAccent(String pkg) {
        if (pkg == null) return 0xFF4ADE80;
        if (pkg.contains("spotify")) return 0xFF1DB954;
        if (pkg.contains("youtube")) return 0xFFFF3B30;
        if (pkg.contains("netflix")) return 0xFFE50914;
        if (pkg.contains("vidio")) return 0xFFED1C24;
        if (pkg.contains("visionplus")) return 0xFF00D4B8;
        if (pkg.contains("sparkle")) return 0xFF38BDF8;
        return 0xFF4ADE80;
    }

    /** Crisp 3-bar animated equalizer icon matching the Apple TV / Spotify Now Playing style. */
    public static final class EqualizerView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private boolean playing;
        private float phase;
        private final Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (!playing) return;
                phase += 0.28f;
                invalidate();
                postDelayed(this, 85L);
            }
        };

        public EqualizerView(Context context) {
            super(context);
            paint.setColor(0xFF1DB954);
        }

        public EqualizerView(Context context, android.util.AttributeSet attrs) {
            super(context, attrs);
            paint.setColor(0xFF1DB954);
        }

        void setAccentColor(int color) {
            paint.setColor(color);
            invalidate();
        }

        void setPlaying(boolean play) {
            if (playing == play) return;
            playing = play;
            removeCallbacks(tick);
            if (play) post(tick);
            invalidate();
        }

        @Override
        protected void onDetachedFromWindow() {
            removeCallbacks(tick);
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;
            float gap = w * 0.16f;
            float barW = (w - gap * 2f) / 3f;
            float r = barW * 0.5f;
            float[] heights = playing
                    ? new float[]{
                        0.30f + 0.65f * Math.abs((float) Math.sin(phase)),
                        0.30f + 0.68f * Math.abs((float) Math.sin(phase + 1.2f)),
                        0.30f + 0.60f * Math.abs((float) Math.sin(phase + 2.3f))
                    }
                    : new float[]{0.35f, 0.55f, 0.25f};
            for (int i = 0; i < 3; i++) {
                float left = i * (barW + gap);
                float barH = Math.max(barW, h * heights[i]);
                rect.set(left, h - barH, left + barW, h);
                canvas.drawRoundRect(rect, r, r, paint);
            }
        }
    }
}
