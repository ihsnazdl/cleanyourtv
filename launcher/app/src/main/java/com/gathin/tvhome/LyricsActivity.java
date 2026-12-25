package com.gathin.tvhome;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Full-screen Apple Music / Apple TV style Word-by-Word Synced Lyrics Player powered by lrc.red + LRCLIB.
 * Features syllable/word-level karaoke highlighting, interactive D-pad Seek Bar (left/right ±5s),
 * dedicated -10s / +10s seek buttons, and Prev / Play-Pause / Next / Open App controls.
 */
public class LyricsActivity extends Activity {
    static final String EXTRA_TITLE = "preview_title";
    static final String EXTRA_ARTIST = "preview_artist";
    static final String EXTRA_AMBIENT = "ambient_mode";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tvhome-lyrics-ui");
        t.setDaemon(true);
        return t;
    });

    private MediaSessionManager sessionManager;
    private ComponentName listenerComponent;
    private MediaController activeController;

    private FrameLayout rootLayout;
    private ImageView artView;
    private TextView sourceBadge;
    private TextView titleView;
    private TextView artistView;
    private TextView posText;
    private TextView durText;
    private FrameLayout seekWrap;
    private FrameLayout progressTrack;
    private View progressFill;
    private View seekThumb;
    private ImageView btnPrev, btnRew, btnPlayPause, btnFf, btnNext, btnOpen;
    private ScrollView lyricsScroll;
    private LinearLayout lyricsContainer;
    private TextView statusLabel;

    private String currentTrackKey = "";
    private String lastArtKey = "";
    private LyricsFetcher.Result currentLyrics;
    private final List<TextView> lineViews = new ArrayList<>();
    private int lastActiveIdx = -2;
    private boolean userScrolling;
    private long userScrollUntil;
    private long optimisticPosMs = -1L;
    private long optimisticUntil;

    private final MediaSessionManager.OnActiveSessionsChangedListener sessionsListener =
            list -> main.post(() -> bindBest(list));

    private final MediaController.Callback ctrlCallback = new MediaController.Callback() {
        @Override
        public void onPlaybackStateChanged(PlaybackState state) {
            optimisticPosMs = -1L;
            main.post(LyricsActivity.this::renderSession);
        }

        @Override
        public void onMetadataChanged(MediaMetadata metadata) {
            optimisticPosMs = -1L;
            main.post(LyricsActivity.this::renderSession);
        }

        @Override
        public void onSessionDestroyed() {
            main.post(LyricsActivity.this::refreshSessions);
        }
    };

    private final Runnable syncTick = new Runnable() {
        @Override
        public void run() {
            updatePlaybackSync();
            main.postDelayed(this, 65L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        sessionManager = getSystemService(MediaSessionManager.class);
        listenerComponent = new ComponentName(this, GuardRevival.class);

        String pt = getIntent().getStringExtra(EXTRA_TITLE);
        String pa = getIntent().getStringExtra(EXTRA_ARTIST);
        if (pt != null && !pt.trim().isEmpty()) {
            titleView.setText(pt.trim());
            artistView.setText(pa == null ? "" : pa.trim());
            sourceBadge.setText("NOW PLAYING · LRC.RED");
            loadLyricsFor(pt.trim(), pa == null ? "" : pa.trim(), 0L);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        TvWebRemoteServer.setActiveActivity(this);
        startSessionWatch();
        main.removeCallbacks(syncTick);
        main.post(syncTick);
    }

    @Override
    protected void onPause() {
        TvWebRemoteServer.clearActiveActivity(this);
        main.removeCallbacks(syncTick);
        stopSessionWatch();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        io.shutdownNow();
        super.onDestroy();
    }

    private void buildUi() {
        rootLayout = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF0A1424, 0xFF06080E, 0xFF101928}
        );
        rootLayout.setBackground(bg);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(44), dp(32), dp(44), dp(32));
        row.setGravity(Gravity.CENTER_VERTICAL);

        // LEFT COLUMN: Album art + track info + focusable seek bar + 6 transport buttons
        LiquidGlassWidgetLayout leftCard = new LiquidGlassWidgetLayout(this);
        leftCard.setLiquidAccent(0x2238BDF8, 0x0C818CF8, 0.25f);
        leftCard.setOrientation(LinearLayout.VERTICAL);
        leftCard.setGravity(Gravity.CENTER_HORIZONTAL);
        leftCard.setPadding(dp(20), dp(20), dp(20), dp(18));

        artView = new ImageView(this);
        artView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        artView.setBackgroundColor(0xFF141821);
        artView.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), dp(18));
            }
        });
        artView.setClipToOutline(true);
        LinearLayout.LayoutParams artLp = new LinearLayout.LayoutParams(dp(188), dp(188));
        artLp.bottomMargin = dp(14);
        leftCard.addView(artView, artLp);

        sourceBadge = label("NOW PLAYING · LRC.RED", 10f, 600, 0xFF7DD3FC);
        sourceBadge.setLetterSpacing(0.14f);
        sourceBadge.setSingleLine(true);
        leftCard.addView(sourceBadge);

        titleView = label("Memuat lagu...", 18.5f, 600, Color.WHITE);
        titleView.setGravity(Gravity.CENTER);
        titleView.setMaxLines(2);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(4);
        leftCard.addView(titleView, tlp);

        artistView = label("", 13f, 400, 0xCCFFFFFF);
        artistView.setGravity(Gravity.CENTER);
        artistView.setSingleLine(true);
        artistView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = dp(2);
        alp.bottomMargin = dp(10);
        leftCard.addView(artistView, alp);

        // Focusable Seek Bar (press UP from controls -> scrub ◀ ▶ by ±5s!)
        seekWrap = new FrameLayout(this);
        seekWrap.setId(View.generateViewId());
        seekWrap.setFocusable(true);
        seekWrap.setClickable(true);
        seekWrap.setPadding(dp(8), dp(8), dp(8), dp(8));
        styleSeekWrap(false);
        seekWrap.setOnFocusChangeListener((v, f) -> styleSeekWrap(f));
        seekWrap.setOnClickListener(v -> sendTransport("playpause"));
        seekWrap.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                seekBy(-5_000L);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                seekBy(5_000L);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                btnPlayPause.requestFocus();
                return true;
            }
            return keyCode == KeyEvent.KEYCODE_DPAD_UP;
        });

        progressTrack = new FrameLayout(this);
        progressTrack.setBackgroundColor(0x40FFFFFF);
        progressTrack.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), dp(3));
            }
        });
        progressTrack.setClipToOutline(true);
        progressFill = new View(this);
        progressFill.setBackgroundColor(0xFFFFFFFF);
        progressTrack.addView(progressFill, new FrameLayout.LayoutParams(dp(10), ViewGroup.LayoutParams.MATCH_PARENT));

        FrameLayout.LayoutParams trackLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(5), Gravity.CENTER_VERTICAL);
        seekWrap.addView(progressTrack, trackLp);

        seekThumb = new View(this);
        GradientDrawable thumbBg = new GradientDrawable();
        thumbBg.setShape(GradientDrawable.OVAL);
        thumbBg.setColor(0xFFFFFFFF);
        seekThumb.setBackground(thumbBg);
        seekThumb.setVisibility(View.INVISIBLE);
        FrameLayout.LayoutParams thumbLp = new FrameLayout.LayoutParams(dp(12), dp(12), Gravity.CENTER_VERTICAL | Gravity.START);
        seekWrap.addView(seekThumb, thumbLp);

        leftCard.addView(seekWrap, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(24)));

        LinearLayout timeRow = new LinearLayout(this);
        timeRow.setOrientation(LinearLayout.HORIZONTAL);
        posText = label("0:00", 10.5f, 500, 0xCCFFFFFF);
        posText.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        durText = label("0:00", 10.5f, 500, 0xCCFFFFFF);
        timeRow.addView(posText);
        timeRow.addView(durText);
        LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        trLp.topMargin = dp(2);
        trLp.bottomMargin = dp(12);
        leftCard.addView(timeRow, trLp);

        // Transport controls row: Prev | -10s | Play/Pause | +10s | Next | Open
        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        controls.setGravity(Gravity.CENTER);
        btnPrev = makeCtrlBtn(R.drawable.ic_np_prev, () -> sendTransport("prev"));
        btnRew = makeCtrlBtn(R.drawable.ic_np_rew, () -> seekBy(-10_000L));
        btnPlayPause = makeCtrlBtn(R.drawable.ic_np_pause, () -> sendTransport("playpause"));
        btnFf = makeCtrlBtn(R.drawable.ic_np_ff, () -> seekBy(10_000L));
        btnNext = makeCtrlBtn(R.drawable.ic_np_next, () -> sendTransport("next"));
        btnOpen = makeCtrlBtn(R.drawable.ic_np_open, this::openActiveApp);

        ImageView[] allBtns = new ImageView[]{btnPrev, btnRew, btnPlayPause, btnFf, btnNext, btnOpen};
        for (int i = 0; i < allBtns.length; i++) {
            ImageView b = allBtns[i];
            b.setId(View.generateViewId());
            b.setNextFocusUpId(seekWrap.getId());
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, dp(38), i == 2 ? 1.25f : 1f);
            if (i > 0) blp.leftMargin = dp(5);
            controls.addView(b, blp);
        }
        leftCard.addView(controls, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        boolean ambient = getIntent().getBooleanExtra(EXTRA_AMBIENT, false);
        TextView hint = label(ambient
                ? "AMBIENT MUSIK  ·  ▲ Geser Waktu  ·  Back Kembali ke Beranda"
                : "▲ Geser Waktu (±5d)  ·  ⏪/⏩ ±10d  ·  ▼ Gulir Lirik", 9.5f, 400, 0x99FFFFFF);
        hint.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.topMargin = dp(12);
        leftCard.addView(hint, hlp);

        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(dp(334), ViewGroup.LayoutParams.MATCH_PARENT);
        leftLp.rightMargin = dp(22);
        row.addView(leftCard, leftLp);

        // RIGHT COLUMN: Word-by-word synced scrolling lyrics inside Light Liquid Glass panel
        LiquidGlassWidgetLayout rightCard = new LiquidGlassWidgetLayout(this);
        rightCard.setLiquidAccent(0x184ADE80, 0x0838BDF8, 0.78f);
        rightCard.setOrientation(LinearLayout.VERTICAL);
        rightCard.setPadding(dp(28), dp(20), dp(28), dp(20));

        statusLabel = label("MENCARI LIRIK DI LRC.RED...", 10.5f, 600, 0xCCFFFFFF);
        statusLabel.setLetterSpacing(0.11f);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.bottomMargin = dp(8);
        rightCard.addView(statusLabel, slp);

        lyricsScroll = new ScrollView(this);
        lyricsScroll.setVerticalScrollBarEnabled(false);
        lyricsScroll.setFocusable(false);
        lyricsScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);

        lyricsContainer = new LinearLayout(this);
        lyricsContainer.setOrientation(LinearLayout.VERTICAL);
        lyricsContainer.setPadding(0, dp(88), 0, dp(140));
        lyricsScroll.addView(lyricsContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        rightCard.addView(lyricsScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        row.addView(rightCard, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        rootLayout.addView(row, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(rootLayout);

        btnPlayPause.requestFocus();
    }

    private void styleSeekWrap(boolean focused) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(10));
        if (focused) {
            bg.setColor(0x28FFFFFF);
            bg.setStroke(dp(1.2f), 0xCCFFFFFF);
        } else {
            bg.setColor(0x00000000);
        }
        seekWrap.setBackground(bg);
        if (seekThumb != null) seekThumb.setVisibility(focused ? View.VISIBLE : View.INVISIBLE);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            int code = event.getKeyCode();
            View focused = getCurrentFocus();
            if (code == KeyEvent.KEYCODE_DPAD_DOWN && focused != seekWrap) {
                userScrolling = true;
                userScrollUntil = SystemClock.uptimeMillis() + 5000L;
                lyricsScroll.smoothScrollBy(0, dp(105));
                return true;
            }
            if (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                sendTransport("playpause");
                return true;
            }
            if (code == KeyEvent.KEYCODE_MEDIA_NEXT) {
                sendTransport("next");
                return true;
            }
            if (code == KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
                sendTransport("prev");
                return true;
            }
            if (code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) {
                seekBy(10_000L);
                return true;
            }
            if (code == KeyEvent.KEYCODE_MEDIA_REWIND) {
                seekBy(-10_000L);
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private ImageView makeCtrlBtn(int iconRes, Runnable onClick) {
        ImageView iv = new ImageView(this);
        iv.setImageResource(iconRes);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setPadding(dp(10), dp(9), dp(10), dp(9));
        iv.setFocusable(true);
        iv.setClickable(true);
        styleCtrlBtn(iv, false);
        iv.setOnFocusChangeListener((v, f) -> {
            styleCtrlBtn(iv, f);
            float sc = f ? 1.08f : 1f;
            v.animate().scaleX(sc).scaleY(sc).setDuration(120).start();
        });
        iv.setOnClickListener(v -> onClick.run());
        return iv;
    }

    private void styleCtrlBtn(ImageView iv, boolean focused) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(12));
        if (focused) {
            d.setColor(0xFFFFFFFF);
            d.setStroke(dp(1.5f), 0xFFFFFFFF);
            iv.setImageTintList(android.content.res.ColorStateList.valueOf(0xFF0A0D14));
        } else {
            d.setColor(0x28FFFFFF);
            d.setStroke(dp(1), 0x44FFFFFF);
            iv.setImageTintList(android.content.res.ColorStateList.valueOf(Color.WHITE));
        }
        iv.setBackground(d);
    }

    private void startSessionWatch() {
        if (sessionManager == null) return;
        try {
            sessionManager.addOnActiveSessionsChangedListener(sessionsListener, listenerComponent, main);
            refreshSessions();
        } catch (SecurityException ignored) {
        }
    }

    private void stopSessionWatch() {
        try {
            if (sessionManager != null) sessionManager.removeOnActiveSessionsChangedListener(sessionsListener);
        } catch (Throwable ignored) {
        }
        if (activeController != null) {
            try { activeController.unregisterCallback(ctrlCallback); } catch (Throwable ignored) {}
            activeController = null;
        }
    }

    private void refreshSessions() {
        if (sessionManager == null) return;
        try {
            bindBest(sessionManager.getActiveSessions(listenerComponent));
        } catch (SecurityException ignored) {
        }
    }

    private void bindBest(List<MediaController> list) {
        MediaController best = null;
        if (list != null) {
            for (MediaController c : list) {
                if (c == null || getPackageName().equals(c.getPackageName())) continue;
                PlaybackState st = c.getPlaybackState();
                MediaMetadata md = c.getMetadata();
                if (st == null || md == null) continue;
                int s = st.getState();
                if (s == PlaybackState.STATE_PLAYING || s == PlaybackState.STATE_BUFFERING) {
                    best = c;
                    break;
                }
                if (s == PlaybackState.STATE_PAUSED && best == null) best = c;
            }
        }
        if (best == null) {
            if (currentTrackKey.isEmpty()) {
                titleView.setText("Belum ada musik");
                artistView.setText("Putar lagu di Spotify / YouTube Music");
                btnPlayPause.setImageResource(R.drawable.ic_np_play);
                statusLabel.setText("LRC.RED · MENUNGGU MUSIK AKTIF");
                lyricsContainer.removeAllViews();
                TextView empty = label("Putar lagu di Spotify, YouTube Music, atau pemutar musik lain.\n\nLirik kata-per-kata dari lrc.red / LRCLIB akan muncul otomatis di sini dan di kartu Now Playing Beranda.", 17f, 400, 0xCCFFFFFF);
                empty.setLineSpacing(dp(4), 1.15f);
                lyricsContainer.addView(empty);
            }
            return;
        }
        boolean same = activeController != null
                && activeController.getSessionToken().equals(best.getSessionToken());
        if (!same) {
            if (activeController != null) {
                try { activeController.unregisterCallback(ctrlCallback); } catch (Throwable ignored) {}
            }
            activeController = best;
            try { activeController.registerCallback(ctrlCallback, main); } catch (Throwable ignored) {}
        }
        renderSession();
    }

    private void renderSession() {
        if (activeController == null) return;
        PlaybackState st = activeController.getPlaybackState();
        MediaMetadata md = activeController.getMetadata();
        if (md == null) return;

        String title = getMeta(md, MediaMetadata.METADATA_KEY_DISPLAY_TITLE, MediaMetadata.METADATA_KEY_TITLE);
        String artist = getMeta(md, MediaMetadata.METADATA_KEY_ARTIST, MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
        long dur = md.getLong(MediaMetadata.METADATA_KEY_DURATION);

        boolean playing = st != null && (st.getState() == PlaybackState.STATE_PLAYING
                || st.getState() == PlaybackState.STATE_BUFFERING);
        btnPlayPause.setImageResource(playing ? R.drawable.ic_np_pause : R.drawable.ic_np_play);

        String pkg = activeController.getPackageName();
        String app = pkg != null && pkg.contains("spotify") ? "SPOTIFY"
                : (pkg != null && pkg.contains("youtube") ? "YOUTUBE" : "MEDIA");
        sourceBadge.setText((playing ? "NOW PLAYING" : "PAUSED") + " · " + app);
        if (!title.isEmpty()) titleView.setText(title);
        artistView.setText(artist);

        bindArtwork(pkg, md);

        String key = LyricsFetcher.trackKey(title, artist);
        if (!key.equals("|") && !key.equals(currentTrackKey)) {
            loadLyricsFor(title, artist, dur);
        }
        updatePlaybackSync();
    }

    private void loadLyricsFor(String title, String artist, long durMs) {
        final String key = LyricsFetcher.trackKey(title, artist);
        currentTrackKey = key;
        currentLyrics = null;
        lastActiveIdx = -2;
        userScrolling = false;

        LyricsFetcher.Result cached = LyricsFetcher.getCached(title, artist);
        if (cached != null) {
            applyLyrics(cached);
            return;
        }
        statusLabel.setText("MENCARI LIRIK KATA-PER-KATA DI LRC.RED...");
        lyricsContainer.removeAllViews();
        lineViews.clear();
        if (io.isShutdown()) return;
        io.execute(() -> {
            LyricsFetcher.Result res = LyricsFetcher.fetchBlocking(title, artist, durMs);
            main.post(() -> {
                if (key.equals(currentTrackKey)) applyLyrics(res);
            });
        });
    }

    private void applyLyrics(LyricsFetcher.Result res) {
        currentLyrics = res;
        lyricsContainer.removeAllViews();
        lineViews.clear();
        lastActiveIdx = -2;

        if (res == null || res.isEmpty()) {
            statusLabel.setText("LRC.RED / LRCLIB · LIRIK TIDAK DITEMUKAN");
            TextView empty = label("Lirik belum tersedia untuk lagu ini.", 18f, 500, 0x99FFFFFF);
            lyricsContainer.addView(empty);
            return;
        }
        if (res.instrumental) {
            statusLabel.setText(res.source + " · INSTRUMENTAL");
            TextView inst = label("Lagu Instrumental", 24f, 600, Color.WHITE);
            lyricsContainer.addView(inst);
            return;
        }

        if (res.wordSynced) {
            statusLabel.setText(res.source + " · LIRIK KATA PER KATA");
        } else if (res.synced) {
            statusLabel.setText(res.source + " · LIRIK SINKRON REAL-TIME");
        } else {
            statusLabel.setText(res.source + " · LIRIK TEKS (▼ GULIR)");
        }

        for (LyricsFetcher.Line ln : res.lines) {
            TextView tv = label(ln.text, res.synced ? 18.5f : 19f, 500, res.synced ? 0x5AFFFFFF : 0xE6FFFFFF);
            tv.setLineSpacing(dp(3), 1.12f);
            tv.setShadowLayer(4f, 0f, 1.5f, 0x66000000);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(14);
            lyricsContainer.addView(tv, lp);
            lineViews.add(tv);
        }
        lyricsScroll.scrollTo(0, 0);
        updatePlaybackSync();
    }

    private long computeCurrentPositionMs(PlaybackState st, long dur) {
        if (optimisticPosMs >= 0L && SystemClock.uptimeMillis() < optimisticUntil) {
            return dur > 0 ? Math.min(optimisticPosMs, dur) : optimisticPosMs;
        }
        if (st == null) return 0L;
        long pos = Math.max(0L, st.getPosition());
        if (st.getState() == PlaybackState.STATE_PLAYING && st.getLastPositionUpdateTime() > 0) {
            long delta = Math.max(0L, SystemClock.elapsedRealtime() - st.getLastPositionUpdateTime());
            float speed = st.getPlaybackSpeed() > 0f ? st.getPlaybackSpeed() : 1f;
            pos += Math.round(delta * speed);
        }
        return dur > 0 ? Math.min(pos, dur) : pos;
    }

    private void seekBy(long deltaMs) {
        if (activeController == null) return;
        PlaybackState st = activeController.getPlaybackState();
        MediaMetadata md = activeController.getMetadata();
        if (st == null) return;
        long dur = md != null ? md.getLong(MediaMetadata.METADATA_KEY_DURATION) : 0L;
        long cur = computeCurrentPositionMs(st, dur);
        long target = Math.max(0L, cur + deltaMs);
        if (dur > 0) target = Math.min(dur - 500L, target);
        try {
            activeController.getTransportControls().seekTo(target);
            optimisticPosMs = target;
            optimisticUntil = SystemClock.uptimeMillis() + 1400L;
            userScrolling = false;
            updatePlaybackSync();
        } catch (Throwable t) {
            Toast.makeText(this, "Aplikasi pemutar tidak mendukung geser waktu", Toast.LENGTH_SHORT).show();
        }
    }

    private void updatePlaybackSync() {
        if (activeController == null) return;
        PlaybackState st = activeController.getPlaybackState();
        MediaMetadata md = activeController.getMetadata();
        if (st == null) return;

        long dur = md != null ? md.getLong(MediaMetadata.METADATA_KEY_DURATION) : 0L;
        long pos = computeCurrentPositionMs(st, dur);

        posText.setText(fmtTime(pos));
        durText.setText(dur > 0 ? fmtTime(dur) : "LIVE");
        int tw = progressTrack.getWidth();
        if (tw > 0 && dur > 0) {
            float frac = Math.max(0f, Math.min(1f, pos / (float) dur));
            int fw = Math.max(dp(4), Math.round(tw * frac));
            if (progressFill.getLayoutParams().width != fw) {
                progressFill.getLayoutParams().width = fw;
                progressFill.requestLayout();
            }
            if (seekThumb != null) {
                seekThumb.setTranslationX(Math.max(0, fw - dp(6)));
            }
        }

        if (currentLyrics != null && currentLyrics.synced && !lineViews.isEmpty()) {
            int idx = currentLyrics.activeIndexAt(pos);
            if (idx != lastActiveIdx) {
                resetInactiveLine(lastActiveIdx);
                activateLine(idx);
                lastActiveIdx = idx;
                if (idx >= 0 && idx < lineViews.size()) {
                    if (!userScrolling || SystemClock.uptimeMillis() > userScrollUntil) {
                        userScrolling = false;
                        final View target = lineViews.get(idx);
                        lyricsScroll.post(() -> {
                            int scrollY = Math.max(0, target.getTop() - lyricsScroll.getHeight() / 3);
                            lyricsScroll.smoothScrollTo(0, scrollY);
                        });
                    }
                }
            }
            // Live word-by-word karaoke coloring on the currently active line!
            if (idx >= 0 && idx < lineViews.size()) {
                LyricsFetcher.Line activeLine = currentLyrics.lines.get(idx);
                TextView activeTv = lineViews.get(idx);
                if (!activeLine.words.isEmpty()) {
                    activeTv.setText(LyricsFetcher.buildKaraokeSpan(activeLine, pos, Color.WHITE, 0x62FFFFFF));
                }
            }
        }
    }

    private void resetInactiveLine(int idx) {
        if (idx < 0 || idx >= lineViews.size() || currentLyrics == null) return;
        TextView tv = lineViews.get(idx);
        tv.setText(currentLyrics.lines.get(idx).text);
        tv.setTextColor(0x5AFFFFFF);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18.5f);
        try {
            Typeface base = getResources().getFont(R.font.google_sans_flex);
            tv.setTypeface(Build.VERSION.SDK_INT >= 28 ? Typeface.create(base, 400, false) : base);
        } catch (Throwable ignored) {}
    }

    private void activateLine(int idx) {
        if (idx < 0 || idx >= lineViews.size()) return;
        TextView tv = lineViews.get(idx);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24.5f);
        try {
            Typeface base = getResources().getFont(R.font.google_sans_flex);
            tv.setTypeface(Build.VERSION.SDK_INT >= 28 ? Typeface.create(base, 700, false) : base);
        } catch (Throwable ignored) {}
    }

    private void sendTransport(String cmd) {
        try {
            if (activeController != null) {
                MediaController.TransportControls tc = activeController.getTransportControls();
                if ("prev".equals(cmd)) { tc.skipToPrevious(); return; }
                if ("next".equals(cmd)) { tc.skipToNext(); return; }
                if ("playpause".equals(cmd)) {
                    PlaybackState st = activeController.getPlaybackState();
                    if (st != null && st.getState() == PlaybackState.STATE_PLAYING) tc.pause();
                    else tc.play();
                    return;
                }
            }
        } catch (Throwable ignored) {
        }
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        int code = "prev".equals(cmd) ? KeyEvent.KEYCODE_MEDIA_PREVIOUS
                : ("next".equals(cmd) ? KeyEvent.KEYCODE_MEDIA_NEXT : KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
        long now = SystemClock.uptimeMillis();
        am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0));
        am.dispatchMediaKeyEvent(new KeyEvent(now, now + 20, KeyEvent.ACTION_UP, code, 0));
    }

    private void openActiveApp() {
        if (activeController == null) return;
        try {
            PendingIntent pi = activeController.getSessionActivity();
            if (pi != null) { pi.send(); finish(); return; }
        } catch (Throwable ignored) {}
        String pkg = activeController.getPackageName();
        if (pkg == null) return;
        PackageManager pm = getPackageManager();
        Intent i = pm.getLeanbackLaunchIntentForPackage(pkg);
        if (i == null) i = pm.getLaunchIntentForPackage(pkg);
        if (i != null) {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try { startActivity(i); finish(); } catch (Throwable ignored) {}
        }
    }

    private void bindArtwork(String pkg, MediaMetadata md) {
        Bitmap bmp = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
        if (bmp == null) bmp = md.getBitmap(MediaMetadata.METADATA_KEY_ART);
        if (bmp != null) {
            lastArtKey = "bmp:" + bmp.getGenerationId();
            artView.setImageBitmap(bmp);
            applyDynamicBackdrop(bmp);
            return;
        }
        String uri = md.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI);
        if (uri == null || uri.trim().isEmpty()) uri = md.getString(MediaMetadata.METADATA_KEY_ART_URI);
        if (uri != null && !uri.trim().isEmpty()) {
            final String u = uri.trim();
            if (u.equals(lastArtKey)) return;
            lastArtKey = u;
            io.execute(() -> {
                Bitmap b = loadArt(u);
                if (b != null) main.post(() -> {
                    if (u.equals(lastArtKey)) {
                        artView.setImageBitmap(b);
                        applyDynamicBackdrop(b);
                    }
                });
            });
            return;
        }
        if (pkg != null && !("pkg:" + pkg).equals(lastArtKey)) {
            lastArtKey = "pkg:" + pkg;
            try { artView.setImageDrawable(getPackageManager().getApplicationIcon(pkg)); } catch (Throwable ignored) {}
        }
    }

    private void applyDynamicBackdrop(Bitmap bmp) {
        if (bmp == null || rootLayout == null) return;
        try {
            Bitmap small = Bitmap.createScaledBitmap(bmp, 16, 16, true);
            long rSum = 0, gSum = 0, bSum = 0, cnt = 0;
            int bestVibrant = 0xFF1A2A48;
            float bestSat = 0f;
            float[] hsv = new float[3];
            for (int y = 0; y < 16; y++) {
                for (int x = 0; x < 16; x++) {
                    int px = small.getPixel(x, y);
                    int r = Color.red(px), g = Color.green(px), b = Color.blue(px);
                    rSum += r; gSum += g; bSum += b; cnt++;
                    Color.RGBToHSV(r, g, b, hsv);
                    float score = hsv[1] * hsv[2];
                    if (score > bestSat && hsv[2] > 0.25f) {
                        bestSat = score;
                        bestVibrant = px;
                    }
                }
            }
            if (small != bmp) small.recycle();
            int avg = cnt > 0 ? Color.rgb((int) (rSum / cnt), (int) (gSum / cnt), (int) (bSum / cnt)) : 0xFF102038;
            int cTop = darkenColor(bestVibrant, 0.36f);
            int cMid = darkenColor(avg, 0.16f);
            int cBot = darkenColor(bestVibrant, 0.22f);
            rootLayout.setBackground(new GradientDrawable(
                    GradientDrawable.Orientation.TL_BR, new int[]{cTop, cMid, cBot}));
        } catch (Throwable ignored) {}
    }

    private static int darkenColor(int color, float factor) {
        int r = Math.min(255, Math.round(Color.red(color) * factor));
        int g = Math.min(255, Math.round(Color.green(color) * factor));
        int b = Math.min(255, Math.round(Color.blue(color) * factor));
        return Color.rgb(Math.max(8, r), Math.max(10, g), Math.max(14, b));
    }

    private Bitmap loadArt(String u) {
        try {
            if (u.startsWith("http://") || u.startsWith("https://")) {
                HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
                c.setConnectTimeout(5000);
                c.setReadTimeout(5000);
                try {
                    if (c.getResponseCode() == 200) {
                        try (InputStream in = c.getInputStream()) { return BitmapFactory.decodeStream(in); }
                    }
                } finally { c.disconnect(); }
            } else {
                try (InputStream in = getContentResolver().openInputStream(Uri.parse(u))) {
                    return in == null ? null : BitmapFactory.decodeStream(in);
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String getMeta(MediaMetadata md, String k1, String k2) {
        String v = md.getString(k1);
        if (v == null || v.trim().isEmpty()) v = md.getString(k2);
        return v == null ? "" : v.trim();
    }

    private static String fmtTime(long ms) {
        long s = Math.max(0L, ms / 1000L);
        return String.format(Locale.ROOT, "%d:%02d", s / 60L, s % 60L);
    }

    private TextView label(String text, float sp, int weight, int color) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        try {
            Typeface base = getResources().getFont(R.font.google_sans_flex);
            tv.setTypeface(Build.VERSION.SDK_INT >= 28 ? Typeface.create(base, weight, false) : base);
        } catch (Throwable ignored) {}
        return tv;
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
