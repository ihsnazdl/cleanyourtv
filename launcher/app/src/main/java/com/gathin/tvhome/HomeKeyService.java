package com.gathin.tvhome;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserManager;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Toast;

import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Sends the remote's Home button to this launcher on remotes that emit KEYCODE_ALL_APPS for Home
 * (Xiaomi sticks and boxes). Android TV 9 routes that key only to the system-image launcher, so once
 * the stock launcher is disabled the button does nothing. Every other key passes through untouched.
 *
 * With stock_home_redirect set, it also sends the stock launcher's home screen back here, for firmware that turns
 * that launcher on again after it was disabled (XGIMI's xrmservice does, on its own remote keys), or that cannot be
 * disabled at all, and a short press of Home opens this launcher even when the stock home is already on screen.
 *
 * With power_on_home set, a Live TV window (live_tv_package) that the firmware opens by itself at power-on is sent
 * back here too, until the first key press after boot or after the screen turns on (Changhong / Homwee boards).
 * With power_on_home_always set, Home comes up at every power-on whatever is in front, for TVs that resume their
 * last source: a Philips back on an HDMI input sends no window event until the input has a picture.
 *
 * With home_long_press_home set, it takes every Home press, so one held past the long-press timeout opens this launcher
 * instead of Android's ALL_APPS action, which nothing answers once the stock launcher is disabled (Philips TPM191E).
 * An app_keys hold entry for Home (hold:KEYCODE_HOME:notifications) then runs on a held press, and a tap still opens Home
 * (or runs Home's own tap entry, when app_keys has one).
 *
 * Enable over adb:
 *   settings put secure enabled_accessibility_services com.gathin.tvhome/.HomeKeyService
 *   settings put secure accessibility_enabled 1
 */
public class HomeKeyService extends AccessibilityService {

    /** restore_key_services was on when the config was read: this helper is noted for ServiceRepair. */
    private boolean repairRecord;
    /** Remote buttons that should open Settings (config.xml, settings_key_scancodes and settings_key_keycodes). */
    private int[] settingsScancodes = new int[0];
    private int[] settingsKeycodes = new int[0];
    private boolean settingsPanel;
    private boolean settingsClearTask;
    /** consume_volume_keys: Volume Up/Down go to VolumeKeys instead of on to the firmware. */
    private boolean consumeVolumeKeys;
    /** app_keys, the same maps InputKeyService reads, for setups that run only this service. */
    private Map<Integer, String> appKeys = Collections.emptyMap();
    private Map<Integer, String> appScancodes = Collections.emptyMap();
    private Map<Integer, String> holdAppKeys = Collections.emptyMap();
    private Map<Integer, String> holdAppScancodes = Collections.emptyMap();

    /** Waits for the user to unlock when Android binds this service at boot; null once the config is read. */
    private BroadcastReceiver unlockReceiver;
    /** The stock launcher's HOME activities (stock_home_redirect), disabled ones included. */
    private final Set<String> stockHome = new HashSet<>();
    /** Categories a vendor home may declare instead of CATEGORY_HOME; Coocaa OS uses the last two (#1351). */
    static final String[] STOCK_HOME_CATEGORIES = {
            Intent.CATEGORY_HOME,
            "android.intent.category.HOME.CC",
            "android.intent.category.HOME.CC_MAIN",
    };
    /** stock_home_redirect, the stock launcher's package. */
    private String stockHomePackage = "";
    /** Until this uptime a stock home window is one opened on purpose (voice search results), not a revived home. */
    private long stockDeepLinkUntil;
    /** power_on_home: the Live TV package to send back to Home, empty when off; armed until this uptime or a key. */
    private String powerOnLiveTv = "";
    private long powerOnUntil;
    /** home_long_press_home: this service takes every Home press, held ones included. */
    private boolean homeLongPressHome;
    /** app_keys "front:" entries; the package in front goes to RemoteKeys.frontPackage, for both helpers. */
    private Map<Integer, String> frontAppKeys = Collections.emptyMap();
    private Map<Integer, String> frontAppScancodes = Collections.emptyMap();
    /** power_on_home_always: Home at every power-on, not only over Live TV. */
    private boolean powerOnAlways;
    /** power_on_home: re-arms after the screen turns on; null unless the key is on. */
    private BroadcastReceiver screenOnReceiver;
    /** Stops key filtering while a game controller is connected or after a volume change; null unless gamepad_passthrough or volume_pauses_filter, and key_filter, or before the unlock. */
    private GamepadPassthrough gamepads;
    /** Screen-off receiver while guard_off_in_standby is set; null otherwise. */
    private BroadcastReceiver standbyExit;
    /** disableSelf is how this service leaves for standby, not the user turning it off. */
    private boolean steppingOut;
    /** The bound helper, so the opt-in broadcast can arm it without waiting for a new connection. */
    static HomeKeyService running;
    /** true: Restart row opens com.android.tv.settings About page instead of GLOBAL_ACTION_POWER_DIALOG (#4932). */
    static boolean powerMenuViaSettings;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        running = this;
        settingsScancodes = getResources().getIntArray(R.array.settings_key_scancodes);
        // The service is directBootAware: Android 11 skips a service that is not while the user is still
        // locked at boot, writes accessibility_enabled=0 and, on TCL G03 firmware, never binds it after the
        // unlock. Config.load reads credential-protected storage, so wait for the unlock before reading it.
        UserManager users = getSystemService(UserManager.class);
        if (users.isUserUnlocked()) {
            loadConfig();
            return;
        }
        unlockReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                stopWaitingForUnlock();
                loadConfig();
            }
        };
        registerReceiver(unlockReceiver, new IntentFilter(Intent.ACTION_USER_UNLOCKED));
        // The unlock may have happened between the check and the registration.
        if (users.isUserUnlocked()) {
            stopWaitingForUnlock();
            loadConfig();
        }
    }

    private void stopWaitingForUnlock() {
        if (unlockReceiver == null) return;
        unregisterReceiver(unlockReceiver);
        unlockReceiver = null;
    }

    /** The opt-in broadcast: arm this binding now, or drop the receiver if the opt-in was turned off. */
    static void applyStandbyOptIn() {
        HomeKeyService service = running;
        if (service == null) return;
        if (GuardKeep.offInStandby(service)) service.armStandbyExit();
        else service.disarmStandbyExit();
    }

    @Override
    public void onDestroy() {
        if (running == this) running = null;
        handler.removeCallbacks(recheckRedirect);
        handler.removeCallbacks(stockHomeBack);
        RemoteKeys.frontPackage = "";
        RemoteKeys.release(this);
        stopWaitingForUnlock();
        if (screenOnReceiver != null) unregisterReceiver(screenOnReceiver);
        if (standbyExit != null) {
            try {
                unregisterReceiver(standbyExit);
            } catch (RuntimeException ignored) {
            }
            standbyExit = null;
        }
        if (gamepads != null) gamepads.stop();
        if (consumeVolumeKeys) VolumeKeys.stop();
        if (InputKeyService.running == null) removeMouseCursor();
        super.onDestroy();
    }

    /** Some TCL boards never wake from the remote while this helper stays bound with the screen off. */
    private void armStandbyExit() {
        if (standbyExit != null || !GuardKeep.offInStandby(this)) return;
        standbyExit = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (!Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) return;
                leaveForStandby();
            }
        };
        registerReceiver(standbyExit, new IntentFilter(Intent.ACTION_SCREEN_OFF));
        PowerManager power = getSystemService(PowerManager.class);
        if (power != null && !power.isInteractive()) leaveForStandby();
    }

    private void disarmStandbyExit() {
        if (standbyExit == null) return;
        try {
            unregisterReceiver(standbyExit);
        } catch (RuntimeException ignored) {
        }
        standbyExit = null;
    }

    private void leaveForStandby() {
        steppingOut = true;
        GuardKeep.stepOut(this);
    }

    private void loadConfig() {
        // Ensure Web Remote (:8765) & UDP discovery (:8766) stay alive even if Home Activity isn't open
        TvWebRemoteServer.ensureStarted(this);
        // Keycodes and the panel choice can also come from a theme; theme.sh restarts this service.
        Config config = Config.load(this);
        // restore_key_services: note that this helper runs, so Home can put it back after a force stop. Here, not
        // in onServiceConnected: the note is in credential-protected storage too, readable only after the unlock.
        repairRecord = config.restoreKeyServices;
        if (repairRecord) ServiceRepair.connected(this, getClass());
        settingsKeycodes = config.settingsKeycodes;
        settingsPanel = config.settingsKeyPanel;
        settingsClearTask = config.settingsKeyClearTask;
        consumeVolumeKeys = config.consumeVolumeKeys;
        appKeys = RemoteKeys.parseAppKeys(config.appKeys);
        appScancodes = RemoteKeys.parseAppScancodes(config.appKeys);
        RemoteKeys.applyKeyFilter(this, config.keyFilter);
        homeLongPressHome = config.homeLongPressHome;
        frontAppKeys = RemoteKeys.parseFrontAppKeys(config.appKeys);
        frontAppScancodes = RemoteKeys.parseFrontAppScancodes(config.appKeys);
        boolean watchFront = !frontAppKeys.isEmpty() || !frontAppScancodes.isEmpty();
        stockHome.clear();
        stockHomePackage = config.stockHomeRedirect;
        if (!config.stockHomeRedirect.isEmpty()) {
            // Coocaa OS declares its home under HOME.CC / HOME.CC_MAIN and never under CATEGORY_HOME, so a
            // CATEGORY_HOME-only lookup comes back empty and the whole redirect silently does nothing (#1351).
            for (String category : STOCK_HOME_CATEGORIES) {
                Intent home = new Intent(Intent.ACTION_MAIN).addCategory(category).setPackage(config.stockHomeRedirect);
                for (ResolveInfo ri : getPackageManager().queryIntentActivities(home, PackageManager.MATCH_DISABLED_COMPONENTS)) {
                    stockHome.add(ri.activityInfo.name);
                }
            }
            // The activity the firmware actually shows at boot may declare no home category at all; on Coocaa
            // it is named only by persist.service.homepage.cls, paired with persist.service.homepage.pkg
            // (#1351). Add it only when that package is the stock package: the class itself
            // (com.coocaa.homepage.vast.HomePageActivity) does not start with the stock package
            // (com.tianci.movieplatform), so a class-prefix check would miss it.
            String bootHome = bootHomeActivity(
                    systemProperty("persist.service.homepage.pkg"),
                    systemProperty("persist.service.homepage.cls"),
                    config.stockHomeRedirect);
            if (!bootHome.isEmpty()) stockHome.add(bootHome);
        }
        // power_on_home, off by default. Not with boot_to_live_tv, or with Live TV picked as the Open on start app:
        // those open Live TV on purpose at boot.
        String openOnStart = OpenOnStart.effective(this, config.bootToLiveTv, config.liveTvPackage);
        powerOnLiveTv = config.powerOnHome && !config.liveTvPackage.equals(openOnStart)
                ? config.liveTvPackage : "";
        powerOnAlways = config.powerOnHomeAlways && openOnStart.isEmpty();
        if (!powerOnLiveTv.isEmpty() || powerOnAlways) {
            armPowerOnHome();
        } else if (screenOnReceiver != null) {
            unregisterReceiver(screenOnReceiver);
            screenOnReceiver = null;
            powerOnUntil = 0;
        }
        // Subscribe to lightweight focus/click/window events for instant phone Auto-Keyboard detection
        // on TV search bars (zero CPU when idle — fires only on real D-pad/click/window transitions).
        AccessibilityServiceInfo info = getServiceInfo();
        if (info != null) {
            info.eventTypes |= AccessibilityEvent.TYPE_VIEW_FOCUSED
                    | AccessibilityEvent.TYPE_VIEW_CLICKED
                    | AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED;
            info.flags |= AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
                    | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
            // setServiceInfo() rewrites flags and drops the XML's flagRequestFilterKeyEvents, so a
            // key_filter build that also uses a window-watching redirect loses key filtering (gear/app
            // keys stop reaching the helper). Re-assert the filter flag here when key_filter is on.
            if (config.keyFilter) info.flags |= AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
            setServiceInfo(info);
        }
        if (!stockHome.isEmpty() || !powerOnLiveTv.isEmpty()) probeAtBoot();
        armStandbyExit();
        holdAppKeys = RemoteKeys.parseHoldAppKeys(config.appKeys);
        holdAppScancodes = RemoteKeys.parseHoldAppScancodes(config.appKeys);
        // gamepad_passthrough and volume_pauses_filter, off by default.
        if (gamepads == null) gamepads = GamepadPassthrough.start(this, config);
    }

    /** A tap's target: the "front:" entry while the button's own app is already in front, else the usual one. */
    private String inFront(Map<Integer, String> keys, Map<Integer, String> front, int code) {
        return RemoteKeys.tap(keys.get(code), front.get(code));
    }

    private boolean isSettingsScancode(KeyEvent event) {
        for (int code : settingsScancodes) if (event.getScanCode() == code) return true;
        return false;
    }

    private boolean isSettingsKey(KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.KEYCODE_SETTINGS) return true;
        if (isSettingsScancode(event)) return true;
        for (int code : settingsKeycodes) if (event.getKeyCode() == code) return true;
        return false;
    }

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        // power_on_home: the first key after power-on hands the TV to the user (power and wake keys don't count).
        if (powerOnUntil != 0 && event.getAction() == KeyEvent.ACTION_DOWN
                && event.getKeyCode() != KeyEvent.KEYCODE_POWER && event.getKeyCode() != KeyEvent.KEYCODE_WAKEUP) {
            powerOnUntil = 0;
        }
        if (consumeVolumeKeys && VolumeKeys.handle(this, event)) return true;
        // A scancode entry is more specific than any keycode, so it goes first.
        if (RemoteKeys.handle(this, event, inFront(appScancodes, frontAppScancodes, event.getScanCode()),
                holdAppScancodes.get(event.getScanCode()))) return true;
        // A keycode app_keys entry with a tap target wins over the Settings keycodes (InputKeyService opens it too, and
        // RemoteKeys answers a press once), but not over a button named in settings_key_scancodes. A hold-only entry
        // leaves the tap to Settings and still runs its hold, and with home_long_press_home one on Home leaves the tap to Home.
        boolean settingsKey = isSettingsKey(event);
        String tap = inFront(appKeys, frontAppKeys, event.getKeyCode());
        String hold = holdAppKeys.get(event.getKeyCode());
        boolean homeHold = holdOnlyHome(homeLongPressHome, event.getKeyCode(), tap, hold);
        if (!homeHold && (!settingsKey || (tap != null && !isSettingsScancode(event)))
                && RemoteKeys.handle(this, event, tap, hold)) {
            return true;
        }
        // The stock launcher handled the remote's Settings button; with it disabled the button does nothing.
        if (settingsKey) {
            RemoteKeys.handle(this, event, null, hold);
            boolean held = hold != null && event.getEventTime() - event.getDownTime() >= RemoteKeys.HOLD_MS;
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled() && !held) {
                Intent open = settingsPanel ? new Intent(this, QuickSettingsActivity.class)
                        : SystemSettings.intent(this, Settings.ACTION_SETTINGS);
                // settings_key_clear_task: on MediaTek boards KEYCODE_SETTINGS is also a global key that opens Display &
                // Sound in the Settings task before this helper sees it; cleared, Back from Settings goes Home, not there.
                if (settingsClearTask && !settingsPanel) open.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK);
                try {
                    startActivity(open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (ActivityNotFoundException | SecurityException unavailable) {
                    Toast.makeText(this, R.string.not_available, Toast.LENGTH_SHORT).show();
                }
            }
            return true;
        }
        // home_long_press_home: Android never sees the Home key, so a held press cannot turn into ALL_APPS. A hold-only
        // app_keys entry runs on a held press instead (the system's panel, say), and a tap opens Home as before. Which
        // of the two a press was is RemoteKeys' answer: the event's own down time can be another key's, and an UP sent
        // before HOLD_MS can arrive after the hold ran.
        if (homeLongPressHome && event.getKeyCode() == KeyEvent.KEYCODE_HOME) {
            if (homeHold) {
                RemoteKeys.handle(this, event, null, hold);
                if (RemoteKeys.held(event)) return true;
            }
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) openHome();
            return true;
        }
        if (event.getKeyCode() == KeyEvent.KEYCODE_HOME && !stockHome.isEmpty()) {
            redirectHomeKey(event);
            return false;
        }
        if (event.getKeyCode() != KeyEvent.KEYCODE_ALL_APPS) return false;
        if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) openHome();
        return true;
    }

    private static volatile String activeForegroundPkg = "";

    static void setActiveForegroundPkg(String pkg) {
        if (pkg != null && !pkg.isEmpty()) activeForegroundPkg = pkg;
    }

    static String getActiveForegroundPkg() {
        return activeForegroundPkg == null ? "" : activeForegroundPkg;
    }

    static boolean isLiveTvAppForeground(Context ctx) {
        return !getForegroundLiveTvPkg(ctx).isEmpty();
    }

    static String getForegroundLiveTvPkg(Context ctx) {
        String p = activeForegroundPkg;
        HomeKeyService svc = running;
        if (svc != null) {
            android.view.accessibility.AccessibilityNodeInfo root = null;
            try {
                root = svc.getRootInActiveWindow();
                if (root != null && root.getPackageName() != null) {
                    String rp = root.getPackageName().toString();
                    if (!rp.isEmpty() && !"com.android.systemui".equals(rp) && !"android".equals(rp)
                            && !rp.contains("inputmethod") && !rp.contains("keyboard") && !rp.contains("gboard")) {
                        if (isKnownLiveTvPkg(ctx, rp)) {
                            activeForegroundPkg = rp;
                            return rp;
                        }
                        if (!rp.equals(p)) {
                            activeForegroundPkg = rp;
                            return "";
                        }
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (root != null) {
                    try { root.recycle(); } catch (Throwable ignored) {}
                }
            }
        }
        if (p == null || p.isEmpty()) return "";
        if (isKnownLiveTvPkg(ctx, p)) return p;
        return "";
    }

    static boolean isKnownLiveTvPkg(Context ctx, String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        if ("se.hedekonsult.sparkle".equals(pkg)
                || "studio.scillarium.ottnavigator".equals(pkg)
                || "ar.tvplayer.tv".equals(pkg)
                || "com.televizo.app".equals(pkg)
                || "com.google.android.tv".equals(pkg)
                || "com.android.tv".equals(pkg)
                || "com.hisense.tv.live".equals(pkg)
                || "com.tcl.tv".equals(pkg)
                || "com.sony.dtv.tvx".equals(pkg)
                || "com.xiaomi.tv.live".equals(pkg)
                || "com.mediatek.wwtv.tvcenter".equals(pkg)
                || "com.amlogic.dtvplayer".equals(pkg)
                || "com.skyworth.tv".equals(pkg)
                || "com.realtek.tv".equals(pkg)
                || "com.nst.iptvsmarterstvbox".equals(pkg)
                || "org.dtvkit.inputsource".equals(pkg)) {
            return true;
        }
        try {
            if (ctx != null) {
                Config cfg = Config.load(ctx.getApplicationContext());
                if (cfg != null && cfg.liveTvPackage != null && cfg.liveTvPackage.equals(pkg)) {
                    return true;
                }
                android.media.tv.TvInputManager tim =
                        (android.media.tv.TvInputManager) ctx.getSystemService(Context.TV_INPUT_SERVICE);
                if (tim != null) {
                    java.util.List<android.media.tv.TvInputInfo> inputs = tim.getTvInputList();
                    if (inputs != null) {
                        for (android.media.tv.TvInputInfo ti : inputs) {
                            if (ti != null && ti.getServiceInfo() != null
                                    && pkg.equals(ti.getServiceInfo().packageName)) {
                                return true;
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /** Unbound by Android: the user turned the helper off, so Home doesn't put it back (ServiceRepair). */
    @Override
    public boolean onUnbind(Intent intent) {
        RemoteKeys.release(this);
        if (repairRecord && !steppingOut) ServiceRepair.disconnected(this, getClass());
        return super.onUnbind(intent);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (cacheStage > 0) {
            stepCacheClean();
        }
        int et = event.getEventType();
        if (et == AccessibilityEvent.TYPE_VIEW_FOCUSED
                || et == AccessibilityEvent.TYPE_VIEW_CLICKED
                || et == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            scheduleInputFocusProbe(et == AccessibilityEvent.TYPE_VIEW_CLICKED);
        }
        if (et != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        // Track real foreground Activity package (ignoring toasts, volume bars, and transient system overlays)
        if (event.getPackageName() != null && event.getClassName() != null) {
            String ep = event.getPackageName().toString();
            String ec = event.getClassName().toString();
            if (!"com.android.systemui".equals(ep) && !"android".equals(ep)) {
                try {
                    getPackageManager().getActivityInfo(new ComponentName(ep, ec), 0);
                    activeForegroundPkg = ep;
                    if (!frontAppKeys.isEmpty() || !frontAppScancodes.isEmpty()) {
                        RemoteKeys.frontPackage = ep;
                    }
                } catch (PackageManager.NameNotFoundException notAnActivity) {
                    // dialog/panel/toast overlay: keep underlying app
                }
            }
        }
        // power_on_home: the firmware opened Live TV by itself at power-on, before anyone pressed a key.
        if (powerOnRedirect(powerOnLiveTv, event.getPackageName(), SystemClock.elapsedRealtime(), powerOnUntil)) {
            openHome();
            return;
        }
        // stock_home_redirect: the firmware turned the stock launcher back on and its home screen came up.
        CharSequence pkg = event.getPackageName(), cls = event.getClassName();
        if (stockHome.isEmpty() || pkg == null || cls == null) return;
        long now = SystemClock.elapsedRealtime();
        String window = pkg.toString();
        if (stockHome.contains(cls.toString())) {
            // Google TV shows voice search results in launcherx's HomeActivity, reached through the Assistant and
            // launcherx's own LauncherDeepLink; sending that back here lost the results. Such a window stays.
            boolean onPurpose = deepLinked(now, stockDeepLinkUntil);
            // launcherx reports HomeActivity two or three times as the results page settles; the whole burst stays,
            // and a later one (Home pressed on the results page) is sent back as usual.
            if (onPurpose) stockDeepLinkUntil = Math.min(stockDeepLinkUntil, now + DEEP_LINK_BURST_MS);
            handler.removeCallbacks(stockHomeBack);
            if (onPurpose) {
                // The results page is what the person asked for: no second look either.
                otherWindowSinceRedirect = true;
            } else {
                // Not at once: the Assistant can bring the stock home up a few ms before the app it was asked to
                // open (YouTube), and Home started then would cover that app. Another app's screen in between
                // cancels it.
                handler.postDelayed(stockHomeBack, STOCK_HOME_DELAY_MS);
            }
        } else if (opensStockHome(window, stockHomePackage) && (ASSISTANT_PACKAGE.equals(window) || isActivity(pkg, cls))) {
            stockDeepLinkUntil = now + DEEP_LINK_WINDOW_MS;
            handler.removeCallbacks(stockHomeBack);
            otherWindowSinceRedirect = true;
        } else if (!isOwnHome(pkg, cls) && !isStockHomePanel(pkg, cls)) {
            // Any other window (an app, a panel, the quick panel): the person moved on, so no second look.
            otherWindowSinceRedirect = true;
            // Only another app's screen cancels a pending redirect. Panels closing do not: TV Settings sends a
            // window event for its last pane about 100 ms after the stock home is already up.
            if (!stockHomePackage.equals(window) && isActivity(pkg, cls)) handler.removeCallbacks(stockHomeBack);
        }
    }

    /** stock_home_redirect after STOCK_HOME_DELAY_MS, unless another app's screen came up meanwhile. */
    private final Runnable stockHomeBack = this::redirectFromStockHome;
    static final long STOCK_HOME_DELAY_MS = 150L;
    /** The Google TV Assistant (voice search), which hands its results to the stock launcher. */
    static final String ASSISTANT_PACKAGE = "com.google.android.katniss";
    /** How long after the Assistant or a stock launcher deep link its home window still counts as opened on purpose. */
    static final long DEEP_LINK_WINDOW_MS = 5_000L;
    /** After the first stock home window opened on purpose, how long its repeats still count as the same opening. */
    static final long DEEP_LINK_BURST_MS = 1_500L;

    /** A window from the Assistant, or from the stock launcher itself (its deep link trampoline). */
    static boolean opensStockHome(String pkg, String stockHomePackage) {
        return ASSISTANT_PACKAGE.equals(pkg) || stockHomePackage.equals(pkg);
    }

    static boolean deepLinked(long now, long deepLinkUntil) {
        return now < deepLinkUntil;
    }

    private boolean isActivity(CharSequence pkg, CharSequence cls) {
        try {
            getPackageManager().getActivityInfo(new ComponentName(pkg.toString(), cls.toString()), 0);
            return true;
        } catch (PackageManager.NameNotFoundException notAnActivity) {
            return false;
        }
    }

    /** A view or dialog of the stock launcher, not one of its activities: its home screen is still what is in front. */
    private boolean isStockHomePanel(CharSequence pkg, CharSequence cls) {
        return pkg != null && cls != null && stockHomePackage.contentEquals(pkg) && !isActivity(pkg, cls);
    }

    private boolean isOwnHome(CharSequence pkg, CharSequence cls) {
        return pkg != null && cls != null && getPackageName().contentEquals(pkg)
                && MainActivity.class.getName().contentEquals(cls);
    }

    /** stock_home_redirect: how long after a redirect the helper looks again, and how many times at most. */
    static final long REDIRECT_RECHECK_MS = 1200L;
    static final int REDIRECT_RECHECKS = 2;
    private int rechecksLeft;
    private boolean otherWindowSinceRedirect;
    private final Runnable recheckRedirect = this::recheckRedirect;

    /** stock_home_redirect: open this launcher, then look again shortly after. Google TV's launcherx restarts its
     *  own home screen when it has been in the background for a while ("Background timeout reached, starting home
     *  intent"), a few milliseconds after the Home key brought it up; that start can land just after the redirect
     *  and before this launcher's window is active, and then no window event comes for it (Sony XR-55X90K). */
    private void redirectFromStockHome() {
        if (running != this) return; // the Home key's delayed post, after onDestroy
        otherWindowSinceRedirect = false;
        rechecksLeft = REDIRECT_RECHECKS;
        openHome();
        handler.removeCallbacks(recheckRedirect);
        handler.postDelayed(recheckRedirect, REDIRECT_RECHECK_MS);
    }

    private void recheckRedirect() {
        if (!redirectAgain(MainActivity.inFront, otherWindowSinceRedirect, rechecksLeft)) return;
        rechecksLeft--;
        openHome();
        handler.postDelayed(recheckRedirect, REDIRECT_RECHECK_MS);
    }

    /** Again only while Home is not in front and nothing but the stock home or Home itself came up meanwhile. */
    static boolean redirectAgain(boolean homeInFront, boolean otherWindowSince, int rechecksLeft) {
        return !homeInFront && !otherWindowSince && rechecksLeft > 0;
    }

    /** How long power_on_home stays armed after the screen turns on without a reboot. */
    static final long SCREEN_ON_WINDOW_MS = 60 * 1000L;

    /** power_on_home: armed for the boot window (if this bind is part of the boot) and after every screen-on. */
    private void armPowerOnHome() {
        if (SystemClock.elapsedRealtime() < BOOT_WINDOW_MS) {
            powerOnUntil = BOOT_WINDOW_MS;
            if (powerOnAlways) handler.postDelayed(this::homeAtPowerOn, POWER_ON_ALWAYS_DELAY_MS);
        }
        if (screenOnReceiver != null) return;
        screenOnReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                powerOnUntil = SystemClock.elapsedRealtime() + SCREEN_ON_WINDOW_MS;
                if (powerOnAlways) handler.postDelayed(HomeKeyService.this::homeAtPowerOn, POWER_ON_ALWAYS_DELAY_MS);
            }
        };
        registerReceiver(screenOnReceiver, new IntentFilter(Intent.ACTION_SCREEN_ON));
    }

    /** power_on_home_always: after the firmware has brought its last source back (Philips: within 0.5 s). */
    static final long POWER_ON_ALWAYS_DELAY_MS = 800L;

    /** power_on_home_always: Home, unless a key was pressed since the screen came on (the user has the TV). */
    private void homeAtPowerOn() {
        if (stillArmed(SystemClock.elapsedRealtime(), powerOnUntil)) openHome();
    }

    static boolean stillArmed(long now, long armedUntil) {
        return now < armedUntil;
    }

    /** power_on_home: a key on Home hands the TV to the user too. With key_filter false this service sees no keys,
     *  so an input picked from the Inputs menu was sent back to Home until the window ran out. */
    static void keyOnHome() {
        HomeKeyService service = running;
        if (service == null) return;
        service.powerOnUntil = 0;
        // Home has the keys, so the redirect worked; what the key opens may send its window event late (an HDMI input).
        service.handler.removeCallbacks(service.recheckRedirect);
    }

    /** The settings menu offers Restart only while this helper is bound: it opens the system power menu. */
    static boolean canOpenPowerMenu() {
        return activeAccessibilityService() != null;
    }

    /** The system power menu (Restart, and Power off where the firmware has it); the TV asks before it acts.
     *  On firmware where GLOBAL_ACTION_POWER_DIALOG crashes SystemUI (e.g. SHIELD Android TV 11, #4932),
     *  power_menu_via_settings opens com.android.tv.settings About page instead. */
    static void openPowerMenu() {
        AccessibilityService service = activeAccessibilityService();
        if (service == null) return;
        if (powerMenuViaSettings) {
            try {
                service.startActivity(new Intent()
                        .setClassName("com.android.tv.settings", "com.android.tv.settings.about.AboutActivity")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (ActivityNotFoundException ignored) {
                service.performGlobalAction(GLOBAL_ACTION_POWER_DIALOG);
            }
        } else {
            service.performGlobalAction(GLOBAL_ACTION_POWER_DIALOG);
        }
    }

    static boolean performBack() {
        AccessibilityService service = activeAccessibilityService();
        return service != null && service.performGlobalAction(GLOBAL_ACTION_BACK);
    }

    static boolean performHome() {
        AccessibilityService service = activeAccessibilityService();
        return service != null && service.performGlobalAction(GLOBAL_ACTION_HOME);
    }

    static boolean performRecents() {
        AccessibilityService service = activeAccessibilityService();
        return service != null && service.performGlobalAction(GLOBAL_ACTION_RECENTS);
    }

    /**
     * Global Accessibility-based remote navigation fallback for dialogs, system screens,
     * and third-party apps where the launcher does not hold window focus.
     * Returns a compact status tag: "OK", "GESTURE", "HINT:<message>", or "NO_SERVICE".
     */
    static String performRemoteAction(String cmd) {
        AccessibilityService s = activeAccessibilityService();
        if (s == null) return "NO_SERVICE";
        if (cmd == null) return "HINT:Perintah kosong";

        if ("MENU".equals(cmd)) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && s.performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)) {
                return "OK";
            }
            return s.performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS) ? "OK" : "HINT:Menu tidak tersedia di aplikasi ini";
        }
        if ("RECENTS".equals(cmd)) {
            return s.performGlobalAction(GLOBAL_ACTION_RECENTS) ? "OK" : "HINT:Recents tidak tersedia";
        }

        android.view.accessibility.AccessibilityNodeInfo root = null;
        try {
            root = s.getRootInActiveWindow();
            if (root == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                java.util.List<android.view.accessibility.AccessibilityWindowInfo> wins = s.getWindows();
                if (wins != null) {
                    for (android.view.accessibility.AccessibilityWindowInfo wi : wins) {
                        if (wi != null && wi.isActive()) {
                            root = wi.getRoot();
                            if (root != null) break;
                        }
                    }
                    if (root == null) {
                        for (android.view.accessibility.AccessibilityWindowInfo wi : wins) {
                            if (wi != null && wi.isFocused()) {
                                root = wi.getRoot();
                                if (root != null) break;
                            }
                        }
                    }
                }
            }

            if ("DEL".equals(cmd)) {
                android.view.accessibility.AccessibilityNodeInfo ed = findFocusedNode(root);
                if (ed != null && ed.isEditable()) {
                    CharSequence cur = ed.getText();
                    String str = cur == null ? "" : cur.toString();
                    if (!str.isEmpty()) {
                        String next = str.substring(0, str.length() - 1);
                        android.os.Bundle args = new android.os.Bundle();
                        args.putCharSequence(
                                android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                                next);
                        if (ed.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                            return "OK";
                        }
                    }
                }
                return "HINT:Fokuskan kolom teks dulu untuk menghapus";
            }

            if ("OK".equals(cmd)) {
                android.view.accessibility.AccessibilityNodeInfo focused = findFocusedNode(root);
                if (focused != null) {
                    if (tryClickNodeOrParent(focused)) return "OK";
                    android.graphics.Rect b = new android.graphics.Rect();
                    focused.getBoundsInScreen(b);
                    if (!b.isEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        dispatchSimpleGesture(s, b.centerX(), b.centerY(), b.centerX(), b.centerY(), 60L);
                        return "GESTURE";
                    }
                }
                if (mouseVisible) {
                    return mouseClick() ? "OK" : "HINT:Gunakan tab Mouse untuk layar ini";
                }
                return "HINT:Gunakan tab Mouse untuk menekan elemen di aplikasi ini";
            }

            if (cmd.length() == 1 && cmd.charAt(0) >= '0' && cmd.charAt(0) <= '9') {
                android.view.accessibility.AccessibilityNodeInfo ed = findFocusedNode(root);
                if (ed != null && ed.isEditable()) {
                    CharSequence cur = ed.getText();
                    String next = (cur == null ? "" : cur.toString()) + cmd;
                    android.os.Bundle args = new android.os.Bundle();
                    args.putCharSequence(
                            android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                            next);
                    if (ed.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                        return "OK";
                    }
                }
                return "HINT:Fokuskan kolom teks untuk angka (STB v4.6 memblokir tombol angka global)";
            }

            int dir = 0;
            if ("UP".equals(cmd) || "CH_UP".equals(cmd)) dir = android.view.View.FOCUS_UP;
            else if ("DOWN".equals(cmd) || "CH_DOWN".equals(cmd)) dir = android.view.View.FOCUS_DOWN;
            else if ("LEFT".equals(cmd)) dir = android.view.View.FOCUS_LEFT;
            else if ("RIGHT".equals(cmd)) dir = android.view.View.FOCUS_RIGHT;
            if (dir == 0) {
                return "HINT:Tombol ini butuh dukungan Remote eksternal (STB v4.6)";
            }

            boolean isChannel = "CH_UP".equals(cmd) || "CH_DOWN".equals(cmd);
            if (!isChannel && root != null) {
                android.view.accessibility.AccessibilityNodeInfo focused = findFocusedNode(root);
                if (focused != null) {
                    android.view.accessibility.AccessibilityNodeInfo target = null;
                    try {
                        target = focused.focusSearch(dir);
                    } catch (Throwable ignored) {}
                    if (target != null) {
                        if (target.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_FOCUS)
                                || target.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)) {
                            return "OK";
                        }
                    }
                    // Try scrolling ancestor container in the requested direction
                    int scrollAct = (dir == android.view.View.FOCUS_DOWN || dir == android.view.View.FOCUS_RIGHT)
                            ? android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                            : android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;
                    android.view.accessibility.AccessibilityNodeInfo cur = focused;
                    for (int d = 0; d < 6 && cur != null; d++) {
                        if (cur.isScrollable() && cur.performAction(scrollAct)) return "OK";
                        cur = cur.getParent();
                    }
                } else {
                    // Nothing focused yet: move focus to first focusable node
                    android.view.accessibility.AccessibilityNodeInfo first = findFirstFocusable(root, 0, new int[]{0});
                    if (first != null && first.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_FOCUS)) {
                        return "OK";
                    }
                }
            }

            // Fallback: try scrolling a container matching direction (horizontal for LEFT/RIGHT, vertical for UP/DOWN)
            if (root != null) {
                boolean wantHoriz = (dir == android.view.View.FOCUS_LEFT || dir == android.view.View.FOCUS_RIGHT);
                int scrollAct = (dir == android.view.View.FOCUS_DOWN || dir == android.view.View.FOCUS_RIGHT || "CH_DOWN".equals(cmd))
                        ? android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        : android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;
                android.view.accessibility.AccessibilityNodeInfo sc = findScrollableForAxis(root, wantHoriz, 0, new int[]{0});
                if (sc == null) sc = findFirstScrollable(root, 0, new int[]{0});
                if (sc != null && sc.performAction(scrollAct)) return "OK";
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                android.util.DisplayMetrics dm = s.getResources().getDisplayMetrics();
                float cx = dm.widthPixels * 0.5f;
                float cy = dm.heightPixels * 0.5f;
                float dx = dm.widthPixels * 0.28f;
                float dy = dm.heightPixels * 0.28f;
                if (dir == android.view.View.FOCUS_UP) dispatchSimpleGesture(s, cx, cy - dy * 0.5f, cx, cy + dy, 210L);
                else if (dir == android.view.View.FOCUS_DOWN) dispatchSimpleGesture(s, cx, cy + dy * 0.5f, cx, cy - dy, 210L);
                else if (dir == android.view.View.FOCUS_LEFT) dispatchSimpleGesture(s, cx - dx * 0.5f, cy, cx + dx, cy, 210L);
                else if (dir == android.view.View.FOCUS_RIGHT) dispatchSimpleGesture(s, cx + dx * 0.5f, cy, cx - dx, cy, 210L);
                return "GESTURE";
            }
            return "HINT:Gunakan tab Mouse untuk aplikasi ini";
        } catch (Throwable t) {
            return "HINT:Aplikasi membatasi navigasi aksesibilitas. Gunakan tab Mouse.";
        } finally {
            if (root != null) {
                try { root.recycle(); } catch (Throwable ignored) {}
            }
        }
    }

    static void suppressInputRetrigger(long durationMs) {
        synchronized (INPUT_FOCUS_LOCK) {
            suppressRetriggerUntilMs = SystemClock.uptimeMillis() + Math.max(500L, durationMs);
        }
    }

    static boolean inputTextToFocusedNode(String text) {
        return inputTextToFocusedNode(text, false);
    }

    static boolean inputTextToFocusedNode(String text, boolean submit) {
        AccessibilityService s = activeAccessibilityService();
        if (s == null || text == null) return false;
        suppressInputRetrigger(2000L);
        java.util.List<android.view.accessibility.AccessibilityNodeInfo> roots = new java.util.ArrayList<>();
        try {
            android.view.accessibility.AccessibilityNodeInfo active = s.getRootInActiveWindow();
            if (active != null) roots.add(active);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                java.util.List<android.view.accessibility.AccessibilityWindowInfo> wins = s.getWindows();
                if (wins != null) {
                    for (android.view.accessibility.AccessibilityWindowInfo wi : wins) {
                        if (wi != null && wi.getType() == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) {
                            android.view.accessibility.AccessibilityNodeInfo r = wi.getRoot();
                            if (r != null) roots.add(r);
                        }
                    }
                }
            }
            android.view.accessibility.AccessibilityNodeInfo ed = null;
            for (android.view.accessibility.AccessibilityNodeInfo r : roots) {
                android.view.accessibility.AccessibilityNodeInfo f = findFocusedNode(r);
                if (f != null && isNodeEditableInput(f, true)) {
                    ed = f;
                    break;
                }
                if (f != null) {
                    android.view.accessibility.AccessibilityNodeInfo childEd = findSearchChildEditable(f);
                    if (childEd != null) {
                        ed = childEd;
                        break;
                    }
                }
            }
            if (ed == null) {
                for (android.view.accessibility.AccessibilityNodeInfo r : roots) {
                    ed = findFirstEditable(r, 0, new int[]{0}, false);
                    if (ed != null) break;
                }
            }
            if (ed == null) {
                for (android.view.accessibility.AccessibilityNodeInfo r : roots) {
                    ed = findFirstEditable(r, 0, new int[]{0}, true);
                    if (ed != null) break;
                }
            }
            if (ed == null) return false;
            ed.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK);
            ed.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_FOCUS);
            android.os.Bundle args = new android.os.Bundle();
            args.putCharSequence(
                    android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    text);
            boolean ok = ed.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, args);
            if (ok && submit) {
                boolean submitted = false;
                if (Build.VERSION.SDK_INT >= 30) {
                    submitted = ed.performAction(
                            android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId());
                }
                if (!submitted) {
                    submitted = tryClickImeOrAppSubmitButton(s, roots);
                }
                if (!submitted) {
                    AtvRemoteV2.sendKey(KeyEvent.KEYCODE_ENTER);
                }
            }
            return ok;
        } catch (Throwable ignored) {
            return false;
        } finally {
            for (android.view.accessibility.AccessibilityNodeInfo r : roots) {
                try { r.recycle(); } catch (Throwable ignored) {}
            }
        }
    }

    static boolean clearFocusedInputNode() {
        return inputTextToFocusedNode("", false);
    }

    private static boolean tryClickImeOrAppSubmitButton(
            AccessibilityService s,
            java.util.List<android.view.accessibility.AccessibilityNodeInfo> appRoots) {
        // 1. First look inside any visible on-screen IME window (Gboard / Leanback Keyboard Search/Enter/Done key)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            try {
                java.util.List<android.view.accessibility.AccessibilityWindowInfo> wins = s.getWindows();
                if (wins != null) {
                    for (android.view.accessibility.AccessibilityWindowInfo wi : wins) {
                        if (wi != null && wi.getType() == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                            android.view.accessibility.AccessibilityNodeInfo imeRoot = wi.getRoot();
                            if (imeRoot != null) {
                                try {
                                    if (clickSubmitCandidate(imeRoot, 0, new int[]{0}, true)) return true;
                                } finally {
                                    try { imeRoot.recycle(); } catch (Throwable ignored) {}
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        // 2. Otherwise look for an explicit Search / Go / Submit button in the active app window
        for (android.view.accessibility.AccessibilityNodeInfo r : appRoots) {
            if (clickSubmitCandidate(r, 0, new int[]{0}, false)) return true;
        }
        return false;
    }

    private static boolean clickSubmitCandidate(
            android.view.accessibility.AccessibilityNodeInfo node, int depth, int[] seen, boolean isIme) {
        if (node == null || depth > 12 || seen[0] > 180) return false;
        seen[0]++;
        if (node.isVisibleToUser() && node.isClickable() && node.isEnabled() && !node.isEditable()) {
            String t = node.getText() == null ? "" : node.getText().toString().trim().toLowerCase(java.util.Locale.ROOT);
            String cd = node.getContentDescription() == null ? "" : node.getContentDescription().toString().trim().toLowerCase(java.util.Locale.ROOT);
            String id = node.getViewIdResourceName() == null ? "" : node.getViewIdResourceName().toLowerCase(java.util.Locale.ROOT);
            boolean match = isIme
                    ? (cd.equals("search") || cd.equals("telusuri") || cd.equals("cari") || cd.equals("go")
                            || cd.equals("enter") || cd.equals("done") || cd.equals("selesai")
                            || cd.equals("next") || cd.equals("berikutnya") || cd.equals("send") || cd.equals("kirim")
                            || t.equals("search") || t.equals("cari") || t.equals("go") || t.equals("done")
                            || t.equals("enter") || t.equals("next") || id.contains("action_key") || id.contains("key_pos_ime_action"))
                    : (id.contains("search_go_btn") || id.contains("search_submit") || id.contains("btn_search")
                            || t.equals("cari") || t.equals("search") || t.equals("telusuri")
                            || cd.equals("submit query") || cd.equals("kirim pencarian"));
            if (match && node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)) {
                return true;
            }
        }
        int n = node.getChildCount();
        for (int i = 0; i < n; i++) {
            if (clickSubmitCandidate(node.getChild(i), depth + 1, seen, isIme)) return true;
        }
        return false;
    }

    // ---- Real-time TV Search Bar / Editable Input Focus Watcher (for Web & APK Auto-Keyboard) ----
    private static final Object INPUT_FOCUS_LOCK = new Object();
    private static boolean inputActive;
    private static int inputSeq;
    private static String inputPkg = "";
    private static String inputApp = "";
    private static String inputHint = "";
    private static String inputText = "";
    private static boolean inputPassword;
    private static boolean inputImeVisible;
    private static String lastInputFieldKey = "";
    private static long lastInputTriggerMs;
    private static long suppressRetriggerUntilMs;
    private static long lastProbeUptimeMs;
    private static final java.util.Map<String, String> APP_LABEL_CACHE = new java.util.concurrent.ConcurrentHashMap<>();

    private boolean pendingExplicitClick;
    private final Runnable inputProbeTask = () -> {
        boolean click = pendingExplicitClick;
        pendingExplicitClick = false;
        probeEditableFocusNow(click);
    };

    private void scheduleInputFocusProbe(boolean explicitClick) {
        if (explicitClick) pendingExplicitClick = true;
        long now = SystemClock.uptimeMillis();
        handler.removeCallbacks(inputProbeTask);
        long delay = (now - lastProbeUptimeMs < 110L) ? 110L : 25L;
        handler.postDelayed(inputProbeTask, delay);
    }

    private static boolean isNodeEditableInput(android.view.accessibility.AccessibilityNodeInfo n, boolean allowCovered) {
        if (n == null) return false;
        if (!allowCovered && !n.isVisibleToUser()) return false;
        if (n.isEditable()) return true;
        CharSequence cls = n.getClassName();
        if (cls != null) {
            String cs = cls.toString();
            if (cs.contains("EditText") || cs.contains("AutoCompleteTextView")
                    || cs.contains("SearchEditText") || cs.contains("SearchAutoComplete")) {
                return true;
            }
        }
        return false;
    }

    private static android.view.accessibility.AccessibilityNodeInfo findSearchChildEditable(
            android.view.accessibility.AccessibilityNodeInfo node) {
        if (node == null) return null;
        CharSequence cls = node.getClassName();
        String cs = cls == null ? "" : cls.toString().toLowerCase(java.util.Locale.ROOT);
        String id = node.getViewIdResourceName() == null ? "" : node.getViewIdResourceName().toLowerCase(java.util.Locale.ROOT);
        if (cs.contains("search") || id.contains("search") || id.contains("query") || id.contains("input")) {
            return findFirstEditable(node, 0, new int[]{0});
        }
        return null;
    }

    private static String resolveAppLabel(Context ctx, String pkg) {
        if (pkg == null || pkg.isEmpty()) return "TV";
        String cached = APP_LABEL_CACHE.get(pkg);
        if (cached != null) return cached;
        String lbl = pkg;
        try {
            PackageManager pm = ctx.getPackageManager();
            CharSequence cs = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0));
            if (cs != null && cs.length() > 0) lbl = cs.toString().trim();
        } catch (Throwable ignored) {}
        if (APP_LABEL_CACHE.size() < 120) APP_LABEL_CACHE.put(pkg, lbl);
        return lbl;
    }

    static void probeEditableFocusStatic() {
        HomeKeyService s = running;
        if (s != null) s.probeEditableFocusNow(false);
    }

    private void probeEditableFocusNow(boolean explicitClick) {
        lastProbeUptimeMs = SystemClock.uptimeMillis();
        java.util.List<android.view.accessibility.AccessibilityNodeInfo> roots = new java.util.ArrayList<>();
        boolean imeVisible = false;
        String frontPkg = "";
        try {
            android.view.accessibility.AccessibilityNodeInfo active = getRootInActiveWindow();
            if (active != null) {
                roots.add(active);
                if (active.getPackageName() != null) frontPkg = active.getPackageName().toString();
            }
            int screenH = 1080;
            try { screenH = getResources().getDisplayMetrics().heightPixels; } catch (Throwable ignored) {}
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                java.util.List<android.view.accessibility.AccessibilityWindowInfo> wins = getWindows();
                if (wins != null) {
                    for (android.view.accessibility.AccessibilityWindowInfo wi : wins) {
                        if (wi == null) continue;
                        int wt = wi.getType();
                        if (wt == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                            android.graphics.Rect wb = new android.graphics.Rect();
                            wi.getBoundsInScreen(wb);
                            android.view.accessibility.AccessibilityNodeInfo ir = wi.getRoot();
                            try {
                                if (ir != null && ir.isVisibleToUser() && ir.getChildCount() > 0
                                        && !wb.isEmpty() && wb.height() > 100
                                        && wb.bottom > 0 && wb.top < screenH) {
                                    imeVisible = true;
                                }
                            } finally {
                                if (ir != null) { try { ir.recycle(); } catch (Throwable ignored) {} }
                            }
                        } else if (wt == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) {
                            android.view.accessibility.AccessibilityNodeInfo r = wi.getRoot();
                            if (r != null) {
                                roots.add(r);
                                if (frontPkg.isEmpty() && r.getPackageName() != null) {
                                    frontPkg = r.getPackageName().toString();
                                }
                            }
                        }
                    }
                }
            }

            android.view.accessibility.AccessibilityNodeInfo ed = null;
            for (android.view.accessibility.AccessibilityNodeInfo r : roots) {
                android.view.accessibility.AccessibilityNodeInfo f = findFocusedNode(r);
                if (f != null) {
                    if (isNodeEditableInput(f, imeVisible)) {
                        ed = f;
                        break;
                    }
                    android.view.accessibility.AccessibilityNodeInfo childEd = findSearchChildEditable(f);
                    if (childEd != null) {
                        ed = childEd;
                        break;
                    }
                }
            }
            // If TV on-screen IME keyboard is open (e.g. YouTube TV / Play Store / bottom EditText covered by IME),
            // grab the app's editable node even if the IME temporarily covers it on screen.
            if (ed == null && imeVisible) {
                for (android.view.accessibility.AccessibilityNodeInfo r : roots) {
                    ed = findFirstEditable(r, 0, new int[]{0}, true);
                    if (ed != null) break;
                }
            }
            // Never trigger phantom popup from a lingering/closing IME window on the launcher Home screen
            if (ed == null && MainActivity.inFront) {
                imeVisible = false;
            }

            boolean found = (ed != null || imeVisible);
            long now = SystemClock.uptimeMillis();
            if (found) {
                String pkg = (ed != null && ed.getPackageName() != null)
                        ? ed.getPackageName().toString() : frontPkg;
                String app = resolveAppLabel(this, pkg);
                String viewId = (ed != null && ed.getViewIdResourceName() != null) ? ed.getViewIdResourceName() : "";
                String hint = "";
                if (ed != null) {
                    if (Build.VERSION.SDK_INT >= 26 && ed.getHintText() != null) {
                        hint = ed.getHintText().toString().trim();
                    }
                    if (hint.isEmpty() && ed.getContentDescription() != null) {
                        hint = ed.getContentDescription().toString().trim();
                    }
                }
                boolean isPwd = ed != null && ed.isPassword();
                String curTxt = "";
                if (ed != null && !isPwd && ed.getText() != null) {
                    String raw = ed.getText().toString();
                    if (!raw.equals(hint)) curTxt = raw;
                }
                synchronized (INPUT_FOCUS_LOCK) {
                    // If IME just slid over an already-active field in the same app without exposing a new node,
                    // keep the existing fieldKey & hint so we NEVER trigger a duplicate popup!
                    if (ed == null && imeVisible && inputActive && (pkg.isEmpty() || pkg.equals(inputPkg))) {
                        inputImeVisible = true;
                        INPUT_FOCUS_LOCK.notifyAll();
                        return;
                    }
                    if (hint.isEmpty()) hint = imeVisible ? "Ketik untuk layar TV" : "Kolom pencarian / teks";
                    String fieldKey = pkg + "|" + viewId + "|" + hint;
                    boolean changedField = !fieldKey.equals(lastInputFieldKey);
                    boolean shouldBump = !inputActive
                            || changedField
                            || (explicitClick && (now - lastInputTriggerMs) > 1500L);
                    if (shouldBump && (now >= suppressRetriggerUntilMs || changedField)) {
                        inputSeq++;
                        lastInputTriggerMs = now;
                    }
                    inputActive = true;
                    lastInputFieldKey = fieldKey;
                    inputPkg = pkg;
                    inputApp = app;
                    inputHint = hint;
                    inputText = curTxt;
                    inputPassword = isPwd;
                    inputImeVisible = imeVisible;
                    INPUT_FOCUS_LOCK.notifyAll();
                }
            } else {
                synchronized (INPUT_FOCUS_LOCK) {
                    if (inputActive) {
                        inputActive = false;
                        lastInputFieldKey = "";
                        inputText = "";
                        inputImeVisible = false;
                        INPUT_FOCUS_LOCK.notifyAll();
                    }
                }
            }
        } catch (Throwable ignored) {
        } finally {
            for (android.view.accessibility.AccessibilityNodeInfo r : roots) {
                try { r.recycle(); } catch (Throwable ignored) {}
            }
        }
    }

    static String waitForInputFocusJson(int sinceSeq, boolean hasPrevActive, boolean prevActive, long waitMs) {
        long clampedWait = Math.max(0L, Math.min(12_000L, waitMs));
        probeEditableFocusStatic();
        long deadline = SystemClock.uptimeMillis() + clampedWait;
        while (clampedWait > 0L) {
            synchronized (INPUT_FOCUS_LOCK) {
                boolean seqChanged = (sinceSeq >= 0 && inputSeq != sinceSeq);
                boolean activeChanged = (hasPrevActive && inputActive != prevActive);
                if (seqChanged || activeChanged) break;
                long rem = deadline - SystemClock.uptimeMillis();
                if (rem <= 0L) break;
                try {
                    INPUT_FOCUS_LOCK.wait(Math.min(rem, 650L));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
                seqChanged = (sinceSeq >= 0 && inputSeq != sinceSeq);
                activeChanged = (hasPrevActive && inputActive != prevActive);
                if (seqChanged || activeChanged) break;
            }
            if (SystemClock.uptimeMillis() >= deadline) break;
            probeEditableFocusStatic();
        }
        try {
            synchronized (INPUT_FOCUS_LOCK) {
                return new org.json.JSONObject()
                        .put("ok", true)
                        .put("active", inputActive)
                        .put("seq", inputSeq)
                        .put("pkg", inputPkg)
                        .put("app", inputApp)
                        .put("hint", inputHint)
                        .put("text", inputText)
                        .put("password", inputPassword)
                        .put("ime", inputImeVisible)
                        .toString();
            }
        } catch (Throwable e) {
            return "{\"ok\":false,\"active\":false,\"seq\":0}";
        }
    }

    /**
     * Injects a search query into Google TV Assistant (Katniss) and submits it.
     * Returns "OK" when text was inserted into the search bar, "CLICKED_KB" when it tapped
     * the keyboard toggle on the "Silakan bertanya..." screen (caller should retry shortly),
     * or "MISS" when Katniss input isn't visible yet.
     */
    static String submitAssistantQuery(String query) {
        AccessibilityService s = activeAccessibilityService();
        if (s == null || query == null || query.trim().isEmpty()) return "MISS";
        android.view.accessibility.AccessibilityNodeInfo root = null;
        try {
            root = s.getRootInActiveWindow();
            if (root == null) return "MISS";
            java.util.List<android.view.accessibility.AccessibilityNodeInfo> editors =
                    root.findAccessibilityNodeInfosByViewId("com.google.android.katniss:id/lb_search_text_editor");
            android.view.accessibility.AccessibilityNodeInfo ed =
                    (editors != null && !editors.isEmpty()) ? editors.get(0) : findFirstEditable(root, 0, new int[]{0});
            if (ed != null) {
                ed.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK);
                ed.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_FOCUS);
                android.os.Bundle args = new android.os.Bundle();
                args.putCharSequence(
                        android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                        query.trim());
                boolean ok = ed.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, args);
                if (ok) {
                    if (android.os.Build.VERSION.SDK_INT >= 30) {
                        ed.performAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId());
                    }
                    return "OK";
                }
            }
            // If Katniss is showing "Silakan bertanya..." overlay, tap the keyboard icon to reveal text input
            android.view.accessibility.AccessibilityNodeInfo kb = findKeyboardToggle(root, 0, new int[]{0});
            if (kb != null) {
                kb.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK);
                return "CLICKED_KB";
            }
            return "MISS";
        } catch (Throwable ignored) {
            return "MISS";
        } finally {
            if (root != null) {
                try { root.recycle(); } catch (Throwable ignored) {}
            }
        }
    }

    private static android.view.accessibility.AccessibilityNodeInfo findKeyboardToggle(
            android.view.accessibility.AccessibilityNodeInfo node, int depth, int[] seen) {
        if (node == null || depth > 12 || seen[0] > 180) return null;
        seen[0]++;
        CharSequence cd = node.getContentDescription();
        if (cd != null && node.isClickable() && node.isVisibleToUser()) {
            String low = cd.toString().toLowerCase(java.util.Locale.ROOT);
            if (low.contains("keyboard") || low.contains("ketik") || low.contains("type")) {
                return node;
            }
        }
        int n = node.getChildCount();
        for (int i = 0; i < n; i++) {
            android.view.accessibility.AccessibilityNodeInfo r = findKeyboardToggle(node.getChild(i), depth + 1, seen);
            if (r != null) return r;
        }
        return null;
    }

    private static android.view.accessibility.AccessibilityNodeInfo findFocusedNode(
            android.view.accessibility.AccessibilityNodeInfo root) {
        if (root == null) return null;
        try {
            android.view.accessibility.AccessibilityNodeInfo f =
                    root.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT);
            if (f != null) return f;
            return root.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_ACCESSIBILITY);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static android.view.accessibility.AccessibilityNodeInfo findFirstFocusable(
            android.view.accessibility.AccessibilityNodeInfo node, int depth, int[] seen) {
        if (node == null || depth > 12 || seen[0] > 180) return null;
        seen[0]++;
        if (node.isFocusable() && node.isVisibleToUser() && node.isEnabled()) return node;
        int n = node.getChildCount();
        for (int i = 0; i < n; i++) {
            android.view.accessibility.AccessibilityNodeInfo r = findFirstFocusable(node.getChild(i), depth + 1, seen);
            if (r != null) return r;
        }
        return null;
    }

    private static android.view.accessibility.AccessibilityNodeInfo findScrollableForAxis(
            android.view.accessibility.AccessibilityNodeInfo node, boolean wantHoriz, int depth, int[] seen) {
        if (node == null || depth > 12 || seen[0] > 180) return null;
        seen[0]++;
        if (node.isScrollable() && node.isVisibleToUser() && node.isEnabled()) {
            CharSequence cls = node.getClassName();
            String cs = cls == null ? "" : cls.toString().toLowerCase(java.util.Locale.ROOT);
            boolean isHoriz = cs.contains("horizontal") || cs.contains("viewpager") || cs.contains("carousel");
            if (wantHoriz == isHoriz) return node;
        }
        int n = node.getChildCount();
        for (int i = 0; i < n; i++) {
            android.view.accessibility.AccessibilityNodeInfo r = findScrollableForAxis(node.getChild(i), wantHoriz, depth + 1, seen);
            if (r != null) return r;
        }
        return null;
    }

    private static android.view.accessibility.AccessibilityNodeInfo findFirstScrollable(
            android.view.accessibility.AccessibilityNodeInfo node, int depth, int[] seen) {
        if (node == null || depth > 10 || seen[0] > 160) return null;
        seen[0]++;
        if (node.isScrollable() && node.isVisibleToUser() && node.isEnabled()) return node;
        int n = node.getChildCount();
        for (int i = 0; i < n; i++) {
            android.view.accessibility.AccessibilityNodeInfo r = findFirstScrollable(node.getChild(i), depth + 1, seen);
            if (r != null) return r;
        }
        return null;
    }

    private static android.view.accessibility.AccessibilityNodeInfo findFirstEditable(
            android.view.accessibility.AccessibilityNodeInfo node, int depth, int[] seen) {
        return findFirstEditable(node, depth, seen, false);
    }

    private static android.view.accessibility.AccessibilityNodeInfo findFirstEditable(
            android.view.accessibility.AccessibilityNodeInfo node, int depth, int[] seen, boolean allowCovered) {
        if (node == null || depth > 12 || seen[0] > 180) return null;
        seen[0]++;
        if (node.isEditable() && (allowCovered || node.isVisibleToUser())) return node;
        int n = node.getChildCount();
        for (int i = 0; i < n; i++) {
            android.view.accessibility.AccessibilityNodeInfo r = findFirstEditable(node.getChild(i), depth + 1, seen, allowCovered);
            if (r != null) return r;
        }
        return null;
    }

    private static boolean tryClickNodeOrParent(android.view.accessibility.AccessibilityNodeInfo node) {
        android.view.accessibility.AccessibilityNodeInfo cur = node;
        for (int d = 0; d < 5 && cur != null; d++) {
            if (cur.isClickable() && cur.isEnabled()) {
                if (cur.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)) return true;
            }
            cur = cur.getParent();
        }
        return node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK);
    }

    // ---- Automated official Android TV Settings "Data dalam cache -> OK" cleaner ----
    private volatile int cacheStage; // 0=idle, 1=open internal storage, 2=click cached data, 3=click OK
    private long cacheDeadline;
    private long cacheBeforeFreeMb;
    private long cacheBoostRamMb;
    private int cacheBoostKilled;
    private int savedEventTypes;
    private int savedFlags;
    private final Runnable cachePoll = new Runnable() {
        @Override
        public void run() {
            if (cacheStage <= 0) return;
            if (SystemClock.uptimeMillis() > cacheDeadline) {
                finishCacheClean(false);
                return;
            }
            stepCacheClean();
            if (cacheStage > 0) handler.postDelayed(this, 450L);
        }
    };

    static boolean startAllAppsCacheClean(long freedRamMb, int killedApps) {
        HomeKeyService s = running;
        if (s == null) return false;
        s.beginCacheClean(freedRamMb, killedApps);
        return true;
    }

    private void beginCacheClean(long freedRamMb, int killedApps) {
        handler.post(() -> {
            cacheBeforeFreeMb = freeDataMb();
            cacheBoostRamMb = freedRamMb;
            cacheBoostKilled = killedApps;
            cacheStage = 1;
            cacheDeadline = SystemClock.uptimeMillis() + 11_000L;
            try {
                AccessibilityServiceInfo info = getServiceInfo();
                if (info != null) {
                    savedEventTypes = info.eventTypes;
                    savedFlags = info.flags;
                    info.eventTypes = savedEventTypes
                            | AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                            | AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED;
                    info.flags = savedFlags
                            | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
                            | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
                    setServiceInfo(info);
                }
            } catch (Throwable ignored) {
            }
            try {
                Intent i = new Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                startActivity(i);
            } catch (Throwable t) {
                finishCacheClean(false);
                return;
            }
            handler.removeCallbacks(cachePoll);
            handler.postDelayed(cachePoll, 600L);
        });
    }

    private void stepCacheClean() {
        if (cacheStage <= 0) return;
        java.util.List<android.view.accessibility.AccessibilityNodeInfo> roots = new java.util.ArrayList<>();
        android.view.accessibility.AccessibilityNodeInfo active = getRootInActiveWindow();
        if (active != null) roots.add(active);
        try {
            java.util.List<android.view.accessibility.AccessibilityWindowInfo> wins = getWindows();
            if (wins != null) {
                for (android.view.accessibility.AccessibilityWindowInfo w : wins) {
                    android.view.accessibility.AccessibilityNodeInfo r = w.getRoot();
                    if (r != null) roots.add(r);
                }
            }
        } catch (Throwable ignored) {
        }
        if (roots.isEmpty()) return;
        try {
            for (android.view.accessibility.AccessibilityNodeInfo root : roots) {
                if (cacheStage == 1) {
                    if (clickNodeByText(root, false,
                            "penyimpanan bersama internal", "internal shared storage", "shared storage")) {
                        android.util.Log.i("TvCacheClean", "Stage1 clicked internal storage");
                        cacheStage = 2;
                        return;
                    }
                    if (clickNodeByText(root, false, "data dalam cache", "cached data")) {
                        android.util.Log.i("TvCacheClean", "Stage1 clicked cached data directly");
                        cacheStage = 3;
                        return;
                    }
                } else if (cacheStage == 2) {
                    if (clickNodeByText(root, false, "data dalam cache", "cached data")) {
                        android.util.Log.i("TvCacheClean", "Stage2 clicked cached data");
                        cacheStage = 3;
                        return;
                    }
                } else if (cacheStage == 3) {
                    if (hasAnyText(root, "cache", "hapus", "clear", "batal", "cancel")) {
                        android.graphics.Rect rect = findNodeBoundsByText(root, true,
                                "oke", "ok", "hapus", "clear", "ya", "yes");
                        if (rect != null && !rect.isEmpty()) {
                            android.util.Log.i("TvCacheClean", "Stage3 tapping confirm at "
                                    + rect.centerX() + "," + rect.centerY());
                            boolean tapped = dispatchTapAt(rect.centerX(), rect.centerY());
                            if (!tapped) {
                                tapped = clickNodeByText(root, true, "oke", "ok", "hapus", "clear", "ya", "yes");
                            }
                            if (tapped) {
                                cacheStage = 0;
                                handler.removeCallbacks(cachePoll);
                                handler.postDelayed(() -> finishCacheClean(true), 1800L);
                                return;
                            }
                        }
                    }
                }
            }
            if (cacheStage == 2) {
                for (android.view.accessibility.AccessibilityNodeInfo root : roots) {
                    if (scrollAnyListDown(root)) break;
                }
            }
        } catch (Throwable t) {
            android.util.Log.w("TvCacheClean", "stepCacheClean err", t);
        } finally {
            for (android.view.accessibility.AccessibilityNodeInfo r : roots) {
                try { r.recycle(); } catch (Throwable ignored) {}
            }
        }
    }

    private void finishCacheClean(boolean cleared) {
        cacheStage = 0;
        handler.removeCallbacks(cachePoll);
        try {
            AccessibilityServiceInfo info = getServiceInfo();
            if (info != null) {
                info.eventTypes = savedEventTypes
                        | AccessibilityEvent.TYPE_VIEW_FOCUSED
                        | AccessibilityEvent.TYPE_VIEW_CLICKED
                        | AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED;
                info.flags = savedFlags
                        | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
                        | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
                setServiceInfo(info);
            }
        } catch (Throwable ignored) {
        }
        performGlobalAction(GLOBAL_ACTION_HOME);
        long afterMb = freeDataMb();
        long gainedMb = Math.max(0L, afterMb - cacheBeforeFreeMb);
        StringBuilder sb = new StringBuilder();
        if (cleared) {
            sb.append("Cache semua app dibersihkan");
            if (gainedMb > 0) sb.append(" (+").append(gainedMb).append(" MB lega)");
        } else {
            sb.append("RAM dibersihkan");
        }
        if (cacheBoostRamMb > 0) sb.append(" · RAM +").append(cacheBoostRamMb).append(" MB");
        else if (cacheBoostKilled > 0) sb.append(" · ").append(cacheBoostKilled).append(" app latar ditutup");
        LiveScoreService.showCustomBanner(this, "Boost RAM & Cache", sb.toString(), 10);
    }

    private static long freeDataMb() {
        try {
            android.os.StatFs sf = new android.os.StatFs(android.os.Environment.getDataDirectory().getPath());
            return sf.getAvailableBytes() / (1024L * 1024L);
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private static boolean hasAnyText(android.view.accessibility.AccessibilityNodeInfo node, String... needles) {
        if (node == null) return false;
        CharSequence t = node.getText();
        if (t != null) {
            String low = t.toString().toLowerCase(java.util.Locale.ROOT);
            for (String n : needles) if (low.contains(n)) return true;
        }
        CharSequence cd = node.getContentDescription();
        if (cd != null) {
            String low = cd.toString().toLowerCase(java.util.Locale.ROOT);
            for (String n : needles) if (low.contains(n)) return true;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            android.view.accessibility.AccessibilityNodeInfo c = node.getChild(i);
            if (c != null) {
                boolean hit = hasAnyText(c, needles);
                c.recycle();
                if (hit) return true;
            }
        }
        return false;
    }

    private boolean dispatchTapAt(int x, int y) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false;
        try {
            android.graphics.Path p = new android.graphics.Path();
            p.moveTo(x, y);
            android.accessibilityservice.GestureDescription.StrokeDescription stroke =
                    new android.accessibilityservice.GestureDescription.StrokeDescription(p, 0, 50);
            android.accessibilityservice.GestureDescription gd =
                    new android.accessibilityservice.GestureDescription.Builder().addStroke(stroke).build();
            return dispatchGesture(gd, null, null);
        } catch (Throwable t) {
            android.util.Log.w("TvCacheClean", "dispatchTapAt failed", t);
            return false;
        }
    }

    private static android.graphics.Rect findNodeBoundsByText(
            android.view.accessibility.AccessibilityNodeInfo node, boolean exact, String... targets) {
        if (node == null) return null;
        CharSequence t = node.getText();
        if (t != null) {
            String low = t.toString().trim().toLowerCase(java.util.Locale.ROOT);
            for (String target : targets) {
                if (exact ? low.equals(target) : low.contains(target)) {
                    android.graphics.Rect r = new android.graphics.Rect();
                    node.getBoundsInScreen(r);
                    if (!r.isEmpty()) return r;
                }
            }
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            android.view.accessibility.AccessibilityNodeInfo c = node.getChild(i);
            if (c != null) {
                android.graphics.Rect found = findNodeBoundsByText(c, exact, targets);
                c.recycle();
                if (found != null) return found;
            }
        }
        return null;
    }

    private static boolean clickNodeByText(android.view.accessibility.AccessibilityNodeInfo node,
                                           boolean exact, String... targets) {
        if (node == null) return false;
        CharSequence t = node.getText();
        if (t != null) {
            String low = t.toString().trim().toLowerCase(java.util.Locale.ROOT);
            for (String target : targets) {
                boolean match = exact ? low.equals(target) : low.contains(target);
                if (match) {
                    android.view.accessibility.AccessibilityNodeInfo cur = node;
                    for (int depth = 0; cur != null && depth < 5; depth++) {
                        if (cur.isClickable()) {
                            return cur.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK);
                        }
                        cur = cur.getParent();
                    }
                }
            }
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            android.view.accessibility.AccessibilityNodeInfo c = node.getChild(i);
            if (c != null) {
                boolean ok = clickNodeByText(c, exact, targets);
                c.recycle();
                if (ok) return true;
            }
        }
        return false;
    }

    private static boolean scrollAnyListDown(android.view.accessibility.AccessibilityNodeInfo node) {
        if (node == null) return false;
        if (node.isScrollable()) {
            return node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            android.view.accessibility.AccessibilityNodeInfo c = node.getChild(i);
            if (c != null) {
                boolean ok = scrollAnyListDown(c);
                c.recycle();
                if (ok) return true;
            }
        }
        return false;
    }

    static boolean powerOnRedirect(String liveTv, CharSequence pkg, long now, long armedUntil) {
        return !liveTv.isEmpty() && pkg != null && liveTv.contentEquals(pkg) && now < armedUntil;
    }

    /** How long after boot the first bind still counts as "at boot" for probeAtBoot. */
    static final long BOOT_WINDOW_MS = 3 * 60 * 1000L;

    /** stock_home_redirect at boot: the stock home is often on screen before Android binds this service, so no
     *  window event for it arrives (#1116). Once per boot, open ProbeActivity: when it closes, whatever was in
     *  front comes back and sends a window event, and onAccessibilityEvent covers it only if it is the stock home.
     *  An HDMI input or an app that the TV resumed at boot is left alone. */
    private void probeAtBoot() {
        int boot = Settings.Global.getInt(getContentResolver(), Settings.Global.BOOT_COUNT, -1);
        SharedPreferences prefs = getSharedPreferences("boot", MODE_PRIVATE);
        if (!firstBindAfterBoot(boot, prefs.getInt("probe_boot", -1), SystemClock.elapsedRealtime())) return;
        prefs.edit().putInt("probe_boot", boot).apply();
        try {
            startActivity(new Intent(this, ProbeActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
        } catch (ActivityNotFoundException | SecurityException ignored) {
        }
    }

    static boolean firstBindAfterBoot(int boot, int lastBoot, long uptimeMs) {
        return boot >= 0 && boot != lastBoot && uptimeMs < BOOT_WINDOW_MS;
    }

    /** The boot home activity named by the firmware's persist.service.homepage pair, or "" when it names
     *  none for this stock package. The package property is the check, not the class prefix: a vendor
     *  home class need not live under its package (Coocaa: com.coocaa.homepage.vast.HomePageActivity vs
     *  com.tianci.movieplatform, #1351). */
    static String bootHomeActivity(String homepagePkg, String homepageCls, String stockPackage) {
        if (homepagePkg == null || homepageCls == null || stockPackage == null) return "";
        if (homepagePkg.isEmpty() || homepageCls.isEmpty()) return "";
        return homepagePkg.equals(stockPackage) ? homepageCls : "";
    }

    /** android.os.SystemProperties is hidden but readable; empty when this firmware refuses it. */
    private static String systemProperty(String key) {
        try {
            Object value = Class.forName("android.os.SystemProperties")
                    .getMethod("get", String.class).invoke(null, key);
            return value == null ? "" : value.toString();
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return "";
        }
    }

    /** Lets the system see the key, so a long press still does what the firmware gives it. */
    private static final long HOME_KEY_DELAY_MS = 250;
    private final Handler handler = new Handler(Looper.getMainLooper());

    /** stock_home_redirect on the Home key: when the stock home is already on screen (it came up at boot, before
     *  Android bound this service), Home brings it up again with no window change, so the redirect above never
     *  fires and the TV stays on the stock home until another app opens (#1116). A short press opens this
     *  launcher shortly after the system has handled the key; a long press (Google TV's quick settings) is left
     *  alone. Held time, not repeats: key repeats are made after accessibility filtering, so none arrive here. */
    private void redirectHomeKey(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()
                && isShortPress(event.getDownTime(), event.getEventTime(), ViewConfiguration.getLongPressTimeout())) {
            handler.postDelayed(this::redirectFromStockHome, HOME_KEY_DELAY_MS);
        }
    }

    static boolean isShortPress(long downTime, long upTime, long longPressTimeout) {
        return upTime - downTime < longPressTimeout;
    }

    /**
     * home_long_press_home with an app_keys hold entry on Home and no tap entry, as "hold:KEYCODE_HOME:notifications":
     * this helper keeps the tap, so it still opens Home, as a hold-only entry on the Settings key leaves the tap to
     * Settings. Without the switch, or with a tap entry, the press is RemoteKeys' own.
     */
    static boolean holdOnlyHome(boolean homeLongPressHome, int keyCode, String tap, String hold) {
        return homeLongPressHome && keyCode == KeyEvent.KEYCODE_HOME && tap == null && hold != null;
    }

    private void openHome() {
        Intent open = stockHomeStays() ? new Intent(this, MainActivity.class)
                : new Intent(Intent.ACTION_MAIN).setPackage(getPackageName());
        startActivity(open.addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
    }

    /** stock_home_redirect while Android's Home is still the stock launcher (launcherx on Google TV outranks this
     *  one). A Home intent would then put this launcher in the home task and make it the home process, and from
     *  Android 10 the stock launcher, no longer exempt from the limits on background activity starts, can't open
     *  apps for the remote's YouTube and Netflix buttons (#1274). openHome starts it like an app instead:
     *  CATEGORY_HOME without ACTION_MAIN is not a Home intent, but still sends MainActivity back to the first tile.
     *  A MainActivity already in the home task, as the install scripts' first start leaves it, is reused as it is
     *  until that task goes (a restart or a reinstall). With this launcher or Android's chooser as Home, openHome
     *  keeps the Home intent. */
    private boolean stockHomeStays() {
        if (stockHome.isEmpty() || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false;
        ResolveInfo home = getPackageManager().resolveActivity(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY);
        return home != null && stockHomePackage.equals(home.activityInfo.packageName);
    }

    // ---- Global Virtual Mouse Cursor + Gesture Engine (Web Remote Touchpad) ----
    // Uses whichever AccessibilityService is currently bound (HomeKeyService OR InputKeyService),
    // immune to Android 10's stuck-binding bug on a single service component.
    private static final Handler MOUSE_HANDLER = new Handler(Looper.getMainLooper());
    private static android.view.WindowManager mouseWm;
    private static MouseCursorView mouseView;
    private static android.view.WindowManager.LayoutParams mouseLp;
    private static float mouseX = -1f, mouseY = -1f;
    private static boolean mouseVisible;
    private static final Runnable mouseAutoHide = HomeKeyService::hideMouseCursor;

    static AccessibilityService activeAccessibilityService() {
        if (running != null) return running;
        return InputKeyService.running;
    }

    static boolean mouseMove(float dx, float dy) {
        AccessibilityService s = activeAccessibilityService();
        if (s == null) return false;
        MOUSE_HANDLER.post(() -> doMouseMove(s, dx, dy));
        return true;
    }

    static boolean mouseClick() {
        AccessibilityService s = activeAccessibilityService();
        if (s == null) return false;
        MOUSE_HANDLER.post(() -> doMouseClick(s));
        return true;
    }

    static boolean mouseLongClick() {
        AccessibilityService s = activeAccessibilityService();
        if (s == null) return false;
        MOUSE_HANDLER.post(() -> doMouseLongClick(s));
        return true;
    }

    static boolean mouseScroll(String dir) {
        AccessibilityService s = activeAccessibilityService();
        if (s == null) return false;
        MOUSE_HANDLER.post(() -> doMouseScroll(s, dir));
        return true;
    }

    static boolean mouseSetVisible(boolean show) {
        AccessibilityService s = activeAccessibilityService();
        if (s == null) return false;
        MOUSE_HANDLER.post(() -> {
            if (show) {
                ensureMouseCursor(s);
                scheduleMouseAutoHide();
            } else {
                hideMouseCursor();
            }
        });
        return true;
    }

    private static void ensureMouseCursor(AccessibilityService s) {
        android.util.DisplayMetrics dm = s.getResources().getDisplayMetrics();
        int sw = Math.max(640, dm.widthPixels);
        int sh = Math.max(360, dm.heightPixels);
        if (mouseX < 0f || mouseY < 0f) {
            mouseX = sw * 0.5f;
            mouseY = sh * 0.5f;
        }
        if (mouseView == null) {
            try {
                mouseWm = (android.view.WindowManager) s.getSystemService(WINDOW_SERVICE);
                if (mouseWm == null) return;
                mouseView = new MouseCursorView(s);
                int w = Math.round(32 * dm.density);
                int h = Math.round(36 * dm.density);
                int type = Build.VERSION.SDK_INT >= 22
                        ? android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                        : android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
                mouseLp = new android.view.WindowManager.LayoutParams(
                        w, h, type,
                        android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                | android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                                | android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                        android.graphics.PixelFormat.TRANSLUCENT);
                mouseLp.gravity = android.view.Gravity.TOP | android.view.Gravity.START;
                mouseLp.x = Math.round(mouseX);
                mouseLp.y = Math.round(mouseY);
                mouseWm.addView(mouseView, mouseLp);
                mouseVisible = true;
            } catch (Throwable t) {
                mouseView = null;
                mouseVisible = false;
            }
        } else if (!mouseVisible) {
            mouseView.setVisibility(android.view.View.VISIBLE);
            mouseVisible = true;
        }
    }

    private static void doMouseMove(AccessibilityService s, float dx, float dy) {
        ensureMouseCursor(s);
        if (mouseView == null || mouseWm == null || mouseLp == null) return;
        android.util.DisplayMetrics dm = s.getResources().getDisplayMetrics();
        int sw = Math.max(640, dm.widthPixels);
        int sh = Math.max(360, dm.heightPixels);
        mouseX = Math.max(0f, Math.min(sw - 2f, mouseX + dx));
        mouseY = Math.max(0f, Math.min(sh - 2f, mouseY + dy));
        mouseLp.x = Math.round(mouseX);
        mouseLp.y = Math.round(mouseY);
        try {
            mouseWm.updateViewLayout(mouseView, mouseLp);
        } catch (Throwable ignored) {}
        scheduleMouseAutoHide();
    }

    private static void doMouseClick(AccessibilityService s) {
        ensureMouseCursor(s);
        if (mouseView != null) mouseView.flashClick();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                android.graphics.Path p = new android.graphics.Path();
                p.moveTo(mouseX, mouseY);
                android.accessibilityservice.GestureDescription.StrokeDescription stroke =
                        new android.accessibilityservice.GestureDescription.StrokeDescription(p, 0, 50);
                s.dispatchGesture(new android.accessibilityservice.GestureDescription.Builder()
                        .addStroke(stroke).build(), null, null);
            } catch (Throwable ignored) {}
        }
        scheduleMouseAutoHide();
    }

    private static void doMouseLongClick(AccessibilityService s) {
        ensureMouseCursor(s);
        if (mouseView != null) mouseView.flashClick();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                android.graphics.Path p = new android.graphics.Path();
                p.moveTo(mouseX, mouseY);
                android.accessibilityservice.GestureDescription.StrokeDescription stroke =
                        new android.accessibilityservice.GestureDescription.StrokeDescription(p, 0, 650);
                s.dispatchGesture(new android.accessibilityservice.GestureDescription.Builder()
                        .addStroke(stroke).build(), null, null);
            } catch (Throwable ignored) {}
        }
        scheduleMouseAutoHide();
    }

    private static void doMouseScroll(AccessibilityService s, String dir) {
        ensureMouseCursor(s);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N || dir == null) return;
        android.util.DisplayMetrics dm = s.getResources().getDisplayMetrics();
        float sw = Math.max(640f, dm.widthPixels);
        float sh = Math.max(360f, dm.heightPixels);
        float distY = sh * 0.34f;
        float distX = sw * 0.28f;
        float sx = Math.max(40f, Math.min(sw - 40f, mouseX));
        float sy = Math.max(60f, Math.min(sh - 60f, mouseY));
        float ex = sx, ey = sy;
        if ("down".equals(dir)) {
            sy = Math.min(sh - 80f, Math.max(sh * 0.45f, sy));
            ey = Math.max(40f, sy - distY);
        } else if ("up".equals(dir)) {
            sy = Math.max(80f, Math.min(sh * 0.55f, sy));
            ey = Math.min(sh - 40f, sy + distY);
        } else if ("right".equals(dir)) {
            sx = Math.min(sw - 80f, Math.max(sw * 0.45f, sx));
            ex = Math.max(40f, sx - distX);
        } else if ("left".equals(dir)) {
            sx = Math.max(80f, Math.min(sw * 0.55f, sx));
            ex = Math.min(sw - 40f, sx + distX);
        } else {
            return;
        }
        try {
            android.graphics.Path p = new android.graphics.Path();
            p.moveTo(sx, sy);
            p.lineTo(ex, ey);
            android.accessibilityservice.GestureDescription.StrokeDescription stroke =
                    new android.accessibilityservice.GestureDescription.StrokeDescription(p, 0, 260);
            s.dispatchGesture(new android.accessibilityservice.GestureDescription.Builder()
                    .addStroke(stroke).build(), null, null);
        } catch (Throwable ignored) {}
        scheduleMouseAutoHide();
    }

    private static void scheduleMouseAutoHide() {
        MOUSE_HANDLER.removeCallbacks(mouseAutoHide);
        MOUSE_HANDLER.postDelayed(mouseAutoHide, 9_000L);
    }

    private static void hideMouseCursor() {
        MOUSE_HANDLER.removeCallbacks(mouseAutoHide);
        if (mouseView != null && mouseVisible) {
            mouseView.setVisibility(android.view.View.GONE);
            mouseVisible = false;
        }
    }

    static void removeMouseCursor() {
        MOUSE_HANDLER.removeCallbacks(mouseAutoHide);
        if (mouseView != null && mouseWm != null) {
            try { mouseWm.removeView(mouseView); } catch (Throwable ignored) {}
        }
        mouseView = null;
        mouseVisible = false;
    }

    private static final class MouseCursorView extends android.view.View {
        private final android.graphics.Paint fill = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Paint stroke = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Paint ring = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path arrow = new android.graphics.Path();
        private float pulse;

        MouseCursorView(android.content.Context c) {
            super(c);
            fill.setColor(0xFFFFFFFF);
            fill.setStyle(android.graphics.Paint.Style.FILL);
            stroke.setColor(0xE60A0D14);
            stroke.setStyle(android.graphics.Paint.Style.STROKE);
            stroke.setStrokeJoin(android.graphics.Paint.Join.ROUND);
            ring.setColor(0x9938BDF8);
            ring.setStyle(android.graphics.Paint.Style.FILL);
        }

        void flashClick() {
            pulse = 1f;
            invalidate();
            postDelayed(() -> { pulse = 0f; invalidate(); }, 180L);
        }

        @Override
        protected void onDraw(android.graphics.Canvas canvas) {
            float d = getResources().getDisplayMetrics().density;
            if (pulse > 0f) {
                canvas.drawCircle(3f * d, 3f * d, 9f * d, ring);
            }
            arrow.reset();
            arrow.moveTo(2f * d, 2f * d);
            arrow.lineTo(2f * d, 24f * d);
            arrow.lineTo(7.5f * d, 19f * d);
            arrow.lineTo(12f * d, 28f * d);
            arrow.lineTo(15.5f * d, 26.2f * d);
            arrow.lineTo(11f * d, 17.5f * d);
            arrow.lineTo(18.5f * d, 17.5f * d);
            arrow.close();
            stroke.setStrokeWidth(2.2f * d);
            canvas.drawPath(arrow, stroke);
            canvas.drawPath(arrow, fill);
        }
    }

    // ---- Sparkle TV Accessibility Auto-Search Channel Tuner (for channels not yet in Recent Channels) ----

    private static final String SPARKLE_PKG = "se.hedekonsult.sparkle";
    private static final String SPARKLE_TAG = "SparkleAutoSearch";
    private static String sparkleTargetChannel = "";
    private static int sparkleSearchStage = 0; // 0=idle, 1=wait/open search, 2=type query, 3=pick result
    private static int sparkleSearchTicks = 0;
    private static long sparkleSearchDeadline = 0L;
    private static boolean sparkleLoggedNodes = false;

    private static final Runnable sparkleSearchTick = new Runnable() {
        @Override
        public void run() {
            stepSparkleChannelSearch();
        }
    };

    /**
     * Automates Sparkle TV's built-in global search via Accessibility when a target channel
     * has never been watched before (not yet cached in TvProvider / sparkle_channel_directory).
     */
    static boolean startSparkleChannelSearch(String channelName) {
        AccessibilityService s = activeAccessibilityService();
        if (s == null || channelName == null || channelName.trim().isEmpty()) return false;
        sparkleTargetChannel = channelName.trim();
        sparkleSearchStage = 1;
        sparkleSearchTicks = 0;
        sparkleLoggedNodes = false;
        sparkleSearchDeadline = SystemClock.uptimeMillis() + 16_000L;
        MOUSE_HANDLER.removeCallbacks(sparkleSearchTick);
        MOUSE_HANDLER.postDelayed(sparkleSearchTick, 1_400L);
        android.util.Log.i(SPARKLE_TAG, "Armed Accessibility auto-search for channel: " + sparkleTargetChannel);
        return true;
    }

    private static void stopSparkleChannelSearch(String reason) {
        MOUSE_HANDLER.removeCallbacks(sparkleSearchTick);
        if (sparkleSearchStage != 0) {
            android.util.Log.i(SPARKLE_TAG, "Stopped (" + reason + ") for: " + sparkleTargetChannel);
        }
        sparkleSearchStage = 0;
        sparkleTargetChannel = "";
    }

    private static void stepSparkleChannelSearch() {
        if (sparkleSearchStage == 0 || sparkleTargetChannel.isEmpty()) return;
        AccessibilityService s = activeAccessibilityService();
        if (s == null || SystemClock.uptimeMillis() > sparkleSearchDeadline) {
            stopSparkleChannelSearch("timeout_or_unbound");
            return;
        }
        sparkleSearchTicks++;
        android.view.accessibility.AccessibilityNodeInfo root = null;
        try {
            root = s.getRootInActiveWindow();
            if (root == null) {
                MOUSE_HANDLER.postDelayed(sparkleSearchTick, 450L);
                return;
            }
            CharSequence pkgCs = root.getPackageName();
            String pkg = pkgCs == null ? "" : pkgCs.toString();
            if (!SPARKLE_PKG.equals(pkg)) {
                // Sparkle TV may still be launching
                MOUSE_HANDLER.postDelayed(sparkleSearchTick, 500L);
                return;
            }

            // Stage 1: Ensure Sparkle TV's global search editor (lb_search_text_editor) is open
            android.view.accessibility.AccessibilityNodeInfo editor = findNodeById(
                    root, SPARKLE_PKG + ":id/lb_search_text_editor");
            if (sparkleSearchStage == 1) {
                if (editor != null) {
                    sparkleSearchStage = 2;
                } else {
                    if (!sparkleLoggedNodes) {
                        sparkleLoggedNodes = true;
                        logSparkleNodes(root, 0, new int[]{0});
                    }
                    android.view.accessibility.AccessibilityNodeInfo searchBtn = findSparkleSearchButton(root);
                    if (searchBtn != null) {
                        android.util.Log.i(SPARKLE_TAG, "Clicking Sparkle Search button node");
                        clickSelfOrParent(searchBtn);
                        MOUSE_HANDLER.postDelayed(sparkleSearchTick, 750L);
                        return;
                    }
                    // Open Sparkle TV's overlay / guide / navigation drawer if in fullscreen playback
                    if (sparkleSearchTicks == 1 || sparkleSearchTicks == 4) {
                        android.util.Log.i(SPARKLE_TAG, "Opening Sparkle guide via GLOBAL_ACTION_BACK (tick " + sparkleSearchTicks + ")");
                        s.performGlobalAction(GLOBAL_ACTION_BACK);
                        sparkleLoggedNodes = false;
                        MOUSE_HANDLER.postDelayed(sparkleSearchTick, 900L);
                        return;
                    }
                    if (sparkleSearchTicks == 2 || sparkleSearchTicks == 5) {
                        // Tap center or swipe from left edge to reveal Sparkle navigation menu
                        android.util.DisplayMetrics dm = s.getResources().getDisplayMetrics();
                        float sw = Math.max(640f, dm.widthPixels);
                        float sh = Math.max(360f, dm.heightPixels);
                        if (sparkleSearchTicks == 2) {
                            dispatchSimpleGesture(s, sw * 0.5f, sh * 0.5f, sw * 0.5f, sh * 0.5f, 60);
                        } else {
                            dispatchSimpleGesture(s, 30f, sh * 0.5f, sw * 0.35f, sh * 0.5f, 240);
                        }
                        sparkleLoggedNodes = false;
                        MOUSE_HANDLER.postDelayed(sparkleSearchTick, 900L);
                        return;
                    }
                    MOUSE_HANDLER.postDelayed(sparkleSearchTick, 650L);
                    return;
                }
            }

            // Stage 2: Type target channel name into Sparkle's lb_search_text_editor
            if (sparkleSearchStage == 2) {
                if (editor == null) {
                    sparkleSearchStage = 1;
                    MOUSE_HANDLER.postDelayed(sparkleSearchTick, 500L);
                    return;
                }
                android.util.Log.i(SPARKLE_TAG, "Typing query '" + sparkleTargetChannel + "' into lb_search_text_editor");
                editor.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_FOCUS);
                editor.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK);
                android.os.Bundle args = new android.os.Bundle();
                args.putCharSequence(
                        android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                        sparkleTargetChannel);
                boolean setOk = editor.performAction(
                        android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, args);
                android.util.Log.i(SPARKLE_TAG, "ACTION_SET_TEXT ok=" + setOk);
                sparkleSearchStage = 3;
                MOUSE_HANDLER.postDelayed(sparkleSearchTick, 1_200L);
                return;
            }

            // Stage 3: Pick the best matching channel card in Sparkle's search results (Channels row)
            if (sparkleSearchStage == 3) {
                android.view.accessibility.AccessibilityNodeInfo bestCard = findBestSparkleResultCard(
                        root, sparkleTargetChannel);
                if (bestCard != null) {
                    android.util.Log.i(SPARKLE_TAG, "Clicking matched Sparkle channel result!");
                    clickSelfOrParent(bestCard);
                    // Close leftover search if needed & finish cleanly
                    stopSparkleChannelSearch("matched_and_clicked");
                    return;
                }
                // Wait a bit longer for results to populate
                MOUSE_HANDLER.postDelayed(sparkleSearchTick, 750L);
            }
        } catch (Throwable t) {
            android.util.Log.w(SPARKLE_TAG, "step error: " + t);
            stopSparkleChannelSearch("exception");
        } finally {
            if (root != null) {
                try { root.recycle(); } catch (Throwable ignored) {}
            }
        }
    }

    private static void dispatchSimpleGesture(AccessibilityService s, float sx, float sy, float ex, float ey, long durMs) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return;
        try {
            android.graphics.Path p = new android.graphics.Path();
            p.moveTo(sx, sy);
            if (sx != ex || sy != ey) p.lineTo(ex, ey);
            android.accessibilityservice.GestureDescription.StrokeDescription st =
                    new android.accessibilityservice.GestureDescription.StrokeDescription(p, 0, durMs);
            s.dispatchGesture(new android.accessibilityservice.GestureDescription.Builder().addStroke(st).build(), null, null);
        } catch (Throwable ignored) {}
    }

    private static android.view.accessibility.AccessibilityNodeInfo findNodeById(
            android.view.accessibility.AccessibilityNodeInfo root, String viewId) {
        try {
            java.util.List<android.view.accessibility.AccessibilityNodeInfo> list =
                    root.findAccessibilityNodeInfosByViewId(viewId);
            if (list != null && !list.isEmpty()) return list.get(0);
        } catch (Throwable ignored) {}
        return null;
    }

    private static android.view.accessibility.AccessibilityNodeInfo findSparkleSearchButton(
            android.view.accessibility.AccessibilityNodeInfo node) {
        if (node == null) return null;
        String rid = node.getViewIdResourceName() == null ? "" : node.getViewIdResourceName().toLowerCase(java.util.Locale.ROOT);
        String txt = node.getText() == null ? "" : node.getText().toString().toLowerCase(java.util.Locale.ROOT).trim();
        String desc = node.getContentDescription() == null ? "" : node.getContentDescription().toString().toLowerCase(java.util.Locale.ROOT).trim();
        boolean isSearch = rid.contains("search")
                || txt.equals("search") || txt.equals("telusuri") || txt.equals("cari") || txt.equals("pencarian")
                || desc.contains("search") || desc.contains("telusuri") || desc.contains("cari");
        if (isSearch && !rid.contains("global_search") && !rid.contains("search_frame")) {
            return node;
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            android.view.accessibility.AccessibilityNodeInfo found = findSparkleSearchButton(node.getChild(i));
            if (found != null) return found;
        }
        return null;
    }

    private static android.view.accessibility.AccessibilityNodeInfo findBestSparkleResultCard(
            android.view.accessibility.AccessibilityNodeInfo root, String query) {
        // Prefer nodes inside row_content (Channels GridView)
        java.util.List<android.view.accessibility.AccessibilityNodeInfo> searchScopes = new java.util.ArrayList<>();
        try {
            java.util.List<android.view.accessibility.AccessibilityNodeInfo> rows =
                    root.findAccessibilityNodeInfosByViewId(SPARKLE_PKG + ":id/row_content");
            if (rows != null) {
                for (android.view.accessibility.AccessibilityNodeInfo r : rows) {
                    CharSequence d = r.getContentDescription();
                    String ds = d == null ? "" : d.toString().toLowerCase(java.util.Locale.ROOT);
                    if (ds.contains("channel") || ds.contains("saluran")) {
                        searchScopes.add(0, r);
                    } else {
                        searchScopes.add(r);
                    }
                }
            }
        } catch (Throwable ignored) {}
        if (searchScopes.isEmpty()) searchScopes.add(root);

        android.view.accessibility.AccessibilityNodeInfo bestNode = null;
        int bestScore = 0;
        for (android.view.accessibility.AccessibilityNodeInfo scope : searchScopes) {
            java.util.List<android.view.accessibility.AccessibilityNodeInfo> titles = new java.util.ArrayList<>();
            try {
                java.util.List<android.view.accessibility.AccessibilityNodeInfo> imgTxt =
                        scope.findAccessibilityNodeInfosByViewId(SPARKLE_PKG + ":id/image_text");
                if (imgTxt != null) titles.addAll(imgTxt);
            } catch (Throwable ignored) {}
            if (titles.isEmpty()) {
                collectTextNodes(scope, titles);
            }
            for (android.view.accessibility.AccessibilityNodeInfo t : titles) {
                CharSequence cs = t.getText();
                if (cs == null) continue;
                String label = cs.toString().trim();
                if (label.isEmpty() || label.equalsIgnoreCase("No information")) continue;
                int sc = ChannelAutoTuner.scoreChannelMatch(query, label);
                if (sc > bestScore) {
                    bestScore = sc;
                    bestNode = t;
                }
            }
            if (bestScore >= 68 && bestNode != null) return bestNode;
        }
        return bestScore >= 68 ? bestNode : null;
    }

    private static void collectTextNodes(android.view.accessibility.AccessibilityNodeInfo node,
                                         java.util.List<android.view.accessibility.AccessibilityNodeInfo> out) {
        if (node == null || out.size() > 60) return;
        if (node.getText() != null && node.getText().length() > 0) out.add(node);
        int n = node.getChildCount();
        for (int i = 0; i < n; i++) collectTextNodes(node.getChild(i), out);
    }

    private static void clickSelfOrParent(android.view.accessibility.AccessibilityNodeInfo node) {
        android.view.accessibility.AccessibilityNodeInfo cur = node;
        for (int depth = 0; depth < 6 && cur != null; depth++) {
            if (cur.isClickable()) {
                cur.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_FOCUS);
                cur.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK);
                return;
            }
            cur = cur.getParent();
        }
        if (node != null) {
            node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK);
        }
    }

    private static void logSparkleNodes(android.view.accessibility.AccessibilityNodeInfo node, int depth, int[] printed) {
        if (node == null || depth > 8 || printed[0] > 35) return;
        String rid = node.getViewIdResourceName() == null ? "" : node.getViewIdResourceName();
        String txt = node.getText() == null ? "" : node.getText().toString();
        String desc = node.getContentDescription() == null ? "" : node.getContentDescription().toString();
        if (!rid.isEmpty() || !txt.isEmpty() || !desc.isEmpty() || node.isClickable()) {
            android.util.Log.i(SPARKLE_TAG, "node d=" + depth + " id=" + rid + " txt='" + txt + "' desc='" + desc + "' click=" + node.isClickable());
            printed[0]++;
        }
        int n = node.getChildCount();
        for (int i = 0; i < n; i++) logSparkleNodes(node.getChild(i), depth + 1, printed);
    }

    @Override
    public void onInterrupt() {
    }
}
