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
    private boolean quota30Days = true;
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
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        density = getResources().getDisplayMetrics().density;
        activeTab = Math.max(0, Math.min(2, getIntent().getIntExtra(EXTRA_TAB, 0)));
        buildUi();
        renderCurrent(false);
        SystemMonitor.get(this).refreshIfNeeded(main, () -> renderCurrent(false), true);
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
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.bottomMargin = dp(12);
        top.setLayoutParams(tlp);

        LinearLayout titleWrap = new LinearLayout(this);
        titleWrap.setOrientation(LinearLayout.VERTICAL);
        titleWrap.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView ey = tv("MONITOR TV · ANALITIK PER APLIKASI", 10.5f, 600, 0xFF7DD3FC);
        ey.setLetterSpacing(0.15f);
        titleWrap.addView(ey);
        titleWrap.addView(tv("Screen Time, Storage & Kuota Data", 21f, 600, Color.WHITE));
        top.addView(titleWrap);

        statusTv = tv("Memuat data...", 11.5f, 500, 0xB8FFFFFF);
        statusTv.setPadding(0, 0, dp(12), 0);
        top.addView(statusTv);

        btnRefresh = makePill("↻ Muat Ulang", () -> {
            statusTv.setText("Memperbarui...");
            SystemMonitor.get(this).refreshIfNeeded(main, () -> renderCurrent(false), true);
        });
        btnRefresh.setId(View.generateViewId());
        addMarginBtn(top, btnRefresh, 8);

        btnBoost = makePill("⚡ Bersihkan Cache", () -> {
            TvBooster.Result r = TvBooster.boost(this);
            boolean auto = HomeKeyService.startAllAppsCacheClean(r.freedRamMb, r.killedApps);
            if (!auto) {
                Toast.makeText(this, r.summary(), Toast.LENGTH_SHORT).show();
            }
        });
        btnBoost.setId(View.generateViewId());
        addMarginBtn(top, btnBoost, 8);

        btnBack = makePill("← Kembali", this::finish);
        btnBack.setId(View.generateViewId());
        top.addView(btnBack);
        root.addView(top);

        // Top bar D-pad rules: DOWN always lands cleanly on the currently active tab!
        View.OnKeyListener topBarKeys = (v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) return true;
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                lastTopBtn = v;
                tabBtns[activeTab].requestFocus();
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

        String[] names = {"Screen Time", "Storage Per App", "Kuota Per App"};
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
                    if (idx > 0) tabBtns[idx - 1].requestFocus();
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

        btnQuotaWindow = makePill("Periode: 30 Hari", () -> {
            quota30Days = !quota30Days;
            btnQuotaWindow.setText(quota30Days ? "Periode: 30 Hari" : "Periode: Hari Ini");
            renderCurrent(true);
        });
        btnQuotaWindow.setId(View.generateViewId());
        btnQuotaWindow.setVisibility(View.GONE);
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
                tabBtns[2].requestFocus();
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
        listScroll = new ScrollView(this);
        listScroll.setVerticalScrollBarEnabled(false);
        listScroll.setVerticalFadingEdgeEnabled(true);
        listScroll.setFadingEdgeLength(dp(36));
        listScroll.setFocusable(false);
        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setPadding(dp(2), dp(2), dp(10), dp(18));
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
            btnQuotaWindow.setVisibility(activeTab == 2 ? View.VISIBLE : View.GONE);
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
            heroKicker.setText("SCREEN TIME HARI INI");
            heroKicker.setTextColor(accentCol);
            heroMain.setText(SystemMonitor.formatDuration(s.totalScreenTimeMs));
            heroSub.setText(s.screenTimeApps.size() + " aplikasi aktif hari ini  ·  OK Info App  ·  ◀ ▶ Ganti Tab");
            setHeroProgress(Math.min(1f, s.totalScreenTimeMs / (float) (6 * 3_600_000L)), accentCol);
            items = s.screenTimeApps;
            if (!items.isEmpty()) maxVal = Math.max(1L, items.get(0).primaryValue);
        } else if (activeTab == 1) {
            accentCol = 0xFFA855F7;
            long used = Math.max(0L, s.storageTotalBytes - s.storageFreeBytes);
            int pct = s.storageTotalBytes > 0 ? (int) Math.round(used * 100.0 / s.storageTotalBytes) : 0;
            heroKicker.setText("PENYIMPANAN INTERNAL STB");
            heroKicker.setTextColor(0xFFC084FC);
            heroMain.setText(SystemMonitor.formatBytes(used) + " / " + SystemMonitor.formatBytes(s.storageTotalBytes));
            heroSub.setText("Tersisa " + SystemMonitor.formatBytes(s.storageFreeBytes)
                    + " (" + pct + "% terpakai)  ·  " + s.storageApps.size() + " aplikasi terpasang");
            setHeroProgress(pct / 100f, pct >= 85 ? 0xFFF87171 : accentCol);
            items = s.storageApps;
            if (!items.isEmpty()) maxVal = Math.max(1L, items.get(0).primaryValue);
        } else {
            accentCol = 0xFF4ADE80;
            long totalQ = quota30Days ? s.quota30dBytes : s.quotaTodayBytes;
            items = quota30Days ? s.quota30dApps : s.quotaTodayApps;
            heroKicker.setText(quota30Days ? "KUOTA DATA WI-FI · 30 HARI TERAKHIR" : "KUOTA DATA WI-FI · HARI INI");
            heroKicker.setTextColor(accentCol);
            heroMain.setText(SystemMonitor.formatBytes(totalQ));
            heroSub.setText(items.size() + " aplikasi menggunakan internet  ·  OK Detail  ·  ◀ ▶ Ganti Tab");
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
