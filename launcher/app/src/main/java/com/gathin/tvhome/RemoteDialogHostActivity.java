package com.gathin.tvhome;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Universal translucent floating overlay host Activity so ALL overlay-style CleanYourTV features
 * (Speed Test, Popup & Slide, QR Remote, Control Center, Menu Home, App Library, Channel Sources,
 * Live Score Filter, Location Settings) float directly over ANY running TV app (Sparkle TV, YouTube,
 * Netflix, Settings, Hubs) without leaving what is currently playing.
 *
 * Uses its own empty taskAffinity + Theme.Translucent.NoTitleBar.Fullscreen (no fixed screenOrientation
 * per API 26+ restriction #1122). Dismissing the overlay immediately finishes this host and restores
 * focus seamlessly to the underlying app.
 */
public final class RemoteDialogHostActivity extends Activity {
    static final String EXTRA_MODE = "remote_dialog_mode";
    static final String MODE_SPEED_TEST = "speed_test";
    static final String MODE_POPUP_DURATIONS = "popup_durations";
    static final String MODE_QR = "qr";
    static final String MODE_CONTROL_CENTER = "control_center";
    static final String MODE_LAUNCHER_MENU = "launcher_menu";
    static final String MODE_APP_LIBRARY = "app_library";
    static final String MODE_CHANNEL_SOURCES = "channel_sources";
    static final String MODE_LIVESCORE_FILTER = "livescore_filter";
    static final String MODE_LOCATION = "location";

    private final Handler main = new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private float density;
    private Dialog activeDialog;
    private ControlCenter controlCenter;
    private AppLibraryDialog appLibrary;
    private int dialogSeq = 0;
    private boolean subDialogOpening = false;

    static boolean launch(Context ctx, String mode) {
        if (ctx == null || mode == null || mode.isEmpty()) return false;
        try {
            Intent i = new Intent(ctx.getApplicationContext(), RemoteDialogHostActivity.class);
            i.putExtra(EXTRA_MODE, mode);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            ctx.getApplicationContext().startActivity(i);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(LauncherLocale.wrap(newBase));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        overridePendingTransition(0, 0);
        density = getResources().getDisplayMetrics().density;
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.TRANSPARENT);
        setContentView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        showFromIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        showFromIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        TvWebRemoteServer.setActiveActivity(this);
    }

    @Override
    protected void onPause() {
        TvWebRemoteServer.clearActiveActivity(this);
        super.onPause();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event != null && event.getKeyCode() == KeyEvent.KEYCODE_BACK
                && event.getAction() == KeyEvent.ACTION_UP
                && controlCenter != null && controlCenter.isOpen()
                && activeDialog == null && appLibrary == null) {
            controlCenter.close();
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onDestroy() {
        dialogSeq++;
        subDialogOpening = false;
        dismissActiveSurfaces();
        super.onDestroy();
    }

    @Override
    public void finish() {
        super.finish();
        overridePendingTransition(0, 0);
    }

    private void dismissActiveSurfaces() {
        Dialog prev = activeDialog;
        activeDialog = null;
        try {
            if (prev != null && prev.isShowing()) prev.dismiss();
        } catch (Throwable ignored) {}

        AppLibraryDialog prevLib = appLibrary;
        appLibrary = null;
        try {
            if (prevLib != null) prevLib.close();
        } catch (Throwable ignored) {}

        ControlCenter prevCc = controlCenter;
        controlCenter = null;
        try {
            if (prevCc != null && prevCc.isOpen()) prevCc.close();
        } catch (Throwable ignored) {}

        if (root != null) root.setBackgroundColor(Color.TRANSPARENT);
    }

    private void finishIfCurrent(int seq) {
        if (seq == dialogSeq && !subDialogOpening && !isFinishing() && !isDestroyed()) {
            finish();
        }
    }

    private void showFromIntent(Intent intent) {
        String mode = intent == null ? null : intent.getStringExtra(EXTRA_MODE);
        if (mode == null || mode.isEmpty()) {
            finish();
            return;
        }
        final int seq = ++dialogSeq;
        subDialogOpening = false;
        dismissActiveSurfaces();

        Runnable onDismiss = () -> finishIfCurrent(seq);

        if (MODE_SPEED_TEST.equals(mode)) {
            activeDialog = SpeedTestDialog.show(this, onDismiss);
            if (activeDialog == null) finishIfCurrent(seq);
        } else if (MODE_POPUP_DURATIONS.equals(mode)) {
            activeDialog = PopupDurations.showDialog(this, () -> MainActivity.markOverlayDirty(false), onDismiss);
            if (activeDialog == null) finishIfCurrent(seq);
        } else if (MODE_QR.equals(mode)) {
            activeDialog = MainActivity.showWebRemoteDialog(this, onDismiss);
            if (activeDialog == null) finishIfCurrent(seq);
        } else if (MODE_CONTROL_CENTER.equals(mode)) {
            root.post(() -> {
                if (seq != dialogSeq || isFinishing() || isDestroyed()) return;
                openFloatingControlCenter(seq);
            });
        } else if (MODE_LAUNCHER_MENU.equals(mode)) {
            activeDialog = showFloatingLauncherMenu(seq);
            if (activeDialog == null) finishIfCurrent(seq);
        } else if (MODE_APP_LIBRARY.equals(mode)) {
            root.post(() -> {
                if (seq != dialogSeq || isFinishing() || isDestroyed()) return;
                openFloatingAppLibrary(seq);
            });
        } else if (MODE_CHANNEL_SOURCES.equals(mode)) {
            showFloatingChannelSourcesDialog(seq);
        } else if (MODE_LIVESCORE_FILTER.equals(mode)) {
            activeDialog = LiveScoreService.showFilterDialog(this, null, onDismiss);
            if (activeDialog == null) finishIfCurrent(seq);
        } else if (MODE_LOCATION.equals(mode)) {
            activeDialog = LocationSettingsDialog.show(this, () -> MainActivity.markOverlayDirty(false), onDismiss);
            if (activeDialog == null) finishIfCurrent(seq);
        } else {
            finish();
        }
    }

    // -------------------------------------------------------------------------
    // 1. TRUE FLOATING tvOS CONTROL CENTER OVERLAY
    // -------------------------------------------------------------------------

    private void openFloatingControlCenter(int seq) {
        root.setBackgroundColor(Color.TRANSPARENT);
        root.removeAllViews();
        ControlCenter cc = new ControlCenter(this, root, new ControlCenter.Actions() {
            @Override
            public String wifiStatus() {
                NetworkQuickDialog.WifiSnapshot snap = NetworkQuickDialog.readWifi(RemoteDialogHostActivity.this);
                if (snap != null && snap.activeTitle != null && !snap.activeTitle.trim().isEmpty()) {
                    return snap.activeTitle.trim();
                }
                return LauncherLocale.pick(RemoteDialogHostActivity.this, "Wi-Fi & Jaringan", "Network");
            }

            @Override
            public boolean vpnActive() {
                return isVpnConnected();
            }

            @Override
            public String storageStatus() {
                try {
                    StatFs sf = new StatFs(Environment.getDataDirectory().getPath());
                    return LauncherLocale.pick(RemoteDialogHostActivity.this, "Sisa ", "Free ")
                            + SystemMonitor.formatBytes(sf.getAvailableBytes());
                } catch (Throwable ignored) {
                    return LauncherLocale.pick(RemoteDialogHostActivity.this, "Ruang perangkat", "Device storage");
                }
            }

            @Override
            public String ramStatus() {
                return LauncherLocale.pick(RemoteDialogHostActivity.this, "Sisa ", "Free ")
                        + TvBooster.availMb(RemoteDialogHostActivity.this) + " MB";
            }

            @Override
            public String weatherStatus() {
                DeviceLocation.Info loc = DeviceLocation.get(RemoteDialogHostActivity.this);
                return loc != null && loc.city != null && !loc.city.isEmpty() ? loc.city : "Pematangsiantar";
            }

            @Override
            public String nextPrayerStatus() {
                return LauncherLocale.pick(RemoteDialogHostActivity.this, "Tahan OK: Tes Popup", "Hold OK: Test Popup");
            }

            @Override
            public boolean liveScoreEnabled() {
                return LiveScoreService.isEnabled(RemoteDialogHostActivity.this);
            }

            @Override
            public boolean ambientMusicEnabled() {
                return StorageMonitor.isAmbientMusicEnabled(RemoteDialogHostActivity.this);
            }

            @Override
            public boolean weeklyCleanEnabled() {
                return StorageMonitor.isWeeklyCleanEnabled(RemoteDialogHostActivity.this);
            }

            @Override
            public String webRemoteUrl() {
                return TvWebRemoteServer.localUrl(RemoteDialogHostActivity.this);
            }

            @Override
            public void openWeatherForecast() {
                launchActivitySafe(new Intent(RemoteDialogHostActivity.this, WeatherForecastActivity.class));
            }

            @Override
            public void openBmkgLatest() {
                BmkgQuakeMonitor.showLatestNow(RemoteDialogHostActivity.this);
            }

            @Override
            public void openWifi() {
                openSubDialogAfterDrawer(() -> showFloatingWifiDialog(dialogSeq));
            }

            @Override
            public void openWifiLong() {
                openSubDialogAfterDrawer(() -> {
                    final int s = dialogSeq;
                    activeDialog = SpeedTestDialog.show(RemoteDialogHostActivity.this, () -> finishIfCurrent(s));
                });
            }

            @Override
            public void openBluetooth() {
                openSubDialogAfterDrawer(() -> showFloatingBluetoothDialog(dialogSeq));
            }

            @Override
            public void openStorage() {
                launchActivitySafe(new Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS));
            }

            @Override
            public void boostRam() {
                TvBooster.Result res = TvBooster.boost(RemoteDialogHostActivity.this);
                boolean deep = HomeKeyService.startAllAppsCacheClean(res.freedRamMb, res.killedApps);
                if (!deep) {
                    LiveScoreService.showCustomBanner(RemoteDialogHostActivity.this, "Boost RAM TV", res.summary(), 10);
                }
            }

            @Override
            public void toggleWeeklyClean() {
                boolean next = !StorageMonitor.isWeeklyCleanEnabled(RemoteDialogHostActivity.this);
                StorageMonitor.setWeeklyCleanEnabled(RemoteDialogHostActivity.this, next);
                Toast.makeText(RemoteDialogHostActivity.this,
                        next ? "Auto-Clean Cache Mingguan diaktifkan" : "Auto-Clean Cache Mingguan dimatikan",
                        Toast.LENGTH_SHORT).show();
            }

            @Override
            public void openSportsHub() {
                launchActivitySafe(new Intent(RemoteDialogHostActivity.this, SportsHubActivity.class));
            }

            @Override
            public void testLiveScore() {
                LiveScoreService.showTestPreview(RemoteDialogHostActivity.this);
            }

            @Override
            public void showWebRemoteInfo() {
                openSubDialogAfterDrawer(() -> {
                    final int s = dialogSeq;
                    activeDialog = MainActivity.showWebRemoteDialog(RemoteDialogHostActivity.this, () -> finishIfCurrent(s));
                });
            }

            @Override
            public void openTvGuide() {
                launchActivitySafe(new Intent(RemoteDialogHostActivity.this, TvGuideActivity.class));
            }

            @Override
            public void openShowReminders() {
                launchActivitySafe(new Intent(RemoteDialogHostActivity.this, ShowReminderActivity.class));
            }

            @Override
            public void openPrayerApp() {
                launchActivitySafe(new Intent(RemoteDialogHostActivity.this, PrayerHubActivity.class));
            }

            @Override
            public void previewPrayerPopup() {
                previewPrayerPopupStatic(RemoteDialogHostActivity.this);
            }

            @Override
            public void openSleepTimer() {
                launchPackageSafe("io.github.luyzfernando08.sleeptimer");
            }

            @Override
            public void startScreensaver() {
                Intent i = new Intent(Intent.ACTION_MAIN);
                i.setClassName("com.android.systemui", "com.android.systemui.Somnambulator");
                launchActivitySafe(i);
            }

            @Override
            public void toggleAmbientMusic() {
                boolean next = !StorageMonitor.isAmbientMusicEnabled(RemoteDialogHostActivity.this);
                StorageMonitor.setAmbientMusicEnabled(RemoteDialogHostActivity.this, next);
                MainActivity.markOverlayDirty(false);
                String durLbl = StorageMonitor.formatAmbientSec(RemoteDialogHostActivity.this,
                        StorageMonitor.getAmbientMusicConfiguredSec(RemoteDialogHostActivity.this));
                Toast.makeText(RemoteDialogHostActivity.this,
                        next ? ("Mode Ambient Musik Otomatis (" + durLbl + ") aktif")
                                : "Mode Ambient Musik Otomatis dimatikan",
                        Toast.LENGTH_SHORT).show();
            }

            @Override
            public void openPopupDurations() {
                openSubDialogAfterDrawer(() -> {
                    final int s = dialogSeq;
                    activeDialog = PopupDurations.showDialog(RemoteDialogHostActivity.this,
                            () -> MainActivity.markOverlayDirty(false),
                            () -> finishIfCurrent(s));
                });
            }

            @Override
            public String channelSourcesSummary() {
                return TvChannels.enabledSummary(RemoteDialogHostActivity.this);
            }

            @Override
            public void openChannelSources() {
                openSubDialogAfterDrawer(() -> showFloatingChannelSourcesDialog(dialogSeq));
            }

            @Override
            public String liveScoreFilterSummary() {
                return LiveScoreService.filterSummary(RemoteDialogHostActivity.this);
            }

            @Override
            public void openLiveScoreFilter() {
                openSubDialogAfterDrawer(() -> {
                    final int s = dialogSeq;
                    activeDialog = LiveScoreService.showFilterDialog(RemoteDialogHostActivity.this, null,
                            () -> finishIfCurrent(s));
                });
            }

            @Override
            public void openTvSettings() {
                launchActivitySafe(new Intent(Settings.ACTION_SETTINGS));
            }

            @Override
            public void openLauncherMenu() {
                openSubDialogAfterDrawer(() -> activeDialog = showFloatingLauncherMenu(dialogSeq));
            }

            @Override
            public void onClosed() {
                finishIfCurrent(seq);
            }
        });
        controlCenter = cc;
        cc.open();
    }

    static boolean previewPrayerPopupStatic(Context ctx) {
        try {
            DeviceLocation.Info loc = DeviceLocation.get(ctx);
            Intent i = new Intent();
            i.setClassName("com.majnioui.tv.prayer", "com.majnioui.tv.prayer.MainActivity");
            i.putExtra("preview_popup", true);
            i.putExtra("prayer_name", "Asr");
            i.putExtra("prayer_time", "15:48");
            i.putExtra("place", loc != null && loc.city != null ? loc.city : "Pematangsiantar");
            i.putExtra("duration_seconds", PopupDurations.prayerSec(ctx));
            i.putExtra("dark_mode", GlassTheme.isDark(ctx));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void openSubDialogAfterDrawer(Runnable opener) {
        subDialogOpening = true;
        final int targetSeq = ++dialogSeq;
        main.postDelayed(() -> {
            if (targetSeq != dialogSeq || isFinishing() || isDestroyed()) return;
            subDialogOpening = false;
            opener.run();
            if (activeDialog == null && appLibrary == null && (controlCenter == null || !controlCenter.isOpen())) {
                finishIfCurrent(targetSeq);
            }
        }, 215L);
    }

    private boolean isVpnConnected() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    // -------------------------------------------------------------------------
    // 2. TRUE FLOATING APP LIBRARY OVERLAY
    // -------------------------------------------------------------------------

    private void openFloatingAppLibrary(int seq) {
        root.setBackgroundColor(GlassTheme.modalBackdropColor(this));
        Config cfg = Config.load(this);
        java.util.Set<String> onHomeSet = LibraryApps.load(this);
        AppLibraryDialog lib = new AppLibraryDialog(
                this,
                MotionFX.isEnabled(this),
                PerfMode.isLite(this),
                false,
                true,
                onHomeSet::contains,
                () -> MainActivity.markOverlayDirty(false),
                () -> {
                    appLibrary = null;
                    root.setBackgroundColor(Color.TRANSPARENT);
                    finishIfCurrent(seq);
                },
                cfg.libraryExcludedApps == null ? Collections.emptySet() : new HashSet<>(cfg.libraryExcludedApps));
        appLibrary = lib;
        lib.show();
    }

    // -------------------------------------------------------------------------
    // 3. TRUE FLOATING MENU HOME OVERLAY (Liquid Glass + GlassScrollBar + Adaptive Dark/Light)
    // -------------------------------------------------------------------------

    private Dialog showFloatingLauncherMenu(int seq) {
        Dialog dlg = createGlassModalDialog();
        FrameLayout outer = new FrameLayout(this);
        outer.setClipChildren(false);
        outer.setClipToPadding(false);
        outer.setOnClickListener(v -> dlg.dismiss());

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClickable(true);
        card.setClipChildren(false);
        card.setClipToPadding(false);
        card.setPadding(dp(24), dp(20), dp(24), dp(16));

        TextView kicker = mkText(LauncherLocale.pick(this, "MENU HOME · OVERLAY CEPAT", "HOME MENU · QUICK OVERLAY"),
                10f, 700, 0xFF7DD3FC);
        kicker.setLetterSpacing(0.15f);
        card.addView(kicker);

        TextView title = mkText(LauncherLocale.pick(this, "Setelan Cepat Launcher", "Quick Launcher Settings"),
                19f, 700, Color.WHITE);
        title.setPadding(0, dp(3), 0, dp(10));
        card.addView(title);

        FrameLayout scrollWrap = new FrameLayout(this);
        scrollWrap.setClipChildren(false);
        scrollWrap.setClipToPadding(false);

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sv.setFocusable(false);
        sv.setClipChildren(true);
        sv.setClipToPadding(true);
        sv.setOutlineProvider(android.view.ViewOutlineProvider.BOUNDS);
        sv.setClipToOutline(true);

        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setClipChildren(false);
        list.setClipToPadding(false);
        // Generous horizontal padding so 1.015x focus scale + right GlassScrollBar NEVER clip!
        list.setPadding(dp(8), dp(6), dp(16), dp(6));
        sv.addView(list, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        scrollWrap.addView(sv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(396)));
        GlassScrollBar.attach(scrollWrap, sv, 0, false);
        card.addView(scrollWrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(396)));

        // Footer bar: Hint + Close pill
        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setClipChildren(false);
        footer.setClipToPadding(false);
        footer.setPadding(dp(8), dp(12), dp(8), dp(2));

        TextView hintTv = mkText(LauncherLocale.pick(this, "OK: Ubah Setelan  ·  Back: Tutup", "OK: Change  ·  Back: Close"),
                11.5f, 500, 0xB8FFFFFF);
        footer.addView(hintTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnClose = makeFooterPill(LauncherLocale.pick(this, "Tutup", "Close"), dlg::dismiss);
        footer.addView(btnClose);
        card.addView(footer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final Runnable[] rebuildRows = new Runnable[1];
        rebuildRows[0] = () -> {
            int prevFocusIdx = 0;
            for (int i = 0; i < list.getChildCount(); i++) {
                if (list.getChildAt(i).hasFocus()) { prevFocusIdx = i; break; }
            }
            boolean dark = GlassTheme.isDark(this);
            if (dlg.getWindow() != null) {
                dlg.getWindow().setBackgroundDrawable(new ColorDrawable(GlassTheme.modalBackdropColor(this)));
            }
            card.setBackground(GlassTheme.modalPanelDrawable(this, dp(24)));
            kicker.setTextColor(0xFF7DD3FC);
            title.setTextColor(Color.WHITE);
            hintTv.setTextColor(0xE0FFFFFF);
            styleFooterPill(btnClose, btnClose.isFocused());
            GlassTheme.enhanceLightReadability(card);

            list.removeAllViews();
            addMenuRow(list, LauncherLocale.pick(this, "Setelan Launcher Lengkap", "Full Launcher Settings"),
                    LauncherLocale.pick(this, "Buka", "Open"), () -> {
                        dlg.dismiss();
                        launchActivitySafe(new Intent(this, LauncherSettingsActivity.class));
                    });
            addMenuRow(list, LauncherLocale.pick(this, "Lokasi TV (Otomatis / Manual)", "TV Location (Auto / Manual)"),
                    DeviceLocation.get(this).city, () ->
                            LocationSettingsDialog.show(this, () -> {
                                MainActivity.markOverlayDirty(false);
                                rebuildRows[0].run();
                            }));
            addMenuRow(list, LauncherLocale.pick(this, "Bahasa Launcher", "Launcher Language"),
                    LauncherLocale.summaryLabel(this), () -> showLanguagePickerDialog(rebuildRows[0]));
            addMenuRow(list, LauncherLocale.pick(this, "Buka Saat Boot", "Start on Boot"),
                    startOnBootSummary(), () -> showStartOnBootPickerDialog(rebuildRows[0]));
            addMenuRow(list, "Wallpaper", AutoWallpaperManager.statusLabel(this), () -> {
                MainActivity.markOverlayDirty(false);
                AutoWallpaperManager.showSettingsDialog(this, null);
            });
            addMenuRow(list, LauncherLocale.pick(this, "Mode Liquid Glass", "Liquid Glass Mode"),
                    GlassTheme.label(this), () -> {
                        GlassTheme.toggle(this);
                        MainActivity.markOverlayDirty(false);
                        rebuildRows[0].run();
                    });
            addMenuRow(list, LauncherLocale.pick(this, "Mode Performa", "Performance Mode"),
                    PerfMode.label(this), () -> {
                        boolean lite = PerfMode.toggle(this);
                        MainActivity.markOverlayDirty(false);
                        Toast.makeText(this,
                                lite ? LauncherLocale.pick(this, "Mode Lite aktif", "Lite Mode active")
                                        : LauncherLocale.pick(this, "Mode Regular aktif", "Regular Mode active"),
                                Toast.LENGTH_SHORT).show();
                        rebuildRows[0].run();
                    });
            addMenuRow(list, LauncherLocale.pick(this, "Trim RAM Otomatis", "Auto RAM Trim"),
                    MemoryTrimPolicy.label(this), () -> {
                        boolean on = MemoryTrimPolicy.toggleAutoTrim(this);
                        Toast.makeText(this,
                                on ? LauncherLocale.pick(this, "Trim RAM Otomatis aktif", "Auto RAM Trim enabled")
                                        : LauncherLocale.pick(this, "Trim RAM Otomatis mati", "Auto RAM Trim disabled"),
                                Toast.LENGTH_SHORT).show();
                        rebuildRows[0].run();
                    });
            addMenuRow(list, LauncherLocale.pick(this, "Animasi Transisi", "Transition Animations"),
                    MotionFX.label(this), () -> {
                        boolean on = MotionFX.toggle(this);
                        Toast.makeText(this,
                                on ? LauncherLocale.pick(this, "Animasi Transisi aktif", "Transition Animations enabled")
                                        : LauncherLocale.pick(this, "Animasi Transisi dimatikan", "Transition Animations disabled"),
                                Toast.LENGTH_SHORT).show();
                        rebuildRows[0].run();
                    });

            final int focusIdx = Math.min(prevFocusIdx, Math.max(0, list.getChildCount() - 1));
            if (list.getChildCount() > focusIdx) {
                View target = list.getChildAt(focusIdx);
                target.post(target::requestFocus);
            }
        };
        rebuildRows[0].run();

        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(dp(600), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        outer.addView(card, clp);

        dlg.setContentView(outer);
        dlg.setOnKeyListener((di, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_BACK && event.getAction() == KeyEvent.ACTION_UP) {
                dlg.dismiss();
                return true;
            }
            return false;
        });
        dlg.setOnDismissListener(di -> finishIfCurrent(seq));
        dlg.show();
        return dlg;
    }

    private void showLanguagePickerDialog(Runnable onUpdated) {
        Dialog dlg = createGlassModalDialog();
        FrameLayout outer = new FrameLayout(this);
        outer.setOnClickListener(v -> dlg.dismiss());

        boolean dark = GlassTheme.isDark(this);
        LinearLayout card = buildGlassCard(
                LauncherLocale.pick(this, "BAHASA LAUNCHER", "LAUNCHER LANGUAGE"),
                LauncherLocale.pick(this, "Pilih Bahasa Tampilan TV", "Choose Display Language"),
                dark);

        FrameLayout sw = new FrameLayout(this);
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sv.setFocusable(false);
        sv.setClipChildren(true);
        sv.setClipToPadding(true);
        sv.setOutlineProvider(android.view.ViewOutlineProvider.BOUNDS);
        sv.setClipToOutline(true);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setClipChildren(false);
        list.setClipToPadding(false);
        list.setPadding(dp(8), dp(6), dp(16), dp(6));

        String cur = LauncherLocale.getOverride(this);
        int focusIdx = 0;
        for (int i = 0; i < LauncherLocale.CHOICES.length; i++) {
            final int idx = i;
            boolean sel = LauncherLocale.CHOICES[i][0].equalsIgnoreCase(cur);
            if (sel) focusIdx = i;
            addMenuRow(list, LauncherLocale.CHOICES[i][1], sel ? "✓ AKTIF" : "", () -> {
                LauncherLocale.setOverride(this, LauncherLocale.CHOICES[idx][0]);
                MainActivity.markOverlayDirty(true);
                Toast.makeText(this,
                        LauncherLocale.pick(this, "Bahasa diperbarui: ", "Language updated: ")
                                + LauncherLocale.CHOICES[idx][1],
                        Toast.LENGTH_SHORT).show();
                if (onUpdated != null) onUpdated.run();
                dlg.dismiss();
            });
        }
        sv.addView(list, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sw.addView(sv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(320)));
        GlassScrollBar.attach(sw, sv, 0, false);
        card.addView(sw, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(320)));

        outer.addView(card, new FrameLayout.LayoutParams(dp(500), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        dlg.setContentView(outer);
        dlg.show();
        if (list.getChildCount() > focusIdx) {
            View t = list.getChildAt(focusIdx);
            t.post(t::requestFocus);
        }
    }

    private String startOnBootSummary() {
        Config cfg = Config.load(this);
        String pkg = OpenOnStart.effective(this, cfg.bootToLiveTv, cfg.liveTvPackage);
        if (pkg.isEmpty()) return LauncherLocale.pick(this, "Mati", "Off");
        try {
            PackageManager pm = getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Throwable ignored) {
            return pkg;
        }
    }

    private void showStartOnBootPickerDialog(Runnable onUpdated) {
        Config cfg = Config.load(this);
        String cur = OpenOnStart.effective(this, cfg.bootToLiveTv, cfg.liveTvPackage);
        PackageManager pm = getPackageManager();
        Map<String, String> found = new LinkedHashMap<>();
        for (String cat : new String[]{Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER}) {
            List<ResolveInfo> ris = pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(cat), 0);
            for (ResolveInfo ri : ris) {
                if (ri.activityInfo == null || !ri.activityInfo.exported) continue;
                String p = ri.activityInfo.packageName;
                if (p.equals(getPackageName()) || found.containsKey(p)) continue;
                CharSequence lbl = ri.loadLabel(pm);
                found.put(p, lbl == null ? p : lbl.toString());
            }
        }
        List<String> pkgs = new ArrayList<>();
        List<String> names = new ArrayList<>();
        pkgs.add("");
        names.add(LauncherLocale.pick(this, "Mati (Tetap di Beranda)", "Off (Stay on Home)"));
        List<Map.Entry<String, String>> sorted = new ArrayList<>(found.entrySet());
        Collections.sort(sorted, (a, b) -> a.getValue().compareToIgnoreCase(b.getValue()));
        for (Map.Entry<String, String> e : sorted) {
            pkgs.add(e.getKey());
            names.add(e.getValue());
        }

        Dialog dlg = createGlassModalDialog();
        FrameLayout outer = new FrameLayout(this);
        outer.setOnClickListener(v -> dlg.dismiss());

        boolean dark = GlassTheme.isDark(this);
        LinearLayout card = buildGlassCard(
                LauncherLocale.pick(this, "START ON BOOT", "START ON BOOT"),
                LauncherLocale.pick(this, "Buka Aplikasi Otomatis Saat Boot", "Auto-Launch App on Boot"),
                dark);

        FrameLayout sw = new FrameLayout(this);
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sv.setFocusable(false);
        sv.setClipChildren(true);
        sv.setClipToPadding(true);
        sv.setOutlineProvider(android.view.ViewOutlineProvider.BOUNDS);
        sv.setClipToOutline(true);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setClipChildren(false);
        list.setClipToPadding(false);
        list.setPadding(dp(8), dp(6), dp(16), dp(6));

        int focusIdx = 0;
        for (int i = 0; i < pkgs.size(); i++) {
            final int idx = i;
            boolean sel = pkgs.get(i).equals(cur);
            if (sel) focusIdx = i;
            addMenuRow(list, names.get(i), sel ? "✓ AKTIF" : "", () -> {
                String chosen = pkgs.get(idx);
                SharedPreferences sp = getSharedPreferences(Config.SETTINGS_NAME, MODE_PRIVATE);
                if (chosen.isEmpty()) {
                    sp.edit().putString(OpenOnStart.KEY, "").apply();
                } else {
                    OpenOnStart.skipThisBoot(this);
                    sp.edit().putString(OpenOnStart.KEY, chosen).apply();
                }
                MainActivity.markOverlayDirty(false);
                Toast.makeText(this, "Start on Boot: " + names.get(idx), Toast.LENGTH_SHORT).show();
                if (onUpdated != null) onUpdated.run();
                dlg.dismiss();
            });
        }
        sv.addView(list, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sw.addView(sv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(340)));
        GlassScrollBar.attach(sw, sv, 0, false);
        card.addView(sw, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(340)));

        outer.addView(card, new FrameLayout.LayoutParams(dp(540), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        dlg.setContentView(outer);
        dlg.show();
        if (list.getChildCount() > focusIdx) {
            View t = list.getChildAt(focusIdx);
            t.post(t::requestFocus);
        }
    }

    // -------------------------------------------------------------------------
    // 4. FLOATING SUB-DIALOGS (Wi-Fi, Bluetooth, Channel Sources)
    // -------------------------------------------------------------------------

    private void showFloatingWifiDialog(int seq) {
        NetworkQuickDialog.triggerWifiScan(this);
        NetworkQuickDialog.WifiSnapshot snap = NetworkQuickDialog.readWifi(this);
        Dialog dlg = createGlassModalDialog();
        FrameLayout outer = new FrameLayout(this);
        outer.setOnClickListener(v -> dlg.dismiss());

        boolean dark = GlassTheme.isDark(this);
        LinearLayout card = buildGlassCard("JARINGAN TV",
                "Wi-Fi · " + (snap != null ? snap.activeTitle : "Jaringan"), dark);

        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setClipChildren(false);
        list.setClipToPadding(false);
        list.setPadding(dp(8), dp(4), dp(8), dp(4));
        card.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (snap != null) {
            addMenuRow(list, snap.activeTitle, snap.activeStatus, () -> {
                dlg.dismiss();
                launchActivitySafe(new Intent(Settings.ACTION_WIFI_SETTINGS));
            });
            int shown = 0;
            for (NetworkQuickDialog.WifiEntry entry : snap.nearby) {
                if (shown++ >= 5) break;
                addMenuRow(list, entry.ssid, entry.status, () -> {
                    dlg.dismiss();
                    launchActivitySafe(new Intent(Settings.ACTION_WIFI_SETTINGS));
                });
            }
        }
        addMenuRow(list, "Speed Test Koneksi", "Ookla Gauge", () -> {
            subDialogOpening = true;
            final int s = ++dialogSeq;
            dlg.dismiss();
            subDialogOpening = false;
            activeDialog = SpeedTestDialog.show(this, () -> finishIfCurrent(s));
        });
        addMenuRow(list, "Setelan Wi-Fi Android", "Buka", () -> {
            dlg.dismiss();
            launchActivitySafe(new Intent(Settings.ACTION_WIFI_SETTINGS));
        });

        outer.addView(card, new FrameLayout.LayoutParams(dp(520), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        dlg.setContentView(outer);
        dlg.setOnDismissListener(di -> finishIfCurrent(seq));
        dlg.show();
        if (list.getChildCount() > 0) list.getChildAt(0).post(list.getChildAt(0)::requestFocus);
        activeDialog = dlg;
    }

    private void showFloatingBluetoothDialog(int seq) {
        NetworkQuickDialog.BtSnapshot snap = NetworkQuickDialog.readBluetooth();
        Dialog dlg = createGlassModalDialog();
        FrameLayout outer = new FrameLayout(this);
        outer.setOnClickListener(v -> dlg.dismiss());

        boolean dark = GlassTheme.isDark(this);
        LinearLayout card = buildGlassCard("AKSESORIS & REMOTE",
                "Bluetooth · " + (snap.enabled ? "Aktif" : "Nonaktif"), dark);

        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setClipChildren(false);
        list.setClipToPadding(false);
        list.setPadding(dp(8), dp(4), dp(8), dp(4));
        card.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (snap.supported) {
            addMenuRow(list, snap.enabled ? "Matikan Bluetooth" : "Aktifkan Bluetooth",
                    snap.enabled ? "ON" : "OFF", () -> {
                        boolean ok = NetworkQuickDialog.toggleBluetooth();
                        if (ok) {
                            Toast.makeText(this,
                                    snap.enabled ? "Mematikan Bluetooth..." : "Mengaktifkan Bluetooth...",
                                    Toast.LENGTH_SHORT).show();
                            dlg.dismiss();
                        } else {
                            dlg.dismiss();
                            launchActivitySafe(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
                        }
                    });
        }
        int shown = 0;
        for (NetworkQuickDialog.BtDeviceEntry dev : snap.devices) {
            if (shown++ >= 5) break;
            addMenuRow(list, dev.name, dev.status, () -> {
                dlg.dismiss();
                launchActivitySafe(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
            });
        }
        addMenuRow(list, "Setelan Bluetooth Android", "Buka", () -> {
            dlg.dismiss();
            launchActivitySafe(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
        });

        outer.addView(card, new FrameLayout.LayoutParams(dp(520), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        dlg.setContentView(outer);
        dlg.setOnDismissListener(di -> finishIfCurrent(seq));
        dlg.show();
        if (list.getChildCount() > 0) list.getChildAt(0).post(list.getChildAt(0)::requestFocus);
        activeDialog = dlg;
    }

    private void showFloatingChannelSourcesDialog(int seq) {
        List<TvChannels.ChannelAppOption> apps = TvChannels.discoverChannelApps(this);
        if (apps.isEmpty()) {
            Toast.makeText(this, "Belum ada aplikasi sumber channel terdeteksi", Toast.LENGTH_SHORT).show();
            finishIfCurrent(seq);
            return;
        }
        Dialog dlg = createGlassModalDialog();
        FrameLayout outer = new FrameLayout(this);
        outer.setOnClickListener(v -> dlg.dismiss());

        boolean dark = GlassTheme.isDark(this);
        LinearLayout card = buildGlassCard("SUMBER CHANNEL BERANDA",
                LauncherLocale.pick(this, "Aktif / Nonaktif Aplikasi Channel", "Enable / Disable Channel Apps"), dark);

        FrameLayout sw = new FrameLayout(this);
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sv.setFocusable(false);
        sv.setClipChildren(true);
        sv.setClipToPadding(true);
        sv.setOutlineProvider(android.view.ViewOutlineProvider.BOUNDS);
        sv.setClipToOutline(true);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setClipChildren(false);
        list.setClipToPadding(false);
        list.setPadding(dp(8), dp(6), dp(16), dp(6));

        final Runnable[] rebuild = new Runnable[1];
        rebuild[0] = () -> {
            int prevFocus = 0;
            for (int i = 0; i < list.getChildCount(); i++) {
                if (list.getChildAt(i).hasFocus()) { prevFocus = i; break; }
            }
            list.removeAllViews();
            for (TvChannels.ChannelAppOption opt : apps) {
                addMenuRow(list, opt.label, opt.enabled ? "✓ AKTIF" : "NONAKTIF", () -> {
                    opt.enabled = !opt.enabled;
                    TvChannels.setPkgEnabled(this, opt.pkg, opt.enabled);
                    MainActivity.markOverlayDirty(false);
                    rebuild[0].run();
                });
            }
            if (list.getChildCount() > prevFocus) {
                View t = list.getChildAt(prevFocus);
                t.post(t::requestFocus);
            }
        };
        rebuild[0].run();

        sv.addView(list, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        int listH = Math.min(dp(320), dp(Math.max(120, apps.size() * 54 + 16)));
        sw.addView(sv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, listH));
        GlassScrollBar.attach(sw, sv, 0, false);
        card.addView(sw, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, listH));

        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.END);
        footer.setPadding(dp(8), dp(10), dp(8), dp(2));
        footer.addView(makeFooterPill(LauncherLocale.pick(this, "Selesai", "Done"), dlg::dismiss));
        card.addView(footer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        outer.addView(card, new FrameLayout.LayoutParams(dp(540), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        dlg.setContentView(outer);
        dlg.setOnDismissListener(di -> finishIfCurrent(seq));
        dlg.show();
        activeDialog = dlg;
    }

    // -------------------------------------------------------------------------
    // UI & Launch Helpers
    // -------------------------------------------------------------------------

    private Dialog createGlassModalDialog() {
        Dialog dlg = new Dialog(this, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(new ColorDrawable(GlassTheme.modalBackdropColor(this)));
            dlg.getWindow().setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
        }
        return dlg;
    }

    private LinearLayout buildGlassCard(String kickerText, String titleText, boolean dark) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClickable(true);
        card.setClipChildren(false);
        card.setClipToPadding(false);
        card.setPadding(dp(24), dp(20), dp(24), dp(16));
        card.setBackground(GlassTheme.modalPanelDrawable(this, dp(24)));

        TextView kicker = mkText(kickerText, 10f, 700, 0xFF7DD3FC);
        kicker.setLetterSpacing(0.15f);
        card.addView(kicker);

        TextView hdr = mkText(titleText, 18.5f, 700, Color.WHITE);
        hdr.setPadding(0, dp(3), 0, dp(10));
        card.addView(hdr);
        GlassTheme.enhanceLightReadability(card);
        return card;
    }

    private TextView makeFooterPill(String label, Runnable onClick) {
        TextView btn = mkText(label, 12.5f, 700, Color.WHITE);
        btn.setGravity(Gravity.CENTER);
        btn.setFocusable(true);
        btn.setClickable(true);
        btn.setPadding(dp(24), dp(8), dp(24), dp(8));
        styleFooterPill(btn, false);
        btn.setOnFocusChangeListener((v, f) -> {
            styleFooterPill(btn, f);
            v.animate().scaleX(f ? 1.05f : 1f).scaleY(f ? 1.05f : 1f).setDuration(95).start();
        });
        btn.setOnClickListener(v -> onClick.run());
        return btn;
    }

    private void styleFooterPill(TextView btn, boolean focused) {
        btn.setBackground(GlassTheme.hubPillDrawable(this, focused));
        btn.setTextColor(focused ? 0xFF0A0D14 : Color.WHITE);
    }

    private void addMenuRow(LinearLayout parent, String title, String badge, Runnable action) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setFocusable(true);
        row.setClickable(true);
        row.setPadding(dp(14), dp(8), dp(14), dp(8));

        TextView tvTitle = mkText(title, 13.5f, 600, Color.WHITE);
        tvTitle.setSingleLine(true);
        Marquee.apply(tvTitle);
        row.addView(tvTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvBadge = mkText(badge == null ? "" : badge, 11.5f, 700, 0xFFBAE6FD);
        tvBadge.setSingleLine(true);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.leftMargin = dp(12);
        row.addView(tvBadge, blp);

        Runnable applyStyle = () -> {
            boolean f = row.isFocused();
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(12));
            if (f) {
                bg.setColor(0xF8FFFFFF);
                tvTitle.setTextColor(0xFF0A0D14);
                tvBadge.setTextColor(0xFF0369A1);
            } else {
                bg.setColor(GlassTheme.idleRowFill(this));
                bg.setStroke(dp(1), GlassTheme.idleRowStroke(this));
                tvTitle.setTextColor(Color.WHITE);
                tvBadge.setTextColor(0xFFBAE6FD);
            }
            row.setBackground(bg);
        };
        applyStyle.run();
        row.setOnFocusChangeListener((v, f) -> {
            applyStyle.run();
            v.animate().scaleX(f ? 1.015f : 1f).scaleY(f ? 1.015f : 1f).setDuration(95).start();
        });
        row.setOnClickListener(v -> action.run());

        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = dp(4);
        parent.addView(row, rlp);
    }

    private TextView mkText(String text, float sp, int weight, int color) {
        TextView v = new TextView(this);
        v.setText(text);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        v.setTextColor(color);
        try {
            Typeface base = getResources().getFont(R.font.google_sans_flex);
            v.setTypeface(Build.VERSION.SDK_INT >= 28 ? Typeface.create(base, weight, false) : base);
        } catch (Throwable ignored) {
            v.setTypeface(Typeface.DEFAULT, weight >= 600 ? Typeface.BOLD : Typeface.NORMAL);
        }
        return v;
    }

    private void launchActivitySafe(Intent i) {
        if (i == null) return;
        try {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable ignored) {}
    }

    private void launchPackageSafe(String pkg) {
        try {
            Intent i = getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
            if (i == null) i = getPackageManager().getLaunchIntentForPackage(pkg);
            if (i != null) {
                launchActivitySafe(i);
                return;
            }
        } catch (Throwable ignored) {}
        Toast.makeText(this, "Aplikasi belum terpasang", Toast.LENGTH_SHORT).show();
    }

    private int dp(float v) {
        return Math.round(v * density);
    }
}
