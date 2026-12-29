package com.gathin.tvhome;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Full-screen Apple TV Liquid Glass TV Monitor Dashboard:
 * - Tab 0: Screen Time Per App (Today)
 * - Tab 1: Storage Usage Per App (App + Data + Cache) & Internal Storage overview
 * - Tab 2: Wi-Fi / Ethernet Data Quota Used Per App (Today & 30 Days)
 */
public final class SystemMonitorActivity extends Activity {
    static final String EXTRA_TAB = "initial_tab"; // 0=screenTime, 1=storage, 2=quota

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, Drawable> iconCache = new HashMap<>();
    private float density;
    private int activeTab = 0;
    // Screen Time range: 0=Hari Ini, 1=7 Hari, 2=14 Hari, 3=30 Hari, 4=Rentang Manual
    private int screenRangeMode = 0;
    private long customScreenStartMs = 0L;
    private long customScreenEndMs = 0L;
    private int customScreenStartDaysAgo = 7;
    private int customScreenEndDaysAgo = 0;
    private SystemMonitor.ScreenTimeResult customScreenResult;
    private boolean screenQueryBusy;
    private int screenQuerySeq = 0;

    // Quota range: 0=Hari Ini, 1=7 Hari, 2=14 Hari, 3=30 Hari, 4=Rentang Manual (customStartMs..customEndMs)
    private int quotaRangeMode = 3;
    private long customQuotaStartMs = 0L;
    private long customQuotaEndMs = 0L;
    private int customStartDaysAgo = 7;
    private int customEndDaysAgo = 0;
    private SystemMonitor.QuotaResult customQuotaResult;
    private boolean quotaQueryBusy;
    private int quotaQuerySeq = 0;
    private boolean renderedOnce = false;

    private TextView btnRefresh, btnBoost, btnBack;
    private final TextView[] tabBtns = new TextView[3];
    private LiquidGlassWidgetLayout heroCard;
    private TextView heroKicker;
    private TextView heroMain;
    private TextView heroSub;
    private TextView btnQuotaWindow;
    private FrameLayout heroTrack;
    private View heroFill;
    private ScrollView listScroll;
    private LinearLayout listBox;
    private TextView statusTv;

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
        density = getResources().getDisplayMetrics().density;
        activeTab = Math.max(0, Math.min(2, getIntent().getIntExtra(EXTRA_TAB, 0)));
        buildUi();
        renderCurrent(false);
        SystemMonitor.get(this).refreshIfNeeded(main, () -> renderCurrent(false), true);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.hasExtra(EXTRA_TAB)) {
            int req = Math.max(0, Math.min(2, intent.getIntExtra(EXTRA_TAB, activeTab)));
            switchTab(req, true);
        }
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
    protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setClipChildren(false);
        root.setClipToPadding(false);
        root.setPadding(dp(44), dp(22), dp(44), dp(20));
        root.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF0A1426, 0xFF070C17, 0xFF121024}
        ));

        // 1. Header
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setClipChildren(false);
        top.setClipToPadding(false);
        top.setPadding(dp(4), dp(4), dp(4), dp(4));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.bottomMargin = dp(12);
        top.setLayoutParams(tlp);

        LinearLayout titleWrap = new LinearLayout(this);
        titleWrap.setOrientation(LinearLayout.VERTICAL);
        titleWrap.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView ey = tv(L("MONITOR TV · ANALITIK PER APLIKASI", "TV MONITOR · PER-APP ANALYTICS"), 10.5f, 600, 0xFF7DD3FC);
        ey.setLetterSpacing(0.15f);
        titleWrap.addView(ey);
        titleWrap.addView(tv(L("Waktu Layar, Penyimpanan & Kuota Data", "Screen Time, Storage & Data Usage"), 21f, 600, Color.WHITE));
        top.addView(titleWrap);

        statusTv = tv(L("Memuat data...", "Loading data..."), 11.5f, 500, 0xB8FFFFFF);
        statusTv.setPadding(0, 0, dp(12), 0);
        top.addView(statusTv);

        btnRefresh = makePill(L("↻ Muat Ulang", "↻ Refresh"), () -> {
            statusTv.setText(L("Memperbarui...", "Refreshing..."));
            SystemMonitor.get(this).refreshIfNeeded(main, () -> {
                if (activeTab == 0 && screenRangeMode != 0) {
                    loadCustomScreenTimeRange();
                } else if (activeTab == 2 && quotaRangeMode != 0 && quotaRangeMode != 3) {
                    loadCustomQuotaRange();
                } else {
                    renderCurrent(false);
                }
            }, true);
        });
        btnRefresh.setId(View.generateViewId());
        addMarginBtn(top, btnRefresh, 8);

        btnBoost = makePill(L("⚡ Bersihkan Cache", "⚡ Clear Cache"), () -> {
            TvBooster.Result r = TvBooster.boost(this);
            boolean auto = HomeKeyService.startAllAppsCacheClean(r.freedRamMb, r.killedApps);
            if (!auto) {
                Toast.makeText(this, r.summary(), Toast.LENGTH_SHORT).show();
            }
        });
        btnBoost.setId(View.generateViewId());
        addMarginBtn(top, btnBoost, 8);

        btnBack = makePill(L("← Kembali", "← Back"), this::finish);
        btnBack.setId(View.generateViewId());
        top.addView(btnBack);
        root.addView(top);

        // Top bar D-pad rules: DOWN from Back lands on Period pill when visible; else lands on active tab!
        View.OnKeyListener topBarKeys = (v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) return true;
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                lastTopBtn = v;
                if (v == btnBack && btnQuotaWindow != null && btnQuotaWindow.getVisibility() == View.VISIBLE) {
                    btnQuotaWindow.requestFocus();
                } else {
                    tabBtns[activeTab].requestFocus();
                }
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && v == btnRefresh) return true;
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && v == btnBack) return true;
            return false;
        };
        btnRefresh.setOnKeyListener(topBarKeys);
        btnBoost.setOnKeyListener(topBarKeys);
        btnBack.setOnKeyListener(topBarKeys);
        lastTopBtn = btnRefresh;
        btnRefresh.setNextFocusRightId(btnBoost.getId());
        btnBoost.setNextFocusLeftId(btnRefresh.getId());
        btnBoost.setNextFocusRightId(btnBack.getId());
        btnBack.setNextFocusLeftId(btnBoost.getId());

        // 2. 3 Category Tabs + Quota Window Toggle
        LinearLayout tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setGravity(Gravity.CENTER_VERTICAL);
        tabRow.setClipChildren(false);
        tabRow.setClipToPadding(false);
        tabRow.setPadding(dp(4), dp(4), dp(4), dp(4));
        LinearLayout.LayoutParams trlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        trlp.bottomMargin = dp(12);
        tabRow.setLayoutParams(trlp);

        String[] names = {
                L("Waktu Layar", "Screen Time"),
                L("Penyimpanan", "Storage"),
                L("Kuota Data", "Data Usage")
        };
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            TextView tab = tv(names[i], 13f, 600, Color.WHITE);
            tab.setId(View.generateViewId());
            tab.setPadding(dp(18), dp(9), dp(18), dp(9));
            tab.setFocusable(true);
            tab.setClickable(true);
            tab.setOnFocusChangeListener((v, f) -> {
                styleTab(tab, idx == activeTab, f);
                if (f && idx != activeTab) {
                    switchTab(idx, false);
                }
            });
            tab.setOnClickListener(v -> {
                if (idx != activeTab) {
                    switchTab(idx, false);
                } else {
                    focusFirstListItem();
                }
            });
            tab.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    (lastTopBtn != null && lastTopBtn.getVisibility() == View.VISIBLE ? lastTopBtn : btnRefresh).requestFocus();
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    focusFirstListItem();
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    if (idx > 0) {
                        tabBtns[idx - 1].requestFocus();
                    } else if (btnQuotaWindow != null && btnQuotaWindow.getVisibility() == View.VISIBLE) {
                        btnQuotaWindow.requestFocus();
                    }
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (idx < 2) {
                        tabBtns[idx + 1].requestFocus();
                    } else if (btnQuotaWindow != null && btnQuotaWindow.getVisibility() == View.VISIBLE) {
                        btnQuotaWindow.requestFocus();
                    }
                    return true;
                }
                return false;
            });
            tabBtns[i] = tab;
            addMarginBtn(tabRow, tab, 10);
        }

        View spacer = new View(this);
        tabRow.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        btnQuotaWindow = makePill("Periode: Hari Ini ▾", () -> showPeriodDialog(activeTab == 0));
        btnQuotaWindow.setId(View.generateViewId());
        btnQuotaWindow.setVisibility(View.VISIBLE);
        btnQuotaWindow.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                btnBack.requestFocus();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                focusFirstListItem();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                tabBtns[Math.max(0, Math.min(2, activeTab))].requestFocus();
                return true;
            }
            return keyCode == KeyEvent.KEYCODE_DPAD_RIGHT;
        });
        tabRow.addView(btnQuotaWindow);
        root.addView(tabRow);

        // 3. Hero Summary Card
        heroCard = new LiquidGlassWidgetLayout(this);
        heroCard.setLiquidAccent(0x2638BDF8, 0x10A855F7, 0.28f);
        heroCard.setOrientation(LinearLayout.HORIZONTAL);
        heroCard.setGravity(Gravity.CENTER_VERTICAL);
        heroCard.setPadding(dp(22), dp(12), dp(22), dp(12));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.bottomMargin = dp(12);
        heroCard.setLayoutParams(hlp);

        LinearLayout hl = new LinearLayout(this);
        hl.setOrientation(LinearLayout.VERTICAL);
        hl.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        heroKicker = tv("RINGKASAN", 10f, 600, 0xFF7DD3FC);
        heroKicker.setLetterSpacing(0.14f);
        hl.addView(heroKicker);
        heroMain = tv("--", 28f, 600, Color.WHITE);
        heroMain.setIncludeFontPadding(false);
        heroMain.setPadding(0, dp(2), 0, 0);
        hl.addView(heroMain);
        heroSub = tv("Memuat statistik perangkat...", 12f, 400, 0xCCFFFFFF);
        heroSub.setPadding(0, dp(2), 0, 0);
        hl.addView(heroSub);
        heroCard.addView(hl);

        heroTrack = new FrameLayout(this);
        GradientDrawable trBg = new GradientDrawable();
        trBg.setCornerRadius(dp(4));
        trBg.setColor(0x2EFFFFFF);
        heroTrack.setBackground(trBg);
        heroFill = new View(this);
        GradientDrawable flBg = new GradientDrawable();
        flBg.setCornerRadius(dp(4));
        flBg.setColor(0xFF38BDF8);
        heroFill.setBackground(flBg);
        heroTrack.addView(heroFill, new FrameLayout.LayoutParams(dp(20), ViewGroup.LayoutParams.MATCH_PARENT));
        heroCard.addView(heroTrack, new LinearLayout.LayoutParams(dp(240), dp(8)));
        root.addView(heroCard);

        // 4. Ranked App List (Scrollable Liquid Glass Cards)
        FrameLayout listWrap = new FrameLayout(this);
        listWrap.setClipChildren(true);
        listWrap.setClipToPadding(true);
        listWrap.setOutlineProvider(android.view.ViewOutlineProvider.BOUNDS);
        listWrap.setClipToOutline(true);
        listScroll = new ScrollView(this);
        listScroll.setVerticalScrollBarEnabled(false);
        listScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        listScroll.setClipChildren(true);
        listScroll.setClipToPadding(true);
        listScroll.setOutlineProvider(android.view.ViewOutlineProvider.BOUNDS);
        listScroll.setClipToOutline(true);
        listScroll.setVerticalFadingEdgeEnabled(true);
        listScroll.setFadingEdgeLength(dp(36));
        listScroll.setFocusable(false);
        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setClipChildren(true);
        listBox.setClipToPadding(true);
        listBox.setPadding(dp(6), dp(6), dp(14), dp(22));
        listScroll.addView(listBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        listWrap.addView(listScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        GlassScrollBar.attach(listWrap, listScroll, 0, false);
        root.addView(listWrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        updateTabStyles();
        tabBtns[activeTab].post(() -> tabBtns[activeTab].requestFocus());
    }

    private void switchTab(int idx, boolean focusTab) {
        int clamped = Math.max(0, Math.min(2, idx));
        if (clamped == activeTab && renderedOnce) {
            if (focusTab) tabBtns[activeTab].requestFocus();
            return;
        }
        activeTab = clamped;
        updateTabStyles();
        if (listScroll != null) listScroll.scrollTo(0, 0);
        renderCurrent(true);
        if (focusTab) tabBtns[activeTab].requestFocus();
    }

    private View lastTopBtn;
    private final int[] lastRowIdxByTab = new int[3];

    private void focusFirstListItem() {
        if (listBox == null || listBox.getChildCount() == 0) return;
        int saved = lastRowIdxByTab[Math.max(0, Math.min(2, activeTab))];
        if (saved >= 0 && saved < listBox.getChildCount()) {
            View ch = listBox.getChildAt(saved);
            if (ch != null && ch.isFocusable()) {
                ch.requestFocus();
                return;
            }
        }
        for (int i = 0; i < listBox.getChildCount(); i++) {
            View ch = listBox.getChildAt(i);
            if (ch != null && ch.isFocusable()) {
                ch.requestFocus();
                return;
            }
        }
    }

    private void updateTabStyles() {
        for (int i = 0; i < 3; i++) {
            styleTab(tabBtns[i], i == activeTab, tabBtns[i].hasFocus());
        }
        if (btnQuotaWindow != null) {
            boolean showPeriod = (activeTab == 0 || activeTab == 2);
            btnQuotaWindow.setVisibility(showPeriod ? View.VISIBLE : View.GONE);
            if (showPeriod) {
                btnQuotaWindow.setText(activeTab == 0 ? screenRangeButtonLabel() : quotaRangeButtonLabel());
            }
        }
        if (heroCard != null) {
            if (activeTab == 0) heroCard.setLiquidAccent(0x2838BDF8, 0x106366F1, 0.25f);
            else if (activeTab == 1) heroCard.setLiquidAccent(0x28A855F7, 0x10EC4899, 0.25f);
            else heroCard.setLiquidAccent(0x284ADE80, 0x1038BDF8, 0.25f);
            heroCard.invalidate();
        }
    }

    private void renderCurrent(boolean animate) {
        renderedOnce = true;
        // Preserve focused list row index if an async refresh fires while the user is browsing the list
        int restoreRowIdx = -1;
        View curFocus = getCurrentFocus();
        if (!animate && curFocus != null && curFocus.getParent() == listBox) {
            restoreRowIdx = listBox.indexOfChild(curFocus);
        }

        SystemMonitor.Snapshot s = SystemMonitor.get(this).snapshot();
        listBox.removeAllViews();
        if (s == null) {
            statusTv.setText("Memindai aplikasi STB...");
            heroKicker.setText("MEMUAT DATA");
            heroMain.setText("...");
            heroSub.setText("Mengambil data Screen Time, Storage & Kuota...");
            return;
        }
        statusTv.setText(s.usageAccessGranted ? "Izin Statistik Aktif" : "Izin Usage Access belum aktif");

        List<SystemMonitor.AppStat> items;
        long maxVal = 1L;
        int accentCol;
        if (activeTab == 0) {
            accentCol = 0xFF38BDF8;
            long totalSt;
            int spanDays;
            long earliestRec = s.earliestScreenRecordMs;
            long reqStartMs = dayStartMs(0);
            if (screenRangeMode == 0) {
                totalSt = s.totalScreenTimeMs;
                items = s.screenTimeApps;
                spanDays = 1;
                heroKicker.setText(L("WAKTU LAYAR · HARI INI", "SCREEN TIME · TODAY"));
            } else if (customScreenResult != null) {
                totalSt = customScreenResult.totalMs;
                items = customScreenResult.apps;
                spanDays = screenRangeSpanDays();
                if (customScreenResult.earliestRecordMs > 0L) earliestRec = customScreenResult.earliestRecordMs;
                reqStartMs = customScreenResult.startMs;
                heroKicker.setText("WAKTU LAYAR · " + rangeHeaderLabel(screenRangeMode, customScreenStartMs, customScreenEndMs));
            } else {
                totalSt = 0L;
                items = java.util.Collections.emptyList();
                spanDays = screenRangeSpanDays();
                heroKicker.setText("WAKTU LAYAR · " + rangeHeaderLabel(screenRangeMode, customScreenStartMs, customScreenEndMs));
                if (!screenQueryBusy) loadCustomScreenTimeRange();
            }
            heroKicker.setTextColor(accentCol);
            heroMain.setText(screenQueryBusy && screenRangeMode != 0
                    ? L("Memuat...", "Loading...") : SystemMonitor.formatDuration(totalSt));
            String sinceNote = (screenRangeMode != 0 && earliestRec > 0L && earliestRec > reqStartMs + 3_600_000L)
                    ? ("  ·  " + L("Riwayat STB sejak ", "STB log since ") + formatShortDateTime(earliestRec)
                    + L(" (reset saat reboot · arsip lokal aktif)", " (resets on reboot · local log on)")) : "";
            heroSub.setText(items.size() + L(" aplikasi aktif", " active apps") + sinceNote
                    + L("  ·  OK Info App  ·  ◀ Periode", "  ·  OK App Info  ·  ◀ Period"));
            setHeroProgress(Math.min(1f, totalSt / (float) (Math.max(1, spanDays) * 6L * 3_600_000L)), accentCol);
            if (!items.isEmpty()) maxVal = Math.max(1L, items.get(0).primaryValue);
        } else if (activeTab == 1) {
            accentCol = 0xFFA855F7;
            long used = Math.max(0L, s.storageTotalBytes - s.storageFreeBytes);
            int pct = s.storageTotalBytes > 0 ? (int) Math.round(used * 100.0 / s.storageTotalBytes) : 0;
            heroKicker.setText(L("PENYIMPANAN INTERNAL STB", "STB INTERNAL STORAGE"));
            heroKicker.setTextColor(0xFFC084FC);
            heroMain.setText(SystemMonitor.formatBytes(used) + " / " + SystemMonitor.formatBytes(s.storageTotalBytes));
            heroSub.setText("Tersisa " + SystemMonitor.formatBytes(s.storageFreeBytes)
                    + " (" + pct + "% terpakai)  ·  " + s.storageApps.size() + " aplikasi terpasang");
            setHeroProgress(pct / 100f, pct >= 85 ? 0xFFF87171 : accentCol);
            items = s.storageApps;
            if (!items.isEmpty()) maxVal = Math.max(1L, items.get(0).primaryValue);
        } else {
            accentCol = 0xFF4ADE80;
            long totalQ;
            long earliestQ = s.earliestQuotaRecordMs;
            boolean hasEth = s.quotaIncludesEthernet;
            long reqStartMs = dayStartMs(0);
            if (quotaRangeMode == 0) {
                totalQ = s.quotaTodayBytes;
                items = s.quotaTodayApps;
                reqStartMs = dayStartMs(0);
                heroKicker.setText((hasEth ? L("KUOTA DATA (WI-FI + LAN)", "DATA USAGE (WI-FI + LAN)")
                        : L("KUOTA DATA WI-FI", "WI-FI DATA USAGE")) + " · " + L("HARI INI", "TODAY"));
            } else if (quotaRangeMode == 3) {
                totalQ = s.quota30dBytes;
                items = s.quota30dApps;
                reqStartMs = dayStartMs(29);
                heroKicker.setText((hasEth ? L("KUOTA DATA (WI-FI + LAN)", "DATA USAGE (WI-FI + LAN)")
                        : L("KUOTA DATA WI-FI", "WI-FI DATA USAGE")) + " · " + L("30 HARI TERAKHIR", "LAST 30 DAYS"));
            } else if (customQuotaResult != null) {
                totalQ = customQuotaResult.totalBytes;
                items = customQuotaResult.apps;
                if (customQuotaResult.earliestRecordMs > 0L) earliestQ = customQuotaResult.earliestRecordMs;
                hasEth = customQuotaResult.includesEthernet;
                reqStartMs = customQuotaResult.startMs;
                heroKicker.setText((hasEth ? L("KUOTA DATA (WI-FI + LAN)", "DATA USAGE (WI-FI + LAN)")
                        : L("KUOTA DATA WI-FI", "WI-FI DATA USAGE")) + " · " + quotaRangeHeaderLabel());
            } else {
                totalQ = 0L;
                items = java.util.Collections.emptyList();
                heroKicker.setText((hasEth ? L("KUOTA DATA (WI-FI + LAN)", "DATA USAGE (WI-FI + LAN)")
                        : L("KUOTA DATA WI-FI", "WI-FI DATA USAGE")) + " · " + quotaRangeHeaderLabel());
                if (!quotaQueryBusy) loadCustomQuotaRange();
            }
            heroKicker.setTextColor(accentCol);
            heroMain.setText(quotaQueryBusy && quotaRangeMode != 0 && quotaRangeMode != 3
                    ? L("Memuat...", "Loading...") : SystemMonitor.formatBytes(totalQ));
            String qNote = "";
            if (quotaRangeMode != 0 && earliestQ > 0L && earliestQ > reqStartMs + 86_400_000L) {
                qNote = "  ·  " + L("Data STB sejak ", "STB data since ") + formatShortDate(earliestQ);
            } else if (!hasEth && Build.VERSION.SDK_INT < 30) {
                qNote = "  ·  " + L("Wi-Fi saja (LAN butuh root/Android 11+)", "Wi-Fi only (LAN needs root/Android 11+)");
            }
            heroSub.setText(items.size() + L(" aplikasi memakai internet", " apps using data") + qNote
                    + L("  ·  OK Detail  ·  ◀ Periode", "  ·  OK Detail  ·  ◀ Period"));
            setHeroProgress(Math.min(1f, totalQ / (float) (20L * 1024L * 1024L * 1024L)), accentCol);
            if (!items.isEmpty()) maxVal = Math.max(1L, items.get(0).primaryValue);
        }

        if (!s.usageAccessGranted && (activeTab == 0 || activeTab == 2)) {
            TextView warn = tv("Izin Akses Penggunaan (Usage Access) diperlukan untuk membaca Screen Time & Kuota per aplikasi.",
                    13.5f, 500, 0xFFFDE68A);
            warn.setPadding(dp(8), dp(12), dp(8), dp(10));
            listBox.addView(warn);
            TextView openPerm = makePill("Buka Setelan Akses Penggunaan", () -> {
                try { startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)); }
                catch (Throwable t) { Toast.makeText(this, "Tidak tersedia di perangkat ini", Toast.LENGTH_SHORT).show(); }
            });
            openPerm.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    tabBtns[activeTab].requestFocus();
                    return true;
                }
                return false;
            });
            listBox.addView(openPerm, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else if (items == null || items.isEmpty()) {
            TextView empty = tv("Belum ada catatan pemakaian untuk kategori ini.", 14f, 400, 0xAAFFFFFF);
            empty.setPadding(dp(8), dp(18), dp(8), dp(12));
            listBox.addView(empty);
        } else {
            PackageManager pm = getPackageManager();
            int limit = Math.min(30, items.size());
            for (int i = 0; i < limit; i++) {
                SystemMonitor.AppStat it = items.get(i);
                listBox.addView(makeAppRow(pm, i, limit, it, maxVal, accentCol));
            }
        }

        if (restoreRowIdx >= 0 && restoreRowIdx < listBox.getChildCount()) {
            View target = listBox.getChildAt(restoreRowIdx);
            if (target != null && target.isFocusable()) target.requestFocus();
        }

        if (animate) {
            DecelerateInterpolator ease = new DecelerateInterpolator(2.0f);
            heroCard.animate().cancel();
            heroCard.setAlpha(0.72f);
            heroCard.animate().alpha(1f).setDuration(180L).setInterpolator(ease).start();

            listBox.animate().cancel();
            listBox.setAlpha(0f);
            listBox.setTranslationY(dp(10));
            listBox.animate().alpha(1f).translationY(0f).setDuration(200L).setInterpolator(ease).start();
        }
    }

    private Drawable getCachedIcon(PackageManager pm, String pkg) {
        if (pkg == null || pkg.isEmpty()) return null;
        if (iconCache.containsKey(pkg)) return iconCache.get(pkg);
        Drawable d = null;
        try { d = pm.getApplicationIcon(pkg); } catch (Throwable ignored) {}
        iconCache.put(pkg, d);
        return d;
    }

    private View makeAppRow(PackageManager pm, int index, int total, SystemMonitor.AppStat it, long maxVal, int accentCol) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(10), dp(16), dp(10));
        row.setFocusable(true);
        row.setClickable(true);
        styleRow(row, false);
        row.setOnFocusChangeListener((v, f) -> {
            if (f) lastRowIdxByTab[Math.max(0, Math.min(2, activeTab))] = index;
            styleRow(row, f);
        });
        row.setOnClickListener(v -> openAppInfo(it.pkg));
        row.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP && index == 0) {
                tabBtns[activeTab].requestFocus();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && index == total - 1) {
                return true; // clamp cleanly at bottom
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (activeTab > 0) switchTab(activeTab - 1, true);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (activeTab < 2) switchTab(activeTab + 1, true);
                return true;
            }
            return false;
        });

        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = dp(8);
        row.setLayoutParams(rlp);

        TextView rankTv = tv(String.format(Locale.ROOT, "%02d", index + 1), 12f, 700, 0x80FFFFFF);
        rankTv.setGravity(Gravity.CENTER);
        row.addView(rankTv, new LinearLayout.LayoutParams(dp(26), ViewGroup.LayoutParams.WRAP_CONTENT));

        ImageView icon = new ImageView(this);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        Drawable d = getCachedIcon(pm, it.pkg);
        if (d != null) icon.setImageDrawable(d);
        else icon.setImageResource(R.drawable.ic_settings);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(34), dp(34));
        ilp.leftMargin = dp(8);
        ilp.rightMargin = dp(14);
        row.addView(icon, ilp);

        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        mid.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView nameTv = tv(it.label, 14f, 600, Color.WHITE);
        nameTv.setSingleLine(true);
        Marquee.apply(nameTv);
        mid.addView(nameTv);

        String subLine;
        if (activeTab == 0) {
            subLine = it.pkg;
        } else if (activeTab == 1) {
            subLine = "App " + SystemMonitor.formatBytes(it.extra1)
                    + "  ·  Data " + SystemMonitor.formatBytes(it.extra2)
                    + "  ·  Cache " + SystemMonitor.formatBytes(it.extra3);
        } else {
            subLine = "Unduh " + SystemMonitor.formatBytes(it.extra1)
                    + "  ·  Unggah " + SystemMonitor.formatBytes(it.extra2);
        }
        TextView subTv = tv(subLine, 11f, 400, 0x99FFFFFF);
        subTv.setSingleLine(true);
        Marquee.apply(subTv);
        mid.addView(subTv);

        // Usage ratio bar
        FrameLayout barTrack = new FrameLayout(this);
        GradientDrawable tb = new GradientDrawable();
        tb.setCornerRadius(dp(3));
        tb.setColor(0x22FFFFFF);
        barTrack.setBackground(tb);
        float frac = Math.max(0.03f, Math.min(1f, it.primaryValue / (float) Math.max(1L, maxVal)));
        View barFill = new View(this);
        GradientDrawable fb = new GradientDrawable();
        fb.setCornerRadius(dp(3));
        fb.setColor(accentCol);
        barFill.setBackground(fb);
        barTrack.addView(barFill, new FrameLayout.LayoutParams(Math.round(dp(380) * frac), ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams btlp = new LinearLayout.LayoutParams(dp(380), dp(4));
        btlp.topMargin = dp(5);
        mid.addView(barTrack, btlp);
        row.addView(mid);

        String valStr = activeTab == 0
                ? SystemMonitor.formatDuration(it.primaryValue)
                : SystemMonitor.formatBytes(it.primaryValue);
        TextView valTv = tv(valStr, 15.5f, 700, Color.WHITE);
        valTv.setFontFeatureSettings("tnum");
        valTv.setPadding(dp(16), 0, 0, 0);
        row.addView(valTv);
        return row;
    }

    private String screenRangeButtonLabel() {
        return rangeButtonLabel(screenRangeMode, customScreenStartMs, customScreenEndMs);
    }

    private String quotaRangeButtonLabel() {
        return rangeButtonLabel(quotaRangeMode, customQuotaStartMs, customQuotaEndMs);
    }

    private String rangeButtonLabel(int mode, long startMs, long endMs) {
        switch (mode) {
            case 0: return "Periode: Hari Ini ▾";
            case 1: return "Periode: 7 Hari ▾";
            case 2: return "Periode: 14 Hari ▾";
            case 3: return "Periode: 30 Hari ▾";
            default: return "Periode: " + formatShortDate(startMs) + "–" + formatShortDate(endMs) + " ▾";
        }
    }

    private String quotaRangeHeaderLabel() {
        return rangeHeaderLabel(quotaRangeMode, customQuotaStartMs, customQuotaEndMs);
    }

    private String rangeHeaderLabel(int mode, long startMs, long endMs) {
        switch (mode) {
            case 0: return "HARI INI";
            case 1: return "7 HARI TERAKHIR";
            case 2: return "14 HARI TERAKHIR";
            case 3: return "30 HARI TERAKHIR";
            default: return (formatShortDate(startMs) + " – " + formatShortDate(endMs)).toUpperCase(Locale.ROOT);
        }
    }

    private int screenRangeSpanDays() {
        switch (screenRangeMode) {
            case 0: return 1;
            case 1: return 7;
            case 2: return 14;
            case 3: return 30;
            default: return Math.max(1, (customScreenStartDaysAgo - customScreenEndDaysAgo) + 1);
        }
    }

    private static String formatShortDate(long ms) {
        if (ms <= 0L) return "-";
        return new java.text.SimpleDateFormat("d MMM", new Locale("id", "ID")).format(new java.util.Date(ms));
    }

    private static String formatShortDateTime(long ms) {
        if (ms <= 0L) return "-";
        return new java.text.SimpleDateFormat("d MMM HH:mm", new Locale("id", "ID")).format(new java.util.Date(ms));
    }

    private static long dayStartMs(int daysAgo) {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0);
        cal.set(java.util.Calendar.MINUTE, 0);
        cal.set(java.util.Calendar.SECOND, 0);
        cal.set(java.util.Calendar.MILLISECOND, 0);
        if (daysAgo > 0) cal.add(java.util.Calendar.DAY_OF_YEAR, -daysAgo);
        return cal.getTimeInMillis();
    }

    private static long dayEndMs(int daysAgo) {
        if (daysAgo <= 0) return System.currentTimeMillis();
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.set(java.util.Calendar.HOUR_OF_DAY, 23);
        cal.set(java.util.Calendar.MINUTE, 59);
        cal.set(java.util.Calendar.SECOND, 59);
        cal.set(java.util.Calendar.MILLISECOND, 999);
        cal.add(java.util.Calendar.DAY_OF_YEAR, -daysAgo);
        return cal.getTimeInMillis();
    }

    private void applyScreenRange(int mode, int startDaysAgo, int endDaysAgo) {
        screenRangeMode = mode;
        if (mode == 4) {
            int s = Math.max(0, Math.min(90, Math.max(startDaysAgo, endDaysAgo)));
            int e = Math.max(0, Math.min(s, Math.min(startDaysAgo, endDaysAgo)));
            customScreenStartDaysAgo = s;
            customScreenEndDaysAgo = e;
            customScreenStartMs = dayStartMs(s);
            customScreenEndMs = dayEndMs(e);
        }
        customScreenResult = null;
        if (btnQuotaWindow != null && activeTab == 0) btnQuotaWindow.setText(screenRangeButtonLabel());
        if (mode == 0) {
            screenQueryBusy = false;
            renderCurrent(true);
        } else {
            loadCustomScreenTimeRange();
        }
    }

    private void loadCustomScreenTimeRange() {
        long now = System.currentTimeMillis();
        long start, end;
        if (screenRangeMode == 1) {
            start = dayStartMs(6);
            end = now;
        } else if (screenRangeMode == 2) {
            start = dayStartMs(13);
            end = now;
        } else if (screenRangeMode == 3) {
            start = dayStartMs(29);
            end = now;
        } else {
            start = customScreenStartMs > 0L ? customScreenStartMs : dayStartMs(customScreenStartDaysAgo);
            end = customScreenEndMs > 0L ? customScreenEndMs : dayEndMs(customScreenEndDaysAgo);
        }
        screenQueryBusy = true;
        final int seq = ++screenQuerySeq;
        renderCurrent(false);
        SystemMonitor.get(this).queryScreenTimeRangeAsync(start, end, main, res -> {
            if (isFinishing() || seq != screenQuerySeq) return;
            screenQueryBusy = false;
            customScreenResult = res;
            renderCurrent(true);
        });
    }

    private void applyQuotaRange(int mode, int startDaysAgo, int endDaysAgo) {
        quotaRangeMode = mode;
        if (mode == 4) {
            int s = Math.max(0, Math.min(90, Math.max(startDaysAgo, endDaysAgo)));
            int e = Math.max(0, Math.min(s, Math.min(startDaysAgo, endDaysAgo)));
            customStartDaysAgo = s;
            customEndDaysAgo = e;
            customQuotaStartMs = dayStartMs(s);
            customQuotaEndMs = dayEndMs(e);
        }
        customQuotaResult = null;
        if (btnQuotaWindow != null && activeTab == 2) btnQuotaWindow.setText(quotaRangeButtonLabel());
        if (mode == 0 || mode == 3) {
            quotaQueryBusy = false;
            renderCurrent(true);
        } else {
            loadCustomQuotaRange();
        }
    }

    private void loadCustomQuotaRange() {
        long now = System.currentTimeMillis();
        long start, end;
        if (quotaRangeMode == 1) {
            start = dayStartMs(6);
            end = now;
        } else if (quotaRangeMode == 2) {
            start = dayStartMs(13);
            end = now;
        } else {
            start = customQuotaStartMs > 0L ? customQuotaStartMs : dayStartMs(customStartDaysAgo);
            end = customQuotaEndMs > 0L ? customQuotaEndMs : dayEndMs(customEndDaysAgo);
        }
        quotaQueryBusy = true;
        final int seq = ++quotaQuerySeq;
        renderCurrent(false);
        SystemMonitor.get(this).queryQuotaRangeAsync(start, end, main, res -> {
            if (isFinishing() || seq != quotaQuerySeq) return;
            quotaQueryBusy = false;
            customQuotaResult = res;
            renderCurrent(true);
        });
    }

    private void showPeriodDialog(boolean isScreen) {
        final int curMode = isScreen ? screenRangeMode : quotaRangeMode;
        final int accentCol = isScreen ? 0xFF38BDF8 : 0xFF4ADE80;
        final int selTextCol = isScreen ? 0xFF7DD3FC : 0xFF86EFAC;
        final int selBgCol = isScreen ? 0x2A38BDF8 : 0x2A34D399;
        final int selStrokeCol = isScreen ? 0x8038BDF8 : 0x804ADE80;

        android.app.Dialog dlg = new android.app.Dialog(this, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0xD4040810));
            dlg.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }
        FrameLayout outer = new FrameLayout(this);
        outer.setClipChildren(false);
        outer.setClipToPadding(false);
        outer.setOnClickListener(v -> dlg.dismiss());

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setClipChildren(false);
        box.setClipToPadding(false);
        box.setPadding(dp(26), dp(20), dp(26), dp(20));
        box.setClickable(true);
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xF80F1D2C, 0xF80A101D});
        bg.setCornerRadius(dp(20));
        bg.setStroke(dp(1), 0x48FFFFFF);
        box.setBackground(bg);

        TextView k = tv(isScreen ? "WAKTU LAYAR · RENTANG PERIODE" : "MONITOR KUOTA · RENTANG PERIODE", 10f, 600, accentCol);
        k.setLetterSpacing(0.14f);
        box.addView(k);
        TextView h = tv(isScreen ? "Pilih Periode Waktu Layar" : "Pilih Periode Pemakaian Data", 18.5f, 700, Color.WHITE);
        h.setPadding(0, dp(3), 0, dp(14));
        box.addView(h);

        String[] labels = {
                "Hari Ini  (00:00 – Sekarang)",
                "7 Hari Terakhir",
                "14 Hari Terakhir",
                "30 Hari Terakhir",
                "Atur Rentang Manual (Tanggal & Jumlah Hari)..."
        };
        int[] modes = {0, 1, 2, 3, 4};
        TextView[] btns = new TextView[labels.length];
        for (int i = 0; i < labels.length; i++) {
            final int m = modes[i];
            boolean sel = (m == curMode);
            TextView b = tv((sel ? "✓  " : "    ") + labels[i], 13.5f, 600, sel ? selTextCol : Color.WHITE);
            b.setId(View.generateViewId());
            b.setPadding(dp(16), dp(11), dp(16), dp(11));
            b.setFocusable(true);
            b.setClickable(true);
            GradientDrawable idle = new GradientDrawable();
            idle.setCornerRadius(dp(12));
            idle.setColor(sel ? selBgCol : 0x1CFFFFFF);
            idle.setStroke(dp(1), sel ? selStrokeCol : 0x2CFFFFFF);
            GradientDrawable foc = new GradientDrawable();
            foc.setCornerRadius(dp(12));
            foc.setColor(0xF5FFFFFF);
            b.setBackground(idle);
            b.setOnFocusChangeListener((v, f) -> {
                b.setBackground(f ? foc : idle);
                b.setTextColor(f ? 0xFF0A0D14 : (sel ? selTextCol : Color.WHITE));
            });
            b.setOnClickListener(v -> {
                dlg.dismiss();
                if (m == 4) {
                    showManualRangeDialog(isScreen);
                } else if (isScreen) {
                    applyScreenRange(m, 0, 0);
                } else {
                    applyQuotaRange(m, 0, 0);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(8);
            box.addView(b, lp);
            btns[i] = b;
        }
        for (int i = 0; i < btns.length; i++) {
            btns[i].setNextFocusUpId(i > 0 ? btns[i - 1].getId() : btns[i].getId());
            btns[i].setNextFocusDownId(i + 1 < btns.length ? btns[i + 1].getId() : btns[i].getId());
            btns[i].setNextFocusLeftId(btns[i].getId());
            btns[i].setNextFocusRightId(btns[i].getId());
        }

        outer.addView(box, new FrameLayout.LayoutParams(dp(490), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        dlg.setContentView(outer);
        dlg.show();
        int focusIdx = Math.max(0, Math.min(btns.length - 1, curMode));
        btns[focusIdx].post(btns[focusIdx]::requestFocus);
    }

    private void showManualRangeDialog(boolean isScreen) {
        final int accentCol = isScreen ? 0xFF38BDF8 : 0xFF4ADE80;
        android.app.Dialog dlg = new android.app.Dialog(this, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0xD4040810));
            dlg.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }
        int initStart = isScreen ? customScreenStartDaysAgo : customStartDaysAgo;
        int initEnd = isScreen ? customScreenEndDaysAgo : customEndDaysAgo;
        final int[] startAgo = {Math.max(1, initStart)};
        final int[] endAgo = {Math.max(0, Math.min(startAgo[0], initEnd))};

        FrameLayout outer = new FrameLayout(this);
        outer.setClipChildren(false);
        outer.setClipToPadding(false);
        outer.setOnClickListener(v -> dlg.dismiss());

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setClipChildren(false);
        box.setClipToPadding(false);
        box.setPadding(dp(26), dp(20), dp(26), dp(20));
        box.setClickable(true);
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xF80F1D2C, 0xF80A101D});
        bg.setCornerRadius(dp(20));
        bg.setStroke(dp(1), 0x48FFFFFF);
        box.setBackground(bg);

        TextView k = tv(isScreen ? "RENTANG MANUAL WAKTU LAYAR" : "RENTANG MANUAL KUOTA DATA", 10f, 600, accentCol);
        k.setLetterSpacing(0.14f);
        box.addView(k);
        TextView h = tv("Atur Tanggal Mulai & Akhir", 18.5f, 700, Color.WHITE);
        h.setPadding(0, dp(2), 0, dp(4));
        box.addView(h);

        TextView summaryTv = tv("", 12f, 500, 0xCC7DD3FC);
        summaryTv.setPadding(0, 0, 0, dp(12));
        box.addView(summaryTv);

        final TextView[] valStart = new TextView[1];
        final TextView[] valEnd = new TextView[1];
        Runnable syncLabels = () -> {
            if (endAgo[0] > startAgo[0]) endAgo[0] = startAgo[0];
            long sMs = dayStartMs(startAgo[0]);
            long eMs = dayEndMs(endAgo[0]);
            int spanDays = (startAgo[0] - endAgo[0]) + 1;
            if (valStart[0] != null) {
                valStart[0].setText(formatShortDate(sMs) + (startAgo[0] == 0 ? " (Hari ini)" : " (" + startAgo[0] + "h lalu)"));
            }
            if (valEnd[0] != null) {
                valEnd[0].setText(formatShortDate(eMs) + (endAgo[0] == 0 ? " (Hari ini)" : " (" + endAgo[0] + "h lalu)"));
            }
            summaryTv.setText("Rentang terpilih: " + formatShortDate(sMs) + " – " + formatShortDate(eMs)
                    + "  (" + spanDays + " hari)");
        };

        // Row 1: Dari Tanggal
        LinearLayout r1 = new LinearLayout(this);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        r1.setGravity(Gravity.CENTER_VERTICAL);
        r1.setClipChildren(false);
        r1.setClipToPadding(false);
        r1.setPadding(dp(14), dp(8), dp(14), dp(8));
        GradientDrawable rbg1 = new GradientDrawable();
        rbg1.setCornerRadius(dp(12));
        rbg1.setColor(0x18FFFFFF);
        rbg1.setStroke(dp(1), 0x26FFFFFF);
        r1.setBackground(rbg1);
        TextView l1 = tv("Dari Tanggal", 13f, 600, Color.WHITE);
        l1.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r1.addView(l1);
        TextView sOlder = makePill("◀ Lebih Lama", () -> {
            startAgo[0] = Math.min(90, startAgo[0] + 1);
            syncLabels.run();
        });
        sOlder.setId(View.generateViewId());
        r1.addView(sOlder);
        valStart[0] = tv("", 12.5f, 700, 0xFF4ADE80);
        valStart[0].setGravity(Gravity.CENTER);
        valStart[0].setMinWidth(dp(142));
        r1.addView(valStart[0]);
        TextView sNewer = makePill("Lebih Baru ▶", () -> {
            startAgo[0] = Math.max(0, startAgo[0] - 1);
            if (endAgo[0] > startAgo[0]) endAgo[0] = startAgo[0];
            syncLabels.run();
        });
        sNewer.setId(View.generateViewId());
        r1.addView(sNewer);
        LinearLayout.LayoutParams r1lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r1lp.bottomMargin = dp(8);
        box.addView(r1, r1lp);

        // Row 2: Sampai Tanggal
        LinearLayout r2 = new LinearLayout(this);
        r2.setOrientation(LinearLayout.HORIZONTAL);
        r2.setGravity(Gravity.CENTER_VERTICAL);
        r2.setClipChildren(false);
        r2.setClipToPadding(false);
        r2.setPadding(dp(14), dp(8), dp(14), dp(8));
        GradientDrawable rbg2 = new GradientDrawable();
        rbg2.setCornerRadius(dp(12));
        rbg2.setColor(0x18FFFFFF);
        rbg2.setStroke(dp(1), 0x26FFFFFF);
        r2.setBackground(rbg2);
        TextView l2 = tv("Sampai Tanggal", 13f, 600, Color.WHITE);
        l2.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r2.addView(l2);
        TextView eOlder = makePill("◀ Lebih Lama", () -> {
            endAgo[0] = Math.min(startAgo[0], endAgo[0] + 1);
            syncLabels.run();
        });
        eOlder.setId(View.generateViewId());
        r2.addView(eOlder);
        valEnd[0] = tv("", 12.5f, 700, 0xFF7DD3FC);
        valEnd[0].setGravity(Gravity.CENTER);
        valEnd[0].setMinWidth(dp(142));
        r2.addView(valEnd[0]);
        TextView eNewer = makePill("Lebih Baru ▶", () -> {
            endAgo[0] = Math.max(0, endAgo[0] - 1);
            syncLabels.run();
        });
        eNewer.setId(View.generateViewId());
        r2.addView(eNewer);
        LinearLayout.LayoutParams r2lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2lp.bottomMargin = dp(10);
        box.addView(r2, r2lp);

        // Quick preset chips inside manual dialog (3h, 5h, 10h, 45h, 60h)
        LinearLayout qRow = new LinearLayout(this);
        qRow.setOrientation(LinearLayout.HORIZONTAL);
        qRow.setGravity(Gravity.CENTER_VERTICAL);
        qRow.setClipChildren(false);
        qRow.setClipToPadding(false);
        qRow.addView(tv("Cepat:", 11.5f, 600, 0xB8FFFFFF));
        int[] qDays = {3, 5, 10, 45, 60};
        TextView[] qBtns = new TextView[qDays.length];
        for (int i = 0; i < qDays.length; i++) {
            final int dd = qDays[i];
            TextView qb = makePill(dd + " Hari", () -> {
                startAgo[0] = dd - 1;
                endAgo[0] = 0;
                syncLabels.run();
            });
            qb.setId(View.generateViewId());
            LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            qlp.leftMargin = dp(7);
            qRow.addView(qb, qlp);
            qBtns[i] = qb;
        }
        LinearLayout.LayoutParams qrlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qrlp.bottomMargin = dp(14);
        box.addView(qRow, qrlp);

        // Footer
        LinearLayout foot = new LinearLayout(this);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setGravity(Gravity.END);
        foot.setClipChildren(false);
        foot.setClipToPadding(false);
        TextView bCancel = makePill("Batal", dlg::dismiss);
        bCancel.setId(View.generateViewId());
        addMarginBtn(foot, bCancel, 10);
        TextView bApply = makePill("Terapkan Rentang", () -> {
            dlg.dismiss();
            if (isScreen) applyScreenRange(4, startAgo[0], endAgo[0]);
            else applyQuotaRange(4, startAgo[0], endAgo[0]);
        });
        bApply.setId(View.generateViewId());
        foot.addView(bApply);
        box.addView(foot);

        // Explicit 4-way D-pad wiring
        sOlder.setNextFocusUpId(sOlder.getId());
        sOlder.setNextFocusDownId(eOlder.getId());
        sOlder.setNextFocusLeftId(sOlder.getId());
        sOlder.setNextFocusRightId(sNewer.getId());

        sNewer.setNextFocusUpId(sNewer.getId());
        sNewer.setNextFocusDownId(eNewer.getId());
        sNewer.setNextFocusLeftId(sOlder.getId());
        sNewer.setNextFocusRightId(sNewer.getId());

        eOlder.setNextFocusUpId(sOlder.getId());
        eOlder.setNextFocusDownId(qBtns[0].getId());
        eOlder.setNextFocusLeftId(eOlder.getId());
        eOlder.setNextFocusRightId(eNewer.getId());

        eNewer.setNextFocusUpId(sNewer.getId());
        eNewer.setNextFocusDownId(qBtns[qBtns.length - 1].getId());
        eNewer.setNextFocusLeftId(eOlder.getId());
        eNewer.setNextFocusRightId(eNewer.getId());

        for (int i = 0; i < qBtns.length; i++) {
            qBtns[i].setNextFocusUpId(i < 2 ? eOlder.getId() : eNewer.getId());
            qBtns[i].setNextFocusDownId(bApply.getId());
            qBtns[i].setNextFocusLeftId(i > 0 ? qBtns[i - 1].getId() : qBtns[i].getId());
            qBtns[i].setNextFocusRightId(i + 1 < qBtns.length ? qBtns[i + 1].getId() : qBtns[i].getId());
        }
        bCancel.setNextFocusUpId(qBtns[0].getId());
        bCancel.setNextFocusDownId(bCancel.getId());
        bCancel.setNextFocusLeftId(bCancel.getId());
        bCancel.setNextFocusRightId(bApply.getId());

        bApply.setNextFocusUpId(qBtns[qBtns.length - 1].getId());
        bApply.setNextFocusDownId(bApply.getId());
        bApply.setNextFocusLeftId(bCancel.getId());
        bApply.setNextFocusRightId(bApply.getId());

        syncLabels.run();
        outer.addView(box, new FrameLayout.LayoutParams(dp(640), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        dlg.setContentView(outer);
        dlg.show();
        sOlder.post(sOlder::requestFocus);
    }

    private void openAppInfo(String pkg) {
        if (pkg == null || pkg.isEmpty() || pkg.startsWith("uid:")) return;
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable ignored) {}
    }

    private void setHeroProgress(float frac, int color) {
        float clamped = Math.max(0.04f, Math.min(1f, frac));
        GradientDrawable fb = new GradientDrawable();
        fb.setCornerRadius(dp(4));
        fb.setColor(color);
        heroFill.setBackground(fb);
        heroTrack.post(() -> {
            int tw = heroTrack.getWidth();
            if (tw > 0) {
                heroFill.getLayoutParams().width = Math.max(dp(10), Math.round(tw * clamped));
                heroFill.requestLayout();
            }
        });
    }

    private void styleRow(View row, boolean focused) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(14));
        bg.setColor(focused ? 0x30FFFFFF : 0x14FFFFFF);
        bg.setStroke(dp(focused ? 1.5f : 1f), focused ? Color.WHITE : 0x22FFFFFF);
        row.setBackground(bg);
    }

    private void styleTab(TextView tv, boolean active, boolean focused) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(99));
        if (focused) {
            bg.setColor(Color.WHITE);
            tv.setTextColor(0xFF0A0D14);
        } else if (active) {
            bg.setColor(0x4038BDF8);
            bg.setStroke(dp(1), 0x8838BDF8);
            tv.setTextColor(Color.WHITE);
        } else {
            bg.setColor(0x1CFFFFFF);
            bg.setStroke(dp(1), 0x28FFFFFF);
            tv.setTextColor(0xCCFFFFFF);
        }
        tv.setBackground(bg);
    }

    private void addMarginBtn(LinearLayout row, View btn, int rightDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(rightDp);
        row.addView(btn, lp);
    }

    private TextView makePill(String text, Runnable onClick) {
        TextView btn = tv(text, 12.5f, 600, Color.WHITE);
        btn.setPadding(dp(15), dp(8), dp(15), dp(8));
        btn.setFocusable(true);
        btn.setClickable(true);
        stylePill(btn, false);
        btn.setOnFocusChangeListener((v, f) -> stylePill(btn, f));
        btn.setOnClickListener(v -> onClick.run());
        return btn;
    }

    private void stylePill(TextView btn, boolean focused) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(99));
        if (focused) {
            bg.setColor(0xF5FFFFFF);
            btn.setTextColor(0xFF0A0D14);
        } else {
            bg.setColor(0x28FFFFFF);
            bg.setStroke(dp(1), 0x45FFFFFF);
            btn.setTextColor(Color.WHITE);
        }
        btn.setBackground(bg);
    }

    private TextView tv(String text, float sp, int weight, int color) {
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

    private int dp(float v) {
        return Math.round(v * density);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            finish();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_CHANNEL_UP || keyCode == KeyEvent.KEYCODE_MEDIA_NEXT) {
            switchTab((activeTab + 1) % 3, true);
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_CHANNEL_DOWN || keyCode == KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
            switchTab((activeTab + 2) % 3, true);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }
}
