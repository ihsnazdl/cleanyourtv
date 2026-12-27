package com.gathin.tvhome;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextPaint;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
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
 * Full-screen Apple Music / Metrolist-style Animated Synced Lyrics Player powered by lrc.red + LRCLIB.
 * Features:
 * - Animated breathing multi-orb album-art mesh gradient backdrop
 * - Progressive left-to-right liquid word/syllable highlight sweep with soft bloom glow & spring word lift
 * - Smooth cubic-out auto-scrolling with vertical edge fading & distance-based depth dimming
 * - Animated 3-dot instrumental interlude wave (● ● ●)
 * - Interactive D-pad Seek Bar (±5s), -10s/+10s seek buttons, and full media transport controls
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
    private AnimatedMeshBgView meshBg;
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
    private ScrollView queueScroll;
    private LinearLayout queueContainer;
    private TextView tabLyricsBtn, tabQueueBtn, translateBtn;
    private boolean showingQueue;
    private boolean translateEnabled;
    private InterludeDotsView interludeDots;
    private TextView statusLabel;

    private String currentTrackKey = "";
    private String lastArtKey = "";
    private LyricsFetcher.Result currentLyrics;
    private final List<AppleMusicLineView> lineViews = new ArrayList<>();
    private int lastActiveIdx = -2;
    private boolean userScrolling;
    private long userScrollUntil;
    private long optimisticPosMs = -1L;
    private long optimisticUntil;
    private ValueAnimator scrollAnim;
    private long previewStartElapsed = -1L;
    private boolean previewMode;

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

        @Override
        public void onQueueChanged(List<MediaSession.QueueItem> queue) {
            if (showingQueue) main.post(LyricsActivity.this::renderQueue);
        }
    };

    private final Runnable syncTick = new Runnable() {
        @Override
        public void run() {
            updatePlaybackSync();
            main.postDelayed(this, 24L); // ~42fps smooth Apple Music liquid word sweep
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
            previewMode = true;
            previewStartElapsed = SystemClock.elapsedRealtime();
            titleView.setText(pt.trim());
            artistView.setText(pa == null ? "" : pa.trim());
            sourceBadge.setText("APPLE MUSIC STYLE · LRC.RED");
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
        if (scrollAnim != null) scrollAnim.cancel();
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
        meshBg = new AnimatedMeshBgView(this);
        rootLayout.addView(meshBg, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(44), dp(24), dp(44), dp(24));
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClipChildren(false);
        row.setClipToPadding(false);

        // LEFT COLUMN: Album art + track info + focusable seek bar + 6 transport buttons + mode buttons
        LiquidGlassWidgetLayout leftCard = new LiquidGlassWidgetLayout(this);
        leftCard.setLiquidAccent(0x2238BDF8, 0x0C818CF8, 0.25f);
        leftCard.setOrientation(LinearLayout.VERTICAL);
        leftCard.setGravity(Gravity.CENTER_HORIZONTAL);
        leftCard.setClipChildren(false);
        leftCard.setClipToPadding(false);
        leftCard.setPadding(dp(18), dp(16), dp(18), dp(14));

        artView = new ImageView(this);
        artView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        artView.setBackgroundColor(0xFF141821);
        artView.setElevation(dp(12));
        artView.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), dp(18));
            }
        });
        artView.setClipToOutline(true);
        LinearLayout.LayoutParams artLp = new LinearLayout.LayoutParams(dp(172), dp(172));
        artLp.bottomMargin = dp(10);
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
        Marquee.apply(artistView);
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
        trLp.bottomMargin = dp(8);
        leftCard.addView(timeRow, trLp);

        // Transport controls row: Prev | -10s | Play/Pause | +10s | Next | Open
        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        controls.setGravity(Gravity.CENTER);
        controls.setClipChildren(false);
        controls.setClipToPadding(false);
        controls.setPadding(dp(6), dp(4), dp(6), dp(4));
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

        // Mode & translation row directly below Play/Pause controls: Lirik | Antrian | Terjemah (lang)
        LinearLayout modeRow = new LinearLayout(this);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        modeRow.setGravity(Gravity.CENTER);
        modeRow.setClipChildren(false);
        modeRow.setClipToPadding(false);
        modeRow.setPadding(dp(6), dp(4), dp(6), dp(4));

        String tlCode = LyricsTranslator.langLabel(LyricsTranslator.targetLang(this));
        tabLyricsBtn = makeHeaderChip("Lirik", true, () -> switchRightTab(false));
        tabLyricsBtn.setId(View.generateViewId());
        tabQueueBtn = makeHeaderChip("Antrian", false, () -> switchRightTab(true));
        tabQueueBtn.setId(View.generateViewId());
        translateBtn = makeHeaderChip("Terjemah " + tlCode, false, this::toggleTranslate);
        translateBtn.setId(View.generateViewId());

        TextView[] modeBtns = new TextView[]{tabLyricsBtn, tabQueueBtn, translateBtn};
        for (int i = 0; i < modeBtns.length; i++) {
            TextView mb = modeBtns[i];
            mb.setGravity(Gravity.CENTER);
            mb.setPadding(dp(6), dp(6), dp(6), dp(6));
            Marquee.apply(mb);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0, dp(32), i == 2 ? 1.15f : 1f);
            if (i > 0) mlp.leftMargin = dp(6);
            modeRow.addView(mb, mlp);
        }

        // Explicit D-pad wiring: Controls <-> Mode Row <-> Queue / Lyrics
        btnPrev.setNextFocusDownId(tabLyricsBtn.getId());
        btnRew.setNextFocusDownId(tabLyricsBtn.getId());
        btnPlayPause.setNextFocusDownId(tabQueueBtn.getId());
        btnFf.setNextFocusDownId(tabQueueBtn.getId());
        btnNext.setNextFocusDownId(translateBtn.getId());
        btnOpen.setNextFocusDownId(translateBtn.getId());

        tabLyricsBtn.setNextFocusUpId(btnPrev.getId());
        tabLyricsBtn.setNextFocusLeftId(tabLyricsBtn.getId());
        tabLyricsBtn.setNextFocusRightId(tabQueueBtn.getId());

        tabQueueBtn.setNextFocusUpId(btnPlayPause.getId());
        tabQueueBtn.setNextFocusLeftId(tabLyricsBtn.getId());
        tabQueueBtn.setNextFocusRightId(translateBtn.getId());

        translateBtn.setNextFocusUpId(btnNext.getId());
        translateBtn.setNextFocusLeftId(tabQueueBtn.getId());

        View.OnKeyListener modeKeyListener = (v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (showingQueue && focusFirstQueueItem()) {
                    return true;
                }
                userScrolling = true;
                userScrollUntil = SystemClock.uptimeMillis() + 5000L;
                (showingQueue ? queueScroll : lyricsScroll).smoothScrollBy(0, dp(115));
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && v == translateBtn) {
                if (showingQueue && focusFirstQueueItem()) {
                    return true;
                }
                return true;
            }
            return false;
        };
        tabLyricsBtn.setOnKeyListener(modeKeyListener);
        tabQueueBtn.setOnKeyListener(modeKeyListener);
        translateBtn.setOnKeyListener(modeKeyListener);

        LinearLayout.LayoutParams modeRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        modeRowLp.topMargin = dp(4);
        leftCard.addView(modeRow, modeRowLp);

        boolean ambient = getIntent().getBooleanExtra(EXTRA_AMBIENT, false);
        TextView hint = label(ambient
                ? "AMBIENT MUSIK  ·  ▲ Geser Waktu  ·  Back Kembali"
                : "▲ Geser Waktu  ·  ▼ Tab & Lirik  ·  ⏪/⏩ ±10d", 9.5f, 400, 0x99FFFFFF);
        hint.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.topMargin = dp(8);
        leftCard.addView(hint, hlp);

        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(dp(334), ViewGroup.LayoutParams.MATCH_PARENT);
        leftLp.rightMargin = dp(26);
        row.addView(leftCard, leftLp);

        // RIGHT COLUMN: Apple Music / Metrolist floating word-sweep lyrics stage (edge-faded, no harsh box!)
        LinearLayout rightStage = new LinearLayout(this);
        rightStage.setOrientation(LinearLayout.VERTICAL);
        rightStage.setClipChildren(false);
        rightStage.setClipToPadding(false);
        rightStage.setPadding(dp(12), dp(8), dp(12), dp(8));

        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusRow.setClipChildren(false);
        statusRow.setClipToPadding(false);
        statusRow.setPadding(dp(2), dp(2), dp(2), dp(2));
        statusLabel = label("MENCARI LIRIK...", 10f, 600, 0xB8FFFFFF);
        statusLabel.setLetterSpacing(0.11f);
        statusLabel.setSingleLine(true);
        Marquee.apply(statusLabel);
        statusLabel.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        statusRow.addView(statusLabel);

        interludeDots = new InterludeDotsView(this);
        interludeDots.setVisibility(View.INVISIBLE);
        statusRow.addView(interludeDots, new LinearLayout.LayoutParams(dp(42), dp(14)));

        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.bottomMargin = dp(8);
        rightStage.addView(statusRow, slp);

        FrameLayout rightBody = new FrameLayout(this);
        rightBody.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Turn OFF Android's broken DST_OUT vertical fading edge (causes hard horizontal cut on transparent glass!).
        // We fade each AppleMusicLineView smoothly by viewport distance inside applyViewportEdgeFade() instead.
        lyricsScroll = new ScrollView(this);
        lyricsScroll.setVerticalScrollBarEnabled(false);
        lyricsScroll.setVerticalFadingEdgeEnabled(false);
        lyricsScroll.setFocusable(false);
        lyricsScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        lyricsScroll.getViewTreeObserver().addOnScrollChangedListener(this::applyViewportEdgeFade);

        lyricsContainer = new LinearLayout(this);
        lyricsContainer.setOrientation(LinearLayout.VERTICAL);
        lyricsContainer.setClipChildren(false);
        lyricsContainer.setClipToPadding(false);
        lyricsContainer.setPadding(dp(6), dp(120), dp(16), dp(220));
        lyricsScroll.addView(lyricsContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        rightBody.addView(lyricsScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        queueScroll = new ScrollView(this);
        queueScroll.setVerticalScrollBarEnabled(false);
        queueScroll.setVerticalFadingEdgeEnabled(false);
        queueScroll.setFocusable(false);
        queueScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        queueScroll.setVisibility(View.GONE);
        queueContainer = new LinearLayout(this);
        queueContainer.setOrientation(LinearLayout.VERTICAL);
        queueContainer.setClipChildren(false);
        queueContainer.setClipToPadding(false);
        queueContainer.setPadding(dp(6), dp(8), dp(12), dp(24));
        queueScroll.addView(queueContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        rightBody.addView(queueScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        rightStage.addView(rightBody);

        row.addView(rightStage, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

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
            float sc = f ? 1.06f : 1f;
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
                statusLabel.setText("APPLE MUSIC LYRICS · MENUNGGU MUSIK AKTIF");
                lyricsContainer.removeAllViews();
                TextView empty = label("Putar lagu di Spotify, YouTube Music, atau pemutar musik lain.\n\nLirik animasi gaya Apple Music (liquid word-by-word glow & ambient mesh) akan muncul otomatis di sini.", 17f, 400, 0xCCFFFFFF);
                empty.setLineSpacing(dp(4), 1.15f);
                lyricsContainer.addView(empty);
            }
            return;
        }
        previewMode = false;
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
        String album = getMeta(md, MediaMetadata.METADATA_KEY_ALBUM, MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
        long dur = md.getLong(MediaMetadata.METADATA_KEY_DURATION);

        boolean playing = st != null && (st.getState() == PlaybackState.STATE_PLAYING
                || st.getState() == PlaybackState.STATE_BUFFERING);
        btnPlayPause.setImageResource(playing ? R.drawable.ic_np_pause : R.drawable.ic_np_play);
        if (meshBg != null) meshBg.setPlaying(playing);

        String pkg = activeController.getPackageName();
        String app = pkg != null && pkg.contains("spotify") ? "SPOTIFY"
                : (pkg != null && pkg.contains("youtube") ? "YOUTUBE" : "MEDIA");
        sourceBadge.setText((playing ? "NOW PLAYING" : "PAUSED") + " · " + app);
        if (!title.isEmpty()) titleView.setText(title);
        artistView.setText(artist);

        bindArtwork(pkg, md);

        String key = LyricsFetcher.trackKey(title, artist);
        if (!key.equals("|") && !key.equals(currentTrackKey)) {
            loadLyricsFor(title, artist, album, dur);
        }
        updatePlaybackSync();
    }

    private void loadLyricsFor(String title, String artist, long durMs) {
        loadLyricsFor(title, artist, "", durMs);
    }

    private void loadLyricsFor(String title, String artist, String album, long durMs) {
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
        statusLabel.setText("MENCARI LIRIK (BETTERLYRICS · BINILYRICS · LRC.RED · LRCLIB)...");
        lyricsContainer.removeAllViews();
        lineViews.clear();
        if (io.isShutdown()) return;
        io.execute(() -> {
            LyricsFetcher.Result res = LyricsFetcher.fetchBlocking(title, artist, album, durMs);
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
            statusLabel.setText("BETTERLYRICS / BINILYRICS / LRC.RED / LRCLIB · TIDAK DITEMUKAN");
            TextView empty = label("Lirik belum tersedia untuk lagu ini.", 18f, 500, 0x99FFFFFF);
            lyricsContainer.addView(empty);
            return;
        }
        if (res.instrumental) {
            statusLabel.setText(res.source + " · INSTRUMENTAL");
            TextView inst = label("♪  Lagu Instrumental", 26f, 600, Color.WHITE);
            lyricsContainer.addView(inst);
            return;
        }

        if (res.wordSynced) {
            statusLabel.setText(res.source + " · APPLE MUSIC WORD-BY-WORD");
        } else if (res.synced) {
            statusLabel.setText(res.source + " · APPLE MUSIC SYNCED LYRICS");
        } else {
            statusLabel.setText(res.source + " · LIRIK TEKS (▼ GULIR)");
        }

        Typeface boldTf = loadSansFont(700);
        for (LyricsFetcher.Line ln : res.lines) {
            AppleMusicLineView lv = new AppleMusicLineView(this, ln, boldTf, res.synced);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(18);
            lyricsContainer.addView(lv, lp);
            lineViews.add(lv);
        }
        lyricsScroll.scrollTo(0, 0);
        if (previewMode && !res.lines.isEmpty()) {
            previewStartElapsed = SystemClock.elapsedRealtime() - Math.max(0L, res.lines.get(0).timeMs - 900L);
        }
        lyricsScroll.post(this::applyViewportEdgeFade);
        updatePlaybackSync();
        if (LyricsTranslator.hasNonLatin(res.lines)) {
            fetchRomanizationFor(res);
        }
        if (translateEnabled) {
            fetchTranslationFor(res);
        }
        renderQueueTabBadge();
    }

    private TextView makeHeaderChip(String text, boolean active, Runnable onClick) {
        TextView tv = label(text, 10.5f, 600, Color.WHITE);
        tv.setPadding(dp(11), dp(5), dp(11), dp(5));
        tv.setSingleLine(true);
        tv.setFocusable(true);
        tv.setClickable(true);
        styleHeaderChip(tv, active, false);
        tv.setOnFocusChangeListener((v, f) -> {
            boolean isAct = Boolean.TRUE.equals(v.getTag());
            styleHeaderChip(tv, isAct, f);
            float sc = f ? 1.05f : 1f;
            v.animate().scaleX(sc).scaleY(sc).setDuration(110).start();
        });
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private void styleHeaderChip(TextView tv, boolean active, boolean focused) {
        tv.setTag(active);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(99));
        if (focused) {
            bg.setColor(0xF5FFFFFF);
            bg.setStroke(dp(1.2f), Color.WHITE);
            tv.setTextColor(0xFF0A0D14);
        } else if (active) {
            bg.setColor(0x457DD3FC);
            bg.setStroke(dp(1), 0xB37DD3FC);
            tv.setTextColor(0xFFE0F2FE);
        } else {
            bg.setColor(0x22FFFFFF);
            bg.setStroke(dp(1), 0x3DFFFFFF);
            tv.setTextColor(0xD9FFFFFF);
        }
        tv.setBackground(bg);
    }

    private void switchRightTab(boolean toQueue) {
        showingQueue = toQueue;
        lyricsScroll.setVisibility(toQueue ? View.GONE : View.VISIBLE);
        queueScroll.setVisibility(toQueue ? View.VISIBLE : View.GONE);
        styleHeaderChip(tabLyricsBtn, !toQueue, tabLyricsBtn.isFocused());
        styleHeaderChip(tabQueueBtn, toQueue, tabQueueBtn.isFocused());
        if (toQueue) renderQueue();
    }

    private void toggleTranslate() {
        translateEnabled = !translateEnabled;
        styleHeaderChip(translateBtn, translateEnabled, translateBtn.isFocused());
        if (translateEnabled && currentLyrics != null && !currentLyrics.isEmpty()) {
            fetchTranslationFor(currentLyrics);
        } else {
            for (AppleMusicLineView lv : lineViews) {
                lv.setTranslation(null);
            }
            lyricsScroll.post(this::applyViewportEdgeFade);
        }
    }

    private void fetchTranslationFor(LyricsFetcher.Result res) {
        if (res == null || res.isEmpty() || io.isShutdown()) return;
        final String key = res.key;
        final String tl = LyricsTranslator.targetLang(this);
        Toast.makeText(this, "Menerjemahkan lirik ke " + LyricsTranslator.langLabel(tl) + "...", Toast.LENGTH_SHORT).show();
        io.execute(() -> {
            String[] tr = LyricsTranslator.translateBlocking(key, res.lines, tl);
            main.post(() -> {
                if (!translateEnabled || !key.equals(currentTrackKey) || tr == null) return;
                for (int i = 0; i < lineViews.size() && i < tr.length; i++) {
                    lineViews.get(i).setTranslation(tr[i]);
                }
                lyricsScroll.post(this::applyViewportEdgeFade);
            });
        });
    }

    private void fetchRomanizationFor(LyricsFetcher.Result res) {
        if (res == null || res.isEmpty() || io.isShutdown()) return;
        final String key = res.key;
        io.execute(() -> {
            String[] rom = LyricsTranslator.romanizeBlocking(key, res.lines);
            main.post(() -> {
                if (!key.equals(currentTrackKey) || rom == null) return;
                for (int i = 0; i < lineViews.size() && i < rom.length; i++) {
                    lineViews.get(i).setRomanization(rom[i]);
                }
                lyricsScroll.post(this::applyViewportEdgeFade);
            });
        });
    }

    private void renderQueueTabBadge() {
        if (tabQueueBtn == null) return;
        try {
            List<MediaSession.QueueItem> q = activeController != null ? activeController.getQueue() : null;
            int n = q == null ? 0 : q.size();
            tabQueueBtn.setText(n > 0 ? "Antrian (" + n + ")" : "Antrian");
        } catch (Throwable ignored) {
            tabQueueBtn.setText("Antrian");
        }
    }

    private void renderQueue() {
        if (queueContainer == null) return;
        queueContainer.removeAllViews();
        renderQueueTabBadge();
        List<MediaSession.QueueItem> queue = null;
        long activeId = -1L;
        if (activeController != null) {
            try { queue = activeController.getQueue(); } catch (Throwable ignored) {}
            try {
                PlaybackState st = activeController.getPlaybackState();
                if (st != null) activeId = st.getActiveQueueItemId();
            } catch (Throwable ignored) {}
        }
        if (queue == null || queue.isEmpty()) {
            TextView empty = label(
                    "Aplikasi pemutar musik ini belum membagikan daftar antrian (queue) ke Android TV.\n\n"
                            + "Gunakan tombol Prev / Next di sebelah kiri, atau buka aplikasi musik untuk mengatur antrian.",
                    14.5f, 400, 0xCCFFFFFF);
            empty.setPadding(dp(8), dp(24), dp(8), dp(8));
            empty.setLineSpacing(dp(4), 1.2f);
            queueContainer.addView(empty);
            return;
        }
        for (int i = 0; i < Math.min(40, queue.size()); i++) {
            MediaSession.QueueItem qi = queue.get(i);
            if (qi == null || qi.getDescription() == null) continue;
            final long qid = qi.getQueueId();
            boolean isCur = (activeId >= 0 && qid == activeId);
            CharSequence rawTitle = qi.getDescription().getTitle();
            CharSequence rawSub = qi.getDescription().getSubtitle();
            String qt = rawTitle == null ? ("Trek #" + (i + 1)) : rawTitle.toString().trim();
            String qs = rawSub == null ? "" : rawSub.toString().trim();

            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.HORIZONTAL);
            item.setGravity(Gravity.CENTER_VERTICAL);
            item.setPadding(dp(14), dp(10), dp(14), dp(10));
            item.setFocusable(true);
            item.setClickable(true);
            item.setNextFocusLeftId(tabQueueBtn != null ? tabQueueBtn.getId() : View.NO_ID);
            styleQueueRow(item, isCur, false);

            TextView num = label(isCur ? "♪" : String.valueOf(i + 1), 13f, 700, isCur ? 0xFF7DD3FC : 0x80FFFFFF);
            num.setGravity(Gravity.CENTER);
            item.addView(num, new LinearLayout.LayoutParams(dp(28), ViewGroup.LayoutParams.WRAP_CONTENT));

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            TextView tvT = label(qt, 14f, isCur ? 700 : 500, isCur ? 0xFFE0F2FE : Color.WHITE);
            tvT.setSingleLine(true);
            Marquee.apply(tvT);
            col.addView(tvT);
            if (!qs.isEmpty()) {
                TextView tvS = label(qs, 11.5f, 400, 0xB8FFFFFF);
                tvS.setSingleLine(true);
                Marquee.apply(tvS);
                col.addView(tvS);
            }
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            clp.leftMargin = dp(8);
            item.addView(col, clp);

            final boolean fCur = isCur;
            item.setOnFocusChangeListener((v, f) -> {
                styleQueueRow(item, fCur, f);
                tvT.setTextColor(f ? 0xFF0A0D14 : (fCur ? 0xFFE0F2FE : Color.WHITE));
            });
            item.setOnClickListener(v -> {
                try {
                    if (activeController != null) {
                        activeController.getTransportControls().skipToQueueItem(qid);
                        Toast.makeText(this, "Memutar: " + qt, Toast.LENGTH_SHORT).show();
                    }
                } catch (Throwable ignored) {
                    Toast.makeText(this, "Tidak dapat melompat ke lagu ini", Toast.LENGTH_SHORT).show();
                }
            });
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ilp.bottomMargin = dp(6);
            queueContainer.addView(item, ilp);
        }
    }

    private boolean focusFirstQueueItem() {
        if (queueContainer == null) return false;
        for (int i = 0; i < queueContainer.getChildCount(); i++) {
            View child = queueContainer.getChildAt(i);
            if (child != null && child.isFocusable()) {
                child.requestFocus();
                return true;
            }
        }
        return false;
    }

    private void styleQueueRow(View row, boolean active, boolean focused) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(12));
        if (focused) {
            bg.setColor(0xF5FFFFFF);
            bg.setStroke(dp(1.2f), Color.WHITE);
        } else if (active) {
            bg.setColor(0x3838BDF8);
            bg.setStroke(dp(1), 0x807DD3FC);
        } else {
            bg.setColor(0x18FFFFFF);
            bg.setStroke(dp(1), 0x22FFFFFF);
        }
        row.setBackground(bg);
    }

    private void applyViewportEdgeFade() {
        if (lyricsScroll == null || lineViews.isEmpty()) return;
        int vh = lyricsScroll.getHeight();
        int sy = lyricsScroll.getScrollY();
        if (vh <= 0) return;
        float topFade = dp(74);
        float botFade = dp(104);
        for (AppleMusicLineView lv : lineViews) {
            float top = lv.getTop() - sy;
            float bot = lv.getBottom() - sy;
            float mid = (top + bot) * 0.5f;
            float edge = 1f;
            if (bot <= 0f || top >= vh) {
                edge = 0f;
            } else if (top < topFade) {
                edge = Math.max(0f, Math.min(1f, mid / topFade));
            } else if (bot > vh - botFade) {
                edge = Math.max(0f, Math.min(1f, (vh - mid) / botFade));
            }
            // Smoothstep curve for velvety Apple Music edge fade (zero hard horizontal line cut!)
            edge = edge * edge * (3f - 2f * edge);
            lv.setEdgeFade(edge);
        }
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

    private void smoothScrollToLine(int idx) {
        if (idx < 0 || idx >= lineViews.size()) return;
        final View target = lineViews.get(idx);
        lyricsScroll.post(() -> {
            int scrollH = lyricsScroll.getHeight();
            if (scrollH <= 0) return;
            // Golden Apple Music focal zone: ~31% from top of viewport
            int wantY = Math.max(0, target.getTop() - Math.round(scrollH * 0.31f));
            int curY = lyricsScroll.getScrollY();
            if (Math.abs(wantY - curY) < dp(3)) return;
            if (scrollAnim != null) scrollAnim.cancel();
            scrollAnim = ValueAnimator.ofInt(curY, wantY);
            scrollAnim.setDuration(540L);
            scrollAnim.setInterpolator(new DecelerateInterpolator(2.3f));
            scrollAnim.addUpdateListener(a -> lyricsScroll.scrollTo(0, (Integer) a.getAnimatedValue()));
            scrollAnim.start();
        });
    }

    private void updatePlaybackSync() {
        long dur = 0L;
        long pos = 0L;
        if (activeController != null) {
            PlaybackState st = activeController.getPlaybackState();
            MediaMetadata md = activeController.getMetadata();
            if (st == null) return;
            dur = md != null ? md.getLong(MediaMetadata.METADATA_KEY_DURATION) : 0L;
            pos = computeCurrentPositionMs(st, dur);
        } else if (previewMode && previewStartElapsed >= 0L) {
            pos = Math.max(0L, SystemClock.elapsedRealtime() - previewStartElapsed);
            if (currentLyrics != null && !currentLyrics.lines.isEmpty()) {
                dur = currentLyrics.lines.get(currentLyrics.lines.size() - 1).endMs + 3000L;
                if (dur > 0 && pos > dur) {
                    previewStartElapsed = SystemClock.elapsedRealtime();
                    pos = 0L;
                }
            }
        } else {
            return;
        }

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
                lastActiveIdx = idx;
                for (int i = 0; i < lineViews.size(); i++) {
                    lineViews.get(i).setTargetState(i == idx, Math.abs(i - Math.max(0, idx)));
                }
                if (idx >= 0 && (!userScrolling || SystemClock.uptimeMillis() > userScrollUntil)) {
                    userScrolling = false;
                    smoothScrollToLine(idx);
                }
            }
            // Update active line liquid sweep + neighboring smooth transitions
            int lo = Math.max(0, idx - 3);
            int hi = Math.min(lineViews.size() - 1, idx + 4);
            for (int i = lo; i <= hi; i++) {
                lineViews.get(i).tick(pos);
            }

            // Show Apple Music 3-dot interlude wave during intro or >3.5s instrumental gaps
            boolean inGap = false;
            float gapProg = 0f;
            if (idx < 0 && !currentLyrics.lines.isEmpty()) {
                long firstStart = currentLyrics.lines.get(0).timeMs;
                if (firstStart > 2200L && pos < firstStart - 300L) {
                    inGap = true;
                    gapProg = Math.max(0f, Math.min(1f, pos / (float) firstStart));
                }
            } else if (idx >= 0 && idx + 1 < currentLyrics.lines.size()) {
                LyricsFetcher.Line curL = currentLyrics.lines.get(idx);
                LyricsFetcher.Line nxtL = currentLyrics.lines.get(idx + 1);
                long gap = nxtL.timeMs - curL.endMs;
                if (gap > 3500L && pos > curL.endMs + 450L && pos < nxtL.timeMs - 300L) {
                    inGap = true;
                    gapProg = Math.max(0f, Math.min(1f, (pos - curL.endMs) / (float) gap));
                }
            }
            if (interludeDots != null) {
                interludeDots.setVisibility(inGap ? View.VISIBLE : View.INVISIBLE);
                if (inGap) interludeDots.setProgress(gapProg);
            }
            applyViewportEdgeFade();
        }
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
        if (bmp == null || meshBg == null) return;
        try {
            Bitmap small = Bitmap.createScaledBitmap(bmp, 18, 18, true);
            long rSum = 0, gSum = 0, bSum = 0, cnt = 0;
            int vibrant1 = 0xFF2563EB;
            int vibrant2 = 0xFF7C3AED;
            float bestSat1 = 0f, bestSat2 = 0f;
            float bestHue1 = -1f;
            float[] hsv = new float[3];
            for (int y = 0; y < 18; y++) {
                for (int x = 0; x < 18; x++) {
                    int px = small.getPixel(x, y);
                    int r = Color.red(px), g = Color.green(px), b = Color.blue(px);
                    rSum += r; gSum += g; bSum += b; cnt++;
                    Color.RGBToHSV(r, g, b, hsv);
                    float score = hsv[1] * hsv[2];
                    if (score > bestSat1 && hsv[2] > 0.22f) {
                        bestSat1 = score;
                        vibrant1 = px;
                        bestHue1 = hsv[0];
                    }
                }
            }
            for (int y = 0; y < 18; y++) {
                for (int x = 0; x < 18; x++) {
                    int px = small.getPixel(x, y);
                    Color.RGBToHSV(Color.red(px), Color.green(px), Color.blue(px), hsv);
                    float hueDiff = Math.abs(hsv[0] - bestHue1);
                    if (hueDiff > 180f) hueDiff = 360f - hueDiff;
                    float score = hsv[1] * hsv[2];
                    if (hueDiff > 32f && score > bestSat2 && hsv[2] > 0.22f) {
                        bestSat2 = score;
                        vibrant2 = px;
                    }
                }
            }
            if (small != bmp) small.recycle();
            int avg = cnt > 0 ? Color.rgb((int) (rSum / cnt), (int) (gSum / cnt), (int) (bSum / cnt)) : 0xFF102038;
            meshBg.setPalette(darkenColor(avg, 0.24f), brightenOrb(vibrant1), brightenOrb(vibrant2));
        } catch (Throwable ignored) {}
    }

    private static int brightenOrb(int color) {
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        hsv[1] = Math.max(0.45f, Math.min(0.88f, hsv[1] * 1.15f));
        hsv[2] = Math.max(0.42f, Math.min(0.75f, hsv[2] * 0.95f));
        return Color.HSVToColor(hsv);
    }

    private static int darkenColor(int color, float factor) {
        int r = Math.min(255, Math.round(Color.red(color) * factor));
        int g = Math.min(255, Math.round(Color.green(color) * factor));
        int b = Math.min(255, Math.round(Color.blue(color) * factor));
        return Color.rgb(Math.max(8, r), Math.max(10, g), Math.max(15, b));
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

    private Typeface loadSansFont(int weight) {
        try {
            Typeface base = getResources().getFont(R.font.google_sans_flex);
            return Build.VERSION.SDK_INT >= 28 ? Typeface.create(base, weight, false) : base;
        } catch (Throwable ignored) {
            return Typeface.create(Typeface.SANS_SERIF, weight >= 600 ? Typeface.BOLD : Typeface.NORMAL);
        }
    }

    private TextView label(String text, float sp, int weight, int color) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        tv.setTypeface(loadSansFont(weight));
        return tv;
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    // ---- Apple Music / Metrolist Animated Breathing Album-Art Mesh Background ----
    private static final class AnimatedMeshBgView extends View {
        private final Paint orbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int baseColor = 0xFF0A111F;
        private int orb1 = 0xFF1D4ED8;
        private int orb2 = 0xFF6D28D9;
        private boolean playing = true;
        private float phase = 0f;
        private long lastDrawMs = 0L;

        AnimatedMeshBgView(Context ctx) {
            super(ctx);
        }

        void setPalette(int base, int c1, int c2) {
            baseColor = base;
            orb1 = c1;
            orb2 = c2;
            invalidate();
        }

        void setPlaying(boolean p) {
            playing = p;
            postInvalidateOnAnimation();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            long now = SystemClock.uptimeMillis();
            if (lastDrawMs > 0) {
                float dt = Math.min(0.1f, (now - lastDrawMs) / 1000f);
                phase += dt * (playing ? 0.34f : 0.08f);
            }
            lastDrawMs = now;

            canvas.drawColor(baseColor);

            float x1 = w * (0.28f + 0.16f * (float) Math.sin(phase));
            float y1 = h * (0.30f + 0.14f * (float) Math.cos(phase * 0.78f));
            drawOrb(canvas, x1, y1, w * 0.56f, withAlpha(orb1, 0x62));

            float x2 = w * (0.76f + 0.15f * (float) Math.cos(phase * 0.85f + 1.2f));
            float y2 = h * (0.64f + 0.16f * (float) Math.sin(phase * 0.67f + 0.8f));
            drawOrb(canvas, x2, y2, w * 0.54f, withAlpha(orb2, 0x58));

            float x3 = w * (0.55f + 0.14f * (float) Math.sin(phase * 0.52f + 2.5f));
            float y3 = h * (0.18f + 0.12f * (float) Math.cos(phase * 0.91f));
            drawOrb(canvas, x3, y3, w * 0.42f, withAlpha(blendColor(orb1, orb2), 0x3A));

            // Soft vignette for crisp lyric contrast
            canvas.drawColor(0x40050811);
            postInvalidateOnAnimation();
        }

        private void drawOrb(Canvas c, float cx, float cy, float radius, int centerCol) {
            orbPaint.setShader(new RadialGradient(cx, cy, radius,
                    new int[]{centerCol, withAlpha(centerCol, 0x1A), 0x00000000},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            c.drawCircle(cx, cy, radius, orbPaint);
        }

        private static int withAlpha(int col, int a) {
            return (col & 0x00FFFFFF) | ((a & 0xFF) << 24);
        }

        private static int blendColor(int a, int b) {
            return Color.rgb(
                    (Color.red(a) + Color.red(b)) / 2,
                    (Color.green(a) + Color.green(b)) / 2,
                    (Color.blue(a) + Color.blue(b)) / 2
            );
        }
    }

    // ---- Apple Music / Metrolist Liquid Word-Sweep & Spring Lift Lyric Line View ----
    private static final class AppleMusicLineView extends View {
        private static final class Token {
            final String text;
            final long startMs;
            final long endMs;
            float x, y, w;

            Token(String text, long startMs, long endMs) {
                this.text = text;
                this.startMs = startMs;
                this.endMs = endMs;
            }
        }

        private final LyricsFetcher.Line line;
        private final boolean synced;
        private final TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint glowPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint subPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final List<Token> tokens = new ArrayList<>();
        private final float density;
        private final float textPx;
        private final float subPx;
        private final float lineStepPx;
        private String romanText = "";
        private String transText = "";
        private float edgeFade = 1f;

        private boolean active;
        private float targetScale = 0.94f;
        private float curScale = 0.94f;
        private float targetAlpha = 0.36f;
        private float curAlpha = 0.36f;
        private long posMs;
        private int layoutW;
        private int measuredH;

        AppleMusicLineView(Context ctx, LyricsFetcher.Line line, Typeface tf, boolean synced) {
            super(ctx);
            this.line = line;
            this.synced = synced;
            this.density = ctx.getResources().getDisplayMetrics().density;
            this.textPx = 24f * ctx.getResources().getDisplayMetrics().scaledDensity;
            this.subPx = 14f * ctx.getResources().getDisplayMetrics().scaledDensity;
            this.lineStepPx = textPx * 1.32f;

            paint.setTypeface(tf);
            paint.setTextSize(textPx);
            glowPaint.setTypeface(tf);
            glowPaint.setTextSize(textPx);
            subPaint.setTypeface(Typeface.create(tf, Typeface.NORMAL));
            subPaint.setTextSize(subPx);

            if (!synced) {
                targetScale = 0.96f;
                curScale = 0.96f;
                targetAlpha = 0.90f;
                curAlpha = 0.90f;
            }
            buildTokens();
            setPivotX(0f);
        }

        private void buildTokens() {
            tokens.clear();
            String txt = line.text == null ? "" : line.text;
            if (txt.isEmpty()) return;
            if (!line.words.isEmpty()) {
                int cursor = 0;
                for (LyricsFetcher.WordSpan ws : line.words) {
                    int s = Math.max(cursor, Math.min(txt.length(), ws.startChar));
                    int e = Math.max(s, Math.min(txt.length(), ws.endChar));
                    if (s > cursor) {
                        String gap = txt.substring(cursor, s);
                        if (!gap.trim().isEmpty()) {
                            tokens.add(new Token(gap, ws.startMs, ws.startMs + 80L));
                        }
                    }
                    if (e > s) {
                        String w = txt.substring(s, e);
                        boolean trailSpace = e < txt.length() && Character.isWhitespace(txt.charAt(e));
                        tokens.add(new Token(trailSpace ? w + " " : w, ws.startMs, Math.max(ws.startMs + 80L, ws.endMs)));
                        cursor = trailSpace ? e + 1 : e;
                    }
                }
                if (cursor < txt.length()) {
                    String rem = txt.substring(cursor);
                    if (!rem.trim().isEmpty()) {
                        tokens.add(new Token(rem, line.endMs - 150L, line.endMs));
                    }
                }
            } else {
                String[] parts = txt.split("\\s+");
                long dur = Math.max(600L, line.endMs - line.timeMs);
                long step = parts.length > 0 ? dur / parts.length : dur;
                for (int i = 0; i < parts.length; i++) {
                    long s = line.timeMs + i * step;
                    tokens.add(new Token(i + 1 < parts.length ? parts[i] + " " : parts[i], s, s + step));
                }
            }
        }

        void setTargetState(boolean isActive, int distance) {
            this.active = isActive;
            if (!synced) return;
            if (isActive) {
                targetScale = 1.055f;
                targetAlpha = 1.0f;
            } else if (distance == 1) {
                targetScale = 0.94f;
                targetAlpha = 0.42f;
            } else if (distance == 2) {
                targetScale = 0.91f;
                targetAlpha = 0.27f;
            } else {
                targetScale = 0.89f;
                targetAlpha = 0.16f;
            }
            invalidate();
        }

        void tick(long nowPosMs) {
            this.posMs = nowPosMs;
            boolean dirty = active;
            float ds = targetScale - curScale;
            if (Math.abs(ds) > 0.002f) {
                curScale += ds * 0.22f;
                dirty = true;
            } else {
                curScale = targetScale;
            }
            float da = targetAlpha - curAlpha;
            if (Math.abs(da) > 0.004f) {
                curAlpha += da * 0.20f;
                dirty = true;
            } else {
                curAlpha = targetAlpha;
            }
            if (dirty) invalidate();
        }

        void setEdgeFade(float ef) {
            float clamped = Math.max(0f, Math.min(1f, ef));
            if (Math.abs(clamped - edgeFade) > 0.01f) {
                edgeFade = clamped;
                setAlpha(edgeFade);
            }
        }

        void setRomanization(String r) {
            String v = r == null ? "" : r.trim();
            if (v.equals(romanText)) return;
            romanText = v;
            if (layoutW > 0) layoutTokens(layoutW);
            requestLayout();
            invalidate();
        }

        void setTranslation(String t) {
            String v = t == null ? "" : t.trim();
            if (v.equals(transText)) return;
            transText = v;
            if (layoutW > 0) layoutTokens(layoutW);
            requestLayout();
            invalidate();
        }

        private void layoutTokens(int maxW) {
            if (maxW <= 0) return;
            layoutW = maxW;
            float usableW = maxW * 0.94f; // reserve ~6% headroom for active 1.055x scale
            float cx = 0f;
            float cy = textPx + 5f * density;
            for (Token t : tokens) {
                t.w = paint.measureText(t.text);
                if (cx > 0f && cx + t.w > usableW) {
                    cx = 0f;
                    cy += lineStepPx;
                }
                t.x = cx;
                t.y = cy;
                cx += t.w;
            }
            float extra = 0f;
            if (!romanText.isEmpty()) extra += subPx * 1.45f;
            if (!transText.isEmpty()) extra += subPx * 1.45f;
            measuredH = Math.round(cy + 10f * density + extra);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int w = MeasureSpec.getSize(widthMeasureSpec);
            if (w <= 0) w = Math.round(520 * density);
            if (w != layoutW) layoutTokens(w);
            setMeasuredDimension(w, Math.max(Math.round(lineStepPx), measuredH));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (tokens.isEmpty()) return;
            canvas.save();
            canvas.scale(curScale, curScale, 0f, getHeight() * 0.5f);

            if (!active) {
                paint.setShader(null);
                paint.clearShadowLayer();
                int a = Math.max(24, Math.min(255, Math.round(curAlpha * 255f)));
                paint.setColor((a << 24) | 0x00FFFFFF);
                for (Token t : tokens) {
                    canvas.drawText(t.text, t.x, t.y, paint);
                }
                drawSubLines(canvas);
                canvas.restore();
                return;
            }

            // Active line: Apple Music progressive liquid word sweep + gentle vertical float!
            long now = posMs + 110L;
            for (Token t : tokens) {
                if (now >= t.endMs) {
                    // Fully sung word: pure luminous white + soft glow
                    paint.setShader(null);
                    paint.setColor(0xFFFFFFFF);
                    paint.setShadowLayer(8f * density, 0f, 0f, 0x55FFFFFF);
                    canvas.drawText(t.text, t.x, t.y - 0.8f * density, paint);
                } else if (now >= t.startMs) {
                    // Currently singing word: progressive left-to-right liquid light sweep + spring lift!
                    float p = Math.max(0f, Math.min(1f, (now - t.startMs) / (float) Math.max(80L, t.endMs - t.startMs)));
                    float lift = (float) Math.sin(p * Math.PI) * 3.0f * density;
                    float sweepEnd = t.x + t.w * p;
                    float feather = Math.max(10f * density, t.w * 0.28f);

                    // Soft bloom behind lit edge
                    glowPaint.setShader(null);
                    glowPaint.setColor(0x38FFFFFF);
                    glowPaint.setShadowLayer(12f * density, 0f, 0f, 0x66FFFFFF);
                    canvas.drawText(t.text, t.x, t.y - lift, glowPaint);

                    paint.clearShadowLayer();
                    paint.setShader(new LinearGradient(
                            sweepEnd - feather, t.y,
                            sweepEnd + feather * 0.6f, t.y,
                            new int[]{0xFFFFFFFF, 0xD8FFFFFF, 0x58FFFFFF},
                            new float[]{0f, 0.45f, 1f},
                            Shader.TileMode.CLAMP
                    ));
                    canvas.drawText(t.text, t.x, t.y - lift, paint);
                } else {
                    // Upcoming word in active line
                    paint.setShader(null);
                    paint.clearShadowLayer();
                    paint.setColor(0x52FFFFFF);
                    canvas.drawText(t.text, t.x, t.y, paint);
                }
            }
            drawSubLines(canvas);
            canvas.restore();
        }

        private void drawSubLines(Canvas canvas) {
            if (romanText.isEmpty() && transText.isEmpty()) return;
            float maxW = Math.max(120f, layoutW * 0.92f);
            float y = tokens.get(tokens.size() - 1).y + subPx * 1.28f;
            float mult = active ? 1f : Math.max(0.32f, curAlpha * 1.15f);
            if (!romanText.isEmpty()) {
                int a = Math.max(24, Math.min(255, Math.round(0xCC * mult)));
                subPaint.setColor((a << 24) | 0x007DD3FC);
                String drawR = android.text.TextUtils.ellipsize(romanText, subPaint, maxW,
                        android.text.TextUtils.TruncateAt.END).toString();
                canvas.drawText(drawR, 0f, y, subPaint);
                y += subPx * 1.42f;
            }
            if (!transText.isEmpty()) {
                int a = Math.max(24, Math.min(255, Math.round(0xE6 * mult)));
                subPaint.setColor((a << 24) | 0x00FFFFFF);
                String drawT = android.text.TextUtils.ellipsize(transText, subPaint, maxW,
                        android.text.TextUtils.TruncateAt.END).toString();
                canvas.drawText(drawT, 0f, y, subPaint);
            }
        }
    }

    // ---- Apple Music Bouncing 3-Dot Instrumental Interlude Wave ----
    private static final class InterludeDotsView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float progress;

        InterludeDotsView(Context ctx) {
            super(ctx);
            p.setColor(Color.WHITE);
        }

        void setProgress(float prog) {
            this.progress = prog;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float d = getResources().getDisplayMetrics().density;
            float cy = getHeight() * 0.5f;
            long t = SystemClock.uptimeMillis();
            for (int i = 0; i < 3; i++) {
                float cx = (8f + i * 14f) * d;
                float wave = (float) Math.sin((t / 320.0) - i * 0.9);
                float fill = Math.max(0.28f, Math.min(1f, progress * 3f - i * 0.85f));
                float r = (3.4f + 1.1f * Math.max(0f, wave)) * d;
                p.setAlpha(Math.round(Math.max(0.28f, Math.min(1f, fill * 0.7f + 0.3f * Math.max(0f, wave))) * 255f));
                canvas.drawCircle(cx, cy - wave * 1.6f * d, r, p);
            }
        }
    }
}
