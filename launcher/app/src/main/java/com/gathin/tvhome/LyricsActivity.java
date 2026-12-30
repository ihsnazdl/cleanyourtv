package com.gathin.tvhome;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.SurfaceTexture;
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
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.PathInterpolator;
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
    private static final String PREFS_NAME = "lyrics_prefs";
    private static final String PREF_SOURCE = "preferred_source";
    private static volatile java.lang.ref.WeakReference<LyricsActivity> activeInstance =
            new java.lang.ref.WeakReference<>(null);
    private static volatile boolean hubOpenNow;
    private static volatile String liveTitle = "";
    private static volatile String liveArtist = "";
    private static volatile String liveSource = "";
    private static volatile boolean livePlaying;
    private static volatile boolean liveMvActive;

    static boolean isHubOpen() {
        LyricsActivity a = activeInstance.get();
        return hubOpenNow && a != null && !a.isFinishing() && !a.isDestroyed();
    }

    static String getLiveTitle() { return liveTitle == null ? "" : liveTitle; }
    static String getLiveArtist() { return liveArtist == null ? "" : liveArtist; }
    static String getLiveSource() { return liveSource == null ? "" : liveSource; }
    static boolean isLivePlaying() { return livePlaying; }
    static boolean isLiveMvActive() { return liveMvActive; }

    static boolean handleRemoteCommand(String cmd) {
        LyricsActivity a = activeInstance.get();
        if (a == null || a.isFinishing() || a.isDestroyed()) return false;
        a.runOnUiThread(() -> {
            if (a.isFinishing() || a.isDestroyed()) return;
            if ("toggle_mv".equals(cmd)) {
                a.toggleMusicVideoMode();
                liveMvActive = a.mvMode || a.mvPreferred;
            } else if ("close_hub".equals(cmd)) {
                a.finish();
            } else if ("rew".equals(cmd)) {
                if (a.btnRew != null) a.btnRew.performClick();
            } else if ("ff".equals(cmd)) {
                if (a.btnFf != null) a.btnFf.performClick();
            } else if ("playpause".equals(cmd)) {
                if (a.btnPlayPause != null) a.btnPlayPause.performClick();
            } else if ("prev".equals(cmd)) {
                if (a.btnPrev != null) a.btnPrev.performClick();
            } else if ("next".equals(cmd)) {
                if (a.btnNext != null) a.btnNext.performClick();
            }
        });
        return true;
    }
    private static final String[] SOURCE_KEYS = {
            "AUTO", "BETTERLYRICS", "BINILYRICS", "LYRICSPLUS", "UNISON",
            "LRC.RED", "NETEASE", "LRCLIB", "QQ", "KUGOU", "LYRICS.OVH"
    };
    private static final String[] SOURCE_LABELS = {
            "Otomatis (Terbaik)",
            "BetterLyrics (Word-Sync)",
            "BiniLyrics (TTML)",
            "LyricsPlus (Word JSON)",
            "Unison (TTML Kurator)",
            "lrc.red (TTML)",
            "NetEase (Word YRC / LRC)",
            "LRCLIB (Synced / Plain)",
            "QQ Music (Synced LRC)",
            "KuGou (Synced LRC)",
            "Lyrics.ovh (Teks Polos)"
    };

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tvhome-lyrics-ui");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService canvasIo = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tvhome-canvas-net");
        t.setDaemon(true);
        return t;
    });

    private MediaSessionManager sessionManager;
    private ComponentName listenerComponent;
    private MediaController activeController;

    private FrameLayout rootLayout;
    private AnimatedMeshBgView meshBg;
    private FrameLayout artFrame;
    private ImageView artView;
    private FrameLayout appLogoBadge;
    private ImageView appLogoView;
    private String lastLogoPkg = "";
    private TextureView canvasView;
    private Fmp4CanvasPlayer canvasPlayer;
    private Surface canvasSurface;
    private int canvasVideoW;
    private int canvasVideoH;
    private String currentCanvasKey = "";
    private String pendingCanvasUrl = "";
    private boolean canvasPrepared;
    private boolean canvasShouldPlay = true;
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
    private GlassScrollBar lyricsScrollBar;
    private TextView translateBtn;
    private TextView sourceBtn;
    private TextView videoBtn;
    private TextView syncNowBtn;
    private TextView mvOpenExtBtn;
    private FrameLayout mvStage;
    private android.webkit.WebView mvWebView;
    private TextView mvStatusLabel;
    private boolean mvPreferred; // User's sticky MV choice across tracks (persists if a middle track lacks MV!)
    private boolean mvMode;
    private boolean mvReady;
    private final Runnable mvLoadTimeout = () -> {
        if (this.mvMode && !this.mvReady && this.mvWebView != null && !isFinishing() && !isDestroyed()) {
            Log.w("TvHomeMv", "MV WebView startup timeout — showing lyrics for this track");
            Toast.makeText(this, "MV terlalu lama dimuat — menampilkan lirik sementara", Toast.LENGTH_SHORT).show();
            showLyricsTemporarilyForNoMv();
        }
    };
    private boolean mvLastPlaying = true;
    private double mvReportedSec = -1.0;
    private long mvReportedAtMs = 0L;
    private long mvLastSeekAtMs = 0L;
    private long mvLastSyncPushMs = 0L;
    private double mvCurrentRate = 1.0;
    private boolean mvInitialAligned = false;
    private String lastLyricStatus = "MENCARI LIRIK...";
    private String currentMvTrackKey = "";
    private String activeMvVideoId = "";
    private String activeMvQuery = "";
    private final List<String> mvCandidates = new ArrayList<>();
    private int mvCandidateIdx = 0;
    private final ExecutorService mvIo = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tvhome-mv-net");
        t.setDaemon(true);
        return t;
    });
    private volatile boolean videoLookupBusy;
    private boolean translateEnabled;
    private String preferredSource = "AUTO";
    private String curTitle = "";
    private String curArtist = "";
    private String curAlbum = "";
    private long curDurMs = 0L;
    private InterludeDotsView interludeDots;
    private int interludeSlotBeforeIdx = -2;
    private boolean interludeShowing;
    private TextView statusLabel;

    private String currentTrackKey = "";
    private String lastArtKey = "";
    private LyricsFetcher.Result currentLyrics;
    private final List<AppleMusicLineView> lineViews = new ArrayList<>();
    private int lastActiveIdx = -2;
    private boolean userScrolling;
    private boolean wasUserScrolling;
    private boolean syncBtnShown;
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
    };

    private final Runnable syncTick = new Runnable() {
        @Override
        public void run() {
            updatePlaybackSync();
            main.postDelayed(this, 16L); // Locked ~60fps buttery Apple Music word sweep
        }
    };

    @Override
    protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(LauncherLocale.wrap(base));
    }

    private String L(String idText, String enText) {
        return LauncherLocale.pick(this, idText, enText);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        preferredSource = LyricsFetcher.normalizeSource(
                getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getString(PREF_SOURCE, "AUTO"));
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
            sourceBadge.setText("APPLE MUSIC STYLE · " + sourceChipLabel(preferredSource).toUpperCase(Locale.ROOT));
            loadLyricsFor(pt.trim(), pa == null ? "" : pa.trim(), "", 0L, false);
            loadCanvasFor(pt.trim(), pa == null ? "" : pa.trim(), "");
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        activeInstance = new java.lang.ref.WeakReference<>(this);
        hubOpenNow = true;
        liveMvActive = mvMode || mvPreferred;
        TvWebRemoteServer.setActiveActivity(this);
        startSessionWatch();
        if (mvMode) {
            if (!activeMvVideoId.isEmpty() && mvWebView == null) {
                loadMvInWebView(activeMvVideoId, currentSongPositionMs());
            } else if (!curTitle.isEmpty() && activeMvVideoId.isEmpty()) {
                startMvLookupFor(curTitle, curArtist, curDurMs);
            }
        } else if (pendingCanvasUrl != null && !pendingCanvasUrl.isEmpty()
                && canvasView != null && canvasView.isAvailable() && canvasPlayer == null) {
            startCanvasPlayback(canvasView.getSurfaceTexture(), pendingCanvasUrl);
        }
        main.removeCallbacks(syncTick);
        main.post(syncTick);
    }

    @Override
    protected void onPause() {
        hubOpenNow = false;
        TvWebRemoteServer.clearActiveActivity(this);
        main.removeCallbacks(syncTick);
        if (scrollAnim != null) scrollAnim.cancel();
        releaseCanvasPlayer();
        stopMvPlayer();
        stopSessionWatch();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        releaseCanvasPlayer();
        stopMvPlayer();
        io.shutdownNow();
        canvasIo.shutdownNow();
        mvIo.shutdownNow();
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

        artFrame = new FrameLayout(this);
        artFrame.setBackgroundColor(0xFF141821);
        artFrame.setElevation(dp(12));
        artFrame.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), dp(18));
            }
        });
        artFrame.setClipToOutline(true);

        artView = new ImageView(this);
        artView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        artFrame.addView(artView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Apple Music-style online animated artwork (Canvas) — TextureView honors rounded Outline & crossfade
        canvasView = new TextureView(this);
        canvasView.setAlpha(0f);
        canvasView.setVisibility(View.GONE);
        canvasView.setOpaque(false);
        canvasView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
                if (pendingCanvasUrl != null && !pendingCanvasUrl.isEmpty()) {
                    startCanvasPlayback(surface, pendingCanvasUrl);
                }
            }

            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
                if (canvasVideoW > 0 && canvasVideoH > 0) {
                    adjustCanvasMatrix(canvasVideoW, canvasVideoH);
                }
            }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
                releaseCanvasPlayer();
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(SurfaceTexture surface) {}
        });
        artFrame.addView(canvasView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Floating circular adaptive app logo badge INSIDE top-left corner of album thumbnail
        appLogoBadge = new FrameLayout(this);
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setShape(GradientDrawable.OVAL);
        badgeBg.setColor(0xD80F1522);
        badgeBg.setStroke(dp(1.1f), 0x70FFFFFF);
        appLogoBadge.setBackground(badgeBg);
        appLogoBadge.setElevation(dp(6));
        appLogoBadge.setVisibility(View.GONE);

        appLogoView = new ImageView(this);
        appLogoView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        appLogoView.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setOval(0, 0, v.getWidth(), v.getHeight());
            }
        });
        appLogoView.setClipToOutline(true);
        appLogoBadge.addView(appLogoView, new FrameLayout.LayoutParams(
                dp(20), dp(20), Gravity.CENTER));

        FrameLayout.LayoutParams logoLp = new FrameLayout.LayoutParams(
                dp(28), dp(28), Gravity.TOP | Gravity.START);
        logoLp.leftMargin = dp(8);
        logoLp.topMargin = dp(8);
        artFrame.addView(appLogoBadge, logoLp);

        LinearLayout.LayoutParams artLp = new LinearLayout.LayoutParams(dp(172), dp(172));
        artLp.bottomMargin = dp(10);
        leftCard.addView(artFrame, artLp);

        sourceBadge = label(L("SEDANG DIPUTAR", "NOW PLAYING"), 10f, 600, 0xFF7DD3FC);
        sourceBadge.setGravity(Gravity.CENTER);
        sourceBadge.setLetterSpacing(0.14f);
        sourceBadge.setSingleLine(true);
        leftCard.addView(sourceBadge, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        titleView = label(L("Memuat lagu...", "Loading track..."), 18.5f, 600, Color.WHITE);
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

        // Translation toggle + Manual lyrics source selector pills directly below Play/Pause controls
        LinearLayout modeRow = new LinearLayout(this);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        modeRow.setGravity(Gravity.CENTER);
        modeRow.setClipChildren(false);
        modeRow.setClipToPadding(false);
        modeRow.setPadding(dp(6), dp(4), dp(6), dp(4));

        translateBtn = makeHeaderChip(L("Terjemahan", "Translate"), false, this::toggleTranslate);
        translateBtn.setId(View.generateViewId());
        translateBtn.setGravity(Gravity.CENTER);
        translateBtn.setPadding(dp(8), dp(5), dp(8), dp(5));
        Marquee.apply(translateBtn);
        modeRow.addView(translateBtn, new LinearLayout.LayoutParams(0, dp(32), 1f));

        sourceBtn = makeHeaderChip(sourceChipLabel(preferredSource), !"AUTO".equals(preferredSource), this::showSourcePicker);
        sourceBtn.setId(View.generateViewId());
        sourceBtn.setGravity(Gravity.CENTER);
        sourceBtn.setPadding(dp(8), dp(5), dp(8), dp(5));
        Marquee.apply(sourceBtn);
        LinearLayout.LayoutParams srcLp = new LinearLayout.LayoutParams(0, dp(32), 1f);
        srcLp.leftMargin = dp(6);
        modeRow.addView(sourceBtn, srcLp);

        videoBtn = makeHeaderChip("Video MV", false, this::toggleMusicVideoMode);
        videoBtn.setId(View.generateViewId());
        videoBtn.setGravity(Gravity.CENTER);
        videoBtn.setPadding(dp(8), dp(5), dp(8), dp(5));
        Marquee.apply(videoBtn);
        LinearLayout.LayoutParams vidLp = new LinearLayout.LayoutParams(0, dp(32), 0.92f);
        vidLp.leftMargin = dp(6);
        modeRow.addView(videoBtn, vidLp);

        // Explicit D-pad wiring: Seek <-> Controls <-> (Translate | Source | Video MV) <-> Scroll Lyrics
        for (int i = 0; i < allBtns.length; i++) {
            allBtns[i].setNextFocusDownId(i < 2 ? translateBtn.getId()
                    : (i < 4 ? sourceBtn.getId() : videoBtn.getId()));
        }
        translateBtn.setNextFocusUpId(btnPlayPause.getId());
        translateBtn.setNextFocusLeftId(translateBtn.getId());
        translateBtn.setNextFocusRightId(sourceBtn.getId());
        translateBtn.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (!mvMode) scrollLyricsManually(dp(120));
                return true;
            }
            return false;
        });

        sourceBtn.setNextFocusUpId(btnFf.getId());
        sourceBtn.setNextFocusLeftId(translateBtn.getId());
        sourceBtn.setNextFocusRightId(videoBtn.getId());
        sourceBtn.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (!mvMode) scrollLyricsManually(dp(120));
                return true;
            }
            return false;
        });

        videoBtn.setNextFocusUpId(btnOpen.getId());
        videoBtn.setNextFocusLeftId(sourceBtn.getId());
        videoBtn.setNextFocusRightId(videoBtn.getId());
        videoBtn.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (!mvMode) scrollLyricsManually(dp(120));
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (mvMode && mvOpenExtBtn != null && mvOpenExtBtn.getVisibility() == View.VISIBLE) {
                    mvOpenExtBtn.requestFocus();
                    return true;
                }
                if (!mvMode && syncNowBtn != null && syncNowBtn.getVisibility() == View.VISIBLE) {
                    syncNowBtn.requestFocus();
                    return true;
                }
            }
            return false;
        });

        LinearLayout.LayoutParams modeRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        modeRowLp.topMargin = dp(4);
        leftCard.addView(modeRow, modeRowLp);

        boolean ambient = getIntent().getBooleanExtra(EXTRA_AMBIENT, false);
        TextView hint = label(ambient
                ? "AMBIENT MUSIK  ·  ▲ Geser Waktu  ·  Back Kembali"
                : "▲ Geser Waktu  ·  ▼ Mode & Gulir  ·  ⏪/⏩ ±10d", 9.5f, 400, 0x99FFFFFF);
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
        statusLabel = label(L("MENCARI LIRIK...", "SEARCHING LYRICS..."), 10f, 600, 0xB8FFFFFF);
        statusLabel.setLetterSpacing(0.11f);
        statusLabel.setSingleLine(true);
        Marquee.apply(statusLabel);
        statusLabel.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        statusRow.addView(statusLabel);

        mvOpenExtBtn = makeHeaderChip("Buka penuh", false, () -> {
            if (!activeMvVideoId.isEmpty() || !activeMvQuery.isEmpty()) {
                launchMusicVideoIntent(activeMvVideoId.isEmpty() ? null : activeMvVideoId, activeMvQuery);
            }
        });
        mvOpenExtBtn.setId(View.generateViewId());
        mvOpenExtBtn.setPadding(dp(12), dp(5), dp(12), dp(5));
        mvOpenExtBtn.setVisibility(View.GONE);
        mvOpenExtBtn.setNextFocusLeftId(videoBtn.getId());
        mvOpenExtBtn.setNextFocusDownId(videoBtn.getId());
        LinearLayout.LayoutParams extLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        extLp.leftMargin = dp(10);
        statusRow.addView(mvOpenExtBtn, extLp);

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

        // Slim Apple-style scroll bar (manualOnly=true: stays hidden on auto-scroll, appears on manual scroll!)
        lyricsScrollBar = GlassScrollBar.attach(rightBody, lyricsScroll, 0, true);

        // Floating "Kembali ke lirik aktif" pill when scrolling lyrics manually
        syncNowBtn = makeHeaderChip("↻ Kembali ke lirik", true, this::resumeLyricSync);
        syncNowBtn.setId(View.generateViewId());
        syncNowBtn.setPadding(dp(14), dp(7), dp(14), dp(7));
        syncNowBtn.setVisibility(View.GONE);
        syncNowBtn.setAlpha(0f);
        syncNowBtn.setNextFocusLeftId(sourceBtn.getId());
        syncNowBtn.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                scrollLyricsManually(-dp(120));
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                scrollLyricsManually(dp(120));
                return true;
            }
            return false;
        });
        FrameLayout.LayoutParams syncLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.END);
        syncLp.rightMargin = dp(16);
        syncLp.bottomMargin = dp(12);
        rightBody.addView(syncNowBtn, syncLp);

        // Inline Music Video stage (lazy zero-cache WebView YouTube IFrame, destroyed on exit/pause)
        mvStage = new FrameLayout(this);
        GradientDrawable mvBg = new GradientDrawable();
        mvBg.setColor(0xFF000000);
        mvBg.setCornerRadius(dp(22));
        mvBg.setStroke(dp(1), 0x33FFFFFF);
        mvStage.setBackground(mvBg);
        mvStage.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline outline) {
                outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), dp(22));
            }
        });
        mvStage.setClipToOutline(true);
        mvStage.setVisibility(View.GONE);
        mvStage.setAlpha(0f);

        mvStatusLabel = label(L("Mencari video musik...", "Searching music video..."), 14f, 600, 0xEEFFFFFF);
        mvStatusLabel.setGravity(Gravity.CENTER);
        mvStatusLabel.setPadding(dp(20), dp(12), dp(20), dp(12));
        mvStage.addView(mvStatusLabel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        FrameLayout.LayoutParams mvStageLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        mvStageLp.topMargin = dp(8);
        mvStageLp.bottomMargin = dp(10);
        rightBody.addView(mvStage, mvStageLp);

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
                titleView.setText(L("Belum ada musik", "No music playing"));
                artistView.setText(L("Putar lagu di Spotify / YouTube Music", "Play a song in Spotify / YouTube Music"));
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
        syncCanvasPlayState(playing);

        String pkg = activeController.getPackageName();
        String app = resolveProviderLabel(pkg);
        sourceBadge.setText(L(playing ? "SEDANG DIPUTAR" : "DIJEDA",
                playing ? "NOW PLAYING" : "PAUSED") + " · " + app);
        if (!title.isEmpty()) titleView.setText(title);
        artistView.setText(artist);

        bindArtwork(pkg, md);
        bindSourceAppLogo(pkg);

        String key = LyricsFetcher.trackKey(title, artist);
        if (!key.equals("|") && !key.equals(currentTrackKey)) {
            loadLyricsFor(title, artist, album, dur, false);
        }
        loadCanvasFor(title, artist, album);
        updatePlaybackSync();
    }

    /** Universal adaptive app logo loader — works for Spotify, YT Music, Apple Music, VLC, Plex, Browser, ANY app! */
    private void bindSourceAppLogo(String pkg) {
        if (appLogoBadge == null || appLogoView == null) return;
        if (pkg == null || pkg.trim().isEmpty()) {
            lastLogoPkg = "";
            appLogoBadge.setVisibility(View.GONE);
            return;
        }
        if (pkg.equals(lastLogoPkg) && appLogoBadge.getVisibility() == View.VISIBLE) return;
        lastLogoPkg = pkg;
        try {
            PackageManager pm = getPackageManager();
            android.graphics.drawable.Drawable icon = pm.getApplicationIcon(pkg);
            appLogoView.clearColorFilter();
            appLogoView.setImageDrawable(icon);
            appLogoBadge.setVisibility(View.VISIBLE);
        } catch (Throwable ignored) {
            appLogoView.setImageResource(android.R.drawable.ic_media_play);
            appLogoView.setColorFilter(Color.WHITE);
            appLogoBadge.setVisibility(View.VISIBLE);
        }
    }

    private boolean isMemorySafeForCanvas() {
        if (PerfMode.isLite(this)) return false; // Lite mode keeps static album art (saves HW decoder + ~25MB RAM)
        try {
            ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return true;
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            return !mi.lowMemory;
        } catch (Throwable ignored) {
            return true;
        }
    }

    private void loadCanvasFor(String title, String artist, String album) {
        // Key by normalized title|artist so late-arriving album metadata never triggers a duplicate fetch
        final String k = LyricsFetcher.trackKey(title, artist);
        if (k.equals("|") || k.equals(currentCanvasKey)) return;
        currentCanvasKey = k;
        pendingCanvasUrl = "";
        releaseCanvasPlayer();
        if (canvasView != null) {
            canvasView.animate().cancel();
            canvasView.setAlpha(0f);
            canvasView.setVisibility(View.GONE);
        }
        if (!isMemorySafeForCanvas() || mvMode) {
            if (!mvMode) {
                Log.i("TvHomeCanvas", "Canvas skipped (low available RAM) — keeping static thumbnail");
            }
            return;
        }
        String cached = AnimatedArtworkFetcher.getCached(title, artist, album);
        if (cached != null) {
            applyCanvasUrl(k, cached);
            return;
        }
        if (canvasIo.isShutdown()) return;
        final String t = title == null ? "" : title;
        final String a = artist == null ? "" : artist;
        final String al = album == null ? "" : album;
        canvasIo.execute(() -> {
            String url = AnimatedArtworkFetcher.fetchBlocking(t, a, al);
            main.post(() -> applyCanvasUrl(k, url));
        });
    }

    private void applyCanvasUrl(String k, String url) {
        if (!k.equals(currentCanvasKey) || isFinishing() || isDestroyed()) return;
        if (url == null || url.isEmpty()) {
            pendingCanvasUrl = "";
            releaseCanvasPlayer();
            if (canvasView != null) {
                canvasView.animate().cancel();
                canvasView.setAlpha(0f);
                canvasView.setVisibility(View.GONE);
            }
            return;
        }
        Log.i("TvHomeCanvas", "Canvas URL resolved: " + url);
        pendingCanvasUrl = url;
        if (canvasView == null) return;
        canvasView.setAlpha(0f);
        canvasView.setVisibility(View.VISIBLE);
        if (canvasView.isAvailable()) {
            startCanvasPlayback(canvasView.getSurfaceTexture(), url);
        }
    }

    private void startCanvasPlayback(SurfaceTexture st, String url) {
        if (st == null || url == null || url.isEmpty() || isFinishing() || isDestroyed()) return;
        releaseCanvasPlayer();
        try {
            canvasSurface = new Surface(st);
            canvasPrepared = false;
            canvasVideoW = 0;
            canvasVideoH = 0;
            final Fmp4CanvasPlayer[] ref = new Fmp4CanvasPlayer[1];
            Fmp4CanvasPlayer player = new Fmp4CanvasPlayer(url, canvasSurface, new Fmp4CanvasPlayer.Listener() {
                @Override
                public void onFirstFrame(int width, int height) {
                    main.post(() -> {
                        if (ref[0] != canvasPlayer || isFinishing() || isDestroyed()) return;
                        canvasPrepared = true;
                        canvasVideoW = width;
                        canvasVideoH = height;
                        adjustCanvasMatrix(width, height);
                        if (canvasView != null) {
                            canvasView.animate().cancel();
                            canvasView.animate().alpha(1f).setDuration(420L)
                                    .setInterpolator(new DecelerateInterpolator()).start();
                        }
                        Log.i("TvHomeCanvas", "Canvas playing: " + width + "x" + height);
                    });
                }

                @Override
                public void onError(String reason) {
                    main.post(() -> {
                        if (ref[0] != canvasPlayer) return;
                        Log.w("TvHomeCanvas", "Canvas error: " + reason);
                        releaseCanvasPlayer();
                        if (canvasView != null) {
                            canvasView.animate().cancel();
                            canvasView.setAlpha(0f);
                            canvasView.setVisibility(View.GONE);
                        }
                    });
                }
            });
            ref[0] = player;
            canvasPlayer = player;
            canvasSurface = null; // owned & released by Fmp4CanvasPlayer after MediaCodec teardown
            player.start(canvasShouldPlay);
        } catch (Throwable t) {
            Log.w("TvHomeCanvas", "Canvas init failed: " + t.getMessage());
            releaseCanvasPlayer();
            if (canvasView != null) {
                canvasView.setAlpha(0f);
                canvasView.setVisibility(View.GONE);
            }
        }
    }

    private void syncCanvasPlayState(boolean playing) {
        canvasShouldPlay = playing;
        Fmp4CanvasPlayer p = canvasPlayer;
        if (p != null) {
            p.setPlaying(playing);
        }
    }

    private void adjustCanvasMatrix(int videoW, int videoH) {
        if (canvasView == null || videoW <= 0 || videoH <= 0) return;
        int vw = canvasView.getWidth();
        int vh = canvasView.getHeight();
        if (vw <= 0 || vh <= 0) return;
        float scaleX = (float) vw / videoW;
        float scaleY = (float) vh / videoH;
        float scale = Math.max(scaleX, scaleY); // center-crop fills rounded square cleanly
        float scaledW = videoW * scale;
        float scaledH = videoH * scale;
        Matrix m = new Matrix();
        m.setScale(scaledW / vw, scaledH / vh, vw * 0.5f, vh * 0.5f);
        canvasView.setTransform(m);
    }

    private void releaseCanvasPlayer() {
        canvasPrepared = false;
        canvasVideoW = 0;
        canvasVideoH = 0;
        Fmp4CanvasPlayer p = canvasPlayer;
        canvasPlayer = null;
        if (p != null) {
            p.stop();
        }
        Surface s = canvasSurface;
        canvasSurface = null;
        if (s != null) {
            try { s.release(); } catch (Throwable ignored) {}
        }
    }

    private void loadLyricsFor(String title, String artist, String album, long durMs, boolean force) {
        curTitle = title == null ? "" : title;
        curArtist = artist == null ? "" : artist;
        liveTitle = curTitle;
        liveArtist = curArtist;
        liveSource = sourceBadge != null && sourceBadge.getText() != null ? sourceBadge.getText().toString() : "Now Playing Hub";
        livePlaying = isSongCurrentlyPlaying();
        liveMvActive = mvMode || mvPreferred;
        curAlbum = album == null ? "" : album;
        curDurMs = durMs;

        final String key = LyricsFetcher.trackKey(curTitle, curArtist);
        final String pref = preferredSource;
        if (!force && key.equals(currentTrackKey) && currentLyrics != null) return;
        currentTrackKey = key;
        currentLyrics = null;
        lastActiveIdx = -2;
        userScrolling = false;

        LyricsFetcher.Result cached = LyricsFetcher.getCached(curTitle, curArtist, pref);
        if (cached != null) {
            applyLyrics(cached);
            return;
        }
        if ("AUTO".equals(pref)) {
            setLyricStatusText("MENCARI LIRIK (10 SUMBER ONLINE)...");
        } else {
            setLyricStatusText("MENCARI LIRIK DI " + pref + "...");
        }
        if (mvPreferred && !curTitle.isEmpty()) {
            startMvLookupFor(curTitle, curArtist, curDurMs);
        }
        lyricsContainer.removeAllViews();
        lineViews.clear();
        if (io.isShutdown()) return;
        final String t = curTitle, a = curArtist, al = curAlbum;
        final long d = curDurMs;
        io.execute(() -> {
            LyricsFetcher.Result res = LyricsFetcher.fetchBlocking(t, a, al, d, pref);
            main.post(() -> {
                if (key.equals(currentTrackKey) && pref.equals(preferredSource)) applyLyrics(res);
            });
        });
    }

    private void applyLyrics(LyricsFetcher.Result res) {
        currentLyrics = res;
        lyricsContainer.removeAllViews();
        lineViews.clear();
        interludeDots = null;
        interludeSlotBeforeIdx = -2;
        interludeShowing = false;
        lastActiveIdx = -2;

        if (res == null || res.isEmpty()) {
            if ("AUTO".equals(preferredSource)) {
                setLyricStatusText("10 SUMBER ONLINE · TIDAK DITEMUKAN");
            } else {
                setLyricStatusText(preferredSource + " · TIDAK DITEMUKAN");
            }
            TextView empty = label("AUTO".equals(preferredSource)
                    ? "Lirik belum tersedia untuk lagu ini."
                    : "Lirik belum tersedia di " + sourceChipLabel(preferredSource) + ". Coba pilih sumber lain.",
                    18f, 500, 0x99FFFFFF);
            lyricsContainer.addView(empty);
            return;
        }
        if (res.instrumental) {
            setLyricStatusText(res.source + " · INSTRUMENTAL");
            TextView inst = label("♪  Lagu Instrumental", 26f, 600, Color.WHITE);
            lyricsContainer.addView(inst);
            return;
        }

        if (res.wordSynced) {
            setLyricStatusText(res.source + " · WORD-BY-WORD");
        } else if (res.synced) {
            setLyricStatusText(res.source + " · LINE-SYNCED");
        } else {
            setLyricStatusText(res.source + " · TEKS POLOS (▼ GULIR)");
        }

        Typeface boldTf = loadSansFont(800);
        Typeface subTf = loadSansFont(500);
        interludeDots = new InterludeDotsView(this);
        interludeDots.setVisibility(View.GONE);
        interludeDots.setAlpha(0f);
        interludeDots.setPivotX(0f);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(64), dp(26));
        dotLp.topMargin = dp(2);
        dotLp.bottomMargin = dp(12);
        interludeDots.setLayoutParams(dotLp);

        for (LyricsFetcher.Line ln : res.lines) {
            AppleMusicLineView lv = new AppleMusicLineView(this, ln, ln.isBackground ? subTf : boldTf, subTf, res.synced);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (ln.isBackground) {
                lp.topMargin = dp(-10);
                lp.bottomMargin = dp(18);
                // Adaptive Suara 2: hidden until its cue window or manual scroll
                lv.setVisibility(View.GONE);
                lv.setAlpha(0f);
            } else {
                lp.bottomMargin = dp(20);
            }
            lyricsContainer.addView(lv, lp);
            lineViews.add(lv);
        }
        // Optional songwriter / composer credits footer (only shown when returned by provider)
        boolean hasSongwriters = res.songwriters != null && !res.songwriters.trim().isEmpty();
        if (hasSongwriters) {
            TextView swView = label("Ditulis oleh: " + res.songwriters.trim(), 11.5f, 500, 0x90FFFFFF);
            swView.setMaxLines(2);
            swView.setEllipsize(android.text.TextUtils.TruncateAt.END);
            swView.setLineSpacing(dp(2), 1.1f);
            LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            swLp.leftMargin = dp(6);
            swLp.rightMargin = dp(16);
            swLp.topMargin = dp(12);
            lyricsContainer.addView(swView, swLp);
        }
        // Subtle Apple Music-style source footer matching reference ("Lirik oleh lrc.red")
        String srcName = (res.source == null || res.source.trim().isEmpty())
                ? "lrc.red" : res.source.trim().toLowerCase(Locale.ROOT);
        TextView credit = label("Lirik oleh " + srcName, 11.5f, 500, 0x80FFFFFF);
        credit.setPaintFlags(credit.getPaintFlags() | Paint.UNDERLINE_TEXT_FLAG);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = dp(6);
        clp.topMargin = dp(hasSongwriters ? 4 : 10);
        lyricsContainer.addView(credit, clp);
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

    private String sourceChipLabel(String key) {
        String k = LyricsFetcher.normalizeSource(key);
        if ("BETTERLYRICS".equals(k)) return "BetterLyrics";
        if ("BINILYRICS".equals(k)) return "BiniLyrics";
        if ("LYRICSPLUS".equals(k)) return "LyricsPlus";
        if ("UNISON".equals(k)) return "Unison";
        if ("LRC.RED".equals(k)) return "lrc.red";
        if ("NETEASE".equals(k)) return "NetEase";
        if ("LRCLIB".equals(k)) return "LRCLIB";
        if ("QQ".equals(k)) return "QQ Music";
        if ("KUGOU".equals(k)) return "KuGou";
        if ("LYRICS.OVH".equals(k)) return "Lyrics.ovh";
        return L("Sumber: Auto", "Source: Auto");
    }

    private void showSourcePicker() {
        int checked = 0;
        for (int i = 0; i < SOURCE_KEYS.length; i++) {
            if (SOURCE_KEYS[i].equals(preferredSource)) {
                checked = i;
                break;
            }
        }
        new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("Pilih Sumber Lirik")
                .setSingleChoiceItems(SOURCE_LABELS, checked, (dialog, which) -> {
                    String next = SOURCE_KEYS[which];
                    dialog.dismiss();
                    if (!next.equals(preferredSource)) {
                        preferredSource = next;
                        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                                .edit().putString(PREF_SOURCE, next).apply();
                        if (sourceBtn != null) {
                            sourceBtn.setText(sourceChipLabel(next));
                            styleHeaderChip(sourceBtn, !"AUTO".equals(next), sourceBtn.isFocused());
                        }
                        if (previewMode) {
                            sourceBadge.setText("APPLE MUSIC STYLE · " + sourceChipLabel(next).toUpperCase(Locale.ROOT));
                        }
                        if (!curTitle.isEmpty()) {
                            loadLyricsFor(curTitle, curArtist, curAlbum, curDurMs, true);
                        }
                    }
                })
                .setNegativeButton("Tutup", null)
                .show();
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

    private void scrollLyricsManually(int deltaPx) {
        if (lyricsScroll == null) return;
        userScrolling = true;
        userScrollUntil = SystemClock.uptimeMillis() + 9000L;
        lyricsScroll.smoothScrollBy(0, deltaPx);
        if (lyricsScrollBar != null) lyricsScrollBar.revealManual();
        updateSyncNowButton(true);
    }

    private void resumeLyricSync() {
        userScrolling = false;
        userScrollUntil = 0L;
        wasUserScrolling = false;
        updateSyncNowButton(false);
        if (syncNowBtn != null && syncNowBtn.isFocused() && sourceBtn != null) {
            sourceBtn.requestFocus();
        }
        if (currentLyrics != null && currentLyrics.synced && !lineViews.isEmpty()) {
            int idx = Math.max(0, lastActiveIdx);
            for (int i = 0; i < lineViews.size(); i++) {
                LyricsFetcher.Line ln = currentLyrics.lines.get(i);
                AppleMusicLineView lv = lineViews.get(i);
                if (ln.isBackground) {
                    lv.setCollapseToGone();
                } else {
                    lv.setTargetState(i == lastActiveIdx, i - lastActiveIdx, false, false);
                }
            }
            lastActiveIdx = -2; // force immediate re-sync of overlapping Suara 1 + Suara 2
            smoothScrollToLine(idx);
        }
    }

    private void updateSyncNowButton(boolean show) {
        if (syncNowBtn == null) return;
        if (show) {
            if (!syncBtnShown || syncNowBtn.getVisibility() != View.VISIBLE || syncNowBtn.getAlpha() < 0.99f) {
                syncBtnShown = true;
                syncNowBtn.animate().cancel();
                syncNowBtn.setVisibility(View.VISIBLE);
                syncNowBtn.animate().alpha(1f).translationY(0f).setDuration(200L)
                        .setInterpolator(new PathInterpolator(0.22f, 1f, 0.36f, 1f)).start();
            }
        } else {
            // Never auto-hide the button while the user is focused on it!
            if (syncNowBtn.isFocused()) return;
            if (syncBtnShown) {
                syncBtnShown = false;
                syncNowBtn.animate().cancel();
                syncNowBtn.animate().alpha(0f).translationY(dp(8)).setDuration(180L)
                        .withEndAction(() -> {
                            if (!syncBtnShown && syncNowBtn != null) {
                                syncNowBtn.setVisibility(View.GONE);
                            }
                        }).start();
            }
        }
    }

    private void applyViewportEdgeFade() {
        if (lyricsScroll == null || lineViews.isEmpty()) return;
        int vh = lyricsScroll.getHeight();
        int sy = lyricsScroll.getScrollY();
        if (vh <= 0) return;
        float topFade = dp(52);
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
            lastActiveIdx = -2;
            forceMvSeek(target);
            updatePlaybackSync();
        } catch (Throwable t) {
            Toast.makeText(this, "Aplikasi pemutar tidak mendukung geser waktu", Toast.LENGTH_SHORT).show();
        }
    }

    /** Exact closed-form spring solver ported from binimum/am-lyrics LyricMotion.ts. */
    private static float sampleSpring(float position, float velocity, float time, float frequency, float damping) {
        if (time <= 0f) return position;
        float diff = frequency * frequency - damping * damping;
        if (Math.abs(diff) < 1e-6f) {
            float decay = (float) Math.exp(-damping * time);
            float c2 = velocity + damping * position;
            return decay * (position + c2 * time);
        }
        if (diff < 0f) {
            float root = (float) Math.sqrt(-diff);
            float r1 = -damping + root;
            float r2 = -damping - root;
            float denom = r2 - r1;
            float a = (r2 * position - velocity) / denom;
            float b = (velocity - r1 * position) / denom;
            return a * (float) Math.exp(r1 * time) + b * (float) Math.exp(r2 * time);
        }
        float omega = (float) Math.sqrt(diff);
        float decay = (float) Math.exp(-damping * time);
        return decay * (position * (float) Math.cos(omega * time)
                + ((velocity + damping * position) / omega) * (float) Math.sin(omega * time));
    }

    private void smoothScrollToLine(int idx) {
        if (idx < 0 || idx >= lineViews.size()) return;
        final View target = lineViews.get(idx);
        lyricsScroll.post(() -> {
            int scrollH = lyricsScroll.getHeight();
            if (scrollH <= 0) return;
            // Apple Music focal zone matching reference: ~21% from top (past line peeks gently above)
            int wantY = Math.max(0, target.getTop() - Math.round(scrollH * 0.21f));
            int curY = lyricsScroll.getScrollY();
            if (Math.abs(wantY - curY) < dp(3)) return;
            if (scrollAnim != null) scrollAnim.cancel();
            // getSbsLineSpringParams from am-lyrics: response ~0.64s, dampingRatio ~0.88
            final float freq = (float) (2.0 * Math.PI / 0.64);
            final float damp = 0.88f * freq;
            scrollAnim = ValueAnimator.ofFloat(0f, 1f);
            scrollAnim.setDuration(720L);
            scrollAnim.setInterpolator(new android.view.animation.LinearInterpolator());
            scrollAnim.addUpdateListener(a -> {
                float t = (Float) a.getAnimatedValue() * 0.72f;
                float prog = 1f - sampleSpring(1f, 0f, t, freq, damp);
                lyricsScroll.scrollTo(0, curY + Math.round((wantY - curY) * prog));
            });
            scrollAnim.start();
        });
    }

    /** binimum/am-lyrics staggered spring cascade (smooth GPU translationY, zero snap!). */
    private void triggerWaveCascade(int newIdx, int oldIdx) {
        if (oldIdx < -1 || newIdx == oldIdx || lineViews.isEmpty()) return;
        float dir = newIdx > oldIdx ? 1f : -1f;
        final float freq = (float) (2.0 * Math.PI / 0.56);
        final float damp = 0.80f * freq;
        android.animation.TimeInterpolator springInterp = f ->
                Math.max(-0.10f, Math.min(1.10f, 1f - sampleSpring(1f, 0f, f * 0.64f, freq, damp)));
        int lo = Math.max(0, newIdx - 4);
        int hi = Math.min(lineViews.size() - 1, newIdx + 6);
        for (int i = lo; i <= hi; i++) {
            View lv = lineViews.get(i);
            int dist = Math.abs(i - newIdx);
            long delay = Math.min(145L, dist * 24L);
            float startShift = dir * dp(Math.max(5f, 16f - dist * 1.4f));
            lv.animate().cancel();
            lv.setTranslationY(lv.getTranslationY() + startShift);
            lv.animate()
                    .translationY(0f)
                    .setStartDelay(delay)
                    .setDuration(620L)
                    .setInterpolator(springInterp)
                    .start();
        }
    }

    private void positionInterludeDots(int beforeLineIdx, boolean show, float gapProg) {
        if (interludeDots == null || lyricsContainer == null) return;
        if (show) {
            int clamped = Math.max(0, Math.min(lineViews.size(), beforeLineIdx));
            if (interludeSlotBeforeIdx != clamped || interludeDots.getParent() == null) {
                interludeSlotBeforeIdx = clamped;
                if (interludeDots.getParent() != null) {
                    lyricsContainer.removeView(interludeDots);
                }
                int insertAt = clamped < lineViews.size()
                        ? lyricsContainer.indexOfChild(lineViews.get(clamped))
                        : lyricsContainer.getChildCount();
                if (insertAt < 0) insertAt = 0;
                lyricsContainer.addView(interludeDots, insertAt);
            }
            if (!interludeShowing) {
                interludeShowing = true;
                interludeDots.setVisibility(View.VISIBLE);
                interludeDots.animate().cancel();
                interludeDots.setAlpha(0f);
                interludeDots.setScaleX(0.65f);
                interludeDots.setScaleY(0.65f);
                interludeDots.animate()
                        .alpha(1f).scaleX(1f).scaleY(1f)
                        .setDuration(320L)
                        .setInterpolator(new PathInterpolator(0.22f, 1f, 0.36f, 1f))
                        .start();
            }
            interludeDots.setProgress(gapProg);
        } else if (interludeShowing) {
            interludeShowing = false;
            interludeDots.animate().cancel();
            interludeDots.animate()
                    .alpha(0f).scaleX(0.6f).scaleY(0.6f)
                    .setDuration(220L)
                    .withEndAction(() -> {
                        if (!interludeShowing && interludeDots != null) {
                            interludeDots.setVisibility(View.GONE);
                        }
                    }).start();
        }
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

        if (mvMode && mvReady && mvWebView != null) {
            syncMvWithSong(pos, isSongCurrentlyPlaying());
        }

        if (currentLyrics != null && currentLyrics.synced && !lineViews.isEmpty()) {
            boolean syncFocused = syncNowBtn != null && syncNowBtn.isFocused();
            if (syncFocused) {
                userScrolling = true;
                userScrollUntil = SystemClock.uptimeMillis() + 9000L;
            }
            boolean scrollingNow = syncFocused || (userScrolling && SystemClock.uptimeMillis() <= userScrollUntil);
            // Always anchor focus, blur depth, wave cascade & scroll strictly on LEAD vocals (Suara 1)!
            int idx = currentLyrics.activeLeadIndexAt(pos);
            int nextLeadIdx = currentLyrics.nextLeadIndexAfter(idx);
            boolean scrollModeChanged = (scrollingNow != wasUserScrolling);
            wasUserScrolling = scrollingNow;
            updateSyncNowButton(scrollingNow);
            if (idx != lastActiveIdx || scrollModeChanged) {
                int prevIdx = lastActiveIdx;
                lastActiveIdx = idx;
                for (int i = 0; i < lineViews.size(); i++) {
                    LyricsFetcher.Line ln = currentLyrics.lines.get(i);
                    AppleMusicLineView lv = lineViews.get(i);
                    if (ln.isBackground) {
                        boolean bgActive = pos >= ln.timeMs - 260L && pos <= ln.endMs + 420L;
                        updateBgVocalVisibility(lv, bgActive || scrollingNow, bgActive, i - idx, scrollingNow);
                    } else {
                        boolean preActive = (i == nextLeadIdx) && !scrollingNow
                                && pos >= ln.timeMs - 380L && pos < ln.timeMs + 140L;
                        lv.setTargetState(i == idx, i - idx, scrollingNow, preActive);
                    }
                }
                if (idx >= 0 && !scrollingNow) {
                    userScrolling = false;
                    if (prevIdx != idx) {
                        triggerWaveCascade(idx, prevIdx);
                        smoothScrollToLine(idx);
                    }
                }
            }
            // Adaptive Suara 2 (runs cleanly alongside Suara 1 without hijacking focus/scroll!) & pre-active lead-in
            for (int i = 0; i < lineViews.size(); i++) {
                LyricsFetcher.Line ln = currentLyrics.lines.get(i);
                AppleMusicLineView lv = lineViews.get(i);
                if (ln.isBackground) {
                    boolean bgActive = pos >= ln.timeMs - 260L && pos <= ln.endMs + 420L;
                    updateBgVocalVisibility(lv, bgActive || scrollingNow, bgActive, i - idx, scrollingNow);
                } else if (i == nextLeadIdx && !scrollingNow) {
                    boolean preActive = pos >= ln.timeMs - 380L && pos < ln.timeMs + 140L;
                    if (lv.isCurrentlyPreActive() != preActive) {
                        lv.setTargetState(false, 1, false, preActive);
                    }
                }
            }
            // Update active line liquid sweep + smooth single-source-of-truth alpha for all visible lines
            for (int i = 0; i < lineViews.size(); i++) {
                AppleMusicLineView lv = lineViews.get(i);
                lv.tick(pos);
                if (lv.shouldCollapseNow() && lv.getVisibility() != View.GONE) {
                    lv.setVisibility(View.GONE);
                }
            }

            // Show am-lyrics 3-dot interlude wave inline right above the upcoming LEAD lyric line
            boolean inGap = false;
            float gapProg = 0f;
            long gapDurMs = 5000L;
            int beforeIdx = 0;
            if (idx < 0 && nextLeadIdx >= 0) {
                long firstStart = currentLyrics.lines.get(nextLeadIdx).timeMs;
                if (firstStart > 2200L && pos < firstStart - 250L) {
                    inGap = true;
                    beforeIdx = nextLeadIdx;
                    gapDurMs = firstStart;
                    gapProg = Math.max(0f, Math.min(1f, pos / (float) firstStart));
                }
            } else if (idx >= 0 && nextLeadIdx >= 0) {
                LyricsFetcher.Line curL = currentLyrics.lines.get(idx);
                LyricsFetcher.Line nxtL = currentLyrics.lines.get(nextLeadIdx);
                long gap = nxtL.timeMs - curL.endMs;
                if (gap > 3500L && pos > curL.endMs + 400L && pos < nxtL.timeMs - 250L) {
                    inGap = true;
                    beforeIdx = nextLeadIdx;
                    gapDurMs = gap;
                    gapProg = Math.max(0f, Math.min(1f, (pos - curL.endMs) / (float) gap));
                }
            }
            if (interludeDots != null) interludeDots.setGapDurationMs(gapDurMs);
            positionInterludeDots(beforeIdx, inGap, gapProg);
            applyViewportEdgeFade();
        }
    }

    private void updateBgVocalVisibility(AppleMusicLineView lv, boolean show,
                                         boolean isActive, int signedDist, boolean scrollingNow) {
        if (show) {
            if (lv.getVisibility() != View.VISIBLE) {
                lv.setVisibility(View.VISIBLE);
                lv.resetFadeIn();
            }
            lv.setTargetState(isActive, signedDist, scrollingNow, false);
        } else if (lv.getVisibility() == View.VISIBLE) {
            lv.setCollapseToGone();
        }
    }

    private static boolean isRtlText(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            byte dir = Character.getDirectionality(cp);
            if (dir == Character.DIRECTIONALITY_RIGHT_TO_LEFT
                    || dir == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC) {
                return true;
            }
            if (dir == Character.DIRECTIONALITY_LEFT_TO_RIGHT) {
                return false;
            }
            i += Character.charCount(cp);
        }
        return false;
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

    private void setLyricStatusText(String text) {
        lastLyricStatus = text == null ? "" : text;
        if (!mvMode && statusLabel != null) {
            statusLabel.setText(lastLyricStatus);
        }
    }

    private long currentSongPositionMs() {
        if (activeController != null) {
            PlaybackState st = activeController.getPlaybackState();
            MediaMetadata md = activeController.getMetadata();
            if (st != null) {
                long dur = md != null ? md.getLong(MediaMetadata.METADATA_KEY_DURATION) : 0L;
                return computeCurrentPositionMs(st, dur);
            }
        } else if (previewMode && previewStartElapsed >= 0L) {
            return Math.max(0L, SystemClock.elapsedRealtime() - previewStartElapsed);
        }
        return 0L;
    }

    private boolean isSongCurrentlyPlaying() {
        boolean pl;
        if (activeController != null) {
            PlaybackState st = activeController.getPlaybackState();
            pl = st != null && st.getState() == PlaybackState.STATE_PLAYING;
        } else {
            pl = previewMode;
        }
        livePlaying = pl;
        liveMvActive = mvMode || mvPreferred;
        return pl;
    }

    /**
     * Toggles inline Music Video mode inside Now Playing Hub's right stage.
     * Uses a lazy, zero-disk-cache WebView YouTube IFrame player synced directly to the active
     * song timestamp (muted so Spotify / YT Music audio stays untouched). WebView is created
     * ONLY while MV mode is open and fully destroyed on exit/pause to protect 2 GB STB RAM.
     */
    private void toggleMusicVideoMode() {
        if (!mvPreferred) {
            String t = curTitle == null ? "" : curTitle.trim();
            if (t.isEmpty()) {
                Toast.makeText(this, "Tidak ada lagu yang sedang diputar", Toast.LENGTH_SHORT).show();
                return;
            }
            mvPreferred = true;
            enterMusicVideoVisual();
            startMvLookupFor(curTitle, curArtist, curDurMs);
        } else {
            mvPreferred = false;
            exitMusicVideoMode();
        }
    }

    private void enterMusicVideoVisual() {
        mvMode = true;
        if (videoBtn != null) {
            videoBtn.setText(L("Lihat Lirik", "Show Lyrics"));
            styleHeaderChip(videoBtn, true, videoBtn.isFocused());
        }
        if (mvOpenExtBtn != null) {
            mvOpenExtBtn.setVisibility(View.VISIBLE);
        }
        // Pause album art Canvas decoder to keep GPU/RAM headroom for WebView MV
        if (canvasPlayer != null) {
            Log.i("TvHomeCanvas", "Canvas paused/released while MV mode is active");
        }
        releaseCanvasPlayer();
        if (canvasView != null) {
            canvasView.animate().cancel();
            canvasView.setAlpha(0f);
            canvasView.setVisibility(View.GONE);
        }
        if (syncNowBtn != null) {
            syncBtnShown = false;
            syncNowBtn.setVisibility(View.GONE);
        }
        if (lyricsScroll != null) {
            lyricsScroll.animate().cancel();
            lyricsScroll.animate().alpha(0f).setDuration(120L)
                    .withEndAction(() -> {
                        if (mvMode && lyricsScroll != null) lyricsScroll.setVisibility(View.GONE);
                    }).start();
        }
        if (mvStage != null) {
            mvStage.animate().cancel();
            mvStage.setVisibility(View.VISIBLE);
            mvStage.animate().alpha(1f).setDuration(140L).start();
        }
    }

    private void showLyricsTemporarilyForNoMv() {
        mvMode = false;
        videoLookupBusy = false;
        activeMvVideoId = "";
        mvCandidates.clear();
        mvCandidateIdx = 0;
        main.removeCallbacks(mvLoadTimeout);
        stopMvPlayer();
        // Keep mvPreferred = true and button highlighted so next track with MV auto-resumes MV!
        if (videoBtn != null) {
            videoBtn.setText(L("Lihat Lirik", "Show Lyrics"));
            styleHeaderChip(videoBtn, true, videoBtn.isFocused());
        }
        if (mvOpenExtBtn != null) {
            if (mvOpenExtBtn.isFocused() && videoBtn != null) videoBtn.requestFocus();
            mvOpenExtBtn.setVisibility(View.GONE);
        }
        if (mvStage != null) {
            mvStage.animate().cancel();
            mvStage.animate().alpha(0f).setDuration(140L)
                    .withEndAction(() -> {
                        if (!mvMode && mvStage != null) mvStage.setVisibility(View.GONE);
                    }).start();
        }
        if (lyricsScroll != null) {
            lyricsScroll.animate().cancel();
            lyricsScroll.setVisibility(View.VISIBLE);
            lyricsScroll.animate().alpha(1f).setDuration(180L).start();
        }
        if (statusLabel != null) {
            statusLabel.setText(lastLyricStatus);
        }
        restoreCanvasAfterMv();
    }

    private void restoreCanvasAfterMv() {
        if (isMemorySafeForCanvas() && canvasView != null && canvasPlayer == null) {
            if (pendingCanvasUrl != null && !pendingCanvasUrl.isEmpty()) {
                Log.i("TvHomeCanvas", "Canvas resumed after MV exit");
                canvasView.setAlpha(0f);
                canvasView.setVisibility(View.VISIBLE);
                if (canvasView.isAvailable()) {
                    startCanvasPlayback(canvasView.getSurfaceTexture(), pendingCanvasUrl);
                }
            } else if (!curTitle.isEmpty()) {
                Log.i("TvHomeCanvas", "Canvas re-fetching after song changed during MV");
                currentCanvasKey = "";
                loadCanvasFor(curTitle, curArtist, curAlbum);
            }
        }
    }

    private void exitMusicVideoMode() {
        mvMode = false;
        videoLookupBusy = false;
        currentMvTrackKey = "";
        activeMvVideoId = "";
        mvCandidates.clear();
        mvCandidateIdx = 0;
        main.removeCallbacks(mvLoadTimeout);
        stopMvPlayer();
        if (videoBtn != null) {
            videoBtn.setText(L("Video MV", "Music Video"));
            videoBtn.setAlpha(1f);
            styleHeaderChip(videoBtn, false, videoBtn.isFocused());
        }
        if (mvOpenExtBtn != null) {
            if (mvOpenExtBtn.isFocused() && videoBtn != null) videoBtn.requestFocus();
            mvOpenExtBtn.setVisibility(View.GONE);
        }
        if (mvStage != null) {
            mvStage.animate().cancel();
            mvStage.animate().alpha(0f).setDuration(140L)
                    .withEndAction(() -> {
                        if (!mvMode && mvStage != null) mvStage.setVisibility(View.GONE);
                    }).start();
        }
        if (lyricsScroll != null) {
            lyricsScroll.animate().cancel();
            lyricsScroll.setVisibility(View.VISIBLE);
            lyricsScroll.animate().alpha(1f).setDuration(180L).start();
        }
        if (statusLabel != null) {
            statusLabel.setText(lastLyricStatus);
        }
        restoreCanvasAfterMv();
    }

    private void startMvLookupFor(String title, String artist, long durMs) {
        String t = title == null ? "" : title.trim();
        String a = artist == null ? "" : artist.trim();
        if (t.isEmpty()) return;
        String key = LyricsFetcher.trackKey(t, a);
        if (key.equals(currentMvTrackKey) && (mvWebView != null || videoLookupBusy)) return;
        currentMvTrackKey = key;
        activeMvVideoId = "";
        mvCandidates.clear();
        mvCandidateIdx = 0;
        activeMvQuery = (a.isEmpty() ? t : (a + " " + t)) + " official music video";
        stopMvPlayer();

        if (statusLabel != null && mvMode) {
            statusLabel.setText("MENCARI VIDEO MUSIK...");
        }
        if (mvStatusLabel != null && mvMode) {
            mvStatusLabel.setText("Mencari video musik...");
            mvStatusLabel.setVisibility(View.VISIBLE);
            mvStatusLabel.bringToFront();
        }
        if (mvIo.isShutdown()) return;
        videoLookupBusy = true;
        final String query = activeMvQuery;
        mvIo.execute(() -> {
            List<String> ranked = resolveRankedYouTubeIds(t, a, durMs);
            main.post(() -> {
                if (!mvPreferred || !key.equals(currentMvTrackKey) || isFinishing() || isDestroyed()) {
                    return;
                }
                videoLookupBusy = false;
                if (ranked.isEmpty()) {
                    Toast.makeText(this, "Lagu ini belum ada MV — menampilkan lirik sementara", Toast.LENGTH_SHORT).show();
                    showLyricsTemporarilyForNoMv();
                    return;
                }
                if (!mvMode) {
                    enterMusicVideoVisual();
                }
                mvCandidates.clear();
                mvCandidates.addAll(ranked);
                mvCandidateIdx = 0;
                activeMvVideoId = mvCandidates.get(0);
                loadMvInWebView(activeMvVideoId, currentSongPositionMs());
            });
        });
    }

    private final class MvJsBridge {
        @android.webkit.JavascriptInterface
        public void onPlayerReady() {
            main.post(() -> {
                if (!mvMode || mvWebView == null) return;
                mvReady = true;
                if (statusLabel != null) statusLabel.setText("MV INLINE · SINKRON LAGU");
                syncMvWithSong(currentSongPositionMs(), isSongCurrentlyPlaying());
            });
        }

        @android.webkit.JavascriptInterface
        public void onState(int state) {
            main.post(() -> {
                if (!mvMode) return;
                if (state == 1) { // PLAYING
                    mvReady = true;
                    main.removeCallbacks(mvLoadTimeout);
                    if (mvStatusLabel != null) mvStatusLabel.setVisibility(View.GONE);
                    if (mvWebView != null && mvWebView.getAlpha() < 1f) {
                        mvWebView.animate().alpha(1f).setDuration(180L).start();
                    }
                    if (statusLabel != null) statusLabel.setText("MV INLINE · SINKRON LAGU");
                    if (!mvInitialAligned && mvWebView != null) {
                        mvInitialAligned = true;
                        // Immediate lip-sync lock compensating initial iframe buffer latency
                        double target = Math.max(0.0, currentSongPositionMs() / 1000.0);
                        double proj = mvReportedAtMs > 0L
                                ? (mvReportedSec + (SystemClock.elapsedRealtime() - mvReportedAtMs) / 1000.0)
                                : target;
                        if (Math.abs(target - proj) > 0.45) {
                            mvLastSeekAtMs = SystemClock.elapsedRealtime();
                            try {
                                mvWebView.evaluateJavascript(String.format(Locale.US,
                                        "if(window.mvSync)mvSync(%.2f,%s,true,1.0);",
                                        target + 0.30, isSongCurrentlyPlaying() ? "true" : "false"), null);
                            } catch (Throwable ignored) {}
                        }
                    }
                } else if (state == 3) { // BUFFERING
                    if (statusLabel != null) statusLabel.setText("MV · MEMUAT VIDEO...");
                }
            });
        }

        @android.webkit.JavascriptInterface
        public void onTime(double sec) {
            mvReportedSec = sec;
            mvReportedAtMs = SystemClock.elapsedRealtime();
        }

        @android.webkit.JavascriptInterface
        public void onError(int code) {
            main.post(() -> {
                if (!mvMode || isFinishing() || isDestroyed()) return;
                Log.w("TvHomeMv", "YouTube iframe error=" + code + " vid=" + activeMvVideoId);
                // Auto-try next ranked candidate when embed is restricted (101/150/152/153) or removed (100)
                if (mvCandidateIdx + 1 < mvCandidates.size()) {
                    mvCandidateIdx++;
                    activeMvVideoId = mvCandidates.get(mvCandidateIdx);
                    if (mvStatusLabel != null) {
                        mvStatusLabel.setText("Mencoba versi video lain...");
                        mvStatusLabel.setVisibility(View.VISIBLE);
                        mvStatusLabel.bringToFront();
                    }
                    loadMvInWebView(activeMvVideoId, currentSongPositionMs());
                } else {
                    stopMvPlayer();
                    if (statusLabel != null) statusLabel.setText("MV EMBED DIBATASI (" + code + ")");
                    if (mvStatusLabel != null) {
                        mvStatusLabel.setText("Video ini membatasi pemutaran embed (kode " + code + ").\nTekan 'Buka penuh' untuk TizenTube / YouTube TV.");
                        mvStatusLabel.setVisibility(View.VISIBLE);
                        mvStatusLabel.bringToFront();
                    }
                }
            });
        }
    }

    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    private void loadMvInWebView(String videoId, long startPosMs) {
        stopMvPlayer();
        if (mvStage == null || videoId == null || videoId.isEmpty() || !mvMode) return;
        int startSec = Math.max(0, (int) (startPosMs / 1000L));
        mvReady = false;
        mvCurrentRate = 1.0;
        mvInitialAligned = false;
        mvLastPlaying = isSongCurrentlyPlaying();
        mvReportedSec = startSec;
        mvReportedAtMs = SystemClock.elapsedRealtime();
        mvLastSeekAtMs = 0L;
        mvLastSyncPushMs = 0L;

        if (statusLabel != null) statusLabel.setText("MV · MEMUAT VIDEO...");
        if (mvStatusLabel != null) {
            mvStatusLabel.setText("Memuat video musik...");
            mvStatusLabel.setVisibility(View.VISIBLE);
            mvStatusLabel.bringToFront();
        }

        try {
            android.webkit.WebView wv = new android.webkit.WebView(this);
            wv.setBackgroundColor(Color.BLACK);
            wv.setAlpha(0f); // Reveal smoothly ONLY after PLAYING starts (eliminates cold-start flicker!)
            wv.setFocusable(false);
            wv.setFocusableInTouchMode(false);
            wv.setVerticalScrollBarEnabled(false);
            wv.setHorizontalScrollBarEnabled(false);
            wv.setOverScrollMode(View.OVER_SCROLL_NEVER);
            wv.setLayerType(View.LAYER_TYPE_HARDWARE, null);

            android.webkit.WebSettings ws = wv.getSettings();
            ws.setJavaScriptEnabled(true);
            ws.setMediaPlaybackRequiresUserGesture(false);
            ws.setDomStorageEnabled(true);
            ws.setDatabaseEnabled(false);
            ws.setGeolocationEnabled(false);
            ws.setAllowFileAccess(false);
            ws.setAllowContentAccess(false);
            ws.setSaveFormData(false);
            ws.setOffscreenPreRaster(false);
            ws.setCacheMode(android.webkit.WebSettings.LOAD_NO_CACHE);
            ws.setLoadWithOverviewMode(true);
            ws.setUseWideViewPort(true);
            ws.setMixedContentMode(android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW);

            wv.setWebChromeClient(new android.webkit.WebChromeClient());
            wv.setWebViewClient(new android.webkit.WebViewClient() {
                @Override
                public boolean shouldOverrideUrlLoading(android.webkit.WebView view, android.webkit.WebResourceRequest request) {
                    String host = request.getUrl() != null ? request.getUrl().getHost() : "";
                    return host == null || !(host.contains("youtube") || host.contains("googlevideo") || host.contains("ytimg") || host.contains("gstatic"));
                }
            });
            wv.addJavascriptInterface(new MvJsBridge(), "AndroidMv");

            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            mvStage.addView(wv, 0, lp);
            if (mvStatusLabel != null) mvStatusLabel.bringToFront();
            mvWebView = wv;

            String safeId = videoId.replaceAll("[^A-Za-z0-9_-]", "");
            String html = "<!DOCTYPE html><html><head>"
                    + "<meta name='viewport' content='width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no'>"
                    + "<meta name='referrer' content='strict-origin-when-cross-origin'>"
                    + "<style>html,body{margin:0;padding:0;width:100%;height:100%;background:#000;overflow:hidden;}#p{width:100%;height:100%;transform:scale(1.04);transform-origin:center center;}</style>"
                    + "</head><body><div id='p'></div>"
                    + "<script src='https://www.youtube.com/iframe_api'></script>"
                    + "<script>"
                    + "var p=null,wantPlay=" + (mvLastPlaying ? "true" : "false") + ";"
                    + "function onYouTubeIframeAPIReady(){"
                    + "  p=new YT.Player('p',{videoId:'" + safeId + "',width:'100%',height:'100%',"
                    + "  host:'https://www.youtube-nocookie.com',"
                    + "  playerVars:{autoplay:" + (mvLastPlaying ? 1 : 0) + ",mute:1,controls:0,rel:0,modestbranding:1,iv_load_policy:3,fs:0,disablekb:1,playsinline:1,start:" + startSec + ",origin:'https://www.youtube-nocookie.com'},"
                    + "  events:{"
                    + "    onReady:function(e){try{e.target.mute();e.target.setVolume(0);if(!wantPlay)e.target.pauseVideo();}catch(_){} AndroidMv.onPlayerReady();},"
                    + "    onStateChange:function(e){try{AndroidMv.onState(e.data);}catch(_){}},"
                    + "    onError:function(e){try{AndroidMv.onError(e.data);}catch(_){}}"
                    + "  }});"
                    + "  setInterval(function(){try{if(p&&p.getCurrentTime){AndroidMv.onTime(p.getCurrentTime());}}catch(_){}},250);"
                    + "}"
                    + "function mvSync(sec,play,forceSeek,rate){wantPlay=play;if(!p||!p.seekTo)return;try{p.mute();if(rate&&p.setPlaybackRate&&p.getPlaybackRate&&p.getPlaybackRate()!=rate){p.setPlaybackRate(rate);}var cur=p.getCurrentTime?p.getCurrentTime():sec;if(forceSeek||Math.abs(cur-sec)>0.80){p.seekTo(sec,true);}if(play){if(p.getPlayerState&&p.getPlayerState()!=1&&p.getPlayerState()!=3)p.playVideo();}else{if(p.getPlayerState&&p.getPlayerState()==1)p.pauseVideo();}}catch(_){}}"
                    + "</script></body></html>";

            main.removeCallbacks(mvLoadTimeout);
            main.postDelayed(mvLoadTimeout, 12_000L);
            wv.loadDataWithBaseURL("https://www.youtube-nocookie.com", html, "text/html", "UTF-8", null);
        } catch (Throwable t) {
            Log.w("TvHomeMv", "WebView MV init failed: " + t.getMessage());
            stopMvPlayer();
            if (mvStatusLabel != null) {
                mvStatusLabel.setText("WebView tidak tersedia di TV ini.\nTekan 'Buka penuh' untuk TizenTube / YouTube TV.");
                mvStatusLabel.setVisibility(View.VISIBLE);
            }
        }
    }

    private void syncMvWithSong(long posMs, boolean playing) {
        android.webkit.WebView wv = mvWebView;
        if (wv == null || !mvReady) return;
        long now = SystemClock.elapsedRealtime();
        boolean playChanged = (playing != mvLastPlaying);
        double songSec = Math.max(0.0, posMs / 1000.0);

        // Project true live video time forward from last 250ms sample to eliminate JS-bridge staleness!
        double projVideoSec = songSec;
        boolean hasSample = mvReportedAtMs > 0L && mvReportedSec >= 0.0;
        if (hasSample) {
            double dt = playing ? Math.min(1.5, Math.max(0.0, (now - mvReportedAtMs) / 1000.0)) : 0.0;
            projVideoSec = mvReportedSec + dt * mvCurrentRate;
        }
        // Positive errSec = video is BEHIND music (lips move late); negative = video is AHEAD
        double errSec = songSec - projVideoSec;
        boolean hardSeek = hasSample && Math.abs(errSec) > 0.78 && (now - mvLastSeekAtMs) > 2200L;

        // BitChord-style subtle playbackRate nudging to lock lip-sync smoothly without jarring seeks!
        double wantRate = 1.0;
        if (playing && hasSample && !hardSeek) {
            if (errSec > 0.22) wantRate = 1.25;
            else if (errSec < -0.22) wantRate = 0.75;
            else if (Math.abs(errSec) < 0.08) wantRate = 1.0;
            else wantRate = mvCurrentRate; // hysteresis prevents oscillating 1.0<->1.25
        }
        boolean rateChanged = Math.abs(wantRate - mvCurrentRate) > 0.01;
        if (!playChanged && !hardSeek && !rateChanged && (now - mvLastSyncPushMs) < 900L) return;

        mvLastPlaying = playing;
        mvLastSyncPushMs = now;
        mvCurrentRate = hardSeek ? 1.0 : wantRate;
        // Aim +0.30s ahead on hard seek to absorb YouTube iframe decode/buffer landing latency
        double targetSec = hardSeek ? (songSec + 0.30) : songSec;
        if (hardSeek) {
            mvLastSeekAtMs = now;
            mvReportedSec = targetSec;
            mvReportedAtMs = now;
        }
        String js = String.format(Locale.US, "if(window.mvSync)mvSync(%.2f,%s,%s,%.2f);",
                targetSec, playing ? "true" : "false", hardSeek ? "true" : "false", mvCurrentRate);
        try {
            wv.evaluateJavascript(js, null);
        } catch (Throwable ignored) {}
    }

    private void forceMvSeek(long targetMs) {
        android.webkit.WebView wv = mvWebView;
        if (wv == null || !mvReady) return;
        double sec = Math.max(0.0, targetMs / 1000.0) + 0.28;
        mvLastSeekAtMs = SystemClock.elapsedRealtime();
        mvCurrentRate = 1.0;
        mvReportedSec = sec;
        mvReportedAtMs = mvLastSeekAtMs;
        String js = String.format(Locale.US, "if(window.mvSync)mvSync(%.2f,%s,true,1.0);",
                sec, isSongCurrentlyPlaying() ? "true" : "false");
        try {
            wv.evaluateJavascript(js, null);
        } catch (Throwable ignored) {}
    }

    private void stopMvPlayer() {
        main.removeCallbacks(mvLoadTimeout);
        mvReady = false;
        mvReportedSec = -1.0;
        mvReportedAtMs = 0L;
        android.webkit.WebView wv = mvWebView;
        mvWebView = null;
        if (wv != null) {
            try {
                wv.stopLoading();
                wv.onPause();
                wv.loadUrl("about:blank");
                wv.clearCache(true);
                wv.clearHistory();
                wv.clearFormData();
                wv.removeJavascriptInterface("AndroidMv");
                if (mvStage != null) mvStage.removeView(wv);
                wv.destroy();
            } catch (Throwable ignored) {}
        }
    }

    private List<String> resolveRankedYouTubeIds(String songTitle, String songArtist, long targetDurMs) {
        String query = (songArtist.isEmpty() ? songTitle : (songArtist + " " + songTitle)) + " official music video";
        String[] titleTokens = songTitle.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9\\s]", " ").trim().split("\\s+");
        String artistLow = songArtist.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9\\s]", " ").trim();
        List<String> out = new ArrayList<>();
        java.net.HttpURLConnection conn = null;
        try {
            java.net.URL url = new java.net.URL("https://www.youtube.com/youtubei/v1/search?prettyPrint=false");
            conn = (java.net.HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(5500);
            conn.setReadTimeout(6500);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            conn.setRequestProperty("User-Agent", "Mozilla/5.0");
            org.json.JSONObject client = new org.json.JSONObject()
                    .put("clientName", "WEB")
                    .put("clientVersion", "2.20241201.00.00")
                    .put("hl", "id")
                    .put("gl", "ID");
            org.json.JSONObject body = new org.json.JSONObject()
                    .put("context", new org.json.JSONObject().put("client", client))
                    .put("query", query);
            byte[] payload = body.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            try (java.io.OutputStream os = conn.getOutputStream()) {
                os.write(payload);
            }
            if (conn.getResponseCode() != 200) return out;
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(65536);
            byte[] buf = new byte[16384];
            int totalRead = 0;
            try (java.io.InputStream is = conn.getInputStream()) {
                int n;
                while ((n = is.read(buf)) > 0 && totalRead < 262144) {
                    totalRead += n;
                    bos.write(buf, 0, n);
                }
            }
            String raw = bos.toString("UTF-8");
            java.util.regex.Pattern vrPat = java.util.regex.Pattern.compile(
                    "\"videoRenderer\":\\{\"videoId\":\"([A-Za-z0-9_-]{11})\".*?\"title\":\\{\"runs\":\\[\\{\"text\":\"([^\"]+)\"");
            java.util.regex.Matcher m = vrPat.matcher(raw);
            List<String[]> scored = new ArrayList<>();
            int checked = 0;
            while (m.find() && checked < 14) {
                checked++;
                String vid = m.group(1);
                String vTitle = m.group(2).toLowerCase(Locale.ROOT);
                String vNorm = " " + vTitle.replaceAll("[^a-z0-9\\s]", " ") + " ";

                // Strict title, artist, MV-tag, and duration matching (falls back to Lyrics if no real MV exists)
                int totalTok = 0, matchedTok = 0;
                for (String tk : titleTokens) {
                    if (tk.length() < 2) continue;
                    totalTok++;
                    if (vNorm.contains(" " + tk + " ")) matchedTok++;
                }
                float ratio = totalTok > 0 ? ((float) matchedTok / totalTok) : 0f;
                if (ratio < 0.70f) continue;

                boolean artistOk = artistLow.isEmpty();
                if (!artistOk) {
                    for (String ak : artistLow.split("\\s+")) {
                        if (ak.length() >= 2 && vNorm.contains(" " + ak + " ")) {
                            artistOk = true;
                            break;
                        }
                    }
                }
                if (!artistOk) continue;

                boolean isMv = vTitle.contains("official music video")
                        || vTitle.contains("official video")
                        || vTitle.contains("(mv)")
                        || vTitle.contains(" mv")
                        || vTitle.contains("m/v");
                if (!isMv) continue;

                if (vTitle.contains("karaoke") || vTitle.contains("reaction") || vTitle.contains("cover")
                        || vTitle.contains("remix") || vTitle.contains("1 hour") || vTitle.contains("10 hour")
                        || vTitle.contains("slowed") || vTitle.contains("sped up") || vTitle.contains("instrumental")
                        || vTitle.contains("lyric") || vTitle.contains("lirik")) {
                    continue;
                }

                int score = Math.round(ratio * 80f) + (vTitle.contains("official music video") ? 40 : 25);
                if (targetDurMs > 15_000L) {
                    int endSlice = Math.min(raw.length(), m.end() + 4000);
                    String chunk = raw.substring(m.start(), endSlice);
                    int ltPos = chunk.indexOf("\"lengthText\":");
                    if (ltPos >= 0) {
                        String ltSlice = chunk.substring(ltPos, Math.min(chunk.length(), ltPos + 320));
                        java.util.regex.Matcher lm = java.util.regex.Pattern.compile(
                                "\"simpleText\":\"([0-9]+:[0-9]{2}(?::[0-9]{2})?)\"").matcher(ltSlice);
                        if (lm.find()) {
                            long vDurMs = parseDurationTextMs(lm.group(1));
                            if (vDurMs > 0L) {
                                long diff = Math.abs(vDurMs - targetDurMs);
                                if (diff > 45_000L) continue;
                                score += Math.round(Math.max(0L, 45_000L - diff) / 1000f);
                            }
                        }
                    }
                }
                scored.add(new String[]{vid, String.valueOf(score)});
            }
            scored.sort((x, y) -> Integer.compare(Integer.parseInt(y[1]), Integer.parseInt(x[1])));
            for (String[] pair : scored) {
                if (!out.contains(pair[0]) && out.size() < 5) out.add(pair[0]);
            }
        } catch (Throwable ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return out;
    }

    private static long parseDurationTextMs(String txt) {
        if (txt == null || txt.isEmpty()) return 0L;
        String[] parts = txt.split(":");
        long sec = 0L;
        try {
            for (String p : parts) sec = sec * 60L + Long.parseLong(p.trim());
            return sec * 1000L;
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private void launchMusicVideoIntent(String videoId, String query) {
        String[] preferredPkgs = {
                "io.gh.reisxd.tizentube.cobalt",
                "com.google.android.youtube.tv",
                "com.teamsmart.videomanager.tv"
        };
        PackageManager pm = getPackageManager();
        String targetPkg = null;
        for (String p : preferredPkgs) {
            if (pm.getLeanbackLaunchIntentForPackage(p) != null || pm.getLaunchIntentForPackage(p) != null) {
                targetPkg = p;
                break;
            }
        }
        try {
            Intent i;
            if (videoId != null && !videoId.isEmpty()) {
                i = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://www.youtube.com/watch?v=" + videoId));
            } else {
                i = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(
                        "https://www.youtube.com/results?search_query=" + android.net.Uri.encode(query)));
            }
            if (targetPkg != null) i.setPackage(targetPkg);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            return;
        } catch (Throwable ignored) {}
        try {
            Intent fallback = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(
                    videoId != null ? "https://www.youtube.com/watch?v=" + videoId
                            : "https://www.youtube.com/results?search_query=" + android.net.Uri.encode(query)));
            fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(fallback);
        } catch (Throwable t) {
            android.widget.Toast.makeText(this, "Tidak ada aplikasi pemutar video YouTube", android.widget.Toast.LENGTH_SHORT).show();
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
            meshBg.setPalette(darkenColor(avg, 0.34f), brightenOrb(vibrant1), brightenOrb(vibrant2));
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

    private String resolveProviderLabel(String pkg) {
        if (pkg == null || pkg.isEmpty()) return "MEDIA";
        String low = pkg.toLowerCase(Locale.ROOT);
        if (low.contains("spotify")) return "SPOTIFY";
        if (low.contains("youtube.music") || low.contains("ytmusic") || low.contains("vanced.music") || low.contains("revanced.music")) return "YOUTUBE MUSIC";
        if (low.contains("youtube")) return "YOUTUBE";
        if (low.contains("apple.android.music")) return "APPLE MUSIC";
        if (low.contains("deezer")) return "DEEZER";
        if (low.contains("tidal")) return "TIDAL";
        if (low.contains("soundcloud")) return "SOUNDCLOUD";
        if (low.contains("jiosaavn")) return "JIOSAAVN";
        if (low.contains("qobuz")) return "QOBUZ";
        if (low.contains("resso") || low.contains("luna")) return "RESSO";
        try {
            PackageManager pm = getPackageManager();
            CharSequence lbl = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0));
            if (lbl != null && lbl.length() > 0) {
                return lbl.toString().trim().toUpperCase(Locale.ROOT);
            }
        } catch (Throwable ignored) {}
        return "MEDIA";
    }

    private Typeface loadSansFont(int weight) {
        try {
            // Inter variable font (open-source SF Pro twin) exclusively for Now Playing Hub
            Typeface base = getResources().getFont(R.font.inter_apple);
            return Build.VERSION.SDK_INT >= 28 ? Typeface.create(base, weight, false) : base;
        } catch (Throwable ignored) {
            try {
                Typeface base = getResources().getFont(R.font.google_sans_flex);
                return Build.VERSION.SDK_INT >= 28 ? Typeface.create(base, weight, false) : base;
            } catch (Throwable ignored2) {
                return Typeface.create(Typeface.SANS_SERIF, weight >= 600 ? Typeface.BOLD : Typeface.NORMAL);
            }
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

            // Soft subtle vignette so rich album colors glow warmly like Apple Music
            canvas.drawColor(0x2605070E);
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

    // ---- binimum/am-lyrics Inspired Word-Sweep, Asymmetric Optical Blur & Sub-line Sweep View ----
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
        private final TextPaint subDimPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final List<Token> tokens = new ArrayList<>();
        private final float density;
        private final float textPx;
        private final float subPx;
        private final float lineStepPx;
        private final float blurPadPx;
        private final boolean isRightAligned;
        private final boolean isBgVocal;
        private String romanText = "";
        private String transText = "";
        private android.text.StaticLayout romanLayout;
        private android.text.StaticLayout transLayout;
        private android.text.StaticLayout transDimLayout;
        private float edgeFade = 1f;

        private boolean active;
        private boolean preActive;
        private boolean collapsing;
        private boolean lineUserScrolling;
        private float targetScale = 0.96f;
        private float curScale = 0.96f;
        private float targetAlpha = 0.42f;
        private float curAlpha = 0.42f;
        private float curBlurDp = 0f;
        private float appliedBlurDp = -1f;
        private int signedDist = 2;
        private long posMs;
        private int layoutW;
        private int measuredH;

        AppleMusicLineView(Context ctx, LyricsFetcher.Line line, Typeface tf, Typeface subTf, boolean synced) {
            super(ctx);
            this.line = line;
            this.synced = synced;
            this.isRightAligned = line.oppositeTurn || isRtlText(line.text);
            this.isBgVocal = line.isBackground;
            this.density = ctx.getResources().getDisplayMetrics().density;
            float baseSp = isBgVocal ? 19f : 30f;
            this.textPx = baseSp * ctx.getResources().getDisplayMetrics().scaledDensity;
            this.subPx = (isBgVocal ? 12.5f : 15f) * ctx.getResources().getDisplayMetrics().scaledDensity;
            this.lineStepPx = textPx * (isBgVocal ? 1.18f : 1.12f);
            this.blurPadPx = 6f * density;

            paint.setTypeface(tf);
            paint.setTextSize(textPx);
            paint.setLetterSpacing(-0.032f);
            glowPaint.setTypeface(tf);
            glowPaint.setTextSize(textPx);
            glowPaint.setLetterSpacing(-0.032f);
            subPaint.setTypeface(subTf);
            subPaint.setTextSize(subPx);
            subPaint.setLetterSpacing(-0.01f);
            subDimPaint.setTypeface(subTf);
            subDimPaint.setTextSize(subPx);
            subDimPaint.setLetterSpacing(-0.01f);

            if (!synced) {
                targetScale = 1.0f;
                curScale = 1.0f;
                targetAlpha = 0.92f;
                curAlpha = 0.92f;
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

        /**
         * Asymmetric iOS / binimum/am-lyrics focus model:
         *  active (0): sharp 0px blur, 1.0 alpha
         *  past (<0):  2.6dp blur, 0.38 alpha
         *  future +1:  1.3dp blur, 0.56 alpha
         *  future +2:  2.3dp blur, 0.44 alpha
         *  future >=3: 3.2dp blur, 0.32 alpha
         *  far (>5):   no software layer / blur (saves RAM just like am-lyrics viewport buffer!)
         */
        void setTargetState(boolean isActive, int signedDistance, boolean userScrolling, boolean isPreActive) {
            boolean stateChanged = (this.active != isActive || this.preActive != isPreActive || this.collapsing);
            this.active = isActive;
            this.preActive = isPreActive;
            this.collapsing = false;
            this.lineUserScrolling = userScrolling;
            this.signedDist = signedDistance;
            if (!synced) return;
            if (userScrolling) {
                targetScale = 1.00f;
                targetAlpha = isActive ? 1.0f : (isBgVocal ? 0.72f : 0.88f);
                curBlurDp = 0f;
            } else if (isActive) {
                targetScale = 1.00f;
                targetAlpha = isBgVocal ? 0.90f : 1.0f;
                curBlurDp = 0f;
            } else if (signedDistance < 0) {
                targetScale = 0.99f;
                targetAlpha = 0.38f;
                curBlurDp = Math.abs(signedDistance) > 4 ? 0f : 2.8f;
            } else if (signedDistance == 1) {
                // binimum/am-lyrics .pre-active anticipation lead-in (~380ms before singing)
                targetScale = isPreActive ? 0.996f : 0.99f;
                targetAlpha = isPreActive ? 0.72f : 0.50f;
                curBlurDp = isPreActive ? 0.55f : 1.4f;
            } else if (signedDistance == 2) {
                targetScale = 0.99f;
                targetAlpha = 0.38f;
                curBlurDp = 2.4f;
            } else if (signedDistance <= 5) {
                targetScale = 0.985f;
                targetAlpha = 0.28f;
                curBlurDp = 3.2f;
            } else {
                targetScale = 0.98f;
                targetAlpha = 0.22f;
                curBlurDp = 0f;
            }
            applyBlurLayer();
            setPivotX(isRightAligned && getWidth() > 0 ? getWidth() - blurPadPx : blurPadPx);
            setPivotY(getHeight() * 0.5f);
            // Only animate scale directly; alpha is driven exclusively by tick()/setEdgeFade()
            // as a SINGLE source of truth so scrolling edge-fade NEVER fights an alpha animation!
            setScaleX(targetScale);
            setScaleY(targetScale);
            curScale = targetScale;
            if (isActive && !userScrolling && !isBgVocal) {
                // Active lead line snaps cleanly to full crisp white so transitions never look muddy/inconsistent
                curAlpha = 1.0f;
                setAlpha(1.0f);
            } else if (stateChanged) {
                invalidate();
            }
            applyEffectiveAlpha();
            invalidate();
        }

        void resetFadeIn() {
            collapsing = false;
            curAlpha = 0f;
            setAlpha(0f);
        }

        void setCollapseToGone() {
            active = false;
            preActive = false;
            collapsing = true;
            targetAlpha = 0f;
        }

        boolean shouldCollapseNow() {
            return collapsing && curAlpha <= 0.03f;
        }

        boolean isCurrentlyPreActive() {
            return preActive;
        }

        boolean isCurrentlyActive() {
            return active;
        }

        private void applyEffectiveAlpha() {
            float want = (active && !lineUserScrolling)
                    ? (isBgVocal ? 0.90f : 1.0f)
                    : (curAlpha * edgeFade);
            if (Math.abs(getAlpha() - want) > 0.005f) {
                setAlpha(want);
            }
        }

        private void applyBlurLayer() {
            float want = (!active && curBlurDp > 0.2f && edgeFade > 0.08f) ? curBlurDp : 0f;
            if (Math.abs(want - appliedBlurDp) < 0.05f) return;
            appliedBlurDp = want;
            if (want > 0f) {
                android.graphics.BlurMaskFilter mf = new android.graphics.BlurMaskFilter(
                        want * density, android.graphics.BlurMaskFilter.Blur.NORMAL);
                paint.setMaskFilter(mf);
                subPaint.setMaskFilter(mf);
                subDimPaint.setMaskFilter(mf);
                setLayerType(View.LAYER_TYPE_SOFTWARE, null);
            } else {
                paint.setMaskFilter(null);
                subPaint.setMaskFilter(null);
                subDimPaint.setMaskFilter(null);
                setLayerType(View.LAYER_TYPE_NONE, null);
            }
        }

        void tick(long nowPosMs) {
            this.posMs = nowPosMs;
            // Smoothly converge curAlpha toward targetAlpha (single source of truth, zero ViewPropertyAnimator race!)
            float da = targetAlpha - curAlpha;
            if (Math.abs(da) > 0.005f) {
                curAlpha += da * 0.24f;
                applyEffectiveAlpha();
            } else if (curAlpha != targetAlpha) {
                curAlpha = targetAlpha;
                applyEffectiveAlpha();
            }
            // Only re-rasterize the ACTIVE line at 60fps — inactive blurred lines stay GPU-cached!
            if (active) invalidate();
        }

        void setEdgeFade(float ef) {
            float clamped = Math.max(0f, Math.min(1f, ef));
            if (Math.abs(clamped - edgeFade) > 0.01f) {
                edgeFade = clamped;
                applyEffectiveAlpha();
                applyBlurLayer();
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
            float innerW = Math.max(120f, maxW - blurPadPx * 2f);
            float usableW = innerW * 0.90f; // slight opposite margin just like Apple Music duet turns
            float cx = 0f;
            float cy = textPx + blurPadPx;
            int rowStart = 0;
            int i = 0;
            int n = tokens.size();
            while (i < n) {
                // Group consecutive syllable tokens that belong to the same word (no whitespace between them)
                // so words like "ra" + "ther" NEVER split across two lines!
                int groupEnd = i;
                float groupW = 0f;
                while (groupEnd < n) {
                    Token gt = tokens.get(groupEnd);
                    gt.w = paint.measureText(gt.text);
                    groupW += gt.w;
                    if (!gt.text.isEmpty() && Character.isWhitespace(gt.text.charAt(gt.text.length() - 1))) {
                        break;
                    }
                    if (groupEnd + 1 < n) {
                        Token nxt = tokens.get(groupEnd + 1);
                        if (!nxt.text.isEmpty() && Character.isWhitespace(nxt.text.charAt(0))) {
                            break;
                        }
                    }
                    groupEnd++;
                }
                if (groupEnd >= n) groupEnd = n - 1;

                // Exclude trailing space width when checking if the whole word fits on the current line
                Token lastInGroup = tokens.get(groupEnd);
                float trailSpace = (!lastInGroup.text.isEmpty()
                        && Character.isWhitespace(lastInGroup.text.charAt(lastInGroup.text.length() - 1)))
                        ? paint.measureText(" ") : 0f;
                float fitW = groupW - trailSpace;

                if (cx > 0f && cx + fitW > usableW) {
                    if (isRightAligned && rowStart < i) {
                        Token prevLast = tokens.get(i - 1);
                        float prevTrim = (!prevLast.text.isEmpty()
                                && Character.isWhitespace(prevLast.text.charAt(prevLast.text.length() - 1)))
                                ? paint.measureText(" ") : 0f;
                        float shift = Math.max(0f, innerW - (cx - prevTrim));
                        for (int j = rowStart; j < i; j++) tokens.get(j).x += shift;
                    }
                    cx = 0f;
                    cy += lineStepPx;
                    rowStart = i;
                }

                // Place every syllable of the word group together (still keeping per-syllable sweep timing!)
                for (int k = i; k <= groupEnd; k++) {
                    Token t = tokens.get(k);
                    if (cx > 0f && groupW > usableW && cx + t.w > usableW) {
                        // Safety fallback only if a single word is wider than the entire viewport
                        cx = 0f;
                        cy += lineStepPx;
                        rowStart = k;
                    }
                    t.x = blurPadPx + cx;
                    t.y = cy;
                    cx += t.w;
                }
                i = groupEnd + 1;
            }
            if (isRightAligned && !tokens.isEmpty()) {
                // Trim trailing whitespace on right-aligned row for crisp right edge
                Token last = tokens.get(tokens.size() - 1);
                float trim = (!last.text.isEmpty()
                        && Character.isWhitespace(last.text.charAt(last.text.length() - 1)))
                        ? paint.measureText(" ") : 0f;
                float shift = Math.max(0f, innerW - (cx - trim));
                for (int j = rowStart; j < tokens.size(); j++) tokens.get(j).x += shift;
            }
            int subW = Math.max(120, Math.round(innerW));
            romanLayout = !romanText.isEmpty() ? buildSubLayout(romanText, subPaint, subW) : null;
            transLayout = !transText.isEmpty() ? buildSubLayout(transText, subPaint, subW) : null;
            transDimLayout = !transText.isEmpty() ? buildSubLayout(transText, subDimPaint, subW) : null;
            float extra = 0f;
            if (romanLayout != null) extra += 8f * density + romanLayout.getHeight();
            if (transLayout != null) extra += (romanLayout != null ? 5f : 8f) * density + transLayout.getHeight();
            measuredH = Math.round(cy + blurPadPx + 6f * density + extra);
        }

        private android.text.StaticLayout buildSubLayout(String text, TextPaint tp, int widthPx) {
            boolean alignRight = line.oppositeTurn || isRtlText(text);
            return android.text.StaticLayout.Builder
                    .obtain(text, 0, text.length(), tp, widthPx)
                    .setAlignment(alignRight
                            ? android.text.Layout.Alignment.ALIGN_OPPOSITE
                            : android.text.Layout.Alignment.ALIGN_NORMAL)
                    .setMaxLines(2)
                    .setEllipsize(android.text.TextUtils.TruncateAt.END)
                    .setLineSpacing(2f * density, 1.12f)
                    .build();
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int w = MeasureSpec.getSize(widthMeasureSpec);
            if (w <= 0) w = Math.round(520 * density);
            if (w != layoutW) layoutTokens(w);
            setMeasuredDimension(w, Math.max(Math.round(lineStepPx + blurPadPx), measuredH));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (tokens.isEmpty()) return;

            if (!active) {
                // Always draw inactive lines at full opaque white — View GPU alpha handles opacity & edgeFade!
                paint.setShader(null);
                paint.clearShadowLayer();
                paint.setColor(0xFFFFFFFF);
                for (Token t : tokens) {
                    canvas.drawText(t.text, t.x, t.y, paint);
                }
                drawSubLines(canvas, -1f);
                return;
            }

            // Faithful display: only apply word-by-word sweep when provider actually supplied real word timestamps!
            if (!line.trueWordTiming) {
                paint.setShader(null);
                paint.setColor(0xFFFFFFFF);
                if (synced) {
                    paint.setShadowLayer(6f * density, 0f, 0f, 0x36FFFFFF);
                } else {
                    paint.clearShadowLayer();
                }
                for (Token t : tokens) {
                    canvas.drawText(t.text, t.x, t.y, paint);
                }
                drawSubLines(canvas, -1f);
                return;
            }

            // Active word-synced line: restrained, razor-silky Apple Music character-level light sweep
            long now = posMs + 100L;
            float wordFreq = (float) Math.sqrt(14.0);
            for (Token t : tokens) {
                if (now >= t.endMs) {
                    float sinceEnd = Math.min(1.2f, (now - t.endMs) / 1000f);
                    float rise = -1.6f * density * (1f - sampleSpring(1f, 0f, (t.endMs - t.startMs) / 1000f + sinceEnd, wordFreq, 3.5f));
                    paint.setShader(null);
                    paint.setColor(0xFFFFFFFF);
                    paint.setShadowLayer(7f * density, 0f, 0f, 0x44FFFFFF);
                    canvas.drawText(t.text, t.x, t.y + rise, paint);
                } else if (now >= t.startMs) {
                    float elapsedSec = (now - t.startMs) / 1000f;
                    float springP = Math.max(0f, 1f - sampleSpring(1f, 0f, elapsedSec, wordFreq, 3.5f));
                    float p = Math.max(0f, Math.min(1f, (now - t.startMs) / (float) Math.max(80L, t.endMs - t.startMs)));
                    float rise = -1.9f * density * springP;
                    float sweepEnd = t.x + t.w * p;
                    float feather = Math.max(14f * density, t.w * 0.32f);

                    glowPaint.setShader(null);
                    glowPaint.setColor(0x30FFFFFF);
                    glowPaint.setShadowLayer(10f * density, 0f, 0f, 0x5CFFFFFF);
                    canvas.drawText(t.text, t.x, t.y + rise, glowPaint);

                    paint.clearShadowLayer();
                    paint.setShader(new LinearGradient(
                            sweepEnd - feather * 0.55f, t.y,
                            sweepEnd + feather * 0.55f, t.y,
                            new int[]{0xFFFFFFFF, 0xDCFFFFFF, 0x5EFFFFFF},
                            new float[]{0f, 0.45f, 1f},
                            Shader.TileMode.CLAMP
                    ));
                    canvas.drawText(t.text, t.x, t.y + rise, paint);
                } else {
                    paint.setShader(null);
                    paint.clearShadowLayer();
                    paint.setColor(0x5EFFFFFF);
                    canvas.drawText(t.text, t.x, t.y, paint);
                }
            }
            float lineProg = Math.max(0f, Math.min(1f,
                    (now - line.timeMs) / (float) Math.max(400L, line.endMs - line.timeMs)));
            drawSubLines(canvas, lineProg);
        }

        private void drawSubLines(Canvas canvas, float activeLineProg) {
            if (romanLayout == null && transLayout == null) return;
            // Balanced am-lyrics spacing (matches reference screenshot!)
            float y = tokens.get(tokens.size() - 1).y + 9f * density;
            if (romanLayout != null) {
                subPaint.setColor(0xCC7DD3FC);
                canvas.save();
                canvas.translate(blurPadPx, y);
                romanLayout.draw(canvas);
                canvas.restore();
                y += romanLayout.getHeight() + 5f * density;
            }
            if (transLayout != null && transDimLayout != null) {
                if (active && activeLineProg >= 0f) {
                    // Progressive left-to-right translation sweep (exact match to user's reference screenshot!)
                    int totalLines = transLayout.getLineCount();
                    float totalWidth = 0f;
                    for (int li = 0; li < totalLines; li++) totalWidth += transLayout.getLineWidth(li);
                    float litBudget = totalWidth * activeLineProg;
                    subDimPaint.setColor(0x5CFFFFFF);
                    subPaint.setColor(0xF2FFFFFF);
                    canvas.save();
                    canvas.translate(blurPadPx, y);
                    transDimLayout.draw(canvas);
                    float used = 0f;
                    for (int li = 0; li < totalLines; li++) {
                        float lw = transLayout.getLineWidth(li);
                        float lineLeft = transLayout.getLineLeft(li);
                        float lineTop = transLayout.getLineTop(li);
                        float lineBot = transLayout.getLineBottom(li);
                        if (litBudget > used && lw > 0f) {
                            float clipW = Math.min(lw, litBudget - used);
                            canvas.save();
                            canvas.clipRect(lineLeft, lineTop, lineLeft + clipW, lineBot);
                            transLayout.draw(canvas);
                            canvas.restore();
                        }
                        used += lw;
                    }
                    canvas.restore();
                } else {
                    subPaint.setColor(0xCCFFFFFF);
                    canvas.save();
                    canvas.translate(blurPadPx, y);
                    transLayout.draw(canvas);
                    canvas.restore();
                }
            }
        }
    }

    // ---- binimum/am-lyrics Exact Quantized Breathing 3-Dot Instrumental Wave ----
    private static final class InterludeDotsView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float progress;
        private long gapDurMs = 5000L;

        InterludeDotsView(Context ctx) {
            super(ctx);
            p.setColor(Color.WHITE);
        }

        void setGapDurationMs(long durMs) {
            this.gapDurMs = Math.max(2200L, durMs);
        }

        void setProgress(float prog) {
            this.progress = Math.max(0f, Math.min(1f, prog));
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float d = getResources().getDisplayMetrics().density;
            float cy = getHeight() * 0.5f;
            float timeMs = progress * gapDurMs;
            float exitStart = Math.max(800f, gapDurMs - 1100f);
            // Quantized cosine breath scale 0.9 -> 1.2 (InstrumentalMotion.ts)
            float usableSec = Math.max(0.8f, exitStart / 1000f);
            int breathCount = Math.max(1, (int) Math.floor(usableSec * 0.25f));
            float halfBreath = (usableSec / breathCount) * 500f;
            float local = Math.min(timeMs, exitStart) % (halfBreath * 2f);
            boolean goingUp = local < halfBreath;
            float seg = goingUp ? local : local - halfBreath;
            float bp = Math.max(0f, Math.min(1f, (seg - 140f) / Math.max(100f, halfBreath - 280f)));
            float eased = 0.5f * (1f - (float) Math.cos(Math.PI * bp));
            float scale = goingUp ? (0.9f + 0.3f * eased) : (1.2f - 0.3f * eased);
            float layerAlpha = 1f;
            // Two-stage exit collapse before vocal enters (InstrumentalMotion.ts)
            if (timeMs >= exitStart) {
                float ex = Math.min(1f, (timeMs - exitStart) / Math.max(1f, gapDurMs - exitStart));
                if (ex < 0.65f) {
                    scale = scale + (1.2f - scale) * (ex / 0.65f);
                } else {
                    float s2 = (ex - 0.65f) / 0.35f;
                    scale = 1.2f + (0.2f - 1.2f) * (s2 * s2);
                    layerAlpha = Math.max(0f, 1f - s2);
                }
            }
            float usableFill = Math.max(300f, exitStart - 600f);
            float slotDur = usableFill / 3f;
            for (int i = 0; i < 3; i++) {
                float cx = (10f + i * 18f) * d;
                float slotStart = 600f + i * slotDur;
                float fill = Math.max(0f, Math.min(1f, (timeMs - slotStart) / Math.max(120f, slotDur - 80f)));
                float dotAlpha = (0.25f + 0.75f * fill) * layerAlpha;
                float r = 4.6f * d * scale;
                p.setAlpha(Math.round(Math.max(0f, Math.min(1f, dotAlpha)) * 255f));
                p.setShadowLayer(4f * d, 0f, 0f, Color.argb(Math.round(dotAlpha * 80f), 255, 255, 255));
                canvas.drawCircle(cx, cy, r, p);
            }
        }
    }

    @Override
    public void finish() {
        super.finish();
        MotionFX.finishHub(this);
    }
}
