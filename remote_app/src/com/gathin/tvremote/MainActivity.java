package com.gathin.tvremote;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * CleanYourTV Remote — Full native Android companion remote mirroring EVERY Web Remote feature:
 * 1) Dual-engine: Direct Android TV Remote (v1/v2 PIN on 6467/6466) + HTTP :8765 fallback.
 * 2) Remote Tab: Layar Idle, Daya, Quick Apps, Media, D-pad, VOL/CH, side-by-side Gemini AI | Asisten Google, Numpad.
 * 3) Touchpad Tab: Gesture pad, Klik/Tahan, Scroll 4-arah, Toggle Kursor, Kecepatan slider (1.0x-4.0x).
 * 4) Suara & AI Tab: Gemini AI (native mic), Asisten Google (TV + Mic), Pengingat TV (CRUD + Mic).
 * 5) Alat & File Tab: Upload File/APK, File Manager (Buka/Hapus), Pasang/Reset Wallpaper, Buka Link + Tempel,
 *    YouTube Search/Play, Ketik Teks, Pesan Banner, 13 Pintasan TV, 4 Sakelar Otomatis, 9 Sistem,
 *    Lokasi TV (Auto/Manual), dan Daftar Aplikasi STB + Cari + Ikon.
 */
public class MainActivity extends Activity {
    private static final int REQ_MIC = 101;
    private static final int REQ_VOICE_INTENT = 102;
    private static final int REQ_PICK_FILE = 201;
    private static final int REQ_PICK_WALL = 202;
    private static final int REQ_MEDIA_PROJ = 203;

    private boolean isDarkTheme = true;
    private int BG = 0xFF0D1117;
    private int SURF = 0xFF161B22;
    private int SURF2 = 0xFF1F2630;
    private int LINE = 0xFF2A3340;
    private int AMBER = 0xFFF59E0B;
    private int AMBER_DIM = 0x26F59E0B;
    private int ACCENT_INK = 0xFF0D1117;
    private int BLUE = 0xFF60A5FA;
    private int BLUE_DIM = 0x263B82F6;
    private int GREEN = 0xFF10B981;
    private int GREEN_DIM = 0x2610B981;
    private int RED = 0xFFEF4444;
    private int DANGER_BG = 0x33EF4444;
    private int DANGER_INK = 0xFFFCA5A5;
    private int INK = 0xFFF3F4F6;
    private int MUTED = 0xFF9CA3AF;
    private int HINT_INK = 0xFF6B7280;
    private int INFO_BG = 0xFF0E2233;
    private int INFO_BORDER = 0x8838BDF8;
    private int INFO_INK = 0xFF7DD3FC;
    private int INFO_BTN_BG = 0x3338BDF8;
    private int INFO_BTN_STROKE = 0xFF38BDF8;
    private int INFO_BTN_INK = 0xFFE0F2FE;
    private int PROG_TRACK = 0x3394A3B8;
    private int NP_BG = 0xFF11211B;
    private int NP_BORDER = 0x6610B981;
    private int GP_BG = 0x266366F1;
    private int GP_BORDER = 0xFF818CF8;
    private int GP_INK = 0xFFA5B4FC;
    private int RIPPLE = 0x33F59E0B;
    private int DLG_THEME = android.R.style.Theme_DeviceDefault_Dialog_Alert;

    private void applyThemePalette(boolean dark) {
        isDarkTheme = dark;
        if (dark) {
            BG = 0xFF0D1117;
            SURF = 0xFF161B22;
            SURF2 = 0xFF1F2630;
            LINE = 0xFF2A3340;
            AMBER = 0xFFF59E0B;
            AMBER_DIM = 0x26F59E0B;
            ACCENT_INK = 0xFF0D1117;
            BLUE = 0xFF60A5FA;
            BLUE_DIM = 0x263B82F6;
            GREEN = 0xFF10B981;
            GREEN_DIM = 0x2610B981;
            RED = 0xFFEF4444;
            DANGER_BG = 0x33EF4444;
            DANGER_INK = 0xFFFCA5A5;
            INK = 0xFFF3F4F6;
            MUTED = 0xFF9CA3AF;
            HINT_INK = 0xFF6B7280;
            INFO_BG = 0xFF0E2233;
            INFO_BORDER = 0x8838BDF8;
            INFO_INK = 0xFF7DD3FC;
            INFO_BTN_BG = 0x3338BDF8;
            INFO_BTN_STROKE = 0xFF38BDF8;
            INFO_BTN_INK = 0xFFE0F2FE;
            PROG_TRACK = 0x3394A3B8;
            NP_BG = 0xFF11211B;
            NP_BORDER = 0x6610B981;
            GP_BG = 0x266366F1;
            GP_BORDER = 0xFF818CF8;
            GP_INK = 0xFFA5B4FC;
            RIPPLE = 0x33F59E0B;
            DLG_THEME = android.R.style.Theme_DeviceDefault_Dialog_Alert;
        } else {
            BG = 0xFFF1F5F9;
            SURF = 0xFFFFFFFF;
            SURF2 = 0xFFF8FAFC;
            LINE = 0xFFCBD5E1;
            AMBER = 0xFFD97706;
            AMBER_DIM = 0x1FD97706;
            ACCENT_INK = 0xFFFFFFFF;
            BLUE = 0xFF2563EB;
            BLUE_DIM = 0x1A2563EB;
            GREEN = 0xFF15803D;
            GREEN_DIM = 0x1F16A34A;
            RED = 0xFFDC2626;
            DANGER_BG = 0xFFFEF2F2;
            DANGER_INK = 0xFFB91C1C;
            INK = 0xFF0F172A;
            MUTED = 0xFF475569;
            HINT_INK = 0xFF64748B;
            INFO_BG = 0xFFE0F2FE;
            INFO_BORDER = 0x990284C7;
            INFO_INK = 0xFF0369A1;
            INFO_BTN_BG = 0x260284C7;
            INFO_BTN_STROKE = 0xFF0284C7;
            INFO_BTN_INK = 0xFF0C4A6E;
            PROG_TRACK = 0x220F172A;
            NP_BG = 0xFFECFDF5;
            NP_BORDER = 0x8016A34A;
            GP_BG = 0x1A4F46E5;
            GP_BORDER = 0xFF6366F1;
            GP_INK = 0xFF4338CA;
            RIPPLE = 0x22D97706;
            DLG_THEME = android.R.style.Theme_DeviceDefault_Light_Dialog_Alert;
        }
        try {
            android.view.Window w = getWindow();
            w.setStatusBarColor(BG);
            w.setNavigationBarColor(SURF);
            int flags = w.getDecorView().getSystemUiVisibility();
            if (dark) {
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if (Build.VERSION.SDK_INT >= 26) flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            } else {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if (Build.VERSION.SDK_INT >= 26) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            w.getDecorView().setSystemUiVisibility(flags);
        } catch (Throwable ignored) {}
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private AtvRemoteClient atv;
    private HttpBridge http;
    private SpeechRecognizer speech;
    private boolean listening;
    private volatile boolean httpOnline;
    private String voiceTarget = "gemini"; // "gemini", "assistant", "reminder"
    private String voiceLang = "auto";
    private final List<TextView> langBtns = new ArrayList<>();
    private static final String[][] VOICE_LANGS = {
            {"auto", "Auto ID/EN"},
            {"id-ID", "Indonesia"},
            {"en-US", "English"},
            {"ms-MY", "Melayu"},
            {"ar-SA", "Arab"},
            {"ja-JP", "Jepang"},
            {"ko-KR", "Korea"},
            {"zh-CN", "Mandarin"}
    };
    private float padGain = 2.2f;
    private boolean cursorVisible = true;
    private boolean appsLoaded;

    private View statusDot;
    private TextView statusText;
    private TextView ramChip;
    private TextView toastBar;
    private final Runnable hideToast = () -> {
        if (toastBar != null) toastBar.animate().alpha(0f).setDuration(180).withEndAction(() -> toastBar.setVisibility(View.GONE)).start();
    };

    private FrameLayout contentHost;
    private final View[] tabPages = new View[5];
    private final TextView[] tabBtns = new TextView[5];
    private int activeTab;
    private boolean pairDialogShowing;
    private TextView webBtn;

    // Tab 2 (Touchpad)
    private TextView cursorToggleBtn;

    // Tab 3 (AI & Voice)
    private ScrollView aiScroll;
    private LinearLayout gemCardRef, asCardRef, remCardRef;
    private EditText geminiInput, assistInput, reminderInput;
    private TextView micBtn, micStatus, asMicBtn, asMicStatus, remMicBtn, remMicStatus;
    private LinearLayout remListBox;

    // Tab 4 (Alat & File)
    private ProgressBar uploadProg;
    private TextView uploadStat;
    private LinearLayout filesBox;
    private TextView apkKeepBtn, apkNoKeepBtn;
    private boolean apkKeepOn = true;
    private TextView slMovieBtn, slMonBtn, slPrayerBtn, preMinBtn, ambSecBtn;
    private int curSlideMovie = 8, curSlideMon = 9, curSlidePrayer = 15, curPreMin = 5, curAmbSec = 60;
    private TextView chSrcBadge;
    private final TextView[] spLimBtns = new TextView[4];
    private final TextView[] othLimBtns = new TextView[3];
    private static final int[] SP_LIMITS = {20, 30, 40, 50};
    private static final int[] OTH_LIMITS = {12, 20, 30};
    private int curSparkleLimit = 30, curOtherLimit = 20;
    private TextView wpResetBtn, wpAutoBtn, wpIvLabel, wpSrcBtn;
    private boolean wpAutoOn;
    private int wpIntervalMin = 30;
    private String wpSourcesCsv = "bing,spotlight,earthview,wallhaven,wikimedia,nasa,picsum";
    private static final String[][] WP_SOURCES = {
            {"bing", "Bing Daily HD"},
            {"spotlight", "Windows Spotlight"},
            {"earthview", "Google Earth View"},
            {"wallhaven", "Wallhaven (16:9 HD)"},
            {"wikimedia", "Wikimedia Landscape"},
            {"nasa", "NASA Space & Nebula"},
            {"picsum", "Lorem Picsum"}
    };
    private static final int[] WP_INTERVALS = {5, 15, 30, 60, 360, 1440};
    private static final String[] WP_INTERVAL_LABELS = {"5 Menit", "15 Menit", "30 Menit", "1 Jam", "6 Jam", "24 Jam"};
    private EditText webUrlInput, ytInput, textSendInput, msgInput, locInput, appSearchInput;
    private TextView lsBtn, bmkgBtn, ambBtn, acBtn, glassBtn, perfBtn, trimBtn, motionBtn, autoKbBtn, hwVolBtn, locBadge, locInfo, locAutoBtn, appCountTv;
    private boolean autoKbOn = true;
    private boolean hwVolOn = true;
    private String ssSaveMode = "hp"; // "hp", "both", "stb"
    private String castQuality = "hd"; // "fast" or "hd"
    private TextView ssOptHpBtn, ssOptBothBtn, ssOptStbBtn, ssModeBadge;
    private TextView castQualFastBtn, castQualHdBtn;
    private TextView castStopBanner;
    private LinearLayout liveTvBar;
    private TextView liveTvBarTitle;
    private LinearLayout npCard;
    private TextView npTitleTv, npSubTv, npBadgeTv, npPlayBtn, npMvBtn, npHubBtn;
    private boolean npHubOpenNow;
    private long lastAutoDiscoverMs;
    private volatile boolean inputPollRunning;
    private Thread inputPollThread;
    private int lastKbSeq = -1;
    private boolean lastKbActive;
    private AlertDialog autoKbDialog;
    private EditText autoKbEdit;
    private TextView autoKbSyncTv;
    private boolean autoKbDirty;
    private boolean autoKbPwd;
    private Runnable autoKbLiveTask;
    private TextView tvLangLabel, bootLabel, bootBadge, bootResetBtn;
    private String currentLauncherLang = "", currentBootPkg = "";
    private static final String[][] LAUNCHER_LANGS = {
            {"", "Ikuti Sistem / Theme (Auto)"},
            {"in", "Bahasa Indonesia"},
            {"en", "English"},
            {"ms", "Bahasa Melayu"},
            {"ar", "العربية (Arabic)"},
            {"ja", "日本語 (Japanese)"},
            {"ko", "한국어 (Korean)"},
            {"zh-CN", "中文 (Mandarin)"},
            {"vi", "Tiếng Việt"}
    };
    private LinearLayout appsGridBox;
    private final List<JSONObject> allApps = new ArrayList<>();

    private final Runnable statusPoller = new Runnable() {
        @Override public void run() {
            loadStatus();
            main.postDelayed(this, 4500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        boolean darkPref = getSharedPreferences("tvremote_prefs", MODE_PRIVATE).getBoolean("remote_dark", true);
        applyThemePalette(darkPref);
        int restoreTab = savedInstanceState != null ? savedInstanceState.getInt("active_tab", 0) : 0;
        atv = new AtvRemoteClient(this, () -> main.post(this::refreshStatusBadge));
        http = new HttpBridge();
        http.setHost(atv.getHost());
        voiceLang = getSharedPreferences("tvremote_prefs", MODE_PRIVATE).getString("voice_lang", "auto");
        autoKbOn = getSharedPreferences("tvremote_prefs", MODE_PRIVATE).getBoolean("auto_kb_on", true);
        hwVolOn = getSharedPreferences("tvremote_prefs", MODE_PRIVATE).getBoolean("hw_vol_on", true);
        ssSaveMode = getSharedPreferences("tvremote_prefs", MODE_PRIVATE).getString("ss_save_mode", "hp");
        castQuality = getSharedPreferences("tvremote_prefs", MODE_PRIVATE).getString("cast_quality", "hd");
        PhoneCastService.setListener(casting -> main.post(this::syncCastBanner));

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG);
        root.setFitsSystemWindows(true);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        root.addView(col, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        col.addView(buildTopBar(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        contentHost = new FrameLayout(this);
        col.addView(contentHost, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        tabPages[0] = buildRemoteTab();
        tabPages[1] = buildTrackpadTab();
        tabPages[2] = buildAiTab();
        tabPages[3] = buildAppsTab();
        tabPages[4] = buildToolsTab();
        for (int i = 0; i < 5; i++) {
            tabPages[i].setVisibility(i == 0 ? View.VISIBLE : View.GONE);
            contentHost.addView(tabPages[i], new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        col.addView(buildBottomNav(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        toastBar = label("", 12.5f, Typeface.BOLD, INK);
        toastBar.setPadding(dp(16), dp(10), dp(16), dp(10));
        toastBar.setGravity(Gravity.CENTER);
        toastBar.setBackground(round(SURF2, dp(12), AMBER, dp(1)));
        toastBar.setVisibility(View.GONE);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        tlp.topMargin = dp(64);
        root.addView(toastBar, tlp);

        setContentView(root);
        selectTab(Math.max(0, Math.min(4, restoreTab)));
        if (!atv.hasSavedHost()) {
            triggerSilentAutoDiscover();
        }
        loadStatus();
        loadApps();
        main.postDelayed(statusPoller, 4500);
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt("active_tab", activeTab);
    }

    @Override
    protected void onResume() {
        super.onResume();
        atv.reconnectIfNeeded();
        syncCastBanner();
        loadStatus();
        refreshStatusBadge();
        startInputFocusWatcher();
        main.removeCallbacks(statusPoller);
        main.postDelayed(statusPoller, 4500);
    }

    @Override
    protected void onPause() {
        main.removeCallbacks(statusPoller);
        stopInputFocusWatcher();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        PhoneCastService.setListener(null);
        stopInputFocusWatcher();
        dismissAutoKbDialog();
        main.removeCallbacks(statusPoller);
        stopListening();
        if (speech != null) {
            try { speech.destroy(); } catch (Throwable ignored) {}
            speech = null;
        }
        if (atv != null) atv.destroy();
        if (http != null) http.destroy();
        super.onDestroy();
    }

    /** Physical phone Volume Up/Down hardware buttons control TV/STB volume directly (alongside virtual buttons!). */
    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        int kc = event.getKeyCode();
        if (hwVolOn && (kc == android.view.KeyEvent.KEYCODE_VOLUME_UP
                || kc == android.view.KeyEvent.KEYCODE_VOLUME_DOWN)) {
            if (event.getAction() == android.view.KeyEvent.ACTION_DOWN) {
                boolean up = (kc == android.view.KeyEvent.KEYCODE_VOLUME_UP);
                if (!atv.sendKey(kc)) {
                    http.post("/api/volume", "dir=" + (up ? "up" : "down"), null);
                }
                showToast(up ? "Volume TV +" : "Volume TV −", false);
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private View buildTopBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(16), dp(12), dp(14), dp(10));

        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.addView(label("CleanYourTV", 17.5f, Typeface.BOLD, INK));

        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusRow.setPadding(0, dp(3), 0, 0);

        statusDot = new View(this);
        statusDot.setBackground(oval(MUTED));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(8), dp(8));
        dlp.setMarginEnd(dp(5));
        statusRow.addView(statusDot, dlp);

        statusText = label("Menghubungkan...", 11f, Typeface.NORMAL, MUTED);
        statusText.setSingleLine(true);
        statusText.setEllipsize(TextUtils.TruncateAt.END);
        statusText.setOnClickListener(v -> showPairDialog());
        statusRow.addView(statusText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        ramChip = label("RAM —", 10.5f, Typeface.BOLD, MUTED);
        ramChip.setPadding(dp(7), dp(2), dp(7), dp(2));
        ramChip.setBackground(round(SURF, dp(7), LINE, dp(1)));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.setMarginStart(dp(6));
        statusRow.addView(ramChip, rlp);

        titles.addView(statusRow);
        LinearLayout.LayoutParams tWrap = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tWrap.setMarginEnd(dp(8));
        bar.addView(titles, tWrap);

        // Light / Dark pill toggle switch placed cleanly right beside Pair TV
        FrameLayout sw = new FrameLayout(this);
        sw.setContentDescription(isDarkTheme ? "Mode gelap. Ketuk untuk mode terang" : "Mode terang. Ketuk untuk mode gelap");
        sw.setBackground(round(SURF2, dp(99), LINE, dp(1)));
        TextView thumb = label(isDarkTheme ? "☾" : "☀", 11.5f, Typeface.BOLD, ACCENT_INK);
        thumb.setGravity(Gravity.CENTER);
        thumb.setBackground(oval(AMBER));
        FrameLayout.LayoutParams thLp = new FrameLayout.LayoutParams(dp(20), dp(20));
        thLp.gravity = (isDarkTheme ? Gravity.START : Gravity.END) | Gravity.CENTER_VERTICAL;
        thLp.setMargins(dp(3), 0, dp(3), 0);
        sw.addView(thumb, thLp);
        sw.setOnClickListener(v -> {
            haptic(v);
            boolean nextDark = !isDarkTheme;
            getSharedPreferences("tvremote_prefs", MODE_PRIVATE).edit().putBoolean("remote_dark", nextDark).apply();
            recreate();
        });
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(dp(46), dp(28));
        swLp.setMarginEnd(dp(6));
        bar.addView(sw, swLp);

        TextView pairBtn = pillBtn("Pair TV", SURF2, LINE, INK, 12f);
        pairBtn.setPadding(dp(12), dp(7), dp(12), dp(7));
        pairBtn.setOnClickListener(v -> showPairDialog());
        bar.addView(pairBtn);
        return bar;
    }

    private View buildBottomNav() {
        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setBackgroundColor(SURF);
        nav.setPadding(dp(6), dp(7), dp(6), dp(10));
        String[] labels = {"Remote", "Touchpad", "Suara & AI", "Aplikasi", "Alat"};
        for (int i = 0; i < 5; i++) {
            final int idx = i;
            TextView tv = label(labels[i], 11f, Typeface.BOLD, MUTED);
            tv.setGravity(Gravity.CENTER);
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            tv.setPadding(dp(2), 0, dp(2), 0);
            tv.setMinimumHeight(dp(44));
            tv.setOnClickListener(v -> {
                haptic(v);
                selectTab(idx);
            });
            tabBtns[i] = tv;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMarginStart(dp(2));
            lp.setMarginEnd(dp(2));
            nav.addView(tv, lp);
        }
        return nav;
    }

    private void selectTab(int idx) {
        activeTab = idx;
        for (int i = 0; i < 5; i++) {
            boolean on = (i == idx);
            tabPages[i].setVisibility(on ? View.VISIBLE : View.GONE);
            tabBtns[i].setTextColor(on ? AMBER : MUTED);
            tabBtns[i].setBackground(on ? round(AMBER_DIM, dp(10), AMBER, dp(1)) : round(Color.TRANSPARENT, dp(10), 0, 0));
        }
        if (idx == 1) http.post("/api/mouse/toggle", "show=1", null);
        if (idx == 3 && !appsLoaded) loadApps();
        if (idx == 4) {
            if (!appsLoaded) loadApps();
            loadFiles();
        }
    }

    // ---- TAB 0: REMOTE (Full mirror of Web Remote Panel 1 + Side-by-side Gemini | Asisten Google) ----
    private View buildRemoteTab() {
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(dp(16), dp(4), dp(16), dp(18));
        sv.addView(p);

        // Power Bar (Layar Idle & Daya STB)
        LinearLayout pwrRow = new LinearLayout(this);
        pwrRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView idleBtn = pillBtn("Layar · Idle", SURF, LINE, MUTED, 12f);
        idleBtn.setOnClickListener(v -> { haptic(v); http.post("/api/launch", "pkg=_screensaver", (ok, j, m) -> showToast(m, !ok)); });
        pwrRow.addView(idleBtn, new LinearLayout.LayoutParams(0, dp(42), 1f));

        TextView dayaBtn = pillBtn("STB · Daya", SURF, 0x66EF4444, RED, 12f);
        dayaBtn.setOnClickListener(v -> { haptic(v); sendKey(26, "POWER"); });
        LinearLayout.LayoutParams dylp = new LinearLayout.LayoutParams(0, dp(42), 1f);
        dylp.setMarginStart(dp(10));
        pwrRow.addView(dayaBtn, dylp);
        p.addView(pwrRow);

        // Quick Launch Row
        LinearLayout appsRow = new LinearLayout(this);
        appsRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams arlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        arlp.topMargin = dp(8);
        String[][] apps = {
                {"YouTube", "com.google.android.youtube.tv"},
                {"Netflix", "com.netflix.ninja"},
                {"Sparkle", "se.hedekonsult.sparkle"},
                {"Vidio", "com.vidio.android.tv"}
        };
        for (int i = 0; i < apps.length; i++) {
            final String pkg = apps[i][1];
            boolean accent = "Sparkle".equals(apps[i][0]);
            TextView b = pillBtn(apps[i][0], accent ? AMBER_DIM : SURF, accent ? AMBER : LINE, accent ? AMBER : INK, 12f);
            b.setOnClickListener(v -> {
                haptic(v);
                http.post("/api/launch", "pkg=" + HttpBridge.enc(pkg), (ok, j, msg) -> showToast(msg, !ok));
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(42), 1f);
            if (i < apps.length - 1) lp.setMarginEnd(dp(6));
            appsRow.addView(b, lp);
        }
        p.addView(appsRow, arlp);

        // Media Row
        LinearLayout topCtrl = new LinearLayout(this);
        topCtrl.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams tclp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tclp.topMargin = dp(8);
        String[] mLbl = {"Mute", "Prev", "Play/Pause", "Next"};
        String[] mCmd = {"mute", "prev", "playpause", "next"};
        for (int i = 0; i < mLbl.length; i++) {
            final String cmd = mCmd[i];
            TextView b = pillBtn(mLbl[i], SURF, LINE, INK, 11.5f);
            b.setOnClickListener(v -> {
                haptic(v);
                if ("mute".equals(cmd)) http.post("/api/volume", "dir=mute", null);
                else http.post("/api/media", "cmd=" + cmd, null);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(40), i == 2 ? 1.25f : 1f);
            if (i < mLbl.length - 1) lp.setMarginEnd(dp(6));
            topCtrl.addView(b, lp);
        }
        p.addView(topCtrl, tclp);

        // Quick Tools Strip: Screenshot TV | Screencast (2 Arah) | Gamepad
        LinearLayout utilRow = new LinearLayout(this);
        utilRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams urlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        urlp.topMargin = dp(8);

        TextView ssQuick = pillBtn("Screenshot", SURF, LINE, INK, 11.5f);
        ssQuick.setOnClickListener(v -> { haptic(v); takeTvScreenshot(); });
        ssQuick.setOnLongClickListener(v -> { haptic(v); showScreenshotModeDialog(); return true; });
        utilRow.addView(ssQuick, new LinearLayout.LayoutParams(0, dp(40), 1f));

        TextView castQuick = pillBtn("Screencast", BLUE_DIM, BLUE, BLUE, 11.5f);
        castQuick.setOnClickListener(v -> { haptic(v); showScreencastDialog(); });
        LinearLayout.LayoutParams cqlp = new LinearLayout.LayoutParams(0, dp(40), 1.08f);
        cqlp.setMarginStart(dp(6));
        utilRow.addView(castQuick, cqlp);

        TextView gpQuick = pillBtn("Gamepad", GP_BG, GP_BORDER, GP_INK, 11.5f);
        gpQuick.setOnClickListener(v -> { haptic(v); openGamepad(); });
        LinearLayout.LayoutParams gplp = new LinearLayout.LayoutParams(0, dp(40), 1f);
        gplp.setMarginStart(dp(6));
        utilRow.addView(gpQuick, gplp);
        p.addView(utilRow, urlp);

        // Active HP -> TV Cast Stop Banner (auto-visible while casting)
        castStopBanner = pillBtn("● Screencast HP → TV Aktif · Ketuk untuk Hentikan", DANGER_BG, RED, DANGER_INK, 11.5f);
        castStopBanner.setOnClickListener(v -> { haptic(v); stopPhoneCast(); });
        castStopBanner.setVisibility(PhoneCastService.isCasting() ? View.VISIBLE : View.GONE);
        p.addView(castStopBanner, lpTop(dp(40), dp(8)));

        // Dynamic Live TV Channel Switcher Shortcut (auto-visible when Sparkle TV / default TV app is active!)
        liveTvBar = buildLiveTvBar();
        liveTvBar.setVisibility(View.GONE);
        p.addView(liveTvBar, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(8)));

        // Dynamic Now Playing Music Control Card (auto-visible when Now Playing Hub / music is active!)
        npCard = buildNowPlayingCard();
        npCard.setVisibility(View.GONE);
        p.addView(npCard, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(8)));

        // D-pad Wheel Card
        FrameLayout wheelWrap = new FrameLayout(this);
        wheelWrap.setBackground(oval(SURF, LINE, dp(1)));
        wheelWrap.addView(dpadBtn("▲", 19, "UP"), wheelPos(Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, dp(8), 0, 0, dp(84), dp(60)));
        wheelWrap.addView(dpadBtn("▼", 20, "DOWN"), wheelPos(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 0, 0, 0, dp(8), dp(84), dp(60)));
        wheelWrap.addView(dpadBtn("◀", 21, "LEFT"), wheelPos(Gravity.START | Gravity.CENTER_VERTICAL, dp(8), 0, 0, 0, dp(60), dp(84)));
        wheelWrap.addView(dpadBtn("▶", 22, "RIGHT"), wheelPos(Gravity.END | Gravity.CENTER_VERTICAL, 0, 0, dp(8), 0, dp(60), dp(84)));

        TextView okBtn = label("OK", 16f, Typeface.BOLD, INK);
        okBtn.setGravity(Gravity.CENTER);
        okBtn.setBackground(rippleOval(SURF2, AMBER, dp(2)));
        okBtn.setOnClickListener(v -> { haptic(v); sendKey(23, "OK"); });
        wheelWrap.addView(okBtn, wheelPos(Gravity.CENTER, 0, 0, 0, 0, dp(76), dp(76)));

        FrameLayout dpadArea = new FrameLayout(this);
        dpadArea.addView(wheelWrap, new FrameLayout.LayoutParams(dp(220), dp(220), Gravity.CENTER));
        dpadArea.addView(navCornerBtn("Setelan", 176, "SETTINGS"), wheelPos(Gravity.TOP | Gravity.START, dp(2), dp(4), 0, 0, dp(74), dp(42)));
        dpadArea.addView(navCornerBtn("Menu", 82, "CC"), wheelPos(Gravity.TOP | Gravity.END, 0, dp(4), dp(2), 0, dp(74), dp(42)));
        dpadArea.addView(navCornerBtn("Kembali", 4, "BACK"), wheelPos(Gravity.BOTTOM | Gravity.START, dp(2), 0, 0, dp(4), dp(76), dp(42)));
        dpadArea.addView(navCornerBtn("Home", 3, "HOME"), wheelPos(Gravity.BOTTOM | Gravity.END, 0, 0, dp(2), dp(4), dp(76), dp(42)));
        LinearLayout.LayoutParams dalp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(242));
        dalp.topMargin = dp(8);
        p.addView(dpadArea, dalp);

        // Vol & CH Rockers (2 columns clean!)
        LinearLayout rockRow = new LinearLayout(this);
        rockRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rrlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rrlp.topMargin = dp(8);
        rockRow.addView(buildVolRocker(), new LinearLayout.LayoutParams(0, dp(96), 1f));
        LinearLayout chR = buildRocker("CH", 166, "CH_UP", 167, "CH_DOWN");
        LinearLayout.LayoutParams chlp = new LinearLayout.LayoutParams(0, dp(96), 1f);
        chlp.setMarginStart(dp(10));
        rockRow.addView(chR, chlp);
        p.addView(rockRow, rrlp);

        // Side-by-side Gemini AI | Asisten Google buttons!
        LinearLayout aiPair = new LinearLayout(this);
        aiPair.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams aplp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aplp.topMargin = dp(8);

        TextView gemQuick = pillBtn("Gemini AI", AMBER_DIM, AMBER, AMBER, 13f);
        gemQuick.setOnClickListener(v -> {
            haptic(v);
            openAiInput("gemini");
            http.post("/api/focus_tv", "target=gemini", null);
        });
        aiPair.addView(gemQuick, new LinearLayout.LayoutParams(0, dp(48), 1f));

        TextView assistQuick = pillBtn("Asisten Google", BLUE_DIM, BLUE, BLUE, 13f);
        assistQuick.setOnClickListener(v -> {
            haptic(v);
            openAiInput("assistant");
        });
        LinearLayout.LayoutParams aslp = new LinearLayout.LayoutParams(0, dp(48), 1f);
        aslp.setMarginStart(dp(10));
        aiPair.addView(assistQuick, aslp);
        p.addView(aiPair, aplp);

        // Numpad (0-9 + Jadwal + Hapus)
        GridLayout num = new GridLayout(this);
        num.setColumnCount(3);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.topMargin = dp(10);
        String[] keys = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "Jadwal", "0", "Hapus"};
        int[] codes = {8, 9, 10, 11, 12, 13, 14, 15, 16, -1, 7, 67};
        String[] strs = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "", "0", "DEL"};
        for (int i = 0; i < 12; i++) {
            final int code = codes[i];
            final String sKey = strs[i];
            boolean special = code < 0 || "DEL".equals(sKey);
            TextView b = pillBtn(keys[i], SURF, LINE, code < 0 ? AMBER : INK, special ? 12.5f : 16f);
            b.setOnClickListener(v -> {
                haptic(v);
                if (code == -1) {
                    openAiInput("reminder");
                    http.post("/api/focus_tv", "target=reminder", null);
                } else {
                    sendKey(code, sKey);
                }
            });
            GridLayout.LayoutParams gp = new GridLayout.LayoutParams();
            gp.width = 0;
            gp.height = dp(46);
            gp.columnSpec = GridLayout.spec(i % 3, 1f);
            gp.setMargins(dp(3), dp(3), dp(3), dp(3));
            num.addView(b, gp);
        }
        p.addView(num, nlp);
        return sv;
    }

    // ---- TAB 1: TOUCHPAD & MOUSE (Full mirror of Web Remote Panel 3) ----
    private View buildTrackpadTab() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(dp(16), dp(12), dp(16), dp(14));

        TextView pad = label("Area Geser Kursor TV\nKetuk sekali untuk Klik Kiri", 13.5f, Typeface.NORMAL, MUTED);
        pad.setGravity(Gravity.CENTER);
        pad.setBackground(round(SURF, dp(16), LINE, dp(1)));
        final float[] last = new float[2];
        final float[] accum = new float[2];
        final float[] movedDist = new float[1];
        final long[] downAt = new long[1];
        final int[] activePid = {-1};
        final boolean[] flushScheduled = {false};
        final Runnable flush = () -> {
            flushScheduled[0] = false;
            int dx = Math.round(accum[0]);
            int dy = Math.round(accum[1]);
            // Preserve sub-pixel fractional remainder so slow micro-movements never stall!
            accum[0] -= dx;
            accum[1] -= dy;
            if (dx != 0 || dy != 0) http.postMouseMove(dx, dy);
        };
        pad.setOnTouchListener((v, ev) -> {
            if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(true);
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    activePid[0] = ev.getPointerId(0);
                    last[0] = ev.getX();
                    last[1] = ev.getY();
                    accum[0] = 0f;
                    accum[1] = 0f;
                    movedDist[0] = 0f;
                    downAt[0] = System.currentTimeMillis();
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    int idx = ev.findPointerIndex(activePid[0]);
                    if (idx < 0) return true;
                    float x = ev.getX(idx);
                    float y = ev.getY(idx);
                    float rawDx = x - last[0];
                    float rawDy = y - last[1];
                    last[0] = x;
                    last[1] = y;
                    // Reject sudden multi-touch / palm spikes (>160px in a single 16ms frame)
                    if (Math.abs(rawDx) > 160f || Math.abs(rawDy) > 160f) return true;
                    float dx = rawDx * padGain;
                    float dy = rawDy * padGain;
                    movedDist[0] += Math.abs(rawDx) + Math.abs(rawDy);
                    accum[0] += dx;
                    accum[1] += dy;
                    // True throttle (never debounce!) so continuous finger drags stream smoothly every ~20ms
                    if (!flushScheduled[0]) {
                        flushScheduled[0] = true;
                        main.postDelayed(flush, 20);
                    }
                    return true;
                }
                case MotionEvent.ACTION_POINTER_UP: {
                    int upIdx = ev.getActionIndex();
                    if (ev.getPointerId(upIdx) == activePid[0]) {
                        int nextIdx = upIdx == 0 ? 1 : 0;
                        if (nextIdx < ev.getPointerCount()) {
                            activePid[0] = ev.getPointerId(nextIdx);
                            last[0] = ev.getX(nextIdx);
                            last[1] = ev.getY(nextIdx);
                        }
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                    activePid[0] = -1;
                    main.removeCallbacks(flush);
                    flushScheduled[0] = false;
                    if (movedDist[0] < 14f && (System.currentTimeMillis() - downAt[0]) < 280) {
                        accum[0] = 0f;
                        accum[1] = 0f;
                        haptic(v);
                        http.post("/api/mouse/click", "", null);
                    } else {
                        flush.run();
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    activePid[0] = -1;
                    main.removeCallbacks(flush);
                    flushScheduled[0] = false;
                    accum[0] = 0f;
                    accum[1] = 0f;
                    return true;
            }
            return false;
        });
        p.addView(pad, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Klik Kiri | Klik Tahan
        LinearLayout r1 = new LinearLayout(this);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r1lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        r1lp.topMargin = dp(10);
        TextView click = pillBtn("Klik Kiri", AMBER_DIM, AMBER, AMBER, 13f);
        click.setOnClickListener(v -> { haptic(v); http.post("/api/mouse/click", "", null); });
        r1.addView(click, new LinearLayout.LayoutParams(0, dp(46), 1f));
        TextView lclick = pillBtn("Klik Tahan", SURF, LINE, INK, 13f);
        lclick.setOnClickListener(v -> { haptic(v); http.post("/api/mouse/longclick", "", (ok, j, m) -> showToast(m, !ok)); });
        LinearLayout.LayoutParams lc = new LinearLayout.LayoutParams(0, dp(46), 1f);
        lc.setMarginStart(dp(8));
        r1.addView(lclick, lc);
        p.addView(r1, r1lp);

        // Scroll Atas / Bawah / Kiri / Kanan / Kursor / Kembali
        GridLayout g = new GridLayout(this);
        g.setColumnCount(3);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        glp.topMargin = dp(8);
        String[] sl = {"Scroll Atas", "Scroll Bawah", "Geser Kiri", "Geser Kanan", "Kursor: Tampil", "Kembali"};
        for (int i = 0; i < sl.length; i++) {
            final int fi = i;
            TextView b = pillBtn(sl[i], SURF, LINE, INK, 11.5f);
            if (i == 4) cursorToggleBtn = b;
            b.setOnClickListener(v -> {
                haptic(v);
                switch (fi) {
                    case 0: http.post("/api/mouse/scroll", "dir=up", null); break;
                    case 1: http.post("/api/mouse/scroll", "dir=down", null); break;
                    case 2: http.post("/api/mouse/scroll", "dir=left", null); break;
                    case 3: http.post("/api/mouse/scroll", "dir=right", null); break;
                    case 4:
                        cursorVisible = !cursorVisible;
                        cursorToggleBtn.setText(cursorVisible ? "Kursor: Tampil" : "Kursor: Sembunyi");
                        http.post("/api/mouse/toggle", "show=" + (cursorVisible ? "1" : "0"), (ok, j, m) -> showToast(m, !ok));
                        break;
                    case 5: sendKey(4, "BACK"); break;
                }
            });
            GridLayout.LayoutParams gp = new GridLayout.LayoutParams();
            gp.width = 0;
            gp.height = dp(44);
            gp.columnSpec = GridLayout.spec(i % 3, 1f);
            gp.setMargins(dp(3), dp(3), dp(3), dp(3));
            g.addView(b, gp);
        }
        p.addView(g, glp);

        // Kecepatan Slider (1.0x - 4.0x)
        LinearLayout sRow = new LinearLayout(this);
        sRow.setOrientation(LinearLayout.HORIZONTAL);
        sRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams srlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srlp.topMargin = dp(8);
        sRow.addView(label("Kecepatan", 12.5f, Typeface.BOLD, MUTED));
        SeekBar sb = new SeekBar(this);
        sb.setMax(15); // 1.0 + idx * 0.2 -> 4.0
        sb.setProgress(6); // 2.2x
        TextView sv = label("2.2x", 12.5f, Typeface.BOLD, AMBER);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                padGain = 1.0f + (progress * 0.2f);
                sv.setText(String.format(Locale.US, "%.1fx", padGain));
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        sblp.setMarginStart(dp(10));
        sblp.setMarginEnd(dp(10));
        sRow.addView(sb, sblp);
        sRow.addView(sv);
        p.addView(sRow, srlp);
        return p;
    }

    // ---- TAB 2: SUARA & AI (Gemini AI + Asisten Google + Pengingat TV CRUD) ----
    private View buildAiTab() {
        aiScroll = new ScrollView(this);
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(dp(16), dp(12), dp(16), dp(24));
        aiScroll.addView(p);

        // Bahasa Suara Selector Card (applies to Gemini, Asisten Google & Pengingat TV + TV voice)
        LinearLayout langCard = card();
        langCard.addView(label("Bahasa Pengenalan Suara", 14f, Typeface.BOLD, INK));
        langCard.addView(sub("Berlaku untuk Gemini AI, Asisten Google, dan Pengingat TV (di HP & TV)."));
        GridLayout lg = new GridLayout(this);
        lg.setColumnCount(4);
        langBtns.clear();
        for (int i = 0; i < VOICE_LANGS.length; i++) {
            final String code = VOICE_LANGS[i][0];
            final String lbl = VOICE_LANGS[i][1];
            TextView b = pillBtn(lbl, BG, LINE, MUTED, 10.5f);
            b.setSingleLine(true);
            b.setPadding(dp(4), 0, dp(4), 0);
            b.setTag(code);
            b.setOnClickListener(v -> {
                haptic(v);
                voiceLang = code;
                getSharedPreferences("tvremote_prefs", MODE_PRIVATE).edit().putString("voice_lang", code).apply();
                styleLangBtns();
                showToast("Bahasa suara: " + lbl, false);
            });
            GridLayout.LayoutParams gp = new GridLayout.LayoutParams();
            gp.width = 0; gp.height = dp(36);
            gp.columnSpec = GridLayout.spec(i % 4, 1f);
            gp.setMargins(dp(2), dp(3), dp(2), dp(3));
            lg.addView(b, gp);
            langBtns.add(b);
        }
        styleLangBtns();
        langCard.addView(lg, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(8)));
        p.addView(langCard);

        // Gemini AI Card
        LinearLayout gemCard = card();
        gemCardRef = gemCard;
        gemCard.addView(label("Gemini AI di TV", 15.5f, Typeface.BOLD, INK));
        gemCard.addView(sub("Ketik atau bicara lewat mikrofon native Android (tanpa flag Chrome)."));
        geminiInput = inputBox("Contoh: Buka RCTI+ atau putar TVRI Sports");
        geminiInput.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEND);
        geminiInput.setOnEditorActionListener((v, actId, ev) -> {
            String q = geminiInput.getText().toString().trim();
            if (!q.isEmpty()) {
                http.post("/api/gemini", "prompt=" + HttpBridge.enc(q), (ok, j, m) -> {
                    showToast(m, !ok);
                    if (ok) main.post(() -> geminiInput.setText(""));
                });
            }
            return true;
        });
        gemCard.addView(geminiInput, lpTop(dp(46), dp(8)));

        micStatus = label("Siap mendengarkan perintah suara", 12f, Typeface.NORMAL, MUTED);
        gemCard.addView(micStatus, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(8)));

        LinearLayout gr = new LinearLayout(this);
        gr.setOrientation(LinearLayout.HORIZONTAL);
        micBtn = pillBtn("Bicara (Mic HP)", SURF2, AMBER, AMBER, 13f);
        micBtn.setOnClickListener(v -> { haptic(v); voiceTarget = "gemini"; toggleVoice(); });
        gr.addView(micBtn, new LinearLayout.LayoutParams(0, dp(46), 1f));
        TextView gSend = pillBtn("Kirim ke TV", AMBER, AMBER, BG, 13f);
        gSend.setOnClickListener(v -> {
            haptic(v);
            String q = geminiInput.getText().toString().trim();
            if (q.isEmpty()) { showToast("Tulis perintah dulu", true); return; }
            http.post("/api/gemini", "prompt=" + HttpBridge.enc(q), (ok, j, m) -> {
                showToast(m, !ok);
                if (ok) main.post(() -> geminiInput.setText(""));
            });
        });
        LinearLayout.LayoutParams gslp = new LinearLayout.LayoutParams(0, dp(46), 1f);
        gslp.setMarginStart(dp(8));
        gr.addView(gSend, gslp);
        gemCard.addView(gr, lpTop(dp(46), dp(8)));

        TextView tvVoice = pillBtn("Aktifkan Suara TV + Mic HP", BG, LINE, AMBER, 12f);
        tvVoice.setOnClickListener(v -> {
            haptic(v);
            voiceTarget = "gemini";
            http.post("/api/voice_tv", "target=gemini&lang=" + HttpBridge.enc(voiceLang), (ok, j, m) -> {
                if (!ok) showToast(m, true);
            });
            startPhoneVoiceNow("gemini");
        });
        gemCard.addView(tvVoice, lpTop(dp(42), dp(8)));
        gemCard.addView(chipRow(new String[]{"Buka RCTI+", "Putar TVRI Sports", "Jadwal sholat", "Cuaca sekarang"},
                txt -> http.post("/api/gemini", "prompt=" + HttpBridge.enc(txt), (ok, j, m) -> showToast(m, !ok))),
                lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(8)));
        p.addView(gemCard, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(12)));

        // Google Assistant Card (1:1 parity with Web Remote + live voice status + quick chips)
        LinearLayout asCard = card();
        asCardRef = asCard;
        asCard.addView(label("Asisten Google TV", 15.5f, Typeface.BOLD, INK));
        asCard.addView(sub("Ketik atau bicara lewat HP (otomatis ke Cuaca/Sholat/Bola/Film/App/Channel/Google Search), atau buka suara TV langsung."));
        assistInput = inputBox("Contoh: Cuaca hari ini atau buka YouTube");
        assistInput.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEND);
        assistInput.setOnEditorActionListener((v, actId, ev) -> {
            String q = assistInput.getText().toString().trim();
            triggerGoogleAssistant(q);
            if (!q.isEmpty()) assistInput.setText("");
            return true;
        });
        asCard.addView(assistInput, lpTop(dp(46), dp(8)));

        asMicStatus = label("Siap menerima pertanyaan untuk TV", 12f, Typeface.NORMAL, MUTED);
        asCard.addView(asMicStatus, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(8)));

        LinearLayout ar = new LinearLayout(this);
        ar.setOrientation(LinearLayout.HORIZONTAL);
        asMicBtn = pillBtn("Mic Asisten (HP)", SURF2, BLUE, BLUE, 12.5f);
        asMicBtn.setOnClickListener(v -> { haptic(v); voiceTarget = "assistant"; toggleVoice(); });
        ar.addView(asMicBtn, new LinearLayout.LayoutParams(0, dp(46), 1f));
        TextView asSend = pillBtn("Kirim ke TV", BLUE, BLUE, BG, 12.5f);
        asSend.setOnClickListener(v -> {
            haptic(v);
            String q = assistInput.getText().toString().trim();
            if (q.isEmpty()) { showToast("Tulis atau ucapkan pertanyaan dulu", true); return; }
            triggerGoogleAssistant(q);
            assistInput.setText("");
        });
        LinearLayout.LayoutParams asr = new LinearLayout.LayoutParams(0, dp(46), 1f);
        asr.setMarginStart(dp(8));
        ar.addView(asSend, asr);
        asCard.addView(ar, lpTop(dp(46), dp(8)));

        TextView openAssistBtn = pillBtn("Buka Asisten di TV (Mode Suara + Mic HP)", BG, LINE, BLUE, 12f);
        openAssistBtn.setOnClickListener(v -> {
            haptic(v);
            voiceTarget = "assistant";
            triggerGoogleAssistant("");
            startPhoneVoiceNow("assistant");
        });
        asCard.addView(openAssistBtn, lpTop(dp(42), dp(8)));
        asCard.addView(chipRow(new String[]{"Cuaca hari ini", "Jadwal bola hari ini", "Jadwal sholat hari ini", "Buka YouTube"},
                txt -> triggerGoogleAssistant(txt)),
                lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(8)));
        p.addView(asCard, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(12)));

        // Pengingat TV Card (with live list & Delete!)
        LinearLayout remCard = card();
        remCardRef = remCard;
        remCard.addView(label("Pengingat Tayangan TV", 15.5f, Typeface.BOLD, INK));
        remCard.addView(sub("Format: jam + judul + channel (mis. 19:30 Berita Malam di TVRI)"));
        reminderInput = inputBox("19:30 Berita Malam di TVRI");
        reminderInput.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEND);
        reminderInput.setOnEditorActionListener((v, actId, ev) -> {
            String t = reminderInput.getText().toString().trim();
            if (!t.isEmpty()) {
                http.post("/api/reminder", "text=" + HttpBridge.enc(t) + "&open=1", (ok, j, m) -> {
                    showToast(m, !ok);
                    if (ok) { main.post(() -> reminderInput.setText("")); loadStatus(); }
                });
            }
            return true;
        });
        remCard.addView(reminderInput, lpTop(dp(46), dp(8)));

        remMicStatus = label("Siap mendengarkan jadwal pengingat", 12f, Typeface.NORMAL, MUTED);
        remCard.addView(remMicStatus, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(8)));

        LinearLayout rr = new LinearLayout(this);
        rr.setOrientation(LinearLayout.HORIZONTAL);
        remMicBtn = pillBtn("Mic Pengingat", SURF2, LINE, INK, 12.5f);
        remMicBtn.setOnClickListener(v -> { haptic(v); voiceTarget = "reminder"; toggleVoice(); });
        rr.addView(remMicBtn, new LinearLayout.LayoutParams(0, dp(44), 1f));
        TextView rSave = pillBtn("Setel Pengingat", AMBER_DIM, AMBER, AMBER, 12.5f);
        rSave.setOnClickListener(v -> {
            haptic(v);
            String t = reminderInput.getText().toString().trim();
            if (t.isEmpty()) { showToast("Isi jam & nama tayangan dulu", true); return; }
            http.post("/api/reminder", "text=" + HttpBridge.enc(t) + "&open=1", (ok, j, m) -> {
                showToast(m, !ok);
                if (ok) { main.post(() -> reminderInput.setText("")); loadStatus(); }
            });
        });
        LinearLayout.LayoutParams rs = new LinearLayout.LayoutParams(0, dp(44), 1.2f);
        rs.setMarginStart(dp(8));
        rr.addView(rSave, rs);
        remCard.addView(rr, lpTop(dp(44), dp(8)));

        TextView remTvVoice = pillBtn("Buka Pengingat di TV (Mode Suara + Mic HP)", BG, LINE, AMBER, 12f);
        remTvVoice.setOnClickListener(v -> {
            haptic(v);
            voiceTarget = "reminder";
            http.post("/api/voice_tv", "target=reminder&lang=" + HttpBridge.enc(voiceLang), (ok, j, m) -> {
                if (!ok) showToast(m, true);
            });
            startPhoneVoiceNow("reminder");
        });
        remCard.addView(remTvVoice, lpTop(dp(42), dp(8)));

        remListBox = new LinearLayout(this);
        remListBox.setOrientation(LinearLayout.VERTICAL);
        remListBox.addView(label("Memuat pengingat...", 12f, Typeface.NORMAL, MUTED));
        remCard.addView(remListBox, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(10)));
        p.addView(remCard, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(12)));

        return aiScroll;
    }

    // ---- TAB 3: ALAT & FILE (Full 1:1 mirror of Web Remote Panel 2) ----
    private View buildToolsTab() {
        ScrollView sv = new ScrollView(this);
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(dp(16), dp(12), dp(16), dp(26));
        sv.addView(p);

        // 0. Screenshot TV, Screencast 2 Arah & Gamepad
        LinearLayout mediaUtilCard = card();
        LinearLayout muh = new LinearLayout(this);
        muh.setOrientation(LinearLayout.HORIZONTAL);
        muh.setGravity(Gravity.CENTER_VERTICAL);
        muh.addView(label("Screenshot, Screencast & Gamepad", 15f, Typeface.BOLD, INK),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ssModeBadge = label("Simpan: HP", 11f, Typeface.BOLD, AMBER);
        muh.addView(ssModeBadge);
        mediaUtilCard.addView(muh);

        mediaUtilCard.addView(sub("Screenshot layar TV dengan opsi simpan manual (HP, HP + STB, atau STB saja)."),
                lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(4)));

        LinearLayout ssActRow = new LinearLayout(this);
        ssActRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView ssTakeBtn = pillBtn("Ambil Screenshot TV", AMBER, AMBER, ACCENT_INK, 12.5f);
        ssTakeBtn.setOnClickListener(v -> { haptic(v); takeTvScreenshot(); });
        ssActRow.addView(ssTakeBtn, new LinearLayout.LayoutParams(0, dp(44), 1.25f));
        TextView gpOpenBtn = pillBtn("Buka Gamepad", GP_BG, GP_BORDER, GP_INK, 12f);
        gpOpenBtn.setOnClickListener(v -> { haptic(v); openGamepad(); });
        LinearLayout.LayoutParams gpolp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        gpolp.setMarginStart(dp(8));
        ssActRow.addView(gpOpenBtn, gpolp);
        mediaUtilCard.addView(ssActRow, lpTop(dp(44), dp(8)));

        TextView chListShortcut = pillBtn("📺 Daftar Seluruh Siaran TV (Ganti Channel)", BLUE_DIM, BLUE, BLUE, 12f);
        chListShortcut.setOnClickListener(v -> { haptic(v); showTvChannelsDialog(); });
        mediaUtilCard.addView(chListShortcut, lpTop(dp(42), dp(8)));

        mediaUtilCard.addView(sub("Lokasi Penyimpanan Screenshot"), lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(8)));
        LinearLayout ssModeRow = new LinearLayout(this);
        ssModeRow.setOrientation(LinearLayout.HORIZONTAL);
        ssOptHpBtn = pillBtn("HP Saja", BG, LINE, INK, 11.5f);
        ssOptBothBtn = pillBtn("HP + STB", BG, LINE, MUTED, 11.5f);
        ssOptStbBtn = pillBtn("STB Saja", BG, LINE, MUTED, 11.5f);
        ssOptHpBtn.setOnClickListener(v -> { haptic(v); setSsSaveMode("hp"); });
        ssOptBothBtn.setOnClickListener(v -> { haptic(v); setSsSaveMode("both"); });
        ssOptStbBtn.setOnClickListener(v -> { haptic(v); setSsSaveMode("stb"); });
        ssModeRow.addView(ssOptHpBtn, new LinearLayout.LayoutParams(0, dp(38), 1f));
        LinearLayout.LayoutParams smb2 = new LinearLayout.LayoutParams(0, dp(38), 1f); smb2.setMarginStart(dp(6));
        ssModeRow.addView(ssOptBothBtn, smb2);
        LinearLayout.LayoutParams smb3 = new LinearLayout.LayoutParams(0, dp(38), 1f); smb3.setMarginStart(dp(6));
        ssModeRow.addView(ssOptStbBtn, smb3);
        mediaUtilCard.addView(ssModeRow, lpTop(dp(38), dp(4)));
        syncSsModeBtns();

        mediaUtilCard.addView(sub("Screencast 2 Arah (Khusus APK Remote)"), lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(10)));
        LinearLayout castRow = new LinearLayout(this);
        castRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView castHpTvBtn = pillBtn("Cast HP → TV", BLUE_DIM, BLUE, BLUE, 12f);
        castHpTvBtn.setOnClickListener(v -> { haptic(v); togglePhoneToTvCast(); });
        castRow.addView(castHpTvBtn, new LinearLayout.LayoutParams(0, dp(42), 1f));
        TextView castTvHpBtn = pillBtn("TV → HP (Sentuh)", GREEN_DIM, GREEN, GREEN, 12f);
        castTvHpBtn.setOnClickListener(v -> { haptic(v); openTvMirror(); });
        LinearLayout.LayoutParams cthlp = new LinearLayout.LayoutParams(0, dp(42), 1f);
        cthlp.setMarginStart(dp(8));
        castRow.addView(castTvHpBtn, cthlp);
        mediaUtilCard.addView(castRow, lpTop(dp(42), dp(4)));

        mediaUtilCard.addView(sub("Kualitas Cast HP → TV"), lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(8)));
        LinearLayout cqRow = new LinearLayout(this);
        cqRow.setOrientation(LinearLayout.HORIZONTAL);
        castQualFastBtn = pillBtn("Low · Cepat", BG, LINE, MUTED, 11.5f);
        castQualHdBtn = pillBtn("HD · Tajam", BG, LINE, INK, 11.5f);
        castQualFastBtn.setOnClickListener(v -> { haptic(v); setCastQuality("fast"); });
        castQualHdBtn.setOnClickListener(v -> { haptic(v); setCastQuality("hd"); });
        cqRow.addView(castQualFastBtn, new LinearLayout.LayoutParams(0, dp(36), 1f));
        LinearLayout.LayoutParams cq2 = new LinearLayout.LayoutParams(0, dp(36), 1f);
        cq2.setMarginStart(dp(8));
        cqRow.addView(castQualHdBtn, cq2);
        mediaUtilCard.addView(cqRow, lpTop(dp(36), dp(4)));
        syncCastQualityBtns();
        p.addView(mediaUtilCard);

        // 1. Kirim File & Wallpaper
        LinearLayout fCard = card();
        LinearLayout.LayoutParams fclp = lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(12));
        LinearLayout fHdr = new LinearLayout(this);
        fHdr.setOrientation(LinearLayout.HORIZONTAL);
        fHdr.setGravity(Gravity.CENTER_VERTICAL);
        fHdr.addView(label("Kirim File & Wallpaper", 15.5f, Typeface.BOLD, INK),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView fRel = pillBtn("Muat Ulang", SURF2, LINE, MUTED, 11.5f);
        fRel.setPadding(dp(10), dp(6), dp(10), dp(6));
        fRel.setOnClickListener(v -> { haptic(v); loadFiles(); });
        fHdr.addView(fRel);
        fCard.addView(fHdr);

        LinearLayout fbRow = new LinearLayout(this);
        fbRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView pickFile = pillBtn("Kirim File / APK", AMBER, AMBER, BG, 12.5f);
        pickFile.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            startActivityForResult(i, REQ_PICK_FILE);
        });
        fbRow.addView(pickFile, new LinearLayout.LayoutParams(0, dp(44), 1f));
        TextView pickWall = pillBtn("Pasang Wallpaper", SURF2, LINE, INK, 12.5f);
        pickWall.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "video/*"});
            startActivityForResult(i, REQ_PICK_WALL);
        });
        LinearLayout.LayoutParams pwlp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        pwlp.setMarginStart(dp(8));
        fbRow.addView(pickWall, pwlp);
        fCard.addView(fbRow, lpTop(dp(44), dp(10)));

        fCard.addView(sub("Opsi Instal File .APK (Sebelum Kirim)"), lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(8)));
        LinearLayout apkModeRow = new LinearLayout(this);
        apkModeRow.setOrientation(LinearLayout.HORIZONTAL);
        apkKeepOn = getSharedPreferences("tvremote_prefs", MODE_PRIVATE).getBoolean("apk_keep_on", true);
        apkKeepBtn = pillBtn("Simpan di STB + Instal", BG, LINE, INK, 11.5f);
        apkNoKeepBtn = pillBtn("Instal Tanpa Simpan", BG, LINE, MUTED, 11.5f);
        apkKeepBtn.setOnClickListener(v -> { haptic(v); setApkKeepPref(true); });
        apkNoKeepBtn.setOnClickListener(v -> { haptic(v); setApkKeepPref(false); });
        apkModeRow.addView(apkKeepBtn, new LinearLayout.LayoutParams(0, dp(38), 1f));
        LinearLayout.LayoutParams anklp = new LinearLayout.LayoutParams(0, dp(38), 1f);
        anklp.setMarginStart(dp(8));
        apkModeRow.addView(apkNoKeepBtn, anklp);
        fCard.addView(apkModeRow, lpTop(dp(38), dp(4)));
        syncApkKeepBtns();

        LinearLayout wpAutoRow = new LinearLayout(this);
        wpAutoRow.setOrientation(LinearLayout.HORIZONTAL);
        wpAutoBtn = pillBtn("Auto Wallpaper: Mati", BG, LINE, MUTED, 12f);
        wpAutoBtn.setOnClickListener(v -> {
            haptic(v);
            http.post("/api/wallpaper_auto", "enabled=" + (wpAutoOn ? "0" : "1"), (ok, j, m) -> { showToast(m, !ok); loadStatus(); });
        });
        wpAutoRow.addView(wpAutoBtn, new LinearLayout.LayoutParams(0, dp(42), 1.5f));
        TextView wpNext = pillBtn("Ganti", SURF2, LINE, AMBER, 12f);
        wpNext.setOnClickListener(v -> {
            haptic(v);
            http.post("/api/wallpaper_next", "", (ok, j, m) -> { showToast(m, !ok); loadStatus(); });
        });
        LinearLayout.LayoutParams wnlp = new LinearLayout.LayoutParams(0, dp(42), 0.7f);
        wnlp.setMarginStart(dp(8));
        wpAutoRow.addView(wpNext, wnlp);
        fCard.addView(wpAutoRow, lpTop(dp(42), dp(8)));

        LinearLayout wpIvRow = new LinearLayout(this);
        wpIvRow.setOrientation(LinearLayout.HORIZONTAL);
        wpIvLabel = pillBtn("Interval: 30 Menit", BG, LINE, INK, 12f);
        wpIvLabel.setOnClickListener(v -> { haptic(v); showWpIntervalDialog(); });
        wpIvRow.addView(wpIvLabel, new LinearLayout.LayoutParams(0, dp(42), 1.2f));
        wpResetBtn = pillBtn("Reset Wallpaper ke Default", BG, LINE, MUTED, 12f);
        wpResetBtn.setOnClickListener(v -> { haptic(v); http.post("/api/wallpaper_clear", "", (ok, j, m) -> { showToast(m, !ok); loadStatus(); }); });
        LinearLayout.LayoutParams wrlp = new LinearLayout.LayoutParams(0, dp(42), 1f);
        wrlp.setMarginStart(dp(8));
        wpIvRow.addView(wpResetBtn, wrlp);
        fCard.addView(wpIvRow, lpTop(dp(42), dp(8)));

        wpSrcBtn = pillBtn("Sumber Wallpaper Online: 7/7 aktif", BG, LINE, INK, 12f);
        wpSrcBtn.setOnClickListener(v -> { haptic(v); showWpSourcesDialog(); });
        fCard.addView(wpSrcBtn, lpTop(dp(42), dp(8)));

        uploadProg = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        uploadProg.setMax(100);
        uploadProg.setVisibility(View.GONE);
        fCard.addView(uploadProg, lpTop(dp(6), dp(8)));
        uploadStat = label("", 11.5f, Typeface.NORMAL, AMBER);
        uploadStat.setVisibility(View.GONE);
        fCard.addView(uploadStat, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(4)));

        filesBox = new LinearLayout(this);
        filesBox.setOrientation(LinearLayout.VERTICAL);
        filesBox.addView(label("Memuat daftar file TV...", 12f, Typeface.NORMAL, MUTED));
        fCard.addView(filesBox, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(10)));
        p.addView(fCard, fclp);

        // 2. Link Browser, YouTube, Teks, Pesan Banner
        LinearLayout uCard = card();
        uCard.addView(label("Browser, YouTube & Pesan TV", 15.5f, Typeface.BOLD, INK));

        uCard.addView(sub("Buka Link Website di Browser TV"), lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(8)));
        LinearLayout ur = new LinearLayout(this);
        ur.setOrientation(LinearLayout.HORIZONTAL);
        webUrlInput = inputBox("https://contoh.com");
        webUrlInput.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        ur.addView(webUrlInput, new LinearLayout.LayoutParams(0, dp(44), 1f));
        TextView pasteBtn = pillBtn("Tempel", SURF2, LINE, INK, 11.5f);
        pasteBtn.setPadding(dp(10), 0, dp(10), 0);
        pasteBtn.setOnClickListener(v -> pasteClipboardUrl());
        LinearLayout.LayoutParams pbl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        pbl.setMarginStart(dp(6));
        ur.addView(pasteBtn, pbl);
        TextView uGo = pillBtn("Buka", AMBER, AMBER, BG, 12f);
        uGo.setPadding(dp(12), 0, dp(12), 0);
        uGo.setOnClickListener(v -> openWebUrl());
        LinearLayout.LayoutParams ugl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        ugl.setMarginStart(dp(6));
        ur.addView(uGo, ugl);
        ur.setClipChildren(false); ur.setClipToPadding(false); ur.setPadding(0, dp(1), 0, dp(2));
        uCard.addView(ur, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(4)));

        uCard.addView(sub("Cari / Putar di YouTube TV"), lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(10)));
        LinearLayout yr = new LinearLayout(this);
        yr.setOrientation(LinearLayout.HORIZONTAL);
        ytInput = inputBox("Judul video atau link YouTube");
        yr.addView(ytInput, new LinearLayout.LayoutParams(0, dp(44), 1f));
        TextView yGo = pillBtn("Putar", AMBER_DIM, AMBER, AMBER, 12f);
        yGo.setPadding(dp(14), 0, dp(14), 0);
        yGo.setOnClickListener(v -> {
            String q = ytInput.getText().toString().trim();
            if (q.isEmpty()) return;
            http.post("/api/youtube", "q=" + HttpBridge.enc(q), (ok, j, m) -> { showToast(m, !ok); if (ok) main.post(() -> ytInput.setText("")); });
        });
        LinearLayout.LayoutParams ygl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        ygl.setMarginStart(dp(6));
        yr.addView(yGo, ygl);
        yr.setClipChildren(false); yr.setClipToPadding(false); yr.setPadding(0, dp(1), 0, dp(2));
        uCard.addView(yr, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(4)));

        uCard.addView(sub("Ketik Teks ke Kolom Aktif TV"), lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(10)));
        LinearLayout tr = new LinearLayout(this);
        tr.setOrientation(LinearLayout.HORIZONTAL);
        textSendInput = inputBox("Ketik teks pencarian...");
        tr.addView(textSendInput, new LinearLayout.LayoutParams(0, dp(44), 1f));
        TextView tGo = pillBtn("Ketik", SURF2, LINE, INK, 12f);
        tGo.setPadding(dp(14), 0, dp(14), 0);
        tGo.setOnClickListener(v -> {
            String t = textSendInput.getText().toString();
            if (t.isEmpty()) return;
            if (!atv.sendText(t)) http.post("/api/text", "text=" + HttpBridge.enc(t), (ok, j, m) -> showToast(m, !ok));
            else showToast("Teks dikirim via TV Remote", false);
            textSendInput.setText("");
        });
        LinearLayout.LayoutParams tgl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        tgl.setMarginStart(dp(6));
        tr.addView(tGo, tgl);
        tr.setClipChildren(false); tr.setClipToPadding(false); tr.setPadding(0, dp(1), 0, dp(2));
        uCard.addView(tr, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(4)));

        uCard.addView(sub("Kirim Pesan Banner ke Layar TV"), lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(10)));
        LinearLayout mr = new LinearLayout(this);
        mr.setOrientation(LinearLayout.HORIZONTAL);
        msgInput = inputBox("Contoh: Makan malam siap");
        mr.addView(msgInput, new LinearLayout.LayoutParams(0, dp(44), 1f));
        TextView mGo = pillBtn("Kirim", SURF2, LINE, INK, 12f);
        mGo.setPadding(dp(14), 0, dp(14), 0);
        mGo.setOnClickListener(v -> {
            String m = msgInput.getText().toString().trim();
            if (m.isEmpty()) return;
            http.post("/api/notify", "msg=" + HttpBridge.enc(m), (ok, j, r) -> { showToast(r, !ok); if (ok) main.post(() -> msgInput.setText("")); });
        });
        LinearLayout.LayoutParams mgl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        mgl.setMarginStart(dp(6));
        mr.addView(mGo, mgl);
        mr.setClipChildren(false); mr.setClipToPadding(false); mr.setPadding(0, dp(1), 0, dp(2));
        uCard.addView(mr, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(4)));
        p.addView(uCard, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(12)));

        // 3. Pintasan, Sakelar Otomatis & Sistem (100% mirror Web Remote!)
        LinearLayout sCard = card();
        sCard.addView(label("Pintasan & Pengaturan TV", 15.5f, Typeface.BOLD, INK));
        sCard.addView(buttonGrid(3, new String[]{
                "Control Center", "Klasemen Bola", "Katalog Film",
                "Jadwal TV", "Cuaca 5 Hari", "Kalender Hub",
                "Jadwal Sholat", "Lirik TV", "Monitor TV",
                "Recent Apps", "Pengingat TV", "Gemini AI",
                "Asisten Google", "Boost RAM", "Speed Test",
                "Popup & Slide", "Info BMKG", "Sleep Timer"
        }, idx -> {
            switch (idx) {
                case 0: http.postKey("CC", (ok, j, m) -> showToast(m, !ok)); break;
                case 1: launch("_sports"); break;
                case 2: launch("_movies"); break;
                case 3: launch("_tvguide"); break;
                case 4: launch("_weather"); break;
                case 5: launch("_calendar"); break;
                case 6: launch("_prayer"); break;
                case 7: launch("_lyrics"); break;
                case 8: launch("_monitor"); break;
                case 9: launch("_recent"); break;
                case 10: openAiInput("reminder"); http.post("/api/focus_tv", "target=reminder", null); break;
                case 11: openAiInput("gemini"); http.post("/api/focus_tv", "target=gemini", null); break;
                case 12: openAiInput("assistant"); break;
                case 13: http.post("/api/boost", "", (ok, j, m) -> showToast(m, !ok)); break;
                case 14: http.postKey("SPEED_TEST", (ok, j, m) -> showToast(m, !ok)); break;
                case 15: http.postKey("POPUP_DURATIONS", (ok, j, m) -> showToast(m, !ok)); break;
                case 16: http.post("/api/bmkg_latest", "", (ok, j, m) -> showToast(m, !ok)); break;
                case 17: launch("_sleeptimer"); break;
            }
        }), lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(8)));

        sCard.addView(sub("Durasi Slide Widget & Pre-Alert Pengingat"), lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(10)));
        LinearLayout slRow1 = new LinearLayout(this);
        slRow1.setOrientation(LinearLayout.HORIZONTAL);
        slMovieBtn = pillBtn("Film: 8d", BG, LINE, INK, 11.5f);
        slMovieBtn.setOnClickListener(v -> { haptic(v); showSlidePicker(0); });
        slMonBtn = pillBtn("Monitor: 9d", BG, LINE, INK, 11.5f);
        slMonBtn.setOnClickListener(v -> { haptic(v); showSlidePicker(1); });
        slRow1.addView(slMovieBtn, new LinearLayout.LayoutParams(0, dp(38), 1f));
        LinearLayout.LayoutParams slmLp = new LinearLayout.LayoutParams(0, dp(38), 1f);
        slmLp.setMarginStart(dp(6));
        slRow1.addView(slMonBtn, slmLp);
        sCard.addView(slRow1, lpTop(dp(38), dp(4)));

        LinearLayout slRow2 = new LinearLayout(this);
        slRow2.setOrientation(LinearLayout.HORIZONTAL);
        slPrayerBtn = pillBtn("Sholat 4-Slide: 15d", BG, LINE, INK, 11.5f);
        slPrayerBtn.setOnClickListener(v -> { haptic(v); showSlidePicker(2); });
        preMinBtn = pillBtn("Pre-Alert: H-5m", BG, LINE, INK, 11.5f);
        preMinBtn.setOnClickListener(v -> { haptic(v); showPreMinPicker(); });
        slRow2.addView(slPrayerBtn, new LinearLayout.LayoutParams(0, dp(38), 1f));
        LinearLayout.LayoutParams pmbLp = new LinearLayout.LayoutParams(0, dp(38), 1f);
        pmbLp.setMarginStart(dp(6));
        slRow2.addView(preMinBtn, pmbLp);
        sCard.addView(slRow2, lpTop(dp(38), dp(6)));

        ambSecBtn = pillBtn("Ambient Musik Now Playing Hub: 60 detik", BG, LINE, INK, 11.5f);
        ambSecBtn.setOnClickListener(v -> { haptic(v); showAmbientSecPicker(); });
        sCard.addView(ambSecBtn, lpTop(dp(38), dp(6)));

        sCard.addView(sub("Sakelar Otomatis"), lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(10)));
        GridLayout tg = new GridLayout(this);
        tg.setColumnCount(2);
        lsBtn = addToggleBtn(tg, 0, "Live Score: —", "/api/livescore_toggle");
        bmkgBtn = addToggleBtn(tg, 1, "BMKG: —", "/api/bmkg_toggle");
        ambBtn = addToggleBtn(tg, 2, "Ambient: —", "/api/ambient_toggle");
        acBtn = addToggleBtn(tg, 3, "AutoClean: —", "/api/autoclean_toggle");
        glassBtn = addToggleBtn(tg, 4, "Glass: —", "/api/glass_mode");
        perfBtn = addToggleBtn(tg, 5, "Performa: —", "/api/perf_mode");
        trimBtn = addToggleBtn(tg, 6, "Trim RAM: —", "/api/auto_trim_toggle");
        motionBtn = addToggleBtn(tg, 7, "Animasi: —", "/api/motion_toggle");
        sCard.addView(tg, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(4)));

        autoKbBtn = pillBtn("", BG, LINE, INK, 12f);
        syncAutoKbBtn();
        autoKbBtn.setOnClickListener(v -> {
            haptic(v);
            autoKbOn = !autoKbOn;
            getSharedPreferences("tvremote_prefs", MODE_PRIVATE).edit().putBoolean("auto_kb_on", autoKbOn).apply();
            syncAutoKbBtn();
            showToast("Auto Keyboard HP: " + (autoKbOn ? "Aktif" : "Mati"), false);
            if (autoKbOn) startInputFocusWatcher();
            else stopInputFocusWatcher();
        });
        sCard.addView(autoKbBtn, lpTop(dp(40), dp(6)));

        hwVolBtn = pillBtn("", BG, LINE, INK, 12f);
        syncHwVolBtn();
        hwVolBtn.setOnClickListener(v -> {
            haptic(v);
            hwVolOn = !hwVolOn;
            getSharedPreferences("tvremote_prefs", MODE_PRIVATE).edit().putBoolean("hw_vol_on", hwVolOn).apply();
            syncHwVolBtn();
            showToast("Tombol Fisik Volume HP: " + (hwVolOn ? "Aktif (Kontrol TV)" : "Mati"), false);
        });
        sCard.addView(hwVolBtn, lpTop(dp(40), dp(6)));

        sCard.addView(sub("Sistem & Tampilan"), lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(10)));
        sCard.addView(buttonGrid(3, new String[]{
                "Menu Home", "Pustaka App", "QR TV",
                "Saluran TV", "Filter Bola", "Lokasi di TV",
                "Tes Skor", "Tes Sholat", "Screensaver",
                "Wi-Fi", "Bluetooth", "Penyimpanan",
                "Setelan TV", "Setelan UI", "Aplikasi Baru"
        }, idx -> {
            switch (idx) {
                case 0: http.postKey("LAUNCHER_MENU", (ok, j, m) -> showToast(m, !ok)); break;
                case 1: http.postKey("APP_LIBRARY", (ok, j, m) -> showToast(m, !ok)); break;
                case 2: http.postKey("QR_DIALOG", (ok, j, m) -> showToast(m, !ok)); break;
                case 3: http.postKey("CHANNEL_SOURCES", (ok, j, m) -> showToast(m, !ok)); break;
                case 4: http.postKey("LIVESCORE_FILTER", (ok, j, m) -> showToast(m, !ok)); break;
                case 5: http.postKey("LOCATION_DIALOG", (ok, j, m) -> showToast(m, !ok)); break;
                case 6: http.post("/api/livescore_test", "", (ok, j, m) -> showToast(m, !ok)); break;
                case 7: http.post("/api/prayer_test", "", (ok, j, m) -> showToast(m, !ok)); break;
                case 8: launch("_screensaver"); break;
                case 9: launch("_wifi"); break;
                case 10: launch("_bluetooth"); break;
                case 11: launch("_storage"); break;
                case 12: launch("_settings"); break;
                case 13: launch("_launcher_settings"); break;
                case 14: http.postKey("RECENTS", (ok, j, m) -> showToast(m, !ok)); break;
            }
        }), lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(4)));
        p.addView(sCard, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(12)));

        // 3b. Sumber Channel Beranda (toggle, urutan & jumlah kartu langsung dari HP)
        LinearLayout chCard = card();
        LinearLayout chHead = new LinearLayout(this);
        chHead.setOrientation(LinearLayout.HORIZONTAL);
        chHead.setGravity(Gravity.CENTER_VERTICAL);
        chHead.addView(label("Sumber Channel Beranda", 15.5f, Typeface.BOLD, INK),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        chSrcBadge = label("Sparkle 30 · Lain 20", 11f, Typeface.BOLD, MUTED);
        chHead.addView(chSrcBadge);
        chCard.addView(chHead);
        chCard.addView(sub("Atur aplikasi channel di Beranda TV, urutan tampilan, dan jumlah kartu."),
                lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(4)));

        chCard.addView(sub("Sparkle TV Terbaru (Beranda & Recent)"), lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(8)));
        LinearLayout spRow = new LinearLayout(this);
        spRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < SP_LIMITS.length; i++) {
            final int lim = SP_LIMITS[i];
            TextView b = pillBtn(String.valueOf(lim), BG, LINE, INK, 12.5f);
            b.setOnClickListener(v -> { haptic(v); applyChannelLimit(true, lim); });
            spLimBtns[i] = b;
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, dp(42), 1f);
            if (i > 0) blp.setMarginStart(dp(6));
            spRow.addView(b, blp);
        }
        chCard.addView(spRow, lpTop(dp(42), dp(4)));

        chCard.addView(sub("Channel Aplikasi Lain (Netflix, Vidio, Spotify, Nuvio, dll.)"),
                lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(8)));
        LinearLayout othRow = new LinearLayout(this);
        othRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < OTH_LIMITS.length; i++) {
            final int lim = OTH_LIMITS[i];
            TextView b = pillBtn(String.valueOf(lim), BG, LINE, INK, 12.5f);
            b.setOnClickListener(v -> { haptic(v); applyChannelLimit(false, lim); });
            othLimBtns[i] = b;
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, dp(42), 1f);
            if (i > 0) blp.setMarginStart(dp(6));
            othRow.addView(b, blp);
        }
        chCard.addView(othRow, lpTop(dp(42), dp(4)));
        syncChLimitUi();

        TextView manageChBtn = pillBtn("Kelola Aplikasi & Urutan Channel", AMBER_DIM, AMBER, AMBER, 12.5f);
        manageChBtn.setOnClickListener(v -> { haptic(v); showChannelSourcesDialog(); });
        chCard.addView(manageChBtn, lpTop(dp(44), dp(10)));
        p.addView(chCard, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(12)));

        // 4. Lokasi TV
        LinearLayout lCard = card();
        LinearLayout lh = new LinearLayout(this);
        lh.setOrientation(LinearLayout.HORIZONTAL);
        lh.setGravity(Gravity.CENTER_VERTICAL);
        lh.addView(label("Lokasi TV", 15.5f, Typeface.BOLD, INK),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        locBadge = label("Memuat", 11f, Typeface.BOLD, MUTED);
        lh.addView(locBadge);
        lCard.addView(lh);
        locInfo = sub("Memuat lokasi cuaca, sholat & BMKG...");
        lCard.addView(locInfo, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(4)));
        locAutoBtn = pillBtn("Gunakan Lokasi Otomatis (GPS / STB)", BG, LINE, INK, 12f);
        locAutoBtn.setOnClickListener(v -> http.post("/api/location_auto", "", (ok, j, m) -> { showToast(m, !ok); loadStatus(); }));
        lCard.addView(locAutoBtn, lpTop(dp(42), dp(8)));
        LinearLayout lr = new LinearLayout(this);
        lr.setOrientation(LinearLayout.HORIZONTAL);
        locInput = inputBox("Contoh: Medan, Bandung");
        lr.addView(locInput, new LinearLayout.LayoutParams(0, dp(44), 1f));
        TextView lSave = pillBtn("Simpan", AMBER, AMBER, BG, 12f);
        lSave.setPadding(dp(14), 0, dp(14), 0);
        lSave.setOnClickListener(v -> {
            String c = locInput.getText().toString().trim();
            if (c.isEmpty()) return;
            http.post("/api/location_manual", "city=" + HttpBridge.enc(c), (ok, j, m) -> {
                showToast(m, !ok);
                if (ok) { main.post(() -> locInput.setText("")); loadStatus(); }
            });
        });
        LinearLayout.LayoutParams lslp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        lslp.setMarginStart(dp(6));
        lr.addView(lSave, lslp);
        lr.setClipChildren(false); lr.setClipToPadding(false); lr.setPadding(0, dp(1), 0, dp(2));
        lCard.addView(lr, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(8)));
        p.addView(lCard, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(12)));

        // 4b. Bahasa Launcher & Start on Boot
        LinearLayout sysCard = card();
        LinearLayout sh = new LinearLayout(this);
        sh.setOrientation(LinearLayout.HORIZONTAL);
        sh.setGravity(Gravity.CENTER_VERTICAL);
        sh.addView(label("Bahasa & Start on Boot", 15.5f, Typeface.BOLD, INK),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bootBadge = label("Memuat", 11f, Typeface.BOLD, MUTED);
        sh.addView(bootBadge);
        sysCard.addView(sh);

        sysCard.addView(sub("Bahasa tampilan launcher TV"), lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(8)));
        LinearLayout langRow = new LinearLayout(this);
        langRow.setOrientation(LinearLayout.HORIZONTAL);
        langRow.setGravity(Gravity.CENTER_VERTICAL);
        tvLangLabel = label("Auto", 13f, Typeface.BOLD, INK);
        tvLangLabel.setPadding(dp(12), dp(10), dp(12), dp(10));
        tvLangLabel.setBackground(round(BG, dp(10), LINE, dp(1)));
        langRow.addView(tvLangLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView pickLang = pillBtn("Pilih", AMBER, AMBER, BG, 12f);
        pickLang.setPadding(dp(14), dp(10), dp(14), dp(10));
        pickLang.setOnClickListener(v -> { haptic(v); showLauncherLangDialog(); });
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.setMarginStart(dp(8));
        langRow.addView(pickLang, plp);
        langRow.setClipChildren(false); langRow.setClipToPadding(false); langRow.setPadding(0, dp(1), 0, dp(2));
        sysCard.addView(langRow, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(4)));

        sysCard.addView(sub("Start on Boot (buka saat TV menyala)"), lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(10)));
        LinearLayout bootRow = new LinearLayout(this);
        bootRow.setOrientation(LinearLayout.HORIZONTAL);
        bootRow.setGravity(Gravity.CENTER_VERTICAL);
        bootLabel = label("Memuat...", 13f, Typeface.BOLD, INK);
        bootLabel.setSingleLine(true); bootLabel.setEllipsize(TextUtils.TruncateAt.END);
        bootLabel.setPadding(dp(12), dp(10), dp(12), dp(10));
        bootLabel.setBackground(round(BG, dp(10), LINE, dp(1)));
        bootRow.addView(bootLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView pickBoot = pillBtn("Pilih", AMBER, AMBER, BG, 12f);
        pickBoot.setPadding(dp(14), dp(10), dp(14), dp(10));
        pickBoot.setOnClickListener(v -> { haptic(v); showStartOnBootDialog(); });
        LinearLayout.LayoutParams pblp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pblp.setMarginStart(dp(8));
        bootRow.addView(pickBoot, pblp);
        bootRow.setClipChildren(false); bootRow.setClipToPadding(false); bootRow.setPadding(0, dp(1), 0, dp(2));
        sysCard.addView(bootRow, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(4)));

        bootResetBtn = pillBtn("Ikuti Default Tema (Reset)", BG, LINE, MUTED, 12f);
        bootResetBtn.setOnClickListener(v -> {
            haptic(v);
            http.post("/api/start_on_boot", "reset=1", (ok, j, m) -> { showToast(m, !ok); loadStatus(); });
        });
        sysCard.addView(bootResetBtn, lpTop(dp(42), dp(8)));
        p.addView(sysCard, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(12)));

        // 5. Web Remote Fallback Shortcut (dinamis mengikuti IP STB/TV aktif)
        webBtn = pillBtn("", SURF, LINE, AMBER, 12f);
        syncWebBtn();
        webBtn.setOnClickListener(v -> {
            String url = http.baseUrl();
            if (url.isEmpty()) {
                showPairDialog();
                return;
            }
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
            catch (Throwable ignored) { showToast("Gagal membuka browser", true); }
        });
        p.addView(webBtn, lpTop(dp(46), dp(12)));

        return sv;
    }

    // ---- TAB 3: APLIKASI TERPASANG DI STB (DEDICATED BOTTOM TAB) ----
    private View buildAppsTab() {
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(dp(16), dp(4), dp(16), dp(22));
        sv.addView(p);

        LinearLayout aCard = card();
        LinearLayout ah = new LinearLayout(this);
        ah.setOrientation(LinearLayout.HORIZONTAL);
        ah.setGravity(Gravity.CENTER_VERTICAL);
        ah.addView(label("Aplikasi Terpasang di STB", 15.5f, Typeface.BOLD, INK),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        appCountTv = label("Memuat", 11f, Typeface.BOLD, MUTED);
        ah.addView(appCountTv);
        TextView refApps = pillBtn("Muat Ulang", BG, LINE, INK, 11f);
        refApps.setPadding(dp(10), dp(4), dp(10), dp(4));
        refApps.setOnClickListener(v -> { haptic(v); loadApps(); });
        LinearLayout.LayoutParams ralp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32));
        ralp.setMarginStart(dp(8));
        ah.addView(refApps, ralp);
        aCard.addView(ah);
        aCard.addView(sub("Tap: Buka · ⋮ / Tahan: Info & Uninstall (adaptif)"), lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(3)));
        appSearchInput = inputBox("Cari nama atau paket aplikasi");
        appSearchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { renderApps(); }
            @Override public void afterTextChanged(Editable s) {}
        });
        aCard.addView(appSearchInput, lpTop(dp(44), dp(8)));
        appsGridBox = new LinearLayout(this);
        appsGridBox.setOrientation(LinearLayout.VERTICAL);
        aCard.addView(appsGridBox, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(8)));
        p.addView(aCard);

        return sv;
    }

    private void openAiInput(String mode) {
        voiceTarget = mode;
        selectTab(2);
        final View cardRef = "assistant".equals(mode) ? asCardRef
                : ("reminder".equals(mode) ? remCardRef : gemCardRef);
        final EditText target = "assistant".equals(mode) ? assistInput
                : ("reminder".equals(mode) ? reminderInput : geminiInput);
        if (target != null) {
            target.postDelayed(() -> {
                if (aiScroll != null && cardRef != null) {
                    aiScroll.smoothScrollTo(0, Math.max(0, cardRef.getTop() - dp(8)));
                }
                target.requestFocus();
                try {
                    android.view.inputmethod.InputMethodManager imm =
                            (android.view.inputmethod.InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (imm != null) imm.showSoftInput(target, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
                } catch (Throwable ignored) {}
            }, 100L);
        }
    }

    // ---- Google Assistant & Key Dispatch ----
    private void triggerGoogleAssistant(String query) {
        String q = query == null ? "" : query.trim();
        String body = q.isEmpty()
                ? ("lang=" + HttpBridge.enc(voiceLang))
                : ("q=" + HttpBridge.enc(q) + "&lang=" + HttpBridge.enc(voiceLang));
        http.post("/api/assistant", body, (ok, j, m) -> {
            if (!ok && q.isEmpty() && atv.sendKey(231 /* KEYCODE_VOICE_ASSIST */)) {
                showToast("Asisten Google diaktifkan via Remote TV", false);
                return;
            }
            if (!q.isEmpty() || !ok) showToast(m, !ok);
        });
    }

    private void styleLangBtns() {
        for (TextView b : langBtns) {
            boolean on = voiceLang.equals(b.getTag());
            b.setTextColor(on ? AMBER : MUTED);
            b.setBackground(rippleRect(on ? AMBER_DIM : BG, dp(8), on ? AMBER : LINE, dp(1)));
        }
    }

    private void startPhoneVoiceNow(String target) {
        voiceTarget = target;
        if (listening) {
            stopListening();
        }
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        main.postDelayed(this::startListening, 180L);
    }

    private void sendKey(int keyCode, String strCode) {
        // Control Center ("CC") and Settings ("SETTINGS") are handled directly via CleanYourTV HTTP
        // so Menu & Setelan behave consistently both BEFORE and AFTER Android TV Remote pairing.
        if ("CC".equals(strCode) || "SETTINGS".equals(strCode)) {
            http.postKey(strCode, (ok, j, msg) -> {
                if (!ok && !atv.sendKey(keyCode)) showToast(msg, true);
            });
            return;
        }
        if (atv.sendKey(keyCode)) return;
        http.postKey(strCode, (ok, j, msg) -> { if (!ok) showToast(msg, true); });
    }

    private void launch(String pkg) {
        http.post("/api/launch", "pkg=" + HttpBridge.enc(pkg), (ok, j, m) -> showToast(m, !ok));
    }

    private void openWebUrl() {
        String u = webUrlInput.getText().toString().trim();
        if (u.isEmpty()) { showToast("Masukkan link website dulu", true); return; }
        http.post("/api/open_url", "url=" + HttpBridge.enc(u), (ok, j, m) -> {
            showToast(m, !ok);
            if (ok) main.post(() -> webUrlInput.setText(""));
        });
    }

    private void pasteClipboardUrl() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData cd = cm != null ? cm.getPrimaryClip() : null;
            if (cd != null && cd.getItemCount() > 0 && cd.getItemAt(0).getText() != null) {
                String t = cd.getItemAt(0).getText().toString().trim();
                if (!t.isEmpty()) {
                    webUrlInput.setText(t);
                    openWebUrl();
                    return;
                }
            }
        } catch (Throwable ignored) {}
        showToast("Clipboard kosong", true);
    }

    // ---- File / Wallpaper Picker & Upload ----
    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null) return;
        if (req == REQ_VOICE_INTENT) {
            ArrayList<String> list = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (list != null && !list.isEmpty()) {
                handleSpokenResult(list.get(0));
            }
            return;
        }
        if (req == REQ_MEDIA_PROJ) {
            Intent svc = new Intent(this, PhoneCastService.class);
            svc.setAction(PhoneCastService.ACTION_START);
            svc.putExtra(PhoneCastService.EXTRA_CODE, res);
            svc.putExtra(PhoneCastService.EXTRA_DATA, data);
            svc.putExtra(PhoneCastService.EXTRA_HOST, atv.getHost());
            svc.putExtra(PhoneCastService.EXTRA_QUALITY, castQuality);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc);
            else startService(svc);
            showToast("Memulai Screencast HP → TV (" + ("fast".equals(castQuality) ? "Low · Cepat" : "HD · Tajam") + ")...", false);
            return;
        }
        if (data.getData() == null) return;
        Uri uri = data.getData();
        if (req == REQ_PICK_FILE) {
            uploadUriFile(uri);
        } else if (req == REQ_PICK_WALL) {
            uploadWallpaperUri(uri);
        }
    }

    private void setApkKeepPref(boolean keep) {
        apkKeepOn = keep;
        getSharedPreferences("tvremote_prefs", MODE_PRIVATE).edit().putBoolean("apk_keep_on", keep).apply();
        syncApkKeepBtns();
    }

    private void syncApkKeepBtns() {
        if (apkKeepBtn != null) {
            apkKeepBtn.setBackground(rippleRect(apkKeepOn ? AMBER_DIM : BG, dp(10), apkKeepOn ? AMBER : LINE, dp(1)));
            apkKeepBtn.setTextColor(apkKeepOn ? AMBER : MUTED);
        }
        if (apkNoKeepBtn != null) {
            apkNoKeepBtn.setBackground(rippleRect(!apkKeepOn ? GREEN_DIM : BG, dp(10), !apkKeepOn ? GREEN : LINE, dp(1)));
            apkNoKeepBtn.setTextColor(!apkKeepOn ? GREEN : MUTED);
        }
    }

    private void showSlidePicker(int kind) {
        final int[] vals = {0, 5, 8, 9, 10, 12, 15, 20, 30, 45, 60};
        String[] labels = new String[vals.length];
        for (int i = 0; i < vals.length; i++) labels[i] = vals[i] <= 0 ? "Manual (Off)" : (vals[i] + " detik");
        String title = kind == 0 ? "Durasi Slide Widget Film"
                : (kind == 1 ? "Durasi Slide Widget Monitor TV"
                : "Durasi Slide Widget Sholat (4 Slide)");
        String param = kind == 0 ? "movie=" : (kind == 1 ? "monitor=" : "prayer=");
        new AlertDialog.Builder(this, DLG_THEME)
                .setTitle(title)
                .setItems(labels, (d, which) -> {
                    int v = vals[which];
                    http.post("/api/widget_slides", param + v, (ok, j, m) -> { showToast(m, !ok); loadStatus(); });
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    private void showPreMinPicker() {
        final int[] vals = {0, 1, 2, 3, 5, 10, 15, 20, 30, 45, 60};
        String[] labels = new String[vals.length];
        for (int i = 0; i < vals.length; i++) {
            labels[i] = vals[i] <= 0 ? "Off (Tepat saat tayang)" : (vals[i] + " menit sebelum acara");
        }
        new AlertDialog.Builder(this, DLG_THEME)
                .setTitle("Pre-Alert Pengingat TV")
                .setItems(labels, (d, which) -> {
                    http.post("/api/reminder_pre_min", "min=" + vals[which],
                            (ok, j, m) -> { showToast(m, !ok); loadStatus(); });
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    private void uploadUriFile(Uri uri) {
        String name = queryFileName(uri);
        boolean isApk = name != null && name.toLowerCase(Locale.ROOT).endsWith(".apk");
        if (isApk) {
            new AlertDialog.Builder(this, DLG_THEME)
                    .setTitle("Opsi Instal APK: " + name)
                    .setMessage("Pilih apakah file APK tetap disimpan di penyimpanan STB atau langsung diinstal lalu otomatis dihapus:")
                    .setPositiveButton("Simpan di STB + Instal", (d, w) -> {
                        setApkKeepPref(true);
                        performUploadUriFile(uri, name, true);
                    })
                    .setNeutralButton("Instal Tanpa Simpan", (d, w) -> {
                        setApkKeepPref(false);
                        performUploadUriFile(uri, name, false);
                    })
                    .setNegativeButton("Batal", null)
                    .show();
            return;
        }
        performUploadUriFile(uri, name, true);
    }

    private void performUploadUriFile(Uri uri, String name, boolean keepApk) {
        new Thread(() -> {
            try {
                byte[] bytes = readUriBytes(uri, 40 * 1024 * 1024);
                if (bytes == null || bytes.length == 0) {
                    showToast("File kosong atau terlalu besar (maks 40 MB)", true);
                    return;
                }
                boolean isApk = name != null && name.toLowerCase(Locale.ROOT).endsWith(".apk");
                main.post(() -> {
                    uploadProg.setVisibility(View.VISIBLE);
                    uploadStat.setVisibility(View.VISIBLE);
                    uploadProg.setProgress(2);
                    uploadStat.setText("Mengirim " + name + "...");
                });
                String ep = "/api/upload?name=" + HttpBridge.enc(name) + (isApk ? ("&keep=" + (keepApk ? "1" : "0")) : "");
                http.uploadBytes(ep, bytes,
                        "application/octet-stream",
                        pct -> main.post(() -> {
                            uploadProg.setProgress(pct);
                            uploadStat.setText("Mengirim " + name + " (" + pct + "%)");
                        }),
                        (ok, j, msg) -> main.post(() -> {
                            showToast(msg, !ok);
                            uploadProg.setVisibility(View.GONE);
                            uploadStat.setVisibility(View.GONE);
                            loadFiles();
                        }));
            } catch (Throwable t) {
                showToast("Gagal membaca file", true);
            }
        }).start();
    }

    private void uploadWallpaperUri(Uri uri) {
        new Thread(() -> {
            try {
                String nm = queryFileName(uri);
                String low = nm.toLowerCase(Locale.ROOT);
                String mime = getContentResolver().getType(uri);
                boolean isRaw = low.endsWith(".gif") || low.endsWith(".mp4") || low.endsWith(".webm")
                        || low.endsWith(".mkv") || low.endsWith(".m4v")
                        || (mime != null && (mime.startsWith("video/") || "image/gif".equals(mime)));
                if (isRaw) {
                    byte[] raw = readUriBytes(uri, 40 * 1024 * 1024);
                    if (raw == null) { showToast("File terlalu besar (maks 40 MB)", true); return; }
                    main.post(() -> {
                        uploadProg.setVisibility(View.VISIBLE);
                        uploadStat.setVisibility(View.VISIBLE);
                        uploadProg.setProgress(5);
                        uploadStat.setText("Memasang wallpaper " + nm + "...");
                    });
                    http.uploadBytes("/api/wallpaper?name=" + HttpBridge.enc(nm), raw,
                            mime != null ? mime : "application/octet-stream",
                            pct -> main.post(() -> uploadProg.setProgress(pct)),
                            (ok, j, msg) -> main.post(() -> {
                                showToast(msg, !ok);
                                uploadProg.setVisibility(View.GONE);
                                uploadStat.setVisibility(View.GONE);
                                loadStatus();
                            }));
                    return;
                }
                byte[] raw = readUriBytes(uri, 16 * 1024 * 1024);
                if (raw == null) { showToast("Gagal membaca gambar", true); return; }
                Bitmap bmp = BitmapFactory.decodeByteArray(raw, 0, raw.length);
                if (bmp == null) { showToast("Format gambar tidak didukung", true); return; }
                float sc = Math.min(1f, Math.min(1920f / bmp.getWidth(), 1080f / bmp.getHeight()));
                Bitmap scaled = sc < 0.99f
                        ? Bitmap.createScaledBitmap(bmp, Math.round(bmp.getWidth() * sc), Math.round(bmp.getHeight() * sc), true)
                        : bmp;
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                scaled.compress(Bitmap.CompressFormat.JPEG, 86, bos);
                byte[] jpg = bos.toByteArray();
                main.post(() -> {
                    uploadProg.setVisibility(View.VISIBLE);
                    uploadStat.setVisibility(View.VISIBLE);
                    uploadProg.setProgress(5);
                    uploadStat.setText("Memasang wallpaper TV...");
                });
                http.uploadBytes("/api/wallpaper?name=wallpaper.jpg", jpg, "image/jpeg",
                        pct -> main.post(() -> uploadProg.setProgress(pct)),
                        (ok, j, msg) -> main.post(() -> {
                            showToast(msg, !ok);
                            uploadProg.setVisibility(View.GONE);
                            uploadStat.setVisibility(View.GONE);
                            loadStatus();
                        }));
            } catch (Throwable t) {
                showToast("Gagal memproses wallpaper", true);
            }
        }).start();
    }

    private String queryFileName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null && !n.trim().isEmpty()) return n.trim();
            }
        } catch (Throwable ignored) {}
        return "file_tv";
    }

    private byte[] readUriBytes(Uri uri, int maxBytes) throws Exception {
        try (InputStream is = getContentResolver().openInputStream(uri);
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            if (is == null) return null;
            byte[] buf = new byte[16 * 1024];
            int n, total = 0;
            while ((n = is.read(buf)) >= 0) {
                total += n;
                if (total > maxBytes) return null;
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        }
    }

    // ---- Sync Status, Files, Apps ----
    private void syncWebBtn() {
        if (webBtn == null) return;
        String h = atv != null ? atv.getHost() : "";
        if (h == null || h.trim().isEmpty()) {
            webBtn.setText("Buka Web Remote di Browser (Cari IP TV...)");
        } else {
            webBtn.setText("Buka Web Remote di Browser (" + h.trim() + ":8765)");
        }
    }

    private void loadStatus() {
        if (http.baseUrl().isEmpty()) {
            httpOnline = false;
            main.post(() -> {
                refreshStatusBadge();
                if (ramChip != null) { ramChip.setText("Mencari TV"); ramChip.setTextColor(MUTED); }
                triggerSilentAutoDiscover();
            });
            return;
        }
        http.get("/api/status", (ok, j, msg) -> {
            httpOnline = ok;
            main.post(() -> {
                refreshStatusBadge();
                if (!ok || j == null) {
                    ramChip.setText("Offline");
                    ramChip.setTextColor(MUTED);
                    triggerSilentAutoDiscover();
                    return;
                }
                String tvIp = j.optString("ip", "").trim();
                if (!tvIp.isEmpty() && !tvIp.equals(atv.getHost())) {
                    atv.setHost(tvIp);
                    http.setHost(tvIp);
                }
                syncWebBtn();
                ramChip.setText("RAM " + j.optInt("availRamMb", 0) + " MB");
                ramChip.setTextColor(GREEN);
                setToggle(lsBtn, "Live Score", j.optBoolean("liveScore"));
                setToggle(bmkgBtn, "BMKG", j.optBoolean("bmkg"));
                curAmbSec = j.optInt("ambientMusicSec", curAmbSec);
                String ambTag = (j.optBoolean("ambientMusic") && curAmbSec > 0)
                        ? ("Ambient (" + fmtShortSec(curAmbSec) + ")") : "Ambient";
                setToggle(ambBtn, ambTag, j.optBoolean("ambientMusic"));
                setToggle(acBtn, "AutoClean", j.optBoolean("weeklyClean"));
                if (glassBtn != null) {
                    boolean dg = j.optBoolean("darkGlass", false);
                    String gl = j.optString("glassLabel", dg ? "Dark Glass" : "Light Glass");
                    glassBtn.setText("Glass: " + gl);
                    glassBtn.setBackground(rippleRect(dg ? BLUE_DIM : BG, dp(10), dg ? BLUE : LINE, dp(1)));
                    glassBtn.setTextColor(dg ? BLUE : INK);
                }
                if (perfBtn != null) {
                    boolean pl = j.optBoolean("perfLite", false);
                    String pLbl = j.optString("perfLabel", pl ? "Lite (Ringan)" : "Regular");
                    perfBtn.setText("Performa: " + pLbl);
                    perfBtn.setBackground(rippleRect(pl ? GREEN_DIM : BG, dp(10), pl ? GREEN : LINE, dp(1)));
                    perfBtn.setTextColor(pl ? GREEN : INK);
                }
                setToggle(trimBtn, "Trim RAM", j.optBoolean("autoTrimRam", false));
                setToggle(motionBtn, "Animasi", j.optBoolean("motionAnim", true));
                boolean hasWp = j.optBoolean("hasWallpaper");
                wpAutoOn = j.optBoolean("wpAuto");
                wpIntervalMin = j.optInt("wpInterval", 30);
                String scsv = j.optString("wpSources", "");
                if (!scsv.isEmpty()) wpSourcesCsv = scsv;
                if (wpSrcBtn != null) {
                    int cnt = 0;
                    for (String p : wpSourcesCsv.split(",")) if (!p.trim().isEmpty()) cnt++;
                    wpSrcBtn.setText("Sumber Wallpaper Online: " + cnt + "/" + WP_SOURCES.length + " aktif");
                }
                if (wpAutoBtn != null) setToggle(wpAutoBtn, "Auto Wallpaper", wpAutoOn);
                if (wpIvLabel != null) wpIvLabel.setText("Interval: " + wpIvText(wpIntervalMin));
                wpResetBtn.setText(hasWp ? "Reset" : "Default");
                wpResetBtn.setEnabled(hasWp);

                boolean locAuto = j.optBoolean("locAuto");
                String locCity = j.optString("locCity", "—");
                String locMode = j.optString("locMode", "");
                locBadge.setText(locAuto ? "Otomatis" : "Manual");
                locBadge.setTextColor(locAuto ? GREEN : AMBER);
                locInfo.setText(locCity + (locMode.isEmpty() ? "" : " (" + locMode + ")"));
                locAutoBtn.setBackground(rippleRect(locAuto ? GREEN_DIM : BG, dp(10), locAuto ? GREEN : LINE, dp(1)));
                locAutoBtn.setTextColor(locAuto ? GREEN : INK);

                currentLauncherLang = j.optString("launcherLang", "");
                if (tvLangLabel != null) {
                    tvLangLabel.setText(j.optString("launcherLangLabel", "Auto"));
                }
                currentBootPkg = j.optString("bootPkg", "");
                String bLbl = j.optString("bootLabel", "Mati (Tetap di Beranda)");
                boolean bOv = j.optBoolean("bootOverride", false);
                if (bootLabel != null) bootLabel.setText(bLbl);
                if (bootBadge != null) {
                    bootBadge.setText(bOv ? "Manual" : "Tema");
                    bootBadge.setTextColor(bOv ? AMBER : GREEN);
                }
                if (bootResetBtn != null) {
                    bootResetBtn.setEnabled(bOv);
                    bootResetBtn.setText(bOv ? "Ikuti Default Tema (Reset)" : "Mengikuti Default Tema");
                }
                curSlideMovie = j.optInt("slideMovieSec", curSlideMovie);
                curSlideMon = j.optInt("slideMonitorSec", curSlideMon);
                curSlidePrayer = j.optInt("slidePrayerSec", curSlidePrayer);
                curPreMin = j.optInt("preReminderMin", curPreMin);
                if (slMovieBtn != null) slMovieBtn.setText("Film: " + (curSlideMovie <= 0 ? "Manual" : curSlideMovie + "d"));
                if (slMonBtn != null) slMonBtn.setText("Monitor: " + (curSlideMon <= 0 ? "Manual" : curSlideMon + "d"));
                if (slPrayerBtn != null) slPrayerBtn.setText("Sholat: " + (curSlidePrayer <= 0 ? "Manual" : curSlidePrayer + "d"));
                if (preMinBtn != null) preMinBtn.setText("Pre-Alert: " + (curPreMin <= 0 ? "Off" : ("H-" + curPreMin + "m")));
                if (ambSecBtn != null) {
                    String aLbl = j.optString("ambientMusicLabel", fmtLongSec(curAmbSec));
                    ambSecBtn.setText("Ambient Musik Now Playing Hub: " + aLbl);
                }
                if (j.has("sparkleRecentLimit")) curSparkleLimit = j.optInt("sparkleRecentLimit", curSparkleLimit);
                if (j.has("otherChannelLimit")) curOtherLimit = j.optInt("otherChannelLimit", curOtherLimit);
                syncChLimitUi();
                syncNowPlayingCard(j);
                syncLiveTvBar(j);

                // Reminders list
                remListBox.removeAllViews();
                JSONArray rems = j.optJSONArray("reminders");
                if (rems == null || rems.length() == 0) {
                    remListBox.addView(label("Belum ada pengingat tayangan aktif.", 12f, Typeface.NORMAL, MUTED));
                } else {
                    for (int i = 0; i < rems.length(); i++) {
                        JSONObject r = rems.optJSONObject(i);
                        if (r == null) continue;
                        final int id = r.optInt("id");
                        LinearLayout row = new LinearLayout(this);
                        row.setOrientation(LinearLayout.HORIZONTAL);
                        row.setGravity(Gravity.CENTER_VERTICAL);
                        row.setPadding(dp(10), dp(8), dp(10), dp(8));
                        row.setBackground(round(BG, dp(10), LINE, dp(1)));
                        LinearLayout info = new LinearLayout(this);
                        info.setOrientation(LinearLayout.VERTICAL);
                        info.addView(label(r.optString("time") + " · " + r.optString("title"), 12.5f, Typeface.BOLD, INK));
                        String meta = r.optString("day") + (r.optString("channel").isEmpty() ? "" : " · " + r.optString("channel"));
                        info.addView(label(meta, 11f, Typeface.NORMAL, MUTED));
                        row.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                        TextView del = pillBtn("Hapus", SURF2, 0x66EF4444, RED, 11f);
                        del.setPadding(dp(10), dp(6), dp(10), dp(6));
                        del.setOnClickListener(v -> http.post("/api/reminder_del", "id=" + id, (ok2, j2, m2) -> { showToast(m2, !ok2); loadStatus(); }));
                        row.addView(del);
                        remListBox.addView(row, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(6)));
                    }
                }
            });
        });
    }

    private String wpIvText(int min) {
        for (int i = 0; i < WP_INTERVALS.length; i++) if (WP_INTERVALS[i] == min) return WP_INTERVAL_LABELS[i];
        return min + " Menit";
    }

    private void showWpSourcesDialog() {
        String[] labels = new String[WP_SOURCES.length];
        boolean[] checked = new boolean[WP_SOURCES.length];
        String padded = "," + wpSourcesCsv + ",";
        for (int i = 0; i < WP_SOURCES.length; i++) {
            labels[i] = WP_SOURCES[i][1];
            checked[i] = padded.contains("," + WP_SOURCES[i][0] + ",");
        }
        new AlertDialog.Builder(this, DLG_THEME)
                .setTitle("Pilih Sumber Wallpaper Online")
                .setMultiChoiceItems(labels, checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton("Simpan", (d, w) -> {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < WP_SOURCES.length; i++) {
                        if (checked[i]) {
                            if (sb.length() > 0) sb.append(',');
                            sb.append(WP_SOURCES[i][0]);
                        }
                    }
                    String csv = sb.length() == 0 ? "bing" : sb.toString();
                    http.post("/api/wallpaper_sources", "sources=" + HttpBridge.enc(csv), (ok, j, m) -> {
                        showToast(m, !ok);
                        loadStatus();
                    });
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    private void showWpIntervalDialog() {
        int checked = 2;
        for (int i = 0; i < WP_INTERVALS.length; i++) if (WP_INTERVALS[i] == wpIntervalMin) checked = i;
        new AlertDialog.Builder(this, DLG_THEME)
                .setTitle("Interval Ganti Wallpaper Otomatis")
                .setSingleChoiceItems(WP_INTERVAL_LABELS, checked, (d, which) -> {
                    d.dismiss();
                    int chosen = WP_INTERVALS[which];
                    http.post("/api/wallpaper_auto", "interval=" + chosen + "&enabled=1", (ok, j, m) -> {
                        showToast(m, !ok);
                        loadStatus();
                    });
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    private void showLauncherLangDialog() {
        String[] labels = new String[LAUNCHER_LANGS.length];
        int checked = 0;
        for (int i = 0; i < LAUNCHER_LANGS.length; i++) {
            labels[i] = LAUNCHER_LANGS[i][1];
            if (LAUNCHER_LANGS[i][0].equalsIgnoreCase(currentLauncherLang)) checked = i;
        }
        new AlertDialog.Builder(this, DLG_THEME)
                .setTitle("Pilih Bahasa Launcher TV")
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    dialog.dismiss();
                    String tag = LAUNCHER_LANGS[which][0];
                    http.post("/api/launcher_lang", "lang=" + HttpBridge.enc(tag), (ok, j, m) -> {
                        showToast(m, !ok);
                        loadStatus();
                    });
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    private void showStartOnBootDialog() {
        if (!appsLoaded || allApps.isEmpty()) {
            loadApps();
            showToast("Memuat daftar aplikasi TV...", false);
            return;
        }
        String[] labels = new String[allApps.size() + 1];
        labels[0] = "Mati (Tetap di Beranda)";
        int checked = 0;
        for (int i = 0; i < allApps.size(); i++) {
            JSONObject a = allApps.get(i);
            labels[i + 1] = a.optString("name", a.optString("pkg"));
            if (a.optString("pkg").equals(currentBootPkg)) checked = i + 1;
        }
        new AlertDialog.Builder(this, DLG_THEME)
                .setTitle("Start on Boot (Buka Saat TV Nyala)")
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    dialog.dismiss();
                    String pkg = which == 0 ? "" : allApps.get(which - 1).optString("pkg");
                    http.post("/api/start_on_boot", "pkg=" + HttpBridge.enc(pkg), (ok, j, m) -> {
                        showToast(m, !ok);
                        loadStatus();
                    });
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    private void loadFiles() {
        http.get("/api/files", (ok, j, msg) -> main.post(() -> {
            filesBox.removeAllViews();
            JSONArray arr = j != null ? j.optJSONArray("files") : null;
            if (!ok || arr == null || arr.length() == 0) {
                filesBox.addView(label(ok ? "Belum ada file tersimpan di TV." : "Gagal membaca daftar file TV.", 12f, Typeface.NORMAL, ok ? MUTED : RED));
                return;
            }
            for (int i = 0; i < Math.min(12, arr.length()); i++) {
                JSONObject f = arr.optJSONObject(i);
                if (f == null) continue;
                final String nm = f.optString("name");
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(10), dp(8), dp(10), dp(8));
                row.setBackground(round(BG, dp(10), LINE, dp(1)));
                LinearLayout info = new LinearLayout(this);
                info.setOrientation(LinearLayout.VERTICAL);
                TextView nt = label(nm, 12.5f, Typeface.BOLD, INK);
                nt.setSingleLine(true); nt.setEllipsize(TextUtils.TruncateAt.END);
                info.addView(nt);
                info.addView(label(f.optString("size"), 11f, Typeface.NORMAL, MUTED));
                row.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                TextView openB = pillBtn("Buka", SURF2, LINE, INK, 11f);
                openB.setPadding(dp(10), dp(6), dp(10), dp(6));
                openB.setOnClickListener(v -> http.post("/api/file_open", "name=" + HttpBridge.enc(nm), (ok2, j2, m2) -> showToast(m2, !ok2)));
                row.addView(openB);
                TextView delB = pillBtn("Hapus", SURF2, 0x66EF4444, RED, 11f);
                delB.setPadding(dp(10), dp(6), dp(10), dp(6));
                delB.setOnClickListener(v -> http.post("/api/file_del", "name=" + HttpBridge.enc(nm), (ok2, j2, m2) -> { showToast(m2, !ok2); loadFiles(); }));
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                dlp.setMarginStart(dp(6));
                row.addView(delB, dlp);
                filesBox.addView(row, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(6)));
            }
        }));
    }

    private void loadApps() {
        http.get("/api/apps", (ok, j, msg) -> {
            JSONArray arr = j != null ? j.optJSONArray("apps") : null;
            if (!ok || arr == null) {
                main.post(() -> appCountTv.setText("Gagal"));
                return;
            }
            allApps.clear();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject a = arr.optJSONObject(i);
                if (a != null) allApps.add(a);
            }
            appsLoaded = true;
            main.post(this::renderApps);
        });
    }

    private void renderApps() {
        if (appsGridBox == null) return;
        appsGridBox.removeAllViews();
        String q = appSearchInput != null ? appSearchInput.getText().toString().trim().toLowerCase(Locale.ROOT) : "";
        List<JSONObject> filtered = new ArrayList<>();
        for (JSONObject a : allApps) {
            String nm = a.optString("name", "");
            String pk = a.optString("pkg", "");
            if (q.isEmpty() || nm.toLowerCase(Locale.ROOT).contains(q) || pk.toLowerCase(Locale.ROOT).contains(q)) {
                filtered.add(a);
            }
        }
        appCountTv.setText(filtered.size() + " app");
        for (int i = 0; i < filtered.size(); i += 2) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 2; c++) {
                if (i + c < filtered.size()) {
                    JSONObject a = filtered.get(i + c);
                    final String pkg = a.optString("pkg");
                    final String appName = a.optString("name", pkg);
                    final boolean canUn = a.optBoolean("canUninstall", false);
                    final boolean updSys = a.optBoolean("updatedSystem", false);
                    LinearLayout item = new LinearLayout(this);
                    item.setOrientation(LinearLayout.HORIZONTAL);
                    item.setGravity(Gravity.CENTER_VERTICAL);
                    item.setPadding(dp(8), dp(6), dp(4), dp(6));
                    item.setBackground(rippleRect(BG, dp(10), LINE, dp(1)));
                    ImageView iv = new ImageView(this);
                    iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(26), dp(26));
                    ilp.setMarginEnd(dp(8));
                    item.addView(iv, ilp);
                    http.fetchIcon(pkg, bmp -> main.post(() -> iv.setImageBitmap(bmp)));
                    TextView nm = label(appName, 12f, Typeface.BOLD, INK);
                    nm.setSingleLine(true); nm.setEllipsize(TextUtils.TruncateAt.END);
                    item.addView(nm, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    TextView more = label("⋮", 15f, Typeface.BOLD, MUTED);
                    more.setGravity(Gravity.CENTER);
                    more.setOnClickListener(v -> { haptic(v); showAppActionsDialog(pkg, appName, canUn, updSys); });
                    item.addView(more, new LinearLayout.LayoutParams(dp(28), dp(36)));
                    item.setOnClickListener(v -> { haptic(v); launch(pkg); });
                    item.setOnLongClickListener(v -> { haptic(v); showAppActionsDialog(pkg, appName, canUn, updSys); return true; });
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(46), 1f);
                    if (c == 1) lp.setMarginStart(dp(6));
                    row.addView(item, lp);
                } else {
                    LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, dp(46), 1f);
                    sp.setMarginStart(dp(6));
                    row.addView(new View(this), sp);
                }
            }
            appsGridBox.addView(row, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(6)));
        }
    }

    private void showAppActionsDialog(String pkg, String appName, boolean canUninstall, boolean updatedSystem) {
        List<String> opts = new ArrayList<>();
        opts.add("Buka Aplikasi di TV");
        opts.add("Info Aplikasi (Setelan TV)");
        if (canUninstall) {
            opts.add(updatedSystem ? "Hapus Pembaruan" : "Uninstall Aplikasi");
        }
        new AlertDialog.Builder(this, DLG_THEME)
                .setTitle(appName)
                .setItems(opts.toArray(new String[0]), (d, which) -> {
                    if (which == 0) {
                        launch(pkg);
                    } else if (which == 1) {
                        http.post("/api/app_info", "pkg=" + HttpBridge.enc(pkg), (ok, j, m) -> showToast(m, !ok));
                    } else if (which == 2 && canUninstall) {
                        String q = (updatedSystem ? "Hapus pembaruan \"" : "Uninstall \"") + appName
                                + "\" di TV?\n\nDialog konfirmasi sistem akan terbuka di layar TV.";
                        new AlertDialog.Builder(this, DLG_THEME)
                                .setTitle(updatedSystem ? "Hapus Pembaruan" : "Uninstall Aplikasi")
                                .setMessage(q)
                                .setPositiveButton(updatedSystem ? "Hapus Pembaruan" : "Uninstall", (d2, w2) -> {
                                    http.post("/api/app_uninstall", "pkg=" + HttpBridge.enc(pkg), (ok, j, m) -> {
                                        showToast(m, !ok);
                                        if (ok) main.postDelayed(this::loadApps, 4500L);
                                    });
                                })
                                .setNegativeButton("Batal", null)
                                .show();
                    }
                })
                .setNegativeButton("Tutup", null)
                .show();
    }

    private void syncAutoKbBtn() {
        if (autoKbBtn == null) return;
        autoKbBtn.setText("Auto Keyboard HP (Search TV): " + (autoKbOn ? "Aktif" : "Mati"));
        autoKbBtn.setBackground(rippleRect(autoKbOn ? GREEN_DIM : BG, dp(10), autoKbOn ? GREEN : LINE, dp(1)));
        autoKbBtn.setTextColor(autoKbOn ? GREEN : MUTED);
    }

    private void syncHwVolBtn() {
        if (hwVolBtn == null) return;
        hwVolBtn.setText("Tombol Fisik Volume HP → TV: " + (hwVolOn ? "Aktif" : "Mati"));
        hwVolBtn.setBackground(rippleRect(hwVolOn ? GREEN_DIM : BG, dp(10), hwVolOn ? GREEN : LINE, dp(1)));
        hwVolBtn.setTextColor(hwVolOn ? GREEN : MUTED);
    }

    private void syncCastBanner() {
        if (castStopBanner != null) {
            boolean on = PhoneCastService.isCasting();
            if (on) {
                String q = "fast".equals(PhoneCastService.getActiveQuality()) ? "Low · Cepat" : "HD · Tajam";
                castStopBanner.setText("● Screencast HP → TV (" + q + ") · Ketuk Hentikan");
            }
            castStopBanner.setVisibility(on ? View.VISIBLE : View.GONE);
        }
    }

    private void setCastQuality(String q) {
        castQuality = "fast".equalsIgnoreCase(q) ? "fast" : "hd";
        getSharedPreferences("tvremote_prefs", MODE_PRIVATE).edit().putString("cast_quality", castQuality).apply();
        syncCastQualityBtns();
        showToast("Kualitas Cast HP → TV: " + ("fast".equals(castQuality) ? "Low · Cepat" : "HD · Tajam"), false);
    }

    private void syncCastQualityBtns() {
        boolean isFast = "fast".equals(castQuality);
        if (castQualFastBtn != null) {
            castQualFastBtn.setBackground(rippleRect(isFast ? AMBER_DIM : BG, dp(10), isFast ? AMBER : LINE, dp(1)));
            castQualFastBtn.setTextColor(isFast ? AMBER : MUTED);
        }
        if (castQualHdBtn != null) {
            castQualHdBtn.setBackground(rippleRect(!isFast ? BLUE_DIM : BG, dp(10), !isFast ? BLUE : LINE, dp(1)));
            castQualHdBtn.setTextColor(!isFast ? BLUE : MUTED);
        }
    }

    private String fmtShortSec(int sec) {
        if (sec <= 0) return "Off";
        if (sec >= 60 && sec % 60 == 0) return (sec / 60) + "m";
        return sec + "d";
    }

    private String fmtLongSec(int sec) {
        if (sec <= 0) return "Mati";
        if (sec >= 60 && sec % 60 == 0) return (sec / 60) + " menit";
        return sec + " detik";
    }

    private void showAmbientSecPicker() {
        final int[] vals = {0, 15, 30, 45, 60, 90, 120, 180, 300, 600};
        String[] labels = new String[vals.length];
        for (int i = 0; i < vals.length; i++) {
            labels[i] = vals[i] <= 0 ? "Mati (Off)" : (fmtLongSec(vals[i]) + " idle saat musik diputar");
        }
        new AlertDialog.Builder(this, DLG_THEME)
                .setTitle("Durasi Ambient Musik Now Playing Hub")
                .setItems(labels, (d, which) -> {
                    http.post("/api/ambient_sec", "sec=" + vals[which],
                            (ok, j, m) -> { showToast(m, !ok); loadStatus(); });
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    private void setSsSaveMode(String mode) {
        ssSaveMode = ("both".equals(mode) || "stb".equals(mode)) ? mode : "hp";
        getSharedPreferences("tvremote_prefs", MODE_PRIVATE).edit().putString("ss_save_mode", ssSaveMode).apply();
        syncSsModeBtns();
        String lbl = "both".equals(ssSaveMode) ? "HP + STB" : ("stb".equals(ssSaveMode) ? "STB Saja" : "HP Saja");
        showToast("Simpan Screenshot: " + lbl, false);
    }

    private void syncSsModeBtns() {
        styleSsModeBtn(ssOptHpBtn, "hp".equals(ssSaveMode));
        styleSsModeBtn(ssOptBothBtn, "both".equals(ssSaveMode));
        styleSsModeBtn(ssOptStbBtn, "stb".equals(ssSaveMode));
        if (ssModeBadge != null) {
            ssModeBadge.setText("Simpan: " + ("both".equals(ssSaveMode) ? "HP + STB"
                    : ("stb".equals(ssSaveMode) ? "STB Saja" : "HP")));
        }
    }

    private void styleSsModeBtn(TextView b, boolean on) {
        if (b == null) return;
        b.setBackground(rippleRect(on ? AMBER_DIM : BG, dp(10), on ? AMBER : LINE, dp(1)));
        b.setTextColor(on ? AMBER : MUTED);
    }

    private void showScreenshotModeDialog() {
        String[] opts = {"Simpan ke HP Saja", "Simpan Barengan di HP + STB", "Simpan di STB Saja"};
        String[] vals = {"hp", "both", "stb"};
        int checked = "both".equals(ssSaveMode) ? 1 : ("stb".equals(ssSaveMode) ? 2 : 0);
        new AlertDialog.Builder(this, DLG_THEME)
                .setTitle("Opsi Simpan Screenshot TV")
                .setSingleChoiceItems(opts, checked, (d, which) -> {
                    d.dismiss();
                    setSsSaveMode(vals[which]);
                })
                .setPositiveButton("Ambil Sekarang", (d, w) -> takeTvScreenshot())
                .setNegativeButton("Batal", null)
                .show();
    }

    private void takeTvScreenshot() {
        showToast("Mengambil screenshot layar TV...", false);
        http.downloadBinary("/api/screenshot?save=" + HttpBridge.enc(ssSaveMode), (ok, bytes, ct, hdrs, msg) -> {
            if (!ok) {
                showToast(msg, true);
                return;
            }
            if (ct != null && ct.toLowerCase(Locale.ROOT).contains("image/png") && bytes != null && bytes.length > 64) {
                String fn = hdrs.get("x-file-name");
                if (fn == null || fn.isEmpty()) fn = "CleanYourTV_" + System.currentTimeMillis() + ".png";
                boolean savedStb = "1".equals(hdrs.get("x-saved-stb"));
                boolean savedHp = TvMirrorActivity.savePngToPhone(this, bytes, fn);
                if (savedHp) {
                    showToast(savedStb ? "Screenshot tersimpan di HP & STB!" : "Screenshot tersimpan di Galeri HP (" + fn + ")", false);
                } else {
                    showToast("Gagal menyimpan screenshot ke Galeri HP", true);
                }
            } else {
                showToast(msg, false);
            }
        });
    }

    private void showScreencastDialog() {
        boolean isCasting = PhoneCastService.isCasting();
        String[] opts = isCasting
                ? new String[]{
                        "Screencast TV → HP + Kontrol Sentuh (Cepat & Responsif)",
                        "Hentikan Cast HP → TV (Sedang Aktif)"
                }
                : new String[]{
                        "Screencast TV → HP + Kontrol Sentuh (Cepat & Responsif)",
                        "Cast HP → TV · HD (Tajam 1440p)",
                        "Cast HP → TV · Low (Cepat & Ringan)"
                };
        new AlertDialog.Builder(this, DLG_THEME)
                .setTitle("Screencast 2 Arah")
                .setItems(opts, (d, which) -> {
                    if (which == 0) {
                        openTvMirror();
                    } else if (isCasting) {
                        stopPhoneCast();
                    } else if (which == 1) {
                        setCastQuality("hd");
                        togglePhoneToTvCast();
                    } else {
                        setCastQuality("fast");
                        togglePhoneToTvCast();
                    }
                })
                .setNegativeButton("Tutup", null)
                .show();
    }

    private void openTvMirror() {
        Intent i = new Intent(this, TvMirrorActivity.class);
        i.putExtra(TvMirrorActivity.EXTRA_HOST, atv.getHost());
        i.putExtra(TvMirrorActivity.EXTRA_HW_VOL, hwVolOn);
        i.putExtra(TvMirrorActivity.EXTRA_SS_MODE, ssSaveMode);
        startActivity(i);
    }

    private void togglePhoneToTvCast() {
        if (PhoneCastService.isCasting()) {
            stopPhoneCast();
            return;
        }
        try {
            android.media.projection.MediaProjectionManager mpm =
                    (android.media.projection.MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            if (mpm == null) {
                showToast("MediaProjection tidak didukung di HP ini", true);
                return;
            }
            startActivityForResult(mpm.createScreenCaptureIntent(), REQ_MEDIA_PROJ);
        } catch (Throwable t) {
            showToast("Gagal meminta izin rekam layar", true);
        }
    }

    private void stopPhoneCast() {
        Intent svc = new Intent(this, PhoneCastService.class).setAction(PhoneCastService.ACTION_STOP);
        startService(svc);
        http.post("/api/cast/stop", "", null);
        showToast("Screencast HP → TV dihentikan", false);
        syncCastBanner();
    }

    private void openGamepad() {
        Intent i = new Intent(this, GamepadActivity.class);
        i.putExtra(GamepadActivity.EXTRA_HOST, atv.getHost());
        startActivity(i);
    }

    private LinearLayout buildLiveTvBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(12), dp(9), dp(10), dp(9));
        bar.setBackground(round(INFO_BG, dp(14), INFO_BORDER, dp(1)));

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        liveTvBarTitle = label("● Live TV Aktif", 12.5f, Typeface.BOLD, INFO_INK);
        liveTvBarTitle.setSingleLine(true);
        liveTvBarTitle.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(liveTvBarTitle);
        info.addView(label("Pilih & pindah siaran langsung dari HP", 11f, Typeface.NORMAL, MUTED));
        bar.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btn = pillBtn("Daftar Siaran", INFO_BTN_BG, INFO_BTN_STROKE, INFO_BTN_INK, 11.5f);
        btn.setPadding(dp(12), dp(8), dp(12), dp(8));
        btn.setOnClickListener(v -> { haptic(v); showTvChannelsDialog(); });
        bar.addView(btn);
        return bar;
    }

    private void syncLiveTvBar(JSONObject j) {
        if (liveTvBar == null || j == null) return;
        boolean open = j.optBoolean("liveTvOpen", false);
        liveTvBar.setVisibility(open ? View.VISIBLE : View.GONE);
        if (open && liveTvBarTitle != null) {
            String app = j.optString("liveTvApp", "").trim();
            liveTvBarTitle.setText("● " + (app.isEmpty() ? "Live TV" : app) + " Aktif");
        }
    }

    private void syncChLimitUi() {
        for (int i = 0; i < SP_LIMITS.length; i++) {
            TextView b = spLimBtns[i];
            if (b == null) continue;
            boolean on = SP_LIMITS[i] == curSparkleLimit;
            b.setBackground(rippleRect(on ? AMBER : BG, dp(10), on ? AMBER : LINE, dp(1)));
            b.setTextColor(on ? ACCENT_INK : INK);
        }
        for (int i = 0; i < OTH_LIMITS.length; i++) {
            TextView b = othLimBtns[i];
            if (b == null) continue;
            boolean on = OTH_LIMITS[i] == curOtherLimit;
            b.setBackground(rippleRect(on ? AMBER : BG, dp(10), on ? AMBER : LINE, dp(1)));
            b.setTextColor(on ? ACCENT_INK : INK);
        }
        if (chSrcBadge != null) {
            chSrcBadge.setText("Sparkle " + curSparkleLimit + " · Lain " + curOtherLimit);
        }
    }

    private void applyChannelLimit(boolean isSparkle, int val) {
        if (isSparkle) curSparkleLimit = val;
        else curOtherLimit = val;
        syncChLimitUi();
        String body = (isSparkle ? "sparkleLimit=" : "otherLimit=") + val;
        http.post("/api/channel_sources/set", body, (ok, j, m) -> main.post(() -> {
            if (ok && j != null) {
                curSparkleLimit = j.optInt("sparkleLimit", curSparkleLimit);
                curOtherLimit = j.optInt("otherLimit", curOtherLimit);
                syncChLimitUi();
            }
            showToast(m, !ok);
        }));
    }

    private void showChannelSourcesDialog() {
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setBackgroundColor(SURF);
        body.setPadding(dp(14), dp(10), dp(14), dp(10));

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        TextView metaTv = label("Memuat sumber channel TV...", 11.5f, Typeface.NORMAL, MUTED);
        topBar.addView(metaTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView refBtn = pillBtn("Segarkan", SURF2, LINE, INK, 11.5f);
        refBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
        topBar.addView(refBtn);
        body.addView(topBar);

        ScrollView scroll = new ScrollView(this);
        LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listBox);
        body.addView(scroll, lpTop(dp(360), dp(10)));

        final boolean[] busy = {false};
        final AlertDialog[] dlgRef = {null};
        final Runnable[] fetchFn = new Runnable[1];
        final java.util.function.Consumer<JSONObject>[] renderFn = new java.util.function.Consumer[1];

        renderFn[0] = (j) -> {
            listBox.removeAllViews();
            if (j == null || !j.optBoolean("ok", true)) {
                metaTv.setText("Gagal memuat sumber channel");
                listBox.addView(label("Gagal membaca daftar sumber channel TV. Tekan Segarkan.", 12f, Typeface.NORMAL, RED));
                return;
            }
            curSparkleLimit = j.optInt("sparkleLimit", curSparkleLimit);
            curOtherLimit = j.optInt("otherLimit", curOtherLimit);
            syncChLimitUi();
            String sum = j.optString("summary", "");
            metaTv.setText((sum.isEmpty() ? "Sumber Channel" : sum) + " · Tap Aktif/Mati atau ▲ ▼");
            JSONArray arr = j.optJSONArray("apps");
            if (arr == null || arr.length() == 0) {
                listBox.addView(label("Belum ada aplikasi yang mempublikasikan channel di TV ini.", 12f, Typeface.NORMAL, MUTED));
                return;
            }
            for (int i = 0; i < arr.length(); i++) {
                JSONObject a = arr.optJSONObject(i);
                if (a == null) continue;
                final int idx = i;
                final int total = arr.length();
                final String pkg = a.optString("pkg", "");
                final String appLabel = a.optString("label", pkg);
                final boolean enabled = a.optBoolean("enabled", false);
                final int itemCnt = a.optInt("itemCount", 0);

                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(10), dp(9), dp(10), dp(9));
                row.setBackground(round(BG, dp(12), LINE, dp(1)));

                ImageView iv = new ImageView(this);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                row.addView(iv, new LinearLayout.LayoutParams(dp(28), dp(28)));
                http.fetchIcon(pkg, bmp -> main.post(() -> {
                    if (bmp != null) iv.setImageBitmap(bmp);
                }));

                LinearLayout info = new LinearLayout(this);
                info.setOrientation(LinearLayout.VERTICAL);
                TextView nameTv = label(appLabel, 13f, Typeface.BOLD, INK);
                nameTv.setMaxLines(2);
                nameTv.setEllipsize(TextUtils.TruncateAt.END);
                info.addView(nameTv);

                String bTxt = enabled ? (itemCnt > 0 ? ("AKTIF · " + itemCnt) : "AKTIF · 0") : "NONAKTIF";
                int bColor = enabled ? (itemCnt > 0 ? GREEN : INFO_INK) : MUTED;
                TextView badgeTv = label(bTxt, 10.5f, Typeface.BOLD, bColor);
                info.addView(badgeTv, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(2)));
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                ilp.setMarginStart(dp(10));
                ilp.setMarginEnd(dp(8));
                row.addView(info, ilp);

                TextView togBtn = pillBtn(enabled ? "Aktif" : "Mati",
                        enabled ? GREEN_DIM : SURF2,
                        enabled ? GREEN : LINE,
                        enabled ? GREEN : MUTED, 11.5f);
                togBtn.setPadding(dp(10), 0, dp(10), 0);
                togBtn.setOnClickListener(v -> {
                    if (busy[0]) return;
                    haptic(v);
                    busy[0] = true;
                    final boolean nextEn = !enabled;
                    http.post("/api/channel_sources/set",
                            "pkg=" + HttpBridge.enc(pkg) + "&enabled=" + (nextEn ? "1" : "0"),
                            (ok, res, msg) -> main.post(() -> {
                                busy[0] = false;
                                showToast(msg, !ok);
                                if (ok && res != null) renderFn[0].accept(res);
                                if (ok && nextEn) {
                                    main.postDelayed(() -> {
                                        if (dlgRef[0] != null && dlgRef[0].isShowing()) fetchFn[0].run();
                                    }, 2400L);
                                }
                            }));
                });
                row.addView(togBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));

                TextView upBtn = pillBtn("▲", SURF2, LINE, idx == 0 ? HINT_INK : INK, 12f);
                upBtn.setEnabled(idx > 0);
                upBtn.setAlpha(idx == 0 ? 0.4f : 1f);
                upBtn.setOnClickListener(v -> {
                    if (busy[0] || idx == 0) return;
                    haptic(v);
                    busy[0] = true;
                    http.post("/api/channel_sources/set",
                            "move=" + HttpBridge.enc(pkg) + "&dir=up",
                            (ok, res, msg) -> main.post(() -> {
                                busy[0] = false;
                                showToast(msg, !ok);
                                if (ok && res != null) renderFn[0].accept(res);
                            }));
                });
                LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(dp(40), dp(40));
                ulp.setMarginStart(dp(5));
                row.addView(upBtn, ulp);

                TextView dnBtn = pillBtn("▼", SURF2, LINE, idx == total - 1 ? HINT_INK : INK, 12f);
                dnBtn.setEnabled(idx < total - 1);
                dnBtn.setAlpha(idx == total - 1 ? 0.4f : 1f);
                dnBtn.setOnClickListener(v -> {
                    if (busy[0] || idx >= total - 1) return;
                    haptic(v);
                    busy[0] = true;
                    http.post("/api/channel_sources/set",
                            "move=" + HttpBridge.enc(pkg) + "&dir=down",
                            (ok, res, msg) -> main.post(() -> {
                                busy[0] = false;
                                showToast(msg, !ok);
                                if (ok && res != null) renderFn[0].accept(res);
                            }));
                });
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(40), dp(40));
                dlp.setMarginStart(dp(4));
                row.addView(dnBtn, dlp);

                listBox.addView(row, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, i == 0 ? 0 : dp(7)));
            }
        };

        fetchFn[0] = () -> {
            if (listBox.getChildCount() == 0) {
                listBox.addView(label("Memuat daftar sumber channel TV...", 12f, Typeface.NORMAL, MUTED));
            }
            http.get("/api/channel_sources", (ok, j, m) -> main.post(() -> renderFn[0].accept(ok ? j : null)));
        };

        refBtn.setOnClickListener(v -> { haptic(v); fetchFn[0].run(); });

        AlertDialog dlg = new AlertDialog.Builder(this, DLG_THEME)
                .setTitle("Sumber Channel Beranda")
                .setView(body)
                .setNeutralButton("Buka di TV", (d, w) -> http.postKey("CHANNEL_SOURCES", (ok, j, m) -> showToast(m, !ok)))
                .setPositiveButton("Selesai", null)
                .create();
        dlgRef[0] = dlg;
        dlg.show();
        fetchFn[0].run();
    }

    private void showTvChannelsDialog() {
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setBackgroundColor(SURF);
        body.setPadding(dp(14), dp(10), dp(14), dp(10));

        TextView metaTv = label("Memuat daftar siaran TV...", 11.5f, Typeface.NORMAL, MUTED);
        body.addView(metaTv);

        LinearLayout searchRow = new LinearLayout(this);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        EditText qEdit = inputBox("Cari channel, kategori, atau EPG...");
        searchRow.addView(qEdit, new LinearLayout.LayoutParams(0, dp(42), 1f));
        TextView refBtn = pillBtn("Segarkan", SURF2, LINE, INK, 11.5f);
        refBtn.setPadding(dp(10), 0, dp(10), 0);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42));
        rlp.setMarginStart(dp(6));
        searchRow.addView(refBtn, rlp);
        body.addView(searchRow, lpTop(dp(42), dp(8)));

        android.widget.HorizontalScrollView srcScroll = new android.widget.HorizontalScrollView(this);
        srcScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout srcRow = new LinearLayout(this);
        srcRow.setOrientation(LinearLayout.HORIZONTAL);
        srcScroll.addView(srcRow);
        srcScroll.setVisibility(View.GONE);
        body.addView(srcScroll, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(8)));

        android.widget.HorizontalScrollView catScroll = new android.widget.HorizontalScrollView(this);
        catScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout catRow = new LinearLayout(this);
        catRow.setOrientation(LinearLayout.HORIZONTAL);
        catScroll.addView(catRow);
        catScroll.setVisibility(View.GONE);
        body.addView(catScroll, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(6)));

        ScrollView listScroll = new ScrollView(this);
        LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listScroll.addView(listBox);
        body.addView(listScroll, lpTop(dp(330), dp(8)));

        TextView moreBtn = pillBtn("Muat Lainnya", SURF2, LINE, AMBER, 12f);
        moreBtn.setVisibility(View.GONE);
        body.addView(moreBtn, lpTop(dp(40), dp(8)));

        final int[] offset = {0};
        final int[] reqGen = {0};
        final boolean[] loadingMore = {false};
        final String[] curMode = {"recent"};
        final String[] curSource = {""};
        final String[] curCat = {""};
        final Runnable[] searchDebounce = {null};
        final Runnable[] loadFn = new Runnable[1];
        final boolean[] forceRefreshNext = {false};
        final AlertDialog[] dlgRef = {null};

        loadFn[0] = () -> {
            final boolean isReset = (offset[0] == 0);
            if (!isReset && loadingMore[0]) return;
            final int gen = ++reqGen[0];
            loadingMore[0] = true;
            final boolean doRef = forceRefreshNext[0];
            forceRefreshNext[0] = false;
            String q = qEdit.getText().toString().trim();
            if (isReset) {
                http.cancelPendingLogos();
                listBox.removeAllViews();
                listScroll.scrollTo(0, 0);
                listBox.addView(label("Memuat daftar siaran TV...", 12f, Typeface.NORMAL, MUTED));
                moreBtn.setVisibility(View.GONE);
                moreBtn.setEnabled(true);
                moreBtn.setAlpha(1f);
                moreBtn.setText("Muat Lainnya");
            } else {
                moreBtn.setEnabled(false);
                moreBtn.setAlpha(0.6f);
                moreBtn.setText("Memuat siaran berikutnya...");
            }
            String ep = "/api/tv_channels?q=" + HttpBridge.enc(q)
                    + "&mode=" + HttpBridge.enc(curMode[0])
                    + "&source=" + HttpBridge.enc(curSource[0])
                    + "&cat=" + HttpBridge.enc(curCat[0])
                    + "&offset=" + offset[0] + "&limit=40" + (doRef ? "&refresh=1" : "");
            http.get(ep, (ok, j, msg) -> main.post(() -> {
                if (gen != reqGen[0]) return;
                loadingMore[0] = false;
                moreBtn.setEnabled(true);
                moreBtn.setAlpha(1f);
                if (!ok || j == null) {
                    if (isReset) {
                        listBox.removeAllViews();
                        listBox.addView(label("Gagal memuat daftar siaran TV.", 12f, Typeface.NORMAL, RED));
                    } else {
                        moreBtn.setText("Muat Lainnya (Coba Lagi)");
                        showToast("Gagal memuat siaran lainnya. Coba lagi.", true);
                    }
                    return;
                }
                String appLbl = j.optString("liveTvApp", "").trim();
                if (dlgRef[0] != null && !appLbl.isEmpty()) {
                    dlgRef[0].setTitle("Siaran · " + appLbl);
                }
                int totalMatched = j.optInt("matched", 0);
                metaTv.setText(j.optString("source", "Live TV") + " · " + totalMatched + " siaran");

                JSONArray srcs = j.optJSONArray("sources");
                if (srcs != null && srcs.length() > 1) {
                    srcRow.removeAllViews();
                    srcScroll.setVisibility(View.VISIBLE);
                    for (int i = 0; i < srcs.length(); i++) {
                        JSONObject sObj = srcs.optJSONObject(i);
                        if (sObj == null) continue;
                        final String sId = sObj.optString("id", "");
                        final String sKind = sObj.optString("kind", "recent");
                        final String sLabel = sObj.optString("label", "Live TV");
                        final String sSub = sObj.optString("sub", "");
                        final int sCnt = sObj.optInt("count", 0);
                        boolean active = sKind.equals(curMode[0])
                                && (!"source".equals(sKind) || sId.equals(curSource[0]));

                        LinearLayout chip = new LinearLayout(this);
                        chip.setOrientation(LinearLayout.VERTICAL);
                        chip.setPadding(dp(11), dp(6), dp(11), dp(6));
                        chip.setBackground(rippleRect(active ? INFO_BG : BG, dp(11),
                                active ? INFO_BTN_STROKE : LINE, dp(1)));
                        chip.addView(label(sLabel, 11.5f, Typeface.BOLD, active ? INFO_INK : INK));
                        String subTxt = !sSub.isEmpty() ? sSub : (sCnt > 0 ? (sCnt + " siaran") : "");
                        if (!subTxt.isEmpty()) {
                            chip.addView(label(subTxt, 9.5f, Typeface.NORMAL, active ? INFO_INK : MUTED));
                        }
                        chip.setOnClickListener(v -> {
                            haptic(v);
                            curMode[0] = sKind;
                            curSource[0] = "source".equals(sKind) ? sId : "";
                            curCat[0] = "";
                            offset[0] = 0;
                            loadFn[0].run();
                        });
                        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                        if (i > 0) clp.setMarginStart(dp(6));
                        srcRow.addView(chip, clp);
                    }
                } else {
                    srcScroll.setVisibility(View.GONE);
                }

                JSONArray cats = j.optJSONArray("categories");
                if (cats != null && cats.length() > 0 && !"recent".equals(curMode[0])) {
                    catRow.removeAllViews();
                    catScroll.setVisibility(View.VISIBLE);
                    for (int i = -1; i < cats.length(); i++) {
                        final String cName = (i < 0) ? "" : cats.optString(i, "").trim();
                        final String cDisp = (i < 0) ? "Semua" : cName;
                        if (cDisp.isEmpty()) continue;
                        boolean active = cName.equals(curCat[0]);
                        TextView cChip = pillBtn(cDisp, active ? INFO_BG : BG,
                                active ? INFO_BTN_STROKE : LINE, active ? INFO_INK : MUTED, 11f);
                        cChip.setPadding(dp(11), dp(5), dp(11), dp(5));
                        cChip.setOnClickListener(v -> {
                            haptic(v);
                            curCat[0] = cName;
                            offset[0] = 0;
                            loadFn[0].run();
                        });
                        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT, dp(32));
                        if (i >= 0) clp.setMarginStart(dp(6));
                        catRow.addView(cChip, clp);
                    }
                } else {
                    catScroll.setVisibility(View.GONE);
                }

                if (isReset) listBox.removeAllViews();
                JSONArray arr = j.optJSONArray("channels");
                if (arr == null || arr.length() == 0) {
                    if (isReset) listBox.addView(label("Belum ada siaran yang cocok di sumber ini.", 12f, Typeface.NORMAL, MUTED));
                    moreBtn.setVisibility(View.GONE);
                    return;
                }
                offset[0] += arr.length();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject c = arr.optJSONObject(i);
                    if (c == null) continue;
                    final String cName = c.optString("name", "");
                    final String cGroup = c.optString("group", "").trim();
                    final boolean cFav = c.optBoolean("favorite", false);
                    final String cEpg = c.optString("epg", "").trim();
                    final String cNext = c.optString("epgNext", "").trim();
                    final int cProg = c.optInt("epgProgress", -1);
                    final String cLogoUrl = c.optString("logoUrl", "").trim();
                    final boolean lightBg = c.optBoolean("logoLightBg", false);
                    final String cUri = c.optString("uri", "");
                    final String cPkg = c.optString("pkg", "");
                    final long cTifId = c.optLong("tifId", -1L);

                    LinearLayout row = new LinearLayout(this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(dp(10), dp(9), dp(10), dp(9));
                    row.setBackground(rippleRect(BG, dp(12), LINE, dp(1)));

                    FrameLayout logoBox = new FrameLayout(this);
                    logoBox.setPadding(dp(5), dp(4), dp(5), dp(4));
                    logoBox.setBackground(round(lightBg ? 0xFFE6EFFB : 0xFF131E2E, dp(9),
                            lightBg ? 0x5594A3B8 : 0x22FFFFFF, dp(1)));
                    String fbTxt = cName.length() > 7 ? cName.substring(0, 7).toUpperCase(Locale.ROOT)
                            : cName.toUpperCase(Locale.ROOT);
                    TextView fbTv = label(fbTxt.isEmpty() ? "TV" : fbTxt, 9.5f, Typeface.BOLD,
                            lightBg ? 0xFF0F172A : 0xFF7DD3FC);
                    fbTv.setGravity(Gravity.CENTER);
                    fbTv.setMaxLines(2);
                    logoBox.addView(fbTv, new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
                    ImageView logoIv = new ImageView(this);
                    logoIv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    logoIv.setVisibility(View.GONE);
                    logoBox.addView(logoIv, new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
                    row.addView(logoBox, new LinearLayout.LayoutParams(dp(60), dp(38)));
                    if (!cLogoUrl.isEmpty()) {
                        http.fetchChannelLogo(cLogoUrl, bmp -> main.post(() -> {
                            if (bmp != null) {
                                logoIv.setImageBitmap(bmp);
                                logoIv.setVisibility(View.VISIBLE);
                                fbTv.setVisibility(View.GONE);
                            }
                        }));
                    }

                    LinearLayout inf = new LinearLayout(this);
                    inf.setOrientation(LinearLayout.VERTICAL);
                    String dispTitle = (cFav ? "★ " : "") + cName;
                    TextView nmTv = label(dispTitle, 13.5f, Typeface.BOLD, INK);
                    nmTv.setSingleLine(true); nmTv.setEllipsize(TextUtils.TruncateAt.END);
                    inf.addView(nmTv);

                    if (!cEpg.isEmpty()) {
                        TextView epgTv = label("● " + cEpg, 11.5f, Typeface.BOLD, INFO_INK);
                        epgTv.setSingleLine(true); epgTv.setEllipsize(TextUtils.TruncateAt.END);
                        inf.addView(epgTv, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(2)));
                    } else if (!cGroup.isEmpty() && !"recent".equals(curMode[0])) {
                        TextView grpTv = label(cGroup, 11f, Typeface.NORMAL, MUTED);
                        grpTv.setSingleLine(true); grpTv.setEllipsize(TextUtils.TruncateAt.END);
                        inf.addView(grpTv, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(2)));
                    } else {
                        TextView subTv = label("Ketuk untuk pindah ke siaran ini", 11f, Typeface.NORMAL, MUTED);
                        subTv.setSingleLine(true); subTv.setEllipsize(TextUtils.TruncateAt.END);
                        inf.addView(subTv, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(2)));
                    }

                    if (!cNext.isEmpty()) {
                        TextView nxTv = label("Berikutnya: " + cNext, 10.5f, Typeface.NORMAL, MUTED);
                        nxTv.setSingleLine(true); nxTv.setEllipsize(TextUtils.TruncateAt.END);
                        inf.addView(nxTv, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(1)));
                    } else if (!cEpg.isEmpty() && !cGroup.isEmpty() && !"recent".equals(curMode[0])) {
                        TextView grpTv = label(cGroup, 10.5f, Typeface.NORMAL, MUTED);
                        grpTv.setSingleLine(true); grpTv.setEllipsize(TextUtils.TruncateAt.END);
                        inf.addView(grpTv, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(1)));
                    }

                    if (cProg >= 0) {
                        LinearLayout progTrack = new LinearLayout(this);
                        progTrack.setOrientation(LinearLayout.HORIZONTAL);
                        progTrack.setBackground(round(PROG_TRACK, dp(2), 0, 0));
                        View fill = new View(this);
                        fill.setBackground(round(INFO_BTN_STROKE, dp(2), 0, 0));
                        int pct = Math.max(3, Math.min(100, cProg));
                        progTrack.addView(fill, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, pct));
                        if (pct < 100) {
                            progTrack.addView(new View(this),
                                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 100 - pct));
                        }
                        inf.addView(progTrack, lpTop(dp(3), dp(5)));
                    }

                    LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    ilp.setMarginStart(dp(10));
                    row.addView(inf, ilp);

                    row.setOnClickListener(v -> {
                        haptic(v);
                        String pBody = "uri=" + HttpBridge.enc(cUri)
                                + "&tifId=" + cTifId
                                + "&pkg=" + HttpBridge.enc(cPkg)
                                + "&title=" + HttpBridge.enc(cName);
                        http.post("/api/tv_tune", pBody, (ok2, j2, m2) -> showToast(m2, !ok2));
                    });
                    listBox.addView(row, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(7)));
                }
                int loadedTotal = offset[0];
                int showTotal = Math.max(totalMatched, loadedTotal);
                metaTv.setText(j.optString("source", "Live TV") + " · " + loadedTotal + "/" + showTotal + " siaran");
                moreBtn.setText("Muat Lainnya (" + loadedTotal + "/" + showTotal + ")");
                moreBtn.setVisibility(j.optBoolean("hasMore", false) ? View.VISIBLE : View.GONE);
                if (!isReset && arr.length() > 0) {
                    listScroll.post(() -> listScroll.smoothScrollBy(0, dp(170)));
                    showToast("+" + arr.length() + " siaran dimuat (" + loadedTotal + "/" + showTotal + ")", false);
                }
            }));
        };

        refBtn.setOnClickListener(v -> {
            haptic(v);
            offset[0] = 0;
            forceRefreshNext[0] = true;
            loadFn[0].run();
        });
        moreBtn.setOnClickListener(v -> { haptic(v); loadFn[0].run(); });
        qEdit.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                if (searchDebounce[0] != null) main.removeCallbacks(searchDebounce[0]);
                searchDebounce[0] = () -> {
                    offset[0] = 0;
                    loadFn[0].run();
                };
                main.postDelayed(searchDebounce[0], 220L);
            }
        });

        AlertDialog dlg = new AlertDialog.Builder(this, DLG_THEME)
                .setTitle("Daftar Siaran TV")
                .setView(body)
                .setNegativeButton("Tutup", null)
                .create();
        dlgRef[0] = dlg;
        dlg.setOnDismissListener(d -> http.cancelPendingLogos());
        dlg.show();
        loadFn[0].run();
    }

    private LinearLayout buildNowPlayingCard() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(12), dp(10), dp(12), dp(10));
        box.setBackground(round(NP_BG, dp(14), NP_BORDER, dp(1)));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        npTitleTv = label("Now Playing Hub", 13.5f, Typeface.BOLD, INK);
        npTitleTv.setSingleLine(true);
        npTitleTv.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(npTitleTv);
        npSubTv = label("Musik aktif di TV", 11.5f, Typeface.NORMAL, MUTED);
        npSubTv.setSingleLine(true);
        npSubTv.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(npSubTv);
        top.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        npBadgeTv = label("DIPUTAR", 10.5f, Typeface.BOLD, GREEN);
        npBadgeTv.setPadding(dp(8), dp(3), dp(8), dp(3));
        npBadgeTv.setBackground(round(GREEN_DIM, dp(12), GREEN, dp(1)));
        top.addView(npBadgeTv);
        box.addView(top);

        LinearLayout ctrls = new LinearLayout(this);
        ctrls.setOrientation(LinearLayout.HORIZONTAL);
        String[] lbls = {"⏮", "-10d", "⏯", "+10d", "⏭"};
        String[] cmds = {"prev", "rew", "playpause", "ff", "next"};
        for (int i = 0; i < lbls.length; i++) {
            final String cmd = cmds[i];
            boolean isPlay = (i == 2);
            TextView b = pillBtn(lbls[i], isPlay ? AMBER : SURF2, isPlay ? AMBER : LINE, isPlay ? ACCENT_INK : INK, isPlay ? 14f : 12f);
            if (isPlay) npPlayBtn = b;
            b.setOnClickListener(v -> {
                haptic(v);
                http.post("/api/media", "cmd=" + cmd, (ok, j, m) -> { if (!ok) showToast(m, true); else loadStatus(); });
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(38), isPlay ? 1.25f : 1f);
            if (i > 0) lp.setMarginStart(dp(5));
            ctrls.addView(b, lp);
        }
        box.addView(ctrls, lpTop(dp(38), dp(8)));

        LinearLayout extra = new LinearLayout(this);
        extra.setOrientation(LinearLayout.HORIZONTAL);
        npMvBtn = pillBtn("Mode MV", BG, LINE, BLUE, 11.5f);
        npMvBtn.setOnClickListener(v -> {
            haptic(v);
            http.post("/api/media", "cmd=toggle_mv", (ok, j, m) -> { showToast(m, !ok); loadStatus(); });
        });
        extra.addView(npMvBtn, new LinearLayout.LayoutParams(0, dp(34), 1f));

        npHubBtn = pillBtn("Tutup Hub", BG, LINE, INK, 11.5f);
        npHubBtn.setOnClickListener(v -> {
            haptic(v);
            http.post("/api/media", "cmd=" + (npHubOpenNow ? "close_hub" : "open_hub"),
                    (ok, j, m) -> { showToast(m, !ok); loadStatus(); });
        });
        LinearLayout.LayoutParams hblp = new LinearLayout.LayoutParams(0, dp(34), 1f);
        hblp.setMarginStart(dp(6));
        extra.addView(npHubBtn, hblp);
        box.addView(extra, lpTop(dp(34), dp(6)));
        return box;
    }

    private void syncNowPlayingCard(JSONObject j) {
        if (npCard == null || j == null) return;
        boolean hubOpen = j.optBoolean("nowPlayingHubOpen", false);
        boolean active = hubOpen || j.optBoolean("nowPlayingActive", false);
        npHubOpenNow = hubOpen;
        npCard.setVisibility(active ? View.VISIBLE : View.GONE);
        if (!active) return;
        String title = j.optString("npTitle", "").trim();
        String artist = j.optString("npArtist", "").trim();
        String source = j.optString("npSource", "").trim();
        boolean playing = j.optBoolean("npPlaying", false);
        boolean mvActive = j.optBoolean("npMvActive", false);

        if (npTitleTv != null) npTitleTv.setText(title.isEmpty() ? "Now Playing Hub" : title);
        StringBuilder sub = new StringBuilder();
        if (!artist.isEmpty()) sub.append(artist);
        if (!source.isEmpty()) {
            if (sub.length() > 0) sub.append(" · ");
            sub.append(source);
        }
        if (npSubTv != null) npSubTv.setText(sub.length() > 0 ? sub.toString() : "Musik aktif di TV");
        if (npBadgeTv != null) npBadgeTv.setText(playing ? "DIPUTAR" : "JEDA");
        if (npPlayBtn != null) npPlayBtn.setText(playing ? "⏸" : "▶");
        if (npMvBtn != null) {
            npMvBtn.setVisibility(hubOpen ? View.VISIBLE : View.GONE);
            npMvBtn.setText(mvActive ? "Lihat Lirik" : "Mode MV");
            npMvBtn.setBackground(rippleRect(mvActive ? BLUE_DIM : BG, dp(10), mvActive ? BLUE : LINE, dp(1)));
        }
        if (npHubBtn != null) {
            npHubBtn.setText(hubOpen ? "Tutup Hub" : "Buka Now Playing Hub");
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) npHubBtn.getLayoutParams();
            lp.setMarginStart(hubOpen ? dp(6) : 0);
            npHubBtn.setLayoutParams(lp);
        }
    }

    private void startInputFocusWatcher() {
        if (!autoKbOn || inputPollRunning) return;
        inputPollRunning = true;
        inputPollThread = new Thread(() -> {
            while (inputPollRunning && autoKbOn) {
                try {
                    String q = "/api/input_focus?wait=10"
                            + (lastKbSeq >= 0 ? ("&since=" + lastKbSeq + "&active=" + (lastKbActive ? "1" : "0")) : "");
                    JSONObject j = http.getLongPollSync(q, 16000);
                    if (!inputPollRunning || !autoKbOn) break;
                    if (j != null && j.optBoolean("ok", false)) {
                        boolean first = (lastKbSeq < 0);
                        int prevSeq = lastKbSeq;
                        int seq = j.optInt("seq", 0);
                        boolean active = j.optBoolean("active", false);
                        lastKbSeq = seq;
                        lastKbActive = active;
                        if (active && ((first && active) || (seq > prevSeq))) {
                            final String pkg = j.optString("pkg", "");
                            final String app = j.optString("app", "TV");
                            final String hint = j.optString("hint", "Ketik teks untuk TV...");
                            final String curText = j.optString("text", "");
                            final boolean isPwd = j.optBoolean("password", false);
                            main.post(() -> {
                                // Never interrupt Pair TV dialog or Tab 2 (Suara & AI) when user is already typing for launcher!
                                if (isFinishing() || !autoKbOn || pairDialogShowing) return;
                                if (activeTab == 2 && "com.gathin.tvhome".equals(pkg)) return;
                                showAutoKeyboardDialog(app, hint, curText, isPwd);
                            });
                        } else if (!active) {
                            main.post(() -> {
                                if (autoKbDialog != null && autoKbDialog.isShowing() && !autoKbDirty) {
                                    dismissAutoKbDialog();
                                }
                            });
                        }
                    } else {
                        Thread.sleep(2000L);
                    }
                } catch (InterruptedException ie) {
                    break;
                } catch (Throwable ignored) {
                    try { Thread.sleep(2000L); } catch (InterruptedException ie) { break; }
                }
            }
            inputPollRunning = false;
        }, "tvremote-kb-watch");
        inputPollThread.setDaemon(true);
        inputPollThread.start();
    }

    private void stopInputFocusWatcher() {
        inputPollRunning = false;
        Thread t = inputPollThread;
        inputPollThread = null;
        if (t != null) t.interrupt();
    }

    private void dismissAutoKbDialog() {
        if (autoKbLiveTask != null) {
            main.removeCallbacks(autoKbLiveTask);
            autoKbLiveTask = null;
        }
        http.cancelPendingLiveText();
        try {
            if (autoKbDialog != null && autoKbDialog.isShowing()) autoKbDialog.dismiss();
        } catch (Throwable ignored) {}
        autoKbDialog = null;
        autoKbEdit = null;
        autoKbSyncTv = null;
        autoKbDirty = false;
        autoKbPwd = false;
    }

    private void sendAutoKbText(String text, boolean submit) {
        String v = text == null ? "" : text.trim();
        if (v.isEmpty()) {
            showToast("Ketik teks terlebih dahulu", true);
            return;
        }
        if (autoKbLiveTask != null) {
            main.removeCallbacks(autoKbLiveTask);
            autoKbLiveTask = null;
        }
        http.cancelPendingLiveText();
        String body = "text=" + HttpBridge.enc(v) + "&submit=" + (submit ? "1" : "0");
        http.post("/api/text", body, (ok, j, m) -> {
            showToast(m, !ok);
            if (ok) main.post(this::dismissAutoKbDialog);
        });
    }

    private void showAutoKeyboardDialog(String app, String hint, String curText, boolean isPassword) {
        dismissAutoKbDialog();
        autoKbDirty = false;
        autoKbPwd = isPassword;

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(16), dp(18), dp(12));
        box.setBackgroundColor(SURF);

        TextView subTv = label(
                isPassword
                        ? "Kolom sandi terdeteksi di TV.\nKetik lalu tekan Kirim & Cari."
                        : ((hint != null && !hint.isEmpty() ? "⚡ Live Sync · \"" + hint + "\"" : "⚡ Live Sync aktif")
                                + "\nKetikan di HP langsung tampil real-time di TV."),
                12f, Typeface.NORMAL, MUTED);
        box.addView(subTv);

        EditText ed = inputBox(hint != null && !hint.isEmpty() ? hint : "Ketik teks untuk TV...");
        if (isPassword) {
            ed.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        } else {
            ed.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            if (curText != null && !curText.isEmpty()) {
                ed.setText(curText);
                ed.setSelection(curText.length());
            }
        }
        ed.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        ed.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { autoKbDirty = true; }
            @Override public void afterTextChanged(Editable s) {
                if (autoKbPwd) return;
                final String val = s == null ? "" : s.toString();
                if (autoKbLiveTask != null) main.removeCallbacks(autoKbLiveTask);
                autoKbLiveTask = () -> {
                    http.postLiveText(val);
                    if (autoKbSyncTv != null) {
                        autoKbSyncTv.setText("⚡ Tersinkron real-time ke TV");
                        autoKbSyncTv.setTextColor(GREEN);
                    }
                };
                main.postDelayed(autoKbLiveTask, 140L);
            }
        });
        ed.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
                    || actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                    || actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEND
                    || actionId == android.view.inputmethod.EditorInfo.IME_ACTION_GO) {
                sendAutoKbText(ed.getText().toString(), true);
                return true;
            }
            return false;
        });
        autoKbEdit = ed;
        box.addView(ed, lpTop(dp(46), dp(12)));

        autoKbSyncTv = label(isPassword ? "Mode sandi: kirim manual saat selesai" : "⚡ Siap sinkron real-time saat mengetik...",
                11f, Typeface.NORMAL, isPassword ? MUTED : AMBER);
        box.addView(autoKbSyncTv, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(6)));

        LinearLayout quickRow = new LinearLayout(this);
        quickRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView sendGo = pillBtn("Kirim & Cari", AMBER, AMBER, BG, 12.5f);
        sendGo.setOnClickListener(v -> { haptic(v); sendAutoKbText(ed.getText().toString(), true); });
        TextView sendOnly = pillBtn("Kirim Saja", SURF2, LINE, INK, 12.5f);
        sendOnly.setOnClickListener(v -> { haptic(v); sendAutoKbText(ed.getText().toString(), false); });
        quickRow.addView(sendGo, new LinearLayout.LayoutParams(0, dp(42), 1.2f));
        LinearLayout.LayoutParams solp = new LinearLayout.LayoutParams(0, dp(42), 1f);
        solp.setMarginStart(dp(8));
        quickRow.addView(sendOnly, solp);
        box.addView(quickRow, lpTop(dp(42), dp(10)));

        LinearLayout auxRow = new LinearLayout(this);
        auxRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView micB = pillBtn("Mic HP", BG, LINE, BLUE, 12f);
        micB.setOnClickListener(v -> {
            haptic(v);
            voiceTarget = "autokb";
            startPhoneVoiceNow("autokb");
        });
        TextView clrB = pillBtn("Hapus TV", BG, LINE, MUTED, 12f);
        clrB.setOnClickListener(v -> {
            haptic(v);
            ed.setText("");
            autoKbDirty = false;
            http.post("/api/text", "clear=1", (ok, j, m) -> showToast(m, !ok));
        });
        auxRow.addView(micB, new LinearLayout.LayoutParams(0, dp(38), 1f));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, dp(38), 1f);
        clp.setMarginStart(dp(8));
        auxRow.addView(clrB, clp);
        box.addView(auxRow, lpTop(dp(38), dp(8)));

        AlertDialog dlg = new AlertDialog.Builder(this, DLG_THEME)
                .setTitle("Keyboard HP → " + (app == null || app.isEmpty() ? "TV" : app))
                .setView(box)
                .setNegativeButton("Tutup", (d, w) -> dismissAutoKbDialog())
                .create();
        dlg.setOnDismissListener(d -> {
            if (autoKbDialog == dlg) {
                autoKbDialog = null;
                autoKbEdit = null;
                autoKbDirty = false;
            }
        });
        if (dlg.getWindow() != null) {
            dlg.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        }
        autoKbDialog = dlg;
        dlg.show();
        ed.requestFocus();
        ed.postDelayed(() -> {
            try {
                android.view.inputmethod.InputMethodManager imm =
                        (android.view.inputmethod.InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(ed, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
            } catch (Throwable ignored) {}
        }, 120L);
    }

    // ---- Native Android SpeechRecognizer (Gemini / Assistant / Reminder) ----
    private void toggleVoice() {
        if (listening) { stopListening(); return; }
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        startListening();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_MIC) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) startListening();
            else showToast("Izin mikrofon diperlukan untuk suara.", true);
        }
    }

    private TextView activeMicStatus() {
        return "assistant".equals(voiceTarget) ? asMicStatus
                : ("reminder".equals(voiceTarget) ? remMicStatus : micStatus);
    }

    private TextView activeMicBtn() {
        return "assistant".equals(voiceTarget) ? asMicBtn
                : ("reminder".equals(voiceTarget) ? remMicBtn : micBtn);
    }

    private String idleMicLabel(String target) {
        return "assistant".equals(target) ? "Mic Asisten (HP)"
                : ("reminder".equals(target) ? "Mic Pengingat" : "Bicara (Mic HP)");
    }

    private void resetAllMicBtns() {
        if (micBtn != null) micBtn.setText(idleMicLabel("gemini"));
        if (asMicBtn != null) asMicBtn.setText(idleMicLabel("assistant"));
        if (remMicBtn != null) remMicBtn.setText(idleMicLabel("reminder"));
    }

    private void handleSpokenResult(String raw) {
        String spoken = raw == null ? "" : raw.trim();
        if (spoken.isEmpty()) return;
        TextView st = activeMicStatus();
        if (st != null) {
            st.setText("Terdengar: \"" + spoken + "\"");
            st.setTextColor(GREEN);
        }
        if ("autokb".equals(voiceTarget)) {
            if (autoKbEdit != null) {
                autoKbEdit.setText(spoken);
                autoKbEdit.setSelection(spoken.length());
                autoKbDirty = true;
            }
            sendAutoKbText(spoken, true);
        } else if ("reminder".equals(voiceTarget)) {
            reminderInput.setText(spoken);
            http.post("/api/reminder", "text=" + HttpBridge.enc(spoken) + "&open=1",
                    (ok, j, m) -> { showToast(m, !ok); loadStatus(); });
        } else if ("assistant".equals(voiceTarget)) {
            assistInput.setText(spoken);
            triggerGoogleAssistant(spoken);
        } else {
            geminiInput.setText(spoken);
            http.post("/api/gemini", "prompt=" + HttpBridge.enc(spoken),
                    (ok, j, m) -> showToast(m, !ok));
        }
    }

    private void applyLangExtras(Intent intent) {
        if (voiceLang != null && !voiceLang.isEmpty() && !"auto".equals(voiceLang)) {
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, voiceLang);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, voiceLang);
        } else {
            intent.putExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES", new String[]{"id-ID", "en-US"});
        }
    }

    private void launchVoiceIntentFallback() {
        try {
            Intent vi = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            vi.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            applyLangExtras(vi);
            vi.putExtra(RecognizerIntent.EXTRA_PROMPT,
                    "assistant".equals(voiceTarget) ? "Tanya Asisten Google TV"
                            : ("reminder".equals(voiceTarget) ? "Ucapkan jadwal pengingat TV" : "Ucapkan perintah Gemini AI"));
            startActivityForResult(vi, REQ_VOICE_INTENT);
        } catch (Throwable t) {
            showToast("Layanan suara Google tidak tersedia di HP.", true);
        }
    }

    private void startListening() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            launchVoiceIntentFallback();
            return;
        }
        try {
            if (speech == null) {
                speech = SpeechRecognizer.createSpeechRecognizer(this);
                speech.setRecognitionListener(new RecognitionListener() {
                    @Override public void onReadyForSpeech(Bundle params) {
                        listening = true;
                        resetAllMicBtns();
                        TextView b = activeMicBtn();
                        TextView st = activeMicStatus();
                        if (b != null) b.setText("Berhenti...");
                        if (st != null) {
                            String langLbl = "auto".equals(voiceLang) ? "Auto ID/EN" : voiceLang;
                            st.setText("Mendengarkan (" + langLbl + ")...");
                            st.setTextColor(AMBER);
                        }
                    }
                    @Override public void onBeginningOfSpeech() {}
                    @Override public void onRmsChanged(float rmsdB) {}
                    @Override public void onBufferReceived(byte[] buffer) {}
                    @Override public void onEndOfSpeech() {
                        TextView st = activeMicStatus();
                        if (st != null) st.setText("Memproses suara...");
                    }
                    @Override public void onError(int error) {
                        listening = false;
                        resetAllMicBtns();
                        TextView st = activeMicStatus();
                        if (error == SpeechRecognizer.ERROR_CLIENT
                                || error == SpeechRecognizer.ERROR_AUDIO
                                || error == SpeechRecognizer.ERROR_SERVER
                                || error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) {
                            launchVoiceIntentFallback();
                            return;
                        }
                        if (st != null) {
                            String reason = error == SpeechRecognizer.ERROR_NO_MATCH ? "Suara kurang jelas, coba lagi."
                                    : (error == SpeechRecognizer.ERROR_NETWORK || error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT
                                    ? "Koneksi internet suara bermasalah."
                                    : "Gagal mendengar (kode " + error + "), coba ulangi.");
                            st.setText(reason);
                            st.setTextColor(MUTED);
                        }
                    }
                    @Override public void onResults(Bundle results) {
                        listening = false;
                        resetAllMicBtns();
                        ArrayList<String> list = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                        if (list != null && !list.isEmpty()) {
                            handleSpokenResult(list.get(0));
                        }
                    }
                    @Override public void onPartialResults(Bundle partialResults) {
                        ArrayList<String> list = partialResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                        TextView st = activeMicStatus();
                        if (st != null && list != null && !list.isEmpty()) st.setText(list.get(0));
                    }
                    @Override public void onEvent(int eventType, Bundle params) {}
                });
            }
            try { speech.cancel(); } catch (Throwable ignored) {}
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            applyLangExtras(intent);
            intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
            intent.putExtra(RecognizerIntent.EXTRA_PROMPT, "Ucapkan perintah untuk TV");
            speech.startListening(intent);
        } catch (Throwable t) {
            listening = false;
            resetAllMicBtns();
            launchVoiceIntentFallback();
        }
    }

    private void stopListening() {
        listening = false;
        if (speech != null) { try { speech.stopListening(); } catch (Throwable ignored) {} }
        resetAllMicBtns();
    }

    // ---- Pairing & Auto-Discovery Dialog ----
    private void triggerSilentAutoDiscover() {
        long now = android.os.SystemClock.elapsedRealtime();
        if (lastAutoDiscoverMs > 0 && (now - lastAutoDiscoverMs) < 12_000L) return;
        lastAutoDiscoverMs = now;
        http.discoverTvs(true, list -> {
            if (list == null || list.isEmpty()) return;
            HttpBridge.DiscoveredTv first = list.get(0);
            if (first.ip != null && !first.ip.isEmpty() && !first.ip.equals(atv.getHost())) {
                main.post(() -> {
                    if (isFinishing()) return;
                    applyHostChange(first.ip);
                    showToast("TV ditemukan otomatis: " + first.name + " (" + first.ip + ")", false);
                });
            }
        });
    }

    private void applyHostChange(String rawHost) {
        String clean = rawHost == null ? "" : rawHost.trim();
        if (clean.isEmpty()) return;
        atv.setHost(clean);
        http.setHost(atv.getHost());
        syncWebBtn();
        appsLoaded = false;
        lastKbSeq = -1;
        stopInputFocusWatcher();
        startInputFocusWatcher();
        loadStatus();
        loadApps();
    }

    private void showPairDialog() {
        dismissAutoKbDialog();
        pairDialogShowing = true;

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setBackgroundColor(SURF);
        body.setPadding(dp(20), dp(14), dp(20), dp(10));
        body.addView(label("IP Address STB TV", 12.5f, Typeface.BOLD, MUTED));
        LinearLayout ipRow = new LinearLayout(this);
        ipRow.setOrientation(LinearLayout.HORIZONTAL);
        ipRow.setGravity(Gravity.CENTER_VERTICAL);
        EditText ipEdit = inputBox("Otomatis / 192.168.x.x");
        ipEdit.setText(atv.getHost());
        ipRow.addView(ipEdit, new LinearLayout.LayoutParams(0, dp(46), 1f));
        TextView scanBtn = pillBtn("Cari TV", BLUE_DIM, BLUE, BLUE, 12f);
        scanBtn.setPadding(dp(12), 0, dp(12), 0);
        LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(46));
        sblp.setMarginStart(dp(8));
        ipRow.addView(scanBtn, sblp);
        body.addView(ipRow, lpTop(dp(46), dp(6)));

        String initStatus;
        int initColor;
        if (atv.isConnected()) {
            initStatus = "Status: Remote TV v" + atv.getProtoVer() + " AKTIF di semua aplikasi (Sparkle, Netflix, YouTube, 0-9).";
            initColor = GREEN;
        } else if (atv.isPaired()) {
            String err = atv.getLastError();
            initStatus = "Sudah paired, menyambungkan ulang..." + (err != null && !err.isEmpty() ? " (" + err + ")" : "");
            initColor = AMBER;
        } else {
            initStatus = "Tekan Cari TV untuk deteksi IP otomatis di Wi-Fi, lalu Tampilkan PIN.";
            initColor = MUTED;
        }
        TextView info = label(initStatus, 12f, Typeface.NORMAL, initColor);
        body.addView(info, lpTop(ViewGroup.LayoutParams.WRAP_CONTENT, dp(10)));

        scanBtn.setOnClickListener(v -> {
            haptic(v);
            scanBtn.setEnabled(false);
            scanBtn.setText("Mencari...");
            info.setText("Memindai TV CleanYourTV di jaringan Wi-Fi...");
            info.setTextColor(AMBER);
            http.discoverTvs(true, list -> main.post(() -> {
                scanBtn.setEnabled(true);
                scanBtn.setText("Cari TV");
                if (list == null || list.isEmpty()) {
                    info.setText("TV tidak ditemukan otomatis. Pastikan HP & STB di Wi-Fi yang sama.");
                    info.setTextColor(RED);
                    return;
                }
                if (list.size() == 1) {
                    HttpBridge.DiscoveredTv tv = list.get(0);
                    ipEdit.setText(tv.ip);
                    applyHostChange(tv.ip);
                    info.setText("Ditemukan: " + tv.name + " (" + tv.ip + ") · Siap pairing!");
                    info.setTextColor(GREEN);
                } else {
                    String[] items = new String[list.size()];
                    for (int i = 0; i < list.size(); i++) {
                        items[i] = list.get(i).name + " (" + list.get(i).ip + ")";
                    }
                    new AlertDialog.Builder(this, DLG_THEME)
                            .setTitle("Pilih TV CleanYourTV")
                            .setItems(items, (d2, which) -> {
                                HttpBridge.DiscoveredTv tv = list.get(which);
                                ipEdit.setText(tv.ip);
                                applyHostChange(tv.ip);
                                info.setText("Dipilih: " + tv.name + " (" + tv.ip + ")");
                                info.setTextColor(GREEN);
                            })
                            .setNegativeButton("Batal", null)
                            .show();
                }
            }));
        });

        EditText pinEdit = inputBox("Kode PIN di layar TV (0-9, A-F)");
        pinEdit.setAllCaps(true);
        pinEdit.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        body.addView(pinEdit, lpTop(dp(46), dp(10)));

        final AlertDialog[] dlgRef = new AlertDialog[1];
        Runnable submitPinAction = () -> {
            String pin = pinEdit.getText().toString().trim();
            if (pin.isEmpty()) {
                info.setText("Masukkan kode PIN dari layar TV terlebih dahulu.");
                info.setTextColor(RED);
                pinEdit.requestFocus();
                return;
            }
            info.setText("Memverifikasi PIN dengan TV...");
            info.setTextColor(AMBER);
            atv.finishPairing(pin, (ok, msg) -> main.post(() -> {
                info.setText(msg);
                info.setTextColor(ok ? GREEN : RED);
                showToast(msg, !ok);
                refreshStatusBadge();
                if (ok && dlgRef[0] != null && dlgRef[0].isShowing()) {
                    main.postDelayed(() -> {
                        try { if (dlgRef[0] != null && dlgRef[0].isShowing()) dlgRef[0].dismiss(); }
                        catch (Throwable ignored) {}
                    }, 450L);
                }
            }));
        };
        pinEdit.setOnEditorActionListener((v, actionId, ev) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                    || actionId == android.view.inputmethod.EditorInfo.IME_ACTION_GO) {
                submitPinAction.run();
                return true;
            }
            return false;
        });

        LinearLayout br = new LinearLayout(this);
        br.setOrientation(LinearLayout.HORIZONTAL);
        TextView startPin = pillBtn("Tampilkan PIN", SURF2, LINE, INK, 12.5f);
        startPin.setOnClickListener(v -> {
            haptic(v);
            applyHostChange(ipEdit.getText().toString().trim());
            info.setText("Menghubungi " + atv.getHost() + ":6467...");
            info.setTextColor(AMBER);
            atv.startPairing((ok, msg) -> main.post(() -> {
                info.setText(msg);
                info.setTextColor(ok ? GREEN : RED);
                if (ok) {
                    pinEdit.setText("");
                    pinEdit.setHint("Masukkan " + atv.getPinLength() + " karakter PIN");
                    pinEdit.requestFocus();
                }
            }));
        });
        br.addView(startPin, new LinearLayout.LayoutParams(0, dp(44), 1f));
        TextView subPin = pillBtn("Hubungkan", AMBER, AMBER, BG, 12.5f);
        subPin.setOnClickListener(v -> { haptic(v); submitPinAction.run(); });
        LinearLayout.LayoutParams spl = new LinearLayout.LayoutParams(0, dp(44), 1f);
        spl.setMarginStart(dp(8));
        br.addView(subPin, spl);
        body.addView(br, lpTop(dp(44), dp(10)));

        AlertDialog dlg = new AlertDialog.Builder(this, DLG_THEME)
                .setTitle("Koneksi & Pairing TV")
                .setView(body)
                .setNeutralButton("Reset Pairing", (d, w) -> {
                    atv.unpair();
                    refreshStatusBadge();
                    showToast("Pairing dihapus", false);
                })
                .setPositiveButton("Simpan IP", (d, w) -> applyHostChange(ipEdit.getText().toString().trim()))
                .setNegativeButton("Tutup", null)
                .create();
        dlg.setOnDismissListener(d -> {
            pairDialogShowing = false;
            if (atv.isPairing()) atv.cancelPairing();
            refreshStatusBadge();
        });
        dlgRef[0] = dlg;
        dlg.setOnDismissListener(d -> http.cancelPendingLogos());
        dlg.show();
    }

    private void refreshStatusBadge() {
        if (statusDot == null || statusText == null) return;
        if (atv.isConnected()) {
            statusDot.setBackground(oval(GREEN));
            statusText.setText("Remote v" + atv.getProtoVer() + " aktif · " + atv.getHost());
            statusText.setTextColor(GREEN);
        } else if (atv.isPaired() && httpOnline) {
            statusDot.setBackground(oval(AMBER));
            statusText.setText("Menyambungkan Remote v" + atv.getProtoVer() + " · HTTP OK");
            statusText.setTextColor(AMBER);
        } else if (httpOnline) {
            statusDot.setBackground(oval(AMBER));
            statusText.setText("HTTP :8765 aktif · Ketuk Pair TV");
            statusText.setTextColor(AMBER);
        } else if (atv.isPaired()) {
            statusDot.setBackground(oval(AMBER));
            statusText.setText("Menyambung ulang · " + atv.getHost());
            statusText.setTextColor(AMBER);
        } else {
            statusDot.setBackground(oval(MUTED));
            statusText.setText("Offline · " + atv.getHost());
            statusText.setTextColor(MUTED);
        }
    }

    private void showToast(String msg, boolean isErr) {
        if (msg == null || msg.isEmpty()) return;
        main.post(() -> {
            toastBar.setText(msg);
            toastBar.setBackground(round(SURF2, dp(12), isErr ? RED : AMBER, dp(1)));
            toastBar.setVisibility(View.VISIBLE);
            toastBar.setAlpha(1f);
            main.removeCallbacks(hideToast);
            main.postDelayed(hideToast, 2400);
        });
    }

    // ---- UI Helpers ----
    private LinearLayout card() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(14), dp(12), dp(14), dp(14));
        l.setBackground(round(SURF, dp(14), LINE, dp(1)));
        return l;
    }

    private TextView sub(String s) {
        return label(s, 11.5f, Typeface.NORMAL, MUTED);
    }

    private EditText inputBox(String hint) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(HINT_INK);
        e.setTextColor(INK);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        e.setSingleLine(true);
        e.setPadding(dp(12), 0, dp(12), 0);
        e.setBackground(round(BG, dp(10), LINE, dp(1)));
        return e;
    }

    private TextView addToggleBtn(GridLayout g, int idx, String lbl, String endpoint) {
        TextView b = pillBtn(lbl, BG, LINE, MUTED, 11.5f);
        b.setOnClickListener(v -> { haptic(v); http.post(endpoint, "", (ok, j, m) -> { showToast(m, !ok); loadStatus(); }); });
        GridLayout.LayoutParams gp = new GridLayout.LayoutParams();
        gp.width = 0; gp.height = dp(42);
        gp.columnSpec = GridLayout.spec(idx % 2, 1f);
        gp.setMargins(dp(3), dp(3), dp(3), dp(3));
        g.addView(b, gp);
        return b;
    }

    private void setToggle(TextView b, String name, boolean on) {
        if (b == null) return;
        b.setText(name + ": " + (on ? "Aktif" : "Mati"));
        b.setTextColor(on ? GREEN : MUTED);
        b.setBackground(rippleRect(on ? GREEN_DIM : BG, dp(10), on ? GREEN : LINE, dp(1)));
    }

    interface IntCb { void onTap(int idx); }
    private GridLayout buttonGrid(int cols, String[] labels, IntCb cb) {
        GridLayout g = new GridLayout(this);
        g.setColumnCount(cols);
        for (int i = 0; i < labels.length; i++) {
            final int fi = i;
            TextView b = pillBtn(labels[i], BG, LINE, INK, 11f);
            b.setPadding(dp(4), 0, dp(4), 0);
            b.setOnClickListener(v -> { haptic(v); cb.onTap(fi); });
            GridLayout.LayoutParams gp = new GridLayout.LayoutParams();
            gp.width = 0; gp.height = dp(42);
            gp.columnSpec = GridLayout.spec(i % cols, 1f);
            gp.setMargins(dp(3), dp(3), dp(3), dp(3));
            g.addView(b, gp);
        }
        return g;
    }

    private LinearLayout chipRow(String[] items, java.util.function.Consumer<String> cb) {
        GridLayout g = new GridLayout(this);
        g.setColumnCount(2);
        for (int i = 0; i < items.length; i++) {
            final String t = items[i];
            TextView c = pillBtn(t, BG, LINE, MUTED, 11f);
            c.setOnClickListener(v -> { haptic(v); cb.accept(t); });
            GridLayout.LayoutParams gp = new GridLayout.LayoutParams();
            gp.width = 0; gp.height = dp(36);
            gp.columnSpec = GridLayout.spec(i % 2, 1f);
            gp.setMargins(dp(3), dp(3), dp(3), dp(3));
            g.addView(c, gp);
        }
        LinearLayout w = new LinearLayout(this);
        w.setOrientation(LinearLayout.VERTICAL);
        w.addView(g);
        return w;
    }

    private LinearLayout buildVolRocker() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(round(SURF, dp(14), LINE, dp(1)));
        TextView up = label("+", 20f, Typeface.BOLD, INK); up.setGravity(Gravity.CENTER);
        up.setBackground(rippleRect(Color.TRANSPARENT, dp(8), 0, 0));
        up.setOnClickListener(v -> { haptic(v); http.post("/api/volume", "dir=up", null); });
        l.addView(up, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        TextView m = label("VOL", 10.5f, Typeface.BOLD, MUTED); m.setGravity(Gravity.CENTER);
        l.addView(m);
        TextView dn = label("−", 20f, Typeface.BOLD, INK); dn.setGravity(Gravity.CENTER);
        dn.setBackground(rippleRect(Color.TRANSPARENT, dp(8), 0, 0));
        dn.setOnClickListener(v -> { haptic(v); http.post("/api/volume", "dir=down", null); });
        l.addView(dn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return l;
    }

    private LinearLayout buildRocker(String mid, int upCode, String upS, int downCode, String dnS) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(round(SURF, dp(14), LINE, dp(1)));
        TextView up = label("+", 20f, Typeface.BOLD, INK); up.setGravity(Gravity.CENTER);
        up.setBackground(rippleRect(Color.TRANSPARENT, dp(8), 0, 0));
        up.setOnClickListener(v -> { haptic(v); sendKey(upCode, upS); });
        l.addView(up, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        TextView m = label(mid, 10.5f, Typeface.BOLD, MUTED); m.setGravity(Gravity.CENTER);
        l.addView(m);
        TextView dn = label("−", 20f, Typeface.BOLD, INK); dn.setGravity(Gravity.CENTER);
        dn.setBackground(rippleRect(Color.TRANSPARENT, dp(8), 0, 0));
        dn.setOnClickListener(v -> { haptic(v); sendKey(downCode, dnS); });
        l.addView(dn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return l;
    }

    private TextView dpadBtn(String glyph, int code, String sCode) {
        TextView t = label(glyph, 20f, Typeface.BOLD, INK);
        t.setGravity(Gravity.CENTER);
        t.setBackground(rippleOval(Color.TRANSPARENT, 0, 0));
        t.setOnClickListener(v -> { haptic(v); sendKey(code, sCode); });
        return t;
    }

    private TextView navCornerBtn(String txt, int code, String sCode) {
        TextView t = pillBtn(txt, SURF, LINE, INK, 11.5f);
        t.setOnClickListener(v -> { haptic(v); sendKey(code, sCode); });
        return t;
    }

    private TextView pillBtn(String txt, int fill, int stroke, int color, float sp) {
        TextView t = label(txt, sp, Typeface.BOLD, color);
        t.setGravity(Gravity.CENTER);
        t.setBackground(rippleRect(fill, dp(10), stroke, stroke == 0 ? 0 : dp(1)));
        return t;
    }

    private TextView label(String txt, float sp, int style, int color) {
        TextView t = new TextView(this);
        t.setText(txt);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTypeface(Typeface.SANS_SERIF, style);
        t.setTextColor(color);
        return t;
    }

    private LinearLayout.LayoutParams lpTop(int h, int top) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h);
        lp.topMargin = top;
        return lp;
    }

    private GradientDrawable round(int fill, int rad, int stroke, int sw) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill); d.setCornerRadius(rad);
        if (sw > 0) d.setStroke(sw, stroke);
        return d;
    }

    private GradientDrawable oval(int fill) { return oval(fill, 0, 0); }
    private GradientDrawable oval(int fill, int stroke, int sw) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL); d.setColor(fill);
        if (sw > 0) d.setStroke(sw, stroke);
        return d;
    }

    private RippleDrawable rippleRect(int fill, int rad, int stroke, int sw) {
        return new RippleDrawable(ColorStateList.valueOf(RIPPLE), round(fill, rad, stroke, sw), round(Color.WHITE, rad, 0, 0));
    }

    private RippleDrawable rippleOval(int fill, int stroke, int sw) {
        return new RippleDrawable(ColorStateList.valueOf(RIPPLE), oval(fill, stroke, sw), oval(Color.WHITE));
    }

    private FrameLayout.LayoutParams wheelPos(int grav, int l, int t, int r, int b, int w, int h) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h, grav);
        lp.setMargins(l, t, r, b);
        return lp;
    }

    private void haptic(View v) { v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); }
    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}
