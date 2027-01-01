package com.gathin.tvhome;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ApplicationInfo;
import android.content.pm.ResolveInfo;
import android.content.pm.ChangedPackages;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.Uri;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.SpannableString;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.SoundEffectConstants;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.animation.AnimationUtils;
import android.view.animation.LayoutAnimationController;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.PopupWindow;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.dynamicanimation.animation.FloatPropertyCompat;
import androidx.dynamicanimation.animation.SpringAnimation;
import androidx.dynamicanimation.animation.SpringForce;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * tvOS style home: black, a pinned dock row, an app grid, and one glass highlight that springs between tiles.
 */
public class MainActivity extends Activity implements AppAdapter.TileListener {
    @Override
    protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(LauncherLocale.wrap(base));   // locale
    }


    private static final int LAUNCHER_SETTINGS_REQUEST = 42;
    /** Sent by QuickSettingsActivity: open Launcher settings from here so Home rebuilds when they close. */
    static final String ACTION_LAUNCHER_SETTINGS = "com.gathin.tvhome.action.LAUNCHER_SETTINGS";
    /** Sent by the "library" action word of app_keys: open the App library over Home (needs app_library). */
    static final String ACTION_APP_LIBRARY = "com.gathin.tvhome.action.APP_LIBRARY";
    /** The system input switcher, forwarded here by InputsRequestActivity while handle_view_inputs is on. */
    static final String ACTION_VIEW_INPUTS = "com.android.tv.action.VIEW_INPUTS";
    /** Tiles per row and dock slots (res/values/config.xml, columns). Set in onCreate. */
    static int COLUMNS = 4;
    private boolean rtlAppGrid;
    private static final long MINUTE_MS = 60_000L;
    private static final long STATS_MS = 10_000L;
    /**
     * 2025-01-01. TVs without a clock battery boot at the epoch (08:00 in China) and keep it until network
     * time arrives; the clock, date and greeting stay hidden before then.
     */
    private static final long TIME_VALID_AFTER_MS = 1_735_689_600_000L;
    private String liveTvPkg;
    private boolean homeIgnoreChannelKeys;
    /** Launcher settings' change count this Home was built with (see onResume). */
    private long settingsRevision;
    /** Idle time on Home before ClockActivity; 0 is off (config.xml, home_idle_clock_minutes). */
    private long idleClockMs;
    /** Back on Home opens ClockActivity (config.xml, back_opens_clock). */
    private boolean backOpensClock;
    private final Runnable showIdleClock = () -> startActivity(new Intent(this, ClockActivity.class));
    private String liveTvAction;
    private String liveTvInputId;
    /** The app library is on (config.xml, app_library): only then can the tile menu take an app off Home. */
    private boolean appLibraryEnabled;
    /** The same opt-in menu is available from either hold-OK or the remote's Menu key. */
    private boolean tileMenuEnabled;
    private String inputAction;
    private List<String> inputSources;
    private String inputUriScheme;
    private String sourcePanelService;
    private String sourcePanelAction;
    private String sourcePanelExtra;
    private boolean coocaaSources;

    private AppAdapter adapter;
    private RecyclerView grid;
    private FrameLayout root;
    private WallpaperPlayer wallpaperPlayer;
    private GlassView glass;
    private View ambient;
    private TextView heroName;
    /** The top shelf: heroName, plus the cinematic shelf's "Last opened" line and dock position dots. */
    private View hero;
    private TextView heroMeta;
    private LinearLayout heroDots;
    /** Cinematic top shelf (config.xml, cinematic_home): the focused dock app's artwork behind a larger shelf. */
    private boolean cinematic;
    /** config.xml ambient_glow, overridable by a theme. Off: the glow view is gone and no fade or colour animator
     *  is started for it, so a focus move costs nothing extra on a launcher that runs all day. */
    private boolean ambientGlow;
    /** config.xml app_glow: the highlight takes the focused app's colour on every tile. */
    private boolean appGlow;
    /** config.xml glow_style: the shape setAmbient paints the glow mask in. */
    private String glowStyle;
    /** config.xml cinematic_white_focus: the cinematic shelf keeps the white highlight. */
    private boolean cinematicWhiteFocus;
    private ImageView heroArt;
    private ImageView appBackdropPrev;
    private ImageView appBackdrop;
    private View appBackdropScrim;
    private AppBackdropProvider appBackdropProvider;
    private String appBackdropTargetPkg = "";
    private String appBackdropShownPkg = "";
    private Bitmap appBackdropCurrentBmp;
    private Runnable appBackdropTask;
    /** config.xml cinematic_dots: false leaves the dock position dots out of the cinematic shelf. */
    private boolean heroDotsShown = true;
    /** The artwork's opacity behind the cinematic shelf (config.xml cinematic_art); 0 leaves it out. */
    private float heroArtAlpha = 0.5f;
    /** Softened artwork per app (HeroArt, about 5 KB each), made the first time its dock tile is focused. */
    private final Map<String, Bitmap> heroArtCache = new HashMap<>();
    /** The app whose artwork heroArt shows, so focusing it again only fades it back in. */
    private String heroArtKey;
    /** The focus glow's colour while the cinematic shelf tints it, 0 for plain white glass. */
    private int glassAccent;
    private View activeChannelCard;
    private int activeChannelIndex = Integer.MIN_VALUE;
    private long lastChannelNavMs;
    private final Runnable channelGlowResync = () -> {
        if (activeChannelCard != null && activeChannelCard.isFocused()) syncChannelGlowNow();
    };
    private String lastSportsSlideKey = "";
    private String lastPrayerSlideKey = "";
    private String lastMovieSlideKey = "";
    private String lastMonitorSlideKey = "";
    private int ambientColor = -1;
    private ValueAnimator ambientAnimator;
    /** config.xml glow_snap: the glow takes a new colour in one frame instead of the dip-and-fade. */
    private boolean glowSnap;
    private boolean heroShown;
    private boolean animations;
    private boolean advancedEffects;
    private TextView greeting;
    private View clockBlock;
    private View btnInputs;
    /** config show_inputs_pill: false keeps the Inputs pill hidden even when the TV has inputs. */
    private boolean showInputsPill = true;
    private TextView btnWifi;
    /** The network pill's icon as last set, so a refresh that changes nothing does not lay the top bar out again. */
    private int wifiIcon;
    /** The pills have been filled in once; later resumes refresh them after the first frame. */
    private boolean pillsShown;
    private TextView shamsiDate;
    /** lunar_date: the lunisolar date under the date line, and the time zone it is computed for. */
    private TextView lunarDate;
    private boolean lunar;
    private int lunarOffset;
    private TextView stats;
    private List<RaceWeekend.Race> raceCalendar;
    private View racePanel;
    private TextView raceKicker, raceHeadline, raceSessions, raceWhen, raceHint;
    private View raceMatchup;
    private ImageView raceLeagueLogo, raceHomeLogo, raceAwayLogo;
    private TextView raceHomeName, raceAwayName, raceKickoffTime, raceKickoffDay, raceKickoffCountdown;
    private LiveMatchScores liveMatchScores;
    private BwfWorldTour bwfWorldTour;
    private int sportsManualOffset = 0;
    private int sportsTurnCount = 0;
    private final Runnable liveScoreTick = () -> {
        if (!this.stopped) updateSportsPanel();
    };
    private android.widget.HorizontalScrollView widgetShelf;
    private View moviePanel;
    private ImageView movieWidgetPoster;
    private TextView movieKicker, movieWidgetTitle, movieWidgetMeta, movieWidgetWatch, movieHint;
    private LinearLayout moviePager;
    private TeamLogos teamLogos;
    private TmdbCatalog tmdbCatalog;
    private int movieCardIndex = 0;
    private TmdbCatalog.Item movieCurrentItem;
    private View monitorPanel, monitorBar;
    private MonitorChartView monitorChart;
    private TextView monitorKicker, monitorTotal, monitorEmptyText, monitorHint;
    private View monitorItem1, monitorItem2, monitorItem3;
    private View monitorDot1, monitorDot2, monitorDot3;
    private TextView monitorRow1, monitorRow2, monitorRow3;
    private TextView monitorVal1, monitorVal2, monitorVal3;
    private View monitorTrack1, monitorTrack2, monitorTrack3;
    private View monitorFill1, monitorFill2, monitorFill3;
    private View monitorRem1, monitorRem2, monitorRem3;
    private LinearLayout monitorPager;
    private int monitorSlide = 0; // 0=Screen Time, 1=Storage, 2=Kuota Data
    private long monitorSlideChangedAtMs = 0L;
    private long movieSlideChangedAtMs = 0L;
    private long prayerSlideChangedAtMs = 0L;
    private final Runnable monitorRotateTick = () -> {
        if (!this.stopped) {
            monitorSlide = (monitorSlide + 1) % 3;
            monitorSlideChangedAtMs = SystemClock.elapsedRealtime();
            updateMonitorPanel();
        }
    };
    private final Runnable movieRotateTick = () -> {
        List<TmdbCatalog.Item> movies = tmdbCatalog != null ? tmdbCatalog.highlightsSnapshot() : Collections.emptyList();
        if (movies.size() > 1 && !this.stopped) {
            movieCardIndex = (movieCardIndex + 1) % movies.size();
            movieSlideChangedAtMs = SystemClock.elapsedRealtime();
            updateMoviePanel();
        }
    };
    private android.media.tv.TvView livePreview;
    private View livePreviewVeil;
    private boolean livePreviewActive;
    private float livePreviewVolume = 0f;
    private boolean livePreviewGradientVeil = true;
    private String livePreviewKey = "";
    private Runnable livePreviewTask;
    /** game_day: each team's next game from an add-on, rotating in the race panel; null when the key is off. */
    private GameDay gameDay;
    private View raceBar;
    private LinearLayout racePager;
    private View prayerPanel, prayerBar, prayerAyahBar, prayerHusnaBar, prayerQuoteBar;
    private View prayerScheduleGroup, prayerAyahGroup, prayerHusnaGroup, prayerQuoteGroup;
    private android.widget.ScrollView prayerAyahScroll, prayerHusnaScroll, prayerQuoteScroll;
    private android.animation.ObjectAnimator prayerAutoScrollAnim;
    private Runnable prayerAutoScrollStart;
    private TextView prayerKicker, prayerHeadline, prayerCountdown;
    private LinearLayout prayerPillsRow;
    private final LinearLayout[] prayerPillViews = new LinearLayout[5];
    private final TextView[] prayerPillLabels = new TextView[5];
    private final TextView[] prayerPillTimes = new TextView[5];
    private TextView prayerAyahKicker, prayerAyahArabic, prayerAyahTranslation, prayerHint;
    private TextView prayerHusnaKicker, prayerHusnaTitle, prayerHusnaMeaning, prayerHusnaArabic;
    private TextView prayerQuoteKicker, prayerQuoteBadge, prayerQuoteText, prayerQuoteSource;
    private LinearLayout prayerPager;
    private int prayerSlide = 0; // 0=Jadwal Sholat, 1=Ayat Pilihan, 2=Asmaul Husna, 3=Kutipan Hari Ini
    private int prayerAyahIndex = (int) ((System.currentTimeMillis() / 3_600_000L) % Math.max(1, PrayerHome.ayahCount()));
    private int prayerHusnaIndex = (int) ((System.currentTimeMillis() / 3_600_000L) % Math.max(1, PrayerHome.husnaCount()));
    private int prayerQuoteIndex = (int) ((System.currentTimeMillis() / 3_600_000L) % Math.max(1, PrayerHome.quoteCount()));
    private final Runnable prayerRotateTick = () -> {
        if (!this.stopped) {
            prayerSlide = (prayerSlide + 1) % 4;
            if (prayerSlide == 1) {
                int cnt = Math.max(1, PrayerHome.ayahCount());
                prayerAyahIndex = (prayerAyahIndex + 1) % cnt;
                if (prayerAyahIndex == 0 && this.prayerHome != null) {
                    this.prayerHome.fetchMoreAyahsIfNeeded(true);
                }
            } else if (prayerSlide == 2) {
                int cnt = Math.max(1, PrayerHome.husnaCount());
                prayerHusnaIndex = (prayerHusnaIndex + 1) % cnt;
                if (this.prayerHome != null) this.prayerHome.fetchAsmaulHusnaIfNeeded(false);
            } else if (prayerSlide == 3) {
                int cnt = Math.max(1, PrayerHome.quoteCount());
                prayerQuoteIndex = (prayerQuoteIndex + 1) % cnt;
                if (this.prayerHome != null) this.prayerHome.fetchIslamicQuotesIfNeeded(false);
            }
            prayerSlideChangedAtMs = SystemClock.elapsedRealtime();
            updatePrayerPanel();
        }
    };
    private View prayerCompact, prayerCompactBar;
    private TextView prayerCompactText;
    private PrayerHome prayerHome;
    private View nowPlayingCard;
    private NowPlaying nowPlaying;
    private View calendarHeader;
    private View calendarFocusUnderline;
    private View weatherHeader;
    private View weatherFocusUnderline;
    private View lastTopHeaderFocus;
    private ImageView weatherIcon;
    private TextView weatherTemp, weatherCond, weatherAqiBadge, weatherSub;
    private View weatherDivider;
    private WeatherHome weatherHome;
    private View btnDream;
    private View btnAssist;
    private View btnBluetooth;
    private View btnStorage;
    private View btnSettingsView;
    private View btnGemini;
    private View btnReminder;
    private View btnControlCenter;
    private TextView controlCenterBadge;
    private final AppNotificationStore.Listener notifBadgeListener = this::updateNotifBadge;
    private ControlCenter controlCenter;
    private String spotlightPkg = "";
    private String pendingSpotlightPkg = "";
    private Runnable spotlightTask;
    private Runnable clearBackdropTask;
    private int lastFocusedWidgetId = View.NO_ID;
    private int lastNowPlayingBtnIdx = 1;
    private int lastSparklePos = 0;
    private int lastHomeSection = 0; // 0=dock/grid, 1=widget, 2=topHeader, 3=sparkleShelf, 4=previewChannel
    private int lastPreviewChannelIdx = -1;
    private int lastDockSlot = 0;
    private int lastGridAppSlot = -1;
    private boolean returningFromStop;
    private final android.util.SparseIntArray lastChannelPosByIndex = new android.util.SparseIntArray();
    private CharSequence assistFullLabel = "Google Search";
    private CharSequence wifiFullLabel = "";
    private CharSequence bluetoothFullLabel = "Bluetooth";
    private CharSequence storageFullLabel = "Penyimpanan";
    private CharSequence dreamFullLabel = "Screensaver";
    private CharSequence settingsFullLabel = "";
    private CharSequence geminiFullLabel = "Gemini AI";
    private CharSequence reminderFullLabel = "Recent Apps";
    private CharSequence controlCenterFullLabel = "Control Center";
    private ColorStateList pillDefaultInk;
    private boolean rightSideLight;
    private boolean rightPillDarkGlass;
    private int rightAccentColor = 0xFF4ADE80;
    private int heroArtRightRgb;
    private TvChannels tvChannels;
    private View sparkleShelf;
    private TextView sparkleShelfTitle;
    private RecyclerView sparkleShelfList;
    private TvChannels.ProgramAdapter sparkleShelfAdapter;
    private TvChannels.ChannelRow pendingSparklePinned;
    private String sparkleShelfSignature = "";
    private boolean sparkleShelfDimmed;
    private int currentTopShift;
    private final Runnable sparkleShelfDimTask = () -> {
        if (this.stopped || sparkleShelf == null || sparkleShelf.getVisibility() != View.VISIBLE
                || !sparkleShelf.hasFocus() || !livePreviewActive || currentTopShift > 0) return;
        sparkleShelfDimmed = true;
        sparkleShelf.animate().cancel();
        sparkleShelf.animate().alpha(0.28f).setDuration(420).start();
        if (livePreviewVeil != null && livePreviewVeil.getVisibility() == View.VISIBLE) {
            livePreviewVeil.animate().cancel();
            livePreviewVeil.animate().alpha(0.35f).setDuration(420).start();
        }
    };

    private void wakeSparkleShelfAndScheduleDim(boolean scheduleDim) {
        handler.removeCallbacks(sparkleShelfDimTask);
        if (currentTopShift > Math.round(12 * density)) {
            if (sparkleShelf != null) {
                sparkleShelf.animate().cancel();
                sparkleShelf.setAlpha(0f);
                sparkleShelf.setVisibility(View.INVISIBLE);
            }
            return;
        }
        if (sparkleShelf != null && (sparkleShelfDimmed || sparkleShelf.getAlpha() < 0.99f)) {
            sparkleShelfDimmed = false;
            sparkleShelf.animate().cancel();
            sparkleShelf.animate().alpha(1f).setDuration(150).start();
            if (livePreviewVeil != null && livePreviewVeil.getVisibility() == View.VISIBLE) {
                livePreviewVeil.animate().cancel();
                livePreviewVeil.animate().alpha(1f).setDuration(150).start();
            }
        }
        if (scheduleDim && !stopped && sparkleShelf != null && sparkleShelf.getVisibility() == View.VISIBLE) {
            handler.postDelayed(sparkleShelfDimTask, 3000L);
        }
    }
    private long rotationStart;
    private long lastEndedRead;
    private final Runnable turnTick = this::updateSportsPanel;
    /** config.xml show_stats, overridable by a theme. Off: the line is gone and nothing is read. */
    private boolean showStats;
    /** config.xml inputs_connected_only: the Inputs menu lists only connected inputs, the rest behind "More inputs". */
    private boolean inputsConnectedOnly;
    /** config.xml inputs_cec_state_only: only CEC device rows show a connection state, bare HDMI ports none. */
    private boolean inputsCecStateOnly;
    private boolean shamsi;
    /** greeting_name: said after the greeting, which is shown in capitals. */
    private String greetingName = "";
    /** Optional time-of-day backdrop (config.xml, sky_intensity); 0 keeps it hidden. */
    private SkyView sky;
    private String vpnApp;
    /** vpn_pill: the VPN shown as its own pill (btnVpn) instead of a badge in the network pill. Off with top_menu. */
    private boolean vpnPill;
    private TextView btnVpn;
    /** The VpnBadge pill state btnVpn shows, so a refresh that changes nothing does not restyle it. */
    private int vpnPillState = VpnBadge.PILL_HIDDEN;
    /** icon_only_vpn: the VPN pill is a round lock button; off, it keeps the plain glass look saved here. */
    private boolean iconOnlyVpn;
    private Drawable.ConstantState vpnPlainBackground;
    private ColorStateList vpnPlainInk;
    private SpringAnimation springX, springY;
    private float glassTargetX, glassTargetY;
    // How far the grid has scrolled the glass. springY works without it, in grid content space, so a
    // scroll moves the glass in lockstep with its tile instead of becoming a moving spring target.
    private float glassScrollShift;
    /** The same for springX, when single_row scrolls the grid sideways. */
    private float glassScrollShiftX;
    private int glassCardW;   // width of the tile the glass was last fitted to
    /**
     * The focused tile's rect in root coordinates as {@link #onTileFocused} last fitted the glass to it. The size
     * alone cannot say whether the glass is on its tile: a cold start can run onTileFocused once the tile has its
     * final width but before the grid has its top padding, which leaves the right size at the old Y.
     */
    private final Rect glassCardRect = new Rect();
    private boolean glassShown;
    private final Rect tileRect = new Rect();
    private final Rect revealRect = new Rect();
    // Static so they survive the activity being destroyed while another app is open (low-memory TVs,
    // or Developer options → "Don't keep activities"); they only reset when the process dies.
    private static int lastFocused = 0;
    /** App of the last focused tile, so focus follows it when the app list changes. */
    private static String lastFocusedKey;
    private float density;
    /** Module cards (res/values/config.xml, module_cards): discovered on resume, shown only after the owner's Show. */
    private boolean moduleCards;
    /** config settings_key_keycodes / settings_key_panel, so the Settings button works on Home without HomeKeyService. */
    private int[] settingsKeycodes = new int[0];
    private boolean settingsKeyPanel;
    private boolean settingsKeyClearTask;
    /** Calmer motion for weak GPUs (config.xml, reduced_motion): stiff spring, short fades, no replay. */
    private boolean reducedMotion;
    /** config.xml dock_row: the first row is a separate dock (band, parked low, top shelf) rather than plain grid. */
    private boolean dockRow;
    private DockDecoration dockDecoration;
    /** config single_row: every app in the dock's row, scrolling sideways, no grid below. */
    private boolean singleRow;
    /** The highlight springs past its target (config.xml, focus_overshoot); false goes straight there. */
    private boolean focusOvershoot;
    /** Festive skin from the theme (see Festival); applied while it is active today. */
    private Festival festival = Festival.NONE;
    private boolean festive;
    /** The network pill's festive light: the diya, or the jack-o'-lantern for Halloween. */
    private FestiveLamp lamp;
    private BellDrawable bell;
    private MarigoldDrawable marigold;
    private int greetingColor;
    /** The day the petal shower last played, so it greets the first Home of each day only. */
    private static LocalDate lastPetalShower;
    /** boot_to_live_tv: open the Live TV app on the first Home of each boot. */
    private boolean bootToLiveTv;
    /** The input in the Live TV tile's launch_actions ("input:<id>"), opened at power-on instead of the Live TV app. */
    private String bootInputId;
    /** open_on_start_choice: the app picked in Launcher settings may open on the first Home of each boot. */
    private boolean openOnStartChoice;
    /** open_on_start_network_wait, in ms; the boot's app while it waits for the network, and until when. */
    private long openOnStartWaitMs;
    /** open_on_start_on_wake: wakeReceiver is registered for this activity's life. */
    private boolean openOnStartOnWake;
    private volatile Intent startPending;
    private long startDeadline;
    /** Opens the boot's app once the network is validated (networkCallback posts this) or the wait is over. */
    private final Runnable openWhenOnline = new Runnable() {
        @Override
        public void run() {
            if (startPending == null) return;
            if (!OpenOnStart.opensNow(OpenOnStart.online(MainActivity.this), SystemClock.elapsedRealtime(),
                    startDeadline)) return;
            handler.removeCallbacks(this);   // the deadline's run, when the network came first
            Intent i = startPending;
            startPending = null;
            open(i);
        }
    };
    private final BroadcastReceiver wakeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            MotionFX.animateHomeWake(root);
            openStartAppOnWake();
        }
    };
    /** wait_storage: true until storage has mounted or the timeout fires, then false for the rest of the process. */
    private boolean waitingForStorage;
    private final Runnable storageTimeout = () -> onStorageMounted();
    private final BroadcastReceiver storageReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            onStorageMounted();
        }
    };
    /** hidden_apps as the adapter sees them (config.xml or a theme's config.json): a hidden app gets no card either. */
    private Set<String> hiddenApps = Collections.emptySet();
    /** library_excluded_apps: packages the App library catalogue never offers. */
    private Set<String> libraryExcludedApps = Collections.emptySet();
    private List<Cards.Card> cards = Collections.emptyList();
    /** The grid has been laid out and focused since the last resume; the card prompt waits for this. */
    private boolean tilesReady;
    private boolean settingsRecreationPending;
    private Dialog cardPrompt;
    /** Set when a decision could not be saved: no more prompts until the next resume, instead of asking in a loop. */
    private boolean promptsPaused;
    /** Between onStop and onStart: Home was fully covered by an app, not just by the translucent quick panel. */
    private boolean stopped;
    /** Between onStart and onStop: Home is (at least partly) on screen. */
    private boolean started;
    /**
     * Between onResume and onPause: Home is in front. The idle clock only runs then; a key's ACTION_UP can still
     * reach Home after onPause, when that key opened another app, and must not start the clock over the app.
     */
    private boolean resumed;
    /** Some Home between onResume and onPause, for HomeKeyService's second look after a stock_home_redirect. */
    static volatile boolean inFront;
    /** Rebuild the tiles on the way back to Home only when apps changed meanwhile (TileRefresh). */
    private final TileRefresh tileRefresh = new TileRefresh();
    /** PackageManager's change counter at the last rebuild, to catch a package broadcast that never arrived. */
    private int packageSequence;
    /** The Inputs or Module cards dropdown while one is open, so onPause can close it. */
    private PopupWindow openPopup;
    /** Reorder mode is on (top-bar button). */
    private boolean reordering;
    /** Key of the tile being carried in reorder mode, or null. */
    private String movingKey;
    /** Tile order when reorder mode started, to save only when something moved. */
    private List<String> orderAtStart;
    /**
     * fill_dock false: tiles in the dock when reorder mode started, plus those carried or swapped into it since
     * (#499). A grid app that only slid into a free slot, which reorder mode does not show, is not one of them.
     */
    private Set<String> dockInSession;
    /** fill_dock false: how many dock slots held an app when reorder mode started. */
    private int dockedAtStart;
    private View btnReorder;
    /** dock_apps as loaded (config.xml or a theme): a saved Order only applies while these are unchanged. */
    private List<String> dockApps;
    /** fill_dock false: the dock can have empty slots, which reorder mode leaves out and restores afterwards. */
    private boolean fillDockLeavesSlots;
    /** Edit-dock mode (Settings menu): a reorder session that swaps one chosen app into one dock place. */
    private boolean dockEditing;
    /** Dock place being changed in edit-dock mode, or -1 while the place is still being chosen. */
    private int dockEditSlot = -1;
    /** Tile menu's "Add to dock": the app waiting for a dock place in edit-dock mode, or null. */
    private String dockEditAppKey;
    private AppLibraryDialog appLibrary;
    private boolean appLibrarySelection;
    private boolean libraryOkOpens;
    private boolean libraryFocusPending;
    private RecyclerView.OnScrollListener pendingFocusScroll;

    private final Handler handler = new Handler(Looper.getMainLooper());
    /** Refreshes the network pill when the connection changes: at boot Wi-Fi often connects after Home is shown. */
    private final ConnectivityManager.NetworkCallback networkCallback = new ConnectivityManager.NetworkCallback() {
        @Override
        public void onAvailable(@NonNull Network network) {
            handler.post(MainActivity.this::updateWifiLabel);
        }

        @Override
        public void onLost(@NonNull Network network) {
            handler.post(MainActivity.this::updateWifiLabel);
        }

        /** wifi_status_warnings follows validation; signal-strength updates also land here, so skip those. */
        private boolean lastValidated;

        @Override
        public void onCapabilitiesChanged(@NonNull Network network, @NonNull NetworkCapabilities caps) {
            boolean validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
            // open_on_start_network_wait: the boot's app opens on the first validated network.
            if (validated && startPending != null) handler.post(openWhenOnline);
            if (validated == lastValidated) return;
            lastValidated = validated;
            if (wifiNoInternetTint != null) handler.post(MainActivity.this::updateWifiLabel);
        }
    };
    /** Shows the Inputs pill once the TV registers an input: at boot HDMI inputs can appear after Home is shown. */
    private final TvInputManager.TvInputCallback inputCallback = new TvInputManager.TvInputCallback() {
        @Override
        public void onInputAdded(String inputId) {
            updateInputsButton();
        }

        @Override
        public void onInputRemoved(String inputId) {
            updateInputsButton();
        }
    };
    /** Listens for any VPN coming up or going down, even one this app's traffic is excluded from. */
    private final ConnectivityManager.NetworkCallback vpnCallback = new ConnectivityManager.NetworkCallback() {
        @Override
        public void onAvailable(@NonNull Network network) {
            handler.post(MainActivity.this::updateWifiLabel);
        }

        @Override
        public void onLost(@NonNull Network network) {
            handler.post(MainActivity.this::updateWifiLabel);
        }
    };
    private final IntentFilter packageFilter = new IntentFilter();
    private final BroadcastReceiver packageReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            // Updates send REMOVED followed by ADDED; keep the tile until the new APK is ready.
            if (Intent.ACTION_PACKAGE_REMOVED.equals(intent.getAction())
                    && intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return;
            if (Intent.ACTION_PACKAGE_ADDED.equals(intent.getAction()) && intent.getData() != null) {
                String addedPkg = intent.getData().getSchemeSpecificPart();
                if (addedPkg != null && !addedPkg.isEmpty() && TvChannels.isPkgEnabled(context, addedPkg)) {
                    TvChannels.initializePackageChannels(context, addedPkg);
                    if (tvChannels != null) {
                        handler.postDelayed(() -> {
                            if (tvChannels != null && !stopped) tvChannels.load(MainActivity.this::applyChannels);
                        }, 2500L);
                    }
                }
            }
            // In the background this only marks the tiles stale; onResume rebuilds them once.
            if (!tileRefresh.onPackagesChanged()) return;
            reloadApps(false);
            if (tvChannels != null) tvChannels.load(MainActivity.this::applyChannels);
            if (appLibrary != null) appLibrary.refresh();
        }
    };
    // Right after boot the clock is often wrong until network time arrives; don't wait a minute to catch up.
    private final IntentFilter timeFilter = new IntentFilter(Intent.ACTION_TIME_CHANGED);
    private final BroadcastReceiver timeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            updateClockVisibility();
            clockRefresh.start();   // the wall clock was set: line the redraw up with the new minute
        }
    };
    /** Keeps the Home clocks moving on Android before 12 when the firmware stops ACTION_TIME_TICK (see ClockRefresh). */
    private ClockRefresh clockRefresh;
    private final Runnable minuteTick = new Runnable() {
        @Override
        public void run() {
            updateGreeting();
            updatePanel();
            if (tvChannels != null && !singleRow) tvChannels.refreshEpg();
            // The pill follows the network callbacks and each return to Home; only the festive light follows the
            // signal level, so only it needs this minute's binder calls (about 7 ms on the UI thread).
            if (festive) updateWifiLabel();
            sky.update();
            wallpaperPlayer.update();
            handler.postDelayed(this, MINUTE_MS);
        }
    };

    private java.util.Map<Integer, String> homeAppKeys = java.util.Collections.emptyMap();
    /** clock_format, for the race panel's session times (the TextClocks take it in onCreate). */
    private String clockFormat = "system";
    private java.util.Map<Integer, String> homeHoldAppKeys = java.util.Collections.emptyMap();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        density = getResources().getDisplayMetrics().density;
        // config.xml, overlaid by config.json from a pushed theme (see Config and tools/theme.sh).
        Config cfg = Config.load(this);
        homeAppKeys = RemoteKeys.parseAppKeys(cfg.appKeys);
        clockFormat = cfg.clockFormat;
        ClockFormat.apply(getWindow().getDecorView(), clockFormat);
        homeHoldAppKeys = RemoteKeys.parseHoldAppKeys(cfg.appKeys);
        appLibrarySelection = cfg.appLibrarySelection;
        libraryOkOpens = cfg.libraryOkOpens;
        // restore_key_services: after a force stop, put back the remote's accessibility helpers that Android took
        // off the list (needs WRITE_SECURE_SETTINGS, granted by build-and-install with RESTORE_KEY_SERVICES=1).
        if (cfg.restoreKeyServices) ServiceRepair.restore(this);
        settingsRevision = settingsRevision();
        applyViewInputsHandler(cfg.handleViewInputs);
        settingsKeycodes = cfg.settingsKeycodes;
        settingsKeyPanel = cfg.settingsKeyPanel;
        settingsKeyClearTask = cfg.settingsKeyClearTask;
        HomeKeyService.powerMenuViaSettings = cfg.powerMenuViaSettings;
        COLUMNS = cfg.columns;
        animations = cfg.animations;
        advancedEffects = cfg.animations && cfg.advancedEffects;
        reducedMotion = cfg.reducedMotion;
        dockRow = cfg.dockRow;
        singleRow = cfg.singleRow;
        focusOvershoot = cfg.focusOvershoot;
        festival = cfg.festival;
        festive = festival.active(LocalDate.now());
        liveTvPkg = cfg.liveTvPackage;
        homeIgnoreChannelKeys = cfg.homeIgnoreChannelKeys;
        idleClockMs = cfg.homeIdleClockMinutes * MINUTE_MS;
        backOpensClock = cfg.backOpensClock;
        bootToLiveTv = cfg.bootToLiveTv;
        bootInputId = LaunchActions.inputId(cfg.launchActions.get(cfg.liveTvPackage));
        openOnStartChoice = cfg.openOnStartChoice;
        openOnStartWaitMs = cfg.openOnStartNetworkWait * 1000L;
        openOnStartOnWake = OpenOnStart.onWake(cfg.openOnStartChoice, cfg.openOnStartOnWake);
        liveTvAction = cfg.liveTvAction;
        liveTvInputId = cfg.liveTvInputId;
        appLibraryEnabled = cfg.appLibrary;
        tileMenuEnabled = cfg.tileMenu;
        inputAction = cfg.inputAction;
        inputSources = cfg.inputSources;
        inputUriScheme = cfg.inputUriScheme;
        sourcePanelService = cfg.sourcePanelService;
        sourcePanelAction = cfg.sourcePanelAction;
        sourcePanelExtra = cfg.sourcePanelExtra;
        coocaaSources = cfg.coocaaSources;

        root = findViewById(R.id.root);
        Marquee.applyTree(root);
        root.setBackgroundColor(cfg.backgroundColor);
        // root fills the window with an opaque colour (Config keeps background_color opaque), so the window's own
        // black under it is a second full-screen fill on every frame for nothing. The starting window still uses
        // the theme's background, so launch looks the same.
        if (getWindow() != null) getWindow().setBackgroundDrawable(null);
        wallpaperPlayer = new WallpaperPlayer(this, root, cfg);
        sky = findViewById(R.id.sky);
        sky.setIntensity(cfg.skyIntensity);
        glass = findViewById(R.id.glass);
        glass.setStyle(cfg.glassStyle);
        if (festive) glass.setAccent(festival.accentColor());
        ambient = findViewById(R.id.ambient);
        // The glow is one bitmap, so its alpha can be applied while drawing it. Otherwise every frame of
        // a fade renders it into a full-screen offscreen buffer first.
        ambient.forceHasOverlappingRendering(false);
        ambientGlow = cfg.ambientGlow;
        glowSnap = cfg.glowSnap;
        appGlow = cfg.appGlow;
        if (!ambientGlow) ambient.setVisibility(View.GONE);
        heroName = findViewById(R.id.heroName);
        hero = findViewById(R.id.hero);
        // The hero is now a group (name, and the cinematic lines): without this every fade of the default
        // shelf would render it through an offscreen buffer first, as the glow above notes.
        hero.forceHasOverlappingRendering(false);
        heroMeta = findViewById(R.id.heroMeta);
        heroDots = findViewById(R.id.heroDots);
        heroArt = findViewById(R.id.heroArt);
        appBackdropPrev = findViewById(R.id.appBackdropPrev);
        appBackdrop = findViewById(R.id.appBackdrop);
        appBackdropScrim = findViewById(R.id.appBackdropScrim);
        if (appBackdropPrev != null) appBackdropPrev.forceHasOverlappingRendering(false);
        if (appBackdrop != null) appBackdrop.forceHasOverlappingRendering(false);
        appBackdropProvider = new AppBackdropProvider(this);
        cinematic = cfg.cinematicHome;
        glowStyle = cfg.glowStyle;
        heroDotsShown = cfg.cinematicDots;
        cinematicWhiteFocus = cfg.cinematicWhiteFocus;
        heroArtAlpha = cfg.cinematicArt / 100f;
        if (cinematic) setUpCinematicShelf(cfg.cinematicScrim);
        // dock_title false: the name above the dock (and the cinematic lines under it) never shows; the glow
        // still follows the dock.
        if (!cfg.dockTitle) hero.setVisibility(View.GONE);
        greeting = findViewById(R.id.greeting);
        clockBlock = findViewById(R.id.leftBlock);
        clockRefresh = new ClockRefresh(clockBlock);
        greetingColor = greeting.getCurrentTextColor();
        if (!cfg.showGreeting) greeting.setVisibility(View.GONE);
        // Keep the other header layouts as designed: their extra lines change the block's centre.
        if (!cfg.showGreeting && !cfg.dateBelowClock && !cfg.shamsiDate && !cfg.lunarDate
                && !cfg.topMenu && !getResources().getBoolean(R.bool.rtl_menu_bar)) {
            centerCompactHeader();
        }
        if (cfg.headerWhite) {
            // The clock's own white for the date and both header dividers so they stay identical.
            ((TextView) findViewById(R.id.date)).setTextColor(Color.WHITE);
            findViewById(R.id.clockDivider).setBackgroundColor(0x99FFFFFF);
            View wd = findViewById(R.id.weatherDivider);
            if (wd != null) wd.setBackgroundColor(0x99FFFFFF);
        }
        if (getResources().getBoolean(R.bool.rtl_menu_bar)) {
            // Center Hebrew greetings over the numeric time, independent of a visible AM/PM label. The clock's row
            // is watched too: date_below_clock can move the whole row right under a wider date.
            View clock = findViewById(R.id.clock);
            View clockRow = (View) clock.getParent();
            View.OnLayoutChangeListener centerGreeting = (v, l, t, right, bottom, ol, ot, or, ob) -> {
                ViewGroup.LayoutParams params = greeting.getLayoutParams();
                if (params.width != clock.getWidth()) {
                    params.width = clock.getWidth();
                    greeting.setLayoutParams(params);
                }
                greeting.setTranslationX(clockRow.getLeft() + clock.getLeft());
            };
            clock.addOnLayoutChangeListener(centerGreeting);
            clockRow.addOnLayoutChangeListener(centerGreeting);
        }
        TextView clockBoldView = findViewById(R.id.clock);
        if (clockBoldView != null) {
            try {
                android.graphics.Typeface gsf = getResources().getFont(R.font.google_sans_flex);
                clockBoldView.setTypeface(android.graphics.Typeface.create(gsf, 700, false));
            } catch (Throwable ignored) {
                clockBoldView.setTypeface(android.graphics.Typeface.create(
                        android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.BOLD));
            }
        }
        btnWifi = findViewById(R.id.btnWifi);
        shamsiDate = findViewById(R.id.shamsiDate);
        stats = findViewById(R.id.stats);
        raceCalendar = cfg.raceCalendar;
        racePanel = findViewById(R.id.racePanel);
        raceKicker = findViewById(R.id.raceKicker);
        raceHeadline = findViewById(R.id.raceHeadline);
        raceSessions = findViewById(R.id.raceSessions);
        raceWhen = findViewById(R.id.raceWhen);
        raceMatchup = findViewById(R.id.raceMatchup);
        raceLeagueLogo = findViewById(R.id.raceLeagueLogo);
        raceHomeLogo = findViewById(R.id.raceHomeLogo);
        raceAwayLogo = findViewById(R.id.raceAwayLogo);
        raceHomeName = findViewById(R.id.raceHomeName);
        raceAwayName = findViewById(R.id.raceAwayName);
        raceKickoffTime = findViewById(R.id.raceKickoffTime);
        raceKickoffDay = findViewById(R.id.raceKickoffDay);
        raceKickoffCountdown = findViewById(R.id.raceKickoffCountdown);
        widgetShelf = findViewById(R.id.widgetShelf);
        if (widgetShelf != null) {
            widgetShelf.setHorizontalFadingEdgeEnabled(true);
            widgetShelf.setFadingEdgeLength(Math.round(72 * density));
        }
        moviePanel = findViewById(R.id.moviePanel);
        movieKicker = findViewById(R.id.movieKicker);
        movieWidgetPoster = findViewById(R.id.movieWidgetPoster);
        movieWidgetTitle = findViewById(R.id.movieWidgetTitle);
        movieWidgetMeta = findViewById(R.id.movieWidgetMeta);
        movieWidgetWatch = findViewById(R.id.movieWidgetWatch);
        moviePager = findViewById(R.id.moviePager);
        movieHint = findViewById(R.id.movieHint);
        monitorPanel = findViewById(R.id.monitorPanel);
        monitorBar = findViewById(R.id.monitorBar);
        monitorChart = findViewById(R.id.monitorChart);
        monitorKicker = findViewById(R.id.monitorKicker);
        monitorTotal = findViewById(R.id.monitorTotal);
        monitorEmptyText = findViewById(R.id.monitorEmptyText);
        monitorItem1 = findViewById(R.id.monitorItem1);
        monitorItem2 = findViewById(R.id.monitorItem2);
        monitorItem3 = findViewById(R.id.monitorItem3);
        monitorDot1 = findViewById(R.id.monitorDot1);
        monitorDot2 = findViewById(R.id.monitorDot2);
        monitorDot3 = findViewById(R.id.monitorDot3);
        monitorRow1 = findViewById(R.id.monitorRow1);
        monitorRow2 = findViewById(R.id.monitorRow2);
        monitorRow3 = findViewById(R.id.monitorRow3);
        monitorVal1 = findViewById(R.id.monitorVal1);
        monitorVal2 = findViewById(R.id.monitorVal2);
        monitorVal3 = findViewById(R.id.monitorVal3);
        monitorTrack1 = findViewById(R.id.monitorTrack1);
        monitorTrack2 = findViewById(R.id.monitorTrack2);
        monitorTrack3 = findViewById(R.id.monitorTrack3);
        monitorFill1 = findViewById(R.id.monitorFill1);
        monitorFill2 = findViewById(R.id.monitorFill2);
        monitorFill3 = findViewById(R.id.monitorFill3);
        monitorRem1 = findViewById(R.id.monitorRem1);
        monitorRem2 = findViewById(R.id.monitorRem2);
        monitorRem3 = findViewById(R.id.monitorRem3);
        monitorPager = findViewById(R.id.monitorPager);
        monitorHint = findViewById(R.id.monitorHint);
        styleMonitorTrack(monitorTrack1);
        styleMonitorTrack(monitorTrack2);
        styleMonitorTrack(monitorTrack3);
        raceHint = findViewById(R.id.raceHint);
        if (movieWidgetPoster != null) {
            GradientDrawable posterBg = new GradientDrawable();
            posterBg.setCornerRadius(10 * density);
            posterBg.setColor(0xFF1A2233);
            movieWidgetPoster.setBackground(posterBg);
            movieWidgetPoster.setClipToOutline(true);
        }
        teamLogos = new TeamLogos(this, handler);
        liveMatchScores = new LiveMatchScores();
        bwfWorldTour = new BwfWorldTour(this);
        tmdbCatalog = TmdbCatalog.get(this);
        tmdbCatalog.refreshHighlightsIfNeeded(handler, this::updateMoviePanel);
        livePreview = findViewById(R.id.livePreview);
        livePreviewVeil = findViewById(R.id.livePreviewVeil);
        if (livePreview != null) {
            livePreview.setFocusable(false);
            livePreview.setFocusableInTouchMode(false);
            livePreview.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            livePreview.setCallback(new android.media.tv.TvView.TvInputCallback() {
                @Override
                public void onVideoAvailable(String inputId) {
                    android.util.Log.i("TvHomePreview", "Live preview video available: " + inputId);
                    handler.post(() -> {
                        if (!livePreviewActive) return;
                        try {
                            livePreview.setStreamVolume(livePreviewVolume);
                        } catch (Throwable ignored) {
                        }
                        handler.postDelayed(() -> {
                            if (!livePreviewActive || livePreview == null) return;
                            try {
                                livePreview.setStreamVolume(livePreviewVolume);
                            } catch (Throwable ignored) {
                            }
                        }, 400L);
                        clearAppBackdrop();
                        if (heroArt != null) heroArt.animate().alpha(0f).setDuration(220).start();
                        if (ambient != null) ambient.animate().alpha(0f).setDuration(220).start();
                        applyPreviewVeilStyle();
                    });
                }

                @Override
                public void onVideoUnavailable(String inputId, int reason) {
                    android.util.Log.i("TvHomePreview", "Live preview unavailable reason=" + reason);
                }

                @Override
                public void onConnectionFailed(String inputId) {
                    android.util.Log.w("TvHomePreview", "Live preview connection failed: " + inputId);
                    handler.post(MainActivity.this::stopSparklePreview);
                }

                @Override
                public void onDisconnected(String inputId) {
                    android.util.Log.w("TvHomePreview", "Live preview disconnected: " + inputId);
                }
            });
        }
        raceBar = findViewById(R.id.raceBar);
        racePager = findViewById(R.id.racePager);
        prayerPanel = findViewById(R.id.prayerPanel);
        if (racePanel instanceof LiquidGlassWidgetLayout) {
            ((LiquidGlassWidgetLayout) racePanel).setLiquidAccent(0x1838BDF8, 0x08E0F2FE, 0.18f);
        }
        if (racePanel != null) {
            racePanel.setOnClickListener(v ->
                    MotionFX.openHub(MainActivity.this, new Intent(MainActivity.this, SportsHubActivity.class), v));
            racePanel.setOnLongClickListener(v -> {
                stepSportsCard(1);
                return true;
            });
            racePanel.setOnFocusChangeListener((v, hasFocus) -> {
                if (hasFocus) {
                    lastFocusedWidgetId = R.id.racePanel;
                    hideGlass();
                    stopSparklePreview();
                    if (widgetShelf != null) widgetShelf.smoothScrollTo(0, 0);
                }
                v.setTranslationZ(hasFocus ? 8f * density : 0f);
                if (raceHint != null) {
                    raceHint.setTextColor(hasFocus ? 0xFFFFFFFF : 0xCCFFFFFF);
                }
                v.invalidate();
                float s = hasFocus ? 1.02f : 1f;
                v.animate().scaleX(s).scaleY(s).setDuration(130).start();
            });
            racePanel.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    focusLastTopHeader(calendarHeader != null && calendarHeader.getVisibility() == View.VISIBLE
                            ? calendarHeader : weatherHeader);
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (sparkleShelf != null && sparkleShelf.getVisibility() == View.VISIBLE
                            && sparkleShelfAdapter.getItemCount() > 0) {
                        focusSparkleShelf();
                    } else {
                        focusTile(singleRow ? lastFocused
                            : (dockRow && adapter != null && adapter.dockFilled() > 0
                                    ? Math.max(0, Math.min(lastDockSlot, adapter.dockFilled() - 1))
                                    : lastFocused));
                    }
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (nowPlayingCard != null && nowPlayingCard.getVisibility() == View.VISIBLE) {
                        hideGlass();
                        View[] btns = nowPlaying.controlButtons();
                        View firstBtn = (btns != null && btns.length > 0 && btns[0] != null)
                                ? btns[0] : nowPlaying.preferredFocusTarget();
                        firstBtn.requestFocus();
                    } else if (prayerPanel != null && prayerPanel.getVisibility() == View.VISIBLE) {
                        hideGlass();
                        prayerPanel.requestFocus();
                    } else if (moviePanel != null && moviePanel.getVisibility() == View.VISIBLE) {
                        hideGlass();
                        moviePanel.requestFocus();
                    }
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_CHANNEL_UP || keyCode == KeyEvent.KEYCODE_MEDIA_NEXT) {
                    stepSportsCard(1);
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_CHANNEL_DOWN || keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
                    stepSportsCard(-1);
                    return true;
                }
                return keyCode == KeyEvent.KEYCODE_DPAD_LEFT;
            });
        }
        if (prayerPanel instanceof LiquidGlassWidgetLayout) {
            ((LiquidGlassWidgetLayout) prayerPanel).setLiquidAccent(0x184ADE80, 0x08FEF3C7, 0.82f);
        }
        if (prayerPanel != null) {
            prayerPanel.setOnClickListener(v ->
                    MotionFX.openHub(MainActivity.this, new Intent(MainActivity.this, PrayerHubActivity.class), v));
            prayerPanel.setOnLongClickListener(v -> { stepPrayerSlide(1); return true; });
            prayerPanel.setOnFocusChangeListener((v, hasFocus) -> {
                if (hasFocus) {
                    lastFocusedWidgetId = R.id.prayerPanel;
                    hideGlass();
                    stopSparklePreview();
                    centerInWidgetShelf(prayerPanel);
                }
                v.setTranslationZ(hasFocus ? 8f * density : 0f);
                if (prayerHint != null) {
                    prayerHint.setTextColor(hasFocus ? 0xFFFFFFFF : 0xCCFFFFFF);
                }
                v.invalidate();
                float s = hasFocus ? 1.02f : 1f;
                v.animate().scaleX(s).scaleY(s).setDuration(130).start();
            });
            prayerPanel.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    focusLastTopHeader(btnControlCenter != null && btnControlCenter.getVisibility() == View.VISIBLE
                            ? btnControlCenter : firstTopButton());
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (sparkleShelf != null && sparkleShelf.getVisibility() == View.VISIBLE
                            && sparkleShelfAdapter.getItemCount() > 0) {
                        focusSparkleShelf();
                    } else {
                        focusTile(singleRow ? lastFocused
                            : (dockRow && adapter != null && adapter.dockFilled() > 0
                                    ? Math.max(0, Math.min(lastDockSlot, adapter.dockFilled() - 1))
                                    : lastFocused));
                    }
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    if (nowPlayingCard != null && nowPlayingCard.getVisibility() == View.VISIBLE) {
                        hideGlass();
                        View[] btns = nowPlaying.controlButtons();
                        View lastBtn = (btns != null && btns.length > 0 && btns[btns.length - 1] != null)
                                ? btns[btns.length - 1] : nowPlaying.preferredFocusTarget();
                        lastBtn.requestFocus();
                    } else if (racePanel != null && racePanel.getVisibility() == View.VISIBLE) {
                        hideGlass();
                        if (widgetShelf != null) widgetShelf.smoothScrollTo(0, 0);
                        racePanel.requestFocus();
                    }
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (moviePanel != null && moviePanel.getVisibility() == View.VISIBLE) {
                        hideGlass();
                        moviePanel.requestFocus();
                    }
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_CHANNEL_UP || keyCode == KeyEvent.KEYCODE_MEDIA_NEXT) {
                    stepPrayerSlide(1);
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_CHANNEL_DOWN || keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
                    stepPrayerSlide(-1);
                    return true;
                }
                return false;
            });
        }
        if (moviePanel instanceof LiquidGlassWidgetLayout) {
            ((LiquidGlassWidgetLayout) moviePanel).setLiquidAccent(0x22F472B6, 0x0AFEF3C7, 0.22f);
        }
        if (moviePanel != null) {
            moviePanel.setOnClickListener(v -> openMovieHubItem(movieCurrentItem));
            moviePanel.setOnLongClickListener(v -> {
                stepMovieCard(1);
                return true;
            });
            moviePanel.setOnFocusChangeListener((v, hasFocus) -> {
                if (hasFocus) {
                    lastFocusedWidgetId = R.id.moviePanel;
                    hideGlass();
                    stopSparklePreview();
                    centerInWidgetShelf(moviePanel);
                }
                v.setTranslationZ(hasFocus ? 8f * density : 0f);
                if (movieHint != null) {
                    movieHint.setTextColor(hasFocus ? 0xFFFFFFFF : 0xCCFFFFFF);
                }
                v.invalidate();
                float s = hasFocus ? 1.02f : 1f;
                v.animate().scaleX(s).scaleY(s).setDuration(130).start();
            });
            moviePanel.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    focusLastTopHeader(btnControlCenter != null && btnControlCenter.getVisibility() == View.VISIBLE
                            ? btnControlCenter : firstTopButton());
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (sparkleShelf != null && sparkleShelf.getVisibility() == View.VISIBLE
                            && sparkleShelfAdapter.getItemCount() > 0) {
                        focusSparkleShelf();
                    } else {
                        focusTile(singleRow ? lastFocused
                            : (dockRow && adapter != null && adapter.dockFilled() > 0
                                    ? Math.max(0, Math.min(lastDockSlot, adapter.dockFilled() - 1))
                                    : lastFocused));
                    }
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    if (prayerPanel != null && prayerPanel.getVisibility() == View.VISIBLE) {
                        hideGlass();
                        prayerPanel.requestFocus();
                    } else if (nowPlayingCard != null && nowPlayingCard.getVisibility() == View.VISIBLE) {
                        hideGlass();
                        View[] btns = nowPlaying.controlButtons();
                        View lastBtn = (btns != null && btns.length > 0 && btns[btns.length - 1] != null)
                                ? btns[btns.length - 1] : nowPlaying.preferredFocusTarget();
                        lastBtn.requestFocus();
                    } else if (racePanel != null && racePanel.getVisibility() == View.VISIBLE) {
                        hideGlass();
                        if (widgetShelf != null) widgetShelf.smoothScrollTo(0, 0);
                        racePanel.requestFocus();
                    }
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (monitorPanel != null && monitorPanel.getVisibility() == View.VISIBLE) {
                        hideGlass();
                        monitorPanel.requestFocus();
                    }
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_CHANNEL_UP || keyCode == KeyEvent.KEYCODE_MEDIA_NEXT) {
                    stepMovieCard(1);
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_CHANNEL_DOWN || keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
                    stepMovieCard(-1);
                    return true;
                }
                return false;
            });
        }
        if (monitorPanel instanceof LiquidGlassWidgetLayout) {
            ((LiquidGlassWidgetLayout) monitorPanel).setLiquidAccent(0x2038BDF8, 0x10A855F7, 0.35f);
        }
        if (monitorPanel != null) {
            monitorPanel.setOnClickListener(v -> {
                Intent mi = new Intent(MainActivity.this, SystemMonitorActivity.class);
                mi.putExtra(SystemMonitorActivity.EXTRA_TAB, monitorSlide);
                MotionFX.openHub(MainActivity.this, mi, v);
            });
            monitorPanel.setOnLongClickListener(v -> {
                stepMonitorCard(1);
                return true;
            });
            monitorPanel.setOnFocusChangeListener((v, hasFocus) -> {
                if (hasFocus) {
                    lastFocusedWidgetId = R.id.monitorPanel;
                    hideGlass();
                    stopSparklePreview();
                    if (widgetShelf != null) {
                        widgetShelf.post(() -> {
                            int pad = Math.round(58f * density);
                            int target = Math.max(0, v.getRight() + pad - widgetShelf.getWidth());
                            widgetShelf.smoothScrollTo(target, 0);
                        });
                    }
                }
                v.setTranslationZ(hasFocus ? 8f * density : 0f);
                if (monitorHint != null) {
                    monitorHint.setTextColor(hasFocus ? 0xFFFFFFFF : 0xCCFFFFFF);
                }
                v.invalidate();
                float s = hasFocus ? 1.02f : 1f;
                v.animate().scaleX(s).scaleY(s).setDuration(130).start();
            });
            monitorPanel.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    View fallback = btnSettingsView != null && btnSettingsView.getVisibility() == View.VISIBLE
                            ? btnSettingsView
                            : (btnControlCenter != null && btnControlCenter.getVisibility() == View.VISIBLE
                                    ? btnControlCenter : firstTopButton());
                    focusLastTopHeader(fallback);
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (sparkleShelf != null && sparkleShelf.getVisibility() == View.VISIBLE
                            && sparkleShelfAdapter.getItemCount() > 0) {
                        focusSparkleShelf();
                    } else {
                        focusTile(singleRow ? lastFocused
                            : (dockRow && adapter != null && adapter.dockFilled() > 0
                                    ? Math.max(0, Math.min(lastDockSlot, adapter.dockFilled() - 1))
                                    : lastFocused));
                    }
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    if (moviePanel != null && moviePanel.getVisibility() == View.VISIBLE) {
                        hideGlass();
                        moviePanel.requestFocus();
                    } else if (prayerPanel != null && prayerPanel.getVisibility() == View.VISIBLE) {
                        hideGlass();
                        prayerPanel.requestFocus();
                    } else if (nowPlayingCard != null && nowPlayingCard.getVisibility() == View.VISIBLE) {
                        hideGlass();
                        View[] btns = nowPlaying.controlButtons();
                        View lastBtn = (btns != null && btns.length > 0 && btns[btns.length - 1] != null)
                                ? btns[btns.length - 1] : nowPlaying.preferredFocusTarget();
                        lastBtn.requestFocus();
                    } else if (racePanel != null && racePanel.getVisibility() == View.VISIBLE) {
                        hideGlass();
                        if (widgetShelf != null) widgetShelf.smoothScrollTo(0, 0);
                        racePanel.requestFocus();
                    }
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_CHANNEL_UP || keyCode == KeyEvent.KEYCODE_MEDIA_NEXT) {
                    stepMonitorCard(1);
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_CHANNEL_DOWN || keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
                    stepMonitorCard(-1);
                    return true;
                }
                return keyCode == KeyEvent.KEYCODE_DPAD_RIGHT;
            });
        }
        prayerScheduleGroup = findViewById(R.id.prayerScheduleGroup);
        prayerAyahGroup = findViewById(R.id.prayerAyahGroup);
        prayerHusnaGroup = findViewById(R.id.prayerHusnaGroup);
        prayerQuoteGroup = findViewById(R.id.prayerQuoteGroup);
        prayerAyahScroll = findViewById(R.id.prayerAyahScroll);
        prayerHusnaScroll = findViewById(R.id.prayerHusnaScroll);
        prayerQuoteScroll = findViewById(R.id.prayerQuoteScroll);
        prayerBar = findViewById(R.id.prayerBar);
        prayerAyahBar = findViewById(R.id.prayerAyahBar);
        prayerHusnaBar = findViewById(R.id.prayerHusnaBar);
        prayerQuoteBar = findViewById(R.id.prayerQuoteBar);
        prayerKicker = findViewById(R.id.prayerKicker);
        prayerHeadline = findViewById(R.id.prayerHeadline);
        prayerCountdown = findViewById(R.id.prayerCountdown);
        prayerPillsRow = findViewById(R.id.prayerPillsRow);
        prayerAyahKicker = findViewById(R.id.prayerAyahKicker);
        prayerAyahArabic = findViewById(R.id.prayerAyahArabic);
        prayerAyahTranslation = findViewById(R.id.prayerAyahTranslation);
        prayerHusnaKicker = findViewById(R.id.prayerHusnaKicker);
        prayerHusnaTitle = findViewById(R.id.prayerHusnaTitle);
        prayerHusnaMeaning = findViewById(R.id.prayerHusnaMeaning);
        prayerHusnaArabic = findViewById(R.id.prayerHusnaArabic);
        prayerQuoteKicker = findViewById(R.id.prayerQuoteKicker);
        prayerQuoteBadge = findViewById(R.id.prayerQuoteBadge);
        prayerQuoteText = findViewById(R.id.prayerQuoteText);
        prayerQuoteSource = findViewById(R.id.prayerQuoteSource);
        prayerPager = findViewById(R.id.prayerPager);
        prayerHint = findViewById(R.id.prayerHint);
        prayerHome = new PrayerHome(this, handler, this::updatePrayerPanel);
        prayerCompact = findViewById(R.id.prayerCompact);
        prayerCompactBar = findViewById(R.id.prayerCompactBar);
        prayerCompactText = findViewById(R.id.prayerCompactText);
        nowPlayingCard = findViewById(R.id.nowPlayingCard);
        if (prayerCompact != null) prayerCompact.setVisibility(View.GONE);
        nowPlaying = new NowPlaying(this, handler, nowPlayingCard, show -> updatePrayerPanel());
        View[] npBtns = nowPlaying.controlButtons();
        for (int bi = 0; bi < npBtns.length; bi++) {
            View b = npBtns[bi];
            if (b == null) continue;
            final int idx = bi;
            b.setOnFocusChangeListener((v, hasFocus) -> {
                if (hasFocus) {
                    lastFocusedWidgetId = R.id.nowPlayingCard;
                    lastNowPlayingBtnIdx = idx;
                    hideGlass();
                    stopSparklePreview();
                    centerInWidgetShelf(nowPlayingCard);
                }
                nowPlayingCard.setTranslationZ(hasFocus ? 8f * density : 0f);
                int fg = hasFocus ? 0xFF0A0D14 : Color.WHITE;
                if (v instanceof TextView) {
                    TextView tv = (TextView) v;
                    tv.setTextColor(fg);
                    if (Build.VERSION.SDK_INT >= 23) {
                        tv.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(fg));
                    }
                } else if (v instanceof ImageView) {
                    ((ImageView) v).setImageTintList(android.content.res.ColorStateList.valueOf(fg));
                }
                float s = hasFocus ? 1.07f : 1f;
                v.animate().scaleX(s).scaleY(s).setDuration(120).start();
            });
            b.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    focusLastTopHeader(btnControlCenter != null && btnControlCenter.getVisibility() == View.VISIBLE
                            ? btnControlCenter : firstTopButton());
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (sparkleShelf != null && sparkleShelf.getVisibility() == View.VISIBLE
                            && sparkleShelfAdapter.getItemCount() > 0) {
                        focusSparkleShelf();
                    } else {
                        focusTile(singleRow ? lastFocused
                            : (dockRow && adapter != null && adapter.dockFilled() > 0
                                    ? Math.max(0, Math.min(lastDockSlot, adapter.dockFilled() - 1))
                                    : lastFocused));
                    }
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    if (idx > 0 && npBtns[idx - 1] != null) {
                        npBtns[idx - 1].requestFocus();
                    } else if (racePanel != null && racePanel.getVisibility() == View.VISIBLE) {
                        hideGlass();
                        if (widgetShelf != null) widgetShelf.smoothScrollTo(0, 0);
                        racePanel.requestFocus();
                    }
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (idx + 1 < npBtns.length && npBtns[idx + 1] != null) {
                        npBtns[idx + 1].requestFocus();
                    } else if (prayerPanel != null && prayerPanel.getVisibility() == View.VISIBLE) {
                        hideGlass();
                        prayerPanel.requestFocus();
                    } else if (moviePanel != null && moviePanel.getVisibility() == View.VISIBLE) {
                        hideGlass();
                        moviePanel.requestFocus();
                    }
                    return true;
                }
                return false;
            });
        }
        calendarHeader = findViewById(R.id.calendarHeader);
        calendarFocusUnderline = findViewById(R.id.calendarFocusUnderline);
        if (calendarFocusUnderline != null) {
            GradientDrawable cbg = new GradientDrawable();
            cbg.setCornerRadius(2f * density);
            cbg.setColor(0xFFFFFFFF);
            calendarFocusUnderline.setBackground(cbg);
            calendarFocusUnderline.setScaleX(0.25f);
            calendarFocusUnderline.setAlpha(0f);
        }
        if (calendarHeader != null) {
            calendarHeader.setOnClickListener(v ->
                    MotionFX.openHub(MainActivity.this, new Intent(MainActivity.this, CalendarHubActivity.class), v));
            calendarHeader.setOnFocusChangeListener((v, focused) -> {
                if (focused) {
                    hideGlass();
                    stopSparklePreview();
                }
                if (calendarFocusUnderline != null) {
                    calendarFocusUnderline.animate().cancel();
                    calendarFocusUnderline.animate()
                            .alpha(focused ? 1f : 0f)
                            .scaleX(focused ? 1f : 0.25f)
                            .setDuration(150L)
                            .start();
                }
            });
            calendarHeader.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_LEFT) return true;
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (weatherHeader != null && weatherHeader.getVisibility() == View.VISIBLE && weatherHeader.requestFocus()) {
                        v.playSoundEffect(SoundEffectConstants.NAVIGATION_RIGHT);
                    } else {
                        View firstTop = firstTopButton();
                        if (firstTop != null && firstTop.requestFocus()) {
                            v.playSoundEffect(SoundEffectConstants.NAVIGATION_RIGHT);
                        }
                    }
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (focusLastWidget()) {
                        return true;
                    } else if (sparkleShelf != null && sparkleShelf.getVisibility() == View.VISIBLE
                            && sparkleShelfAdapter.getItemCount() > 0) {
                        focusSparkleShelf();
                    } else {
                        focusTile(singleRow ? lastFocused
                            : (dockRow && adapter != null && adapter.dockFilled() > 0
                                    ? Math.max(0, Math.min(lastDockSlot, adapter.dockFilled() - 1))
                                    : lastFocused));
                    }
                    return true;
                }
                return false;
            });
        }
        weatherHeader = findViewById(R.id.weatherHeader);
        weatherFocusUnderline = findViewById(R.id.weatherFocusUnderline);
        weatherIcon = findViewById(R.id.weatherIcon);
        weatherTemp = findViewById(R.id.weatherTemp);
        weatherCond = findViewById(R.id.weatherCond);
        weatherAqiBadge = findViewById(R.id.weatherAqiBadge);
        weatherSub = findViewById(R.id.weatherSub);
        weatherDivider = findViewById(R.id.weatherDivider);
        if (weatherFocusUnderline != null) {
            GradientDrawable ubg = new GradientDrawable();
            ubg.setCornerRadius(2f * density);
            ubg.setColor(0xFFFFFFFF);
            weatherFocusUnderline.setBackground(ubg);
            weatherFocusUnderline.setScaleX(0.25f);
            weatherFocusUnderline.setAlpha(0f);
        }
        if (weatherHeader != null) {
            weatherHeader.setOnClickListener(v ->
                    MotionFX.openHub(MainActivity.this, new Intent(MainActivity.this, WeatherForecastActivity.class), v));
            weatherHeader.setOnLongClickListener(v -> {
                BmkgQuakeMonitor.showLatestNow(MainActivity.this);
                return true;
            });
            weatherHeader.setOnFocusChangeListener((v, focused) -> {
                if (focused) {
                    hideGlass();
                    stopSparklePreview();
                }
                if (weatherFocusUnderline != null) {
                    weatherFocusUnderline.animate().cancel();
                    weatherFocusUnderline.animate()
                            .alpha(focused ? 1f : 0f)
                            .scaleX(focused ? 1f : 0.25f)
                            .setDuration(150L)
                            .start();
                }
            });
            weatherHeader.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP) return true;
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    if (calendarHeader != null && calendarHeader.getVisibility() == View.VISIBLE && calendarHeader.requestFocus()) {
                        v.playSoundEffect(SoundEffectConstants.NAVIGATION_LEFT);
                    }
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    View firstTop = firstTopButton();
                    if (firstTop != null && firstTop.requestFocus()) {
                        v.playSoundEffect(SoundEffectConstants.NAVIGATION_RIGHT);
                    }
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (focusLastWidget()) {
                        return true;
                    } else if (sparkleShelf != null && sparkleShelf.getVisibility() == View.VISIBLE
                            && sparkleShelfAdapter.getItemCount() > 0) {
                        focusSparkleShelf();
                    } else {
                        focusTile(singleRow ? lastFocused
                            : (dockRow && adapter != null && adapter.dockFilled() > 0
                                    ? Math.max(0, Math.min(lastDockSlot, adapter.dockFilled() - 1))
                                    : lastFocused));
                    }
                    return true;
                }
                return false;
            });
        }
        weatherHome = new WeatherHome(this, handler, this::updateWeatherHeader);
        tvChannels = new TvChannels(this, handler);
        sparkleShelf = findViewById(R.id.sparkleShelf);
        sparkleShelfTitle = findViewById(R.id.sparkleShelfTitle);
        sparkleShelfList = findViewById(R.id.sparkleShelfList);
        sparkleShelfList.setLayoutManager(new TvChannels.SafeFocusLayoutManager(
                this, Math.round(68 * density)));
        sparkleShelfList.setItemAnimator(null);
        sparkleShelfList.setHorizontalFadingEdgeEnabled(true);
        sparkleShelfList.setFadingEdgeLength(Math.round(56 * density));
        sparkleShelfList.addItemDecoration(new TvChannels.EdgeSpaceDecoration(Math.round(58 * density)));
        sparkleShelfAdapter = new TvChannels.ProgramAdapter(tvChannels, channelNavListener, R.layout.item_sparkle_card);
        sparkleShelfList.setAdapter(sparkleShelfAdapter);
        sparkleShelfList.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                if (dx != 0 || dy != 0) syncChannelGlowNow();
            }
        });
        gameDay = GameDay.create(this, cfg.gameDay, handler, this::updatePanel);
        // The rotation runs on the clock that never jumps: setting the TV's time must not stall or stretch a turn.
        rotationStart = SystemClock.elapsedRealtime();
        showStats = cfg.showStats;
        inputsConnectedOnly = cfg.inputsConnectedOnly;
        inputsCecStateOnly = cfg.inputsCecStateOnly;
        shamsi = cfg.shamsiDate;
        lunarDate = findViewById(R.id.lunarDate);
        lunar = cfg.lunarDate;
        lunarOffset = Lunar.offsetFor(cfg.lunarUtcOffset, Locale.getDefault());
        if (lunar) lunarDate.setVisibility(View.VISIBLE);
        greetingName = cfg.greetingName;
        if (cfg.dateBelowClock) moveDateBelowClock();
        if (cfg.dateBelowClock && cfg.iconOnlyButtons && !cfg.topMenu
                && !getResources().getBoolean(R.bool.rtl_menu_bar)) {
            alignDateBelowIconsWithClock();
        }
        if (shamsi) {
            shamsiDate.setVisibility(View.VISIBLE);
            TextView date = findViewById(R.id.date);
            date.setTextSize(11f);
            lunarDate.setTextSize(11f);
            date.setPadding(0, (int) (4 * density), 0, 0);
        }
        vpnApp = cfg.vpnApp;
        vpnPill = cfg.vpnPill && !cfg.topMenu;
        btnVpn = findViewById(R.id.btnVpn);
        moduleCards = cfg.moduleCards;
        hiddenApps = new HashSet<>(cfg.hiddenApps);
        libraryExcludedApps = new HashSet<>(cfg.libraryExcludedApps);

        grid = findViewById(R.id.grid);
        rtlAppGrid = getResources().getBoolean(R.bool.rtl_app_grid);
        // Mirror only the app grid; the header and other locales keep their own layouts.
        // single_row: one span laid out sideways, so the same adapter, glass and dock band serve a scrolling row.
        grid.setLayoutManager(new GridLayoutManager(this, singleRow ? 1 : COLUMNS,
                singleRow ? RecyclerView.HORIZONTAL : RecyclerView.VERTICAL, false) {
            @Override
            protected boolean isLayoutRTL() {
                return rtlAppGrid;
            }

            /**
             * Every "bring this tile on screen" scroll lands here, both RecyclerView's own on focus and
             * onTileFocused's. The stock version treats the grid's top padding as the visible top, but that
             * padding only pushes the dock down the screen: grid rows scroll up into it. With the stock rule,
             * Up into a row above the padding dragged that row down to the padding line, cut it off at the
             * bottom of the screen and could scroll the focused tile out entirely, dropping focus into the
             * top bar. Grid tiles now scroll just enough to show the rect between the grid's top edge and its
             * bottom; dock tiles are left to onTileFocused, which parks the dock row on the padding line.
             */
            @Override
            public boolean requestChildRectangleOnScreen(@NonNull RecyclerView parent, @NonNull View child,
                                                         @NonNull Rect rect, boolean immediate,
                                                         boolean focusedChildVisible) {
                if (singleRow) {
                    // Sideways: scroll just enough to bring the tile's cell inside the padding. Cells are a
                    // column wide, so the row moves a whole tile at a time and the tiles stay on the columns.
                    // The whole cell, not the card rect passed in: the card is narrower and centred in it.
                    int left = child.getLeft();
                    int right = child.getRight();
                    int dx;
                    if (left < getPaddingLeft()) dx = left - getPaddingLeft();
                    else if (right > getWidth() - getPaddingRight()) dx = right - (getWidth() - getPaddingRight());
                    else dx = 0;
                    if (dx == 0) return false;
                    if (immediate || reducedMotion || !animations) parent.scrollBy(dx, 0);
                    else parent.smoothScrollBy(dx, 0);
                    return true;
                }
                int pos = getPosition(child);
                if (dockRow && pos < COLUMNS) return false;
                boolean fullRow = adapter != null && pos >= 0 && adapter.isFullWidthAt(pos);
                int top = fullRow ? child.getTop() : child.getTop() + rect.top;
                int bottom = fullRow ? child.getBottom() : top + rect.height();
                // Keep a small 8dp breathing room at the top when scrolling UP into full-width channel rows
                // so the channel header title never gets clipped or triggers a second jump.
                int topLimit = fullRow ? Math.round(8 * density) : 0;
                int limitBottom = getHeight() - getPaddingBottom();
                int dy;
                if (top < topLimit) dy = top - topLimit;
                else if (bottom <= getHeight()) dy = 0;
                else dy = Math.min(top - topLimit, bottom - limitBottom);
                if (dy == 0) return false;
                if (immediate || reducedMotion || !animations) parent.scrollBy(0, dy);
                else parent.smoothScrollBy(0, dy);
                return true;
            }
        });
        ((GridLayoutManager) grid.getLayoutManager()).setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
            @Override public int getSpanSize(int position) { return !singleRow && adapter != null && adapter.isFullWidthAt(position) ? COLUMNS : 1; }
        });
        grid.setHasFixedSize(true);
        grid.setItemAnimator(null);
        grid.setItemViewCacheSize(8);
        // Tiles that scroll out while reordering come back from the view cache without a rebind; set their
        // dimming again whenever one attaches, so alpha matches the current mode.
        grid.addOnChildAttachStateChangeListener(new RecyclerView.OnChildAttachStateChangeListener() {
            @Override
            public void onChildViewAttachedToWindow(@NonNull View v) {
                v.setAlpha(tileAlpha(grid.getChildAdapterPosition(v)));
            }

            @Override
            public void onChildViewDetachedFromWindow(@NonNull View v) {
            }
        });
        if (dockRow) {
            dockDecoration = new DockDecoration(COLUMNS, density, cinematic, cfg.alwaysShowNames, cfg.dockOpacity, cfg.dockGlass, cfg.dockEvenPadding, cfg.dockBand,
                    singleRow, cfg.dockBandAll);
            grid.addItemDecoration(dockDecoration);
            grid.getViewTreeObserver().addOnGlobalFocusChangeListener((oldFocus, newFocus) -> {
                RecyclerView.LayoutManager lm = grid.getLayoutManager();
                if (lm instanceof GridLayoutManager && ((GridLayoutManager) lm).findFirstVisibleItemPosition() < COLUMNS) {
                    grid.invalidate();
                }
            });
        }
        if (cfg.fadeRows) TopFade.attach(grid, 48 * density);
        // Reduced motion: the tiles are simply there, with no entrance (reloadApps skips it there too).
        if (animations && !reducedMotion) {
            grid.setLayoutAnimation(new LayoutAnimationController(
                    AnimationUtils.loadAnimation(this, R.anim.tile_enter), 0.06f));
        }
        adapter = new AppAdapter(this, this, COLUMNS, cfg);
        dockApps = cfg.dockApps;
        fillDockLeavesSlots = !cfg.fillDock;
        Order savedOrder = Order.load(Order.file(this));
        adapter.setSavedOrder(Order.ranks(savedOrder, dockApps), Order.docked(savedOrder, dockApps));
        grid.setAdapter(adapter);

        // tvOS layout: push the dock row towards the bottom of the screen, leaving room for
        // rows_below_dock grid rows under it; the rest of the grid stays below until you press Down.
        int rowsBelowDock = cfg.rowsBelowDock;
        grid.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int h = b - t;
            // Item height follows the tile size, which follows the columns and the rows that must fit (AppAdapter.tileWidthPx).
            int inner = (r - l) - grid.getPaddingLeft() - grid.getPaddingRight();
            int tileW = AppAdapter.tileWidthPx(inner, h, COLUMNS, rowsBelowDock, cfg.dockTitle, cfg.dockRow, density);
            int itemH = AppAdapter.itemHeightPx(AppAdapter.tileHeightPx(tileW), density);
            int dockRow = itemH + (int) (AppAdapter.DOCK_EXTRA_DP * density);   // item height plus DockDecoration offsets
            int gridRows = itemH * rowsBelowDock;
            // Keep the hero below the header when the library is enabled on a short screen,
            // even when the theme requests an extra visible row below the dock.
            int shelfClearance = cfg.appLibrary ? hero.getMeasuredHeight() + (int) (40 * density) : 0;
            int want = Math.max(shelfClearance, h - dockRow - gridRows - (int) (AppAdapter.BOTTOM_ROOM_DP * density));
            // Where the rows cannot fit even at the smallest tile (3 rows with the title on), the title keeps its
            // room above the dock and the last rows run off the bottom instead of the title drawing over the clock.
            if (MainActivity.this.dockRow && cfg.dockTitle && rowsBelowDock > 0) want = Math.max(want, (int) (AppAdapter.TITLE_ROOM_DP * density));
            // No dock to push down: the grid starts at the top, with room for the first row's zoom and glass.
            if (!MainActivity.this.dockRow) want = (int) (AppAdapter.TOP_ROOM_DP * density);
            // A single row never shows the names under its tiles (the title above the row names the app), so the
            // 7dp gap and 22dp label item_app.xml keeps for them would only lift the row: sit it that much lower.
            if (singleRow && !cfg.alwaysShowNames) want += (int) (29 * density);
            if (grid.getPaddingTop() != want) {
                grid.setPadding(grid.getPaddingLeft(), want, grid.getPaddingRight(), grid.getPaddingBottom());
                // A vertical grid parks the dock on the new padding line by scrolling (onTileFocused); a sideways
                // row cannot scroll vertically, and the layout request made from inside this layout pass is
                // dropped, so lay the row out again on the next frame. The glass and the title were placed for the
                // old position, so fit them again once it has moved.
                if (singleRow) grid.post(() -> {
                    grid.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
                        @Override
                        public void onGlobalLayout() {
                            grid.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                            int pos = Math.max(0, Math.min(lastFocused, adapter.appCount() - 1));
                            RecyclerView.ViewHolder vh = grid.findViewHolderForAdapterPosition(pos);
                            View card = vh == null ? null : vh.itemView.findViewById(R.id.card);
                            if (card != null && card.isFocused()) onTileFocused(pos, card);
                        }
                    });
                    grid.requestLayout();
                });
            }
            // Cold start or column count > 4: the first focus can run before the grid has its final width or
            // padding, leaving the glass at the XML design size until a key is pressed.
            grid.post(this::refitGlass);
        });

        // The wallpaper caption sits on the screen, not in the grid: fade it while the grid is scrolled away from
        // the dock, so its text never lies over the tiles.
        final int captionScrollSlop = Math.round(12 * density);
        grid.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                if (wallpaperPlayer == null) return;
                wallpaperPlayer.scrolledAway(rv.canScrollVertically(-1)
                        && rv.computeVerticalScrollOffset() > captionScrollSlop);
            }
        });

        // Keep the glass glued to its tile while the grid scrolls.
        grid.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                if (!glassShown || activeChannelCard != null) return;
                glassTargetY -= dy;
                glassScrollShift -= dy;
                glass.setTranslationY(glass.getTranslationY() - dy);
                // single_row scrolls sideways: the same bookkeeping on the other axis.
                if (dx != 0) {
                    glassTargetX -= dx;
                    glassScrollShiftX -= dx;
                    glass.setTranslationX(glass.getTranslationX() - dx);
                }
            }

            @Override
            public void onScrollStateChanged(@NonNull RecyclerView rv, int newState) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    updateTopShelvesForScroll(rv);
                    if (activeChannelCard != null) syncChannelGlowNow();
                }
            }
        });

        // game_day: the panel above the dock rides up with the cards instead of being covered by them, and fades
        // out by the time it reaches the clock. The grid's own offset is read, so a jump (Home, a restored focus)
        // lands right too.
        if (gameDay != null || prayerHome != null) {
            grid.addOnScrollListener(new RecyclerView.OnScrollListener() {
                @Override
                public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                    updateTopShelvesForScroll(rv);
                    if (activeChannelCard != null) syncChannelGlowNow();
                }
            });
        }

        // Liquid feel: soft springs on the highlight's position.
        springX = new SpringAnimation(glass, new FloatPropertyCompat<View>("glassContentX") {
            @Override
            public float getValue(View v) {
                return v.getTranslationX() - glassScrollShiftX;
            }

            @Override
            public void setValue(View v, float value) {
                v.setTranslationX(value + glassScrollShiftX);
            }
        });
        springY = new SpringAnimation(glass, new FloatPropertyCompat<View>("glassContentY") {
            @Override
            public float getValue(View v) {
                return v.getTranslationY() - glassScrollShift;
            }

            @Override
            public void setValue(View v, float value) {
                v.setTranslationY(value + glassScrollShift);
            }
        });
        for (SpringAnimation s : new SpringAnimation[]{springX, springY}) {
            if (reducedMotion) {
                Motion.reduce(s);
            } else if (!focusOvershoot) {
                // Critically damped: glides straight onto the tile without swinging past it.
                s.setSpring(new SpringForce().setStiffness(advancedEffects ? 520f : 440f).setDampingRatio(1f));
            } else {
                s.setSpring(new SpringForce().setStiffness(advancedEffects ? 320f : 260f)
                        .setDampingRatio(advancedEffects ? 0.76f : 0.58f));
            }
        }

        btnInputs = findViewById(R.id.btnInputs);
        View btnSettings = findViewById(R.id.btnSettings);
        btnSettingsView = btnSettings;
        pillDefaultInk = btnWifi.getTextColors();
        btnInputs.setOnClickListener(v -> showInputs());
        btnWifi.setOnClickListener(v -> openNetworkPill());
        btnVpn.setOnClickListener(v -> openVpnPill());
        btnWifi.setOnLongClickListener(v -> {
            open(systemIntent(Settings.ACTION_WIFI_SETTINGS));
            return true;
        });
        launcherSettingsButton = cfg.launcherSettingsButton;
        if (launcherSettingsButton) {
            ((TextView) btnSettings).setText(R.string.launcher_settings);
            ((TextView) btnSettings).setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_home_settings_pill, 0, 0, 0);
        }
        boolean buttonPanel = cfg.settingsButtonPanel;
        btnSettings.setOnClickListener(v -> {
            if (launcherSettingsButton) startActivityForResult(
                    new Intent(this, LauncherSettingsActivity.class), LAUNCHER_SETTINGS_REQUEST);
            // settings_button_panel: the on-screen button opens the same quick panel as settings_key_panel's keys.
            else if (buttonPanel) open(new Intent(this, QuickSettingsActivity.class));
            else open(systemIntent(Settings.ACTION_SETTINGS));
        });
        btnReorder = findViewById(R.id.btnReorder);
        btnReorder.setOnClickListener(v -> toggleReorder());
        btnReorder.setVisibility(cfg.reorderButton ? View.VISIBLE : View.GONE);
        if (!cfg.showNetworkPill) btnWifi.setVisibility(View.GONE);
        showInputsPill = cfg.showInputsPill;
        showInputsMenuRow = cfg.showInputsPill;
        btnLibraryTop = findViewById(R.id.btnLibraryTop);
        btnLibraryTop.setOnClickListener(v -> {
            onLibraryRequested();
            libraryFromTopBar = true;   // closing it goes back to this button, not to the pill after the last row
        });
        btnLibraryTop.setVisibility(cfg.libraryButton && cfg.appLibrary ? View.VISIBLE : View.GONE);
        btnDream = findViewById(R.id.btnDream);
        btnDream.setOnClickListener(v -> startScreensaver());
        btnAssist = findViewById(R.id.btnAssist);
        btnAssist.setOnClickListener(v -> launchAssistant());
        btnBluetooth = findViewById(R.id.btnBluetooth);
        btnBluetooth.setOnClickListener(v -> openBluetoothSettings());
        btnStorage = findViewById(R.id.btnStorage);
        btnStorage.setOnClickListener(v -> openStorageSettings());
        btnGemini = findViewById(R.id.btnGemini);
        btnGemini.setOnClickListener(v -> openGeminiAssistant());
        btnReminder = findViewById(R.id.btnReminder);
        btnReminder.setOnClickListener(v ->
                MotionFX.openHub(MainActivity.this, new Intent(this, RecentAppsActivity.class), v));
        btnReminder.setOnLongClickListener(v -> {
            openShowReminders();
            return true;
        });
        btnControlCenter = findViewById(R.id.btnControlCenter);
        controlCenterBadge = findViewById(R.id.controlCenterBadge);
        AppNotificationStore.addListener(notifBadgeListener);
        updateNotifBadge();
        btnControlCenter.setOnClickListener(v -> openControlCenter());
        btnControlCenter.setOnLongClickListener(v -> {
            showSettingsMenu();
            return true;
        });

        // Apple TV top bar: Google Search + Gemini AI + Pengingat TV + Control Center + Android System Settings
        // right in the top bar (Wi-Fi, Bluetooth, Storage, Screensaver stay inside Control Center).
        if (!cfg.topMenu) {
            btnAssist.setVisibility(View.VISIBLE);
            btnWifi.setVisibility(View.GONE);
            btnVpn.setVisibility(View.GONE);
            btnBluetooth.setVisibility(View.GONE);
            btnStorage.setVisibility(View.GONE);
            btnDream.setVisibility(View.GONE);
            btnGemini.setVisibility(View.VISIBLE);
            btnReminder.setVisibility(View.VISIBLE);
            btnControlCenter.setVisibility(View.VISIBLE);
            btnSettings.setVisibility(View.VISIBLE);
            ((TextView) btnSettings).setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_settings, 0, 0, 0);
            btnSettings.setOnClickListener(v -> open(systemIntent(Settings.ACTION_SETTINGS)));
        } else {
            btnDream.setVisibility(View.GONE);
            btnAssist.setVisibility(View.GONE);
            btnBluetooth.setVisibility(View.GONE);
            btnStorage.setVisibility(View.GONE);
            btnGemini.setVisibility(View.GONE);
            btnReminder.setVisibility(View.GONE);
            btnControlCenter.setVisibility(View.GONE);
        }

        controlCenter = new ControlCenter(this, root, new ControlCenter.Actions() {
            @Override
            public String wifiStatus() {
                String raw = wifiFullLabel != null ? wifiFullLabel.toString().trim() : "";
                raw = raw.replace("VPN", "").trim();
                return raw.isEmpty() ? LauncherLocale.pick(MainActivity.this, "Wi-Fi & Jaringan", "Network") : raw;
            }
            @Override
            public boolean vpnActive() {
                return wifiFullLabel != null && wifiFullLabel.toString().contains("VPN");
            }
            @Override
            public String storageStatus() {
                try {
                    android.os.StatFs sf = new android.os.StatFs(android.os.Environment.getDataDirectory().getPath());
                    return LauncherLocale.pick(MainActivity.this, "Sisa ", "Free ")
                            + SystemMonitor.formatBytes(sf.getAvailableBytes());
                } catch (Throwable ignored) {
                    return LauncherLocale.pick(MainActivity.this, "Ruang perangkat", "Device storage");
                }
            }
            @Override
            public String ramStatus() {
                return LauncherLocale.pick(MainActivity.this, "Sisa ", "Free ")
                        + TvBooster.availMb(MainActivity.this) + " MB";
            }
            @Override
            public String weatherStatus() {
                return weatherSub != null && weatherSub.getText() != null
                        ? weatherSub.getText().toString() : "Pematangsiantar";
            }
            @Override
            public String nextPrayerStatus() {
                if (prayerHeadline != null && prayerHeadline.getText() != null
                        && prayerHeadline.getText().length() > 0) {
                    return prayerHeadline.getText().toString();
                }
                return "Tahan OK: Tes Popup";
            }
            @Override
            public boolean liveScoreEnabled() {
                return LiveScoreService.isEnabled(MainActivity.this);
            }
            @Override
            public boolean ambientMusicEnabled() {
                return StorageMonitor.isAmbientMusicEnabled(MainActivity.this);
            }
            @Override
            public boolean weeklyCleanEnabled() {
                return StorageMonitor.isWeeklyCleanEnabled(MainActivity.this);
            }
            @Override
            public String webRemoteUrl() {
                return TvWebRemoteServer.localUrl(MainActivity.this);
            }
            @Override public void openWeatherForecast() {
                MotionFX.openHub(MainActivity.this, new Intent(MainActivity.this, WeatherForecastActivity.class), null);
            }
            @Override public void openBmkgLatest() { BmkgQuakeMonitor.showLatestNow(MainActivity.this); }
            @Override public void openWifi() { showWifiMenu(); }
            @Override public void openWifiLong() { SpeedTestDialog.show(MainActivity.this); }
            @Override public void openBluetooth() { showBluetoothMenu(); }
            @Override public void openStorage() { openStorageSettings(); }
            @Override public void boostRam() { runRamBoost(); }
            @Override public void toggleWeeklyClean() {
                boolean next = !StorageMonitor.isWeeklyCleanEnabled(MainActivity.this);
                StorageMonitor.setWeeklyCleanEnabled(MainActivity.this, next);
                Toast.makeText(MainActivity.this,
                        next ? "Auto-Clean Cache Mingguan diaktifkan" : "Auto-Clean Cache Mingguan dimatikan",
                        Toast.LENGTH_SHORT).show();
            }
            @Override public void openSportsHub() {
                MotionFX.openHub(MainActivity.this, new Intent(MainActivity.this, SportsHubActivity.class), null);
            }
            @Override public void testLiveScore() { LiveScoreService.showTestPreview(MainActivity.this); }
            @Override public void showWebRemoteInfo() { showWebRemoteDialog(); }
            @Override public void openTvGuide() {
                MotionFX.openHub(MainActivity.this, new Intent(MainActivity.this, TvGuideActivity.class), null);
            }
            @Override public void openShowReminders() {
                MainActivity.this.openShowReminders();
            }
            @Override public void openPrayerApp() {
                MotionFX.openHub(MainActivity.this, new Intent(MainActivity.this, PrayerHubActivity.class), null);
            }
            @Override public void previewPrayerPopup() { previewPrayerOverlay(); }
            @Override public void openSleepTimer() { launchPackage("io.github.luyzfernando08.sleeptimer"); }
            @Override public void startScreensaver() { MainActivity.this.startScreensaver(); }
            @Override public void toggleAmbientMusic() {
                boolean next = !StorageMonitor.isAmbientMusicEnabled(MainActivity.this);
                StorageMonitor.setAmbientMusicEnabled(MainActivity.this, next);
                scheduleAmbientMusicCheck();
                String durLbl = StorageMonitor.formatAmbientSec(MainActivity.this,
                        StorageMonitor.getAmbientMusicConfiguredSec(MainActivity.this));
                Toast.makeText(MainActivity.this,
                        next ? ("Mode Ambient Musik Otomatis (" + durLbl + ") aktif")
                                : "Mode Ambient Musik Otomatis dimatikan",
                        Toast.LENGTH_SHORT).show();
            }
            @Override public void openPopupDurations() {
                handler.postDelayed(() -> PopupDurations.showDialog(MainActivity.this, () -> {
                    if (controlCenter != null) controlCenter.refreshDynamicInfo();
                    scheduleAmbientMusicCheck();
                    movieSlideChangedAtMs = SystemClock.elapsedRealtime();
                    monitorSlideChangedAtMs = SystemClock.elapsedRealtime();
                    prayerSlideChangedAtMs = SystemClock.elapsedRealtime();
                    rotationStart = SystemClock.elapsedRealtime();
                    updateMoviePanel();
                    updateMonitorPanel();
                    updatePrayerPanel();
                    updateSportsPanel();
                }), 180L);
            }
            @Override public String channelSourcesSummary() {
                return TvChannels.enabledSummary(MainActivity.this);
            }
            @Override public void openChannelSources() {
                handler.postDelayed(MainActivity.this::showChannelSourcesDialog, 180L);
            }
            @Override public String liveScoreFilterSummary() {
                return LiveScoreService.filterSummary(MainActivity.this);
            }
            @Override public void openLiveScoreFilter() {
                handler.postDelayed(() -> LiveScoreService.showFilterDialog(MainActivity.this, () -> {
                    if (controlCenter != null) controlCenter.refreshDynamicInfo();
                }), 180L);
            }
            @Override public void openTvSettings() { open(systemIntent(Settings.ACTION_SETTINGS)); }
            @Override public void openLauncherMenu() {
                handler.postDelayed(MainActivity.this::showSettingsMenu, 210L);
            }
            @Override public void onClosed() {
                if (btnControlCenter != null && btnControlCenter.getVisibility() == View.VISIBLE) {
                    btnControlCenter.requestFocus();
                }
            }
        });
        TvWebRemoteServer.ensureStarted(this);
        LiveScoreService.startMonitor(this);
        BmkgQuakeMonitor.start(this);
        DeviceLocation.syncOnStartup(this);
        addTopBarApps(cfg.topBarApps, cfg.launchActions);
        iconOnlyButtons = cfg.iconOnlyButtons;
        topMenu = cfg.topMenu;
        wifiIconOnly = iconOnlyButtons && cfg.wifiLabelWidth <= 0;
        if (cfg.wifiStatusColor) {
            wifiPlainTint = btnWifi.getCompoundDrawableTintList();
            wifiOnlineTint = getColorStateList(R.color.pill_icon_online);
            if (cfg.wifiStatusWarnings) {
                wifiNoInternetTint = getColorStateList(R.color.pill_icon_no_internet);
                wifiOfflineTint = getColorStateList(R.color.pill_icon_offline);
            }
        }
        if (cfg.topMenu) {
            // One gear: Inputs and Wi-Fi move into its dropdown. The Wi-Fi pill stays hidden but keeps its
            // label up to date, which the menu's Wi-Fi row shows.
            showInputsPill = false;
            btnInputs.setVisibility(View.GONE);
            btnWifi.setVisibility(View.GONE);
            ((TextView) btnSettings).setText(R.string.settings);
            ((TextView) btnSettings).setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_settings, 0, 0, 0);
            if (!iconOnlyButtons) makeIconOnly((TextView) btnSettings);
            btnSettings.setOnClickListener(v -> showTopMenu());
            // The lone gear sits at the header's middle, not on its bottom line like the row of pills.
            LinearLayout topButtons = findViewById(R.id.topButtons);
            RelativeLayout.LayoutParams tlp = (RelativeLayout.LayoutParams) topButtons.getLayoutParams();
            tlp.addRule(RelativeLayout.ALIGN_TOP, R.id.leftBlock);
            tlp.bottomMargin = 0;
            topButtons.setLayoutParams(tlp);
            topButtons.setGravity(Gravity.CENTER_VERTICAL);
        }
        if (iconOnlyButtons) {
            if (cfg.wifiLabelWidth > 0) btnWifi.setMaxWidth(Math.round(cfg.wifiLabelWidth * density));
            else makeIconOnly(btnWifi);
            makeIconOnly((TextView) btnSettings);
        }
        if (cfg.iconOnlyInputs) makeIconOnly((TextView) btnInputs);
        iconOnlyVpn = vpnPill && cfg.iconOnlyVpn;
        if (iconOnlyVpn) {
            vpnPlainBackground = btnVpn.getBackground().getConstantState();
            vpnPlainInk = btnVpn.getCompoundDrawableTintList();
            makeIconOnly(btnVpn);
        }
        btnSettings.setOnLongClickListener(v -> {
            showSettingsMenu();
            return true;
        });

        // Keep focus on the top bar at its ends and at the top: walk topButtons recursively so
        // wrapped pills (e.g. btnControlCenter inside its badge FrameLayout) are never skipped or trapped.
        final ViewGroup topButtonsRoot = findViewById(R.id.topButtons);
        View.OnKeyListener pillKeys = (v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) return true;
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (focusLastWidget()) {
                    return true;
                } else if (sparkleShelf != null && sparkleShelf.getVisibility() == View.VISIBLE
                        && sparkleShelfAdapter.getItemCount() > 0) {
                    focusSparkleShelf();
                } else {
                    focusTile(singleRow ? lastFocused
                            : (dockRow && adapter != null && adapter.dockFilled() > 0
                                    ? Math.max(0, Math.min(lastDockSlot, adapter.dockFilled() - 1))
                                    : lastFocused));
                }
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (topButtonsRoot != null) {
                    List<View> ordered = new ArrayList<>();
                    collectFocusableButtons(topButtonsRoot, ordered);
                    int idx = ordered.indexOf(v);
                    int dir = keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1;
                    int next = idx >= 0 ? idx + dir : -1;
                    if (next >= 0 && next < ordered.size()) {
                        View target = ordered.get(next);
                        if (target.requestFocus()) {
                            topButtonsRoot.playSoundEffect(dir > 0
                                    ? SoundEffectConstants.NAVIGATION_RIGHT
                                    : SoundEffectConstants.NAVIGATION_LEFT);
                        }
                    } else if (dir < 0 && idx == 0) {
                        View leftTarget = (weatherHeader != null && weatherHeader.getVisibility() == View.VISIBLE)
                                ? weatherHeader
                                : ((calendarHeader != null && calendarHeader.getVisibility() == View.VISIBLE) ? calendarHeader : null);
                        if (leftTarget != null && leftTarget.requestFocus()) {
                            topButtonsRoot.playSoundEffect(SoundEffectConstants.NAVIGATION_LEFT);
                        }
                    }
                }
                // Always consume left/right inside top bar so fast presses never jump to widgets.
                return true;
            }
            return false;
        };
        // Remember last focused item in the entire Top Header row & track which Home section owns focus
        // so returning from ANY Hub (Widget, Top Bar, Recent Channels, Preview Channel, or App Dock/Grid)
        // restores focus straight back to the exact element the user left from!
        if (root != null) {
            root.getViewTreeObserver().addOnGlobalFocusChangeListener((oldFocus, newFocus) -> {
                if (newFocus == null) return;
                if (newFocus == calendarHeader || newFocus == weatherHeader
                        || (topButtonsRoot != null && isDescendantOf(newFocus, topButtonsRoot))) {
                    lastTopHeaderFocus = newFocus;
                    lastHomeSection = 2;
                } else if (newFocus == racePanel || newFocus == prayerPanel || newFocus == moviePanel
                        || newFocus == monitorPanel || newFocus == nowPlayingCard
                        || (widgetShelf != null && isDescendantOf(newFocus, widgetShelf))) {
                    lastHomeSection = 1;
                } else if (sparkleShelf != null && (newFocus == sparkleShelf || isDescendantOf(newFocus, sparkleShelf))) {
                    lastHomeSection = 3;
                } else if (grid != null && isDescendantOf(newFocus, grid)) {
                    if (newFocus.getId() == R.id.programCard) {
                        lastHomeSection = 4;
                    } else if (newFocus.getId() == R.id.card) {
                        lastHomeSection = 0;
                    }
                }
            });
        }
        btnInputs.setOnKeyListener(pillKeys);
        btnAssist.setOnKeyListener(pillKeys);
        btnWifi.setOnKeyListener(pillKeys);
        btnVpn.setOnKeyListener(pillKeys);
        btnBluetooth.setOnKeyListener(pillKeys);
        btnStorage.setOnKeyListener(pillKeys);
        btnSettings.setOnKeyListener(pillKeys);
        btnGemini.setOnKeyListener(pillKeys);
        btnReminder.setOnKeyListener(pillKeys);
        btnControlCenter.setOnKeyListener(pillKeys);
        btnReorder.setOnKeyListener(pillKeys);
        btnLibraryTop.setOnKeyListener(pillKeys);
        btnDream.setOnKeyListener(pillKeys);
        for (View button : topAppButtons) button.setOnKeyListener(pillKeys);

        // Expand-on-focus pills: Google Search, Gemini AI, Pengingat TV, Control Center & Setelan Android show compact icons at rest and expand smoothly on focus.
        if (!cfg.topMenu) {
            assistFullLabel = LauncherLocale.pick(this, "Pencarian Google", "Google Search");
            storageFullLabel = LauncherLocale.pick(this, "Penyimpanan", "Storage");
            dreamFullLabel = LauncherLocale.pick(this, "Penghemat Layar", "Screensaver");
            geminiFullLabel = LauncherLocale.pick(this, "Asisten AI Gemini", "Gemini AI");
            reminderFullLabel = LauncherLocale.pick(this, "Aplikasi Terbaru", "Recent Apps");
            controlCenterFullLabel = LauncherLocale.pick(this, "Pusat Kontrol", "Control Center");
            wifiFullLabel = btnWifi.getText();
            settingsFullLabel = LauncherLocale.pick(this, "Setelan Android", "Android Settings");
            ((TextView) btnAssist).setSingleLine(true);
            ((TextView) btnGemini).setSingleLine(true);
            ((TextView) btnReminder).setSingleLine(true);
            ((TextView) btnControlCenter).setSingleLine(true);
            ((TextView) btnSettings).setSingleLine(true);
            setPillExpanded((TextView) btnAssist, false, assistFullLabel);
            setPillExpanded((TextView) btnGemini, false, geminiFullLabel);
            setPillExpanded((TextView) btnReminder, false, reminderFullLabel);
            setPillExpanded((TextView) btnControlCenter, false, controlCenterFullLabel);
            setPillExpanded((TextView) btnSettings, false, settingsFullLabel);
        }

        ViewGroup topButtonsGroup = findViewById(R.id.topButtons);
        List<View> pills = new ArrayList<>(Arrays.asList(btnInputs, btnAssist, btnWifi, btnVpn, btnReorder, btnLibraryTop, btnBluetooth, btnStorage, btnDream, btnGemini, btnReminder, btnControlCenter, btnSettings));
        pills.addAll(topAppButtons);
        for (View button : pills) {
            button.setOnFocusChangeListener((view, focused) -> {
                if (focused) stopSparklePreview();
                if (!cfg.topMenu && (view == btnAssist || view == btnGemini || view == btnReminder || view == btnControlCenter || view == btnSettings)) {
                    if (topButtonsGroup != null) {
                        // Cancel any in-flight AutoTransition so rapid D-pad sweeps never freeze a pill mid-width.
                        android.transition.TransitionManager.endTransitions(topButtonsGroup);
                        if (animations && !reducedMotion) {
                            android.transition.AutoTransition tr = new android.transition.AutoTransition();
                            tr.setDuration(120);
                            android.transition.TransitionManager.beginDelayedTransition(topButtonsGroup, tr);
                        }
                    }
                    CharSequence label = view == btnAssist ? assistFullLabel
                            : view == btnGemini ? geminiFullLabel
                            : view == btnReminder ? reminderFullLabel
                            : view == btnControlCenter ? controlCenterFullLabel
                            : settingsFullLabel;
                    setPillExpanded((TextView) view, focused, label);
                }
                if (advancedEffects) {
                    view.animate().cancel();
                    view.animate()
                            .scaleX(focused ? 1.04f : 1f).scaleY(focused ? 1.04f : 1f)
                            .setDuration(reducedMotion ? Motion.REDUCED_MS : 140).start();
                }
            });
        }
        if (festive) applyFestiveSkin((TextView) btnInputs, (TextView) btnSettings);

        // Hide the glass when focus leaves the tiles.
        // Taken off in onDestroy: recreate() keeps the window, and a listener left on it held every earlier Home.
        getWindow().getDecorView().getViewTreeObserver().addOnGlobalFocusChangeListener(glassFocusListener);

        packageFilter.addAction(Intent.ACTION_PACKAGE_ADDED);
        packageFilter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        packageFilter.addAction(Intent.ACTION_PACKAGE_CHANGED);
        packageFilter.addDataScheme("package");
        timeFilter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        // Registered for the activity's whole life, not only while it is started: an app installed or updated while
        // another app is in front must still mark the tiles stale, or Home would have to rebuild on every return.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(packageReceiver, packageFilter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(packageReceiver, packageFilter);
        }
        if (openOnStartOnWake) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(wakeReceiver, new IntentFilter(Intent.ACTION_SCREEN_ON), Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(wakeReceiver, new IntentFilter(Intent.ACTION_SCREEN_ON));
            }
        }
        if (cfg.waitStorage) {
            waitingForStorage = true;
            IntentFilter storageFilter = new IntentFilter();
            storageFilter.addAction(Intent.ACTION_MEDIA_MOUNTED);
            storageFilter.addDataScheme("file");
            registerReceiver(storageReceiver, storageFilter);
            handler.postDelayed(storageTimeout, 10_000);
        }

        // From the application, not this activity: on Android 12 a ConnectivityManager keeps the context it was
        // made with (its static sInstance, and the callback Messenger the system holds), so every recreate() left
        // the previous Home and its bitmaps behind.
        ConnectivityManager cm = getApplicationContext().getSystemService(ConnectivityManager.class);
        TvInputManager tim = (TvInputManager) getSystemService(TV_INPUT_SERVICE);
        if (tim != null) tim.registerCallback(inputCallback, handler);
        if (cm != null) {
            cm.registerDefaultNetworkCallback(networkCallback);
            cm.registerNetworkCallback(new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .build(), vpnCallback);
        }
        // Not after recreate(): the launch intent survives it and would open the settings again.
        if (savedInstanceState == null && !openLauncherSettingsIfAsked(getIntent()) && !openLibraryIfAsked(getIntent())) {
            captureRemoteAction(getIntent());
            openInputsIfAsked(getIntent());
        }
    }

    /**
     * handle_view_inputs: switch InputsRequestActivity, the VIEW_INPUTS handler, on or off. It is disabled in the
     * manifest, so a TV with its own input picker never sees it; only the sets that need it turn it on. Written
     * only when the state differs, so an ordinary start does not touch the package manager.
     */
    private void applyViewInputsHandler(boolean on) {
        ComponentName handler = new ComponentName(this, InputsRequestActivity.class);
        PackageManager pm = getPackageManager();
        int want = on ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DEFAULT;
        if (pm.getComponentEnabledSetting(handler) != want) {
            pm.setComponentEnabledSetting(handler, want, PackageManager.DONT_KILL_APP);
        }
    }

    /**
     * VIEW_INPUTS, forwarded by InputsRequestActivity while handle_view_inputs is on: open the Inputs menu once
     * the pill is on screen. The intent is replaced so a later recreate() does not
     * open it again. Nothing to do when the TV has no inputs to list (the pill is hidden then).
     * top_menu hides the pill, so the list hangs under the gear there, as in showInputs().
     */
    private boolean openInputsIfAsked(Intent intent) {
        if (intent == null || !ACTION_VIEW_INPUTS.equals(intent.getAction())) return false;
        setIntent(new Intent(Intent.ACTION_MAIN));
        View anchor = topMenu ? findViewById(R.id.btnSettings) : btnInputs;
        if (anchor.getVisibility() != View.VISIBLE) return true;
        if (anchor.isLaidOut()) {
            // Android 9 delivers a new intent to a paused activity with a brief resume and pause around it, and
            // onPause() closes popups, so open the menu once that has run (HiSmartTV A4, Android TV 9).
            anchor.post(() -> {
                if (isFinishing() || anchor.getVisibility() != View.VISIBLE) return;
                anchor.requestFocus();
                showInputs();
            });
            return true;
        }
        // Cold start: the popup anchors to the pill (or the gear), so wait for the first layout.
        anchor.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
            @Override
            public void onGlobalLayout() {
                anchor.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                anchor.post(() -> {
                    if (isFinishing() || anchor.getVisibility() != View.VISIBLE) return;
                    anchor.requestFocus();
                    showInputs();
                });
            }
        });
        return true;
    }

    /**
     * ACTION_APP_LIBRARY, sent by the "library" action word: open the App library once Home is on screen. The intent
     * is replaced so a later recreate() does not open it again. With app_library off there is no library, so the
     * press only brings Home forward.
     */
    private boolean openLibraryIfAsked(Intent intent) {
        if (intent == null || !ACTION_APP_LIBRARY.equals(intent.getAction())) return false;
        setIntent(new Intent(Intent.ACTION_MAIN));
        if (!appLibraryEnabled) return true;
        getWindow().getDecorView().post(() -> {
            if (!isFinishing() && !isDestroyed()) onLibraryRequested();
        });
        return true;
    }

    private boolean openLauncherSettingsIfAsked(Intent intent) {
        if (intent == null || !ACTION_LAUNCHER_SETTINGS.equals(intent.getAction())) return false;
        setIntent(new Intent(Intent.ACTION_MAIN));
        startActivityForResult(new Intent(this, LauncherSettingsActivity.class), LAUNCHER_SETTINGS_REQUEST);
        return true;
    }

    /**
     * Home pressed while Home is already in front: singleTask delivers it here, then onResume runs.
     * Back to the top with the first dock tile focused, like the stock launcher. Back from an app
     * never comes this way, so returning to the app you left from is unchanged (#118).
     */
    static final String EXTRA_ASSIST_QUERY = "extra_assist_query";
    static final String EXTRA_REMOTE_ACTION = "extra_remote_action";
    private static volatile boolean overlayNeedsRecreate = false;
    private static volatile boolean overlaySettingsDirty = false;
    private String pendingAssistQuery = null;
    private String pendingRemoteAction = null;

    static void markOverlayDirty(boolean needRecreate) {
        if (needRecreate) overlayNeedsRecreate = true;
        else overlaySettingsDirty = true;
    }

    private boolean captureRemoteAction(Intent intent) {
        if (intent == null || !intent.hasExtra(EXTRA_REMOTE_ACTION)) return false;
        String act = intent.getStringExtra(EXTRA_REMOTE_ACTION);
        setIntent(new Intent(Intent.ACTION_MAIN));
        if (act == null || act.trim().isEmpty()) return false;
        pendingRemoteAction = act.trim();
        return true;
    }

    private void runPendingRemoteAction() {
        final String action = pendingRemoteAction;
        if (action == null) return;
        pendingRemoteAction = null;
        if (root == null) return;
        root.postDelayed(() -> {
            if (isFinishing() || isDestroyed() || !inFront) return;
            if ("CC".equals(action)) {
                if (controlCenter != null && !controlCenter.isOpen()) openControlCenter();
            } else if ("LAUNCHER_MENU".equals(action)) {
                openLauncherMenuFromRemote();
            } else if ("APP_LIBRARY".equals(action)) {
                openAppLibraryFromRemote();
            }
        }, 160L);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent != null && intent.hasExtra(EXTRA_ASSIST_QUERY)) {
            String q = intent.getStringExtra(EXTRA_ASSIST_QUERY);
            if (q != null && !q.trim().isEmpty()) {
                runAssistantQueryFromRemote(q.trim());
                return;
            }
        }
        if (captureRemoteAction(intent)) {
            if (inFront && resumed) runPendingRemoteAction();
            return;
        }
        if (openLauncherSettingsIfAsked(intent)) return;
        if (openLibraryIfAsked(intent)) return;
        if (openInputsIfAsked(intent)) return;
        if (intent == null || !intent.hasCategory(Intent.CATEGORY_HOME)) return;
        if (gameDay != null && !stopped) gameDay.read();
        if (prayerHome != null && !stopped) prayerHome.read();
        if (nowPlaying != null && !stopped) nowPlaying.refreshSessions();
        if (weatherHome != null && !stopped) weatherHome.read();
        if (tvChannels != null && !singleRow && !stopped) tvChannels.load(this::applyChannels);
        if (stopped || !inFront) {
            // Returning to Home from another app or Hub via Home button (note: onStart() may run before
            // onNewIntent() and clear `stopped`, whereas `inFront` stays false until onResume()):
            // KEEP lastHomeSection, lastFocused, lastFocusedKey, and widget/channel focus!
            tileRefresh.onHomeAgain();
        } else {
            // Already on Home: pressing Home gently jumps back to the first Dock/Grid tile.
            grid.scrollToPosition(0);
            lastHomeSection = 0;
            lastFocused = 0;
            lastDockSlot = 0;
            lastFocusedKey = adapter.getItemCount() > 0 ? adapter.keyAt(0) : null;
            grid.post(() -> focusTile(0));
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        returningFromStop = stopped;
        stopped = false;
        started = true;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(timeReceiver, timeFilter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(timeReceiver, timeFilter);
        }
        updateClockVisibility();
        clockRefresh.start();   // with timeReceiver: while Home is visible, paused or not
        tileRefresh.onStart();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        inFront = true;
        TvWebRemoteServer.ensureStarted(this);
        TvWebRemoteServer.setActiveActivity(this);
        applyRightContrast();
        LiquidGlassWidgetLayout.refreshTree(root);
        if (grid != null) grid.invalidate();
        scheduleAmbientMusicCheck();
        handler.postDelayed(() -> {
            if (inFront) StorageMonitor.checkOnHomeResume(MainActivity.this);
        }, 3500L);
        // A festival that started or ended while Home was in the background: rebuild with or without it.
        if (festive != festival.active(LocalDate.now())) {
            recreate();
            return;
        }
        // Something changed in Launcher settings: rebuild with it, however the settings were left. Only Back
        // delivered their RESULT_OK; Home (the remote's button) clears them off this task and the result comes
        // back cancelled, so a new wallpaper or layout waited for the next process start.
        if (overlayNeedsRecreate) {
            overlayNeedsRecreate = false;
            overlaySettingsDirty = false;
            recreate();
            return;
        }
        if (Config.settingsChanged(settingsRevision, settingsRevision())) {
            recreate();
            return;
        }
        if (overlaySettingsDirty) {
            overlaySettingsDirty = false;
            TopFade.applyLayer(grid);
            if (glass != null) glass.invalidate();
            if (grid != null) {
                grid.invalidateItemDecorations();
                grid.invalidate();
            }
            if (controlCenter != null) {
                controlCenter.refreshGlassTheme();
                controlCenter.refreshDynamicInfo();
            }
            if (wallpaperPlayer != null) wallpaperPlayer.reloadCustomWallpaper();
            if (tvChannels != null && !singleRow) tvChannels.load(this::applyChannels);
            if (weatherHome != null) weatherHome.read();
            if (prayerHome != null) prayerHome.read();
            reloadApps(false);
        }
        restartIdleClock();
        promptsPaused = false;
        if (root instanceof ViewGroup) {
            root.post(() -> MotionFX.animateReturnIfNeeded((ViewGroup) root));
        }
        if (grid.getAdapter() == null) grid.setAdapter(adapter);   // dropped by onTrimMemory
        final boolean wasStopped = returningFromStop;
        returningFromStop = false;
        TileRefresh.Action refreshAct = tileRefresh.onResume(packagesChangedSinceRebuild());
        switch (refreshAct) {
            case REBUILD:
                tilesReady = false;
                reloadApps(true);
                break;
            case REFOCUS:
                // The same tiles: only the focus goes back, as after a rebuild, without replaying the entrance.
                tilesReady = false;
                reloadApps(true, false, false);
                break;
            default:
                if (wasStopped && appLibrary == null) {
                    // Returning from a Hub or external app without rebuild: ensure focus stays in lastHomeSection
                    // (e.g. the exact Widget / Top Bar / Recent Channel opened) instead of slipping to Dock!
                    root.post(this::restoreLastHomeSectionFocus);
                }
                break;
        }
        if (openLiveTvAfterBoot()) return;
        updateGreeting();
        if (PrayerHome.getSlideScheduleSec(this) <= 0) prayerSlide = 0;
        prayerSlideChangedAtMs = SystemClock.elapsedRealtime();
        movieSlideChangedAtMs = SystemClock.elapsedRealtime();
        monitorSlideChangedAtMs = SystemClock.elapsedRealtime();
        updatePanel();
        // Back from an app opened from its tile, focus is still on that tile, so the cinematic "Last opened" line kept
        // the time from before this launch ("2 days ago" right after opening it). Refresh it.
        if (cinematic && heroMeta != null && lastFocused >= 0 && lastFocused < adapter.appCount()) updateHeroMeta(lastFocused);
        // The network and Inputs pills keep their state while Home is in the background, and callbacks update them
        // when the network or the inputs change, so this refresh only catches anything missed. Its binder calls
        // (about 7 ms on a TCL C755, most of it WifiManager.getConnectionInfo) would hold up the first frame back
        // on Home, so after the first resume it runs once that frame is drawn.
        if (pillsShown) {
            refreshPillsAfterNextDraw();
        } else {
            updateWifiLabel();
            updateInputsButton();
            pillsShown = true;
        }
        if (showStats) startStats();
        if (gameDay != null) gameDay.start();
        BroadcastRights.ensureLoadedAndRefresh(this, () -> handler.post(() -> {
            if (!stopped) updateSportsPanel();
        }));
        if (prayerHome != null) prayerHome.start();
        if (nowPlaying != null) nowPlaying.start();
        if (weatherHome != null) weatherHome.start();
        if (tvChannels != null && !singleRow) {
            tvChannels.startObserving(this::applyChannels);
        }
        sky.update();
        wallpaperPlayer.start();
        handler.postDelayed(minuteTick, MINUTE_MS);
        if (festive && lamp != null) {
            lamp.start();
            LocalDate today = LocalDate.now();
            if (!reducedMotion && !today.equals(lastPetalShower)) {
                lastPetalShower = today;
                handler.postDelayed(this::playPetalShower, 450);
            }
        }
        if (pendingRemoteAction != null) {
            runPendingRemoteAction();
        }
    }

    /** Launcher settings' change count (Config.SETTINGS_REVISION_KEY); onResume rebuilds Home when it moved. */
    private long settingsRevision() {
        return getSharedPreferences(Config.SETTINGS_NAME, MODE_PRIVATE).getLong(Config.SETTINGS_REVISION_KEY, 0);
    }

    /**
     * Only "Reorder tiles" in Launcher settings still answers with a result: Home rebuilds (the saved choices are
     * reloaded) and then enters reorder mode. Every other change is picked up in onResume through the change count.
     */
    private static final int VOICE_SEARCH_REQUEST = 4201;
    private static final int ASSIST_SEARCH_REQUEST = 4202;
    private long assistLaunchUptimeMs = 0L;

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == ASSIST_SEARCH_REQUEST) {
            // If Google Katniss rejected our caller signature and immediately returned CANCELED (<900ms),
            // seamlessly execute pending query via handleSearchQuery or open Katniss voice+keyboard bar.
            if (resultCode == RESULT_CANCELED
                    && android.os.SystemClock.uptimeMillis() - assistLaunchUptimeMs < 900L) {
                if (pendingAssistQuery != null && !pendingAssistQuery.isEmpty()) {
                    String pq = pendingAssistQuery;
                    pendingAssistQuery = null;
                    handleSearchQuery(pq);
                } else {
                    launchSpeechSearchFallback();
                }
            }
            return;
        }
        if (requestCode == VOICE_SEARCH_REQUEST && resultCode == RESULT_OK && data != null) {
            ArrayList<String> matches = data.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS);
            if (matches != null && !matches.isEmpty()) {
                String query = matches.get(0);
                if (query != null && !query.trim().isEmpty()) handleSearchQuery(query.trim());
            }
            return;
        }
        if (requestCode == LAUNCHER_SETTINGS_REQUEST && resultCode == RESULT_OK
                && data != null && data.getBooleanExtra(LauncherSettingsActivity.EXTRA_REORDER, false)) {
            getIntent().putExtra(LauncherSettingsActivity.EXTRA_REORDER, true);
            // The old activity must not consume the pending action, or rebuild a second time in onResume.
            settingsRecreationPending = true;
            settingsRevision = settingsRevision();
            recreate();
        }
    }

    private void startPendingSettingsReorder() {
        if (settingsRecreationPending || !tilesReady || !hasWindowFocus() || isFinishing()
                || !getIntent().getBooleanExtra(LauncherSettingsActivity.EXTRA_REORDER, false)) return;
        getIntent().removeExtra(LauncherSettingsActivity.EXTRA_REORDER);
        toggleReorder();
    }

    /** Rebuilds the tiles (and the module cards), then puts focus back where it was. */
    private void reloadApps(boolean animate) {
        reloadApps(animate, true);
    }

    /** @param rebuild false keeps the tiles as they are and only puts focus back (TileRefresh.Action.REFOCUS). */
    private void reloadApps(boolean animate, boolean rebuild) {
        reloadApps(animate, rebuild, true);
    }

    /**
     * @param entrance false puts focus back as an animated reload would, without replaying the tiles' entrance:
     *                 on a return to the same tiles it would only mark a change that didn't happen.
     */
    private void reloadApps(boolean animate, boolean rebuild, boolean entrance) {
        cancelPendingFocusScroll();
        RecyclerView.ViewHolder footer = grid.findViewHolderForAdapterPosition(adapter.appCount());
        final boolean restoreLibrary = adapter.isLibraryAt(adapter.appCount()) && footer != null
                && footer.itemView.findViewById(R.id.btnLibrary) != null
                && footer.itemView.findViewById(R.id.btnLibrary).hasFocus();
        // Capture the app before rebinding can move focus and overwrite its key.
        final String returnKey = lastFocusedKey;
        final int returnSlot = lastFocused;
        final boolean restoreFocus = appLibrary == null && (animate || grid.hasFocus());
        if (restoreFocus) {
            glassShown = false;
            glass.setAlpha(0f);
            heroShown = false;
            hero.setAlpha(0f);
            ambient.setAlpha(0f);
            heroArt.animate().cancel();
            heroArt.setAlpha(0f);
        }
        if (rebuild) reloadTiles();
        if (animate && entrance && animations && !reducedMotion) {
            grid.scheduleLayoutAnimation();
            // A rebuild redraws the grid anyway; without one the entrance needs a draw to start.
            if (!rebuild) grid.invalidate();
        }

        if (restoreFocus) {
            // Keep a focused footer at the end even when the app count changes.
            if (restoreLibrary) grid.post(this::focusLibrary);
            else restoreFocus();
        } else {
            // A package change must not steal focus from a top button or the Inputs popup.
            int pos = adapter.positionOf(returnKey);
            lastFocused = Math.max(0, Math.min(pos >= 0 ? pos : returnSlot, adapter.appCount() - 1));
            lastFocusedKey = adapter.keyAt(lastFocused);
            if (pos < 0) hideHero();
            // A newly installed app may have brought a card with it.
            tilesReady = true;
            startPendingSettingsReorder();
            showCardPrompt();
        }
    }

    /** True when PackageManager reports apps changed since the last rebuild (one binder call). */
    private boolean packagesChangedSinceRebuild() {
        ChangedPackages changed = getPackageManager().getChangedPackages(packageSequence);
        return changed != null && !changed.getPackageNames().isEmpty();
    }

    private int currentPackageSequence(int since) {
        ChangedPackages changed = getPackageManager().getChangedPackages(since);
        return changed != null ? changed.getSequenceNumber() : since;
    }

    /**
     * Rebuilds the tiles; the module cards the owner chose to show stand in for their app's tile.
     * Every step into the card code runs under CardFeature: if it fails, the tiles are the ordinary
     * ones and cards stay off for this process.
     */
    private void reloadTiles() {
        if (reordering) endReorder();   // an app installed or removed while reordering: keep the order so far
        // Read these before reload(): rebinding can move focus to the first tile and overwrite them.
        final String returnKey = lastFocusedKey;
        final int returnSlot = lastFocused;
        final List<Cards.Card> none = Collections.emptyList();
        // An updated app may bring new artwork; the backdrop is cheap to make again.
        heroArtCache.clear();
        heroArtKey = null;
        // One LEANBACK query for both the tiles and the card checks.
        final List<ResolveInfo> leanback = getPackageManager().queryIntentActivities(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER), 0);
        cards = moduleCards ? CardFeature.run(() -> Cards.discover(this, hiddenApps,
                () -> Cards.load(Cards.storeFile(this)), leanback), none) : none;
        adapter.reload(cards.isEmpty() ? none : CardFeature.run(() -> Cards.shown(cards), none), leanback);
        lastFocusedKey = returnKey;
        lastFocused = returnSlot;
        packageSequence = currentPackageSequence(packageSequence);
    }

    /**
     * Return to the exact Home element we left from (Widget, Top Bar button, Recent Channel,
     * Preview Channel, App Library, or App Dock/Grid tile) instead of always dumping focus to the Dock.
     */
    private void restoreFocus() {
        final boolean returnToLibrary = libraryFocusPending;
        final String returnKey = lastFocusedKey;
        final int returnSlot = lastFocused;
        grid.post(() -> {
            if (returnToLibrary || libraryFocusPending) {
                focusLibrary();
            } else if (!restoreNonGridSectionFocus()) {
                int pos = adapter.positionOf(returnKey);
                focusTile(pos >= 0 ? pos : returnSlot);
            }
            tilesReady = true;
            startPendingSettingsReorder();
            showCardPrompt();
        });
    }

    /** Restores focus to Widget / Top Bar / Recent Channel / Preview Channel if that's where the user left Home from. */
    private boolean restoreNonGridSectionFocus() {
        if (lastHomeSection == 1 && focusLastWidget()) {
            return true;
        }
        if (lastHomeSection == 2 && focusLastTopHeader(null)) {
            return true;
        }
        if (lastHomeSection == 3 && sparkleShelf != null && sparkleShelf.getVisibility() == View.VISIBLE
                && sparkleShelfAdapter != null && sparkleShelfAdapter.getItemCount() > 0) {
            focusSparkleShelf();
            return true;
        }
        if (lastHomeSection == 4 && lastPreviewChannelIdx >= 0 && adapter != null
                && lastPreviewChannelIdx < adapter.channelCount()) {
            focusChannelRow(lastPreviewChannelIdx);
            return true;
        }
        return false;
    }

    private void restoreLastHomeSectionFocus() {
        if (isFinishing() || appLibrary != null || (controlCenter != null && controlCenter.isOpen())) return;
        if (lastHomeSection == 1) {
            View cur = getCurrentFocus();
            boolean alreadyOnWidget = cur != null && (cur == racePanel || cur == prayerPanel
                    || cur == moviePanel || cur == monitorPanel || cur == nowPlayingCard
                    || (widgetShelf != null && isDescendantOf(cur, widgetShelf)));
            if (!alreadyOnWidget) focusLastWidget();
        } else if (lastHomeSection == 2) {
            View cur = getCurrentFocus();
            View tb = findViewById(R.id.topButtons);
            boolean alreadyOnTop = cur != null && (cur == calendarHeader || cur == weatherHeader
                    || (tb != null && isDescendantOf(cur, tb)));
            if (!alreadyOnTop) focusLastTopHeader(null);
        } else if (lastHomeSection == 3) {
            View cur = getCurrentFocus();
            boolean alreadyOnSparkle = cur != null && sparkleShelf != null && isDescendantOf(cur, sparkleShelf);
            if (!alreadyOnSparkle) focusSparkleShelf();
        }
    }

    /** Any key on Home restarts the countdown to the idle clock. */
    @Override
    public void onUserInteraction() {
        super.onUserInteraction();
        restartIdleClock();
        if (sparkleShelf != null && sparkleShelf.hasFocus()) {
            wakeSparkleShelfAndScheduleDim(true);
        } else if (sparkleShelfDimmed) {
            wakeSparkleShelfAndScheduleDim(false);
        }
    }

    private void restartIdleClock() {
        root.removeCallbacks(showIdleClock);
        if (resumed && idleClockMs > 0) root.postDelayed(showIdleClock, idleClockMs);
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        inFront = false;
        TvWebRemoteServer.clearActiveActivity(this);
        // No UP reaches a paused Home, so a vendor-key hold it saw go down would still open its app later.
        // Only Home's own share is dropped: a key service that saw the same DOWN keeps its hold.
        RemoteKeys.release(this);
        cancelHoldOk();
        if (root instanceof ViewGroup) MotionFX.cancelReturnOverlay((ViewGroup) root);
        root.removeCallbacks(showIdleClock);
        endReorder();   // Home or another app while reordering keeps the order so far
        wallpaperPlayer.stop();
        stopAmbientAnimation();
        hero.animate().cancel();
        ambient.animate().cancel();
        heroArt.animate().cancel();
        handler.removeCallbacks(minuteTick);
        handler.removeCallbacks(openWhenOnline);
        startPending = null;   // leaving Home before the network came back: the boot's app stays closed
        stopStats();
        if (gameDay != null) gameDay.stop();
        if (prayerHome != null) prayerHome.stop();
        if (nowPlaying != null) nowPlaying.stop();
        if (weatherHome != null) weatherHome.stop();
        if (tvChannels != null) tvChannels.stopObserving();
        if (controlCenter != null && controlCenter.isOpen()) controlCenter.close();
        stopSparklePreview();
        handler.removeCallbacks(turnTick);
        handler.removeCallbacks(liveScoreTick);
        handler.removeCallbacks(movieRotateTick);
        handler.removeCallbacks(monitorRotateTick);
        handler.removeCallbacks(prayerRotateTick);
        stopPrayerAutoScroll();
        if (spotlightTask != null) {
            handler.removeCallbacks(spotlightTask);
            spotlightTask = null;
        }
        if (clearBackdropTask != null) {
            handler.removeCallbacks(clearBackdropTask);
            clearBackdropTask = null;
        }
        if (lamp != null) lamp.stop();
        cancelPendingFocusScroll();
        // Nothing of ours stays on screen over another app; an undecided prompt simply returns next time.
        if (cardPrompt != null) cardPrompt.dismiss();
        if (appLibrary != null) appLibrary.close();
        if (openPopup != null) openPopup.dismiss();
    }

    @Override
    protected void onStop() {
        super.onStop();
        started = false;
        unregisterReceiver(timeReceiver);
        clockRefresh.stop();
        handler.removeCallbacks(clockCheck);
        stopped = true;
        tileRefresh.onStop();
        // With a key helper on, the process stays in the foreground: Android sends RUNNING_LOW once, often while
        // Home is still in front (which keeps everything), and calls onTrimMemory again only when the level
        // changes. Read the level now that Home is gone, so the tiles go even when the callback came too early.
        android.app.ActivityManager.RunningAppProcessInfo state = new android.app.ActivityManager.RunningAppProcessInfo();
        android.app.ActivityManager.getMyMemoryState(state);
        if (MemoryTrimPolicy.shouldRelease(state.lastTrimLevel, started)) {
            onTrimMemory(state.lastTrimLevel);
        } else if (MemoryTrimPolicy.isAutoTrimEnabled(this)) {
            releaseBackgroundCaches();
        }
    }

    /** Evicts RAM bitmap caches while Home is in background without losing scroll/focus state. */
    private void releaseBackgroundCaches() {
        heroArtCache.clear();
        heroArtKey = null;
        channelGlowCache.evictAll();
        wallpaperPlayer.releaseForMemoryPressure();
        if (tvChannels != null) tvChannels.clearMemory();
        if (appBackdropProvider != null) appBackdropProvider.clearMemory();
        if (tmdbCatalog != null) tmdbCatalog.clearMemory();
        if (teamLogos != null) teamLogos.clearMemory();
    }

    /**
     * Another app needs the memory while Home is in the background: let go of every tile's artwork, and
     * rebuild it when Home comes back. When Auto RAM Trim is enabled, UI_HIDDEN also evicts bitmap caches
     * immediately while keeping focus position intact.
     */
    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (!started && level == TRIM_MEMORY_UI_HIDDEN && MemoryTrimPolicy.isAutoTrimEnabled(this)) {
            releaseBackgroundCaches();
            return;
        }
        // RUNNING_LOW and CRITICAL also arrive while Home is visible when an accessibility service keeps the
        // process in the foreground; never blank the screen the owner is looking at.
        if (!MemoryTrimPolicy.shouldRelease(level, started)) return;
        adapter.clear();
        // Detach the adapter too: with Home stopped no layout pass runs, so the tile views (and the bitmaps
        // they hold) would stay attached until Home comes back. setAdapter(null) recycles them now.
        grid.setAdapter(null);
        grid.getRecycledViewPool().clear();
        releaseBackgroundCaches();
        tileRefresh.invalidate();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            startPendingSettingsReorder();
            if (libraryFocusPending && appLibrary == null) focusLibrary();
            showCardPrompt();
        } else {
            cancelHoldOk();   // a dialog or another window took the remote while OK was held
        }
    }

    /** Hides the glass when focus leaves app tiles and channel cards (added in onCreate, removed in onDestroy). */
    private final ViewTreeObserver.OnGlobalFocusChangeListener glassFocusListener = (oldF, newF) -> {
        boolean onTile = newF != null && (newF.getId() == R.id.card || newF.getId() == R.id.programCard);
        if (!onTile) hideGlass();
    };

    private void onStorageMounted() {
        if (!waitingForStorage) return;
        waitingForStorage = false;
        handler.removeCallbacks(storageTimeout);
        unregisterReceiver(storageReceiver);
        reloadApps(false);
        if (appLibrary != null) appLibrary.refresh();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ViewTreeObserver tree = getWindow().getDecorView().getViewTreeObserver();
        if (tree.isAlive()) tree.removeOnGlobalFocusChangeListener(glassFocusListener);
        RemoteKeys.release(this);
        cancelHoldOk();
        if (gameDay != null) gameDay.shutdown();
        if (prayerHome != null) prayerHome.shutdown();
        if (nowPlaying != null) nowPlaying.shutdown();
        if (weatherHome != null) weatherHome.shutdown();
        if (tvChannels != null) tvChannels.shutdown();
        handler.removeCallbacks(channelGlowResync);
        AppNotificationStore.removeListener(notifBadgeListener);
        if (teamLogos != null) teamLogos.shutdown();
        if (liveMatchScores != null) liveMatchScores.shutdown();
        if (bwfWorldTour != null) bwfWorldTour.shutdown();
        if (appBackdropProvider != null) appBackdropProvider.shutdown();
        stopSparklePreview();
        unregisterReceiver(packageReceiver);
        if (openOnStartOnWake) unregisterReceiver(wakeReceiver);
        if (waitingForStorage) {
            handler.removeCallbacks(storageTimeout);
            unregisterReceiver(storageReceiver);
            waitingForStorage = false;
        }
        wallpaperPlayer.close();
        ConnectivityManager cm = getApplicationContext().getSystemService(ConnectivityManager.class);   // as registered
        TvInputManager tim = (TvInputManager) getSystemService(TV_INPUT_SERVICE);
        if (tim != null) tim.unregisterCallback(inputCallback);
        if (cm != null) {
            cm.unregisterNetworkCallback(networkCallback);
            cm.unregisterNetworkCallback(vpnCallback);
        }
    }

    /**
     * A Settings button sent as a keycode (settings_key_keycodes, e.g. 83 on TCL Google TV remotes) opens the same
     * thing HomeKeyService would. While that service runs it consumes the key first; without it (not enabled,
     * or switched off by a force-stop) the stock launcher that used to handle the key is gone, and the button did
     * nothing even on Home.
     */
    private boolean handleSettingsKey(KeyEvent event) {
        for (int code : settingsKeycodes) {
            if (event.getKeyCode() != code) continue;
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
                Intent settings = settingsKeyPanel ? new Intent(this, QuickSettingsActivity.class)
                        : systemIntent(Settings.ACTION_SETTINGS);
                // settings_key_clear_task, as in HomeKeyService: Back from Settings goes Home, not to a vendor page.
                if (settingsKeyClearTask && !settingsKeyPanel) settings.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK);
                open(settings);
            }
            return true;
        }
        return false;
    }

    // ---- reorder ---------------------------------------------------------------------------------

    /** Blue the glass turns while reorder mode is on. */
    private static final int REORDER_ACCENT = 0xFF6EC1FF;

    /**
     * Reorder mode (top-bar button). While it is on, every key comes here first:
     * - nothing carried: arrows move focus as usual; OK on a tile picks it up instead of opening the app;
     *   Back ends the mode and saves the order.
     * - a tile carried: arrows move it; Back (or OK) puts it down and the mode stays on for the next one.
     * Other keys (volume, Home) pass through; leaving the launcher ends the mode and saves.
     */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        // A real key, not onUserInteraction: that also runs when the firmware starts Live TV over Home at power-on.
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            HomeKeyService.keyOnHome();
            scheduleAmbientMusicCheck();
        }
        if (homeIgnoreChannelKeys && RemoteKeys.isChannelKey(event.getKeyCode())) return true;
        // Vendor keys (TCL Netflix button, 4062) never reach the key services, only the focused window, so their
        // "hold:" entries run here too or nowhere. Only while resumed: onPause releases Home's holds, and a DOWN
        // taken after that would arm one nothing releases.
        if (resumed && event.getKeyCode() >= 1000 && RemoteKeys.handle(this, event, homeAppKeys.get(event.getKeyCode()),
                homeHoldAppKeys.get(event.getKeyCode()))) return true;
        if (handleSettingsKey(event)) return true;
        if (holdOk(event)) return true;
        if (tileMenuEnabled && !reordering && openPopup == null && cardPrompt == null
                && event.getKeyCode() == KeyEvent.KEYCODE_MENU) {
            int position = focusedTilePosition();
            if (position >= 0 && position < adapter.appCount()
                    && !getPackageName().equals(adapter.packageAt(position))) {
                if (RemoteKeys.menuReleased(event.getAction(), event.getFlags())) {
                    onTileLongPress(position, getCurrentFocus());
                }
                return true;
            }
        }
        if (!reordering) return super.dispatchKeyEvent(event);
        if (dockEditing) return dispatchDockEdit(event);
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        int code = event.getKeyCode();
        boolean ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_NUMPAD_ENTER;
        boolean back = code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE;
        if (movingKey != null) {
            switch (code) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                case KeyEvent.KEYCODE_DPAD_UP:
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    if (down) moveBy(code);
                    return true;
                default:
                    if (ok || back) {
                        if (!down) drop();
                        return true;
                    }
                    return super.dispatchKeyEvent(event);
            }
        }
        if (back) {
            if (!down) endReorder();
            return true;
        }
        int pos = focusedTilePosition();
        View focus = getCurrentFocus();
        if (ok && focus != null && focus.getId() == R.id.btnLibrary) {
            // The App library pill sits in the grid but is no tile: OK ends the mode (saving the order) and opens it.
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
                endReorder();
                onLibraryRequested();
            }
            return true;
        }
        if (ok && grid.hasFocus()) {
            // RecyclerView can briefly report NO_POSITION during a move or rebind. Still consume
            // OK on the grid: falling through would let the focused card open its app in reorder mode.
            if (!down && pos >= 0) pickUp(pos);
            return true;
        }
        return super.dispatchKeyEvent(event);   // arrows navigate; OK on a top-bar pill works as usual
    }

    /** Adapter position of the focused tile, or -1 when focus is not on a tile. */
    private int focusedTilePosition() {
        View f = getCurrentFocus();
        if (f == null || f.getId() != R.id.card || !(f.getParent() instanceof View)) return -1;
        return grid.getChildAdapterPosition((View) f.getParent());
    }

    /** The reorder button: turns the mode on (focus goes back to the last tile), or off again. */
    private void toggleReorder() {
        if (reordering) {
            endReorder();
            return;
        }
        if (!beginReorder()) return;
        focusTile(Math.max(0, Math.min(lastFocused, adapter.movableCount() - 1)));
        Toast.makeText(this, R.string.reorder_hint, Toast.LENGTH_LONG).show();
    }

    /** The start shared by reorder and edit-dock mode. False when there is nothing to move. */
    private boolean beginReorder() {
        if (adapter.movableCount() < 2) return false;
        // Before the reload below: once it has dropped the empty slots, the dock row also shows grid apps.
        dockInSession = new HashSet<>();
        dockedAtStart = adapter.dockFilled();
        for (int i = 0; i < Math.min(dockedAtStart, adapter.movableCount()); i++) dockInSession.add(adapter.keyAt(i));
        adapter.setReordering(true);
        if (adapter.hasEmptySlots()) reloadTiles();   // every position must hold a tile that can move
        reordering = true;
        orderAtStart = adapter.movableKeys();
        glass.setAccent(REORDER_ACCENT);
        btnReorder.setActivated(true);
        return true;
    }

    /** Edit dock (Settings menu): focus goes to the first dock place, which OK then chooses. */
    private void startDockEdit() {
        if (reordering) endReorder();
        if (!beginReorder()) return;
        dockEditing = true;
        dockEditSlot = -1;
        focusTile(0);
        Toast.makeText(this, R.string.dock_edit_hint, Toast.LENGTH_LONG).show();
    }

    /**
     * Keys in edit-dock mode. First OK on a dock tile chooses that place (the other dock tiles dim) and focus moves
     * to the grid; then OK on any tile swaps that app into the place, saves the order and ends the mode. Back goes
     * one step back: from choosing the app to choosing the place, and from there out of the mode.
     */
    private boolean dispatchDockEdit(KeyEvent event) {
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        int code = event.getKeyCode();
        boolean ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_NUMPAD_ENTER;
        boolean back = code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE;
        if (back) {
            if (!down) {
                if (dockEditAppKey != null) {
                    endReorder();   // "Add to dock" cancelled before a place was chosen
                } else if (dockEditSlot >= 0) {
                    int slot = dockEditSlot;
                    dockEditSlot = -1;
                    dimOthers();
                    focusTile(slot);
                } else {
                    endReorder();
                }
            }
            return true;
        }
        int pos = focusedTilePosition();
        if (ok && pos >= 0) {
            if (!down) {
                int n = adapter.movableCount();
                if (dockEditAppKey != null) {
                    if (pos < Math.min(COLUMNS, n)) {
                        int from = adapter.positionOf(dockEditAppKey);
                        if (from >= 0) swapIntoDock(pos, from);
                        else endReorder();
                    }
                } else if (dockEditSlot < 0) {
                    if (pos < Math.min(COLUMNS, n)) {
                        dockEditSlot = pos;
                        dimOthers();
                        focusTile(Math.min(COLUMNS, n - 1));
                        Toast.makeText(this, R.string.dock_edit_pick_app, Toast.LENGTH_LONG).show();
                    }
                } else if (pos < n) {
                    swapIntoDock(dockEditSlot, pos);
                }
            }
            return true;   // never opens the app while editing
        }
        return super.dispatchKeyEvent(event);   // arrows navigate as usual
    }

    /**
     * Edit-dock mode started from the tile menu. A dock app: its place is already chosen, so focus goes to the grid
     * for the app to put there. A grid app: it is already chosen, so focus goes to the dock for the place.
     */
    private void startDockEditFor(String key, boolean inDock) {
        if (reordering) endReorder();
        if (!beginReorder()) return;
        dockEditing = true;
        int pos = adapter.positionOf(key);   // beginReorder can rebuild the tiles
        int n = adapter.movableCount();
        if (pos < 0) {
            endReorder();
        } else if (inDock) {
            dockEditSlot = pos;
            dimOthers();
            focusTile(Math.min(COLUMNS, n - 1));
            Toast.makeText(this, R.string.dock_edit_pick_app, Toast.LENGTH_LONG).show();
        } else {
            dockEditAppKey = key;
            focusTile(0);
            Toast.makeText(this, R.string.dock_edit_pick_place, Toast.LENGTH_LONG).show();
        }
    }

    /** Puts the app at pos into dock place slot, and the app that was there where the chosen one was; then saves. */
    private void swapIntoDock(int slot, int pos) {
        String slotKey = adapter.keyAt(slot);
        if (pos != slot) {
            keepScroll(() -> {
                adapter.move(pos, slot);
                adapter.move(adapter.positionOf(slotKey), pos);
            });
            if (pos >= COLUMNS) dockInSession.remove(slotKey);
        }
        // Outside the check: with no empty slots shown, the chosen app may already sit in the free place.
        dockInSession.add(adapter.keyAt(slot));
        endReorder();
        refocusAfterLayout(slot);
    }

    private void pickUp(int pos) {
        if (pos >= adapter.movableCount()) return;   // the "Default home" tile stays put
        movingKey = adapter.keyAt(pos);
        dimOthers();
    }

    /** Puts the carried tile down where it is; the mode stays on. */
    private void drop() {
        movingKey = null;
        dimOthers();
    }

    /** Applies tileAlpha to every attached tile (carried tile bright; the rest dim while reordering). */
    private void dimOthers() {
        for (int i = 0; i < grid.getChildCount(); i++) {
            View item = grid.getChildAt(i);
            item.setAlpha(tileAlpha(grid.getChildAdapterPosition(item)));
        }
    }

    /** A tile's alpha: the carried tile stays bright; every other tile is dim while reordering, including after a
     * drop, until Back ends the mode. In edit-dock mode, dock tiles other than the chosen place are dimmed. */
    private float tileAlpha(int adapterPos) {
        int pos = adapter != null ? adapter.appIndexAt(adapterPos) : adapterPos;
        if (pos < 0) return 1f;
        if (movingKey != null) {
            return movingKey.equals(adapter.keyAt(pos)) ? 1f : 0.45f;
        }
        return GridNavigation.idleAlpha(pos, COLUMNS, dockEditing, dockEditSlot, reordering);
    }

    /** Ends the mode and saves the order if it changed since the mode started. */
    private void endReorder() {
        if (!reordering) return;
        dockEditing = false;
        dockEditSlot = -1;
        dockEditAppKey = null;
        drop();
        reordering = false;
        dimOthers();   // drop() ran while reordering was still on; restore full brightness now the mode is off
        adapter.setReordering(false);
        glass.setAccent(festive ? festival.accentColor() : 0);
        btnReorder.setActivated(false);
        List<String> keys = adapter.movableKeys();
        List<String> before = orderAtStart;
        orderAtStart = null;
        // fill_dock false: the dock is what the owner put there, saved with its size, so the empty slots that
        // come back after the mode go after it (#499). With fill_dock true every dock slot holds an app anyway.
        int docked = -1;
        if (fillDockLeavesSlots) {
            docked = DockSlots.dockCount(keys, COLUMNS, dockInSession);
            keys = DockSlots.dockFirst(keys, COLUMNS, dockInSession);
        }
        dockInSession = null;
        if (!keys.equals(before) || (fillDockLeavesSlots && docked != dockedAtStart)) {
            Order order = new Order(Order.dockKey(dockApps), keys, docked);
            if (Order.save(Order.file(this), order)) {
                adapter.setSavedOrder(Order.ranks(order, dockApps), Order.docked(order, dockApps));
            } else {
                Toast.makeText(this, R.string.reorder_not_saved, Toast.LENGTH_SHORT).show();
            }
        }
        if (fillDockLeavesSlots) reloadTiles();   // the empty dock slots left out while reordering come back
    }

    /**
     * Moves the carried tile one step. Left and Right wrap across rows, like a list; Up and Down move a whole row,
     * and Down into a short last row lands on its last tile. Nothing moves past either end or up into the top bar.
     */
    private void moveBy(int keyCode) {
        int from = adapter.positionOf(movingKey);
        int n = adapter.movableCount();
        if (from < 0 || from >= n) {
            drop();
            return;
        }
        // A single row has no rows to move between: Up and Down leave the carried tile where it is.
        if (singleRow && (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN)) return;
        int to;
        // rtl_app_grid (Hebrew) mirrors the grid: position 0 is on the right, so Left moves towards the end.
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) to = rtlAppGrid ? from + 1 : from - 1;
        else if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) to = rtlAppGrid ? from - 1 : from + 1;
        else if (keyCode == KeyEvent.KEYCODE_DPAD_UP) to = from - COLUMNS;
        else if (from + COLUMNS < n) to = from + COLUMNS;
        else to = from / COLUMNS < (n - 1) / COLUMNS ? n - 1 : from;
        if (to < 0 || to >= n || to == from) return;
        keepScroll(() -> adapter.move(from, to));
        // The owner carries this tile: where it lands decides whether it is in the dock, not dock_apps (#499).
        if (to < COLUMNS) dockInSession.add(movingKey);
        else dockInSession.remove(movingKey);
        refocusAfterLayout(to);
    }

    /**
     * Applies an adapter change without the grid jumping. After a move the layout manager anchors on the focused
     * tile, keeping it at its old place on screen and shifting every other row; pinning the first visible row at its
     * current offset as the next layout's anchor keeps the scroll where it was. onTileFocused still scrolls
     * afterwards if the moved tile itself ends up off screen.
     */
    private void keepScroll(Runnable change) {
        GridLayoutManager lm = (GridLayoutManager) grid.getLayoutManager();
        int first = lm.findFirstVisibleItemPosition();
        View firstView = first != RecyclerView.NO_POSITION ? lm.findViewByPosition(first) : null;
        // single_row scrolls sideways, so its first visible tile is pinned by its left edge instead; mirrored by
        // rtl_app_grid, the row is laid out from the right, and the offset counts from the right edge.
        int offset = firstView == null ? 0
                : singleRow && rtlAppGrid ? grid.getWidth() - grid.getPaddingRight() - lm.getDecoratedRight(firstView)
                : singleRow ? lm.getDecoratedLeft(firstView) - grid.getPaddingLeft()
                : lm.getDecoratedTop(firstView) - grid.getPaddingTop();
        change.run();
        if (firstView != null) lm.scrollToPositionWithOffset(first, offset);
    }

    /**
     * Once the grid has applied the change, put the glass (and focus, if the move dropped it) on the tile at pos.
     * The grid has a fixed size, so it applies adapter changes on the next animation frame rather than in a layout
     * pass; until then it cannot find the tile by position. Wait frame by frame (at most 10) for that. No focus
     * change fires for a moved tile, so focusTile's already-focused path calls onTileFocused itself.
     */
    private void refocusAfterLayout(int pos) {
        grid.postOnAnimation(new Runnable() {
            int frames;

            @Override
            public void run() {
                if ((grid.hasPendingAdapterUpdates() || grid.isLayoutRequested()) && ++frames < 10) {
                    grid.postOnAnimation(this);
                    return;
                }
                focusTile(pos);
                dimOthers();   // views that came into view or were rebound during the move
            }
        });
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (controlCenter != null && controlCenter.isOpen()) {
            controlCenter.close();
            return;
        }
        // Home screen: Back goes nowhere, unless back_opens_clock is on.
        if (backOpensClock) startActivity(new Intent(this, ClockActivity.class));
    }

    // ---- glass highlight -------------------------------------------------------------------------

    @Override
    public void onLibraryRequested() {
        if (appLibrary != null) appLibrary.close();
        if (openPopup != null) openPopup.dismiss();
        libraryFocusPending = false;
        libraryFromTopBar = false;
        libraryFromVpnPill = false;
        appLibrary = new AppLibraryDialog(this, animations, reducedMotion, appLibrarySelection, libraryOkOpens, adapter::containsPackage, () -> reloadApps(false), () -> {
            appLibrary = null;
            openPopup = null;
            if (libraryFromTopBar) {
                libraryFromTopBar = false;
                btnLibraryTop.requestFocus();
                return;
            }
            boolean fromVpnPill = libraryFromVpnPill;
            libraryFromVpnPill = false;
            // The VPN pill can hide while the library is open (its VPN dropped): then focus goes as from the grid.
            if (fromVpnPill && btnVpn.getVisibility() == View.VISIBLE) {
                btnVpn.requestFocus();
                return;
            }
            libraryFocusPending = true;
            grid.post(() -> {
                if (libraryFocusPending && appLibrary == null && hasWindowFocus() && !isFinishing()) focusLibrary();
            });
        }, libraryExcludedApps);
        openPopup = appLibrary.popup;
        appLibrary.show();
    }

    private void updateTopShelvesForScroll(RecyclerView rv) {
        int rawShift = 0;
        if (rv != null) {
            RecyclerView.LayoutManager lm = rv.getLayoutManager();
            if (lm instanceof GridLayoutManager) {
                View firstDock = lm.findViewByPosition(0);
                if (firstDock == null) {
                    // Dock row has scrolled completely off the top of the screen.
                    rawShift = rv.getHeight() > 0 ? rv.getHeight() : Math.round(400 * density);
                } else {
                    rawShift = Math.max(0, rv.getPaddingTop() - (firstDock.getTop() - Math.round(6 * density)));
                }
            } else if (rv.canScrollVertically(-1)) {
                rawShift = rv.computeVerticalScrollOffset();
            }
        }
        // Ignore tiny residual offsets while parked on the Dock so shelves never flicker.
        int shift = rawShift <= Math.round(12 * density) ? 0 : rawShift;
        currentTopShift = shift;

        float widgetAlpha = Math.max(0f, 1f - shift / (90f * density));
        float sparkleAlpha = Math.max(0f, 1f - shift / (72f * density));
        if (shift > 0) {
            handler.removeCallbacks(sparkleShelfDimTask);
            sparkleShelfDimmed = false;
        }
        if (widgetShelf != null) {
            widgetShelf.animate().cancel();
            widgetShelf.setTranslationY(-shift);
            widgetShelf.setAlpha(widgetAlpha);
            boolean showW = widgetAlpha > 0.02f;
            widgetShelf.setVisibility(showW ? View.VISIBLE : View.INVISIBLE);
            widgetShelf.setDescendantFocusability(showW
                    ? ViewGroup.FOCUS_AFTER_DESCENDANTS : ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        }
        if (prayerCompact != null) {
            prayerCompact.animate().cancel();
            prayerCompact.setVisibility(View.GONE);
        }
        if (sparkleShelf != null) {
            boolean hasChannels = sparkleShelfAdapter != null && sparkleShelfAdapter.getItemCount() > 0;
            sparkleShelf.animate().cancel();
            sparkleShelf.setTranslationY(-shift);
            sparkleShelf.setAlpha(sparkleAlpha);
            boolean showS = hasChannels && sparkleAlpha > 0.02f;
            sparkleShelf.setVisibility(showS ? View.VISIBLE : (hasChannels ? View.INVISIBLE : View.GONE));
            if (sparkleShelf instanceof ViewGroup) {
                ((ViewGroup) sparkleShelf).setDescendantFocusability(showS
                        ? ViewGroup.FOCUS_AFTER_DESCENDANTS : ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            }
        }
    }

    private void resetTopShelvesPosition() {
        if (grid != null && grid.canScrollVertically(-1)) {
            grid.scrollToPosition(0);
        }
        updateTopShelvesForScroll(null);
    }

    @Override
    public void onTileFocused(int position, View card) {
        activeChannelCard = null;
        activeChannelIndex = Integer.MIN_VALUE;
        lastFocused = position;
        if (position < COLUMNS) lastDockSlot = position;
        else lastGridAppSlot = position;
        lastFocusedKey = adapter.keyAt(position);
        String focusedPkg = adapter.packageAt(position);
        if (dockRow && !singleRow && position < COLUMNS) {
            String nextPkg = focusedPkg == null ? "" : focusedPkg;
            if (!nextPkg.equals(spotlightPkg)) {
                updateSpotlightChannel(nextPkg);
            }
        }
        if ("se.hedekonsult.sparkle".equals(focusedPkg) && tvChannels != null) {
            clearAppBackdrop();
            TvChannels.ChannelRow sp = tvChannels.pinnedRow();
            if (sp != null && !sp.programs.isEmpty()) {
                scheduleSparklePreview(sp.programs.get(0), false);
            }
        } else {
            stopSparklePreview();
            scheduleAppBackdrop(focusedPkg);
        }
        // Focus restored before the first layout (cold start): the tile has no size yet, and the glass
        // would be sized to 2*pad. Run again once the tile is laid out.
        if (card.getWidth() == 0) {
            card.post(() -> {
                if (card.isFocused() && card.getWidth() > 0) onTileFocused(position, card);
            });
            return;
        }
        // Tile rect in root coordinates, using layout positions (ignores the scale animation).
        Rect r = tileRect;
        r.set(0, 0, card.getWidth(), card.getHeight());
        root.offsetDescendantRectToMyCoords(card, r);
        float pad = GlassView.GLOW_INSET_DP * density;        // matches GlassView's wide glow inset
        float scale = adapter.focusScale();
        float w = card.getWidth() * scale + 2 * pad;
        float h = card.getHeight() * scale + 2 * pad;
        float x = r.exactCenterX() - w / 2f;
        // advanced_effects lifts a focused grid tile by 4dp and the glass follows it; dock tiles stay put (#2135).
        boolean lifted = advancedEffects && !DockSlots.inDockRow(dockRow, singleRow, position, COLUMNS);
        float y = r.exactCenterY() - h / 2f - (lifted ? 4f * density : 0f);

        ViewGroup.LayoutParams lp = glass.getLayoutParams();
        if (lp.width != (int) w || lp.height != (int) h || card.getWidth() != glassCardW) {
            lp.width = (int) w;
            lp.height = (int) h;
            glass.setLayoutParams(lp);
            // GlassView draws its slab inset by pad, i.e. exactly over the zoomed tile: same corners as the tile.
            glass.setRadius(AppAdapter.cornerRadius(card.getWidth(), density) * scale);
        }
        glassCardW = card.getWidth();
        glassCardRect.set(r);
        glassTargetX = x;
        glassTargetY = y;
        // Always tint the soft blurred gradient bloom with the focused app's own adaptive color
        // (unless a festive theme overrides it).
        int accent = festive ? festival.accentColor() : adapter.ambientColorAt(position);
        if (accent != glassAccent) {
            glassAccent = accent;
            glass.setAccent(accent);
        }
        if (!glassShown) {
            springX.cancel();
            springY.cancel();
            glass.setTranslationX(x);
            glass.setTranslationY(y);
            if (animations && !reducedMotion) glass.animate().alpha(1f).setDuration(180).start();
            else glass.setAlpha(1f);
            glassShown = true;
        } else if (!animations) {
            springX.cancel();
            springY.cancel();
            glass.setTranslationX(x);
            glass.setTranslationY(y);
        } else {
            springX.animateToFinalPosition(x - glassScrollShiftX);
            springY.animateToFinalPosition(y - glassScrollShift);
        }
        View item = (View) card.getParent();
        if (dockRow && (singleRow || position < COLUMNS)) {
            // Dock: park it at the bottom of the screen and show the top shelf for this app. In a single row
            // every tile is in the dock's row, which never scrolls vertically.
            int decoratedTop = item.getTop() - (int) (6 * density);
            int dy = decoratedTop - grid.getPaddingTop();
            // A 1px mismatch used to start a scroll on every dock move. Only scroll when the row is
            // actually off; reduced motion does it in one jump so it does not fight the highlight.
            boolean scroll = !singleRow && Math.abs(dy) > (int) (8 * density);
            if (scroll) {
                if (!animations || reducedMotion) grid.scrollBy(0, dy);
                else grid.smoothScrollBy(0, dy);
            } else if (!singleRow) {
                updateTopShelvesForScroll(grid);
            }
            showHero(position, scroll ? r.top - dy : r.top);
        } else {
            // Below the dock (or in a plain grid) the glow follows the tile without the big name; letting it
            // fade out left the grid on plain black.
            showGlowOnly(position);
            // Scroll just enough so the tile and its soft edge remain visible without overshooting.
            int revealPad = Math.min((int) pad, Math.round(18 * density));
            revealRect.set(0, -revealPad * 2, item.getWidth(), item.getHeight() + revealPad);
            grid.requestChildRectangleOnScreen(item, revealRect, reducedMotion);
        }
    }

    /** Refits the glass to the focused holder once the grid layout and tile dimensions settle. */
    private void refitGlass() {
        if (isDestroyed() || adapter.appCount() == 0 || libraryFocusPending) return;
        int pos = Math.max(0, Math.min(lastFocused, adapter.appCount() - 1));
        RecyclerView.ViewHolder vh = grid.findViewHolderForAdapterPosition(pos);
        View card = vh == null ? null : vh.itemView.findViewById(R.id.card);
        if (card == null || card.getWidth() <= 0 || !card.isFocused()) return;
        float pad = GlassView.GLOW_INSET_DP * density;
        float scale = adapter.focusScale();
        int w = (int) (card.getWidth() * scale + 2 * pad);
        int h = (int) (card.getHeight() * scale + 2 * pad);
        // The tile's rect, not only its width: the grid's top padding lands after the tile has its width, so a
        // cold start can leave the glass at the right size and the wrong place. Comparing the rect catches that.
        Rect r = tileRect;
        r.set(0, 0, card.getWidth(), card.getHeight());
        root.offsetDescendantRectToMyCoords(card, r);
        if (!glassShown || card.getWidth() != glassCardW || glass.getWidth() != w || glass.getHeight() != h
                || !glassCardRect.equals(r)) {
            onTileFocused(pos, card);
        }
    }

    // ---- top shelf -------------------------------------------------------------------------------

    private void showHero(int position, float dockTopInRoot) {
        String label = adapter.labelAt(position);
        int color = adapter.ambientColorAt(position);
        float y = dockTopInRoot - 14 * density - 26 * density - hero.getHeight();
        boolean changed = !label.contentEquals(heroName.getText());
        if (cinematic && heroArtAlpha > 0f) showHeroArt(position);

        if (!animations || reducedMotion) {
            // Snap the shelf instead of sliding and fading it: each of those frames repaints the
            // full-screen panel, and this switch exists for the GPUs that cannot afford it.
            hero.animate().cancel();
            ambient.animate().cancel();
            fillHero(position, label);
            hero.setY(y);
            hero.setTranslationX(0f);
            hero.setAlpha(1f);
            if (ambientGlow) {
                setAmbient(color);
                ambient.setAlpha(1f);
            }
            heroShown = true;
            return;
        }

        if (!heroShown) {
            stopAmbientAnimation();
            hero.animate().cancel();
            ambient.animate().cancel();
            fillHero(position, label);
            hero.setY(y);
            hero.setTranslationX(0f);
            hero.animate().alpha(1f).setDuration(260).start();
            if (ambientGlow) {
                setAmbient(color);
                ambient.animate().alpha(1f).setDuration(600).start();
            }
            heroShown = true;
        } else if (changed) {
            hero.animate().cancel();
            hero.animate().alpha(0f).translationX(-12 * density).setDuration(100).withEndAction(() -> {
                fillHero(position, label);
                hero.setY(y);
                hero.setTranslationX(12 * density);
                hero.animate().alpha(1f).translationX(0f).setDuration(180).start();
            }).start();
            if (ambientGlow && advancedEffects) {
                transitionAmbient(color);
            } else if (ambientGlow && color != ambientColor && glowSnap) {
                ambient.animate().cancel();
                setAmbient(color);
                ambient.setAlpha(1f);
            } else if (ambientGlow && color != ambientColor) {
                ambient.animate().alpha(0.35f).setDuration(200).withEndAction(() -> {
                    setAmbient(color);
                    ambient.animate().alpha(1f).setDuration(500).start();
                }).start();
            }
        } else {
            hero.setY(y);
            // onPause cancels the fade-ins, and a second Home during one lands on the same tile, which starts none:
            // finish them, or the shelf and the glow stay dim until focus moves to another app.
            if (hero.getAlpha() < 1f) hero.animate().alpha(1f).setDuration(260).start();
            if (ambientGlow && color == ambientColor && ambient.getAlpha() < 1f) {
                ambient.animate().alpha(1f).setDuration(600).start();
                updateRightContrast(color);
            }
        }
    }

    /** The shelf's text for this dock app: its name and, on the cinematic shelf, "Last opened" and the dots. */
    private void fillHero(int position, String label) {
        heroName.setText(label);
        if (!cinematic) return;
        updateHeroMeta(position);
        updateHeroDots(position);
    }

    // ---- cinematic shelf -------------------------------------------------------------------------

    /**
     * The parts that never change: a larger name, the meta line and the dots, the artwork and the scrim, at
     * scrimPercent of its strength (cinematic_scrim). cinematic_art 0 leaves the artwork out, 0 percent the scrim.
     */
    private void setUpCinematicShelf(int scrimPercent) {
        heroName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 68f);
        heroName.setLetterSpacing(-0.025f);
        heroMeta.setVisibility(View.INVISIBLE);   // keeps its height, so the name does not jump when it fills in
        heroDots.setVisibility(heroDotsShown ? View.VISIBLE : View.GONE);
        heroArt.setVisibility(heroArtAlpha > 0f ? View.VISIBLE : View.GONE);
        // One stretched bitmap: apply its alpha while drawing instead of through an offscreen buffer.
        heroArt.forceHasOverlappingRendering(false);
        if (scrimPercent <= 0) return;   // cinematic_scrim 0: no scrim at all
        View scrim = findViewById(R.id.heroScrim);
        Drawable shade = scrimDrawable();
        // On the bitmap's paint, not the view: a view's alpha would draw the full screen through an offscreen buffer.
        shade.setAlpha(scrimPercent * 255 / 100);
        scrim.setBackground(shade);
        scrim.setVisibility(View.VISIBLE);
    }

    /**
     * Darkens the side the shelf's text is on and the lower part of the screen, so the name, the dock and
     * the grid stay readable over the artwork. One small bitmap stretched over the screen, like the glow.
     */
    private Drawable scrimDrawable() {
        int w = 480, h = 270;
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        boolean rtl = getResources().getBoolean(R.bool.rtl_menu_bar);
        Paint paint = new Paint();
        paint.setShader(new LinearGradient(rtl ? w : 0, 0, rtl ? 0 : w, 0,
                new int[]{0xD1060406, 0x59060406, 0x00060406}, new float[]{0f, 0.42f, 0.7f}, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, paint);
        paint.setShader(new LinearGradient(0, 0, 0, h,
                new int[]{0x00060406, 0x00060406, 0xDB060406, 0xFF060406}, new float[]{0f, 0.28f, 0.58f, 0.76f},
                Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, paint);
        // Gentle top-right readability veil so pills, weather, and prayer times stay crisp over bright glows.
        paint.setShader(new RadialGradient(
                w * (rtl ? 0.15f : 0.85f), h * 0.16f, w * 0.42f,
                new int[]{0x6E060406, 0x3D060406, 0x00060406},
                new float[]{0f, 0.55f, 1f},
                Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, paint);
        BitmapDrawable scrim = new BitmapDrawable(getResources(), bmp);
        scrim.setGravity(Gravity.FILL);
        return scrim;
    }

    /** Swaps the backdrop to this app's artwork: fade out, swap, fade in, the way the shelf's name changes. */
    private void showHeroArt(int position) {
        String key = adapter.keyAt(position);
        if (key == null) return;
        heroArt.animate().cancel();
        if (key.equals(heroArtKey)) {
            heroArtRightRgb = sampleTopRightRgb(heroArtCache.get(key));
            fadeHeroArt(420);
            return;
        }
        Bitmap art = heroArtCache.get(key);
        if (art == null) {
            art = HeroArt.from(adapter.artworkAt(position));
            if (art != null) heroArtCache.put(key, art);
        }
        heroArtKey = key;
        heroArtRightRgb = sampleTopRightRgb(art);
        final Bitmap next = art;
        if (!animations || reducedMotion || heroArt.getAlpha() == 0f) {
            heroArt.setImageBitmap(next);
            fadeHeroArt(600);
            return;
        }
        heroArt.animate().alpha(0f).setDuration(140).withEndAction(() -> {
            heroArt.setImageBitmap(next);
            heroArt.animate().alpha(heroArtAlpha).setDuration(420).start();
        }).start();
    }

    private void fadeHeroArt(int ms) {
        if (!animations) heroArt.setAlpha(heroArtAlpha);
        else heroArt.animate().alpha(heroArtAlpha).setDuration(reducedMotion ? Math.min(ms, Motion.REDUCED_MS) : ms).start();
    }

    /** "Last opened yesterday, 9:40 PM", the time in white; nothing (but the same height) when it was never seen. */
    private void updateHeroMeta(int position) {
        long when = LastOpened.get(this, adapter.packageAt(position));
        if (when <= 0) {
            heroMeta.setVisibility(View.INVISIBLE);
            return;
        }
        String rel = LastOpened.describe(this, when);
        String text = getString(R.string.last_opened, rel);
        SpannableString line = new SpannableString(text);
        int at = text.indexOf(rel);
        if (at >= 0) line.setSpan(new ForegroundColorSpan(0xFFFFFFFF), at, at + rel.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        heroMeta.setText(line);
        heroMeta.setVisibility(View.VISIBLE);
    }

    /** One dot per dock app, the focused one drawn long and white. Hebrew docks start on the right, so do the dots. */
    private void updateHeroDots(int position) {
        if (!heroDotsShown) return;
        int count = Math.min(adapter.dockFilled(), COLUMNS);
        heroDots.setVisibility(count > 1 ? View.VISIBLE : View.INVISIBLE);
        if (heroDots.getChildCount() != count) {
            heroDots.removeAllViews();
            for (int i = 0; i < count; i++) {
                View dot = new View(this);
                GradientDrawable bg = new GradientDrawable();
                bg.setCornerRadius(3 * density);
                dot.setBackground(bg);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams((int) (6 * density), (int) (6 * density));
                if (i > 0) lp.leftMargin = (int) (6 * density);
                heroDots.addView(dot, lp);
            }
        }
        for (int i = 0; i < count; i++) {
            View dot = heroDots.getChildAt(rtlAppGrid ? count - 1 - i : i);
            boolean on = i == position;
            ((GradientDrawable) dot.getBackground()).setColor(on ? 0xFFFFFFFF : 0x4DFFFFFF);
            ViewGroup.LayoutParams lp = dot.getLayoutParams();
            int w = (int) ((on ? 20 : 6) * density);
            if (lp.width != w) {
                lp.width = w;
                dot.setLayoutParams(lp);
            }
        }
    }

    /**
     * The glow used to be a full-screen radial GradientDrawable. On Android 10 that drawable is
     * drawn on the CPU, so fading it for half a second redrew 1920×1080 every frame and the
     * highlight looked like it was running at a few frames per second. A small bitmap stretched
     * over the screen is one texture. It is painted once in white and tinted with the app's colour,
     * so changing apps neither repaints it on the CPU (about 11 ms) nor uploads it again.
     */
    private void setAmbient(int color) {
        if (color == ambientColor && ambient.getBackground() != null) {
            updateRightContrast(color);
            return;
        }
        ambientColor = color;
        updateRightContrast(color);
        BitmapDrawable glow = (BitmapDrawable) ambient.getBackground();
        if (glow == null) {
            int w = 480;
            int h = 270;
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bmp);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            if (cinematic) {
                // Higher and stronger, from the corner away from the shelf's text: the app's colour floods
                // the top of the screen over its artwork, and the scrim keeps the text side dark.
                boolean rtl = getResources().getBoolean(R.bool.rtl_menu_bar);
                paint.setShader(new RadialGradient(
                        w * (rtl ? 0.20f : 0.80f), h * 0.06f, w * 0.78f,
                        new int[]{0xA6FFFFFF, 0x47FFFFFF, 0x00FFFFFF},
                        new float[]{0f, 0.5f, 1f},
                        Shader.TileMode.CLAMP));
            } else if (Config.GLOW_HORIZON.equals(glowStyle)) {
                // The colour washes down from the top edge and fades out three quarters of the way down,
                // with a brighter band along the top like light over a horizon.
                paint.setShader(new LinearGradient(0, 0, 0, h * 0.75f,
                        new int[]{0x66FFFFFF, 0x24FFFFFF, 0x00FFFFFF},
                        new float[]{0f, 0.4f, 1f},
                        Shader.TileMode.CLAMP));
                canvas.drawRect(0, 0, w, h, paint);
                paint.setShader(new RadialGradient(
                        w * 0.5f, -h * 0.25f, w * 0.55f,
                        new int[]{0x40FFFFFF, 0x00FFFFFF},
                        null,
                        Shader.TileMode.CLAMP));
            } else {
                paint.setShader(new RadialGradient(
                        w * 0.32f, h * 0.42f, w * 0.62f,
                        new int[]{0x5CFFFFFF, 0x26FFFFFF, 0x00FFFFFF},
                        new float[]{0f, 0.45f, 1f},
                        Shader.TileMode.CLAMP));
            }
            canvas.drawRect(0, 0, w, h, paint);
            glow = new BitmapDrawable(getResources(), bmp);
            glow.setGravity(Gravity.FILL);
            ambient.setBackground(glow);
        }
        // The default tint mode, SRC_IN, keeps the mask's alpha and takes the colour from the tint.
        glow.setTint(0xFF000000 | color);
    }

    private void setAmbientTintOnly(int color) {
        ambientColor = color;
        Drawable bg = ambient.getBackground();
        if (bg instanceof BitmapDrawable) {
            bg.setTint(0xFF000000 | color);
        }
    }

    private void transitionAmbient(int color) {
        // A rapid focus change continues from the colour actually displayed on screen.
        stopAmbientAnimation();
        ambient.animate().cancel();
        if (color == ambientColor) {
            ambient.animate().alpha(1f).setDuration(180).start();
            updateRightContrast(color);
            return;
        }
        // Compute top-right pill/widget contrast ONCE for the target colour instead of
        // hammering GlassBackdrop.version on every intermediate animation frame.
        updateRightContrast(color);
        ambient.animate().alpha(1f).setDuration(180).start();
        ambientAnimator = ValueAnimator.ofObject(new ArgbEvaluator(), ambientColor, color);
        ambientAnimator.setDuration(180);
        ambientAnimator.addUpdateListener(animation -> setAmbientTintOnly((int) animation.getAnimatedValue()));
        ambientAnimator.start();
    }

    private void stopAmbientAnimation() {
        if (ambientAnimator != null) {
            ambientAnimator.cancel();
            ambientAnimator = null;
        }
    }

    /**
     * Grid tiles (every tile with dock_row false): the glow behind the grid takes the focused tile's colour; the big
     * name above the dock does not show (every grid tile has its name underneath).
     */
    private void showGlowOnly(int position) {
        int color = adapter.ambientColorAt(position);
        stopAmbientAnimation();
        hero.animate().cancel();
        ambient.animate().cancel();
        hero.setAlpha(0f);
        heroArt.animate().cancel();
        heroArt.setAlpha(0f);
        heroShown = false;
        if (!ambientGlow) return;
        if (!animations || reducedMotion) {
            setAmbient(color);
            ambient.setAlpha(1f);
            return;
        }
        if (color == ambientColor && ambient.getBackground() != null) {
            ambient.animate().alpha(1f).setDuration(300).start();
            updateRightContrast(color);
            return;
        }
        if (glowSnap) {
            setAmbient(color);
            ambient.setAlpha(1f);
            return;
        }
        // The same dip-and-swap as the dock's top shelf.
        ambient.animate().alpha(0.35f).setDuration(ambient.getAlpha() > 0.35f ? 200 : 0).withEndAction(() -> {
            setAmbient(color);
            ambient.animate().alpha(1f).setDuration(500).start();
        }).start();
    }

    private void hideHero() {
        if (!heroShown) return;
        stopAmbientAnimation();
        hero.animate().cancel();
        ambient.animate().cancel();
        heroArt.animate().cancel();
        heroShown = false;
        updateRightContrast(0);
        if (animations && !reducedMotion) {
            hero.animate().alpha(0f).setDuration(160).start();
            if (ambientGlow) ambient.animate().alpha(0f).setDuration(300).start();
            heroArt.animate().alpha(0f).setDuration(300).start();
        } else {
            hero.setAlpha(0f);
            ambient.setAlpha(0f);
            heroArt.setAlpha(0f);
        }
    }

    private void hideGlass() {
        activeChannelCard = null;
        activeChannelIndex = Integer.MIN_VALUE;
        if (!glassShown) return;
        glassShown = false;
        glass.animate().cancel();
        if (animations && !reducedMotion) glass.animate().alpha(0f).setDuration(160).start();
        else glass.setAlpha(0f);
    }

    // ---- optional system stats (config.xml show_stats) --------------------------------------------

    /** Background reader. Started only while Home is resumed and show_stats is on. */
    private HandlerThread statsThread;
    /** The current run's handler; a run whose handler is no longer this one stops (volatile: read off-thread). */
    private volatile Handler statsBg;
    private final CpuDisplay cpuDisplay = new CpuDisplay();

    static final class CpuDisplay {
        private int last = -1;

        int update(int sample) {
            if (sample >= 0) last = sample;
            return last;
        }
    }

    private void startStats() {
        if (statsThread != null) return;
        stats.setVisibility(View.VISIBLE);
        cpuTotalPrev = -1;
        idlePrev = -1;
        procStatDead = false;
        statsThread = new HandlerThread("stats");
        statsThread.start();
        // Each start gets its own handler, held by its task: stopStats on the main thread can clear the field
        // at any moment without the reader tripping over it.
        Handler bg = new Handler(statsThread.getLooper());
        statsBg = bg;
        bg.post(new Runnable() {
            @Override
            public void run() {
                if (statsBg != bg) return;
                String line = readStatsLine();
                handler.post(() -> {
                    if (showStats && stats != null && statsBg == bg) stats.setText(line);
                });
                if (statsBg == bg) bg.postDelayed(this, STATS_MS);
            }
        });
    }

    private void stopStats() {
        if (statsThread == null) return;
        statsBg.removeCallbacksAndMessages(null);
        statsThread.quit();
        statsThread = null;
        statsBg = null;
        // Paused (the quick panel or an app on top): keep the last line on screen. Taking it away moved the grid up
        // under a glass highlight that stayed put.
        if (!showStats) stats.setVisibility(View.GONE);
    }

    /** One quiet line, e.g. "CPU 8%  ·  Memory 430 MB free  ·  Storage 3.1 GB free". Runs off the main thread. */
    private static void appendStat(StringBuilder line, String part) {
        if (line.length() > 0) line.append("  ·  ");
        line.append(part);
    }

    private String readStatsLine() {
        int cpu = cpuDisplay.update(cpuPercent());
        // The first call after a resume needs another sample to compute a delta, so keep the last completed figure.
        // On the first run there is no previous figure and cpu stays below zero.
        // The 200 ms wait that used to force a second sample here landed in the system draw-burst,
        // producing a falsely high figure (77–99 %) on an idle device (#4545). The first run leaves
        // CPU out until a full STATS_MS window passes; a later resume shows the previous figure until then.
        //
        // Android 8 and later hide /proc/stat from apps on many TVs: then the line leaves CPU out rather than
        // showing a dash that never fills in.
        StringBuilder line = new StringBuilder();
        if (cpu >= 0) line.append(getString(R.string.stats_cpu, cpu));
        long[] mem = memUsedOfTotalMb();
        if (mem != null) appendStat(line, getString(R.string.stats_memory, mem[0], mem[1]));
        String free = formatGb(getResources(), Environment.getDataDirectory().getFreeSpace());
        if (!free.isEmpty()) appendStat(line, getString(R.string.stats_storage, free));
        return StatsText.forLocale(line.toString(), getResources().getConfiguration().getLocales().get(0));
    }

    // -1: need another sample. -2: this source cannot be read (Android 9 hides /proc/stat from apps).
    private static final int CPU_UNREADABLE = -2;
    private long cpuTotalPrev = -1, cpuIdlePrev = -1;
    private boolean procStatDead;
    private long idlePrev = -1, wallPrev = -1;

    private int cpuPercent() {
        if (!procStatDead) {
            int fromStat = cpuFromProcStat();
            if (fromStat != CPU_UNREADABLE) return fromStat;
            procStatDead = true;
            idlePrev = -1;
        }
        return cpuFromIdle();
    }

    private int cpuFromProcStat() {
        String s = readFirstLine("/proc/stat");
        if (s == null || !s.startsWith("cpu")) return CPU_UNREADABLE;
        long[] result = parseProcStatLine(s, cpuTotalPrev, cpuIdlePrev);
        if (result == null) return CPU_UNREADABLE;
        cpuTotalPrev = result[0];
        cpuIdlePrev  = result[1];
        return (int) result[2];
    }

    /**
     * Pure parser for a /proc/stat "cpu ..." line. prev[0]=totalPrev, prev[1]=idlePrev (both -1 on
     * first call). Returns {newTotal, newIdle, busyPercent} or null on parse error; busyPercent is
     * -1 when only the first sample has been taken (delta not yet available). Package-visible for
     * unit tests.
     */
    static long[] parseProcStatLine(String s, long totalPrev, long idlePrev) {
        String[] t = s.trim().split("\\s+");
        if (t.length < 5) return null;
        try {
            long user = Long.parseLong(t[1]), nice = Long.parseLong(t[2]), sys = Long.parseLong(t[3]);
            long idle = Long.parseLong(t[4]);
            long iowait = t.length > 5 ? Long.parseLong(t[5]) : 0;
            long irq    = t.length > 6 ? Long.parseLong(t[6]) : 0;
            long soft   = t.length > 7 ? Long.parseLong(t[7]) : 0;
            long total  = user + nice + sys + idle + iowait + irq + soft;
            long idleAll = idle + iowait;
            if (totalPrev < 0) return new long[]{total, idleAll, -1};
            long dt = total - totalPrev, di = idleAll - idlePrev;
            if (dt <= 0) return new long[]{total, idleAll, -1};
            int busy = (int) Math.round((dt - di) * 100.0 / dt);
            return new long[]{total, idleAll, Math.max(0, Math.min(100, busy))};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Busy percent from cpuidle time (microseconds) across the cores. -1 until the second sample. */
    private int cpuFromIdle() {
        long idle = 0;
        int cores = 0;
        for (int i = 0; i < 8; i++) {
            boolean any = false;
            for (int state = 0; state < 8; state++) {
                String t = readFirstLine("/sys/devices/system/cpu/cpu" + i
                        + "/cpuidle/state" + state + "/time");
                if (t == null) break;
                try {
                    idle += Long.parseLong(t.trim());
                    any = true;
                } catch (NumberFormatException e) {
                    break;
                }
            }
            if (!any) break;
            cores++;
        }
        if (cores == 0) return -1;
        long wall = SystemClock.elapsedRealtime() * 1000L;
        if (idlePrev < 0) {
            idlePrev = idle;
            wallPrev = wall;
            return -1;
        }
        long di = idle - idlePrev;
        long dw = (wall - wallPrev) * cores;
        idlePrev = idle;
        wallPrev = wall;
        if (dw <= 0) return -1;
        int busy = (int) Math.round((dw - di) * 100.0 / dw);
        return Math.max(0, Math.min(100, busy));
    }

    /** RAM usage as {used, total} in MB (MemInfo.usedOfTotalMb); null when /proc/meminfo cannot be read. */
    private long[] memUsedOfTotalMb() {
        java.util.List<String> lines = new java.util.ArrayList<>();
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader("/proc/meminfo"))) {
            for (String line; (line = r.readLine()) != null;) lines.add(line);
        } catch (IOException ignored) {
            return null;
        }
        return MemInfo.usedOfTotalMb(lines);
    }

    private static String readFirstLine(String path) {
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(path))) {
            return r.readLine();
        } catch (IOException e) {
            return null;
        }
    }

    private static String formatGb(Resources res, long bytes) {
        if (bytes <= 0) return "";
        double gb = bytes / (1024.0 * 1024 * 1024);
        return gb >= 10 ? res.getString(R.string.storage_gb_whole, gb)
                : res.getString(R.string.storage_gb_decimal, gb);
    }

    // ---- navigation ------------------------------------------------------------------------------

    @Override
    public boolean onTileVerticalKey(int position, int keyCode) {
        int count = adapter.appCount();
        int target;
        if (singleRow) {
            // One row: Up leaves for the top bar, Down has nowhere to go, and Left/Right walk the whole row,
            // stopping at its two ends (the default focus search scrolls the row to the next tile).
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) return true;
            boolean forward = rtlAppGrid ? keyCode == KeyEvent.KEYCODE_DPAD_LEFT : keyCode == KeyEvent.KEYCODE_DPAD_RIGHT;
            int last = adapter.focusablePosition(count - 1);
            if (forward && position >= last) {
                if (adapter.isLibraryAt(count)) focusLibrary();
                return true;
            }
            return !forward && position == 0;
        }
        // Horizontal: handle left/right deterministically inside the row so rapid presses never
        // escape to another section (widgets/recent channels/top bar) via global FocusFinder.
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            boolean forward = rtlAppGrid ? keyCode == KeyEvent.KEYCODE_DPAD_LEFT : keyCode == KeyEvent.KEYCODE_DPAD_RIGHT;
            if (forward && position == adapter.focusablePosition(count - 1) && adapter.isLibraryAt(count)) {
                focusLibrary();
                return true;
            }
            // In the dock, the last app is the row's end: the empty slots after it take no focus.
            int rowCount = position < COLUMNS ? Math.min(count, adapter.dockFilled()) : count;
            if (GridNavigation.atHorizontalEdge(position, rowCount, COLUMNS,
                    rtlAppGrid, keyCode == KeyEvent.KEYCODE_DPAD_LEFT)) {
                return true;
            }
            int nextPos = forward ? position + 1 : position - 1;
            int rowStart = (position / COLUMNS) * COLUMNS;
            int rowEnd = Math.min(rowStart + COLUMNS - 1, rowCount - 1);
            if (nextPos >= rowStart && nextPos <= rowEnd) {
                focusTile(nextPos);
                grid.playSoundEffect(keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                        ? SoundEffectConstants.NAVIGATION_LEFT : SoundEffectConstants.NAVIGATION_RIGHT);
            }
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            if (position < COLUMNS) {
                if (sparkleShelf != null && sparkleShelf.getVisibility() == View.VISIBLE
                        && sparkleShelfAdapter.getItemCount() > 0) {
                    focusSparkleShelf();
                    return true;
                }
                if (focusLastWidget()) {
                    return true;
                }
                if (focusLastTopHeader(null)) {
                    return true;
                }
                return false;          // dock row: fallback to default focus search
            }
            if (position < COLUMNS * 2 && adapter.hasPinnedChannel()) {
                focusPinnedChannel();
                return true;
            }
            target = position - COLUMNS;
        } else {
            if (position < COLUMNS && adapter.hasPinnedChannel()) {
                focusPinnedChannel();
                return true;
            }
            int lastRowStart = ((count - 1) / COLUMNS) * COLUMNS;
            if (position >= lastRowStart) {
                if (adapter.isLibraryAt(adapter.libraryPosition())) focusLibrary();
                else if (adapter.channelCount() > 0) focusChannelRow(0);
                return true;
            }
            target = Math.min(position + COLUMNS, count - 1);
        }
        focusTile(target);
        // The default focus search clicks for Left/Right; Up/Down are handled here, so click for them too.
        grid.playSoundEffect(keyCode == KeyEvent.KEYCODE_DPAD_UP
                ? SoundEffectConstants.NAVIGATION_UP : SoundEffectConstants.NAVIGATION_DOWN);
        return true;
    }

    @Override public void onLibraryFocused() {
        libraryFocusPending = false;
        hideGlass();
        hideHero();
    }

    /**
     * date_below_clock: the date column moves to its own line under the clock, in the vertical LinearLayout that holds
     * the clock's row, and the line between them goes. In Hebrew (rtl_menu_bar) the date and the clock's row sit right.
     */
    private void moveDateBelowClock() {
        View column = (View) findViewById(R.id.date).getParent();
        View clockRow = (View) findViewById(R.id.clock).getParent();
        LinearLayout clockColumn = (LinearLayout) clockRow.getParent();
        ((ViewGroup) column.getParent()).removeView(column);
        findViewById(R.id.clockDivider).setVisibility(View.GONE);
        // Its own width, not the column's: in Hebrew the column is only as wide as the clock.
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Math.round(4 * density);
        if (getResources().getBoolean(R.bool.rtl_menu_bar)) {
            // Date and clock flush right; the greeting stays left and follows the clock by translation.
            lp.gravity = Gravity.RIGHT;
            ((LinearLayout.LayoutParams) clockRow.getLayoutParams()).gravity = Gravity.RIGHT;
        }
        clockColumn.addView(column, clockColumn.indexOfChild(clockRow) + 1, lp);
        // The column now wraps its texts, so they must wrap too: a match_parent TextView does not ask for a new
        // layout when its text gets longer, and the column kept the width of the day before ("TUESDAY 27 OCTOB…").
        ViewGroup texts = (ViewGroup) column;
        for (int i = 0; i < texts.getChildCount(); i++) {
            View text = texts.getChildAt(i);
            LinearLayout.LayoutParams textLp = (LinearLayout.LayoutParams) text.getLayoutParams();
            textLp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
            // Keep each line where its own gravity put it (right in Hebrew) now that it no longer fills the column.
            textLp.gravity = ((TextView) text).getGravity() & Gravity.HORIZONTAL_GRAVITY_MASK;
            text.setLayoutParams(textLp);
        }
    }

    /** Centre the one-row header when the greeting and extra date lines are absent (#2265). */
    private void centerCompactHeader() {
        LinearLayout clockRow = (LinearLayout) findViewById(R.id.clock).getParent();
        clockRow.setGravity(Gravity.CENTER_VERTICAL);
        clockRow.setBaselineAligned(false);
        View[] columns = {findViewById(R.id.clockDivider), (View) findViewById(R.id.date).getParent()};
        for (View column : columns) {
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) column.getLayoutParams();
            lp.gravity = Gravity.CENTER_VERTICAL;
            lp.bottomMargin = 0;
            column.setLayoutParams(lp);
        }
        LinearLayout buttons = findViewById(R.id.topButtons);
        RelativeLayout.LayoutParams lp = (RelativeLayout.LayoutParams) buttons.getLayoutParams();
        lp.addRule(RelativeLayout.ALIGN_TOP, R.id.leftBlock);
        lp.bottomMargin = 0;
        buttons.setLayoutParams(lp);
        buttons.setGravity(Gravity.CENTER_VERTICAL);
    }

    /** With the date below, keep the icons beside the clock rather than beside the last date line. */
    private void alignDateBelowIconsWithClock() {
        View clock = findViewById(R.id.clock);
        View clockRow = (View) clock.getParent();
        LinearLayout buttons = findViewById(R.id.topButtons);
        RelativeLayout.LayoutParams lp = (RelativeLayout.LayoutParams) buttons.getLayoutParams();
        lp.addRule(RelativeLayout.ALIGN_TOP, R.id.leftBlock);
        lp.removeRule(RelativeLayout.ALIGN_BOTTOM);
        lp.topMargin = 0;
        lp.bottomMargin = 0;
        buttons.setLayoutParams(lp);
        // Either side can be laid out first; update after both without requesting another layout mid-pass.
        Runnable align = () -> buttons.setTranslationY(clockRow.getTop() + clock.getTop()
                + (clock.getHeight() - buttons.getHeight()) / 2f);
        clockRow.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> align.run());
        buttons.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> align.run());
    }

    /** The first top-bar button after Inputs that is shown, in bar order (top_bar_apps, the network pill, ...); Settings is always there. */
    private View firstTopButton() {
        ViewGroup bar = findViewById(R.id.topButtons);
        // The Hebrew layout (layout-iw) lists the bar mirrored, Settings first and Inputs last, so bar order
        // runs from the end there. Walking it forwards returned Settings, and the pill key guard then treated
        // Settings as both ends of the bar: Right from Settings was swallowed and never reached Wi-Fi.
        boolean rtl = getResources().getBoolean(R.bool.rtl_menu_bar);
        int n = bar.getChildCount();
        for (int k = 0; k < n; k++) {
            View button = bar.getChildAt(rtl ? n - 1 - k : k);
            if (button != btnInputs && button.getVisibility() == View.VISIBLE) return button;
        }
        return findViewById(R.id.btnSettings);
    }

    /** top_bar_apps buttons, in bar order. */
    private final List<View> topAppButtons = new ArrayList<>();

    /**
     * Puts each top_bar_apps app in the top bar as a round pill with the app's own logo, left of the network pill.
     * The logo keeps its colours: the pill style's tint, which turns the other icons white, is cleared.
     */
    private void addTopBarApps(List<String> packages, Map<String, String> launchActions) {
        ViewGroup bar = findViewById(R.id.topButtons);
        PackageManager pm = getPackageManager();
        int size = Math.round(22 * density);
        for (String pkg : packages) {
            Intent launch = pm.getLeanbackLaunchIntentForPackage(pkg);
            if (launch == null) launch = pm.getLaunchIntentForPackage(pkg);
            if (launch == null) continue;   // not installed, or disabled
            // Use the same configured launch_actions as tiles; retain the normal entry if unavailable.
            launch = LaunchActions.select(pkg, launchActions, launch, (targetPackage, action) -> {
                Intent custom = LaunchActions.intent(targetPackage, action);
                return pm.resolveActivity(custom, 0) != null ? custom : null;
            });
            Drawable logo;
            CharSequence label;
            try {
                ApplicationInfo info = pm.getApplicationInfo(pkg, 0);
                logo = info.loadIcon(pm);
                label = info.loadLabel(pm);
            } catch (PackageManager.NameNotFoundException e) {
                continue;
            }
            TextView button = (TextView) getLayoutInflater().inflate(R.layout.top_app_button, bar, false);
            // pillKeys finds the bar's ends by id: without one of its own, every app button would be an end.
            button.setId(View.generateViewId());
            logo.setBounds(0, 0, size, size);
            button.setCompoundDrawablesRelative(logo, null, null, null);
            button.setCompoundDrawableTintList(null);
            button.setContentDescription(label);
            Intent target = launch;
            // An input: action switches the TV input, as the tile for the same app does.
            String inputId = LaunchActions.inputId(launchActions.get(pkg));
            if (inputId != null) button.setOnClickListener(v -> openInput(inputId));
            else button.setOnClickListener(v -> open(new Intent(target)));
            // After the network pill and the VPN pill; the Hebrew bar runs the other way, so before both there.
            bar.addView(button, bar.indexOfChild(getResources().getBoolean(R.bool.rtl_menu_bar) ? btnVpn : btnWifi));
            topAppButtons.add(button);
        }
    }

    private static String sparkleSignature(TvChannels.ChannelRow row) {
        if (row == null || row.programs == null) return "";
        StringBuilder sb = new StringBuilder(row.header == null ? "" : row.header);
        for (TvChannels.Program p : row.programs) {
            sb.append('|').append(p.id).append(':').append(p.title).append(':').append(p.subtitle);
        }
        return sb.toString();
    }

    private void applyPendingSparkleShelf() {
        TvChannels.ChannelRow queued = pendingSparklePinned;
        if (queued == null || sparkleShelf == null || sparkleShelf.hasFocus()) return;
        pendingSparklePinned = null;
        String sig = sparkleSignature(queued);
        if (!sig.equals(sparkleShelfSignature) || sparkleShelfAdapter.getItemCount() == 0) {
            sparkleShelfSignature = sig;
            sparkleShelfTitle.setText(queued.header);
            sparkleShelfAdapter.setData(queued.programs, -1);
            int cnt = sparkleShelfAdapter.getItemCount();
            lastSparklePos = cnt > 0 ? Math.max(0, Math.min(lastSparklePos, cnt - 1)) : 0;
            sparkleShelfList.scrollToPosition(lastSparklePos);
        }
    }

    private void applyChannels() {
        if (tvChannels == null) return;
        TvChannels.ChannelRow pinned = tvChannels.pinnedRow();
        boolean shelfFocused = sparkleShelf != null && sparkleShelf.hasFocus();
        if (pinned != null && !pinned.programs.isEmpty() && sparkleShelf != null) {
            String sig = sparkleSignature(pinned);
            if (shelfFocused) {
                // Never call setData/scrollToPosition/bringToFront while the user is actively browsing
                // Recent Channels: doing so detaches the focused card and causes focus to jump up to the widgets!
                if (!sig.equals(sparkleShelfSignature)) {
                    pendingSparklePinned = pinned;
                }
            } else {
                pendingSparklePinned = null;
                boolean wasHidden = sparkleShelf.getVisibility() != View.VISIBLE;
                if (!sig.equals(sparkleShelfSignature) || sparkleShelfAdapter.getItemCount() == 0) {
                    sparkleShelfSignature = sig;
                    sparkleShelfTitle.setText(pinned.header);
                    sparkleShelfAdapter.setData(pinned.programs, -1);
                    int cnt = sparkleShelfAdapter.getItemCount();
                    lastSparklePos = cnt > 0 ? Math.max(0, Math.min(lastSparklePos, cnt - 1)) : 0;
                    sparkleShelfList.scrollToPosition(lastSparklePos);
                }
                sparkleShelf.setVisibility(currentTopShift <= Math.round(12 * density) ? View.VISIBLE : View.INVISIBLE);
                if (controlCenter != null && controlCenter.isOpen()) {
                    controlCenter.bringToFront();
                } else if (wasHidden && currentTopShift <= Math.round(12 * density)) {
                    sparkleShelf.bringToFront();
                }
                updateTopShelvesForScroll(grid);
            }
        } else if (sparkleShelf != null && !shelfFocused) {
            pendingSparklePinned = null;
            sparkleShelfSignature = "";
            sparkleShelf.setVisibility(View.GONE);
        }
        if (!shelfFocused) {
            TvChannels.ChannelRow spotlight = resolveSpotlightRow(spotlightPkg);
            List<TvChannels.ChannelRow> lowerRows = buildLowerRows(spotlight);
            adapter.setChannels(tvChannels, channelNavListener, spotlight, lowerRows);
        }
        if (appBackdropProvider != null && adapter != null) {
            List<String> warm = new ArrayList<>();
            int lim = Math.min(COLUMNS, adapter.appCount());
            for (int i = 0; i < lim; i++) {
                String pk = adapter.packageAt(i);
                if (pk != null && !pk.isEmpty()) warm.add(pk);
            }
            appBackdropProvider.prewarm(warm, tvChannels);
        }
        if (!shelfFocused && lastFocused >= 0 && lastFocused < adapter.appCount()
                && "se.hedekonsult.sparkle".equals(adapter.packageAt(lastFocused))
                && pinned != null && !pinned.programs.isEmpty() && !livePreviewActive) {
            scheduleSparklePreview(pinned.programs.get(0), false);
        }
    }

    private void scheduleAppBackdrop(String pkg) {
        if (appBackdropProvider == null || appBackdrop == null) return;
        String key = pkg == null ? "" : pkg;
        if (appBackdropTask != null) {
            handler.removeCallbacks(appBackdropTask);
            appBackdropTask = null;
        }
        if (clearBackdropTask != null) {
            handler.removeCallbacks(clearBackdropTask);
            clearBackdropTask = null;
        }
        appBackdropTargetPkg = key;
        if (key.isEmpty() || !appBackdropProvider.supportsBackdrop(key, tvChannels)) {
            if (!appBackdropShownPkg.isEmpty()) {
                // Debounce clearing during rapid D-pad sweeps so intermediate tiles don't thrash
                // GlassBackdrop.clearBitmap() + LiquidGlassWidgetLayout.refreshTree(root).
                clearBackdropTask = () -> {
                    clearBackdropTask = null;
                    if (!stopped && key.equals(appBackdropTargetPkg)) clearAppBackdrop();
                };
                handler.postDelayed(clearBackdropTask, 60L);
            }
            return;
        }
        if (key.equals(appBackdropShownPkg) && appBackdrop.getVisibility() == View.VISIBLE
                && appBackdrop.getAlpha() > 0.5f) {
            return;
        }
        appBackdropTask = () -> {
            if (stopped || !key.equals(appBackdropTargetPkg) || livePreviewActive) return;
            appBackdropProvider.load(key, tvChannels, handler, (loadedPkg, bmp) -> {
                if (stopped || !key.equals(appBackdropTargetPkg) || livePreviewActive) return;
                if (bmp == null || bmp.isRecycled()) {
                    clearAppBackdrop();
                    return;
                }
                showAppBackdrop(loadedPkg, bmp);
            });
        };
        handler.postDelayed(appBackdropTask, 110L);
    }

    private void showAppBackdrop(String pkg, Bitmap bmp) {
        if (appBackdrop == null || appBackdropScrim == null) return;
        appBackdropShownPkg = pkg;
        if (appBackdropPrev != null && appBackdropCurrentBmp != null && !appBackdropCurrentBmp.isRecycled()
                && appBackdrop.getVisibility() == View.VISIBLE && appBackdrop.getAlpha() > 0.05f) {
            appBackdropPrev.animate().cancel();
            appBackdropPrev.setImageBitmap(appBackdropCurrentBmp);
            appBackdropPrev.setAlpha(appBackdrop.getAlpha());
            appBackdropPrev.setVisibility(View.VISIBLE);
        }
        appBackdropCurrentBmp = bmp;
        GlassBackdrop.updateFromBitmap(bmp);
        LiquidGlassWidgetLayout.refreshTree(root);
        if (grid != null) grid.invalidate();
        appBackdrop.animate().cancel();
        appBackdrop.setImageBitmap(bmp);
        appBackdrop.setAlpha(0f);
        appBackdrop.setVisibility(View.VISIBLE);
        appBackdrop.animate().alpha(0.92f).setDuration(220).withEndAction(() -> {
            if (appBackdropPrev != null) {
                appBackdropPrev.setVisibility(View.GONE);
                appBackdropPrev.setImageDrawable(null);
            }
        }).start();

        appBackdropScrim.animate().cancel();
        if (appBackdropScrim.getVisibility() != View.VISIBLE) {
            appBackdropScrim.setAlpha(0f);
            appBackdropScrim.setVisibility(View.VISIBLE);
        }
        appBackdropScrim.animate().alpha(1f).setDuration(260).start();
    }

    private void clearAppBackdrop() {
        if (appBackdropTask != null) {
            handler.removeCallbacks(appBackdropTask);
            appBackdropTask = null;
        }
        if (clearBackdropTask != null) {
            handler.removeCallbacks(clearBackdropTask);
            clearBackdropTask = null;
        }
        boolean hadShown = !appBackdropShownPkg.isEmpty() || appBackdropCurrentBmp != null;
        appBackdropTargetPkg = "";
        appBackdropShownPkg = "";
        appBackdropCurrentBmp = null;
        if (hadShown) {
            GlassBackdrop.clearBitmap();
            LiquidGlassWidgetLayout.refreshTree(root);
            if (grid != null) grid.invalidate();
        }
        if (appBackdropPrev != null && appBackdropPrev.getVisibility() == View.VISIBLE) {
            appBackdropPrev.animate().cancel();
            appBackdropPrev.animate().alpha(0f).setDuration(220).withEndAction(() -> {
                if (appBackdropShownPkg.isEmpty()) {
                    appBackdropPrev.setVisibility(View.GONE);
                    appBackdropPrev.setImageDrawable(null);
                }
            }).start();
        }
        if (appBackdrop != null && appBackdrop.getVisibility() == View.VISIBLE) {
            appBackdrop.animate().cancel();
            appBackdrop.animate().alpha(0f).setDuration(240).withEndAction(() -> {
                if (appBackdropShownPkg.isEmpty()) {
                    appBackdrop.setVisibility(View.GONE);
                    appBackdrop.setImageDrawable(null);
                }
            }).start();
        }
        if (appBackdropScrim != null && appBackdropScrim.getVisibility() == View.VISIBLE) {
            appBackdropScrim.animate().cancel();
            appBackdropScrim.animate().alpha(0f).setDuration(240).withEndAction(() -> {
                if (appBackdropShownPkg.isEmpty()) {
                    appBackdropScrim.setVisibility(View.GONE);
                }
            }).start();
        }
    }

    private TvChannels.ChannelRow resolveSpotlightRow(String pkg) {
        if (tvChannels == null) return null;
        TvChannels.ChannelRow match = tvChannels.channelForPackage(pkg);
        return match != null ? match : tvChannels.watchNextRow();
    }

    private List<TvChannels.ChannelRow> buildLowerRows(TvChannels.ChannelRow spotlight) {
        if (tvChannels == null) return Collections.emptyList();
        List<TvChannels.ChannelRow> out = new ArrayList<>();
        TvChannels.ChannelRow wn = tvChannels.watchNextRow();
        if (wn != null && (spotlight == null || spotlight.id != wn.id)) {
            out.add(wn);
        }
        for (TvChannels.ChannelRow r : tvChannels.rows()) {
            if (spotlight != null && r.id == spotlight.id) continue;
            out.add(r);
        }
        return out;
    }

    private void updateSpotlightChannel(String focusedPkg) {
        final String target = focusedPkg == null ? "" : focusedPkg;
        pendingSpotlightPkg = target;
        if (spotlightTask != null) {
            handler.removeCallbacks(spotlightTask);
            spotlightTask = null;
        }
        if (tvChannels == null || adapter == null || target.equals(spotlightPkg)) return;
        spotlightTask = () -> {
            spotlightTask = null;
            if (stopped || !target.equals(pendingSpotlightPkg) || target.equals(spotlightPkg)) return;
            spotlightPkg = target;
            if (tvChannels == null || adapter == null) return;
            TvChannels.ChannelRow spotlight = resolveSpotlightRow(spotlightPkg);
            adapter.setPinnedChannel(spotlight);
        };
        handler.postDelayed(spotlightTask, 80L);
    }

    void openControlCenterFromRemote() {
        handler.post(() -> {
            if (controlCenter != null) {
                if (controlCenter.isOpen()) controlCenter.close();
                else openControlCenter();
            }
        });
    }

    void refreshGlassThemeFromRemote() {
        handler.post(() -> {
            applyRightContrast();
            LiquidGlassWidgetLayout.refreshTree(root);
            if (grid != null) grid.invalidate();
            if (controlCenter != null) controlCenter.refreshGlassTheme();
        });
    }

    void refreshPerfModeFromRemote() {
        handler.post(() -> {
            TopFade.applyLayer(grid);
            LiquidGlassWidgetLayout.refreshTree(root);
            if (glass != null) glass.invalidate();
            if (grid != null) {
                grid.invalidateItemDecorations();
                grid.invalidate();
            }
            if (controlCenter != null) controlCenter.refreshGlassTheme();
        });
    }

    void refreshChannelsFromRemote(boolean followUp) {
        handler.post(() -> {
            if (tvChannels != null && !singleRow && !stopped) {
                tvChannels.load(this::applyChannels);
            }
            if (controlCenter != null) controlCenter.refreshDynamicInfo();
        });
        if (followUp) {
            handler.postDelayed(() -> {
                if (tvChannels != null && !singleRow && !stopped) {
                    tvChannels.load(this::applyChannels);
                }
                if (controlCenter != null) controlCenter.refreshDynamicInfo();
            }, 2200L);
        }
    }

    void openLauncherMenuFromRemote() {
        handler.post(() -> {
            if (controlCenter != null && controlCenter.isOpen()) controlCenter.close();
            showSettingsMenu();
        });
    }

    void openAppLibraryFromRemote() {
        handler.post(() -> {
            if (controlCenter != null && controlCenter.isOpen()) controlCenter.close();
            onLibraryRequested();
        });
    }

    private void showChannelGlowOn(int channelIndex, View card) {
        if (glass == null || root == null || card == null || card.getWidth() <= 0) return;
        Rect r = tileRect;
        r.set(0, 0, card.getWidth(), card.getHeight());
        root.offsetDescendantRectToMyCoords(card, r);
        float pad = GlassView.GLOW_INSET_DP * density;
        float scale = 1.055f;
        float w = card.getWidth() * scale + 2 * pad;
        float h = card.getHeight() * scale + 2 * pad;
        float x = r.exactCenterX() - w / 2f;
        float y = r.exactCenterY() - h / 2f;
        ViewGroup.LayoutParams lp = glass.getLayoutParams();
        if (lp.width != (int) w || lp.height != (int) h || card.getWidth() != glassCardW) {
            lp.width = (int) w;
            lp.height = (int) h;
            glass.setLayoutParams(lp);
            glass.setRadius(14f * density * scale);
        }
        glassCardW = card.getWidth();
        glassTargetX = x;
        glassTargetY = y;
        int accent = festive ? festival.accentColor() : resolveChannelGlowColor(card, channelIndex);
        if (accent != glassAccent) {
            glassAccent = accent;
            glass.setAccent(accent);
        }
        if (ambientGlow && accent != 0 && accent != ambientColor) {
            if (advancedEffects) transitionAmbient(accent);
            else {
                ambient.animate().cancel();
                setAmbient(accent);
                ambient.setAlpha(1f);
            }
        }
        glass.animate().cancel();
        if (!glassShown) {
            springX.cancel();
            springY.cancel();
            glass.setTranslationX(x);
            glass.setTranslationY(y);
            if (animations && !reducedMotion) glass.animate().alpha(1f).setDuration(150).start();
            else glass.setAlpha(1f);
            glassShown = true;
        } else if (!animations) {
            springX.cancel();
            springY.cancel();
            glass.setTranslationX(x);
            glass.setTranslationY(y);
            glass.setAlpha(1f);
        } else {
            if (glass.getAlpha() < 1f) glass.animate().alpha(1f).setDuration(140).start();
            springX.animateToFinalPosition(x - glassScrollShiftX);
            springY.animateToFinalPosition(y - glassScrollShift);
        }
    }

    /** Immediately locks GlassView onto the currently focused channel card during horizontal/vertical scrolls. */
    private void syncChannelGlowNow() {
        if (glass == null || root == null || activeChannelCard == null) return;
        if (!activeChannelCard.isAttachedToWindow() || !activeChannelCard.isFocused()
                || activeChannelCard.getWidth() <= 0) {
            return;
        }
        Rect r = tileRect;
        r.set(0, 0, activeChannelCard.getWidth(), activeChannelCard.getHeight());
        root.offsetDescendantRectToMyCoords(activeChannelCard, r);
        float pad = GlassView.GLOW_INSET_DP * density;
        float scale = 1.055f;
        float w = activeChannelCard.getWidth() * scale + 2 * pad;
        float h = activeChannelCard.getHeight() * scale + 2 * pad;
        float x = r.exactCenterX() - w / 2f;
        float y = r.exactCenterY() - h / 2f;
        springX.cancel();
        springY.cancel();
        glass.setTranslationX(x);
        glass.setTranslationY(y);
        glassTargetX = x;
        glassTargetY = y;
        // Re-check adaptive color in case an async channel logo/poster just finished binding
        if (!festive) {
            int accent = resolveChannelGlowColor(activeChannelCard, activeChannelIndex);
            if (accent != glassAccent) {
                glassAccent = accent;
                glass.setAccent(accent);
            }
        }
    }

    private final android.util.LruCache<String, Integer> channelGlowCache = new android.util.LruCache<>(96);

    /** Samples an adaptive glow color from the focused channel's poster, live TV logo, or brand fallback. */
    private int resolveChannelGlowColor(View card, int channelIndex) {
        if (card == null) return 0xFF60A5FA;
        TvChannels.Program p = null;
        Object tag = card.getTag(R.id.programCard);
        if (tag instanceof TvChannels.Program) p = (TvChannels.Program) tag;

        ImageView poster = card.findViewById(R.id.programPoster);
        Drawable posterDr = (poster != null && poster.getVisibility() == View.VISIBLE) ? poster.getDrawable() : null;
        ImageView logo = card.findViewById(R.id.programChannelLogo);
        Drawable logoDr = (logo != null && logo.getVisibility() == View.VISIBLE) ? logo.getDrawable() : null;

        boolean hasBitmap = (posterDr != null || logoDr != null);
        String cacheKey = (p != null ? (p.pkg + "|" + p.title + "|" + p.posterUri) : ("v:" + card.hashCode()))
                + (hasBitmap ? "|img" : "|fb");
        Integer cached = channelGlowCache.get(cacheKey);
        if (cached != null) return cached;

        int color = 0;
        if (posterDr != null) {
            color = AppAdapter.sampleGlowColor(posterDr);
        } else if (logoDr != null) {
            color = AppAdapter.sampleGlowColor(logoDr);
        }
        if (color == 0) {
            // Brand / channel-name fallback until logo finishes loading
            String pkg = p != null && p.pkg != null ? p.pkg : "";
            String title = p != null && p.title != null ? p.title.toLowerCase(Locale.ROOT) : "";
            if (pkg.contains("youtube")) color = 0xFFFF3B30;
            else if (pkg.contains("netflix")) color = 0xFFE50914;
            else if (pkg.contains("vidio")) color = 0xFFFB2C5A;
            else if (pkg.contains("visionplus")) color = 0xFF22D3EE;
            else if (pkg.contains("spotify")) color = 0xFF22C55E;
            else if (title.contains("cnn") || title.contains("tvone") || title.contains("inews") || title.contains("rcti")) color = 0xFFEF4444;
            else if (title.contains("kompas") || title.contains("metro") || title.contains("sctv") || title.contains("indosiar")) color = 0xFF3B82F6;
            else if (title.contains("rtv") || title.contains("gtv") || title.contains("mnctv")) color = 0xFF8B5CF6;
            else if (title.contains("trans") || title.contains("net") || title.contains("antv")) color = 0xFF14B8A6;
            else color = channelIndex == -1 ? 0xFF38BDF8 : 0xFF60A5FA;
        }
        channelGlowCache.put(cacheKey, color);
        return color;
    }

    private void animateWidgetSlide(View panel) {
        if (panel == null || !animations || reducedMotion) return;
        // Keep the outer LiquidGlassWidgetLayout background, border, and specular sheen
        // completely stationary — animate ONLY the inner content views clipped inside it.
        panel.animate().cancel();
        panel.setAlpha(1f);
        panel.setTranslationX(0f);
        if (panel instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) panel;
            vg.setClipChildren(true);
            vg.setClipToOutline(true);
            float dx = 16f * density;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View ch = vg.getChildAt(i);
                ch.animate().cancel();
                if (ch.getVisibility() != View.VISIBLE) {
                    ch.setAlpha(1f);
                    ch.setTranslationX(0f);
                    continue;
                }
                ch.setAlpha(0f);
                ch.setTranslationX(dx);
                ch.animate()
                        .alpha(1f)
                        .translationX(0f)
                        .setDuration(240L)
                        .setInterpolator(new android.view.animation.DecelerateInterpolator(1.8f))
                        .start();
            }
        }
    }

    private void showChannelSourcesDialog() {
        List<TvChannels.ChannelAppOption> apps = TvChannels.discoverChannelApps(this);
        android.app.Dialog dlg = new android.app.Dialog(this, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(GlassTheme.modalBackdropColor(this)));
            dlg.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }
        FrameLayout outer = new FrameLayout(this);
        outer.setOnClickListener(v -> dlg.dismiss());

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Math.round(22 * density), Math.round(16 * density), Math.round(22 * density), Math.round(16 * density));
        box.setClickable(true);
        box.setClipChildren(false);
        box.setClipToPadding(false);
        box.setBackground(GlassTheme.modalPanelDrawable(this, 20 * density));

        android.graphics.Typeface gsfReg = null;
        try { gsfReg = getResources().getFont(R.font.google_sans_flex); } catch (Throwable ignored) {}
        final android.graphics.Typeface gsfMed = (gsfReg != null && Build.VERSION.SDK_INT >= 28) ? android.graphics.Typeface.create(gsfReg, 600, false) : android.graphics.Typeface.DEFAULT_BOLD;
        final android.graphics.Typeface gsfBold = (gsfReg != null && Build.VERSION.SDK_INT >= 28) ? android.graphics.Typeface.create(gsfReg, 700, false) : android.graphics.Typeface.DEFAULT_BOLD;
        final android.graphics.Typeface gsfBody = gsfReg != null ? gsfReg : android.graphics.Typeface.DEFAULT;

        TextView kicker = new TextView(this);
        kicker.setText(LauncherLocale.pick(this, "SUMBER CHANNEL BERANDA", "HOME CHANNEL SOURCES"));
        kicker.setTextSize(10f);
        kicker.setTextColor(0xFF7DD3FC);
        kicker.setTypeface(gsfMed);
        box.addView(kicker);

        TextView hdr = new TextView(this);
        hdr.setText(LauncherLocale.pick(this,
                "Aktif/Nonaktif, Urutan & Jumlah Kartu Channel",
                "Toggle, Reorder & Channel Card Limits"));
        hdr.setTextSize(16.5f);
        hdr.setTextColor(Color.WHITE);
        hdr.setPadding(0, Math.round(2 * density), 0, Math.round(2 * density));
        hdr.setTypeface(gsfBold);
        box.addView(hdr);

        TextView subHint = new TextView(this);
        subHint.setText(LauncherLocale.pick(this,
                "OK: Aktif/Nonaktif  ·  ▲ ▼: Ubah Urutan  ·  Kanan: Atur Jumlah Kartu",
                "OK: Toggle  ·  ▲ ▼: Reorder  ·  Right: Card Limits"));
        subHint.setTextSize(10.5f);
        subHint.setTextColor(0xA8FFFFFF);
        subHint.setPadding(0, 0, 0, Math.round(10 * density));
        subHint.setTypeface(gsfBody);
        box.addView(subHint);

        LinearLayout bodyCols = new LinearLayout(this);
        bodyCols.setOrientation(LinearLayout.HORIZONTAL);
        bodyCols.setClipChildren(false);
        bodyCols.setClipToPadding(false);

        LinearLayout leftCol = new LinearLayout(this);
        leftCol.setOrientation(LinearLayout.VERTICAL);
        leftCol.setClipChildren(false);
        leftCol.setClipToPadding(false);

        TextView done = new TextView(this);
        done.setId(View.generateViewId());

        final int[] sparkleLimits = {20, 30, 40, 50};
        final TextView[] limitBtns = new TextView[sparkleLimits.length];
        for (int li = 0; li < sparkleLimits.length; li++) {
            limitBtns[li] = new TextView(this);
            limitBtns[li].setId(View.generateViewId());
        }
        final int[] curLimit = {TvChannels.getSparkleRecentLimit(this)};

        final int[] otherLimits = {12, 20, 30};
        final TextView[] otherLimitBtns = new TextView[otherLimits.length];
        for (int oi = 0; oi < otherLimits.length; oi++) {
            otherLimitBtns[oi] = new TextView(this);
            otherLimitBtns[oi].setId(View.generateViewId());
        }
        final int[] curOtherLimit = {TvChannels.getOtherChannelLimit(this)};
        final int[] lastLeftCardId = {View.NO_ID};

        if (apps.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(LauncherLocale.pick(this,
                    "Belum ada aplikasi yang mempublikasikan channel di TV ini.",
                    "No apps have published Home channels on this TV yet."));
            empty.setTextSize(13f);
            empty.setTextColor(0xB8FFFFFF);
            empty.setPadding(0, Math.round(8 * density), 0, Math.round(14 * density));
            empty.setTypeface(gsfBody);
            leftCol.addView(empty);
        } else {
            android.widget.ScrollView sv = new android.widget.ScrollView(this);
            sv.setVerticalScrollBarEnabled(false);
            sv.setClipToPadding(true);
            sv.setClipChildren(true);
            sv.setOutlineProvider(android.view.ViewOutlineProvider.BOUNDS);
            sv.setClipToOutline(true);
            LinearLayout list = new LinearLayout(this);
            list.setOrientation(LinearLayout.VERTICAL);
            list.setClipChildren(false);
            list.setClipToPadding(false);
            int padH = Math.round(8 * density);
            int padV = Math.round(6 * density);
            list.setPadding(padH, padV, Math.round(14 * density), padV);

            Runnable[] rebuildRef = new Runnable[1];
            int[] restoreFocus = new int[]{-1, 0}; // [rowIdx, col: 0=card, 1=up, 2=down]
            Runnable persistAndReload = () -> {
                List<String> order = new ArrayList<>(apps.size());
                for (TvChannels.ChannelAppOption a : apps) order.add(a.pkg);
                TvChannels.savePkgOrder(this, order);
                if (tvChannels != null) tvChannels.load(this::applyChannels);
                if (controlCenter != null) controlCenter.refreshDynamicInfo();
            };

            rebuildRef[0] = () -> {
                list.removeAllViews();
                int n = apps.size();
                View[] cards = new View[n];
                View[] ups = new View[n];
                View[] downs = new View[n];

                for (int i = 0; i < n; i++) {
                    final int idx = i;
                    final TvChannels.ChannelAppOption opt = apps.get(i);

                    LinearLayout wrap = new LinearLayout(this);
                    wrap.setOrientation(LinearLayout.HORIZONTAL);
                    wrap.setGravity(Gravity.CENTER_VERTICAL);
                    wrap.setClipChildren(false);
                    wrap.setClipToPadding(false);
                    wrap.setFocusable(false);
                    wrap.setClipChildren(false);
                    wrap.setClipToPadding(false);
                    LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    wlp.bottomMargin = Math.round(7 * density);
                    wrap.setLayoutParams(wlp);

                    LinearLayout row = new LinearLayout(this);
                    row.setId(View.generateViewId());
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(Math.round(13 * density), Math.round(10 * density), Math.round(12 * density), Math.round(10 * density));
                    row.setFocusable(true);
                    row.setClickable(true);

                    TextView nameTv = new TextView(this);
                    nameTv.setText(opt.label);
                    nameTv.setTextSize(13f);
                    nameTv.setTextColor(Color.WHITE);
                    nameTv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    nameTv.setTypeface(gsfMed);
                    Marquee.apply(nameTv);
                    row.addView(nameTv);

                    TextView stateTv = new TextView(this);
                    stateTv.setTextSize(10f);
                    stateTv.setPadding(Math.round(9 * density), Math.round(4 * density), Math.round(9 * density), Math.round(4 * density));
                    stateTv.setTypeface(gsfBold);
                    row.addView(stateTv);

                    GradientDrawable idleBg = new GradientDrawable();
                    idleBg.setCornerRadius(12 * density);
                    idleBg.setColor(0x20FFFFFF);
                    idleBg.setStroke(Math.round(density), 0x35FFFFFF);
                    GradientDrawable focBg = new GradientDrawable();
                    focBg.setCornerRadius(12 * density);
                    focBg.setColor(0xF5FFFFFF);
                    row.setBackground(idleBg);

                    Runnable syncBadge = () -> {
                        GradientDrawable bdg = new GradientDrawable();
                        bdg.setCornerRadius(99 * density);
                        if (opt.enabled) {
                            if (opt.itemCount > 0) {
                                bdg.setColor(0xFF22C55E);
                                stateTv.setText("AKTIF · " + opt.itemCount);
                                stateTv.setTextColor(0xFF052E16);
                            } else {
                                bdg.setColor(0xFFF59E0B);
                                stateTv.setText("AKTIF · 0");
                                stateTv.setTextColor(0xFF1E1B0A);
                            }
                        } else {
                            bdg.setColor(0xFF475569);
                            stateTv.setText("NONAKTIF");
                            stateTv.setTextColor(0xE6FFFFFF);
                        }
                        stateTv.setBackground(bdg);
                    };
                    syncBadge.run();

                    row.setOnFocusChangeListener((v, f) -> {
                        row.setBackground(f ? focBg : idleBg);
                        nameTv.setTextColor(f ? 0xFF0A0D14 : Color.WHITE);
                        v.animate().scaleX(f ? 1.015f : 1f).scaleY(f ? 1.015f : 1f).setDuration(105).start();
                    });
                    row.setOnClickListener(v -> {
                        opt.enabled = !opt.enabled;
                        TvChannels.setPkgEnabled(this, opt.pkg, opt.enabled);
                        syncBadge.run();
                        if (opt.enabled) {
                            TvChannels.initializePackageChannels(this, opt.pkg);
                        }
                        if (tvChannels != null) {
                            tvChannels.load(this::applyChannels);
                            if (opt.enabled) {
                                handler.postDelayed(() -> {
                                    if (tvChannels != null) tvChannels.load(this::applyChannels);
                                }, 1800L);
                            }
                        }
                        if (controlCenter != null) controlCenter.refreshDynamicInfo();
                    });

                    // Reorder buttons (▲ / ▼)
                    TextView upBtn = new TextView(this);
                    upBtn.setId(View.generateViewId());
                    upBtn.setText("▲");
                    upBtn.setGravity(Gravity.CENTER);
                    upBtn.setTextSize(11f);
                    upBtn.setTypeface(gsfBold);
                    boolean canUp = idx > 0;
                    upBtn.setFocusable(true);
                    upBtn.setClickable(true);
                    upBtn.setAlpha(canUp ? 1f : 0.35f);
                    GradientDrawable btnIdle = new GradientDrawable();
                    btnIdle.setCornerRadius(10 * density);
                    btnIdle.setColor(0x24FFFFFF);
                    btnIdle.setStroke(Math.round(density), 0x3AFFFFFF);
                    GradientDrawable btnFoc = new GradientDrawable();
                    btnFoc.setCornerRadius(10 * density);
                    btnFoc.setColor(0xFF38BDF8);
                    btnFoc.setStroke(Math.round(density), 0xFFFFFFFF);
                    upBtn.setBackground(btnIdle);
                    upBtn.setTextColor(Color.WHITE);
                    upBtn.setOnFocusChangeListener((v, f) -> {
                        upBtn.setBackground(f ? btnFoc : btnIdle);
                        upBtn.setTextColor(f ? 0xFF041320 : Color.WHITE);
                        v.animate().scaleX(f ? 1.08f : 1f).scaleY(f ? 1.08f : 1f).setDuration(95).start();
                    });
                    upBtn.setOnClickListener(v -> {
                        if (idx <= 0) return;
                        Collections.swap(apps, idx, idx - 1);
                        restoreFocus[0] = idx - 1;
                        restoreFocus[1] = 1;
                        persistAndReload.run();
                        rebuildRef[0].run();
                    });

                    TextView downBtn = new TextView(this);
                    downBtn.setId(View.generateViewId());
                    downBtn.setText("▼");
                    downBtn.setGravity(Gravity.CENTER);
                    downBtn.setTextSize(11f);
                    downBtn.setTypeface(gsfBold);
                    boolean canDown = idx + 1 < n;
                    downBtn.setFocusable(true);
                    downBtn.setClickable(true);
                    downBtn.setAlpha(canDown ? 1f : 0.35f);
                    GradientDrawable dBtnIdle = new GradientDrawable();
                    dBtnIdle.setCornerRadius(10 * density);
                    dBtnIdle.setColor(0x24FFFFFF);
                    dBtnIdle.setStroke(Math.round(density), 0x3AFFFFFF);
                    GradientDrawable dBtnFoc = new GradientDrawable();
                    dBtnFoc.setCornerRadius(10 * density);
                    dBtnFoc.setColor(0xFF38BDF8);
                    dBtnFoc.setStroke(Math.round(density), 0xFFFFFFFF);
                    downBtn.setBackground(dBtnIdle);
                    downBtn.setTextColor(Color.WHITE);
                    downBtn.setOnFocusChangeListener((v, f) -> {
                        downBtn.setBackground(f ? dBtnFoc : dBtnIdle);
                        downBtn.setTextColor(f ? 0xFF041320 : Color.WHITE);
                        v.animate().scaleX(f ? 1.08f : 1f).scaleY(f ? 1.08f : 1f).setDuration(95).start();
                    });
                    downBtn.setOnClickListener(v -> {
                        if (idx + 1 >= apps.size()) return;
                        Collections.swap(apps, idx, idx + 1);
                        restoreFocus[0] = idx + 1;
                        restoreFocus[1] = 2;
                        persistAndReload.run();
                        rebuildRef[0].run();
                    });

                    wrap.addView(row, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    int sz = Math.round(34 * density);
                    LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(sz, sz);
                    ulp.leftMargin = Math.round(6 * density);
                    wrap.addView(upBtn, ulp);
                    LinearLayout.LayoutParams dlp2 = new LinearLayout.LayoutParams(sz, sz);
                    dlp2.leftMargin = Math.round(5 * density);
                    wrap.addView(downBtn, dlp2);

                    list.addView(wrap);
                    cards[i] = row;
                    ups[i] = upBtn;
                    downs[i] = downBtn;
                }

                for (int i = 0; i < n; i++) {
                    cards[i].setNextFocusLeftId(cards[i].getId());
                    cards[i].setNextFocusRightId(ups[i].getId());
                    ups[i].setNextFocusLeftId(cards[i].getId());
                    ups[i].setNextFocusRightId(downs[i].getId());
                    downs[i].setNextFocusLeftId(ups[i].getId());
                    downs[i].setNextFocusRightId(limitBtns[0].getId());
                    int upCard = i > 0 ? cards[i - 1].getId() : cards[0].getId();
                    int upU = i > 0 ? ups[i - 1].getId() : ups[0].getId();
                    int upD = i > 0 ? downs[i - 1].getId() : downs[0].getId();
                    int firstLimitId = limitBtns[0].getId();
                    int dnCard = i + 1 < n ? cards[i + 1].getId() : firstLimitId;
                    int dnU = i + 1 < n ? ups[i + 1].getId() : firstLimitId;
                    int dnD = i + 1 < n ? downs[i + 1].getId() : firstLimitId;
                    cards[i].setNextFocusUpId(upCard);
                    ups[i].setNextFocusUpId(upU);
                    downs[i].setNextFocusUpId(upD);
                    cards[i].setNextFocusDownId(dnCard);
                    ups[i].setNextFocusDownId(dnU);
                    downs[i].setNextFocusDownId(dnD);
                }
                if (n > 0) {
                    lastLeftCardId[0] = cards[0].getId();
                    limitBtns[0].setNextFocusLeftId(downs[0].getId());
                    limitBtns[2].setNextFocusLeftId(downs[0].getId());
                    otherLimitBtns[0].setNextFocusLeftId(downs[Math.min(n - 1, 2)].getId());
                    done.setNextFocusLeftId(downs[n - 1].getId());
                }

                if (restoreFocus[0] >= 0 && restoreFocus[0] < n) {
                    final View target = restoreFocus[1] == 1 ? ups[restoreFocus[0]]
                            : (restoreFocus[1] == 2 ? downs[restoreFocus[0]] : cards[restoreFocus[0]]);
                    restoreFocus[0] = -1;
                    target.post(target::requestFocus);
                } else if (n > 0) {
                    cards[0].post(cards[0]::requestFocus);
                }
            };

            rebuildRef[0].run();
            sv.addView(list);
            FrameLayout svWrap = new FrameLayout(this);
            svWrap.setClipChildren(false);
            svWrap.setClipToPadding(false);
            svWrap.addView(sv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            GlassScrollBar.attach(svWrap, sv, 0, false);
            int maxListH = Math.round(300 * density);
            leftCol.addView(svWrap, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, maxListH));
        }

        // Right Column: Sparkle TV Card Limit (2x2) + Other App Card Limit (1x3) + Selesai
        LinearLayout rightCol = new LinearLayout(this);
        rightCol.setOrientation(LinearLayout.VERTICAL);
        rightCol.setClipChildren(false);
        rightCol.setClipToPadding(false);

        LinearLayout limitSection = new LinearLayout(this);
        limitSection.setOrientation(LinearLayout.VERTICAL);
        limitSection.setPadding(Math.round(13 * density), Math.round(11 * density), Math.round(13 * density), Math.round(11 * density));
        GradientDrawable limCardBg = new GradientDrawable();
        limCardBg.setCornerRadius(14 * density);
        limCardBg.setColor(0x16FFFFFF);
        limCardBg.setStroke(Math.round(density), 0x28FFFFFF);
        limitSection.setBackground(limCardBg);

        TextView limTitle = new TextView(this);
        limTitle.setText(LauncherLocale.pick(this,
                "Sparkle TV Terbaru",
                "Sparkle TV Recent"));
        limTitle.setTextSize(12f);
        limTitle.setTextColor(0xFF7DD3FC);
        limTitle.setTypeface(gsfBold);
        limitSection.addView(limTitle);

        TextView limSub = new TextView(this);
        limSub.setText(LauncherLocale.pick(this,
                "Jumlah kartu saluran terbaru di Beranda",
                "Recent live TV cards on Home"));
        limSub.setTextSize(10f);
        limSub.setTextColor(0xA8FFFFFF);
        limSub.setTypeface(gsfBody);
        limitSection.addView(limSub);

        Runnable[] syncLimitPills = new Runnable[1];
        syncLimitPills[0] = () -> {
            for (int li = 0; li < sparkleLimits.length; li++) {
                TextView btn = limitBtns[li];
                boolean sel = sparkleLimits[li] == curLimit[0];
                boolean foc = btn.isFocused();
                GradientDrawable bg = new GradientDrawable();
                bg.setCornerRadius(10 * density);
                if (foc) {
                    bg.setColor(0xF5FFFFFF);
                    bg.setStroke(Math.round(1.5f * density), 0xFF38BDF8);
                    btn.setTextColor(0xFF0A0D14);
                } else if (sel) {
                    bg.setColor(0x3D38BDF8);
                    bg.setStroke(Math.round(density), 0xFF7DD3FC);
                    btn.setTextColor(Color.WHITE);
                } else {
                    bg.setColor(0x1AFFFFFF);
                    bg.setStroke(Math.round(density), 0x28FFFFFF);
                    btn.setTextColor(0xC8FFFFFF);
                }
                btn.setBackground(bg);
            }
            for (int oi = 0; oi < otherLimits.length; oi++) {
                TextView btn = otherLimitBtns[oi];
                boolean sel = otherLimits[oi] == curOtherLimit[0];
                boolean foc = btn.isFocused();
                GradientDrawable bg = new GradientDrawable();
                bg.setCornerRadius(10 * density);
                if (foc) {
                    bg.setColor(0xF5FFFFFF);
                    bg.setStroke(Math.round(1.5f * density), 0xFF4ADE80);
                    btn.setTextColor(0xFF0A0D14);
                } else if (sel) {
                    bg.setColor(0x3822C55E);
                    bg.setStroke(Math.round(density), 0xFF4ADE80);
                    btn.setTextColor(Color.WHITE);
                } else {
                    bg.setColor(0x1AFFFFFF);
                    bg.setStroke(Math.round(density), 0x28FFFFFF);
                    btn.setTextColor(0xC8FFFFFF);
                }
                btn.setBackground(bg);
            }
        };

        // 2x2 grid for Sparkle TV limits (20, 30 / 40, 50)
        for (int rowIdx = 0; rowIdx < 2; rowIdx++) {
            LinearLayout limRow = new LinearLayout(this);
            limRow.setOrientation(LinearLayout.HORIZONTAL);
            limRow.setGravity(Gravity.CENTER_VERTICAL);
            for (int colIdx = 0; colIdx < 2; colIdx++) {
                final int li = rowIdx * 2 + colIdx;
                final int val = sparkleLimits[li];
                TextView btn = limitBtns[li];
                btn.setText(val + LauncherLocale.pick(this, " kartu", " cards"));
                btn.setGravity(Gravity.CENTER);
                btn.setTextSize(11.5f);
                btn.setTypeface(gsfBold);
                btn.setSingleLine(true);
                btn.setFocusable(true);
                btn.setClickable(true);
                btn.setPadding(Math.round(8 * density), Math.round(7 * density), Math.round(8 * density), Math.round(7 * density));
                if (colIdx == 1) btn.setNextFocusLeftId(limitBtns[li - 1].getId());
                if (colIdx == 0) btn.setNextFocusRightId(limitBtns[li + 1].getId());
                else btn.setNextFocusRightId(btn.getId());
                if (rowIdx == 0) {
                    btn.setNextFocusUpId(btn.getId());
                    btn.setNextFocusDownId(limitBtns[li + 2].getId());
                } else {
                    btn.setNextFocusUpId(limitBtns[li - 2].getId());
                    btn.setNextFocusDownId(otherLimitBtns[colIdx == 0 ? 0 : 2].getId());
                }
                btn.setOnFocusChangeListener((v, f) -> {
                    syncLimitPills[0].run();
                    v.animate().scaleX(f ? 1.04f : 1f).scaleY(f ? 1.04f : 1f).setDuration(95).start();
                });
                btn.setOnClickListener(v -> {
                    curLimit[0] = val;
                    TvChannels.setSparkleRecentLimit(this, val);
                    syncLimitPills[0].run();
                    if (tvChannels != null) tvChannels.load(this::applyChannels);
                    Toast.makeText(this, LauncherLocale.pick(this,
                            "Sparkle TV Terbaru: " + val + " kartu",
                            "Sparkle TV Recent: " + val + " cards"), Toast.LENGTH_SHORT).show();
                });
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (colIdx > 0) blp.leftMargin = Math.round(6 * density);
                limRow.addView(btn, blp);
            }
            LinearLayout.LayoutParams lrlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lrlp.topMargin = Math.round(rowIdx == 0 ? 7 * density : 6 * density);
            limitSection.addView(limRow, lrlp);
        }

        // Divider + Other App Channels Limit (12, 20, 30)
        View limDiv = new View(this);
        limDiv.setBackgroundColor(0x22FFFFFF);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Math.round(density)));
        divLp.topMargin = Math.round(11 * density);
        divLp.bottomMargin = Math.round(9 * density);
        limitSection.addView(limDiv, divLp);

        TextView otherLimTitle = new TextView(this);
        otherLimTitle.setText(LauncherLocale.pick(this,
                "Channel Aplikasi Lain",
                "Other App Channels"));
        otherLimTitle.setTextSize(12f);
        otherLimTitle.setTextColor(0xFF4ADE80);
        otherLimTitle.setTypeface(gsfBold);
        limitSection.addView(otherLimTitle);

        TextView otherLimSub = new TextView(this);
        otherLimSub.setText(LauncherLocale.pick(this,
                "YouTube, Netflix, Vidio, Nuvio, dll.",
                "YouTube, Netflix, Vidio, Nuvio, etc."));
        otherLimSub.setTextSize(10f);
        otherLimSub.setTextColor(0xA8FFFFFF);
        otherLimSub.setTypeface(gsfBody);
        limitSection.addView(otherLimSub);

        LinearLayout otherLimRow = new LinearLayout(this);
        otherLimRow.setOrientation(LinearLayout.HORIZONTAL);
        otherLimRow.setGravity(Gravity.CENTER_VERTICAL);
        for (int oi = 0; oi < otherLimits.length; oi++) {
            final int idxO = oi;
            final int val = otherLimits[oi];
            TextView btn = otherLimitBtns[oi];
            btn.setText(String.valueOf(val));
            btn.setGravity(Gravity.CENTER);
            btn.setTextSize(12f);
            btn.setTypeface(gsfBold);
            btn.setSingleLine(true);
            btn.setFocusable(true);
            btn.setClickable(true);
            btn.setPadding(Math.round(6 * density), Math.round(7 * density), Math.round(6 * density), Math.round(7 * density));
            if (idxO > 0) btn.setNextFocusLeftId(otherLimitBtns[idxO - 1].getId());
            btn.setNextFocusRightId(idxO + 1 < otherLimits.length ? otherLimitBtns[idxO + 1].getId() : btn.getId());
            btn.setNextFocusUpId(limitBtns[idxO == 0 ? 2 : 3].getId());
            btn.setNextFocusDownId(done.getId());
            btn.setOnFocusChangeListener((v, f) -> {
                syncLimitPills[0].run();
                v.animate().scaleX(f ? 1.05f : 1f).scaleY(f ? 1.05f : 1f).setDuration(95).start();
            });
            btn.setOnClickListener(v -> {
                curOtherLimit[0] = val;
                TvChannels.setOtherChannelLimit(this, val);
                syncLimitPills[0].run();
                if (tvChannels != null) tvChannels.load(this::applyChannels);
                Toast.makeText(this, LauncherLocale.pick(this,
                        "Channel Aplikasi Lain: maks " + val + " kartu",
                        "Other App Channels: max " + val + " cards"), Toast.LENGTH_SHORT).show();
            });
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (oi > 0) blp.leftMargin = Math.round(6 * density);
            otherLimRow.addView(btn, blp);
        }
        syncLimitPills[0].run();
        LinearLayout.LayoutParams olrlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        olrlp.topMargin = Math.round(7 * density);
        limitSection.addView(otherLimRow, olrlp);

        rightCol.addView(limitSection, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View spacer = new View(this);
        rightCol.addView(spacer, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        done.setNextFocusUpId(otherLimitBtns[0].getId());
        done.setNextFocusDownId(done.getId());
        done.setNextFocusRightId(done.getId());
        done.setText(LauncherLocale.pick(this, "Selesai", "Done"));
        done.setGravity(Gravity.CENTER);
        done.setTextSize(13.5f);
        done.setTextColor(Color.WHITE);
        done.setFocusable(true);
        done.setClickable(true);
        done.setPadding(Math.round(16 * density), Math.round(11 * density), Math.round(16 * density), Math.round(11 * density));
        done.setTypeface(gsfBold);
        GradientDrawable dIdle = new GradientDrawable();
        dIdle.setCornerRadius(12 * density);
        dIdle.setColor(0x2E38BDF8);
        dIdle.setStroke(Math.round(density), 0x607DD3FC);
        GradientDrawable dFoc = new GradientDrawable();
        dFoc.setCornerRadius(12 * density);
        dFoc.setColor(0xF5FFFFFF);
        done.setBackground(dIdle);
        done.setOnFocusChangeListener((v, f) -> {
            done.setBackground(f ? dFoc : dIdle);
            done.setTextColor(f ? 0xFF0A0D14 : Color.WHITE);
        });
        done.setOnClickListener(v -> dlg.dismiss());
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = Math.round(10 * density);
        rightCol.addView(done, dlp);

        LinearLayout.LayoutParams lclp = new LinearLayout.LayoutParams(0, Math.round(300 * density), 1.32f);
        LinearLayout.LayoutParams rclp = new LinearLayout.LayoutParams(0, Math.round(300 * density), 0.92f);
        rclp.leftMargin = Math.round(14 * density);
        bodyCols.addView(leftCol, lclp);
        bodyCols.addView(rightCol, rclp);
        box.addView(bodyCols, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        int modalW = Math.min(Math.round(760 * density),
                getResources().getDisplayMetrics().widthPixels - Math.round(64 * density));
        outer.addView(box, new FrameLayout.LayoutParams(modalW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        GlassTheme.enhanceLightReadability(box);
        dlg.setContentView(outer);
        dlg.show();
    }

    private void updateNotifBadge() {
        if (controlCenterBadge == null) return;
        int unread = AppNotificationStore.unreadCount(this);
        if (unread > 0) {
            controlCenterBadge.setText(unread > 99 ? "99+" : String.valueOf(unread));
            controlCenterBadge.setVisibility(View.VISIBLE);
        } else {
            controlCenterBadge.setVisibility(View.GONE);
        }
    }

    private void openControlCenter() {
        if (controlCenter != null) {
            hideGlass();
            controlCenter.open();
        }
    }

    private void openGeminiAssistant() {
        hideGlass();
        MotionFX.openHub(this, new Intent(this, GeminiActivity.class), btnGemini);
    }

    private void openShowReminders() {
        hideGlass();
        MotionFX.openHub(this, new Intent(this, ShowReminderActivity.class), null);
    }

    private void runRamBoost() {
        if (tvChannels != null) tvChannels.clearMemory();
        heroArtCache.clear();
        if (controlCenter != null && controlCenter.isOpen()) controlCenter.close();
        new Thread(() -> {
            TvBooster.Result res = TvBooster.boost(this);
            handler.post(() -> {
                if (HomeKeyService.startAllAppsCacheClean(res.freedRamMb, res.killedApps)) {
                    Toast.makeText(this, "⚡ Membersihkan RAM & cache semua aplikasi...", Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(this, "⚡ " + res.summary(), Toast.LENGTH_LONG).show();
                }
            });
        }, "tvhome-boost").start();
    }

    private final Runnable ambientMusicTask = () -> {
        if (!inFront || stopped) return;
        if (controlCenter != null && controlCenter.isOpen()) return;
        if (StorageMonitor.getAmbientMusicSec(this) <= 0) return;
        if (nowPlaying != null && nowPlaying.isActivelyPlayingMusic()) {
            Intent i = new Intent(this, LyricsActivity.class);
            i.putExtra(LyricsActivity.EXTRA_AMBIENT, true);
            MotionFX.openHub(this, i, null);
        }
    };

    private void scheduleAmbientMusicCheck() {
        handler.removeCallbacks(ambientMusicTask);
        int sec = StorageMonitor.getAmbientMusicSec(this);
        if (inFront && sec > 0) {
            handler.postDelayed(ambientMusicTask, sec * 1000L);
        }
    }

    void refreshAmbientTimerFromRemote() {
        handler.post(() -> {
            scheduleAmbientMusicCheck();
            if (controlCenter != null) controlCenter.refreshDynamicInfo();
        });
    }

    void showQrRemoteFromRemote() {
        handler.post(this::showWebRemoteDialog);
    }

    void showSpeedTestFromRemote() {
        handler.post(() -> {
            if (controlCenter != null && controlCenter.isOpen()) controlCenter.close();
            SpeedTestDialog.show(MainActivity.this);
        });
    }

    void openPopupDurationsFromRemote() {
        handler.post(() -> {
            if (controlCenter != null && controlCenter.isOpen()) controlCenter.close();
            PopupDurations.showDialog(MainActivity.this, () -> {
                if (controlCenter != null) controlCenter.refreshDynamicInfo();
                scheduleAmbientMusicCheck();
                refreshWidgetSlidesFromRemote();
            });
        });
    }

    void refreshWidgetSlidesFromRemote() {
        handler.post(() -> {
            movieSlideChangedAtMs = SystemClock.elapsedRealtime();
            monitorSlideChangedAtMs = SystemClock.elapsedRealtime();
            prayerSlideChangedAtMs = SystemClock.elapsedRealtime();
            updateMoviePanel();
            updateMonitorPanel();
            updatePrayerPanel();
            if (controlCenter != null) controlCenter.refreshDynamicInfo();
        });
    }

    void refreshCustomWallpaperFromRemote() {
        handler.post(() -> {
            if (wallpaperPlayer != null) wallpaperPlayer.reloadCustomWallpaper();
        });
    }

    void refreshLocationWidgetsFromRemote() {
        handler.post(() -> {
            if (weatherHome != null) weatherHome.read();
            if (prayerHome != null) prayerHome.read();
            handler.postDelayed(() -> {
                if (weatherHome != null) weatherHome.read();
                if (prayerHome != null) prayerHome.read();
            }, 2000L);
        });
    }

    void showLocationSettingsDialog() {
        handler.post(() -> {
            if (controlCenter != null && controlCenter.isOpen()) controlCenter.close();
            LocationSettingsDialog.show(MainActivity.this, this::refreshLocationWidgetsFromRemote);
        });
    }

    private void showWebRemoteDialog() {
        showWebRemoteDialog(this, null);
    }

    static android.app.Dialog showWebRemoteDialog(Activity act, Runnable onDismiss) {
        if (act == null || act.isFinishing()) return null;
        float d = act.getResources().getDisplayMetrics().density;
        boolean dark = GlassTheme.isDark(act);
        String url = TvWebRemoteServer.localUrl(act);

        android.app.Dialog dlg = new android.app.Dialog(act, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(GlassTheme.modalBackdropColor(act)));
            dlg.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }

        FrameLayout outer = new FrameLayout(act);
        outer.setClipChildren(false);
        outer.setClipToPadding(false);
        outer.setOnClickListener(v -> dlg.dismiss());

        LinearLayout card = new LinearLayout(act);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setClickable(true);
        card.setClipChildren(false);
        card.setClipToPadding(false);
        card.setPadding(Math.round(26 * d), Math.round(20 * d), Math.round(26 * d), Math.round(18 * d));
        card.setBackground(GlassTheme.modalPanelDrawable(act, 24f * d));

        android.graphics.Typeface tfBold = null;
        try {
            android.graphics.Typeface base = act.getResources().getFont(R.font.google_sans_flex);
            tfBold = Build.VERSION.SDK_INT >= 28 ? android.graphics.Typeface.create(base, 700, false) : base;
        } catch (Throwable ignored) {
            tfBold = android.graphics.Typeface.DEFAULT_BOLD;
        }

        TextView kicker = new TextView(act);
        kicker.setGravity(Gravity.CENTER_HORIZONTAL);
        kicker.setText(LauncherLocale.pick(act, "REMOTE WEB HP · WI-FI LOKAL", "PHONE WEB REMOTE · LOCAL WI-FI"));
        kicker.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        kicker.setLetterSpacing(0.15f);
        kicker.setTextColor(0xFF7DD3FC);
        kicker.setTypeface(tfBold);
        card.addView(kicker, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView hdr = new TextView(act);
        hdr.setGravity(Gravity.CENTER_HORIZONTAL);
        hdr.setText(LauncherLocale.pick(act, "QR Code · Smart Remote TV", "QR Code · Smart TV Remote"));
        hdr.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18.5f);
        hdr.setTextColor(Color.WHITE);
        hdr.setTypeface(tfBold);
        hdr.setPadding(0, Math.round(3 * d), 0, Math.round(12 * d));
        card.addView(hdr, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Pure white quiet-zone container so every phone camera scans the QR instantly
        FrameLayout qrFrame = new FrameLayout(act);
        GradientDrawable qrBg = new GradientDrawable();
        qrBg.setColor(Color.WHITE);
        qrBg.setCornerRadius(16f * d);
        qrBg.setStroke(Math.round(1.5f * d), 0x44FFFFFF);
        qrFrame.setBackground(qrBg);
        int qPad = Math.round(8 * d);
        qrFrame.setPadding(qPad, qPad, qPad, qPad);

        ImageView qrImg = new ImageView(act);
        int qrPx = Math.round(170 * d);
        qrImg.setScaleType(ImageView.ScaleType.FIT_CENTER);
        qrImg.setImageBitmap(QrCode.renderBitmap(url, qrPx));
        qrFrame.addView(qrImg, new FrameLayout.LayoutParams(qrPx, qrPx, Gravity.CENTER));
        LinearLayout.LayoutParams qflp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qflp.bottomMargin = Math.round(12 * d);
        card.addView(qrFrame, qflp);

        TextView urlPill = new TextView(act);
        urlPill.setGravity(Gravity.CENTER);
        urlPill.setTextColor(0xFFBAE6FD);
        urlPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        urlPill.setTypeface(tfBold);
        urlPill.setText(url);
        urlPill.setPadding(Math.round(16 * d), Math.round(6 * d), Math.round(16 * d), Math.round(6 * d));
        GradientDrawable urlBg = new GradientDrawable();
        urlBg.setCornerRadius(99f * d);
        urlBg.setColor(GlassTheme.idleRowFill(act));
        urlBg.setStroke(Math.round(d), GlassTheme.idleRowStroke(act));
        urlPill.setBackground(urlBg);
        card.addView(urlPill, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView sub = new TextView(act);
        sub.setGravity(Gravity.CENTER);
        sub.setTextColor(0xE6FFFFFF);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f);
        sub.setPadding(0, Math.round(9 * d), 0, Math.round(14 * d));
        sub.setText(LauncherLocale.pick(act,
                "Scan QR dengan kamera HP di Wi-Fi yang sama untuk membuka Smart Remote TV",
                "Scan this QR with your phone on the same Wi-Fi to open Smart Remote TV"));
        card.addView(sub, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView btnClose = new TextView(act);
        btnClose.setText(LauncherLocale.pick(act, "Tutup", "Close"));
        btnClose.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        btnClose.setTypeface(tfBold);
        btnClose.setGravity(Gravity.CENTER);
        btnClose.setFocusable(true);
        btnClose.setClickable(true);
        btnClose.setPadding(Math.round(34 * d), Math.round(9 * d), Math.round(34 * d), Math.round(9 * d));
        Runnable styleClose = () -> {
            boolean f = btnClose.isFocused();
            btnClose.setBackground(GlassTheme.hubPillDrawable(act, f));
            btnClose.setTextColor(f ? 0xFF0A0D14 : Color.WHITE);
        };
        styleClose.run();
        btnClose.setOnFocusChangeListener((v, f) -> {
            styleClose.run();
            v.animate().scaleX(f ? 1.05f : 1f).scaleY(f ? 1.05f : 1f).setDuration(100).start();
        });
        btnClose.setOnClickListener(v -> dlg.dismiss());
        card.addView(btnClose, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        GlassTheme.enhanceLightReadability(card);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                Math.round(450 * d), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        outer.addView(card, clp);

        dlg.setContentView(outer);
        dlg.setOnKeyListener((di, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_BACK && event.getAction() == KeyEvent.ACTION_UP) {
                dlg.dismiss();
                return true;
            }
            return false;
        });
        if (onDismiss != null) {
            dlg.setOnDismissListener(di -> onDismiss.run());
        }
        dlg.show();
        btnClose.post(btnClose::requestFocus);
        return dlg;
    }

    private void showChannelEpgGuide(TvChannels.Program program) {
        if (tvChannels == null || program == null) return;
        String chName = program.title == null ? "" : program.title.trim();
        List<LiveEpg.ShowSlot> slots = tvChannels.liveEpg().upcomingShows(chName, 7);
        if (slots.isEmpty()) {
            Toast.makeText(this, "Jadwal EPG untuk " + chName + " belum tersedia", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] labels = new String[slots.size()];
        for (int i = 0; i < slots.size(); i++) {
            LiveEpg.ShowSlot s = slots.get(i);
            labels[i] = (s.isLive ? "🔴 LIVE " : "🔔 ") + s.timeLabel + "  ·  " + s.title;
        }
        new android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Jadwal Acara · " + chName)
                .setItems(labels, (d, which) -> {
                    LiveEpg.ShowSlot chosen = slots.get(which);
                    if (chosen.isLive) {
                        TvChannels.openProgram(this, program);
                    } else {
                        String phrase = chosen.timeLabel + " " + chosen.title + " di " + chName;
                        ShowReminders.Item added = ShowReminders.addFromText(this, phrase);
                        if (added != null) {
                            Toast.makeText(this,
                                    "🔔 Pengingat disetel: " + added.timeLabel + " · " + added.title + " di " + chName,
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                })
                .setNegativeButton("Tutup", null)
                .show();
    }

    private void launchPackage(String pkg) {
        try {
            Intent i = getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
            if (i == null) i = getPackageManager().getLaunchIntentForPackage(pkg);
            if (i != null) {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                return;
            }
        } catch (Throwable ignored) {
        }
        Toast.makeText(this, "Aplikasi belum terpasang", Toast.LENGTH_SHORT).show();
    }

    private void previewPrayerOverlay() {
        try {
            String name = "Asr";
            String time = "15:48";
            String place = "Pematangsiantar";
            if (prayerHome != null && prayerHome.data() != null) {
                PrayerHome.Data d = prayerHome.data();
                if (d.place != null && !d.place.isEmpty()) place = d.place;
                String[] keys = {"Fajr", "Sunrise", "Dhuhr", "Asr", "Maghrib", "Isha"};
                int[] five = {0, 2, 3, 4, 5};
                java.util.Calendar cal = java.util.Calendar.getInstance();
                int nowMin = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE);
                int pick = 0;
                for (int idx : five) {
                    if (d.minutes != null && idx < d.minutes.length && d.minutes[idx] > nowMin) {
                        pick = idx;
                        break;
                    }
                }
                name = keys[pick];
                if (d.times != null && pick < d.times.length && d.times[pick] != null) time = d.times[pick];
            }
            Intent i = new Intent();
            i.setClassName("com.majnioui.tv.prayer", "com.majnioui.tv.prayer.MainActivity");
            i.putExtra("preview_popup", true);
            i.putExtra("prayer_name", name);
            i.putExtra("prayer_time", time);
            i.putExtra("place", place);
            i.putExtra("duration_seconds", PopupDurations.prayerSec(this));
            i.putExtra("dark_mode", GlassTheme.isDark(this));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable t) {
            Toast.makeText(this, "Gagal menampilkan popup sholat", Toast.LENGTH_SHORT).show();
        }
    }

    private static final String SPARKLE_PREVIEW_INPUT = "se.hedekonsult.sparkle/.PreviewChannelInputService";

    private void applyPreviewVeilStyle() {
        if (livePreviewVeil != null) {
            if (livePreviewGradientVeil) {
                livePreviewVeil.setBackgroundResource(R.drawable.bg_preview_gradient);
            } else {
                livePreviewVeil.setBackgroundColor(0x2B05070B);
            }
            livePreviewVeil.setVisibility(View.VISIBLE);
        }
        View scrimView = findViewById(R.id.heroScrim);
        if (scrimView != null) {
            scrimView.animate().alpha(livePreviewGradientVeil ? 0.42f : 0.22f).setDuration(200).start();
        }
    }

    private void scheduleSparklePreview(TvChannels.Program program, boolean withAudio) {
        if (livePreview == null || program == null || stopped) return;
        final float targetVol = withAudio ? 1.0f : 0.0f;
        final boolean useGradient = !withAudio;
        String rawUri = (program.previewVideoUri != null && !program.previewVideoUri.isEmpty())
                ? program.previewVideoUri
                : android.media.tv.TvContract.buildPreviewProgramUri(program.id).toString();
        if (livePreviewActive && rawUri.equals(livePreviewKey)) {
            livePreviewVolume = targetVol;
            livePreviewGradientVeil = useGradient;
            applyPreviewVeilStyle();
            try {
                livePreview.setStreamVolume(targetVol);
            } catch (Throwable ignored) {
            }
            return;
        }
        if (livePreviewTask != null) handler.removeCallbacks(livePreviewTask);
        livePreviewTask = () -> {
            if (stopped || livePreview == null) return;
            try {
                boolean switching = livePreviewActive && !rawUri.equals(livePreviewKey);
                livePreviewKey = rawUri;
                livePreviewVolume = targetVol;
                livePreviewGradientVeil = useGradient;
                livePreviewActive = true;
                if (wallpaperPlayer != null) wallpaperPlayer.setCustomWallpaperHidden(true);
                root.setBackgroundColor(0x00000000);
                livePreview.setVisibility(View.VISIBLE);
                applyPreviewVeilStyle();
                if (switching) {
                    livePreview.reset();
                }
                livePreview.setStreamVolume(targetVol);
                android.net.Uri uri = android.net.Uri.parse(rawUri);
                android.util.Log.i("TvHomePreview", "Tuning Sparkle preview (" + program.title + ", vol=" + targetVol + ", grad=" + useGradient + "): " + rawUri);
                livePreview.tune(SPARKLE_PREVIEW_INPUT, uri);
            } catch (Throwable t) {
                android.util.Log.w("TvHomePreview", "Sparkle preview tune error: " + t.getMessage());
                stopSparklePreview();
            }
        };
        handler.postDelayed(livePreviewTask, 300L);
    }

    private void stopSparklePreview() {
        wakeSparkleShelfAndScheduleDim(false);
        if (livePreviewTask != null) {
            handler.removeCallbacks(livePreviewTask);
            livePreviewTask = null;
        }
        if (!livePreviewActive) return;
        livePreviewActive = false;
        livePreviewKey = "";
        try {
            if (livePreview != null) {
                livePreview.reset();
                livePreview.setVisibility(View.GONE);
            }
        } catch (Throwable ignored) {
        }
        if (livePreviewVeil != null) livePreviewVeil.setVisibility(View.GONE);
        if (wallpaperPlayer != null) wallpaperPlayer.setCustomWallpaperHidden(false);
        View scrimView = findViewById(R.id.heroScrim);
        if (scrimView != null) scrimView.animate().alpha(1f).setDuration(180).start();
        if (root != null) root.setBackgroundColor(0xFF000000);
        if (pendingSparklePinned != null) {
            handler.post(this::applyPendingSparkleShelf);
        }
    }

    private boolean focusWidgetById(int id) {
        if (id == R.id.nowPlayingCard && nowPlayingCard != null && nowPlayingCard.getVisibility() == View.VISIBLE) {
            hideGlass();
            View[] btns = nowPlaying.controlButtons();
            View target = (btns != null && lastNowPlayingBtnIdx >= 0 && lastNowPlayingBtnIdx < btns.length
                    && btns[lastNowPlayingBtnIdx] != null && btns[lastNowPlayingBtnIdx].getVisibility() == View.VISIBLE)
                    ? btns[lastNowPlayingBtnIdx] : nowPlaying.preferredFocusTarget();
            return target != null && target.requestFocus();
        }
        if (id == R.id.prayerPanel && prayerPanel != null && prayerPanel.getVisibility() == View.VISIBLE) {
            hideGlass();
            return prayerPanel.requestFocus();
        }
        if (id == R.id.racePanel && racePanel != null && racePanel.getVisibility() == View.VISIBLE) {
            hideGlass();
            return racePanel.requestFocus();
        }
        if (id == R.id.moviePanel && moviePanel != null && moviePanel.getVisibility() == View.VISIBLE) {
            hideGlass();
            return moviePanel.requestFocus();
        }
        if (id == R.id.monitorPanel && monitorPanel != null && monitorPanel.getVisibility() == View.VISIBLE) {
            hideGlass();
            return monitorPanel.requestFocus();
        }
        return false;
    }

    private boolean isDescendantOf(View child, View ancestor) {
        if (child == null || ancestor == null) return false;
        android.view.ViewParent p = child.getParent();
        while (p instanceof View) {
            if (p == ancestor) return true;
            p = p.getParent();
        }
        return false;
    }

    private boolean focusLastTopHeader(View fallback) {
        if (lastTopHeaderFocus != null && lastTopHeaderFocus.isAttachedToWindow()
                && lastTopHeaderFocus.getVisibility() == View.VISIBLE
                && lastTopHeaderFocus.isFocusable()
                && lastTopHeaderFocus.requestFocus()) {
            return true;
        }
        if (fallback != null && fallback.getVisibility() == View.VISIBLE
                && fallback.isFocusable() && fallback.requestFocus()) {
            return true;
        }
        View firstTop = firstTopButton();
        if (firstTop != null && firstTop.requestFocus()) return true;
        if (weatherHeader != null && weatherHeader.getVisibility() == View.VISIBLE && weatherHeader.requestFocus()) return true;
        return calendarHeader != null && calendarHeader.getVisibility() == View.VISIBLE && calendarHeader.requestFocus();
    }

    private boolean focusLastWidget() {
        if (lastFocusedWidgetId != View.NO_ID && focusWidgetById(lastFocusedWidgetId)) {
            return true;
        }
        if (focusWidgetById(R.id.nowPlayingCard)) return true;
        if (focusWidgetById(R.id.prayerPanel)) return true;
        if (focusWidgetById(R.id.racePanel)) return true;
        if (focusWidgetById(R.id.moviePanel)) return true;
        return focusWidgetById(R.id.monitorPanel);
    }

    private int findRowAdapterPosition(View card) {
        if (card == null) return RecyclerView.NO_POSITION;
        View cur = card;
        while (cur != null) {
            android.view.ViewParent p = cur.getParent();
            if (p instanceof RecyclerView) {
                return ((RecyclerView) p).getChildAdapterPosition(cur);
            }
            cur = p instanceof View ? (View) p : null;
        }
        return RecyclerView.NO_POSITION;
    }

    private boolean focusListItemAt(RecyclerView list, int pos) {
        if (list == null) return false;
        RecyclerView.ViewHolder vh = list.findViewHolderForAdapterPosition(pos);
        if (vh != null) {
            View card = vh.itemView.findViewById(R.id.programCard);
            if (card != null && card.requestFocus()) return true;
        }
        return false;
    }

    private void focusSparkleShelf() {
        if (sparkleShelf == null || sparkleShelf.getVisibility() != View.VISIBLE || sparkleShelfAdapter == null) return;
        int count = sparkleShelfAdapter.getItemCount();
        if (count <= 0) return;
        final int targetPos = Math.max(0, Math.min(lastSparklePos, count - 1));
        if (focusListItemAt(sparkleShelfList, targetPos)) return;
        sparkleShelfList.scrollToPosition(targetPos);
        sparkleShelfList.post(() -> {
            if (focusListItemAt(sparkleShelfList, targetPos)) return;
            sparkleShelfList.postOnAnimation(() -> {
                if (!focusListItemAt(sparkleShelfList, targetPos)) {
                    View first = sparkleShelfList.getChildCount() > 0 ? sparkleShelfList.getChildAt(0) : null;
                    if (first != null) {
                        View card = first.findViewById(R.id.programCard);
                        if (card != null) card.requestFocus();
                    }
                }
            });
        });
    }

    private final TvChannels.RowNavListener channelNavListener = new TvChannels.RowNavListener() {
        @Override
        public void onProgramLongClick(int channelIndex, TvChannels.Program program) {
            if (channelIndex == -1 && program != null) {
                showChannelEpgGuide(program);
            }
        }

        @Override
        public void onProgramFocused(int channelIndex, View card) {
            if (card != null && card.getWidth() > 0) {
                activeChannelCard = card;
                activeChannelIndex = channelIndex;
                int rowPos = findRowAdapterPosition(card);
                if (rowPos >= 0) {
                    if (channelIndex == -1) lastSparklePos = rowPos;
                    else {
                        lastPreviewChannelIdx = channelIndex;
                        lastChannelPosByIndex.put(channelIndex, rowPos);
                    }
                }
                showChannelGlowOn(channelIndex, card);
                // Re-sync after horizontal safe-edge auto-scroll settles (cancel stale callback first!)
                handler.removeCallbacks(channelGlowResync);
                handler.postDelayed(channelGlowResync, 140L);
            } else {
                hideGlass();
            }
            if (channelIndex == -1 && card != null) {
                wakeSparkleShelfAndScheduleDim(true);
                Object tag = card.getTag(R.id.programCard);
                if (tag instanceof TvChannels.Program) {
                    scheduleSparklePreview((TvChannels.Program) tag, true);
                    return;
                }
            }
            stopSparklePreview();
        }

        @Override
        public void onProgramRowScrolled(RecyclerView list, int dx, int dy) {
            if (activeChannelCard != null) syncChannelGlowNow();
        }

        @Override
        public boolean onChannelVerticalKey(int channelIndex, int keyCode) {
            if (channelIndex == -2) {
                // Pinned "Lanjutkan Menonton" (Watch Next) row directly below the Dock:
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    int dockMax = Math.max(0, adapter.dockFilled() - 1);
                    focusTile(Math.max(0, Math.min(lastDockSlot, dockMax)));
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (adapter.appCount() > COLUMNS) {
                        int target = (lastGridAppSlot >= COLUMNS && lastGridAppSlot < adapter.appCount())
                                ? lastGridAppSlot : COLUMNS;
                        focusTile(target);
                    } else if (adapter.isLibraryAt(adapter.libraryPosition())) {
                        focusLibrary();
                    } else if (adapter.channelCount() > 0) {
                        focusChannelRow(0);
                    }
                    return true;
                }
                return false;
            }
            if (channelIndex == -1) {
                // Sparkle TV Recent Channels shelf ABOVE the dock:
                // UP -> Last Widget (when visible) else top bar, DOWN -> Last Dock slot!
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    if (!focusLastWidget()) {
                        focusLastTopHeader(null);
                    }
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    int dockMax = Math.max(0, adapter.dockFilled() - 1);
                    focusTile(Math.max(0, Math.min(lastDockSlot, dockMax)));
                    return true;
                }
                return false;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                if (channelIndex == 0) {
                    if (adapter.isLibraryAt(adapter.libraryPosition())) {
                        focusLibrary();
                    } else if (adapter.appCount() > 0) {
                        if (lastGridAppSlot >= 0 && lastGridAppSlot < adapter.appCount()) {
                            focusTile(lastGridAppSlot);
                        } else {
                            int lastRow = ((adapter.appCount() - 1) / COLUMNS) * COLUMNS;
                            focusTile(Math.min(lastRow + lastFocused % COLUMNS, adapter.appCount() - 1));
                        }
                    }
                    return true;
                }
                focusChannelRow(channelIndex - 1);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (channelIndex + 1 < adapter.channelCount()) {
                    focusChannelRow(channelIndex + 1);
                }
                return true;
            }
            return false;
        }
    };

    private void focusPinnedChannel() {
        if (!adapter.hasPinnedChannel()) return;
        focusChannelAdapterPos(adapter.pinnedChannelPosition(), -2);
    }

    private void focusChannelRow(int channelIndex) {
        if (channelIndex < 0 || channelIndex >= adapter.channelCount()) return;
        focusChannelAdapterPos(adapter.firstChannelPosition() + channelIndex, channelIndex);
    }

    private boolean focusChannelRowHolder(RecyclerView.ViewHolder vh, int channelIndex) {
        if (!(vh instanceof TvChannels.RowHolder)) return false;
        RecyclerView hList = ((TvChannels.RowHolder) vh).list;
        RecyclerView.Adapter<?> rowAdapter = hList.getAdapter();
        int count = rowAdapter != null ? rowAdapter.getItemCount() : 0;
        int saved = lastChannelPosByIndex.get(channelIndex, -1);
        if (saved >= 0 && count > 0) {
            final int targetPos = Math.min(saved, count - 1);
            if (focusListItemAt(hList, targetPos)) return true;
            hList.scrollToPosition(targetPos);
            hList.post(() -> focusListItemAt(hList, targetPos));
            return true;
        }
        int n = hList.getChildCount();
        View target = null;
        int minLeft = -Math.round(8 * density);
        for (int i = 0; i < n; i++) {
            View child = hList.getChildAt(i);
            if (child.getLeft() >= minLeft) {
                target = child;
                break;
            }
        }
        if (target == null && n > 0) target = hList.getChildAt(0);
        if (target != null) {
            View card = target.findViewById(R.id.programCard);
            if (card != null) {
                card.requestFocus();
                return true;
            }
        }
        return false;
    }

    private void focusChannelAdapterPos(int adapterPos, int channelIndex) {
        long now = SystemClock.uptimeMillis();
        boolean rapid = (now - lastChannelNavMs) < 230L;
        lastChannelNavMs = now;
        cancelPendingFocusScroll();
        RecyclerView.ViewHolder vh = grid.findViewHolderForAdapterPosition(adapterPos);
        if (vh instanceof TvChannels.RowHolder) {
            if (focusChannelRowHolder(vh, channelIndex)) return;
            ((TvChannels.RowHolder) vh).list.post(() -> focusChannelRowHolder(grid.findViewHolderForAdapterPosition(adapterPos), channelIndex));
            return;
        }
        if (rapid || !animations || reducedMotion) {
            grid.scrollToPosition(adapterPos);
            grid.post(() -> {
                updateTopShelvesForScroll(grid);
                focusChannelRowHolder(grid.findViewHolderForAdapterPosition(adapterPos), channelIndex);
            });
            return;
        }
        pendingFocusScroll = new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                RecyclerView.ViewHolder h = rv.findViewHolderForAdapterPosition(adapterPos);
                if (h instanceof TvChannels.RowHolder && focusChannelRowHolder(h, channelIndex)) {
                    rv.removeOnScrollListener(this);
                    if (pendingFocusScroll == this) pendingFocusScroll = null;
                }
            }

            @Override
            public void onScrollStateChanged(@NonNull RecyclerView rv, int newState) {
                if (newState != RecyclerView.SCROLL_STATE_IDLE) return;
                rv.removeOnScrollListener(this);
                if (pendingFocusScroll != this) return;
                pendingFocusScroll = null;
                RecyclerView.ViewHolder h = rv.findViewHolderForAdapterPosition(adapterPos);
                if (!focusChannelRowHolder(h, channelIndex) && h instanceof TvChannels.RowHolder) {
                    ((TvChannels.RowHolder) h).list.post(() -> focusChannelRowHolder(rv.findViewHolderForAdapterPosition(adapterPos), channelIndex));
                }
            }
        };
        grid.addOnScrollListener(pendingFocusScroll);
        grid.smoothScrollToPosition(adapterPos);
    }

    @Override public void onLibraryDown() {
        if (adapter.channelCount() > 0) focusChannelRow(0);
    }

    @Override public void onLibraryUp() {
        if (adapter.appCount() == 0) { firstTopButton().requestFocus(); return; }
        int lastRow = ((adapter.appCount() - 1) / COLUMNS) * COLUMNS;
        focusTile(Math.min(lastRow + lastFocused % COLUMNS, adapter.appCount() - 1));
    }

    private void focusLibrary() {
        cancelPendingFocusScroll();
        int position = adapter.libraryPosition();
        if (!adapter.isLibraryAt(position)) return;
        RecyclerView.ViewHolder holder = grid.findViewHolderForAdapterPosition(position);
        if (holder != null) {
            View button = holder.itemView.findViewById(R.id.btnLibrary);
            Rect visible = new Rect();
            if (button.getGlobalVisibleRect(visible) && visible.height() >= button.getHeight()) {
                if (button.requestFocus()) libraryFocusPending = false;
                return;
            }
        }
        if (!animations) {
            grid.scrollToPosition(position);
            grid.post(() -> {
                if (appLibrary != null || !hasWindowFocus()) return;
                int libPos = adapter.libraryPosition();
                RecyclerView.ViewHolder footer = grid.findViewHolderForAdapterPosition(libPos);
                if (footer != null && adapter.isLibraryAt(libPos)
                        && footer.itemView.findViewById(R.id.btnLibrary).requestFocus()) libraryFocusPending = false;
            });
            return;
        }
        pendingFocusScroll = new RecyclerView.OnScrollListener() {
            @Override public void onScrollStateChanged(@NonNull RecyclerView rv, int state) {
                if (state != RecyclerView.SCROLL_STATE_IDLE) return;
                rv.removeOnScrollListener(this);
                if (pendingFocusScroll != this) return;
                pendingFocusScroll = null;
                RecyclerView.ViewHolder footer = rv.findViewHolderForAdapterPosition(position);
                if (footer != null && footer.itemView.findViewById(R.id.btnLibrary).requestFocus())
                    libraryFocusPending = false;
            }
        };
        grid.addOnScrollListener(pendingFocusScroll);
        grid.smoothScrollToPosition(position);
    }

    private void cancelPendingFocusScroll() {
        if (pendingFocusScroll != null) {
            grid.removeOnScrollListener(pendingFocusScroll);
            pendingFocusScroll = null;
        }
        if (grid != null) grid.stopScroll();
    }

    private void focusTile(int position) {
        libraryFocusPending = false;
        cancelPendingFocusScroll();
        if (adapter.appCount() == 0) {
            if (adapter.isLibraryAt(0)) focusLibrary();
            else firstTopButton().requestFocus();
            return;
        }
        final int pos = adapter.focusablePosition(Math.max(0, Math.min(position, adapter.appCount() - 1)));
        final int adapterPos = adapter.adapterPosOfApp(pos);
        RecyclerView.ViewHolder vh = grid.findViewHolderForAdapterPosition(adapterPos);
        if (vh != null) {
            View card = vh.itemView.findViewById(R.id.card);
            // Already focused (e.g. back from an app): no focus change fires, so restore the glass by hand.
            if (card.isFocused()) onTileFocused(pos, card);
            else card.requestFocus();
            return;
        }
        // Not laid out yet: scroll there, then focus once the scroll settles.
        if (!animations) {
            grid.scrollToPosition(adapterPos);
            grid.post(() -> {
                RecyclerView.ViewHolder h = grid.findViewHolderForAdapterPosition(adapterPos);
                if (h != null) h.itemView.findViewById(R.id.card).requestFocus();
            });
            return;
        }
        pendingFocusScroll = new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView rv, int newState) {
                if (newState != RecyclerView.SCROLL_STATE_IDLE) return;
                rv.removeOnScrollListener(this);
                if (pendingFocusScroll != this) return;
                pendingFocusScroll = null;
                RecyclerView.ViewHolder h = rv.findViewHolderForAdapterPosition(adapterPos);
                View target = h != null ? h.itemView.findViewById(R.id.card) : rv.getChildAt(0);
                if (target != null) target.requestFocus();
            }
        };
        grid.addOnScrollListener(pendingFocusScroll);
        grid.smoothScrollToPosition(adapterPos);
    }

    // ---- top bar ---------------------------------------------------------------------------------

    /** Some TVs (Coocaa OS) set the network time without ACTION_TIME_CHANGED, so keep checking until it is valid. */
    private final Runnable clockCheck = this::updateClockVisibility;

    private void updateClockVisibility() {
        boolean valid = System.currentTimeMillis() >= TIME_VALID_AFTER_MS;
        clockBlock.setVisibility(valid ? View.VISIBLE : View.INVISIBLE);
        handler.removeCallbacks(clockCheck);
        if (valid) {
            updateGreeting();
        } else {
            handler.postDelayed(clockCheck, 1_000L);
        }
    }

    private void updateGreeting() {
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        int res;
        // Locale-specific day parts (app language on Android 13+).
        // Indonesian: Pagi 00-10, Siang 10-15, Sore 15-18, Malam 18-24.
        // Spain (es-ES) and Catalan: "Buenas tardes" into the evening; "Buenas noches" from 21.
        // Latin American Spanish (es-MX, es-AR, …) keeps the default hours: evening strings are also
        // «Buenas noches», and there «Buenas noches» from ~17 matches local use better than Spain's 21.
        Locale locale = getResources().getConfiguration().getLocales().get(0);
        String lang = locale.getLanguage();
        String country = locale.getCountry();
        if ("in".equals(lang) || "id".equals(lang)) {
            if (hour < 10) res = R.string.good_morning;
            else if (hour < 15) res = R.string.good_afternoon;
            else if (hour < 18) res = R.string.good_evening;
            else res = R.string.good_night;
        } else if (("es".equals(lang) && "ES".equals(country)) || "ca".equals(lang)) {
            if (hour < 6) res = R.string.good_night;
            else if (hour < 12) res = R.string.good_morning;
            else if (hour < 21) res = R.string.good_afternoon;
            else res = R.string.good_night;
        } else if ("da".equals(lang)) {
            // Danish day parts: "Godmorgen" until 11, then "God formiddag" to noon.
            if (hour < 5) res = R.string.good_night;
            else if (hour < 11) res = R.string.good_morning;
            else if (hour < 12) res = R.string.good_forenoon;
            else if (hour < 18) res = R.string.good_afternoon;
            else if (hour < 22) res = R.string.good_evening;
            else res = R.string.good_night;
        } else {
            if (hour < 5) res = R.string.good_night;
            else if (hour < 12) res = R.string.good_morning;
            else if (hour < 17) res = R.string.good_afternoon;
            else if (hour < 22) res = R.string.good_evening;
            else res = R.string.good_night;
        }
        String festiveGreeting = festive ? festival.greetingText(getResources()) : "";
        if (!festiveGreeting.isEmpty()) {
            greeting.setText(festiveGreeting);
            greeting.setTextColor(liftTowardsWhite(festival.accentColor(), 0.25f));
        } else {
            greeting.setText(greetingName.isEmpty() ? getString(res)
                    : getString(R.string.greeting_with_name, getString(res), greetingName));
            greeting.setTextColor(greetingColor);
        }
        if (shamsi) shamsiDate.setText(Shamsi.today(getResources()));
        if (lunar) lunarDate.setText(PrayerHome.hijriToday(prayerHome != null ? prayerHome.data() : null));
    }

    private static void collectFocusableButtons(ViewGroup group, List<View> out) {
        if (group == null || group.getVisibility() != View.VISIBLE) return;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child == null || child.getVisibility() != View.VISIBLE) continue;
            if (child.isFocusable() && child.isClickable()) {
                out.add(child);
            } else if (child instanceof ViewGroup) {
                collectFocusableButtons((ViewGroup) child, out);
            }
        }
    }

    private void setPillExpanded(TextView tv, boolean expanded, CharSequence label) {
        if (tv == null) return;
        ViewGroup.LayoutParams lp = tv.getLayoutParams();
        if (expanded && label != null && label.length() > 0) {
            lp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
            tv.setLayoutParams(lp);
            tv.setGravity(Gravity.CENTER_VERTICAL);
            tv.setPaddingRelative(Math.round(14 * density), 0, Math.round(18 * density), 0);
            tv.setCompoundDrawablePadding(Math.round(8 * density));
            tv.setText(label);
        } else {
            int pillW = Math.round(42 * density);
            lp.width = pillW;
            tv.setLayoutParams(lp);
            android.graphics.drawable.Drawable[] ds = tv.getCompoundDrawablesRelative();
            int iconW = (ds != null && ds[0] != null && ds[0].getIntrinsicWidth() > 0)
                    ? ds[0].getIntrinsicWidth()
                    : Math.round(18 * density);
            int pad = Math.max(0, (pillW - iconW) / 2);
            tv.setGravity(Gravity.CENTER);
            tv.setPaddingRelative(pad, 0, pad, 0);
            tv.setCompoundDrawablePadding(0);
            tv.setText("");
        }
    }

    void triggerAssistantVoiceFromRemote() {
        triggerAssistantVoiceFromRemote("auto");
    }

    void triggerAssistantVoiceFromRemote(String lang) {
        final String l = lang == null ? "auto" : lang.trim();
        runOnUiThread(() -> launchSpeechSearchFallback(l));
    }

    void runAssistantQueryFromRemote(String query) {
        final String q = query == null ? "" : query.trim();
        if (q.isEmpty()) {
            triggerAssistantVoiceFromRemote();
            return;
        }
        runOnUiThread(() -> routeAssistantQuery(q));
    }

    /**
     * Routes typed/spoken queries from the Web Remote or Phone APK.
     * Katniss's SearchActivityTrampoline strictly rejects non-Google callers ("Untrusted caller: com.gathin.tvhome"),
     * so we resolve channels, apps, Weather, Prayer, Sports, Movies, EPG, YouTube TV, and Google Search directly.
     */
    private void routeAssistantQuery(String query) {
        String low = query.toLowerCase(Locale.ROOT).trim();
        String appQuery = low;
        if (appQuery.startsWith("buka ")) appQuery = appQuery.substring(5).trim();
        else if (appQuery.startsWith("open ")) appQuery = appQuery.substring(5).trim();
        else if (appQuery.startsWith("nonton ")) appQuery = appQuery.substring(7).trim();
        else if (appQuery.startsWith("pindah ke ")) appQuery = appQuery.substring(10).trim();
        else if (appQuery.startsWith("putar ")) appQuery = appQuery.substring(6).trim();

        // 1. Live TV channel auto-tune
        if (!appQuery.isEmpty() && ChannelAutoTuner.isInstantChannelAvailable(this, appQuery)) {
            ChannelAutoTuner.TuneResult r = ChannelAutoTuner.tune(this, appQuery);
            if (r.ok) return;
        }
        // 2. Installed app match
        if (adapter != null && !appQuery.isEmpty()) {
            int n = adapter.appCount();
            for (int i = 0; i < n; i++) {
                String label = adapter.labelAt(i);
                if (label != null && !label.isEmpty()) {
                    String ll = label.toLowerCase(Locale.ROOT);
                    if (ll.equals(appQuery) || (appQuery.length() >= 4 && ll.contains(appQuery))) {
                        String pkg = adapter.packageAt(i);
                        if (pkg != null && !pkg.isEmpty()) {
                            PackageManager pm = getPackageManager();
                            Intent launch = pm.getLeanbackLaunchIntentForPackage(pkg);
                            if (launch == null) launch = pm.getLaunchIntentForPackage(pkg);
                            if (launch != null) { open(launch); return; }
                        }
                    }
                }
            }
        }
        // 3. Built-in TV Hubs (instant native answers matching Google Assistant intents)
        if (low.contains("cuaca") || low.contains("weather") || low.contains("hujan")
                || low.contains("suhu") || low.contains("aqi")) {
            startActivity(new Intent(this, WeatherForecastActivity.class));
            return;
        }
        if (low.contains("sholat") || low.contains("solat") || low.contains("adzan")
                || low.contains("imsak") || low.contains("subuh") || low.contains("dzuhur")
                || low.contains("ashar") || low.contains("maghrib") || low.contains("isya")) {
            startActivity(new Intent(this, PrayerHubActivity.class));
            return;
        }
        if (low.contains("bola") || low.contains("skor") || low.contains("klasemen")
                || low.contains("pertandingan") || low.contains("liga") || low.contains("badminton")) {
            startActivity(new Intent(this, SportsHubActivity.class));
            return;
        }
        if (low.contains("film") || low.contains("movie") || low.contains("series")
                || low.contains("drakor") || low.contains("anime") || low.contains("sinopsis")) {
            startActivity(new Intent(this, MovieHubActivity.class));
            return;
        }
        if (low.contains("jadwal tv") || low.contains("epg") || low.contains("tayangan")) {
            startActivity(new Intent(this, TvGuideActivity.class));
            return;
        }
        // 4. Explicit YouTube / media queries -> YouTube TV
        if (low.contains("youtube") || low.contains("putar ") || low.contains("video ")
                || low.contains("lagu ") || low.contains("musik ")) {
            String yq = low.replace("youtube", "").replace("putar ", "").trim();
            if (yq.isEmpty()) yq = query;
            try {
                Intent yt = new Intent(Intent.ACTION_SEARCH).setPackage("com.google.android.youtube.tv")
                        .putExtra(android.app.SearchManager.QUERY, yq)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(yt);
                return;
            } catch (Throwable ignored) {}
        }
        // 5. General questions -> Google Search in TV Browser (NOT hijacked to YouTube TV!)
        try {
            Intent g = new Intent(Intent.ACTION_VIEW,
                    android.net.Uri.parse("https://www.google.com/search?q=" + android.net.Uri.encode(query)));
            g.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(g);
            return;
        } catch (Throwable ignored) {}
        // Last fallback if no browser installed
        handleSearchQuery(query);
    }

    private void launchAssistant() {
        // 1. Try Android TV Global Google Search with non-null calling package (startActivityForResult without NEW_TASK)
        Intent[] searchIntents = {
                new Intent("android.search.action.GLOBAL_SEARCH")
                        .setPackage("com.google.android.katniss")
                        .putExtra("search_type", 2)
                        .putExtra("android.intent.extra.ASSIST_INPUT_HINT_KEYBOARD", true),
                new Intent(Intent.ACTION_ASSIST)
                        .setPackage("com.google.android.katniss")
                        .putExtra("android.intent.extra.ASSIST_INPUT_HINT_KEYBOARD", true)
        };
        for (Intent intent : searchIntents) {
            try {
                if (intent.resolveActivity(getPackageManager()) != null) {
                    assistLaunchUptimeMs = android.os.SystemClock.uptimeMillis();
                    startActivityForResult(intent, ASSIST_SEARCH_REQUEST);
                    return;
                }
            } catch (Exception ignored) {
            }
        }
        launchSpeechSearchFallback();
    }

    private void launchSpeechSearchFallback() {
        launchSpeechSearchFallback("auto");
    }

    private void launchSpeechSearchFallback(String lang) {
        Intent voice = new Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        voice.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        if (lang != null && !lang.isEmpty() && !"auto".equals(lang)) {
            voice.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, lang);
            voice.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang);
        } else {
            voice.putExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES", new String[]{"id-ID", "en-US"});
        }
        voice.putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Telusuri film, acara TV, aplikasi, dan lainnya");
        try {
            startActivityForResult(voice, VOICE_SEARCH_REQUEST);
            return;
        } catch (Exception ignored) {
        }
        try {
            Intent direct = new Intent().setClassName(
                    "com.google.android.katniss",
                    "com.google.android.apps.tvsearch.voice.voiceinput.VoiceInputActivity");
            startActivityForResult(direct, VOICE_SEARCH_REQUEST);
            return;
        } catch (Exception ignored) {
        }
        Toast.makeText(this, "Google Search tidak tersedia", Toast.LENGTH_SHORT).show();
    }

    private void handleSearchQuery(String query) {
        String qLower = query.toLowerCase(Locale.ROOT).trim();
        String appQuery = qLower;
        if (appQuery.startsWith("buka ")) appQuery = appQuery.substring(5).trim();
        else if (appQuery.startsWith("open ")) appQuery = appQuery.substring(5).trim();
        else if (appQuery.startsWith("nonton ")) appQuery = appQuery.substring(7).trim();
        else if (appQuery.startsWith("pindah ke ")) appQuery = appQuery.substring(10).trim();
        // If query matches a known live TV channel, tune directly!
        if (!appQuery.isEmpty() && ChannelAutoTuner.isInstantChannelAvailable(this, appQuery)) {
            ChannelAutoTuner.TuneResult r = ChannelAutoTuner.tune(this, appQuery);
            if (r.ok) return;
        }
        // If the spoken/typed query matches an installed app name, launch it directly.
        if (adapter != null && !appQuery.isEmpty()) {
            int n = adapter.appCount();
            for (int i = 0; i < n; i++) {
                String label = adapter.labelAt(i);
                if (label != null && !label.isEmpty()) {
                    String ll = label.toLowerCase(Locale.ROOT);
                    if (ll.equals(appQuery) || (appQuery.length() >= 4 && ll.contains(appQuery))) {
                        String pkg = adapter.packageAt(i);
                        if (pkg != null && !pkg.isEmpty()) {
                            PackageManager pm = getPackageManager();
                            Intent launch = pm.getLeanbackLaunchIntentForPackage(pkg);
                            if (launch == null) launch = pm.getLaunchIntentForPackage(pkg);
                            if (launch != null) {
                                open(launch);
                                return;
                            }
                        }
                    }
                }
            }
        }
        // Otherwise search directly in YouTube TV, falling back to browser Google Search.
        try {
            Intent yt = new Intent(Intent.ACTION_SEARCH);
            yt.setPackage("com.google.android.youtube.tv");
            yt.putExtra(android.app.SearchManager.QUERY, query);
            yt.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(yt);
            return;
        } catch (Exception ignored) {
        }
        try {
            Intent web = new Intent(Intent.ACTION_VIEW,
                    android.net.Uri.parse("https://www.youtube.com/results?search_query=" + android.net.Uri.encode(query)));
            web.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(web);
        } catch (Exception ignored) {
            try {
                Intent g = new Intent(Intent.ACTION_VIEW,
                        android.net.Uri.parse("https://www.google.com/search?q=" + android.net.Uri.encode(query)));
                g.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(g);
            } catch (Exception ignored2) {
            }
        }
    }

    private void openBluetoothSettings() {
        Intent[] intents = new Intent[]{
                new Intent("com.google.android.intent.action.CONNECT_INPUT").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                new Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                systemIntent(Settings.ACTION_SETTINGS)
        };
        for (Intent intent : intents) {
            try {
                startActivity(intent);
                return;
            } catch (Exception ignored) {
            }
        }
    }

    private void openStorageSettings() {
        Intent[] intents = new Intent[]{
                new Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                new Intent(Settings.ACTION_MEMORY_CARD_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                systemIntent(Settings.ACTION_SETTINGS)
        };
        for (Intent intent : intents) {
            try {
                startActivity(intent);
                return;
            } catch (Exception ignored) {
            }
        }
    }

    private void startScreensaver() {
        Intent dream = new Intent(Intent.ACTION_MAIN)
                .setClassName("com.android.systemui", "com.android.systemui.Somnambulator");
        try {
            startActivity(dream);
        } catch (Exception e) {
            try {
                startActivity(new Intent("com.google.android.pano.action.SLEEP"));
            } catch (Exception e2) {
                startActivity(new Intent(this, ClockActivity.class));
            }
        }
    }

    private static int sampleTopRightRgb(Bitmap bmp) {
        if (bmp == null || bmp.isRecycled()) return 0;
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        if (w <= 0 || h <= 0) return 0;
        int x0 = (int) (w * 0.65f);
        int y1 = Math.max(1, (int) (h * 0.40f));
        int stepX = Math.max(1, (w - x0) / 5);
        int stepY = Math.max(1, y1 / 4);
        long r = 0, g = 0, b = 0;
        int n = 0;
        for (int y = 0; y < y1; y += stepY) {
            for (int x = x0; x < w; x += stepX) {
                int p = bmp.getPixel(x, y);
                r += Color.red(p);
                g += Color.green(p);
                b += Color.blue(p);
                n++;
            }
        }
        return n == 0 ? 0 : Color.rgb((int) (r / n), (int) (g / n), (int) (b / n));
    }

    private static float srgbToLinear(float c) {
        return c <= 0.04045f ? c / 12.92f : (float) Math.pow((c + 0.055f) / 1.055f, 2.4);
    }

    private static float relativeLuminance(int r, int g, int b) {
        return 0.2126f * srgbToLinear(r / 255f)
                + 0.7152f * srgbToLinear(g / 255f)
                + 0.0722f * srgbToLinear(b / 255f);
    }

    private void updateRightContrast(int color) {
        // Estimate the actual composited top-right background RGB behind pills/weather/prayer:
        // base black -> heroArt (heroArtAlpha) -> ambient radial glow (~0.60) -> top-right scrim veil (~0.36).
        float r = 0f, g = 0f, b = 0f;
        if (cinematic && color != 0 && heroArtAlpha > 0f && heroArtRightRgb != 0) {
            r = Color.red(heroArtRightRgb) * heroArtAlpha;
            g = Color.green(heroArtRightRgb) * heroArtAlpha;
            b = Color.blue(heroArtRightRgb) * heroArtAlpha;
        }
        if (cinematic && ambientGlow && color != 0) {
            float a = 0.60f;
            r = Color.red(color) * a + r * (1f - a);
            g = Color.green(color) * a + g * (1f - a);
            b = Color.blue(color) * a + b * (1f - a);
        }
        if (cinematic) {
            float s = 0.36f;
            r = 6f * s + r * (1f - s);
            g = 4f * s + g * (1f - s);
            b = 6f * s + b * (1f - s);
        }
        int bgR = Math.min(255, Math.max(0, Math.round(r)));
        int bgG = Math.min(255, Math.max(0, Math.round(g)));
        int bgB = Math.min(255, Math.max(0, Math.round(b)));
        float bgLum = relativeLuminance(bgR, bgG, bgB);

        // Switch to dark ink only when the true composited backdrop is genuinely light;
        // otherwise keep crisp pure white ink + frosted dark-glass pills over colored/bright glows.
        boolean light = bgLum >= 0.42f;
        boolean darkGlass = !light && bgLum >= 0.035f;

        int accent;
        if (light) {
            boolean greenish = bgG > bgR + 18 && bgG >= bgB * 0.85f;
            accent = greenish ? 0xFF0B3B60 : 0xFF035431;
        } else {
            // Avoid green-on-teal (Vision+), green-on-red (Vidio), or muddy green-on-blue (OTT Navigator):
            // warm gold pops cleanly (>10:1 contrast) over teal, blue, and crimson, while vibrant mint-emerald
            // shines on dark/neutral backgrounds (Sparkle TV, YouTube, Netflix).
            boolean tealOrGreen = bgG > bgR + 14 && bgG >= bgB * 0.75f;
            boolean crimson = bgR > bgG + 28 && bgR > bgB + 16;
            boolean steelBlue = bgB > bgR + 14 && bgB >= bgG + 4;
            accent = (tealOrGreen || crimson || steelBlue) ? 0xFFFFD166 : 0xFF4ADE80;
        }

        if (color != 0 && appBackdropCurrentBmp == null) {
            GlassBackdrop.setAmbientColor(color);
        }
        if (light == rightSideLight && darkGlass == rightPillDarkGlass && accent == rightAccentColor) return;
        rightSideLight = light;
        rightPillDarkGlass = darkGlass;
        rightAccentColor = accent;
        applyRightContrast();
    }

    private void styleTopPill(View view, int bgRes, ColorStateList ink, boolean skipDrawableTint) {
        if (!(view instanceof TextView)) return;
        TextView tv = (TextView) view;
        tv.setBackgroundResource(bgRes);
        if (ink != null) {
            tv.setTextColor(ink);
            if (!skipDrawableTint) tv.setCompoundDrawableTintList(ink);
        }
    }

    private void applyRightContrast() {
        boolean light = rightSideLight;
        boolean darkGlass = GlassTheme.isDark(this);
        int bgRes = light ? R.drawable.pill_bg_light
                : (darkGlass ? R.drawable.pill_bg_darkglass : R.drawable.pill_bg_liquid_light);
        ColorStateList ink = light ? getColorStateList(R.color.pill_ink_light) : pillDefaultInk;
        styleTopPill(btnInputs, bgRes, ink, false);
        styleTopPill(btnAssist, bgRes, ink, false);
        styleTopPill(btnWifi, bgRes, ink, wifiOnlineTint != null || (festive && lamp != null));
        styleTopPill(btnReorder, bgRes, ink, false);
        styleTopPill(btnLibraryTop, bgRes, ink, false);
        styleTopPill(btnBluetooth, bgRes, ink, false);
        styleTopPill(btnStorage, bgRes, ink, false);
        styleTopPill(btnGemini, bgRes, ink, false);
        styleTopPill(btnReminder, bgRes, ink, false);
        styleTopPill(btnControlCenter, bgRes, ink, false);
        styleTopPill(btnDream, bgRes, ink, false);
        styleTopPill(btnSettingsView, bgRes, ink, false);
        applyWeatherContrast();
        updatePrayerPanel();
    }

    private void applyWeatherContrast() {
        // Unified high-contrast readability for Clock, Date (Masehi/Hijriah), Weather & Stats over any wallpaper/TV
        TextView clk = findViewById(R.id.clock);
        if (clk != null) { clk.setTextColor(0xFFFFFFFF); clk.setShadowLayer(10f, 0f, 2.5f, 0xF2000000); }
        TextView dt = findViewById(R.id.date);
        if (dt != null) { dt.setTextColor(0xFFFFFFFF); dt.setShadowLayer(8f, 0f, 2f, 0xF0000000); }
        if (lunarDate != null) { lunarDate.setTextColor(0xF5FFFFFF); lunarDate.setShadowLayer(7f, 0f, 1.5f, 0xE8000000); }
        if (stats != null) { stats.setTextColor(0xF0FFFFFF); stats.setShadowLayer(6f, 0f, 1.5f, 0xE6000000); }
        View cd = findViewById(R.id.clockDivider);
        if (cd != null) cd.setBackgroundColor(0x85FFFFFF);
        if (weatherHeader == null) return;
        if (weatherTemp != null) { weatherTemp.setTextColor(0xFFFFFFFF); weatherTemp.setShadowLayer(8f, 0f, 2f, 0xF0000000); }
        if (weatherCond != null) { weatherCond.setTextColor(0xFAFFFFFF); weatherCond.setShadowLayer(7f, 0f, 1.5f, 0xE8000000); }
        if (weatherSub != null) { weatherSub.setTextColor(0xF5FFFFFF); weatherSub.setShadowLayer(7f, 0f, 1.5f, 0xE8000000); }
        if (weatherDivider != null) weatherDivider.setBackgroundColor(0x85FFFFFF);
    }

    private void updateWeatherHeader() {
        if (weatherHeader == null || weatherHome == null) return;
        WeatherHome.Data d = weatherHome.data();
        if (d == null) {
            weatherHeader.setVisibility(View.GONE);
            if (weatherDivider != null) weatherDivider.setVisibility(View.GONE);
            return;
        }
        if (weatherIcon != null) {
            int res = WeatherHome.iconRes(d);
            weatherIcon.setImageResource(res);
            int tint = res == R.drawable.ic_weather_sun ? 0xFFFBBF24
                    : (res == R.drawable.ic_weather_rain ? 0xFF60A5FA : 0xFFE2E8F0);
            weatherIcon.setColorFilter(tint, android.graphics.PorterDuff.Mode.SRC_IN);
        }
        if (weatherTemp != null) {
            weatherTemp.setText(d.tempC + "°C");
        }
        if (weatherCond != null) {
            String full = WeatherHome.formatHeaderLine(d);
            String[] parts = full.split(" · ");
            weatherCond.setText(parts.length >= 2 ? parts[1] : "");
            Marquee.apply(weatherCond);
        }
        if (weatherAqiBadge != null) {
            if (d.usAqi >= 0) {
                int aqiCol = KeylessWeatherClient.aqiColor(d.usAqi);
                GradientDrawable bg = new GradientDrawable();
                bg.setCornerRadius(6f * density);
                bg.setColor(0xB8080E18);
                bg.setStroke(Math.max(1, Math.round(1.2f * density)), (aqiCol & 0x00FFFFFF) | 0xCC000000);
                weatherAqiBadge.setBackground(bg);
                weatherAqiBadge.setTextColor(aqiCol);
                weatherAqiBadge.setText("AQI " + d.usAqi);
                weatherAqiBadge.setVisibility(View.VISIBLE);
            } else {
                weatherAqiBadge.setVisibility(View.GONE);
            }
        }
        // Adapt weatherCond size (13.5sp -> 12.5sp -> 11.5sp) to fit cleanly beside the AQI badge
        // without mid-word clipping, leaving a clear gap and smooth fade-marquee only for extreme strings.
        View condRow = findViewById(R.id.weatherCondRow);
        if (condRow != null && weatherCond != null) {
            Runnable clampCond = () -> {
                int rw = condRow.getWidth();
                if (rw <= 0) return;
                int bw = 0;
                if (weatherAqiBadge != null && weatherAqiBadge.getVisibility() == View.VISIBLE) {
                    int mw = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
                    weatherAqiBadge.measure(mw, mw);
                    bw = weatherAqiBadge.getMeasuredWidth() + Math.round(7f * density);
                }
                int maxW = Math.max(Math.round(48f * density), rw - bw);
                CharSequence txt = weatherCond.getText();
                String s = txt == null ? "" : txt.toString();
                float scaledDensity = getResources().getDisplayMetrics().scaledDensity;
                float chosenSp = 13.5f;
                if (!s.isEmpty()) {
                    float[] candidates = {13.5f, 12.5f, 11.5f};
                    chosenSp = candidates[candidates.length - 1];
                    android.text.TextPaint p = new android.text.TextPaint(weatherCond.getPaint());
                    for (float sp : candidates) {
                        p.setTextSize(sp * scaledDensity);
                        if (p.measureText(s) <= maxW) {
                            chosenSp = sp;
                            break;
                        }
                    }
                }
                float currentPx = weatherCond.getTextSize();
                float targetPx = chosenSp * scaledDensity;
                if (Math.abs(currentPx - targetPx) > 0.5f) {
                    weatherCond.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, chosenSp);
                }
                if (weatherCond.getMaxWidth() != maxW) {
                    weatherCond.setMaxWidth(maxW);
                }
            };
            if (condRow.getTag() == null) {
                condRow.setTag(Boolean.TRUE);
                condRow.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                    if ((r - l) != (or - ol)) clampCond.run();
                });
            }
            condRow.post(clampCond);
        }
        if (weatherSub != null) {
            StringBuilder line2 = new StringBuilder();
            if (d.humidity >= 0) line2.append(d.humidity).append('%');
            if (d.place != null && !d.place.isEmpty()) {
                if (line2.length() > 0) line2.append(" · ");
                line2.append(d.place);
            }
            weatherSub.setText(line2.toString());
            weatherSub.setVisibility(line2.length() > 0 ? View.VISIBLE : View.GONE);
            Marquee.apply(weatherSub);
        }
        applyWeatherContrast();
        weatherHeader.setVisibility(View.VISIBLE);
        if (weatherDivider != null) weatherDivider.setVisibility(View.VISIBLE);
    }

    // ---- race-weekend panel (a theme's race_calendar) -----------------------------------------------

    private static final int RACE_RED = 0xFFFF3B2F;

    /**
     * Shows or hides the race-weekend panel for this minute. Text only, set once a minute with the clock:
     * nothing animates, so the panel costs the GPU nothing between ticks.
     */
    /**
     * The race panel's place under the clock. With game_day off it is exactly the F1 panel (updateRace). With it on,
     * each team's next game takes a turn there, and the theme's F1 weekend is one more turn drawn as today.
     */
    private void stepPrayerSlide(int delta) {
        int step = delta >= 0 ? 1 : -1;
        prayerSlide = ((prayerSlide + step) % 4 + 4) % 4;
        if (prayerSlide == 1) {
            int cnt = Math.max(1, PrayerHome.ayahCount());
            prayerAyahIndex = ((prayerAyahIndex + step) % cnt + cnt) % cnt;
            if (prayerAyahIndex == 0 && this.prayerHome != null) {
                this.prayerHome.fetchMoreAyahsIfNeeded(true);
            }
        } else if (prayerSlide == 2) {
            int cnt = Math.max(1, PrayerHome.husnaCount());
            prayerHusnaIndex = ((prayerHusnaIndex + step) % cnt + cnt) % cnt;
        } else if (prayerSlide == 3) {
            int cnt = Math.max(1, PrayerHome.quoteCount());
            prayerQuoteIndex = ((prayerQuoteIndex + step) % cnt + cnt) % cnt;
        }
        prayerSlideChangedAtMs = SystemClock.elapsedRealtime();
        updatePrayerPanel();
        if (prayerPanel != null) {
            prayerPanel.setAlpha(0.86f);
            prayerPanel.animate().alpha(1f).setDuration(130).start();
        }
    }

    private void showPrayerPager(int on, int col) {
        if (prayerPager == null) return;
        int size = Math.round(5 * density);
        if (prayerPager.getChildCount() != 4) {
            prayerPager.removeAllViews();
            for (int k = 0; k < 4; k++) {
                View dot = new View(this);
                GradientDrawable d = new GradientDrawable();
                d.setShape(GradientDrawable.OVAL);
                d.setColor(0xFF4ADE80);
                dot.setBackground(d);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
                lp.setMarginEnd(size);
                prayerPager.addView(dot, lp);
            }
        }
        for (int k = 0; k < 4; k++) {
            View dot = prayerPager.getChildAt(k);
            if (dot.getBackground() instanceof GradientDrawable) {
                ((GradientDrawable) dot.getBackground()).setColor(col);
            }
            dot.setAlpha(k == on ? 0.95f : 0.30f);
        }
    }

    private void bindPrayerPills(PrayerHome.Data d, int nextIdx, boolean darkInk) {
        if (prayerPillsRow == null || d == null || d.times == null) return;
        int[] order = {0, 2, 3, 4, 5}; // Subuh, Dzuhur, Ashar, Maghrib, Isya
        int activeIdx = (nextIdx == PrayerHome.IMSAK_INDEX || nextIdx < 0) ? 0 : nextIdx;
        if (prayerPillsRow.getChildCount() != 5) {
            prayerPillsRow.removeAllViews();
            int gap = Math.round(5 * density);
            int padV = Math.round(4 * density);
            int padH = Math.round(4 * density);
            for (int i = 0; i < 5; i++) {
                LinearLayout pill = new LinearLayout(this);
                pill.setOrientation(LinearLayout.VERTICAL);
                pill.setGravity(Gravity.CENTER);
                pill.setPadding(padH, padV, padH, padV);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                if (i < 4) lp.setMarginEnd(gap);

                TextView lbl = new TextView(this);
                lbl.setSingleLine(true);
                lbl.setGravity(Gravity.CENTER);
                lbl.setIncludeFontPadding(false);
                lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.2f);
                lbl.setLetterSpacing(0.05f);
                lbl.setAllCaps(true);
                try {
                    lbl.setTypeface(getResources().getFont(R.font.google_sans_flex));
                } catch (Throwable ignored) {}
                pill.addView(lbl, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

                TextView tm = new TextView(this);
                tm.setSingleLine(true);
                tm.setGravity(Gravity.CENTER);
                tm.setIncludeFontPadding(false);
                tm.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
                tm.setLetterSpacing(0.01f);
                try {
                    Typeface base = getResources().getFont(R.font.google_sans_flex);
                    tm.setTypeface(Build.VERSION.SDK_INT >= 28 ? Typeface.create(base, 700, false) : base,
                            Build.VERSION.SDK_INT >= 28 ? Typeface.NORMAL : Typeface.BOLD);
                } catch (Throwable ignored) {
                    tm.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
                }
                LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                tlp.topMargin = Math.round(1.5f * density);
                pill.addView(tm, tlp);

                prayerPillViews[i] = pill;
                prayerPillLabels[i] = lbl;
                prayerPillTimes[i] = tm;
                prayerPillsRow.addView(pill, lp);
            }
        }

        float rad = 10f * density;
        int strokePx = Math.max(1, Math.round(1f * density));
        for (int i = 0; i < 5; i++) {
            int pIdx = order[i];
            boolean isActive = (pIdx == activeIdx);
            LinearLayout pill = prayerPillViews[i];
            TextView lbl = prayerPillLabels[i];
            TextView tm = prayerPillTimes[i];
            if (pill == null || lbl == null || tm == null) continue;

            lbl.setText(PrayerHome.label(pIdx).toUpperCase(Locale.ROOT));
            tm.setText(pIdx < d.times.length && d.times[pIdx] != null ? d.times[pIdx] : "--:--");

            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(rad);
            if (isActive) {
                // Bright frosted white pill like the reference image
                bg.setColor(0xEBFFFFFF);
                bg.setStroke(strokePx, 0xFFFFFFFF);
                lbl.setTextColor(0xCC334155);
                tm.setTextColor(0xFF0B1220);
                lbl.setShadowLayer(0f, 0f, 0f, 0);
                tm.setShadowLayer(0f, 0f, 0f, 0);
            } else if (darkInk) {
                bg.setColor(0x220F172A);
                bg.setStroke(strokePx, 0x3D0F172A);
                lbl.setTextColor(0xB80F172A);
                tm.setTextColor(0xFF0F172A);
                lbl.setShadowLayer(0f, 0f, 0f, 0);
                tm.setShadowLayer(0f, 0f, 0f, 0);
            } else {
                // Translucent Liquid Glass rimmed pill
                bg.setColor(0x26FFFFFF);
                bg.setStroke(strokePx, 0x56FFFFFF);
                lbl.setTextColor(0xD9FFFFFF);
                tm.setTextColor(0xFFFFFFFF);
                lbl.setShadowLayer(2f, 0f, 1f, 0x55000000);
                tm.setShadowLayer(3f, 0f, 1f, 0x66000000);
            }
            pill.setBackground(bg);
        }
    }

    private void updatePrayerPanel() {
        handler.removeCallbacks(prayerRotateTick);
        stopPrayerAutoScroll();
        if (prayerPanel == null || prayerHome == null) return;
        PrayerHome.Data d = prayerHome.data();
        if (d == null) {
            prayerPanel.setVisibility(View.GONE);
            if (prayerCompact != null) prayerCompact.setVisibility(View.GONE);
            return;
        }
        int nowMin = PrayerHome.currentMinute();
        int nextIdx = PrayerHome.nextPrayerIndex(d, nowMin);
        String pKey = prayerSlide + "|" + nextIdx;
        boolean prayerSlideChanged = !lastPrayerSlideKey.isEmpty() && !lastPrayerSlideKey.equals(pKey);
        lastPrayerSlideKey = pKey;
        // Keep Prayer Times widget typography & accent 100% consistent with Game Day / Movie / Monitor widgets
        // (never flips between dark/light/gold/green when moving focus across app tiles!)
        boolean darkInk = false;
        int accent = 0xFF4ADE80;
        // Now Playing now has its own dedicated widget slot in widgetRow, so Prayer Times
        // always stays in its own clean card and the old overlapping prayerCompact bar stays hidden.
        if (prayerCompact != null) prayerCompact.setVisibility(View.GONE);

        GradientDrawable bar = new GradientDrawable();
        bar.setCornerRadius(1.5f * density);
        bar.setColor(accent);
        prayerBar.setBackground(bar);
        if (prayerAyahBar != null) {
            GradientDrawable abar = new GradientDrawable();
            abar.setCornerRadius(1.5f * density);
            abar.setColor(accent);
            prayerAyahBar.setBackground(abar);
        }

        // Slide 1 data (Jadwal Sholat + Arabic prayer name + 5 Liquid Glass pills)
        String prayerLbl = LauncherLocale.pick(this, "JADWAL SHOLAT", "PRAYER TIMES");
        String city = d.place.isEmpty() ? prayerLbl : prayerLbl + " · " + d.place.toUpperCase(Locale.ROOT);
        prayerKicker.setTextColor(darkInk ? 0xD90B0F17 : 0xE6FFFFFF);
        prayerKicker.setShadowLayer(darkInk ? 0f : 4f, 0f, darkInk ? 0f : 1.5f, darkInk ? 0 : 0xCC000000);
        prayerKicker.setText(city);
        Marquee.apply(prayerKicker);
        prayerHeadline.setTextColor(darkInk ? 0xFA0B0F17 : 0xFFFFFFFF);
        prayerHeadline.setShadowLayer(darkInk ? 0f : 7f, 0f, darkInk ? 0f : 2f, darkInk ? 0 : 0xDD000000);
        prayerHeadline.setText(PrayerHome.headlineWithArabic(d, nowMin, darkInk, accent));
        Marquee.apply(prayerHeadline);
        prayerCountdown.setTextColor(accent);
        prayerCountdown.setShadowLayer(darkInk ? 0f : 5f, 0f, darkInk ? 0f : 1.5f, darkInk ? 0 : 0xCC000000);
        prayerCountdown.setText(PrayerHome.countdownText(d, nowMin));
        bindPrayerPills(d, nextIdx, darkInk);
        if (prayerHint != null) {
            prayerHint.setTextColor(darkInk ? 0xC80B0F17 : 0xCCFFFFFF);
        }

        // Slide 2 data (Potongan Ayat Pilihan + Terjemahan Bahasa Indonesia — live Kemenag RI pool)
        if (prayerAyahGroup != null && PrayerHome.ayahCount() > 0) {
            String[] ayah = PrayerHome.ayahAt(prayerAyahIndex);
            if (prayerAyahKicker != null) {
                prayerAyahKicker.setTextColor(darkInk ? 0xD90B0F17 : 0xE6FFFFFF);
                prayerAyahKicker.setText(LauncherLocale.pick(this, "AYAT PILIHAN  ·  ", "DAILY VERSE  ·  ") + ayah[2]);
            }
            if (prayerAyahArabic != null) {
                prayerAyahArabic.setTextColor(darkInk ? 0xFA0B0F17 : 0xFFFFFFFF);
                prayerAyahArabic.setText(ayah[0]);
            }
            if (prayerAyahTranslation != null) {
                prayerAyahTranslation.setTextColor(darkInk ? 0xCC0B0F17 : 0xE6FFFFFF);
                prayerAyahTranslation.setText(ayah[1]);
            }
        }

        // Slide 3 data (Asmaul Husna — live MyQuran v2 + AlAdhan 99 Names)
        int pagerAccent = accent;
        if (prayerHusnaGroup != null && PrayerHome.husnaCount() > 0) {
            PrayerHome.HusnaItem h = PrayerHome.husnaAt(prayerHusnaIndex);
            int husnaCol = 0xFFFBBF24;
            if (prayerSlide == 2) pagerAccent = husnaCol;
            if (prayerHusnaBar != null) {
                GradientDrawable hb = new GradientDrawable();
                hb.setCornerRadius(1.5f * density);
                hb.setColor(husnaCol);
                prayerHusnaBar.setBackground(hb);
            }
            if (prayerHusnaKicker != null) {
                prayerHusnaKicker.setText("ASMAUL HUSNA  ·  " + h.number + " / 99");
            }
            if (prayerHusnaTitle != null) {
                String shortMean = LauncherLocale.isIndonesian(this)
                        ? h.meaningId : (!h.meaningEn.isEmpty() ? h.meaningEn : h.meaningId);
                String titleLine = h.number + ". " + h.latin;
                if (shortMean != null && !shortMean.isEmpty()) {
                    android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder(titleLine);
                    int st = sb.length();
                    sb.append("  ·  ").append(shortMean);
                    sb.setSpan(new android.text.style.ForegroundColorSpan(0xCCFDE68A), st, sb.length(),
                            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    sb.setSpan(new android.text.style.RelativeSizeSpan(0.76f), st, sb.length(),
                            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    prayerHusnaTitle.setText(sb);
                } else {
                    prayerHusnaTitle.setText(titleLine);
                }
                Marquee.apply(prayerHusnaTitle);
            }
            if (prayerHusnaMeaning != null) {
                String descTxt = LauncherLocale.isIndonesian(this)
                        ? (!h.descId.isEmpty() ? h.descId : h.meaningId)
                        : (!h.meaningEn.isEmpty() ? h.meaningEn : h.descId);
                String fullDesc = LauncherLocale.pick(this, "Penjelasan: ", "Meaning: ") + descTxt;
                prayerHusnaMeaning.setText(fullDesc);
            }
            if (prayerHusnaArabic != null) {
                prayerHusnaArabic.setText(h.arabic);
                GradientDrawable abg = new GradientDrawable();
                abg.setCornerRadius(10f * density);
                abg.setColor(0x24FFFFFF);
                abg.setStroke(Math.max(1, Math.round(density)), 0x44FDE68A);
                prayerHusnaArabic.setBackground(abg);
            }
        }

        // Slide 4 data (Kutipan Hari Ini: HADIS / SAHABAT / ULAMA — live MyQuran Arba'in + curated pool)
        if (prayerQuoteGroup != null && PrayerHome.quoteCount() > 0) {
            PrayerHome.QuoteItem q = PrayerHome.quoteAt(prayerQuoteIndex);
            int qCol;
            String qBadge;
            if ("SAHABAT".equals(q.category)) {
                qCol = 0xFFC084FC; // Soft purple (like screenshot)
                qBadge = LauncherLocale.pick(this, "SAHABAT", "COMPANION");
            } else if ("ULAMA".equals(q.category)) {
                qCol = 0xFFFBBF24; // Warm amber (like screenshot)
                qBadge = LauncherLocale.pick(this, "ULAMA", "SCHOLAR");
            } else {
                qCol = 0xFF38BDF8; // Sky blue (like screenshot)
                qBadge = LauncherLocale.pick(this, "HADIS", "HADITH");
            }
            if (prayerSlide == 3) pagerAccent = qCol;
            if (prayerQuoteBar != null) {
                GradientDrawable qb = new GradientDrawable();
                qb.setCornerRadius(1.5f * density);
                qb.setColor(qCol);
                prayerQuoteBar.setBackground(qb);
            }
            if (prayerQuoteKicker != null) {
                prayerQuoteKicker.setText(LauncherLocale.pick(this, "KUTIPAN HARI INI", "DAILY QUOTE"));
            }
            if (prayerQuoteBadge != null) {
                prayerQuoteBadge.setText(qBadge);
                prayerQuoteBadge.setTextColor(0xFF0A0D14);
                GradientDrawable bbg = new GradientDrawable();
                bbg.setCornerRadius(99f * density);
                bbg.setColor(qCol);
                prayerQuoteBadge.setBackground(bbg);
            }
            if (prayerQuoteText != null) {
                String qt = LauncherLocale.isIndonesian(this) ? q.textId : q.textEn;
                prayerQuoteText.setText(qt);
            }
            if (prayerQuoteSource != null) {
                prayerQuoteSource.setTextColor(qCol);
                prayerQuoteSource.setText(LauncherLocale.isIndonesian(this) ? q.sourceId : q.sourceEn);
                Marquee.apply(prayerQuoteSource);
            }
        }

        if (prayerScheduleGroup != null) {
            prayerScheduleGroup.setVisibility(prayerSlide == 0 ? View.VISIBLE : View.GONE);
        }
        if (prayerAyahGroup != null) {
            prayerAyahGroup.setVisibility(prayerSlide == 1 ? View.VISIBLE : View.GONE);
        }
        if (prayerHusnaGroup != null) {
            prayerHusnaGroup.setVisibility(prayerSlide == 2 ? View.VISIBLE : View.GONE);
        }
        if (prayerQuoteGroup != null) {
            prayerQuoteGroup.setVisibility(prayerSlide == 3 ? View.VISIBLE : View.GONE);
        }
        showPrayerPager(prayerSlide, pagerAccent);
        prayerPanel.setVisibility(View.VISIBLE);
        if (prayerSlideChanged) {
            animateWidgetSlide(prayerPanel);
        }
        if (lunar) lunarDate.setText(PrayerHome.hijriToday(d));
        stopPrayerAutoScroll();
        android.widget.ScrollView activeSv = prayerSlide == 1 ? prayerAyahScroll
                : (prayerSlide == 2 ? prayerHusnaScroll : (prayerSlide == 3 ? prayerQuoteScroll : null));
        if (activeSv != null) {
            activeSv.scrollTo(0, 0);
        }
        if (!stopped) {
            int slideSec = PrayerHome.getSlideScheduleSec(this);
            if (slideSec > 0) {
                long nowEl = SystemClock.elapsedRealtime();
                if (prayerSlideChangedAtMs <= 0L) prayerSlideChangedAtMs = nowEl;
                long targetMs = slideSec * 1000L;
                long elapsed = Math.max(0L, nowEl - prayerSlideChangedAtMs);
                long remaining = Math.max(250L, targetMs - elapsed);
                handler.postDelayed(prayerRotateTick, remaining);
            }
            if (activeSv != null) {
                final android.widget.ScrollView sv = activeSv;
                final int slideSecFinal = slideSec;
                sv.post(() -> startPrayerAutoScrollIfOverflow(sv, slideSecFinal));
            }
        }
    }

    private void stopPrayerAutoScroll() {
        if (prayerAutoScrollStart != null) {
            handler.removeCallbacks(prayerAutoScrollStart);
            prayerAutoScrollStart = null;
        }
        if (prayerAutoScrollAnim != null) {
            prayerAutoScrollAnim.cancel();
            prayerAutoScrollAnim = null;
        }
    }

    /**
     * Keeps Prayer widget font big & couch-readable (11.5–12.5sp) with tight natural spacing;
     * whenever a verse, Asmaul Husna explanation, or quote exceeds the visible box height,
     * smoothly glides vertically like a gentle teleprompter so every word is 100% readable.
     */
    private void startPrayerAutoScrollIfOverflow(android.widget.ScrollView sv, int slideSec) {
        if (stopped || sv == null || sv.getChildCount() == 0) return;
        int contentH = sv.getChildAt(0).getHeight();
        int viewH = sv.getHeight();
        int maxScroll = contentH - viewH;
        if (maxScroll <= Math.round(4 * density)) {
            sv.scrollTo(0, 0);
            return;
        }
        // ~22dp/sec gentle readable teleprompter speed
        long scrollDurMs = Math.max(2600L, Math.round((maxScroll / Math.max(1f, density)) * 46f));
        long startDelayMs = 2200L;
        long endHoldMs = 2400L;
        // Extend slide timer cleanly when a long text needs extra seconds to finish scrolling
        if (slideSec > 0) {
            long neededMs = startDelayMs + scrollDurMs + endHoldMs;
            if (neededMs > slideSec * 1000L) {
                handler.removeCallbacks(prayerRotateTick);
        stopPrayerAutoScroll();
                handler.postDelayed(prayerRotateTick, neededMs);
            }
        }
        prayerAutoScrollStart = () -> {
            if (stopped || sv.getVisibility() != View.VISIBLE) return;
            prayerAutoScrollAnim = android.animation.ObjectAnimator.ofInt(sv, "scrollY", 0, maxScroll);
            prayerAutoScrollAnim.setDuration(scrollDurMs);
            prayerAutoScrollAnim.setInterpolator(new android.view.animation.LinearInterpolator());
            prayerAutoScrollAnim.start();
        };
        handler.postDelayed(prayerAutoScrollStart, startDelayMs);
    }

    void refreshMovieHighlights() {
        if (tmdbCatalog != null) {
            tmdbCatalog.refreshHighlightsIfNeeded(handler, this::updateMoviePanel);
        }
    }

    private void openMovieHubItem(TmdbCatalog.Item item) {
        Intent i = new Intent(MainActivity.this, MovieHubActivity.class);
        if (item != null) {
            i.putExtra(MovieHubActivity.EXTRA_MEDIA_ID, item.id);
            i.putExtra(MovieHubActivity.EXTRA_MEDIA_TYPE, item.mediaType);
            i.putExtra(MovieHubActivity.EXTRA_TITLE, item.title);
            i.putExtra(MovieHubActivity.EXTRA_POSTER, item.posterPath);
            i.putExtra(MovieHubActivity.EXTRA_BACKDROP, item.backdropPath);
            i.putExtra(MovieHubActivity.EXTRA_YEAR, item.year);
            i.putExtra(MovieHubActivity.EXTRA_RATING, item.rating);
            i.putExtra(MovieHubActivity.EXTRA_OVERVIEW, item.overview);
            i.putExtra(MovieHubActivity.EXTRA_SOURCE, item.sourceName);
            i.putExtra(MovieHubActivity.EXTRA_WATCH, item.watchLabel);
        }
        MotionFX.openHub(MainActivity.this, i, moviePanel);
    }

    private void centerInWidgetShelf(View slot) {
        if (widgetShelf == null || slot == null) return;
        widgetShelf.post(() -> {
            int shelfW = widgetShelf.getWidth();
            if (shelfW <= 0) return;
            int target = (slot.getLeft() + slot.getRight() - shelfW) / 2;
            widgetShelf.smoothScrollTo(Math.max(0, target), 0);
        });
    }

    private void stepSportsCard(int delta) {
        if (sportsTurnCount < 2) return;
        sportsManualOffset = ((sportsManualOffset + delta) % sportsTurnCount + sportsTurnCount) % sportsTurnCount;
        updateSportsPanel();
        if (racePanel != null) {
            racePanel.setAlpha(0.86f);
            racePanel.animate().alpha(1f).setDuration(130).start();
        }
    }

    private void stepMovieCard(int delta) {
        List<TmdbCatalog.Item> movies = tmdbCatalog != null ? tmdbCatalog.highlightsSnapshot() : Collections.emptyList();
        if (movies.size() < 2) return;
        movieCardIndex = ((movieCardIndex + delta) % movies.size() + movies.size()) % movies.size();
        movieSlideChangedAtMs = SystemClock.elapsedRealtime();
        updateMoviePanel();
        if (moviePanel != null) {
            moviePanel.setAlpha(0.86f);
            moviePanel.animate().alpha(1f).setDuration(130).start();
        }
    }

    private void updateMoviePanel() {
        handler.removeCallbacks(movieRotateTick);
        if (moviePanel == null) return;
        if (tmdbCatalog != null) {
            tmdbCatalog.refreshHighlightsIfNeeded(handler, this::updateMoviePanel);
        }
        List<TmdbCatalog.Item> movies = tmdbCatalog != null ? tmdbCatalog.highlightsSnapshot() : Collections.emptyList();
        if (movies.isEmpty()) {
            movieCurrentItem = null;
            movieKicker.setText(LauncherLocale.pick(this,
                    "KATALOG FILM  ·  MULTI-SUMBER", "MOVIE CATALOG  ·  MULTI-SOURCE"));
            movieWidgetTitle.setText(LauncherLocale.pick(this,
                    "Memuat Katalog Terbaru...", "Loading Latest Catalog..."));
            movieWidgetMeta.setText("TMDB · IMDb · Apple TV · TVMaze · AniList");
            movieWidgetWatch.setText(LauncherLocale.pick(this,
                    "Tekan OK untuk membuka", "Press OK to open"));
            moviePanel.setVisibility(View.VISIBLE);
            return;
        }
        if (movieCardIndex >= movies.size()) movieCardIndex = 0;
        TmdbCatalog.Item m = movies.get(movieCardIndex);
        String mKey = m.sourceName + ":" + m.mediaType + ":" + m.id + ":" + m.title;
        if (!lastMovieSlideKey.isEmpty() && !lastMovieSlideKey.equals(mKey)) {
            animateWidgetSlide(moviePanel);
        }
        lastMovieSlideKey = mKey;
        movieCurrentItem = m;
        String srcBadge = (m.sourceName == null || m.sourceName.isEmpty()) ? "TMDB" : m.sourceName.toUpperCase(Locale.ROOT);
        String baseKicker = (m.kicker == null || m.kicker.isEmpty())
                ? LauncherLocale.pick(this, "KATALOG FILM", "MOVIE CATALOG") : m.kicker;
        movieKicker.setText(baseKicker + "  ·  " + srcBadge);
        movieWidgetTitle.setText(m.title);
        String typeLbl = "tv".equals(m.mediaType)
                ? "Series"
                : LauncherLocale.pick(this, "Film", "Movie");
        StringBuilder meta = new StringBuilder();
        if (!m.ratingText().isEmpty()) meta.append(m.ratingText());
        if (!m.year.isEmpty()) {
            if (meta.length() > 0) meta.append("  ·  ");
            meta.append(m.year);
        }
        if (meta.length() > 0) meta.append("  ·  ");
        meta.append(typeLbl);
        movieWidgetMeta.setText(meta.toString());
        String watch = (m.watchLabel != null && !m.watchLabel.isEmpty())
                ? m.watchLabel
                : LauncherLocale.pick(this, "Tekan OK untuk sinopsis & trailer", "Press OK for synopsis & trailer");
        movieWidgetWatch.setText(watch);
        if (tmdbCatalog != null && movieWidgetPoster != null) {
            String backdrop = m.backdropUrl();
            boolean useLandscape = !backdrop.isEmpty();
            ViewGroup.LayoutParams plp = movieWidgetPoster.getLayoutParams();
            int wantW = Math.round((useLandscape ? 148f : 68f) * density);
            int wantH = Math.round((useLandscape ? 84f : 100f) * density);
            if (plp != null && (plp.width != wantW || plp.height != wantH)) {
                plp.width = wantW;
                plp.height = wantH;
                movieWidgetPoster.setLayoutParams(plp);
            }
            if (useLandscape) {
                tmdbCatalog.bindImage(movieWidgetPoster, backdrop, 360, 202, handler);
            } else {
                tmdbCatalog.bindImage(movieWidgetPoster, m.posterUrl(), 180, 270, handler);
            }
        }
        showMoviePager(movies.size(), movieCardIndex);
        moviePanel.setVisibility(View.VISIBLE);
        int movieSlideSec = PopupDurations.slideMovieSec(this);
        if (movies.size() > 1 && !stopped && movieSlideSec > 0) {
            long nowEl = SystemClock.elapsedRealtime();
            if (movieSlideChangedAtMs <= 0L) movieSlideChangedAtMs = nowEl;
            long durMs = movieSlideSec * 1000L;
            long remaining = Math.max(250L, durMs - Math.max(0L, nowEl - movieSlideChangedAtMs));
            handler.postDelayed(movieRotateTick, remaining);
        }
    }

    private void showMoviePager(int count, int on) {
        if (moviePager == null) return;
        if (count < 2) {
            moviePager.setVisibility(View.GONE);
            return;
        }
        int size = Math.round(5 * density);
        if (moviePager.getChildCount() != count) {
            moviePager.removeAllViews();
            for (int k = 0; k < count; k++) {
                View dot = new View(this);
                GradientDrawable d = new GradientDrawable();
                d.setShape(GradientDrawable.OVAL);
                d.setColor(0xFFF472B6);
                dot.setBackground(d);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
                lp.setMarginEnd(size);
                moviePager.addView(dot, lp);
            }
        }
        for (int k = 0; k < count; k++) moviePager.getChildAt(k).setAlpha(k == on ? 0.95f : 0.30f);
        moviePager.setVisibility(View.VISIBLE);
    }

    private void stepMonitorCard(int delta) {
        monitorSlide = ((monitorSlide + delta) % 3 + 3) % 3;
        monitorSlideChangedAtMs = SystemClock.elapsedRealtime();
        updateMonitorPanel();
        if (monitorPanel != null) {
            monitorPanel.setAlpha(0.86f);
            monitorPanel.animate().alpha(1f).setDuration(130).start();
        }
    }

    private void styleMonitorTrack(View track) {
        if (track == null) return;
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(2f * density);
        bg.setColor(0x26FFFFFF);
        track.setBackground(bg);
    }

    private void updateMonitorPanel() {
        handler.removeCallbacks(monitorRotateTick);
        if (monitorPanel == null) return;
        SystemMonitor mon = SystemMonitor.get(this);
        mon.refreshIfNeeded(handler, this::updateMonitorPanel, false);
        SystemMonitor.Snapshot s = mon.snapshot();
        int[] accents = {0xFF38BDF8, 0xFFC084FC, 0xFF4ADE80};
        int[][] palettes = {
                {0xFF38BDF8, 0xFF818CF8, 0xFF34D399, 0x66FFFFFF},
                {0xFFC084FC, 0xFFF472B6, 0xFF38BDF8, 0x66FFFFFF},
                {0xFF4ADE80, 0xFF2DD4BF, 0xFFFBBF24, 0x66FFFFFF}
        };
        int col = accents[monitorSlide % 3];
        String monKey = String.valueOf(monitorSlide % 3);
        if (!lastMonitorSlideKey.isEmpty() && !lastMonitorSlideKey.equals(monKey)) {
            animateWidgetSlide(monitorPanel);
        }
        lastMonitorSlideKey = monKey;
        int[] pal = palettes[monitorSlide % 3];
        if (monitorBar != null) {
            GradientDrawable b = new GradientDrawable();
            b.setCornerRadius(1.5f * density);
            b.setColor(col);
            monitorBar.setBackground(b);
        }
        if (monitorTotal != null) monitorTotal.setTextColor(col);

        if (s == null) {
            monitorKicker.setText(LauncherLocale.pick(this, "MONITOR TV  ·  PER APLIKASI", "TV MONITOR  ·  PER APP"));
            monitorTotal.setText("...");
            bindMonitorCharts(null, 0L, true, pal, "...", LauncherLocale.pick(this, "memindai", "scanning"),
                    LauncherLocale.pick(this, "Memindai Screen Time, Storage & Kuota...",
                            "Scanning Screen Time, Storage & Data..."));
        } else if (monitorSlide == 0) {
            monitorKicker.setText(LauncherLocale.pick(this, "WAKTU LAYAR  ·  HARI INI", "SCREEN TIME  ·  TODAY"));
            String totalStr = s.usageAccessGranted
                    ? SystemMonitor.formatDuration(s.totalScreenTimeMs) : LauncherLocale.pick(this, "Izin", "Permit");
            monitorTotal.setText(s.usageAccessGranted ? totalStr : LauncherLocale.pick(this, "Aktifkan Izin", "Grant Access"));
            bindMonitorCharts(s.screenTimeApps, s.totalScreenTimeMs, true, pal,
                    s.usageAccessGranted ? totalStr : "!",
                    s.usageAccessGranted ? LauncherLocale.pick(this, "hari ini", "today") : LauncherLocale.pick(this, "izin", "permit"),
                    s.usageAccessGranted ? LauncherLocale.pick(this, "Belum ada aplikasi terpakai hari ini", "No app usage recorded today")
                            : LauncherLocale.pick(this, "Tekan OK untuk mengaktifkan Usage Access", "Press OK to enable Usage Access"));
        } else if (monitorSlide == 1) {
            long used = Math.max(0L, s.storageTotalBytes - s.storageFreeBytes);
            int pct = s.storageTotalBytes > 0 ? (int) Math.round(used * 100.0 / s.storageTotalBytes) : 0;
            monitorKicker.setText(LauncherLocale.pick(this, "PENYIMPANAN  ·  PER APLIKASI", "STORAGE  ·  PER APP"));
            monitorTotal.setText(LauncherLocale.pick(this, "Sisa ", "Free ") + SystemMonitor.formatBytes(s.storageFreeBytes));
            bindMonitorCharts(s.storageApps, used, false, pal,
                    pct + "%", LauncherLocale.pick(this, "terpakai", "used"),
                    LauncherLocale.pick(this, "Terpakai ", "Used ") + SystemMonitor.formatBytes(used) + " / " + SystemMonitor.formatBytes(s.storageTotalBytes));
        } else {
            boolean useToday = s.quotaTodayBytes > 0L;
            monitorKicker.setText(useToday
                    ? LauncherLocale.pick(this, "KUOTA DATA  ·  HARI INI", "DATA USAGE  ·  TODAY")
                    : LauncherLocale.pick(this, "KUOTA DATA  ·  30 HARI", "DATA USAGE  ·  30 DAYS"));
            long tot = useToday ? s.quotaTodayBytes : s.quota30dBytes;
            String totStr = s.usageAccessGranted ? SystemMonitor.formatBytes(tot) : LauncherLocale.pick(this, "Izin", "Permit");
            monitorTotal.setText(s.usageAccessGranted ? totStr : LauncherLocale.pick(this, "Aktifkan Izin", "Grant Access"));
            bindMonitorCharts(useToday ? s.quotaTodayApps : s.quota30dApps, tot, false, pal,
                    s.usageAccessGranted ? totStr : "!",
                    useToday ? LauncherLocale.pick(this, "hari ini", "today") : LauncherLocale.pick(this, "30 hari", "30 days"),
                    s.usageAccessGranted ? LauncherLocale.pick(this, "Belum ada pemakaian kuota tercatat", "No data usage recorded yet")
                            : LauncherLocale.pick(this, "Tekan OK untuk detail kuota per app", "Press OK for per-app data usage"));
        }
        showMonitorPager(monitorSlide, col);
        monitorPanel.setVisibility(View.VISIBLE);
        int monSlideSec = PopupDurations.slideMonitorSec(this);
        if (!stopped && monSlideSec > 0) {
            long nowEl = SystemClock.elapsedRealtime();
            if (monitorSlideChangedAtMs <= 0L) monitorSlideChangedAtMs = nowEl;
            long durMs = monSlideSec * 1000L;
            long remaining = Math.max(250L, durMs - Math.max(0L, nowEl - monitorSlideChangedAtMs));
            handler.postDelayed(monitorRotateTick, remaining);
        }
    }

    private void bindMonitorCharts(List<SystemMonitor.AppStat> list, long grandTotal, boolean isDuration,
                                   int[] pal, String centerTop, String centerSub, String emptyMsg) {
        View[] items = {monitorItem1, monitorItem2, monitorItem3};
        View[] dots = {monitorDot1, monitorDot2, monitorDot3};
        TextView[] names = {monitorRow1, monitorRow2, monitorRow3};
        TextView[] vals = {monitorVal1, monitorVal2, monitorVal3};
        View[] fills = {monitorFill1, monitorFill2, monitorFill3};
        View[] rems = {monitorRem1, monitorRem2, monitorRem3};

        if (list == null || list.isEmpty()) {
            if (monitorEmptyText != null) {
                monitorEmptyText.setText(emptyMsg);
                monitorEmptyText.setVisibility(View.VISIBLE);
            }
            for (View it : items) if (it != null) it.setVisibility(View.GONE);
            if (monitorChart != null) {
                monitorChart.setData(new float[0], pal, centerTop, centerSub);
            }
            return;
        }
        if (monitorEmptyText != null) monitorEmptyText.setVisibility(View.GONE);

        long topSum = 0L;
        long maxVal = 1L;
        int n = Math.min(3, list.size());
        for (int i = 0; i < n; i++) {
            long v = Math.max(0L, list.get(i).primaryValue);
            topSum += v;
            if (v > maxVal) maxVal = v;
        }
        long denom = Math.max(grandTotal, Math.max(topSum, 1L));
        float[] fracs = new float[4];
        for (int i = 0; i < 3; i++) {
            if (i < n) {
                SystemMonitor.AppStat st = list.get(i);
                long v = Math.max(0L, st.primaryValue);
                fracs[i] = (float) v / (float) denom;
                if (items[i] != null) items[i].setVisibility(View.VISIBLE);
                if (dots[i] != null) {
                    GradientDrawable gd = new GradientDrawable();
                    gd.setShape(GradientDrawable.OVAL);
                    gd.setColor(pal[i]);
                    dots[i].setBackground(gd);
                }
                if (names[i] != null) names[i].setText(st.label);
                if (vals[i] != null) {
                    vals[i].setText(isDuration
                            ? SystemMonitor.formatDuration(v)
                            : SystemMonitor.formatBytes(v));
                }
                float ratio = Math.max(0.06f, Math.min(1f, (float) v / (float) maxVal));
                if (fills[i] != null && rems[i] != null) {
                    GradientDrawable fb = new GradientDrawable();
                    fb.setCornerRadius(2f * density);
                    fb.setColor(pal[i]);
                    fills[i].setBackground(fb);
                    LinearLayout.LayoutParams flp = (LinearLayout.LayoutParams) fills[i].getLayoutParams();
                    LinearLayout.LayoutParams rlp = (LinearLayout.LayoutParams) rems[i].getLayoutParams();
                    flp.weight = ratio;
                    rlp.weight = Math.max(0.001f, 1f - ratio);
                    fills[i].setLayoutParams(flp);
                    rems[i].setLayoutParams(rlp);
                }
            } else {
                if (items[i] != null) items[i].setVisibility(View.GONE);
            }
        }
        long rest = Math.max(0L, denom - topSum);
        fracs[3] = rest > 0L ? (float) rest / (float) denom : 0f;
        if (monitorChart != null) {
            monitorChart.setData(fracs, pal, centerTop, centerSub);
        }
    }

    private void showMonitorPager(int on, int col) {
        if (monitorPager == null) return;
        int size = Math.round(5 * density);
        if (monitorPager.getChildCount() != 3) {
            monitorPager.removeAllViews();
            for (int k = 0; k < 3; k++) {
                View dot = new View(this);
                GradientDrawable d = new GradientDrawable();
                d.setShape(GradientDrawable.OVAL);
                d.setColor(0xFF38BDF8);
                dot.setBackground(d);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
                lp.setMarginEnd(size);
                monitorPager.addView(dot, lp);
            }
        }
        for (int k = 0; k < 3; k++) {
            View dot = monitorPager.getChildAt(k);
            if (dot.getBackground() instanceof GradientDrawable) {
                ((GradientDrawable) dot.getBackground()).setColor(col);
            }
            dot.setAlpha(k == on ? 0.95f : 0.30f);
        }
    }

    private void updatePanel() {
        updatePrayerPanel();
        updateWeatherHeader();
        updateMoviePanel();
        updateMonitorPanel();
        updateSportsPanel();
    }

    private void updateSportsPanel() {
        if (gameDay == null) {
            updateRace();
            return;
        }
        handler.removeCallbacks(turnTick);
        handler.removeCallbacks(liveScoreTick);
        long now = System.currentTimeMillis();
        List<GameDay.Turn> games = gameDay.turns();
        for (GameDay.Turn g : games) {
            if (g.endMs <= now && now - lastEndedRead > MINUTE_MS) {
                lastEndedRead = now;
                gameDay.read();
                break;
            }
        }
        if (bwfWorldTour != null) {
            bwfWorldTour.refreshIfNeeded(handler, this::updateSportsPanel);
        }
        if (liveMatchScores != null) {
            liveMatchScores.refreshGlobalPopular(handler, this::updateSportsPanel);
        }
        List<GameDay.Turn> mergedGames = new ArrayList<>(games);
        if (bwfWorldTour != null) {
            mergedGames.addAll(bwfWorldTour.upcomingTurns(now, 2));
        }
        // Automatically prepend popular ongoing LIVE matches (deduplicated against Game Day calendar)
        if (liveMatchScores != null) {
            List<GameDay.Turn> popLive = liveMatchScores.livePopularTurns(now, 12);
            if (!popLive.isEmpty()) {
                java.util.Set<String> existingKeys = new java.util.HashSet<>();
                for (GameDay.Turn g : mergedGames) {
                    String mt = cleanMatchTitle(g.topLine);
                    int vi = mt.indexOf(" vs ");
                    if (vi > 0 && vi + 4 < mt.length()) {
                        existingKeys.add(LiveMatchScores.pairKey(mt.substring(0, vi), mt.substring(vi + 4)));
                    }
                }
                List<GameDay.Turn> extras = new ArrayList<>();
                for (GameDay.Turn liveTurn : popLive) {
                    String mt = cleanMatchTitle(liveTurn.topLine);
                    int vi = mt.indexOf(" vs ");
                    if (vi > 0 && vi + 4 < mt.length()) {
                        String pk = LiveMatchScores.pairKey(mt.substring(0, vi), mt.substring(vi + 4));
                        if (existingKeys.add(pk)) extras.add(liveTurn);
                    }
                }
                if (!extras.isEmpty()) {
                    mergedGames.addAll(0, extras);
                }
            }
        }
        RaceWeekend.State f1 = raceCalendar.isEmpty() ? null : RaceWeekend.at(raceCalendar, java.time.Instant.ofEpochMilli(now));
        List<GameDay.Turn> turns = GameDay.merge(mergedGames, f1, now);
        if (turns.isEmpty()) {
            racePanel.setVisibility(View.GONE);
            return;
        }
        boolean anyLive = false;
        for (GameDay.Turn g : turns) {
            if (!g.f1 && g.startMs - 10 * MINUTE_MS <= now && now <= g.endMs + 45 * MINUTE_MS) {
                anyLive = true;
                if (liveMatchScores != null && g.calendar != null) {
                    liveMatchScores.refreshIfNeeded(g.calendar.trim(), handler, this::updateSportsPanel);
                }
            }
        }
        int seconds = gameDay.turnSeconds();
        long since = SystemClock.elapsedRealtime() - rotationStart;
        sportsTurnCount = turns.size();
        int baseOn = GameDay.current(turns.size(), since, seconds);
        int on = ((baseOn + sportsManualOffset) % turns.size() + turns.size()) % turns.size();
        GameDay.Turn t = turns.get(on);
        String sKey = t.calendar + "|" + t.topLine;
        if (!lastSportsSlideKey.isEmpty() && !lastSportsSlideKey.equals(sKey)) {
            animateWidgetSlide(racePanel);
        }
        lastSportsSlideKey = sKey;
        if (t.f1) {
            raceBar.setBackgroundResource(R.drawable.race_bar);
            if (teamLogos != null) teamLogos.bindLeague(raceLeagueLogo, "Formula 1");
            setRaceBarHeight(Math.round(11 * density));
            raceWhen.setVisibility(View.GONE);
            if (raceMatchup != null) raceMatchup.setVisibility(View.GONE);
            raceHeadline.setVisibility(View.VISIBLE);
            raceSessions.setVisibility(View.VISIBLE);
            updateRace();
        } else {
            GradientDrawable bar = new GradientDrawable();
            bar.setCornerRadius(1.5f * density);
            bar.setColor(t.colour);
            raceBar.setBackground(bar);
            String league = normalizeLeagueName(t.calendar);
            if (teamLogos != null) teamLogos.bindLeague(raceLeagueLogo, league);
            String watch = broadcastAppFor(league);
            String kicker = league.isEmpty() ? watch : (watch.isEmpty() ? league : league + "  ·  " + watch);
            raceKicker.setText(kicker);
            raceWhen.setVisibility(View.GONE);
            setRaceBarHeight(Math.round(11 * density));

            String matchTitle = cleanMatchTitle(t.topLine);
            int vsIdx = matchTitle.indexOf(" vs ");
            if (vsIdx > 0 && vsIdx + 4 < matchTitle.length() && raceMatchup != null) {
                String home = matchTitle.substring(0, vsIdx).trim();
                String away = matchTitle.substring(vsIdx + 4).trim();
                raceHeadline.setVisibility(View.GONE);
                raceSessions.setVisibility(View.GONE);
                raceMatchup.setVisibility(View.VISIBLE);
                raceHomeName.setText(home);
                raceAwayName.setText(away);
                if (teamLogos != null) {
                    teamLogos.bind(raceHomeLogo, home);
                    teamLogos.bind(raceAwayLogo, away);
                }
                java.time.ZoneId zone = java.time.ZoneId.systemDefault();
                java.time.ZonedDateTime startZ = java.time.Instant.ofEpochMilli(t.startMs).atZone(zone);
                java.time.LocalDate today = java.time.LocalDate.now(zone);
                java.time.LocalDate matchDate = startZ.toLocalDate();
                java.time.format.DateTimeFormatter timeFmt = java.time.format.DateTimeFormatter.ofPattern(
                        ClockFormat.is24(this, clockFormat) ? "HH.mm" : "h:mm a", Locale.getDefault());
                raceKickoffTime.setText(timeFmt.format(startZ));
                raceKickoffDay.setTextColor(0xCCFFFFFF);
                if (matchDate.equals(today)) {
                    raceKickoffDay.setText("Hari ini");
                } else if (matchDate.equals(today.plusDays(1))) {
                    raceKickoffDay.setText("Besok");
                } else {
                    java.time.format.DateTimeFormatter dayFmt = java.time.format.DateTimeFormatter.ofPattern(
                            "EEE d MMM", Locale.getDefault());
                    raceKickoffDay.setText(dayFmt.format(startZ));
                }
                boolean nearOrLive = GameDay.live(t, now)
                        || (t.startMs - 10 * MINUTE_MS <= now && now <= t.endMs + 45 * MINUTE_MS);
                if (nearOrLive && liveMatchScores != null) {
                    liveMatchScores.refreshIfNeeded(league, handler, this::updateSportsPanel);
                    LiveMatchScores.LiveScore sc = liveMatchScores.find(league, home, away);
                    if (sc != null && !sc.scoreLine.isEmpty()) {
                        raceKickoffTime.setText(sc.scoreLine);
                        raceKickoffDay.setText(sc.clockLine.isEmpty() ? "Sedang berlangsung" : sc.clockLine);
                        raceKickoffDay.setTextColor(sc.inProgress ? 0xFFFBBF24 : 0xCCFFFFFF);
                        raceKickoffCountdown.setText(sc.inProgress ? "\u25CF  LANGSUNG" : "SELESAI");
                        raceKickoffCountdown.setTextColor(sc.inProgress ? RACE_RED : 0xFF94A3B8);
                    } else if (GameDay.live(t, now)) {
                        raceKickoffCountdown.setText("\u25CF  LANGSUNG");
                        raceKickoffCountdown.setTextColor(RACE_RED);
                    } else {
                        String in = RaceWeekend.countdown(getResources(), GameDay.until(t, now));
                        raceKickoffCountdown.setText(in + " lagi");
                        raceKickoffCountdown.setTextColor(0xFF4ADE80);
                    }
                } else if (GameDay.live(t, now)) {
                    raceKickoffCountdown.setText("\u25CF  LANGSUNG");
                    raceKickoffCountdown.setTextColor(RACE_RED);
                } else {
                    String in = RaceWeekend.countdown(getResources(), GameDay.until(t, now));
                    raceKickoffCountdown.setText(in + " lagi");
                    raceKickoffCountdown.setTextColor(0xFF4ADE80);
                }
            } else {
                if (raceMatchup != null) raceMatchup.setVisibility(View.GONE);
                raceHeadline.setVisibility(View.VISIBLE);
                raceHeadline.setText(matchTitle);
                raceHeadline.setTextSize(TypedValue.COMPLEX_UNIT_SP, matchTitle.length() > 22 ? 19f : 22f);

                String whenStr = GameDay.when(t.startMs, getString(R.string.date_format),
                        ClockFormat.is24(this, clockFormat), Locale.getDefault(), java.time.ZoneId.systemDefault());
                if (GameDay.live(t, now)) {
                    SpannableString live = new SpannableString("\u25CF  " + getString(R.string.game_live) + "  ·  " + whenStr);
                    live.setSpan(new ForegroundColorSpan(RACE_RED), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    raceSessions.setText(live);
                    raceSessions.setTextColor(0xD9FFFFFF);
                } else {
                    String in = RaceWeekend.countdown(getResources(), GameDay.until(t, now));
                    String status = t.word.isEmpty() ? in : getString(R.string.race_next, t.word, in);
                    raceSessions.setText(status + "  ·  " + whenStr);
                    raceSessions.setTextColor(0xCCFFFFFF);
                }
                raceSessions.setVisibility(View.VISIBLE);
            }
            racePanel.setVisibility(View.VISIBLE);
        }
        showPager(turns.size(), on);
        int sameSlotCount = 0;
        String activeLeague = normalizeLeagueName(t.calendar);
        for (GameDay.Turn other : turns) {
            if (other.f1) continue;
            if (other.startMs == t.startMs && activeLeague.equalsIgnoreCase(normalizeLeagueName(other.calendar))) {
                sameSlotCount++;
            }
        }
        TextView raceHint = findViewById(R.id.raceHint);
        if (raceHint != null) {
            String baseHint = getString(R.string.widget_hint_open_switch);
            StringBuilder meta = new StringBuilder();
            if (turns.size() > 1) {
                meta.append(on + 1).append('/').append(turns.size());
            }
            if (sameSlotCount > 1) {
                if (meta.length() > 0) meta.append(" · ");
                meta.append(sameSlotCount).append(LauncherLocale.pick(this, " serentak", " live together"));
            }
            raceHint.setText(meta.length() == 0 ? baseHint : (meta + "  ·  " + baseHint));
        }
        if (turns.size() > 1 && !stopped && seconds > 0) handler.postDelayed(turnTick, GameDay.delayToNextTurn(since, seconds));
        if (anyLive && !stopped) handler.postDelayed(liveScoreTick, 15_000L);
    }

    private static String cleanMatchTitle(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        int cut = s.indexOf(" - ");
        if (cut > 4) {
            String tail = s.substring(cut + 3).toLowerCase(Locale.ROOT);
            if (tail.contains("round") || tail.contains("league") || tail.contains("nba")
                    || tail.contains("serie a") || tail.contains("la liga") || tail.contains("bundesliga")
                    || tail.contains("eredivisie") || tail.contains("2026") || tail.contains("2027")) {
                s = s.substring(0, cut).trim();
            } else {
                // "Malut United - Dewa United" -> "Malut United vs Dewa United"
                s = s.substring(0, cut).trim() + " vs " + s.substring(cut + 3).trim();
            }
        }
        // Convert American "Away at Home" into standard "Home vs Away" (e.g. "Aston Villa vs Leeds").
        int at = s.indexOf(" at ");
        if (at > 0 && at + 4 < s.length()) {
            String away = s.substring(0, at).trim();
            String home = s.substring(at + 4).trim();
            if (!away.isEmpty() && !home.isEmpty()) {
                s = home + " vs " + away;
            }
        }
        return s;
    }

    private static boolean isIndoTopLeague(String low) {
        if (low.contains("thai") || low.contains("malaysia") || low.contains("vietnam")
                || low.contains("singap") || low.contains("iran") || low.contains("iraq")) return false;
        return low.contains("bri super")
                || low.contains("liga 1 indonesia")
                || "liga 1".equals(low)
                || "super league".equals(low)
                || (low.contains("indonesia") && (low.contains("liga 1") || low.contains("super league")));
    }

    private static boolean isIndoSecondLeague(String low) {
        if (low.contains("thai") || low.contains("inggris") || low.contains("england")
                || low.contains("scotland") || low.contains("skotlandia")) return false;
        return low.contains("pegadaian")
                || low.contains("liga 2 indonesia")
                || "liga 2".equals(low)
                || (low.contains("indonesia") && (low.contains("liga 2") || low.contains("championship")));
    }

    private static boolean isILeagueCup(String low) {
        return low.contains("i.league cup") || low.contains("i-league cup")
                || low.contains("ileague cup") || low.contains("piala liga indonesia");
    }

    private static String normalizeLeagueName(String raw) {
        String s = raw == null ? "" : raw.trim();
        String l = s.toLowerCase(Locale.ROOT);
        if (isILeagueCup(l)) return "I.League Cup";
        if (isIndoTopLeague(l)) return "BRI Super League";
        if (isIndoSecondLeague(l)) return "Pegadaian Championship";
        return s;
    }

    private static String broadcastAppFor(String league) {
        return BroadcastRights.resolve(league);
    }

    /** 13dp beside the F1 kicker; the full height of the top line and start time on a game turn. */
    private void setRaceBarHeight(int height) {
        ViewGroup.LayoutParams lp = raceBar.getLayoutParams();
        if (lp.height == height) return;
        lp.height = height;
        raceBar.setLayoutParams(lp);
    }

    /** Sliding window of up to 7 dots so large simultaneous matchdays never crowd or clip the widget footer. */
    private void showPager(int count, int on) {
        if (count < 2) {
            racePager.setVisibility(View.GONE);
            return;
        }
        int maxDots = 7;
        int visible = Math.min(count, maxDots);
        int start = 0;
        if (count > maxDots) {
            start = Math.max(0, Math.min(count - maxDots, on - (maxDots / 2)));
        }
        if (racePager.getChildCount() != visible) {
            racePager.removeAllViews();
            int size = Math.round(5 * density);
            for (int k = 0; k < visible; k++) {
                View dot = new View(this);
                GradientDrawable d = new GradientDrawable();
                d.setShape(GradientDrawable.OVAL);
                d.setColor(0xFFFFFFFF);
                dot.setBackground(d);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
                lp.setMarginEnd(size);
                racePager.addView(dot, lp);
            }
        }
        for (int k = 0; k < visible; k++) {
            int realIdx = start + k;
            boolean active = realIdx == on;
            boolean edgeEllipsis = (k == 0 && start > 0) || (k == visible - 1 && start + visible < count);
            View dot = racePager.getChildAt(k);
            dot.setAlpha(active ? 0.95f : (edgeEllipsis ? 0.18f : 0.34f));
            float s = active ? 1.2f : (edgeEllipsis ? 0.72f : 1f);
            dot.setScaleX(s);
            dot.setScaleY(s);
        }
        racePager.setVisibility(View.VISIBLE);
    }

    private void updateRace() {        // an empty calendar (a theme without race_calendar, or a reset) hides a panel the last theme showed
        RaceWeekend.State s = raceCalendar.isEmpty() ? null : RaceWeekend.at(raceCalendar, java.time.Instant.now());
        if (s == null) {
            racePanel.setVisibility(View.GONE);
            return;
        }
        RaceWeekend.Race race = s.race;
        raceKicker.setText(race.place.isEmpty()
                ? getString(R.string.race_kicker_no_place, race.round, race.shortName())
                : getString(R.string.race_kicker, race.round, race.shortName(), race.place));

        if (s.live != null) {
            SpannableString live = new SpannableString("\u25CF  " + getString(R.string.race_live, s.live.title(getResources())));
            live.setSpan(new android.text.style.ForegroundColorSpan(RACE_RED), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            raceHeadline.setText(live);
        } else if (s.next != null) {
            String in = RaceWeekend.countdown(getResources(), s.untilNext);
            raceHeadline.setText(s.next.isRace() ? getString(R.string.race_lights_out, in)
                    : getString(R.string.race_next, s.next.title(getResources()), in));
        } else {
            raceHeadline.setText(R.string.race_finished);
        }

        // FP1 FRI 11:00 PM   FP2 SAT 2:30 AM ...: done sessions fade, the live one is red, the next one bright.
        java.time.format.DateTimeFormatter when = java.time.format.DateTimeFormatter.ofPattern(
                ClockFormat.is24(this, clockFormat) ? "EEE HH:mm" : "EEE h:mm a", Locale.getDefault())
                .withZone(java.time.ZoneId.systemDefault());
        android.text.SpannableStringBuilder row = new android.text.SpannableStringBuilder();
        for (int i = 0; i < race.sessions.size(); i++) {
            RaceWeekend.Session session = race.sessions.get(i);
            if (i > 0) row.append("     ");
            int start = row.length();
            row.append(session.shortName(getResources())).append("  ").append(when.format(session.start).toUpperCase(Locale.getDefault()));
            int color;
            switch (s.statuses.get(i)) {
                case DONE: color = 0x47FFFFFF; break;
                case LIVE: color = RACE_RED; break;
                case NEXT: color = 0xFFFFFFFF; break;
                default: color = 0x99FFFFFF;
            }
            row.setSpan(new android.text.style.ForegroundColorSpan(color), start, row.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        raceSessions.setText(row);
        racePanel.setVisibility(View.VISIBLE);
    }

    private void refreshPillsAfterNextDraw() {
        root.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                root.getViewTreeObserver().removeOnPreDrawListener(this);
                // Posted from inside the frame's traversal, so it runs after that frame is drawn. A post straight
                // from onResume would run first: the frame is only scheduled after onResume returns.
                handler.post(() -> {
                    if (isDestroyed()) return;
                    updateWifiLabel();
                    updateInputsButton();
                });
                return true;
            }
        });
        root.invalidate();   // a resume that changes nothing on screen still draws once, so the refresh runs
    }

    /** Shows the Wi-Fi network name on the button when we can read it, otherwise the connection type. */
    @SuppressWarnings("deprecation")
    private void updateWifiLabel() {
        String text = getString(R.string.wifi);
        boolean vpn = false, online = false, validated = false;
        int icon = R.drawable.ic_wifi;
        // The festive light (diya flame or jack-o'-lantern candle): 0 is out (offline), 1 to 4 follow the Wi-Fi
        // signal, Ethernet burns steady at 4.
        int flame = 0;
        boolean steady = false;
        try {
            ConnectivityManager cm = getApplicationContext().getSystemService(ConnectivityManager.class);
            boolean wifi = false, ethernet = false;
            // All networks, not just the active one: with a VPN up the active network is the VPN itself.
            for (Network net : cm != null ? cm.getAllNetworks() : new Network[0]) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(net);
                if (caps == null) continue;
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    vpn = true;
                    continue;
                }
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue;
                online = true;
                // Android reached the internet through it; a captive portal stays unvalidated until login.
                if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) validated = true;
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) ethernet = true;
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) wifi = true;
            }
            if (!online) {
                text = getString(R.string.offline);
                vpn = false;
            } else if (ethernet) {
                text = getString(R.string.ethernet);
                icon = R.drawable.ic_ethernet;
                flame = 4;
                steady = true;
            } else if (wifi) {
                WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                WifiInfo info = wm != null ? wm.getConnectionInfo() : null;
                String ssid = info != null ? info.getSSID() : null;
                flame = info != null ? Math.max(1, Math.min(4, WifiManager.calculateSignalLevel(info.getRssi(), 5))) : 3;
                if (ssid != null) {
                    ssid = ssid.replace("\"", "").trim();
                    if (!ssid.isEmpty() && !ssid.contains("unknown") && !ssid.equals("0x")) text = ssid;
                }
            }
        } catch (Exception ignored) {
        }
        // With a VPN app configured, a VPN that is down matters too: show a red "VPN off" capsule then.
        boolean vpnDown = !vpn && online && !vpnApp.isEmpty();
        if (vpnPill) updateVpnPill(vpn);
        CharSequence resolvedWifiLabel;
        if ((vpn || vpnDown) && !vpnPill) {
            // Network name, then the green lock-and-VPN (or red "VPN off") capsule drawn in place of the word.
            String badge = getString(vpn ? R.string.vpn : R.string.vpn_off);
            VpnBadge span = new VpnBadge(vpn ? getDrawable(R.drawable.ic_lock) : null, density);
            TextPaint paint = btnWifi.getPaint();
            Drawable[] compound = btnWifi.getCompoundDrawablesRelative();
            int iconRoom = compound[0] != null ? compound[0].getIntrinsicWidth() + Math.round(9 * density) : 0;
            float room = btnWifi.getMaxWidth() - Math.round(36 * density) - iconRoom
                    - span.getSize(paint, badge, 0, badge.length(), null) - paint.measureText(" ") - 2 * density;
            String name = TextUtils.ellipsize(text, paint, Math.max(0, room), TextUtils.TruncateAt.END).toString();
            boolean stub = name.length() < text.length() && name.length() < 5;
            text = stub || icon == R.drawable.ic_ethernet ? "" : name;
            SpannableString label = new SpannableString(text + " " + badge);
            label.setSpan(span, text.length() + 1, label.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            resolvedWifiLabel = label;
        } else {
            resolvedWifiLabel = text;
        }
        wifiFullLabel = resolvedWifiLabel;
        btnWifi.setContentDescription(resolvedWifiLabel);
        if (!topMenu && !wifiIconOnly) {
            if (btnWifi.isFocused() && !TextUtils.equals(btnWifi.getText(), resolvedWifiLabel)) {
                btnWifi.setText(resolvedWifiLabel);
            } else if (!btnWifi.isFocused() && btnWifi.getText().length() > 0) {
                btnWifi.setText("");
            }
        } else if (!wifiIconOnly && !TextUtils.equals(btnWifi.getText(), resolvedWifiLabel)) {
            btnWifi.setText(resolvedWifiLabel);
        }
        if (wifiIconOnly) {
            btnWifi.setText(null);
        }
        if (festive && lamp != null) {
            if (online && flame == 0) flame = 3;   // online some other way (cellular, USB tethering)
            lamp.setSteady(steady);
            lamp.setFlame(flame);
        } else {
            if (icon != wifiIcon) {
                wifiIcon = icon;
                btnWifi.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0);
            }
            ColorStateList tint = online ? wifiOnlineTint : wifiPlainTint;
            // wifi_status_warnings: orange while connected but not validated (a captive portal), red while offline.
            if (wifiNoInternetTint != null) tint = !online ? wifiOfflineTint : validated ? wifiOnlineTint : wifiNoInternetTint;
            if (wifiOnlineTint != null && btnWifi.getCompoundDrawableTintList() != tint) {
                btnWifi.setCompoundDrawableTintList(tint);
            }
        }
    }

    /** config.xml icon_only_buttons. */
    private boolean iconOnlyButtons;
    /** config.xml top_menu: Inputs, Wi-Fi and Settings folded into one gear. */
    private boolean topMenu;
    /** show_inputs_pill as configured: top_menu clears showInputsPill, so its Inputs row reads this. */
    private boolean showInputsMenuRow = true;
    private boolean launcherSettingsButton;
    /** icon_only_buttons without wifi_label_width: the Wi-Fi pill shows no network name. */
    private boolean wifiIconOnly;
    /** config.xml wifi_status_color: the Wi-Fi icon's green while online and its usual pill colours; null while off. */
    private ColorStateList wifiOnlineTint, wifiPlainTint;
    /** wifi_status_warnings (with wifi_status_color): orange without internet, red offline; null while off. */
    private ColorStateList wifiNoInternetTint, wifiOfflineTint;
    /** The app library button in the top bar (library_button). */
    private View btnLibraryTop;
    /** The open library came from that button: closing it returns there instead of scrolling to the grid's end. */
    private boolean libraryFromTopBar;
    /** The open library came from the VPN pill (vpn_pill, no VPN app): closing it returns there while the pill still shows. */
    private boolean libraryFromVpnPill;

    /** Turns a labelled top pill into the round TopButtonIcon shape: no text, the icon centred by even padding. */
    private void makeIconOnly(TextView pill) {
        pill.setContentDescription(pill.getText());
        pill.setText(null);
        pill.setMaxWidth(Integer.MAX_VALUE);
        int pad = Math.round(10 * density);
        pill.setPaddingRelative(pad, 0, pad, 0);
        pill.setCompoundDrawablePadding(0);
        pill.getLayoutParams().width = Math.round(42 * density);
    }

    // ---- festive skin ------------------------------------------------------------------------------

    /**
     * Swaps the pill icons for the festival's: a bell for Inputs that swings when focused, a diya for the
     * network whose flame follows the connection, and a marigold for Settings that turns when focused. Halloween
     * has its own: a bat for Inputs that flaps, a jack-o'-lantern whose face glows while online, and a ghost for
     * Settings that floats up. The winter skins (Christmas, New Year) have fairy lights for the network, the bell
     * for Inputs, and a tree or a star for Settings.
     */
    private void applyFestiveSkin(TextView inputs, TextView settings) {
        if (festival.isWinter()) {
            bell = new BellDrawable(density);
            FairyLightsDrawable lights = new FairyLightsDrawable(density, festival.isNewYear());
            WinterIconDrawable icon = new WinterIconDrawable(density,
                    festival.isNewYear() ? WinterIconDrawable.STAR : WinterIconDrawable.TREE);
            bell.setReducedMotion(reducedMotion);
            lights.setReducedMotion(reducedMotion);
            icon.setReducedMotion(reducedMotion);
            lamp = lights;
            setFestiveIcon(inputs, bell);
            setFestiveIcon(btnWifi, lights);
            setFestiveIcon(settings, icon);
            addFocusAction(inputs, bell::ring);
            addFocusAction(settings, icon::nudge);
            return;
        }
        if (festival.isHalloween()) {
            SpookyIconDrawable bat = new SpookyIconDrawable(getResources(), density, SpookyIconDrawable.BAT);
            SpookyIconDrawable ghost = new SpookyIconDrawable(getResources(), density, SpookyIconDrawable.GHOST);
            JackOLanternDrawable pumpkin = new JackOLanternDrawable(getResources(), density);
            bat.setReducedMotion(reducedMotion);
            ghost.setReducedMotion(reducedMotion);
            pumpkin.setReducedMotion(reducedMotion);
            lamp = pumpkin;
            setFestiveIcon(inputs, bat);
            setFestiveIcon(btnWifi, pumpkin);
            setFestiveIcon(settings, ghost);
            addFocusAction(inputs, bat::nudge);
            addFocusAction(settings, ghost::nudge);
            return;
        }
        bell = new BellDrawable(density);
        marigold = new MarigoldDrawable(density);
        DiyaDrawable diya = new DiyaDrawable(density);
        bell.setReducedMotion(reducedMotion);
        marigold.setReducedMotion(reducedMotion);
        diya.setReducedMotion(reducedMotion);
        lamp = diya;
        setFestiveIcon(inputs, bell);
        setFestiveIcon(btnWifi, diya);
        setFestiveIcon(settings, marigold);
        addFocusAction(inputs, bell::ring);
        addFocusAction(settings, marigold::turn);
    }

    private static void setFestiveIcon(TextView pill, Drawable icon) {
        // The pills tint their icons to follow focus; the festive ones keep their own colours.
        pill.setCompoundDrawableTintList(null);
        pill.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, null, null, null);
    }

    /** Runs {@code action} when the view gains focus, keeping any focus listener it already had. */
    private static void addFocusAction(View view, Runnable action) {
        View.OnFocusChangeListener previous = view.getOnFocusChangeListener();
        view.setOnFocusChangeListener((v, focused) -> {
            if (previous != null) previous.onFocusChange(v, focused);
            if (focused) action.run();
        });
    }

    private void playPetalShower() {
        if (isFinishing() || isDestroyed()) return;
        if (festival.isHalloween()) {
            BatFlightView bats = new BatFlightView(this);
            root.addView(bats, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            bats.play(16, 2800, () -> root.removeView(bats));
            return;
        }
        if (festival.isWinter()) {
            boolean newYear = festival.isNewYear();
            SnowfallView snow = new SnowfallView(this, newYear);
            root.addView(snow, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            snow.play(newYear ? 80 : 70, newYear ? 2600 : 4200, () -> root.removeView(snow));
            return;
        }
        PetalShowerView shower = new PetalShowerView(this);
        root.addView(shower, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        shower.play(60, 2200, () -> root.removeView(shower));
    }

    private static int liftTowardsWhite(int argb, float amount) {
        int r = (argb >> 16) & 0xFF, g = (argb >> 8) & 0xFF, b = argb & 0xFF;
        r += (int) ((255 - r) * amount);
        g += (int) ((255 - g) * amount);
        b += (int) ((255 - b) * amount);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    /**
     * The network pill opens the VPN app when one is configured and installed, otherwise Wi-Fi settings. With
     * vpn_pill the VPN app has its own pill, so this one always opens Wi-Fi settings.
     */
    private void openNetworkPill() {
        Intent i = vpnPill ? null : vpnAppIntent();
        open(i != null ? i : systemIntent(Settings.ACTION_WIFI_SETTINGS));
    }

    /** vpn_app's launch intent, or null when none is set or it is not installed. */
    private Intent vpnAppIntent() {
        if (vpnApp.isEmpty()) return null;
        Intent i = getPackageManager().getLeanbackLaunchIntentForPackage(vpnApp);
        return i != null ? i : getPackageManager().getLaunchIntentForPackage(vpnApp);
    }

    /**
     * vpn_pill: the VPN app, where it is switched on and off. Without one installed, the App library to pick from, or
     * Android's VPN settings when the theme turned the library off.
     */
    private void openVpnPill() {
        Intent i = vpnAppIntent();
        if (i != null || !appLibraryEnabled) {
            open(i != null ? i : systemIntent(Settings.ACTION_VPN_SETTINGS));
            return;
        }
        onLibraryRequested();
        libraryFromVpnPill = true;
    }

    /** vpn_pill: the pill outlined in green with a lock while a VPN is up, outlined in red "VPN off" while it is not;
     *  solid with a white ring only while focused. */
    private void updateVpnPill(boolean vpn) {
        if (btnControlCenter != null && btnControlCenter.getVisibility() == View.VISIBLE) {
            btnVpn.setVisibility(View.GONE);
            return;
        }
        int state = VpnBadge.pillState(vpn, vpnAppIntent() != null);
        if (state == VpnBadge.PILL_HIDDEN) {
            if (btnVpn.getVisibility() == View.GONE) return;
            boolean focused = btnVpn.hasFocus();
            btnVpn.setVisibility(View.GONE);
            if (focused) (btnWifi.getVisibility() == View.VISIBLE ? btnWifi : firstTopButton()).requestFocus();
            return;
        }
        if (state != vpnPillState) {
            vpnPillState = state;
            boolean up = state == VpnBadge.PILL_UP;
            // The state colour at rest (the pill is an outline then), the contrasting ink on the solid focused fill.
            ColorStateList ink = new ColorStateList(
                    new int[][]{new int[]{android.R.attr.state_focused}, new int[0]},
                    new int[]{VpnBadge.pillInkColor(up, true), VpnBadge.pillInkColor(up, false)});
            if (iconOnlyVpn) {
                // An open lock on the plain glass button, or the closed lock outlined in green like the pill (solid
                // while focused); the words go to talkback.
                btnVpn.setContentDescription(getString(up ? R.string.vpn : R.string.vpn_off));
                btnVpn.setBackground(up ? VpnBadge.pillBackground(true, density) : vpnPlainBackground.newDrawable());
                btnVpn.setCompoundDrawablesRelativeWithIntrinsicBounds(VpnBadge.iconOnlyLock(up), 0, 0, 0);
                btnVpn.setCompoundDrawableTintList(up ? ink : vpnPlainInk);
                btnVpn.setVisibility(View.VISIBLE);
                return;
            }
            btnVpn.setText(up ? R.string.vpn : R.string.vpn_off);
            btnVpn.setTextColor(ink);
            btnVpn.setBackground(VpnBadge.pillBackground(up, density));
            btnVpn.setCompoundDrawablesRelativeWithIntrinsicBounds(up ? R.drawable.ic_lock : 0, 0, 0, 0);
            btnVpn.setCompoundDrawableTintList(ink);
        }
        btnVpn.setVisibility(View.VISIBLE);
    }


    /** Every settings entry shares the standard intent and the vendor fallback (SystemSettings). */
    private Intent systemIntent(String standardAction) {
        return SystemSettings.intent(this, standardAction);
    }

    /** Hides the Inputs pill when it would have nothing to list: streaming boxes have no HDMI-in, AV or tuner. */
    private void updateInputsButton() {
        if (!showInputsPill) {
            btnInputs.setVisibility(View.GONE);
            return;
        }
        boolean any = liveTvIntent() != null || !sourcePanelService.isEmpty()
                || (coocaaSources && !CoocaaSources.list(this).isEmpty());
        TvInputManager tim = (TvInputManager) getSystemService(TV_INPUT_SERVICE);
        if (!any && tim != null) {
            for (TvInputInfo info : tim.getTvInputList()) {
                // Inputs hidden in Settings > Inputs are left out of the menu, so they don't count here either.
                if (info.isPassthroughInput() && !info.isHidden(this)) {
                    any = true;
                    break;
                }
            }
        }
        btnInputs.setVisibility(any ? View.VISIBLE : View.GONE);
    }

    /** boot_to_live_tv, or the Open on start app: the first time Home comes up after the TV starts, open that app
     *  instead. Once per boot, keyed on Settings.Global.BOOT_COUNT and committed to disk before the app starts: on a
     *  low-memory TV the app can push the launcher out of memory, and an apply() still in flight was lost then, so
     *  every Home press opened the app again. */
    private boolean openLiveTvAfterBoot() {
        String target = OpenOnStart.effective(this, bootToLiveTv, liveTvPkg);
        if (target.isEmpty()) return false;
        int boot = OpenOnStart.boot(this);
        SharedPreferences prefs = getSharedPreferences(OpenOnStart.BOOT_PREFS, MODE_PRIVATE);
        if (!OpenOnStart.due(boot, prefs.getInt(OpenOnStart.BOOT_KEY, -1), target, getPackageName())) return false;
        if (!prefs.edit().putInt(OpenOnStart.BOOT_KEY, boot).commit()) return false;
        boolean isConfigLiveTv = bootToLiveTv && target.equals(liveTvPkg);
        if (isConfigLiveTv && bootInputId != null && !OpenOnStart.hasOverride(this)) {
            openInput(bootInputId);
            return true;
        }
        Intent i = isConfigLiveTv ? liveTvIntent() : OpenOnStart.intent(getPackageManager(), target);
        if (i == null) return false;
        return openWhenReady(i);
    }

    /** open_on_start_on_wake: the remote's power button is a light sleep on some sets, with no boot for
     *  openLiveTvAfterBoot to catch. */
    private void openStartAppOnWake() {
        String app = getSharedPreferences(Config.SETTINGS_NAME, MODE_PRIVATE).getString(OpenOnStart.KEY, "");
        if (app.isEmpty() || app.equals(getPackageName())) return;
        Intent i = OpenOnStart.intent(getPackageManager(), app);
        if (i != null) openWhenReady(i);
    }

    private boolean openWhenReady(Intent i) {
        // open_on_start_network_wait: Home stays on screen until the network is back or the wait is over.
        if (openOnStartWaitMs > 0 && !OpenOnStart.online(this)) {
            startPending = i;
            startDeadline = SystemClock.elapsedRealtime() + openOnStartWaitMs;
            handler.postDelayed(openWhenOnline, openOnStartWaitMs);
            // Validated between the check above and startPending: networkCallback may have skipped it.
            if (OpenOnStart.online(this)) handler.post(openWhenOnline);
            return false;
        }
        open(i);
        return true;
    }

    /** The Live TV app's launch intent: its leanback entry point, or the configured action if it has none. */
    private Intent liveTvIntent() {
        if (liveTvPkg.isEmpty()) return null;
        Intent i = getPackageManager().getLeanbackLaunchIntentForPackage(liveTvPkg);
        if (i != null || liveTvAction.isEmpty()) return i;
        Intent byAction = new Intent(liveTvAction).setPackage(liveTvPkg);
        return getPackageManager().resolveActivity(byAction, 0) != null ? byAction : null;
    }

    /** The TV's own source-selection panel, for TVs that have no TvInputManager (TCL Android TV 9): a
     *  service, or an activity on sets whose panel is a dialog (BYINTEK U4's QuickSourceActivity). */
    private void openSourcePanel() {
        openSourcePanel(this, sourcePanelService, sourcePanelAction, sourcePanelExtra);
    }

    /** Open the configured vendor source panel from either Home or the remote key service. */
    static boolean openSourcePanel(Context context, String service, String action, String extra) {
        Intent i = new Intent(action);
        ComponentName c = ComponentName.unflattenFromString(service);
        if (c != null) i.setComponent(c);
        int eq = extra.indexOf('=');
        if (eq > 0) {
            try {
                i.putExtra(extra.substring(0, eq).trim(),
                        Integer.parseInt(extra.substring(eq + 1).trim()));
            } catch (NumberFormatException ignored) {
            }
        }
        try {
            if (context.getPackageManager().resolveActivity(i, 0) != null) {
                context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return true;
            }
            return context.startService(i) != null;
        } catch (Exception e) {
            Toast.makeText(context, R.string.not_available, Toast.LENGTH_SHORT).show();
            return false;
        }
    }

    private void open(Intent i) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        MotionFX.openApp(this, i, null, () ->
                Toast.makeText(this, R.string.not_available, Toast.LENGTH_SHORT).show());
    }

    /** `input_sources` in config.xml or a theme: "HW5=23" maps the framework input whose id ends in /HW5 to a vendor
     *  source number; "HW8=-" leaves that input out of the Inputs menu (a port the board reports but the set
     *  does not have). Returns the number, -1 for a left-out input, or null when the input is not listed. */
    private Integer mappedSource(String inputId) {
        return InputSources.mapped(inputSources, inputId);
    }

    /** Switches to a passthrough input (HDMI, AV). An input mapped in `input_sources` is opened by sending
     *  `input_action` with its source number as the int extra "input" (Xiaomi China firmware, whose tvplayer
     *  answers com.xiaomi.mitv.tvplayer.EXTSRC_PLAY and nothing else). Otherwise the standard way is
     *  ACTION_VIEW on its channel URI, which the Live TV app handles; where nothing takes that, the
     *  configured `input_action` is sent with the same URI instead (XGIMI's HDMI player only answers
     *  com.xgimi.action.hdmiPlayer). An `input_action` written as "package/.Activity" starts that activity
     *  itself, ahead of the standard way, for firmware that answers the channel URI with "unsupported"
     *  (Redmi X65, MiTV-NSOP0: com.xiaomi.mitv.tvplayer/.ExternalSourceActivity). With `input_uri_scheme` set (YaOS: live-tv) the same URI goes out
     *  with that scheme and no MIME type. A player guarded by a permission this build does not declare
     *  throws SecurityException, which used to take Home down with it (YaOS before the manifest asked
     *  for ACCESS_TV_SOURCE). */
    private void openInput(String inputId) {
        // A CEC device is a child input of its HDMI port; the vendor source number belongs to the port
        // (MiTV-MFFU0). Only that lookup uses the parent: the generic path below still opens the child.
        String sourceId = inputId;
        TvInputManager tim = (TvInputManager) getSystemService(TV_INPUT_SERVICE);
        if (tim != null) {
            try {
                TvInputInfo info = tim.getTvInputInfo(inputId);
                if (info != null && info.getParentId() != null) sourceId = info.getParentId();
            } catch (RuntimeException ignored) {
            }
        }
        Integer source = mappedSource(sourceId);
        if (source != null && source >= 0 && !inputAction.isEmpty()) {
            try {
                startActivity(inputActionIntent().putExtra("input", source.intValue())
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return;
            } catch (ActivityNotFoundException | SecurityException e) {
                // fall through to the standard way
            }
        } else if (source == null && InputSources.isComponent(inputAction)) {
            // An activity named in input_action is the vendor's own source picker (Xiaomi: tvplayer's
            // ExternalSourceActivity). Its firmware answers the standard channel URI with "unsupported", so the
            // row goes straight there; the picker is the overlay the remote's Source button opens.
            try {
                startActivity(inputActionIntent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return;
            } catch (ActivityNotFoundException | SecurityException e) {
                // fall through to the standard way
            }
        }
        Uri uri = TvContract.buildChannelUriForPassthroughInput(inputId);
        Intent view = (inputUriScheme.isEmpty()
                ? new Intent(Intent.ACTION_VIEW).setDataAndType(uri, "vnd.android.cursor.item/channel")
                : new Intent(Intent.ACTION_VIEW, uri.buildUpon().scheme(inputUriScheme).build()))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        // Aim it at the TV app first: apps installed later (a streaming app, a file manager) can claim the same
        // channel URI too, and with two or more handlers Android shows a chooser instead of the input (WhaleOS).
        if (!liveTvPkg.isEmpty()) {
            try {
                startActivity(new Intent(view).setPackage(liveTvPkg));
                return;
            } catch (ActivityNotFoundException | SecurityException ignored) {
            }
        }
        try {
            startActivity(view);
            return;
        } catch (ActivityNotFoundException | SecurityException e) {
            if (inputAction.isEmpty()) {
                Toast.makeText(this, R.string.not_available, Toast.LENGTH_SHORT).show();
                return;
            }
        }
        open(inputActionIntent().setDataAndType(uri, "vnd.android.cursor.item/channel"));
    }

    /** `input_action` as an intent: an explicit component when it reads "package/.Activity", else an action. */
    private Intent inputActionIntent() {
        ComponentName component = InputSources.isComponent(inputAction)
                ? ComponentName.unflattenFromString(inputAction) : null;
        return component != null ? new Intent().setComponent(component) : new Intent(inputAction);
    }

    /** Dropdown menu under the Inputs pill: HDMI ports (with connection state), AV and Live TV. */
    private void showInputs() {
        // A configured source panel and no Live TV row to offer next to it: the panel is the whole menu.
        // The BYINTEK U4 needs this, as its TvInputManager lists three HDMI ports and an AV input it doesn't have.
        List<CoocaaSources.Source> coocaa = coocaaSources ? CoocaaSources.list(this) : Collections.emptyList();
        if (coocaa.isEmpty() && !sourcePanelService.isEmpty() && liveTvIntent() == null) {
            openSourcePanel();
            return;
        }
        // top_menu: the pill is gone, so the list hangs under the gear, growing inward from the right.
        // Read the switch, not the pill: show_inputs_pill=false hides the pill too, and there the list
        // keeps its usual place.
        boolean underGear = topMenu;
        View anchor = findViewById(underGear ? R.id.btnSettings : R.id.btnInputs);
        View panel = getLayoutInflater().inflate(R.layout.popup_inputs, root, false);
        LinearLayout rows = panel.findViewById(R.id.rows);

        // Compact: as wide as the Inputs pill (a touch wider so "HDMI 1" fits), hanging right below it.
        int width = Math.max(anchor.getWidth(), (int) (150 * density));
        final PopupWindow popup = glassPopup(panel, width);

        TvInputManager tim = (TvInputManager) getSystemService(TV_INPUT_SERVICE);
        // inputs_connected_only: ports without a connected device and the AV jacks fold behind a "More inputs" row.
        boolean connectedOnly = inputsConnectedOnly;
        List<View> folded = new ArrayList<>();
        boolean sawNonHdmi = false;
        // An explicit root URI asks the Live TV app to leave any HDMI source selected by its own UI.
        boolean rootChannel = TvContract.Channels.CONTENT_URI.toString().equals(liveTvInputId);
        String tunerId = null;
        boolean tunerIsHw = false;
        boolean tunerIsAnalog = false;
        if (tim != null) {
            List<TvInputInfo> inputs = new ArrayList<>(tim.getTvInputList());
            // HDMI ports first in port order, then AV and the rest.
            Collections.sort(inputs, (a, b) -> {
                boolean ha = a.getType() == TvInputInfo.TYPE_HDMI, hb = b.getType() == TvInputInfo.TYPE_HDMI;
                if (ha != hb) return ha ? -1 : 1;
                return String.valueOf(a.loadLabel(this)).compareToIgnoreCase(String.valueOf(b.loadLabel(this)));
            });
            // An HDMI-CEC device (an Apple TV, a soundbar) gets an input of its own whose parent is the
            // port it sits on, so the port and the device would each get a row (Vestel MT7332: "HDMI 1"
            // and "HDMI Apple TV"). The device takes its port's row instead, and a bare port is listed
            // only when nothing on it speaks CEC.
            Set<String> inputIds = new HashSet<>();
            for (TvInputInfo info : inputs) inputIds.add(info.getId());
            Map<String, List<TvInputInfo>> cecDevices = new HashMap<>();
            for (TvInputInfo info : inputs) {
                String parent = info.getParentId();
                if (parent == null || !inputIds.contains(parent)) continue;
                if (!info.isPassthroughInput() || info.isHidden(this)) continue;
                List<TvInputInfo> onPort = cecDevices.get(parent);
                if (onPort == null) cecDevices.put(parent, onPort = new ArrayList<>());
                onPort.add(info);
            }
            // Some TVs (Sony) report every HDMI port as connected whether or not anything is plugged in,
            // so drop the HDMI status then. A TV with every port really in use loses it too.
            int hdmiPorts = 0, hdmiConnected = 0;
            for (TvInputInfo info : inputs) {
                if (!info.isPassthroughInput() || info.getType() != TvInputInfo.TYPE_HDMI) continue;
                if (info.getParentId() != null && inputIds.contains(info.getParentId())) continue;
                hdmiPorts++;
                if (tim.getInputState(info.getId()) == TvInputManager.INPUT_STATE_CONNECTED) hdmiConnected++;
            }
            // inputs_cec_state_only: the TV puts port states on the wrong port (TCL UnionTV, Android 9), so
            // ports show none, and a CEC device row shows its own state, which the CEC bus keeps right.
            boolean hdmiStateBogus = inputsCecStateOnly || (hdmiPorts > 1 && hdmiConnected == hdmiPorts);
            for (TvInputInfo info : inputs) {
                if (info.getType() == TvInputInfo.TYPE_TUNER
                        && (info.getServiceInfo().applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                        && (liveTvInputId.isEmpty() || rootChannel || liveTvInputId.equals(info.getId()))) {
                    // Prefer a hardware tuner: the framework names those ".../HW<n>". System apps such as
                    // AirPlay also register software inputs of type TUNER and may sort first (seen on TCL G05).
                    // Among tuners of the same kind, skip an analog input when another is present.
                    // MediaTek names them AnalogInputService and TunerInputService; alphabetical order
                    // would pick the analog one, and Live TV then opens a dead ATV source.
                    boolean hw = info.getId().matches(".*/HW\\d+$");
                    boolean analog = info.getId().toLowerCase(Locale.ROOT).contains("analog");
                    boolean better = tunerId == null
                            || (hw && !tunerIsHw)
                            || (hw == tunerIsHw && tunerIsAnalog && !analog)
                            || (hw == tunerIsHw && analog == tunerIsAnalog
                                    && info.getId().compareTo(tunerId) < 0);
                    if (better) {
                        tunerId = info.getId();
                        tunerIsHw = hw;
                        tunerIsAnalog = analog;
                    }
                }
                // Inputs hidden in the TV's Settings > Inputs stay out of the menu too.
                if (!info.isPassthroughInput() || info.isHidden(this)) continue;
                // input_sources can leave out ports the board reports but the set does not have ("HW8=-").
                if (Integer.valueOf(-1).equals(mappedSource(info.getId()))) continue;
                // A CEC device's row is added with its port, below.
                if (info.getParentId() != null && inputIds.contains(info.getParentId())) continue;
                CharSequence l = info.loadLabel(this);
                String label = l == null ? info.getId() : l.toString();
                boolean hdmi = info.getType() == TvInputInfo.TYPE_HDMI;
                if (hdmi && !label.toUpperCase(Locale.ROOT).contains("HDMI")) label = "HDMI " + label;
                CharSequence custom = InputNames.tidy(info.loadCustomLabel(this));
                boolean named = custom != null && custom.length() > 0 && !custom.toString().equals(label);
                if (!hdmi && rows.getChildCount() > 0 && !sawNonHdmi) {
                    View line = addSeparator(rows);
                    if (connectedOnly) fold(line, folded);
                }
                if (!hdmi) sawNonHdmi = true;
                List<TvInputInfo> devices = cecDevices.get(info.getId());
                if (devices != null) {
                    // "Apple TV · HDMI 1": the device's own name (or the one given to it or to its port in
                    // Settings > Inputs), then the port. Opening the device's input also makes it the CEC
                    // active source, which wakes it.
                    for (TvInputInfo device : devices) {
                        CharSequence name = InputNames.tidy(device.loadCustomLabel(this));
                        if (name == null || name.length() == 0) name = named ? custom : device.loadLabel(this);
                        String deviceLabel = name == null || name.length() == 0 ? label : name + " \u00B7 " + label;
                        final String deviceId = device.getId();
                        int state = hdmiStateBogus && !inputsCecStateOnly ? -1 : tim.getInputState(deviceId);
                        View row = addInputRow(rows, popup, R.drawable.ic_input, deviceLabel, state, () -> openInput(deviceId));
                        if (connectedOnly && InputFold.folds(true, state)) fold(row, folded);
                    }
                    continue;
                }
                // The name given in Settings > Inputs (e.g. "MacBook Pro") goes first, the port after it.
                if (named) label = custom + " \u00B7 " + label;
                final String id = info.getId();
                // Analog AV jacks have no hotplug detection, and some TVs report them as always connected
                // (TCL Smart TV Pro G03 says "Connected" with nothing plugged in), so AV rows show no state.
                int state = !hdmi || hdmiStateBogus ? -1 : tim.getInputState(id);
                View row = addInputRow(rows, popup, hdmi ? R.drawable.ic_input : R.drawable.ic_av, label, state,
                        () -> openInput(id));
                if (connectedOnly && InputFold.folds(hdmi, state)) fold(row, folded);
            }
        }
        if (!folded.isEmpty()) {
            View more = getLayoutInflater().inflate(R.layout.item_input, rows, false);
            ((ImageView) more.findViewById(R.id.icon)).setImageResource(R.drawable.ic_input);
            ((TextView) more.findViewById(R.id.title)).setText(R.string.more_inputs);
            more.findViewById(R.id.status).setVisibility(View.GONE);
            more.findViewById(R.id.dot).setVisibility(View.GONE);
            more.setOnClickListener(v -> {
                for (View f : folded) f.setVisibility(View.VISIBLE);
                rows.removeView(more);
                for (View f : folded) {
                    if (f.isFocusable()) { f.requestFocus(); break; }
                }
            });
            rows.addView(more);
        }
        // Coocaa OS registers nothing with TvInputManager; com.skyworth.tv lists its sources instead.
        if (rows.getChildCount() == 0) {
            for (CoocaaSources.Source s : coocaa) {
                int icon = "HDMI".equals(s.name) ? R.drawable.ic_input
                        : "VOD".equals(s.name) ? R.drawable.ic_livetv : R.drawable.ic_av;
                addInputRow(rows, popup, icon, s.label, -1, () -> {
                    if (!CoocaaSources.open(this, s)) {
                        Toast.makeText(this, R.string.not_available, Toast.LENGTH_SHORT).show();
                    }
                });
            }
        }
        // Nothing to list where there is no TvInputManager: the TV's own source panel switches inputs.
        if (rows.getChildCount() == 0 && !sourcePanelService.isEmpty()) {
            addInputRow(rows, popup, R.drawable.ic_input, getString(R.string.inputs), -1, this::openSourcePanel);
        }
        Intent liveTv = liveTvIntent();
        if (liveTv != null && tunerId != null) {
            // Tune that input only when the Live TV package itself handles the URI.
            // The unrestricted input player also resolves it (that is how HDMI opens), but on the
            // AIWA AI PONT SA that player stays black, and the Live TV package does not handle the
            // URI at all, which used to toast "Not available on this TV". Keep the leanback activity
            // then: it is the same path as the Live TV tile. Do not drop the package restriction.
            // An explicit tuner uses its channel collection (e.g. DVB-S rather than DVB-T/C).
            // Keep the legacy passthrough route for automatic selection: some OEM players need it.
            // If the configured input is absent, tunerId stays null and the app opens normally.
            boolean configured = !liveTvInputId.isEmpty() && !rootChannel;
            Intent tuned = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(configured ? TvContract.buildChannelsUriForInput(tunerId)
                                    : TvContract.buildChannelUriForPassthroughInput(tunerId),
                            configured ? TvContract.Channels.CONTENT_TYPE : TvContract.Channels.CONTENT_ITEM_TYPE)
                    .setPackage(liveTvPkg);
            ComponentName handler = tuned.resolveActivity(getPackageManager());
            if (handler != null) {
                // On some MediaTek sets the tuner passthrough URI leaves the app's HDMI source selected.
                // The stock launcher addresses the same activity with the root channel URI instead (#1941).
                liveTv = rootChannel
                        ? new Intent(Intent.ACTION_VIEW).setData(TvContract.Channels.CONTENT_URI).setComponent(handler)
                        : tuned;
            }
        }
        if (liveTv != null) {
            if (rows.getChildCount() > 0) addSeparator(rows);
            final Intent liveTvIntent = liveTv;
            addInputRow(rows, popup, R.drawable.ic_livetv, getString(R.string.live_tv), -1, () -> open(liveTvIntent));
        }
        if (rows.getChildCount() == 0) {
            Toast.makeText(this, R.string.no_inputs, Toast.LENGTH_SHORT).show();
            return;
        }

        // Fit the widest row: TVs that report a status on every port (Sony) would otherwise squeeze the names out.
        panel.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        popup.setWidth(Math.max(width, Math.min(panel.getMeasuredWidth(), (int) (360 * density))));

        int alignment = getResources().getBoolean(R.bool.rtl_menu_bar) != underGear ? Gravity.END : Gravity.START;
        dropIn(popup, panel, anchor, alignment);
        for (int i = 0; i < rows.getChildCount(); i++) {
            View child = rows.getChildAt(i);
            if (child.getVisibility() == View.VISIBLE && child.isFocusable()) { child.requestFocus(); break; }
        }
    }

    private static void fold(View view, List<View> folded) {
        view.setVisibility(View.GONE);
        folded.add(view);
    }

    private PopupWindow glassPopup(View panel, int width) {
        panel.setBackground(GlassTheme.popupMenuDrawable(this, 20f * density));
        GlassTheme.enhanceLightReadability(panel);
        final PopupWindow popup = new PopupWindow(panel, width, ViewGroup.LayoutParams.WRAP_CONTENT, true);
        popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));   // needed for Back to dismiss
        popup.setOutsideTouchable(true);
        popup.setAnimationStyle(0);
        popup.setElevation(0f);
        popup.setOnDismissListener(() -> {
            if (openPopup == popup) openPopup = null;
        });
        openPopup = popup;
        return popup;
    }

    /** Drop in: fade and unfold from the top edge, hanging under the anchor pill. */
    private void dropIn(PopupWindow popup, View panel, View anchor, int gravity) {
        panel.setAlpha(0f);
        panel.setPivotY(0f);
        panel.setScaleY(0.92f);
        panel.setTranslationY(-8 * density);
        popup.showAsDropDown(anchor, 0, (int) (10 * density), gravity);
        panel.animate().alpha(1f).scaleY(1f).translationY(0f).setDuration(reducedMotion ? Motion.REDUCED_MS : 220)
                .setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f)).start();
    }

    private View addSeparator(LinearLayout rows) {
        View line = new View(this);
        line.setBackgroundColor(0x1FFFFFFF);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (int) density);
        int m = (int) (6 * density), h = (int) (12 * density);
        lp.setMargins(h, m, h, m);
        rows.addView(line, lp);
        return line;
    }

    private View addInputRow(LinearLayout rows, PopupWindow popup, int iconRes, String title, int state, Runnable action) {
        View row = getLayoutInflater().inflate(R.layout.item_input, rows, false);
        ((ImageView) row.findViewById(R.id.icon)).setImageResource(iconRes);
        ((TextView) row.findViewById(R.id.title)).setText(title);
        TextView status = row.findViewById(R.id.status);
        View dot = row.findViewById(R.id.dot);
        // This TV reports "standby" for every port whether or not something is plugged in, so only
        // definite states are shown.
        if (state == TvInputManager.INPUT_STATE_CONNECTED) {
            status.setText(R.string.connected);
            dot.setVisibility(View.VISIBLE);
        } else if (state == TvInputManager.INPUT_STATE_DISCONNECTED) {
            status.setText(R.string.not_connected);
            dot.setVisibility(View.GONE);
        } else {
            status.setVisibility(View.GONE);
            dot.setVisibility(View.GONE);
        }
        row.setOnClickListener(v -> {
            popup.dismiss();
            action.run();
        });
        rows.addView(row);
        return row;
    }

    // ---- launcher settings and module cards -------------------------------------------------------

    /** top_menu: the gear's dropdown, standing in for the Inputs, Wi-Fi and Settings pills. */
    private void showTopMenu() {
        View anchor = findViewById(R.id.btnSettings);
        View panel = getLayoutInflater().inflate(R.layout.popup_inputs, root, false);
        LinearLayout rows = panel.findViewById(R.id.rows);
        PopupWindow popup = glassPopup(panel, (int) (220 * density));
        // Inputs opens its own list once this one has closed.
        if (showInputsMenuRow) addInputRow(rows, popup, R.drawable.ic_input, getString(R.string.inputs), -1, () -> root.post(this::showInputs));
        addInputRow(rows, popup, R.drawable.ic_wifi, getString(R.string.quick_network), -1, this::openNetworkPill);
        CharSequence network = wifiIconOnly ? btnWifi.getContentDescription() : btnWifi.getText();
        if (!TextUtils.isEmpty(network)) {
            TextView status = rows.getChildAt(rows.getChildCount() - 1).findViewById(R.id.status);
            status.setText(network);
            status.setVisibility(View.VISIBLE);
        }
        addInputRow(rows, popup, R.drawable.ic_swap_vert, getString(R.string.reorder), -1, this::toggleReorder);
        if (launcherSettingsButton) {
            addInputRow(rows, popup, R.drawable.ic_home_settings_pill, getString(R.string.launcher_settings), -1,
                    () -> startActivityForResult(new Intent(this, LauncherSettingsActivity.class), LAUNCHER_SETTINGS_REQUEST));
        } else {
            addInputRow(rows, popup, R.drawable.ic_settings, getString(R.string.settings), -1,
                    () -> open(systemIntent(Settings.ACTION_SETTINGS)));
        }
        panel.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        popup.setWidth(Math.max((int) (220 * density), Math.min(panel.getMeasuredWidth(), (int) (360 * density))));
        dropIn(popup, panel, anchor, getResources().getBoolean(R.bool.rtl_menu_bar) ? Gravity.START : Gravity.END);
        rows.getChildAt(0).requestFocus();
    }

    /** The header opens launcher settings directly; hold OK keeps the extra home actions available. */
    private void showWifiMenu() {
        NetworkQuickDialog.triggerWifiScan(this);
        NetworkQuickDialog.WifiSnapshot snap = NetworkQuickDialog.readWifi(this);
        View anchor = btnControlCenter != null && btnControlCenter.getVisibility() == View.VISIBLE
                ? btnControlCenter : findViewById(R.id.btnWifi);
        View panel = getLayoutInflater().inflate(R.layout.popup_inputs, root, false);
        LinearLayout rows = panel.findViewById(R.id.rows);
        PopupWindow popup = glassPopup(panel, (int) (320 * density));

        addQuickMenuRow(rows, popup, R.drawable.ic_wifi, snap.activeTitle, snap.activeStatus,
                snap.connected, this::openNetworkPill);
        for (NetworkQuickDialog.WifiEntry entry : snap.nearby) {
            addQuickMenuRow(rows, popup, R.drawable.ic_wifi, entry.ssid, entry.status,
                    false, () -> {
                        Toast.makeText(this, "Membuka Setelan Wi-Fi untuk " + entry.ssid, Toast.LENGTH_SHORT).show();
                        openNetworkPill();
                    });
        }
        addQuickMenuRow(rows, popup, 0, "Pindai Ulang Wi-Fi", "", false, () -> {
            NetworkQuickDialog.triggerWifiScan(this);
            Toast.makeText(this, "Memindai Wi-Fi sekitar...", Toast.LENGTH_SHORT).show();
            handler.postDelayed(this::showWifiMenu, 1400L);
        });
        addQuickMenuRow(rows, popup, R.drawable.ic_bolt, "Speed Test Koneksi", "", false,
                () -> SpeedTestDialog.show(this));
        addQuickMenuRow(rows, popup, R.drawable.ic_settings, "Setelan Wi-Fi Android", "", false,
                this::openNetworkPill);

        GlassTheme.enhanceLightReadability(panel);
        panel.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        popup.setWidth(Math.max((int) (290 * density), Math.min((int) (410 * density), panel.getMeasuredWidth())));
        dropIn(popup, panel, anchor, getResources().getBoolean(R.bool.rtl_menu_bar)
                ? Gravity.START : Gravity.END);
        if (rows.getChildCount() > 0) rows.getChildAt(0).requestFocus();
    }

    private void showBluetoothMenu() {
        NetworkQuickDialog.BtSnapshot snap = NetworkQuickDialog.readBluetooth();
        View anchor = btnControlCenter != null && btnControlCenter.getVisibility() == View.VISIBLE
                ? btnControlCenter : findViewById(R.id.btnBluetooth);
        View panel = getLayoutInflater().inflate(R.layout.popup_inputs, root, false);
        LinearLayout rows = panel.findViewById(R.id.rows);
        PopupWindow popup = glassPopup(panel, (int) (320 * density));

        if (snap.supported) {
            String toggleLabel = snap.enabled ? "Matikan Bluetooth" : "Aktifkan Bluetooth";
            String toggleStatus = snap.enabled ? "Aktif" : "Nonaktif";
            addQuickMenuRow(rows, popup, R.drawable.ic_bluetooth, toggleLabel, toggleStatus,
                    snap.enabled, () -> {
                        boolean ok = NetworkQuickDialog.toggleBluetooth();
                        if (ok) {
                            Toast.makeText(this,
                                    snap.enabled ? "Mematikan Bluetooth..." : "Mengaktifkan Bluetooth...",
                                    Toast.LENGTH_SHORT).show();
                            handler.postDelayed(this::showBluetoothMenu, 1200L);
                        } else {
                            openBluetoothSettings();
                        }
                    });
        }
        for (NetworkQuickDialog.BtDeviceEntry dev : snap.devices) {
            addQuickMenuRow(rows, popup, R.drawable.ic_bluetooth, dev.name, dev.status,
                    dev.connected, this::openBluetoothSettings);
        }
        addQuickMenuRow(rows, popup, R.drawable.ic_settings, "Setelan Bluetooth Android", "", false,
                this::openBluetoothSettings);

        GlassTheme.enhanceLightReadability(panel);
        panel.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        popup.setWidth(Math.max((int) (290 * density), Math.min((int) (410 * density), panel.getMeasuredWidth())));
        dropIn(popup, panel, anchor, getResources().getBoolean(R.bool.rtl_menu_bar)
                ? Gravity.START : Gravity.END);
        if (rows.getChildCount() > 0) rows.getChildAt(0).requestFocus();
    }

    private void addQuickMenuRow(LinearLayout rows, PopupWindow popup, int iconRes,
                                 CharSequence title, CharSequence statusText, boolean activeDot,
                                 Runnable action) {
        View row = getLayoutInflater().inflate(R.layout.item_input, rows, false);
        ImageView icon = row.findViewById(R.id.icon);
        if (iconRes != 0) {
            icon.setImageResource(iconRes);
            icon.setVisibility(View.VISIBLE);
        } else {
            icon.setVisibility(View.GONE);
        }
        View dot = row.findViewById(R.id.dot);
        dot.setVisibility(activeDot ? View.VISIBLE : View.GONE);
        dot.setActivated(activeDot);
        TextView status = row.findViewById(R.id.status);
        if (statusText != null && statusText.length() > 0) {
            status.setText(statusText);
            status.setVisibility(View.VISIBLE);
        } else {
            status.setVisibility(View.GONE);
        }
        ((TextView) row.findViewById(R.id.title)).setText(title);
        row.setOnClickListener(v -> {
            popup.dismiss();
            action.run();
        });
        final boolean[] pressed = {false};
        row.setOnKeyListener((v, code, event) -> {
            if (code != KeyEvent.KEYCODE_DPAD_CENTER && code != KeyEvent.KEYCODE_ENTER) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() == 0) pressed[0] = true;
                return true;
            }
            boolean activate = pressed[0];
            pressed[0] = false;
            if (activate) {
                popup.dismiss();
                action.run();
            }
            return true;
        });
        rows.addView(row);
    }

    private String startOnBootSummary() {
        String pkg = OpenOnStart.effective(this, bootToLiveTv, liveTvPkg);
        if (pkg.isEmpty()) return LauncherLocale.pick(this, "Mati", "Off");
        try {
            PackageManager pm = getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Throwable ignored) {
            return pkg;
        }
    }

    private void showStartOnBootDialog() {
        PackageManager pm = getPackageManager();
        Intent query = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        List<ResolveInfo> list = new ArrayList<>(pm.queryIntentActivities(query, 0));
        Intent fallback = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        list.addAll(pm.queryIntentActivities(fallback, 0));
        List<String[]> apps = new ArrayList<>();
        String self = getPackageName();
        for (ResolveInfo r : list) {
            String pkg = r.activityInfo.packageName;
            if (self.equals(pkg)) continue;
            boolean seen = false;
            for (String[] a : apps) if (a[1].equals(pkg)) { seen = true; break; }
            if (!seen) apps.add(new String[]{r.loadLabel(pm).toString(), pkg});
        }
        java.util.Collections.sort(apps, (a, b) -> a[0].compareToIgnoreCase(b[0]));
        String[] labels = new String[apps.size() + 1];
        labels[0] = LauncherLocale.pick(this, "Mati (Tetap di Beranda)", "Off (Stay on Home)");
        SharedPreferences prefs = getSharedPreferences(Config.SETTINGS_NAME, MODE_PRIVATE);
        String current = OpenOnStart.effective(this, bootToLiveTv, liveTvPkg);
        int checked = 0;
        for (int i = 0; i < apps.size(); i++) {
            labels[i + 1] = apps.get(i)[0];
            if (apps.get(i)[1].equals(current)) checked = i + 1;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle(LauncherLocale.pick(this, "Buka Saat Boot (Otomatis Saat TV Nyala)", "Start on Boot"))
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    dialog.dismiss();
                    if (which == 0) {
                        prefs.edit().putString(OpenOnStart.KEY, "").apply();
                        Toast.makeText(this, LauncherLocale.pick(this,
                                "Buka Saat Boot dimatikan (tetap di Beranda)", "Start on Boot disabled"), Toast.LENGTH_SHORT).show();
                    } else {
                        String pickedPkg = apps.get(which - 1)[1];
                        String pickedName = apps.get(which - 1)[0];
                        OpenOnStart.skipThisBoot(this);
                        prefs.edit().putString(OpenOnStart.KEY, pickedPkg).apply();
                        Toast.makeText(this, LauncherLocale.pick(this,
                                "Saat TV menyala akan membuka: " + pickedName,
                                "On boot, TV will open: " + pickedName), Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showLauncherLanguageDialog() {
        String current = LauncherLocale.getOverride(this);
        String[] labels = new String[LauncherLocale.CHOICES.length];
        int checked = 0;
        for (int i = 0; i < LauncherLocale.CHOICES.length; i++) {
            labels[i] = i == 0
                    ? LauncherLocale.pick(this, "Otomatis (Ikuti Sistem)", "Auto (System)")
                    : LauncherLocale.CHOICES[i][1];
            if (LauncherLocale.CHOICES[i][0].equalsIgnoreCase(current)) checked = i;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle(LauncherLocale.pick(this, "Pilih Bahasa Launcher", "Launcher Language"))
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    dialog.dismiss();
                    String tag = LauncherLocale.CHOICES[which][0];
                    LauncherLocale.setOverride(this, tag);
                    Toast.makeText(this, LauncherLocale.displayName(tag), Toast.LENGTH_SHORT).show();
                    recreate();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showSettingsMenu() {
        View anchor = btnControlCenter != null && btnControlCenter.getVisibility() == View.VISIBLE
                ? btnControlCenter : findViewById(R.id.btnSettings);
        View panel = getLayoutInflater().inflate(R.layout.popup_inputs, root, false);
        LinearLayout rows = panel.findViewById(R.id.rows);
        PopupWindow popup = glassPopup(panel, (int) (220 * density));
        if (!launcherSettingsButton) addSettingsMenuRow(rows, popup, R.string.launcher_settings, () -> startActivityForResult(
                new Intent(this, LauncherSettingsActivity.class), LAUNCHER_SETTINGS_REQUEST));
        addSettingsMenuTextRow(rows, popup, LauncherLocale.pick(this,
                "Lokasi TV (Otomatis / Manual)", "TV Location (Auto / Manual)"), this::showLocationSettingsDialog);
        addSettingsMenuTextRow(rows, popup, LauncherLocale.pick(this,
                "Bahasa Launcher: " + LauncherLocale.summaryLabel(this),
                "Launcher Language: " + LauncherLocale.summaryLabel(this)), this::showLauncherLanguageDialog);
        addSettingsMenuTextRow(rows, popup, LauncherLocale.pick(this,
                "Buka Saat Boot: ", "Start on Boot: ") + startOnBootSummary(), this::showStartOnBootDialog);
        addSettingsMenuTextRow(rows, popup, "Wallpaper: " + AutoWallpaperManager.statusLabel(this),
                () -> AutoWallpaperManager.showSettingsDialog(this, wallpaperPlayer));
        addSettingsMenuTextRow(rows, popup, LauncherLocale.pick(this,
                "Mode Liquid Glass: ", "Liquid Glass Mode: ") + GlassTheme.label(this), () -> {
            GlassTheme.toggle(MainActivity.this);
            applyRightContrast();
            LiquidGlassWidgetLayout.refreshTree(root);
            if (grid != null) grid.invalidate();
            if (controlCenter != null) controlCenter.refreshGlassTheme();
        });
        addSettingsMenuTextRow(rows, popup, LauncherLocale.pick(this,
                "Mode Performa: ", "Performance Mode: ") + PerfMode.label(this), () -> {
            boolean lite = PerfMode.toggle(MainActivity.this);
            TopFade.applyLayer(grid);
            LiquidGlassWidgetLayout.refreshTree(root);
            if (glass != null) glass.invalidate();
            if (grid != null) {
                grid.invalidateItemDecorations();
                grid.invalidate();
            }
            if (controlCenter != null) controlCenter.refreshGlassTheme();
            Toast.makeText(MainActivity.this,
                    lite ? LauncherLocale.pick(MainActivity.this,
                            "Mode Lite aktif (rendering ringan untuk STB)",
                            "Lite Mode active (lightweight STB rendering)")
                         : LauncherLocale.pick(MainActivity.this,
                            "Mode Regular aktif (efek Liquid Glass penuh)",
                            "Regular Mode active (full Liquid Glass effects)"),
                    Toast.LENGTH_SHORT).show();
        });
        addSettingsMenuTextRow(rows, popup, LauncherLocale.pick(this,
                "Trim RAM Otomatis: ", "Auto RAM Trim: ") + MemoryTrimPolicy.label(this), () -> {
            boolean on = MemoryTrimPolicy.toggleAutoTrim(MainActivity.this);
            Toast.makeText(MainActivity.this,
                    on ? LauncherLocale.pick(MainActivity.this,
                            "Trim RAM Otomatis aktif (cache RAM dilepas saat buka app lain)",
                            "Auto RAM Trim enabled (RAM cache freed when switching apps)")
                       : LauncherLocale.pick(MainActivity.this,
                            "Trim RAM Otomatis mati (kembali ke Beranda lebih instan)",
                            "Auto RAM Trim disabled (faster return to Home)"),
                    Toast.LENGTH_SHORT).show();
        });
        addSettingsMenuTextRow(rows, popup, LauncherLocale.pick(this,
                "Animasi Transisi: ", "Transition Animations: ") + MotionFX.label(this), () -> {
            boolean on = MotionFX.toggle(MainActivity.this);
            Toast.makeText(MainActivity.this,
                    on ? LauncherLocale.pick(MainActivity.this,
                            "Animasi Transisi ala tvOS aktif",
                            "tvOS-style Transition Animations enabled")
                       : LauncherLocale.pick(MainActivity.this,
                            "Animasi Transisi dimatikan (buka instan)",
                            "Transition Animations disabled (instant open)"),
                    Toast.LENGTH_SHORT).show();
        });
        // Firmware that ships its own settings app next to the AOSP one (Xiaomi China is one): the
        // vendor app holds pages the AOSP settings has no row for, such as Account & Security with
        // the ADB switch. Offered here only while one of them is installed.
        if (SystemSettings.vendorIntent(this) != null) {
            addSettingsMenuRow(rows, popup, R.string.native_settings, () -> {
                Intent vendor = SystemSettings.vendorIntent(this);
                if (vendor != null) open(vendor);
            });
        }
        if (moduleCards) addSettingsMenuRow(rows, popup, R.string.module_cards, this::showModuleCards);
        if (dockRow) addSettingsMenuRow(rows, popup, R.string.dock_edit, this::startDockEdit);
        addSettingsMenuRow(rows, popup, R.string.reorder, this::toggleReorder);
        if (appLibraryEnabled) addSettingsMenuRow(rows, popup, R.string.app_library, this::onLibraryRequested);
        // A launcher may not restart the TV itself; the Home key helper can open the system power menu instead.
        if (HomeKeyService.canOpenPowerMenu()) addSettingsMenuRow(rows, popup, R.string.power_menu, HomeKeyService::openPowerMenu);
        // Tighten rows cleanly so all Menu Home items fit comfortably without clipping at the bottom edge.
        int rowPadH = (int) (14 * density);
        int rowPadV = (int) (6 * density);
        int rowMinH = (int) (34 * density);
        for (int i = 0; i < rows.getChildCount(); i++) {
            View child = rows.getChildAt(i);
            child.setMinimumHeight(rowMinH);
            child.setPadding(rowPadH, rowPadV, rowPadH, rowPadV);
            TextView tv = child.findViewById(R.id.title);
            if (tv != null) {
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
                tv.setSingleLine(true);
                Marquee.apply(tv);
            }
        }
        GlassTheme.enhanceLightReadability(panel);

        // Compute exact safe height below the top-bar anchor so the popup NEVER overflows the screen edge.
        int[] anchorLoc = new int[2];
        anchor.getLocationInWindow(anchorLoc);
        int screenH = getResources().getDisplayMetrics().heightPixels;
        int availH = screenH - (anchorLoc[1] + anchor.getHeight() + (int) (10 * density)) - (int) (18 * density);
        int maxPanelH = Math.max((int) (200 * density), availH);

        panel.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        int targetW = Math.max((int) (310 * density),
                Math.min((int) (460 * density), panel.getMeasuredWidth() + (int) (22 * density)));
        int measuredH = panel.getMeasuredHeight();
        if (measuredH > maxPanelH && panel instanceof LinearLayout) {
            LinearLayout panelLl = (LinearLayout) panel;
            panelLl.removeView(rows);
            rows.setPadding(rows.getPaddingLeft(), rows.getPaddingTop(),
                    rows.getPaddingRight() + (int) (12 * density), rows.getPaddingBottom());
            FrameLayout scrollWrap = new FrameLayout(this);
            android.widget.ScrollView sv = new android.widget.ScrollView(this);
            sv.setVerticalScrollBarEnabled(false);
            sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
            sv.setClipChildren(true);
            sv.setClipToPadding(true);
            sv.setOutlineProvider(android.view.ViewOutlineProvider.BOUNDS);
            sv.setClipToOutline(true);
            sv.addView(rows, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            scrollWrap.addView(sv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            GlassScrollBar.attach(scrollWrap, sv, 0, false);
            int innerMaxH = Math.max((int) (160 * density),
                    maxPanelH - panelLl.getPaddingTop() - panelLl.getPaddingBottom());
            panelLl.addView(scrollWrap, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, innerMaxH));
            panel.measure(View.MeasureSpec.makeMeasureSpec(targetW, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(maxPanelH, View.MeasureSpec.AT_MOST));
            popup.setHeight(maxPanelH);
        } else {
            popup.setHeight(measuredH);
        }
        popup.setWidth(targetW);
        // Hebrew puts Settings at the left of the header: grow the menu inward from it.
        dropIn(popup, panel, anchor, getResources().getBoolean(R.bool.rtl_menu_bar)
                ? Gravity.START : Gravity.END);
        if (rows.getChildCount() > 0) rows.getChildAt(0).requestFocus();
    }

    /** A tile configured with launch_actions "input:<id>" (config.xml): switch to that TV input directly,
     *  the same path the Inputs menu's own rows use, instead of opening the input's owning app normally. */
    @Override
    public void onOpenInput(String inputId) {
        openInput(inputId);
    }

    /**
     * Hold OK on a tile: a glass menu next to it. Move starts reorder mode with this tile already picked up;
     * Remove from Home takes the shortcut off (only with the app library on, where one press adds it back);
     * App info opens the TV's page for the app, which is what holding OK used to do.
     */
    // ---- hold OK ---------------------------------------------------------------------------------
    // View's own long click misses on some remotes: an IR remote that sends its repeat frames as separate
    // presses, or a Bluetooth one whose repeats land after a tile rebind, never holds one DOWN long enough.
    // So the launcher times the hold itself: OK down on a tile, still down (or still repeating) after
    // HOLD_OK_MS opens the tile menu, and the UP that follows is eaten so it doesn't also open the app.

    private static final long HOLD_OK_MS = 550;
    private long holdOkDown = -1;
    private int holdOkPosition = -1;
    private String holdOkKey;    // the app under OK when it went down; a tile rebuild can move another app to that slot
    private boolean holdOkFired;
    private final Runnable holdOkTimer = this::fireHoldOk;

    private static boolean isOkKey(int code) {
        return code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_NUMPAD_ENTER || code == KeyEvent.KEYCODE_BUTTON_A;
    }

    /** True when the event belongs to a hold that opened the tile menu and must not reach the tile. */
    private boolean holdOk(KeyEvent event) {
        if (!tileMenuEnabled || !isOkKey(event.getKeyCode())) return false;
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (event.getRepeatCount() == 0) {
                holdOkFired = false;
                handler.removeCallbacks(holdOkTimer);
                holdOkPosition = reordering || openPopup != null || cardPrompt != null ? -1 : focusedTilePosition();
                holdOkKey = holdOkPosition < 0 || holdOkPosition >= adapter.appCount() ? null : adapter.keyAt(holdOkPosition);
                if (holdOkKey == null) {
                    holdOkDown = -1;
                    return false;
                }
                holdOkDown = event.getDownTime();
                handler.postDelayed(holdOkTimer, HOLD_OK_MS);
                return false;
            }
            if (holdOkFired) return true;
            if (holdOkDown >= 0 && event.getEventTime() - holdOkDown >= HOLD_OK_MS) {
                fireHoldOk();
                return true;
            }
            return false;
        }
        // ACTION_UP
        handler.removeCallbacks(holdOkTimer);
        holdOkDown = -1;
        holdOkKey = null;
        if (holdOkFired) {
            holdOkFired = false;
            View f = getCurrentFocus();
            if (f != null) f.setPressed(false);
            return true;
        }
        return false;
    }

    /**
     * Stops timing a held OK when the launcher is paused, loses its window or goes away, so the menu can't open
     * behind another screen. An interrupted press still counts as handled: its UP, if it comes back here, is eaten
     * rather than opening the tile.
     */
    private void cancelHoldOk() {
        handler.removeCallbacks(holdOkTimer);
        if (holdOkDown >= 0) holdOkFired = true;
        holdOkDown = -1;
        holdOkPosition = -1;
        holdOkKey = null;
    }

    private void fireHoldOk() {
        handler.removeCallbacks(holdOkTimer);
        if (holdOkDown < 0 || holdOkFired) return;
        holdOkFired = true;
        if (openPopup != null || reordering) return;   // View's own long click got there first
        int position = holdOkPosition;
        if (position < 0 || position >= adapter.appCount() || position != focusedTilePosition()) return;
        // Same slot is not enough: tiles may have been rebuilt during the hold, so the app must match too.
        if (!holdOkKey.equals(adapter.keyAt(position))) return;
        View card = getCurrentFocus();
        if (card != null) card.setPressed(false);
        onTileLongPress(position, card);
    }

    @Override
    public void onTileLongPress(int position, View card) {
        if (reordering || openPopup != null) return;
        String key = adapter.keyAt(position);
        String pkg = adapter.packageAt(position);
        // Empty dock slots and the Default-home tile carry the launcher's own package: no menu for them.
        if (key == null || pkg == null || pkg.equals(getPackageName())) return;
        View panel = getLayoutInflater().inflate(R.layout.popup_inputs, root, false);
        LinearLayout rows = panel.findViewById(R.id.rows);
        PopupWindow popup = glassPopup(panel, (int) (200 * density));
        if (dockRow && position < adapter.movableCount()) {
            boolean inDock = position < COLUMNS;
            addSettingsMenuRow(rows, popup, inDock ? R.string.tile_replace_in_dock : R.string.tile_add_to_dock,
                    () -> startDockEditFor(key, inDock));
        }
        if (position < adapter.movableCount()) addSettingsMenuRow(rows, popup, R.string.tile_move, () -> {
            if (!beginReorder()) return;
            int at = adapter.positionOf(key);   // beginReorder can rebuild the tiles
            if (at < 0) return;
            focusTile(at);
            pickUp(at);
            Toast.makeText(this, R.string.reorder_hint, Toast.LENGTH_LONG).show();
        });
        if (appLibraryEnabled) addSettingsMenuRow(rows, popup, R.string.library_remove_shortcut, () -> {
            if (LibraryApps.save(this, pkg, false)) reloadApps(false);
            else Toast.makeText(this, R.string.library_save_failed, Toast.LENGTH_LONG).show();
        });
        // Some firmware has no App info page at all; a row that only toasts "can't open" helps nobody.
        Intent info = SystemSettings.appInfo(this, pkg);
        if (info != null) addSettingsMenuRow(rows, popup, R.string.library_app_info, () -> open(info));
        Intent uninstall = SystemSettings.uninstallApp(this, pkg);
        if (uninstall != null) {
            int uninstallLbl = SystemSettings.isUpdatedSystemApp(this, pkg)
                    ? R.string.library_uninstall_updates : R.string.library_uninstall_app;
            addSettingsMenuRow(rows, popup, uninstallLbl, () -> open(uninstall));
        }
        panel.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        popup.setWidth(Math.max((int) (200 * density), panel.getMeasuredWidth()));
        // Dock tiles sit near the bottom of the screen: open the menu above the tile when it would not fit below.
        int[] at = new int[2];
        card.getLocationInWindow(at);
        int gap = (int) (10 * density), height = panel.getMeasuredHeight();
        if (at[1] + card.getHeight() + gap + height <= root.getHeight()) {
            dropIn(popup, panel, card, Gravity.START);
        } else {
            panel.setAlpha(0f);
            panel.setPivotY(height);
            panel.setScaleY(0.92f);
            panel.setTranslationY(8 * density);
            popup.showAtLocation(root, Gravity.NO_GRAVITY, at[0], Math.max(0, at[1] - gap - height));
            panel.animate().alpha(1f).scaleY(1f).translationY(0f).setDuration(220)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f)).start();
        }
        rows.getChildAt(0).requestFocus();
    }

    private void addSettingsMenuRow(LinearLayout rows, PopupWindow popup, int title, Runnable action) {
        addSettingsMenuTextRow(rows, popup, getString(title), action);
    }

    private void addSettingsMenuTextRow(LinearLayout rows, PopupWindow popup, CharSequence title, Runnable action) {
        View row = getLayoutInflater().inflate(R.layout.item_input, rows, false);
        row.findViewById(R.id.icon).setVisibility(View.GONE);
        row.findViewById(R.id.dot).setVisibility(View.GONE);
        row.findViewById(R.id.status).setVisibility(View.GONE);
        ((TextView) row.findViewById(R.id.title)).setText(title);
        row.setOnClickListener(v -> {
            popup.dismiss();
            action.run();
        });
        // The OK-up after opening the menu must not activate its first row.
        final boolean[] pressed = {false};
        row.setOnKeyListener((v, code, event) -> {
            if (code != KeyEvent.KEYCODE_DPAD_CENTER && code != KeyEvent.KEYCODE_ENTER) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() == 0) pressed[0] = true;
                return true;
            }
            boolean activate = pressed[0];
            pressed[0] = false;
            if (activate) {
                popup.dismiss();
                action.run();
            }
            return true;
        });
        rows.addView(row);
    }

    /**
     * Asks about the next card that has no decision for its current signing key. One prompt at a
     * time, only over a laid out grid with window focus (not under a popup or another app), and
     * the next one follows as soon as this one is answered. Nothing is shown until the owner says Show.
     */
    private void showCardPrompt() {
        if (!moduleCards || !tilesReady || promptsPaused || cardPrompt != null || !hasWindowFocus() || isFinishing()
                || reordering) return;
        if (cards.isEmpty() || !CardFeature.working()) return;
        CardFeature.run(() -> {
            showCardPromptNow();
            return null;
        }, null);
    }

    private void showCardPromptNow() {
        final Cards.Card card = Cards.firstPending(cards);
        if (card == null) return;

        View panel = getLayoutInflater().inflate(R.layout.dialog_card_prompt, root, false);
        boolean rtl = getResources().getBoolean(R.bool.rtl_menu_bar);
        if (rtl) panel.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        ((TextView) panel.findViewById(R.id.title)).setText(getString(R.string.card_prompt_title, card.appLabel));
        ((TextView) panel.findViewById(R.id.body)).setText(card.state == Cards.State.RESIGNED
                ? getString(R.string.card_prompt_resigned, card.appLabel)
                : card.state == Cards.State.RELABELLED
                ? getString(R.string.card_prompt_relabelled, card.appLabel)
                : getString(R.string.card_prompt_body, card.appLabel));
        TextView names = panel.findViewById(R.id.names);
        if (Cards.fold(card.label).equals(Cards.fold(card.appLabel))) names.setVisibility(View.GONE);
        else names.setText(getString(R.string.card_prompt_names, card.label, card.appLabel));
        ((TextView) panel.findViewById(R.id.identity)).setText(
                getString(R.string.card_prompt_identity, card.pkg, Cards.shortDigest(card.digest)));
        TextView keep = panel.findViewById(R.id.btnKeep);
        TextView show = panel.findViewById(R.id.btnShow);
        if (rtl) {
            LinearLayout buttons = (LinearLayout) keep.getParent();
            buttons.removeAllViews();
            buttons.addView(show);
            buttons.addView(keep);
            keep.setNextFocusLeftId(R.id.btnShow);
            keep.setNextFocusRightId(R.id.btnKeep);
            show.setNextFocusLeftId(R.id.btnShow);
            show.setNextFocusRightId(R.id.btnKeep);
        }

        panel.setBackground(GlassTheme.modalPanelDrawable(this, 20f * density));
        GlassTheme.enhanceLightReadability(panel);
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(panel);
        dialog.setCanceledOnTouchOutside(false);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout((int) (440 * density), ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setDimAmount(0.6f);
        }
        // One decision per prompt: the buttons and Back (cancel) all end here.
        final boolean[] decided = {false};
        View.OnClickListener choose = v -> {
            if (decided[0]) return;
            decided[0] = true;
            cardPrompt = null;
            dialog.dismiss();
            decideCard(card, v.getId() == R.id.btnShow);   // guards its own card calls; the tile reload stays outside
            restoreFocus();   // the tiles changed under the prompt; this also chains the next prompt
        };
        keep.setOnClickListener(choose);
        show.setOnClickListener(choose);
        dialog.setOnCancelListener(d -> choose.onClick(keep));
        dialog.setOnDismissListener(d -> {
            if (cardPrompt == dialog) cardPrompt = null;
        });
        // Left and Right move between the two buttons; Up and Down stay put; the ends don't wrap.
        View.OnKeyListener keys = (v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) return true;
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT)
                return v.getId() == (rtl ? R.id.btnShow : R.id.btnKeep);
            return keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                    && v.getId() == (rtl ? R.id.btnKeep : R.id.btnShow);
        };
        keep.setOnKeyListener(keys);
        show.setOnKeyListener(keys);
        cardPrompt = dialog;
        dialog.show();
        keep.requestFocus();
    }

    /** Writes the owner's decision and rebuilds the tiles; focus is left where it is. */
    private void decideCard(Cards.Card card, boolean show) {
        boolean saved = CardFeature.run(() -> Cards.decide(Cards.storeFile(this), card, show), false);
        if (!saved) {
            Toast.makeText(this, R.string.card_not_saved, Toast.LENGTH_SHORT).show();
            promptsPaused = true;
        }
        reloadTiles();
    }

    /** Dropdown under the Settings pill (hold OK): every discovered card, its package and key; OK toggles Shown and Hidden. */
    private void showModuleCards() {
        if (cards.isEmpty() || !CardFeature.working()) {
            Toast.makeText(this, R.string.no_module_cards, Toast.LENGTH_SHORT).show();
            return;
        }
        CardFeature.run(() -> {
            showModuleCardsNow();
            return null;
        }, null);
    }

    private void showModuleCardsNow() {
        View anchor = findViewById(R.id.btnSettings);
        View panel = getLayoutInflater().inflate(R.layout.popup_cards, root, false);
        if (getResources().getBoolean(R.bool.rtl_menu_bar))
            panel.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        LinearLayout rows = panel.findViewById(R.id.rows);
        final PopupWindow popup = glassPopup(panel, (int) (400 * density));
        List<Cards.Card> listed = new ArrayList<>(cards);
        Collections.sort(listed, Cards::byLabel);
        for (Cards.Card card : listed) {
            View row = getLayoutInflater().inflate(R.layout.item_card_row, rows, false);
            row.setTag(card.pkg);
            ((TextView) row.findViewById(R.id.title)).setText(card.label);
            if (getResources().getBoolean(R.bool.rtl_menu_bar)) {
                LinearLayout heading = (LinearLayout) row.findViewById(R.id.title).getParent();
                View status = row.findViewById(R.id.state);
                heading.removeView(status);
                heading.addView(status, 0);
            }
            TextView app = row.findViewById(R.id.app);
            if (Cards.fold(card.label).equals(Cards.fold(card.appLabel))) app.setVisibility(View.GONE);
            else app.setText(getString(R.string.card_app_name, card.appLabel));
            ((TextView) row.findViewById(R.id.pkg)).setText(card.pkg);
            ((TextView) row.findViewById(R.id.digest)).setText(Cards.longDigest(card.digest));
            final String pkg = card.pkg;
            row.setOnClickListener(v -> CardFeature.run(() -> {
                // The list stays open; the decision is for the card as it is now, not as it was listed.
                Cards.Card now = cardFor(pkg);
                if (now == null) return null;
                decideCard(now, now.state != Cards.State.SHOWN);
                // Every row, not only this one: a toggle can move another card across the limit of 8.
                updateCardStates(rows);
                return null;
            }, null));
            rows.addView(row);
        }
        updateCardStates(rows);
        // Scroll inside the panel instead of running off the bottom of a 720p screen.
        panel.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        int[] at = new int[2];
        anchor.getLocationInWindow(at);
        int room = root.getHeight() - (at[1] + anchor.getHeight()) - (int) (34 * density);
        popup.setHeight(Math.min(panel.getMeasuredHeight(), Math.max(room, (int) (120 * density))));
        // Hebrew places Settings on the left: align the outer panel inward, like its parent menu.
        dropIn(popup, panel, anchor, getResources().getBoolean(R.bool.rtl_menu_bar)
                ? Gravity.START : Gravity.END);
        rows.getChildAt(0).requestFocus();
    }

    private Cards.Card cardFor(String pkg) {
        for (Cards.Card c : cards) if (c.pkg.equals(pkg)) return c;
        return null;
    }

    /** Writes the state of every row in the Module cards list from the current card list. */
    private void updateCardStates(LinearLayout rows) {
        List<Cards.Card> drawn = Cards.shown(cards);
        for (int i = 0; i < rows.getChildCount(); i++) {
            View row = rows.getChildAt(i);
            Cards.Card card = row.getTag() instanceof String ? cardFor((String) row.getTag()) : null;
            ((TextView) row.findViewById(R.id.state)).setText(card != null ? stateText(card, drawn.contains(card)) : "");
        }
    }

    /** The row's state: a card the owner set to Shown but which is beyond the eight drawn says so. */
    private String stateText(Cards.Card card, boolean drawn) {
        switch (card.state) {
            case SHOWN:
                return getString(drawn ? R.string.card_state_shown : R.string.card_state_over_limit);
            case HIDDEN:
                return getString(R.string.card_state_hidden);
            case RESIGNED:
                return getString(R.string.card_state_new_key);
            case RELABELLED:
                return getString(R.string.card_state_new_label);
            default:
                return getString(R.string.card_state_new);
        }
    }
}
