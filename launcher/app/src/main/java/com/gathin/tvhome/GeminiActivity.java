package com.gathin.tvhome;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognizerIntent;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Translucent dark liquid-glass Gemini AI assistant overlay built for Android TV remote navigation.
 * Connects directly to Google's Gemini API (gemini-2.5-flash) using the user's own API key from
 * Google AI Studio (aistudio.google.com/apikey), supporting Voice input (Bahasa Indonesia),
 * quick 1-click prompt chips, keyboard input, and multi-turn conversation history.
 */
public class GeminiActivity extends Activity {
    private static final String PREFS = "gemini_prefs";
    static final String EXTRA_PROMPT = "prompt";
    static final String EXTRA_FOCUS_INPUT = "focus_input";
    static final String EXTRA_AUTO_VOICE = "auto_voice";
    static final String EXTRA_VOICE_LANG = "voice_lang";
    static final String EXTRA_AUDIO_PATH = "audio_path";
    static final String EXTRA_AUDIO_MIME = "audio_mime";
    static final String EXTRA_AUDIO_REMINDER = "audio_reminder";
    private static final String KEY_API = "api_key";
    private static final String KEY_HISTORY = "chat_history";
    private static final String KEY_MODEL = "selected_model";
    private static final String KEY_WEB_SEARCH = "web_search_enabled";
    private static final int MAX_SAVED_TURNS = 30;
    private static final String KEY_FILE = "gemini_api_key.txt";
    private static final String DEFAULT_MODEL = "gemini-3.5-flash-lite";
    private static final String[] FALLBACK_CHAIN = {
            "gemini-3.5-flash-lite",
            "gemini-3-flash-preview",
            "gemini-3.1-flash-lite",
            "gemini-flash-lite-latest"
    };
    private static final String[][] MODEL_CHOICES = {
            {"gemini-3.5-flash-lite", "Gemini 3.5 Flash Lite (Rekomendasi · Super Cepat & Stabil)"},
            {"gemini-3-flash-preview", "Gemini 3 Flash Preview (Cerdas & Cepat · 1 dtk)"},
            {"gemini-3.5-flash", "Gemini 3.5 Flash (Analisis Mendalam · Terbaru)"},
            {"gemini-3.6-flash", "Gemini 3.6 Flash (Generasi Terbaru · Mendalam)"},
            {"gemini-3.1-flash-lite", "Gemini 3.1 Flash Lite (Ringan & Responsif)"},
            {"gemini-flash-lite-latest", "Gemini Flash-Lite Latest (Otomatis Versi Terbaru)"}
    };
    private static final int VOICE_REQ = 7701;

    private static final String SYSTEM_PROMPT_BASE =
            "Kamu adalah Gemini AI Agent pintar di Android TV (CleanYourTV). Jawab dalam Bahasa Indonesia yang santai, "
            + "jelas, padat, dan mudah dibaca di layar TV. Hindari simbol markdown ** atau ###.\n"
            + "ATURAN PENTING AGENT:\n"
            + "1. Pahami maksud pengguna meski bahasa santai/singkat (misal 'bukain rcti plus', 'kencengin suara', 'skip lagu', 'cek jadwal tv', 'cari film horor', 'tes kecepatan wifi').\n"
            + "2. SELALU cek daftar APLIKASI TERINSTAL DI TV ini sebelum mengatakan aplikasi tidak ada! Jika aplikasinya ada di daftar (atau mirip namanya, misal RCTI+ / RCTI Plus -> com.rctiplus.atv), WAJIB langsung keluarkan tag [[ACTION:OPEN_APP|<package_name>]].\n"
            + "3. Kamu boleh menggabungkan 1-2 tag aksi sekaligus di baris paling akhir jawaban jika diminta.\n"
            + "DAFTAR AKSI TV YANG BISA KAMU JALANKAN:\n"
            + "- Pindah langsung ke channel Live TV (RCTI, SCTV, Indosiar, Trans 7, CNN Indonesia, RTV, GTV, MNCTV, Metro TV, dll.) atau app streaming: [[ACTION:TUNE_CHANNEL|<nama channel>]]\n"
            + "- Buka aplikasi APA SAJA yang terinstal (gunakan package name persis dari daftar di bawah): [[ACTION:OPEN_APP|<package_name>]]\n"
            + "- Cari / putar video di YouTube TV: [[ACTION:YOUTUBE|<kata kunci pencarian>]]\n"
            + "- Pasang pengingat acara TV (otomatis pindah channel saat mulai bila diminta/aktif): [[ACTION:REMINDER|<jam dan acara, misal 20:00 Persib vs Persija di Indosiar>]]\n"
            + "- Buka Katalog Film & Series TMDB: [[ACTION:MOVIE_HUB]]\n"
            + "- Buka Klasemen & Skor Bola Live (Sports Hub): [[ACTION:SPORTS_HUB]]\n"
            + "- Buka Jadwal TV Harian (EPG WIB): [[ACTION:TV_GUIDE]]\n"
            + "- Buka Prakiraan Cuaca 5 Hari: [[ACTION:WEATHER]]\n"
            + "- Buka Lirik Lagu Sinkron (Now Playing): [[ACTION:LYRICS]]\n"
            + "- Jalankan Speed Test Koneksi Internet: [[ACTION:SPEED_TEST]]\n"
            + "- Bersihkan RAM & cache aplikasi TV: [[ACTION:BOOST_RAM]]\n"
            + "- Kontrol Volume TV (up / down / mute / unmute / angka 0-100): [[ACTION:VOLUME|<up|down|mute|unmute|0-100>]]\n"
            + "- Kontrol Musik/Media (play / pause / next / prev): [[ACTION:MEDIA|<play|pause|next|prev>]]\n"
            + "- Buka Setelan Wi-Fi / Bluetooth / Penyimpanan / Setelan TV: [[ACTION:WIFI_SETTINGS]] / [[ACTION:BLUETOOTH_SETTINGS]] / [[ACTION:STORAGE_SETTINGS]] / [[ACTION:SETTINGS]]\n"
            + "- Nyalakan Screensaver TV: [[ACTION:SCREENSAVER]]\n"
            + "- Tampilkan popup Live Score bola: [[ACTION:LIVE_SCORE]]\n"
            + "Jangan tampilkan tag [[ACTION:...]] jika pengguna hanya mengobrol atau bertanya informasi biasa.";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService net = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tvhome-gemini");
        t.setDaemon(true);
        return t;
    });
    private final JSONArray history = new JSONArray();

    private float density;
    private ScrollView chatScroll;
    private LinearLayout chatList;
    private TextView statusBadge;
    private TextView tvSub;
    private View btnModel;
    private View btnWeb;
    private EditText inputBox;
    private View btnVoice;
    private View btnSend;
    private View btnApiKey;
    private TextView thinkingView;
    private boolean busy;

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
        overridePendingTransition(0, 0);
        density = getResources().getDisplayMetrics().density;

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(GlassTheme.overlayScrimColor(this));
        root.setOnClickListener(v -> finish());

        ControlCenter.LiquidGlassDrawer card = new ControlCenter.LiquidGlassDrawer(this, dp(24));
        card.setElevation(dp(20));
        card.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(24));
            }
        });
        card.setClipToOutline(true);
        card.setClickable(true);

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setClipChildren(false);
        layout.setClipToPadding(false);
        layout.setPadding(dp(26), dp(22), dp(26), dp(20));

        // 1. Header
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setClipChildren(false);
        header.setClipToPadding(false);
        header.setPadding(dp(2), dp(4), dp(6), dp(4));

        FrameLayout logoBox = new FrameLayout(this);
        int lsz = dp(38);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(lsz, lsz);
        llp.rightMargin = dp(12);
        logoBox.setLayoutParams(llp);
        GradientDrawable lbg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0x4438BDF8, 0x44818CF8}
        );
        lbg.setCornerRadius(dp(12));
        lbg.setStroke(dp(1), 0x557DD3FC);
        logoBox.setBackground(lbg);

        ImageView star = new ImageView(this);
        star.setImageResource(R.drawable.ic_gemini);
        star.setImageTintList(ColorStateList.valueOf(0xFF7DD3FC));
        logoBox.addView(star, new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
        header.addView(logoBox);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout titleLine = new LinearLayout(this);
        titleLine.setOrientation(LinearLayout.HORIZONTAL);
        titleLine.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvTitle = label("Gemini AI", 20f, 600, Color.WHITE);
        titleLine.addView(tvTitle);

        statusBadge = label("", 10f, 600, Color.WHITE);
        statusBadge.setPadding(dp(8), dp(3), dp(8), dp(3));
        LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sblp.leftMargin = dp(10);
        titleLine.addView(statusBadge, sblp);
        titleCol.addView(titleLine);

        tvSub = label("", 11f, 400, 0xA6FFFFFF);
        tvSub.setSingleLine(true);
        Marquee.apply(tvSub);
        tvSub.setPadding(0, dp(2), 0, 0);
        titleCol.addView(tvSub);
        header.addView(titleCol);

        btnModel = makeActionPill("Model", 0, this::showModelPicker);
        btnModel.setId(View.generateViewId());
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.rightMargin = dp(6);
        header.addView(btnModel, mlp);

        btnWeb = makeActionPill("Web: ON", 0, this::toggleWebSearch);
        btnWeb.setId(View.generateViewId());
        LinearLayout.LayoutParams wblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wblp.rightMargin = dp(6);
        header.addView(btnWeb, wblp);

        btnApiKey = makeActionPill("API Key", 0, this::showApiKeyDialog);
        btnApiKey.setId(View.generateViewId());
        LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        klp.rightMargin = dp(6);
        header.addView(btnApiKey, klp);

        View btnReset = makeActionPill("Reset", 0, this::resetChat);
        btnReset.setId(View.generateViewId());
        header.addView(btnReset);

        updateModelUi();

        layout.addView(header);

        // Subtle divider
        View div = new View(this);
        div.setBackgroundColor(0x1EFFFFFF);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        dlp.setMargins(0, dp(14), 0, dp(10));
        layout.addView(div, dlp);

        // 2. Scrollable chat area (D-pad focusable so TV remote Up/Down scrolls smoothly through history)
        FrameLayout chatWrap = new FrameLayout(this);
        chatScroll = new ScrollView(this);
        chatScroll.setId(View.generateViewId());
        chatScroll.setVerticalScrollBarEnabled(false);
        chatScroll.setFocusable(true);
        chatScroll.setClickable(false);
        chatScroll.setPadding(dp(8), dp(6), dp(14), dp(6));
        chatScroll.setClipToPadding(false);
        styleChatScroll(false);
        chatScroll.setOnFocusChangeListener((v, focused) -> styleChatScroll(focused));
        chatWrap.addView(chatScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        GlassScrollBar.attach(chatWrap, chatScroll, 2, false);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        layout.addView(chatWrap, clp);

        chatList = new LinearLayout(this);
        chatList.setOrientation(LinearLayout.VERTICAL);
        chatList.setPadding(0, dp(2), 0, dp(8));
        chatScroll.addView(chatList, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 3. Expanded horizontally scrollable quick prompt suggestions (12 rich AI & TV Agent prompts)
        android.widget.HorizontalScrollView chipsScroll = new android.widget.HorizontalScrollView(this);
        chipsScroll.setHorizontalScrollBarEnabled(false);
        chipsScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        chipsScroll.setClipChildren(true);
        chipsScroll.setClipToPadding(true);
        chipsScroll.setOutlineProvider(ViewOutlineProvider.BOUNDS);
        chipsScroll.setClipToOutline(true);
        chipsScroll.setHorizontalFadingEdgeEnabled(true);
        chipsScroll.setFadingEdgeLength(dp(34));
        LinearLayout.LayoutParams chlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chlp.setMargins(0, dp(6), 0, dp(8));

        LinearLayout chipsRow = new LinearLayout(this);
        chipsRow.setOrientation(LinearLayout.HORIZONTAL);
        chipsRow.setClipChildren(false);
        chipsRow.setClipToPadding(false);
        chipsRow.setPadding(dp(6), dp(6), dp(6), dp(6));
        String[] prompts = {
                "Buka aplikasi RCTI+",
                "Buka Katalog Film & Series",
                "Cek klasemen & skor bola",
                "Bersihkan RAM TV sekarang",
                "Jadwal sholat hari ini",
                "Prakiraan cuaca & AQI sekarang",
                "Rekomendasi film Indonesia terbaik",
                "Rekomendasi drakor seru 2026",
                "Buka Jadwal TV harian (EPG)",
                "Buka Monitor TV & kuota app",
                "Ingatkan jam 19:30 sinetron di RCTI",
                "Cek info gempa BMKG terbaru"
        };
        View firstChip = null;
        for (int i = 0; i < prompts.length; i++) {
            final String q = prompts[i];
            View chip = makeChip(q, () -> submitPrompt(q));
            chip.setPadding(dp(14), dp(7), dp(14), dp(7));
            chip.setId(View.generateViewId());
            chip.setNextFocusUpId(chatScroll.getId());
            final View.OnFocusChangeListener origFocus = chip.getOnFocusChangeListener();
            chip.setOnFocusChangeListener((v, f) -> {
                if (origFocus != null) origFocus.onFocusChange(v, f);
                if (f) {
                    chipsScroll.post(() -> {
                        int tx = v.getLeft() - (chipsScroll.getWidth() - v.getWidth()) / 2;
                        chipsScroll.smoothScrollTo(Math.max(0, tx), 0);
                    });
                }
            });
            if (i == 0) firstChip = chip;
            LinearLayout.LayoutParams itemLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) itemLp.leftMargin = dp(8);
            chipsRow.addView(chip, itemLp);
        }
        chipsScroll.addView(chipsRow);
        layout.addView(chipsScroll, chlp);

        final View targetChip = firstChip;
        btnModel.setNextFocusDownId(chatScroll.getId());
        btnWeb.setNextFocusDownId(chatScroll.getId());
        btnApiKey.setNextFocusDownId(chatScroll.getId());
        btnReset.setNextFocusDownId(chatScroll.getId());
        chatScroll.setNextFocusUpId(btnModel.getId());
        if (targetChip != null) chatScroll.setNextFocusDownId(targetChip.getId());

        chatScroll.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                if (chatScroll.canScrollVertically(-1)) {
                    chatScroll.smoothScrollBy(0, -dp(135));
                    return true;
                }
                btnModel.requestFocus();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (chatScroll.canScrollVertically(1)) {
                    chatScroll.smoothScrollBy(0, dp(135));
                    return true;
                }
                if (targetChip != null) targetChip.requestFocus();
                return true;
            }
            return keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT;
        });

        // 4. Input bar: Voice + EditText + Send
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setClipChildren(false);
        bar.setClipToPadding(false);
        bar.setPadding(dp(4), dp(4), dp(6), dp(4));

        btnVoice = makeActionPill(L("Bicara", "Voice"), R.drawable.ic_mic, this::launchVoice);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        vlp.rightMargin = dp(10);
        bar.addView(btnVoice, vlp);

        inputBox = new EditText(this);
        inputBox.setHint("Tanya apa saja ke Gemini...");
        inputBox.setHintTextColor(0x80FFFFFF);
        inputBox.setTextColor(Color.WHITE);
        inputBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        inputBox.setTypeface(font(400));
        inputBox.setSingleLine(true);
        inputBox.setImeOptions(EditorInfo.IME_ACTION_SEND);
        inputBox.setPadding(dp(16), dp(10), dp(16), dp(10));
        styleInput(false);
        inputBox.setOnFocusChangeListener((v, f) -> styleInput(f));
        inputBox.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN)) {
                sendInputText();
                return true;
            }
            return false;
        });
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        ilp.rightMargin = dp(10);
        bar.addView(inputBox, ilp);

        btnSend = makeActionPill(L("Kirim", "Send"), R.drawable.ic_gemini, this::sendInputText);
        bar.addView(btnSend, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));

        layout.addView(bar);

        card.addView(layout, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(dp(780), dp(486), Gravity.CENTER);
        root.addView(card, cardLp);
        setContentView(root);
        GlassTheme.enhanceLightReadability(root);

        refreshApiStatus();
        restoreHistoryOrWelcome();

        // Focus Voice button when API key is configured, or API Key button when not yet set
        if (hasApiKey()) {
            btnVoice.post(btnVoice::requestFocus);
        } else {
            btnApiKey.post(btnApiKey::requestFocus);
        }
        handleIncomingPrompt(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingPrompt(intent);
    }

    private void handleIncomingPrompt(Intent intent) {
        if (intent == null) return;
        String p = intent.getStringExtra(EXTRA_PROMPT);
        String audioPath = intent.getStringExtra(EXTRA_AUDIO_PATH);
        String audioMime = intent.getStringExtra(EXTRA_AUDIO_MIME);
        boolean audioRem = intent.getBooleanExtra(EXTRA_AUDIO_REMINDER, false);
        boolean autoVoice = intent.getBooleanExtra(EXTRA_AUTO_VOICE, false);
        boolean focusInput = intent.getBooleanExtra(EXTRA_FOCUS_INPUT, false);
        intent.removeExtra(EXTRA_PROMPT);
        intent.removeExtra(EXTRA_AUDIO_PATH);
        intent.removeExtra(EXTRA_AUDIO_MIME);
        intent.removeExtra(EXTRA_AUDIO_REMINDER);
        intent.removeExtra(EXTRA_AUTO_VOICE);
        intent.removeExtra(EXTRA_FOCUS_INPUT);
        if (audioPath != null && !audioPath.isEmpty()) {
            final String ap = audioPath;
            final String am = (audioMime == null || audioMime.isEmpty()) ? "audio/mp4" : audioMime;
            final boolean isRem = audioRem;
            main.postDelayed(() -> submitAudio(ap, am, isRem), 220L);
        } else if (p != null && !p.trim().isEmpty()) {
            final String fp = p.trim();
            main.postDelayed(() -> submitPrompt(fp), 240L);
        } else if (autoVoice) {
            main.postDelayed(this::launchVoice, 280L);
        } else if (focusInput && inputBox != null) {
            main.postDelayed(() -> {
                inputBox.requestFocus();
                inputBox.setSelection(inputBox.getText() == null ? 0 : inputBox.getText().length());
            }, 180L);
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
        net.shutdownNow();
        super.onDestroy();
    }

    private void addWelcomeMessage() {
        chatList.removeAllViews();
        if (hasApiKey()) {
            addBubble(false, "Halo! Gemini AI siap membantu di TV-mu.\nTekan tombol Bicara di remote, pilih salah satu ide cepat di bawah, atau ketik pertanyaanmu.");
        } else {
            addBubble(false, "Halo! Untuk mulai memakai Gemini AI di TV, masukkan API Key gratis dari Google AI Studio (aistudio.google.com/apikey).\n\nTekan tombol \"Atur API Key\" di pojok kanan atas, atau simpan lewat ADB ke file gemini_api_key.txt.");
        }
    }

    private void restoreHistoryOrWelcome() {
        while (history.length() > 0) history.remove(0);
        chatList.removeAllViews();
        String raw = getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_HISTORY, "");
        if (raw != null && !raw.isEmpty()) {
            try {
                JSONArray saved = new JSONArray(raw);
                for (int i = 0; i < saved.length(); i++) {
                    JSONObject msg = saved.optJSONObject(i);
                    if (msg == null) continue;
                    String role = msg.optString("role", "");
                    JSONArray parts = msg.optJSONArray("parts");
                    String text = (parts != null && parts.length() > 0)
                            ? parts.optJSONObject(0).optString("text", "") : "";
                    if (!text.isEmpty() && ("user".equals(role) || "model".equals(role))) {
                        history.put(msg);
                        addBubble("user".equals(role), "model".equals(role) ? cleanMarkdown(text) : text);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (history.length() == 0) {
            addWelcomeMessage();
        }
    }

    private synchronized void saveHistory() {
        while (history.length() > MAX_SAVED_TURNS) {
            history.remove(0);
        }
        getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_HISTORY, history.toString())
                .apply();
    }

    private void resetChat() {
        while (history.length() > 0) history.remove(0);
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_HISTORY).apply();
        addWelcomeMessage();
        Toast.makeText(this, "Riwayat chat dihapus", Toast.LENGTH_SHORT).show();
    }

    private void sendInputText() {
        String q = inputBox.getText() == null ? "" : inputBox.getText().toString().trim();
        if (q.isEmpty()) return;
        inputBox.setText("");
        submitPrompt(q);
    }

    private void launchVoice() {
        try {
            String lang = getIntent() != null ? getIntent().getStringExtra(EXTRA_VOICE_LANG) : null;
            Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            if (lang != null && !lang.isEmpty() && !"auto".equals(lang)) {
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang);
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang);
            } else {
                i.putExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES", new String[]{"id-ID", "en-US"});
            }
            i.putExtra(RecognizerIntent.EXTRA_PROMPT, "Tanya Gemini AI...");
            startActivityForResult(i, VOICE_REQ);
        } catch (Throwable t) {
            Toast.makeText(this, "Input suara tidak tersedia, ketik pertanyaan di kolom teks", Toast.LENGTH_SHORT).show();
            inputBox.requestFocus();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == VOICE_REQ && resultCode == RESULT_OK && data != null) {
            ArrayList<String> res = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (res != null && !res.isEmpty()) {
                String spoken = res.get(0).trim();
                if (!spoken.isEmpty()) submitPrompt(spoken);
            }
        }
    }

    private void submitAudio(String path, String mime, boolean asReminder) {
        if (busy) return;
        String apiKey = loadApiKey();
        if (apiKey.isEmpty()) {
            Toast.makeText(this, "Masukkan Gemini API Key terlebih dahulu", Toast.LENGTH_SHORT).show();
            showApiKeyDialog();
            return;
        }
        addBubble(true, asReminder ? "Rekaman pengingat dari HP..." : "Pesan suara dari HP...");
        showThinking();
        busy = true;
        net.execute(() -> {
            String reply;
            java.io.File af = new java.io.File(path);
            try {
                byte[] data = readFileBytes(af);
                if (data == null || data.length == 0) {
                    throw new Exception("Rekaman audio kosong");
                }
                String b64 = android.util.Base64.encodeToString(data, android.util.Base64.NO_WRAP);
                String instr = asReminder
                        ? "Dengarkan rekaman suara Bahasa Indonesia ini lalu ekstrak pengingat TV. Jawab singkat konfirmasinya dan sertakan tag [[ACTION:SET_REMINDER|<jam HH:MM> <nama tayangan> di <channel>]] di baris akhir."
                        : "Dengarkan perintah suara Bahasa Indonesia ini, pahami maksudnya, jawab singkat jelas, dan jalankan tag [[ACTION:...]] yang sesuai jika user meminta aksi di TV.";
                reply = callGeminiWithInlineAudio(apiKey, instr, b64, mime);
            } catch (Exception e) {
                reply = "Gagal memproses suara: " + e.getMessage();
            } finally {
                //noinspection ResultOfMethodCallIgnored
                af.delete();
            }
            final String finalReply = reply;
            main.post(() -> {
                busy = false;
                hideThinking();
                String actionNotice = executeAgentActions(finalReply);
                String visible = cleanMarkdown(finalReply);
                if (!visible.isEmpty()) addBubble(false, visible);
                if (!actionNotice.isEmpty()) addActionBadge(actionNotice);
            });
        });
    }

    private static byte[] readFileBytes(java.io.File f) throws Exception {
        try (java.io.FileInputStream fis = new java.io.FileInputStream(f);
             java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) >= 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        }
    }

    private String callGeminiWithInlineAudio(String apiKey, String instr, String b64, String mime) throws Exception {
        JSONObject inline = new JSONObject()
                .put("mime_type", mime)
                .put("data", b64);
        JSONArray uParts = new JSONArray()
                .put(new JSONObject().put("text", instr))
                .put(new JSONObject().put("inline_data", inline));
        JSONObject userMsg = new JSONObject()
                .put("role", "user")
                .put("parts", uParts);
        JSONArray reqContents = new JSONArray().put(userMsg);
        JSONObject sysInst = new JSONObject()
                .put("parts", new JSONArray().put(new JSONObject().put("text", buildDynamicSystemPrompt())));

        String activeModel = getSelectedModel();
        java.util.List<String> attempts = new ArrayList<>();
        attempts.add(activeModel);
        for (String fb : FALLBACK_CHAIN) {
            if (!attempts.contains(fb)) attempts.add(fb);
        }
        Exception lastErr = null;
        for (String model : attempts) {
            try {
                JSONObject reqBody = buildRequestBody(sysInst, reqContents, model, prefersZeroThinking(model), false);
                String resp = postModel(model, apiKey, reqBody.toString(), true);
                if (resp != null && !resp.isEmpty()) return resp;
            } catch (Exception e) {
                lastErr = e;
            }
        }
        if (lastErr != null) throw lastErr;
        throw new Exception("Server Gemini sedang sibuk.");
    }

    private void submitPrompt(String prompt) {
        if (busy) return;
        String apiKey = loadApiKey();
        if (apiKey.isEmpty()) {
            Toast.makeText(this, "Masukkan Gemini API Key terlebih dahulu", Toast.LENGTH_SHORT).show();
            showApiKeyDialog();
            return;
        }
        addBubble(true, prompt);
        showThinking();
        busy = true;

        net.execute(() -> {
            String reply;
            try {
                reply = callGemini(apiKey, prompt);
            } catch (Exception e) {
                reply = "Gagal terhubung ke Gemini: " + e.getMessage();
            }
            final String finalReply = reply;
            main.post(() -> {
                busy = false;
                hideThinking();
                String actionNotice = executeAgentActions(finalReply);
                String visible = cleanMarkdown(finalReply);
                if (!visible.isEmpty()) addBubble(false, visible);
                if (!actionNotice.isEmpty()) addActionBadge(actionNotice);
            });
        });
    }

    private String getSelectedModel() {
        SharedPreferences p = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String m = p.getString(KEY_MODEL, DEFAULT_MODEL);
        if (m == null || m.trim().isEmpty()) return DEFAULT_MODEL;
        m = m.trim();
        // Auto-migrate retired Gemini 2.x / 1.x models to latest working 3.5 Flash Lite
        if (m.startsWith("gemini-2.") || m.startsWith("gemini-1.")) {
            p.edit().putString(KEY_MODEL, DEFAULT_MODEL).apply();
            return DEFAULT_MODEL;
        }
        return m;
    }

    private boolean isWebSearchEnabled() {
        return getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_WEB_SEARCH, false);
    }

    private void updateModelUi() {
        String m = getSelectedModel();
        boolean web = isWebSearchEnabled();
        if (tvSub != null) {
            tvSub.setText("AI Agent (" + m + (web ? " · Web Search ON" : " · Mode Cepat")
                    + ") · Kontrol App, Volume, Film, Skor & EPG");
        }
        if (btnModel != null) {
            String shortName = m.replace("gemini-", "").replace("-preview", "");
            setPillText(btnModel, "Model: " + shortName);
        }
        if (btnWeb != null) {
            setPillText(btnWeb, web ? "Web: ON" : "Web: OFF");
        }
    }

    private static void setPillText(View pill, String text) {
        if (pill instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) pill;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View ch = vg.getChildAt(i);
                if (ch instanceof TextView) {
                    ((TextView) ch).setText(text);
                    return;
                }
            }
        }
    }

    private void toggleWebSearch() {
        boolean next = !isWebSearchEnabled();
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_WEB_SEARCH, next).apply();
        updateModelUi();
        Toast.makeText(this,
                next ? "Google Search Live AKTIF (info selalu terbaru)"
                        : "Google Search Live NONAKTIF",
                Toast.LENGTH_SHORT).show();
    }

    private void showModelPicker() {
        showModelPickerWithList(null);
    }

    private void showModelPickerWithList(java.util.List<String[]> dynamicModels) {
        String cur = getSelectedModel();
        java.util.List<String[]> choices = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String[] row : MODEL_CHOICES) {
            choices.add(row);
            seen.add(row[0]);
        }
        if (dynamicModels != null) {
            for (String[] row : dynamicModels) {
                if (seen.add(row[0])) choices.add(row);
            }
        }
        boolean includeFetchItem = (dynamicModels == null);
        int total = choices.size() + (includeFetchItem ? 1 : 0);
        String[] labels = new String[total];
        for (int i = 0; i < choices.size(); i++) {
            boolean active = choices.get(i)[0].equals(cur);
            labels[i] = (active ? "✓  " : "    ") + choices.get(i)[1];
        }
        if (includeFetchItem) {
            labels[total - 1] = "↻  Muat Semua Model Terbaru dari Google API...";
        }
        android.widget.ArrayAdapter<String> ad = new android.widget.ArrayAdapter<String>(
                this, android.R.layout.simple_list_item_1, labels) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView tv = (TextView) super.getView(position, convertView, parent);
                tv.setTypeface(font(500));
                tv.setTextColor(includeFetchItem && position == total - 1 ? 0xFF7DD3FC : Color.WHITE);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
                return tv;
            }
        };
        AlertDialog dlg = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Pilih Model Gemini AI Terbaru")
                .setAdapter(ad, (d, which) -> {
                    if (includeFetchItem && which == total - 1) {
                        fetchLiveModelsAndShowPicker();
                        return;
                    }
                    String chosen = choices.get(which)[0];
                    getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_MODEL, chosen).apply();
                    updateModelUi();
                    Toast.makeText(this, "Model diganti ke " + chosen, Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Tutup", null)
                .show();
        TextView tv = dlg.findViewById(android.R.id.title);
        if (tv != null) tv.setTypeface(font(600));
    }

    private void fetchLiveModelsAndShowPicker() {
        String apiKey = loadApiKey();
        if (apiKey.isEmpty()) {
            Toast.makeText(this, "Masukkan API Key dulu", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, "Mengambil daftar model terbaru dari Google...", Toast.LENGTH_SHORT).show();
        net.execute(() -> {
            java.util.List<String[]> found = new ArrayList<>();
            HttpURLConnection conn = null;
            try {
                URL u = new URL("https://generativelanguage.googleapis.com/v1beta/models?key=" + apiKey + "&pageSize=100");
                conn = (HttpURLConnection) u.openConnection();
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(12000);
                if (conn.getResponseCode() == 200) {
                    String resp = readAll(conn.getInputStream());
                    JSONArray arr = new JSONObject(resp).optJSONArray("models");
                    if (arr != null) {
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject o = arr.optJSONObject(i);
                            if (o == null) continue;
                            JSONArray methods = o.optJSONArray("supportedGenerationMethods");
                            boolean canGen = false;
                            if (methods != null) {
                                for (int j = 0; j < methods.length(); j++) {
                                    if ("generateContent".equals(methods.optString(j))) { canGen = true; break; }
                                }
                            }
                            if (!canGen) continue;
                            String id = o.optString("name", "").replace("models/", "").trim();
                            if (!id.startsWith("gemini-")) continue;
                            if (id.startsWith("gemini-2.") || id.startsWith("gemini-1.")) continue;
                            if (id.contains("tts") || id.contains("image") || id.contains("audio")
                                    || id.contains("transcribe") || id.contains("robotics")
                                    || id.contains("computer") || id.contains("banana")) continue;
                            String disp = o.optString("displayName", id).trim();
                            found.add(new String[]{id, disp + " (" + id + ")"});
                        }
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
            main.post(() -> {
                if (isFinishing()) return;
                showModelPickerWithList(found);
            });
        });
    }

    private static boolean prefersZeroThinking(String model) {
        if (model == null) return false;
        String m = model.toLowerCase(Locale.ROOT);
        return m.contains("flash") && !m.contains("lite");
    }

    private JSONObject buildRequestBody(JSONObject sysInst, JSONArray reqContents, String model,
                                        boolean useZeroThinking, boolean useWebSearch) throws Exception {
        JSONObject genCfg = new JSONObject()
                .put("temperature", 0.45)
                .put("maxOutputTokens", 1024);
        if (useZeroThinking) {
            genCfg.put("thinkingConfig", new JSONObject().put("thinkingBudget", 0));
        }
        JSONObject body = new JSONObject();
        body.put("systemInstruction", sysInst);
        body.put("contents", reqContents);
        body.put("generationConfig", genCfg);
        if (useWebSearch) {
            JSONArray tools = new JSONArray();
            tools.put(new JSONObject().put("google_search", new JSONObject()));
            body.put("tools", tools);
        }
        return body;
    }

    private String callGemini(String apiKey, String userPrompt) throws Exception {
        JSONObject userMsg = new JSONObject();
        userMsg.put("role", "user");
        JSONArray uParts = new JSONArray();
        uParts.put(new JSONObject().put("text", userPrompt));
        userMsg.put("parts", uParts);

        JSONArray reqContents = new JSONArray();
        int start = Math.max(0, history.length() - 8);
        for (int i = start; i < history.length(); i++) {
            reqContents.put(history.get(i));
        }
        reqContents.put(userMsg);

        JSONObject sysInst = new JSONObject();
        JSONArray sParts = new JSONArray();
        sParts.put(new JSONObject().put("text", buildDynamicSystemPrompt()));
        sysInst.put("parts", sParts);

        boolean useWeb = isWebSearchEnabled();
        String activeModel = getSelectedModel();

        // Build ordered model attempt list: user's chosen model first, then verified fast 3.x fallbacks
        java.util.List<String> attempts = new ArrayList<>();
        attempts.add(activeModel);
        for (String fb : FALLBACK_CHAIN) {
            if (!attempts.contains(fb)) attempts.add(fb);
        }

        String responseText = null;
        Exception lastErr = null;
        for (int idx = 0; idx < attempts.size(); idx++) {
            String model = attempts.get(idx);
            boolean fastThink = prefersZeroThinking(model);
            // 1. Optional Google Search attempt (only on user's primary model if Web: ON; silently falls back on 400/429)
            if (idx == 0 && useWeb) {
                try {
                    JSONObject webBody = buildRequestBody(sysInst, reqContents, model, fastThink, true);
                    responseText = postModel(model, apiKey, webBody.toString(), true);
                } catch (Exception ignored) {
                    responseText = null;
                }
            }
            // 2. Standard generation (with smart thinkingBudget=0 for thinking flash models, auto-retry without if 400)
            if (responseText == null || responseText.isEmpty()) {
                try {
                    JSONObject reqBody = buildRequestBody(sysInst, reqContents, model, fastThink, false);
                    responseText = postModel(model, apiKey, reqBody.toString(), fastThink);
                    if ((responseText == null || responseText.isEmpty()) && fastThink) {
                        JSONObject plainBody = buildRequestBody(sysInst, reqContents, model, false, false);
                        responseText = postModel(model, apiKey, plainBody.toString(), true);
                    }
                } catch (Exception e) {
                    lastErr = e;
                    responseText = null;
                }
            }
            if (responseText != null && !responseText.isEmpty()) break;
        }
        if (responseText == null || responseText.isEmpty()) {
            if (lastErr != null) throw lastErr;
            throw new Exception("Server Gemini sedang sibuk. Coba lagi atau pilih model Gemini 3.5 Flash Lite.");
        }

        // Save both turns into persistent history
        history.put(userMsg);
        JSONObject modelMsg = new JSONObject();
        modelMsg.put("role", "model");
        JSONArray mParts = new JSONArray();
        mParts.put(new JSONObject().put("text", responseText));
        modelMsg.put("parts", mParts);
        history.put(modelMsg);
        saveHistory();

        return responseText;
    }

    private String postModel(String model, String apiKey, String jsonBody, boolean allowSoftFail) throws Exception {
        String urlStr = "https://generativelanguage.googleapis.com/v1beta/models/"
                + model + ":generateContent?key=" + apiKey;
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(22000);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            InputStream stream = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
            String resp = readAll(stream);
            // Soft-fail on unavailable/overloaded/unsupported-arg models so fallback cascade can seamlessly recover
            if (code == 404 || code == 503 || (allowSoftFail && (code == 400 || code == 429))) return null;
            if (code == 400 || code == 403) {
                throw new Exception("API Key tidak valid atau ditolak (" + code + "). Cek kembali di API Key.");
            }
            if (code == 429) {
                return null;
            }
            if (code < 200 || code >= 300) {
                throw new Exception("HTTP " + code + (resp.isEmpty() ? "" : ": " + extractApiError(resp)));
            }
            JSONObject json = new JSONObject(resp);
            JSONArray candidates = json.optJSONArray("candidates");
            if (candidates == null || candidates.length() == 0) return null;
            JSONObject content = candidates.getJSONObject(0).optJSONObject("content");
            JSONArray parts = content != null ? content.optJSONArray("parts") : null;
            if (parts == null || parts.length() == 0) return null;
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < parts.length(); i++) {
                JSONObject part = parts.getJSONObject(i);
                if (part.optBoolean("thought", false)) continue;
                String t = part.optString("text", "");
                if (!t.isEmpty()) {
                    if (out.length() > 0) out.append('\n');
                    out.append(t);
                }
            }
            String trimmed = out.toString().trim();
            return trimmed.isEmpty() ? null : trimmed;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String extractApiError(String body) {
        try {
            JSONObject e = new JSONObject(body).optJSONObject("error");
            if (e != null) return e.optString("message", body);
        } catch (Throwable ignored) {
        }
        return body.length() > 140 ? body.substring(0, 140) : body;
    }

    private static String cleanMarkdown(String s) {
        return stripActionTags(s)
                .replace("**", "")
                .replace("## ", "")
                .replace("### ", "")
                .replace("* ", "• ")
                .trim();
    }

    private static final java.util.regex.Pattern ACTION_TAG =
            java.util.regex.Pattern.compile("\\[\\[ACTION:([A-Z_]+)(?:\\|([^\\]]*))?\\]\\]");

    private static String stripActionTags(String s) {
        if (s == null) return "";
        return ACTION_TAG.matcher(s).replaceAll("").trim();
    }

    private void addActionBadge(String msg) {
        TextView tv = label("⚡ " + msg, 12f, 600, 0xFF4ADE80);
        tv.setPadding(dp(12), dp(7), dp(12), dp(7));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(12));
        bg.setColor(0x2434D399);
        bg.setStroke(dp(1), 0x4D4ADE80);
        tv.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        chatList.addView(tv, lp);
        chatScroll.post(() -> chatScroll.fullScroll(View.FOCUS_DOWN));
    }

    private static final class InstalledApp {
        final String label;
        final String pkg;

        InstalledApp(String label, String pkg) {
            this.label = label;
            this.pkg = pkg;
        }
    }

    private java.util.List<InstalledApp> scanInstalledApps() {
        android.content.pm.PackageManager pm = getPackageManager();
        java.util.LinkedHashMap<String, InstalledApp> map = new java.util.LinkedHashMap<>();
        Intent[] queries = {
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER),
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        };
        for (Intent q : queries) {
            try {
                java.util.List<android.content.pm.ResolveInfo> infos = pm.queryIntentActivities(q, 0);
                if (infos == null) continue;
                for (android.content.pm.ResolveInfo ri : infos) {
                    if (ri.activityInfo == null) continue;
                    String pkg = ri.activityInfo.packageName;
                    if (pkg == null || pkg.isEmpty() || pkg.equals(getPackageName()) || map.containsKey(pkg)) continue;
                    CharSequence cs = ri.loadLabel(pm);
                    String lbl = cs == null ? pkg : cs.toString().trim();
                    if (lbl.isEmpty()) lbl = pkg;
                    map.put(pkg, new InstalledApp(lbl, pkg));
                }
            } catch (Throwable ignored) {}
        }
        return new ArrayList<>(map.values());
    }

    private String buildDynamicSystemPrompt() {
        StringBuilder sb = new StringBuilder(SYSTEM_PROMPT_BASE);
        try {
            java.text.SimpleDateFormat df = new java.text.SimpleDateFormat(
                    "EEEE, d MMMM yyyy HH:mm", new Locale("id", "ID"));
            sb.append("\n\nWAKTU TV SAAT INI: ").append(df.format(new java.util.Date())).append(" WIB");
        } catch (Throwable ignored) {}
        java.util.List<InstalledApp> apps = scanInstalledApps();
        if (!apps.isEmpty()) {
            sb.append("\nAPLIKASI TERINSTAL DI TV INI (nama -> package_name):\n");
            for (int i = 0; i < apps.size(); i++) {
                InstalledApp a = apps.get(i);
                if (i > 0) sb.append(", ");
                sb.append(a.label).append(" -> ").append(a.pkg);
            }
        }
        return sb.toString();
    }

    private String executeAgentActions(String rawReply) {
        if (rawReply == null) return "";
        java.util.regex.Matcher m = ACTION_TAG.matcher(rawReply);
        java.util.List<String> notices = new ArrayList<>();
        while (m.find()) {
            String cmd = m.group(1);
            String arg = m.group(2) == null ? "" : m.group(2).trim();
            String res = runSingleAction(cmd, arg);
            if (!res.isEmpty()) notices.add(res);
        }
        if (notices.isEmpty()) return "";
        StringBuilder joined = new StringBuilder();
        for (int i = 0; i < notices.size(); i++) {
            if (i > 0) joined.append("  ·  ");
            joined.append(notices.get(i));
        }
        return joined.toString();
    }

    private String runSingleAction(String cmd, String arg) {
        try {
            if ("TUNE_CHANNEL".equals(cmd) && !arg.isEmpty()) {
                main.postDelayed(() -> {
                    ChannelAutoTuner.TuneResult r = ChannelAutoTuner.tune(this, arg);
                    if (!r.ok || !r.exactChannel) {
                        Toast.makeText(this, r.message, Toast.LENGTH_LONG).show();
                    }
                }, 500L);
                return "Memindahkan TV ke " + arg + "...";
            }
            if ("REMINDER".equals(cmd) && !arg.isEmpty()) {
                ShowReminders.Item it = ShowReminders.addFromText(this, arg);
                if (it != null) {
                    String autoTxt = (it.autoSwitch && !it.channel.isEmpty()) ? " · Auto-Pindah ON" : "";
                    return "Pengingat disetel: " + it.timeLabel + " · " + it.title
                            + (it.channel.isEmpty() ? "" : " di " + it.channel) + autoTxt;
                }
                return "Format waktu belum terbaca, buka menu Pengingat TV";
            }
            if ("OPEN_APP".equals(cmd)) {
                InstalledApp app = resolveInstalledApp(arg);
                if (app != null) {
                    Intent i = getPackageManager().getLeanbackLaunchIntentForPackage(app.pkg);
                    if (i == null) i = getPackageManager().getLaunchIntentForPackage(app.pkg);
                    if (i != null) {
                        final Intent launchIntent = i;
                        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        main.postDelayed(() -> {
                            try { startActivity(launchIntent); } catch (Throwable ignored) {}
                        }, 550L);
                        return "Membuka " + app.label + "...";
                    }
                }
                return "Aplikasi \"" + arg + "\" tidak ditemukan di TV";
            }
            if ("YOUTUBE".equals(cmd) && !arg.isEmpty()) {
                String url = "https://www.youtube.com/results?search_query=" + android.net.Uri.encode(arg);
                Intent i = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url));
                if (getPackageManager().getLeanbackLaunchIntentForPackage("com.google.android.youtube.tv") != null) {
                    i.setPackage("com.google.android.youtube.tv");
                }
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                main.postDelayed(() -> {
                    try { startActivity(i); } catch (Throwable ignored) {}
                }, 550L);
                return "Mencari \"" + arg + "\" di YouTube TV...";
            }
            if ("MOVIE_HUB".equals(cmd)) {
                main.postDelayed(() -> {
                    try { startActivity(new Intent(this, MovieHubActivity.class)); } catch (Throwable ignored) {}
                }, 450L);
                return "Membuka Katalog Film & Series...";
            }
            if ("SPORTS_HUB".equals(cmd)) {
                main.postDelayed(() -> {
                    try { startActivity(new Intent(this, SportsHubActivity.class)); } catch (Throwable ignored) {}
                }, 450L);
                return "Membuka Sports Hub (Klasemen & Skor)...";
            }
            if ("TV_GUIDE".equals(cmd)) {
                main.postDelayed(() -> {
                    try { startActivity(new Intent(this, TvGuideActivity.class)); } catch (Throwable ignored) {}
                }, 450L);
                return "Membuka Jadwal TV Harian (EPG)...";
            }
            if ("WEATHER".equals(cmd)) {
                main.postDelayed(() -> {
                    try { startActivity(new Intent(this, WeatherForecastActivity.class)); } catch (Throwable ignored) {}
                }, 450L);
                return "Membuka Prakiraan Cuaca 5 Hari...";
            }
            if ("LYRICS".equals(cmd)) {
                main.postDelayed(() -> {
                    try { startActivity(new Intent(this, LyricsActivity.class)); } catch (Throwable ignored) {}
                }, 450L);
                return "Membuka Lirik Sinkron...";
            }
            if ("SPEED_TEST".equals(cmd)) {
                main.postDelayed(() -> SpeedTestDialog.show(this), 350L);
                return "Menjalankan Speed Test koneksi TV...";
            }
            if ("VOLUME".equals(cmd)) {
                return handleVolumeAction(arg);
            }
            if ("MEDIA".equals(cmd)) {
                return handleMediaAction(arg);
            }
            if ("SCREENSAVER".equals(cmd)) {
                Intent i = new Intent(Intent.ACTION_MAIN);
                i.setClassName("com.android.systemui", "com.android.systemui.Somnambulator");
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                main.postDelayed(() -> {
                    try { startActivity(i); } catch (Throwable ignored) {}
                }, 450L);
                return "Menyalakan Screensaver TV...";
            }
            if ("BOOST_RAM".equals(cmd)) {
                TvBooster.Result res = TvBooster.boost(this);
                boolean deep = HomeKeyService.running != null;
                if (deep) {
                    main.postDelayed(() -> HomeKeyService.startAllAppsCacheClean(res.freedRamMb, res.killedApps), 450L);
                    return res.summary() + " · Membersihkan cache semua aplikasi...";
                }
                return res.summary();
            }
            if ("WIFI_SETTINGS".equals(cmd)) {
                main.postDelayed(() -> {
                    try { startActivity(new Intent(android.provider.Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Throwable ignored) {}
                }, 450L);
                return "Membuka Setelan Wi-Fi...";
            }
            if ("BLUETOOTH_SETTINGS".equals(cmd)) {
                main.postDelayed(() -> {
                    try { startActivity(new Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Throwable ignored) {}
                }, 450L);
                return "Membuka Setelan Bluetooth...";
            }
            if ("STORAGE_SETTINGS".equals(cmd)) {
                main.postDelayed(() -> {
                    try { startActivity(new Intent(android.provider.Settings.ACTION_INTERNAL_STORAGE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Throwable ignored) {}
                }, 450L);
                return "Membuka Setelan Penyimpanan...";
            }
            if ("SETTINGS".equals(cmd)) {
                Intent i = new Intent(android.provider.Settings.ACTION_SETTINGS);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                main.postDelayed(() -> {
                    try { startActivity(i); } catch (Throwable ignored) {}
                }, 450L);
                return "Membuka Setelan TV...";
            }
            if ("LIVE_SCORE".equals(cmd)) {
                LiveScoreService.showTestPreview(this);
                return "Menampilkan preview Live Score bola...";
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private String handleVolumeAction(String arg) {
        android.media.AudioManager am = (android.media.AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return "";
        String a = arg == null ? "" : arg.toLowerCase(Locale.ROOT).trim();
        int max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
        if (a.equals("mute") || a.equals("diam") || a.equals("senyap")) {
            am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC,
                    android.media.AudioManager.ADJUST_MUTE, android.media.AudioManager.FLAG_SHOW_UI);
            return "Suara TV dibisukan (Mute)";
        }
        if (a.equals("unmute") || a.equals("nyala")) {
            am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC,
                    android.media.AudioManager.ADJUST_UNMUTE, android.media.AudioManager.FLAG_SHOW_UI);
            return "Suara TV diaktifkan kembali";
        }
        if (a.equals("up") || a.contains("naik") || a.contains("besar") || a.contains("kencang")) {
            for (int k = 0; k < 2; k++) {
                am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC,
                        android.media.AudioManager.ADJUST_RAISE, android.media.AudioManager.FLAG_SHOW_UI);
            }
            return "Volume TV dinaikkan";
        }
        if (a.equals("down") || a.contains("turun") || a.contains("kecil") || a.contains("pelan")) {
            for (int k = 0; k < 2; k++) {
                am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC,
                        android.media.AudioManager.ADJUST_LOWER, android.media.AudioManager.FLAG_SHOW_UI);
            }
            return "Volume TV diturunkan";
        }
        String digits = a.replaceAll("[^0-9]", "");
        if (!digits.isEmpty()) {
            int pct = Math.max(0, Math.min(100, Integer.parseInt(digits)));
            int target = Math.round((pct / 100f) * max);
            am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, target, android.media.AudioManager.FLAG_SHOW_UI);
            return "Volume TV disetel ke " + pct + "%";
        }
        return "";
    }

    private String handleMediaAction(String arg) {
        android.media.AudioManager am = (android.media.AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return "";
        String a = arg == null ? "" : arg.toLowerCase(Locale.ROOT).trim();
        int key = 0;
        String label = "";
        if (a.contains("next") || a.contains("skip") || a.contains("lanjut")) {
            key = KeyEvent.KEYCODE_MEDIA_NEXT; label = "Lagu berikutnya";
        } else if (a.contains("prev") || a.contains("sebelum")) {
            key = KeyEvent.KEYCODE_MEDIA_PREVIOUS; label = "Lagu sebelumnya";
        } else if (a.contains("pause") || a.contains("jeda") || a.contains("stop")) {
            key = KeyEvent.KEYCODE_MEDIA_PAUSE; label = "Media dijeda";
        } else if (a.contains("play") || a.contains("putar")) {
            key = KeyEvent.KEYCODE_MEDIA_PLAY; label = "Media diputar";
        }
        if (key != 0) {
            am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, key));
            am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, key));
            return label;
        }
        return "";
    }

    private InstalledApp resolveInstalledApp(String raw) {
        if (raw == null || raw.trim().isEmpty()) return null;
        java.util.List<InstalledApp> apps = scanInstalledApps();
        String q = raw.trim();
        String ql = q.toLowerCase(Locale.ROOT);
        String qNorm = normalizeAppQuery(q);

        // 1. Exact package name match
        for (InstalledApp a : apps) {
            if (a.pkg.equalsIgnoreCase(q)) return a;
        }
        // 2. Smart well-known Indonesian / TV aliases
        String aliasPkg = knownAliasPackage(qNorm);
        if (aliasPkg != null) {
            for (InstalledApp a : apps) {
                if (a.pkg.equalsIgnoreCase(aliasPkg)) return a;
            }
            if (getPackageManager().getLeanbackLaunchIntentForPackage(aliasPkg) != null
                    || getPackageManager().getLaunchIntentForPackage(aliasPkg) != null) {
                return new InstalledApp(q, aliasPkg);
            }
        }
        // 3. Exact normalized label match (handles "RCTI+" == "rcti plus" == "rcti+")
        for (InstalledApp a : apps) {
            if (normalizeAppQuery(a.label).equals(qNorm)) return a;
        }
        // 4. Contains / fuzzy match on normalized label or package name
        InstalledApp best = null;
        int bestScore = 0;
        for (InstalledApp a : apps) {
            String ln = normalizeAppQuery(a.label);
            String pn = normalizeAppQuery(a.pkg);
            int score = 0;
            if (ln.startsWith(qNorm)) score = 90;
            else if (ln.contains(qNorm) || qNorm.contains(ln) && ln.length() >= 3) score = 75;
            else if (pn.contains(qNorm) && qNorm.length() >= 3) score = 60;
            else if (ql.contains(a.label.toLowerCase(Locale.ROOT)) && a.label.length() >= 3) score = 55;
            if (score > bestScore) {
                bestScore = score;
                best = a;
            }
        }
        return best;
    }

    private static String normalizeAppQuery(String s) {
        if (s == null) return "";
        return s.toLowerCase(Locale.ROOT)
                .replace("+", "plus")
                .replaceAll("[^a-z0-9]", "");
    }

    private static String knownAliasPackage(String qNorm) {
        if (qNorm.equals("rcti") || qNorm.equals("rctiplus")) return "com.rctiplus.atv";
        if (qNorm.equals("vision") || qNorm.equals("visionplus")) return "id.visionplus.android.atv";
        if (qNorm.equals("sparkle") || qNorm.equals("sparkletv") || qNorm.equals("tv") || qNorm.equals("livetv")) return "se.hedekonsult.sparkle";
        if (qNorm.equals("yt") || qNorm.equals("youtube")) return "com.google.android.youtube.tv";
        if (qNorm.equals("ytmusic") || qNorm.equals("youtubemusic")) return "com.google.android.youtube.tvmusic";
        if (qNorm.equals("tizen") || qNorm.equals("tizentube")) return "io.gh.reisxd.tizentube.cobalt";
        if (qNorm.equals("netflix")) return "com.netflix.ninja";
        if (qNorm.equals("vidio")) return "com.vidio.android.tv";
        if (qNorm.equals("ott") || qNorm.equals("ottnavigator")) return "studio.scillarium.ottnavigator";
        if (qNorm.equals("spotify")) return "com.spotify.tv.android";
        if (qNorm.equals("sholat") || qNorm.equals("solat") || qNorm.equals("jadwalsholat") || qNorm.equals("prayertimes")) return "com.majnioui.tv.prayer";
        if (qNorm.equals("sleep") || qNorm.equals("sleeptimer")) return "io.github.luyzfernando08.sleeptimer";
        if (qNorm.equals("viu")) return "com.vuclip.viu.tv";
        if (qNorm.equals("bstation") || qNorm.equals("bilibili")) return "com.bstar.intl.tv";
        if (qNorm.equals("moviebox") || qNorm.equals("mbox")) return "com.community.mbox.tv";
        if (qNorm.equals("playstore") || qNorm.equals("googleplay") || qNorm.equals("googleplaystore")) return "com.android.vending";
        if (qNorm.equals("cuaca") || qNorm.equals("weather")) return "io.github.sumyabazar1.weather";
        return null;
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            char[] buf = new char[4096];
            int n;
            while ((n = br.read(buf)) >= 0) sb.append(buf, 0, n);
        }
        return sb.toString();
    }

    private void addBubble(boolean isUser, String text) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setGravity(isUser ? Gravity.END : Gravity.START);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wlp.bottomMargin = dp(10);

        TextView bubble = label(text, 13.5f, 400, Color.WHITE);
        bubble.setLineSpacing(dp(3), 1.0f);
        bubble.setPadding(dp(15), dp(11), dp(15), dp(11));
        bubble.setMaxWidth(dp(isUser ? 500 : 640));

        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(16));
        if (isUser) {
            bg.setColor(0x552563EB);
            bg.setStroke(dp(1), 0x6660A5FA);
        } else {
            bg.setColor(0x20FFFFFF);
            bg.setStroke(dp(1), 0x26FFFFFF);
        }
        bubble.setBackground(bg);

        wrap.addView(bubble);
        chatList.addView(wrap, wlp);
        chatScroll.post(() -> chatScroll.fullScroll(View.FOCUS_DOWN));
    }

    private void showThinking() {
        hideThinking();
        thinkingView = label(L("✨ Gemini sedang berpikir…", "✨ Gemini is thinking…"), 13f, 500, 0xFF7DD3FC);
        thinkingView.setPadding(dp(6), dp(4), dp(6), dp(8));
        chatList.addView(thinkingView);
        chatScroll.post(() -> chatScroll.fullScroll(View.FOCUS_DOWN));
    }

    private void hideThinking() {
        if (thinkingView != null) {
            chatList.removeView(thinkingView);
            thinkingView = null;
        }
    }

    private void showApiKeyDialog() {
        final EditText ed = new EditText(this);
        ed.setHint("AIzaSy...");
        ed.setText(loadApiKey());
        ed.setSingleLine(true);
        ed.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        ed.setSelection(ed.getText().length());

        FrameLayout pad = new FrameLayout(this);
        pad.setPadding(dp(22), dp(10), dp(22), dp(4));
        pad.addView(ed);

        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Gemini API Key")
                .setMessage("Dapatkan API Key gratis di aistudio.google.com/apikey lalu tempel di sini.")
                .setView(pad)
                .setPositiveButton("Simpan", (d, w) -> {
                    String key = ed.getText().toString().trim();
                    saveApiKey(key);
                    refreshApiStatus();
                    addWelcomeMessage();
                    Toast.makeText(this, key.isEmpty() ? "API Key dihapus" : "API Key tersimpan!", Toast.LENGTH_SHORT).show();
                    if (!key.isEmpty()) btnVoice.requestFocus();
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    private boolean hasApiKey() {
        return !loadApiKey().isEmpty();
    }

    private String loadApiKey() {
        SharedPreferences sp = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String saved = sp.getString(KEY_API, "").trim();
        if (!saved.isEmpty()) return saved;
        // Also allow zero-typing setup via ADB: /sdcard/Android/data/com.gathin.tvhome/files/gemini_api_key.txt
        try {
            File ext = getExternalFilesDir(null);
            if (ext != null) {
                File f = new File(ext, KEY_FILE);
                if (f.isFile() && f.length() > 10 && f.length() < 256) {
                    try (FileInputStream fis = new FileInputStream(f)) {
                        String fromFile = readAll(fis).trim();
                        if (!fromFile.isEmpty()) {
                            saveApiKey(fromFile);
                            return fromFile;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private void saveApiKey(String key) {
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_API, key).apply();
    }

    private void refreshApiStatus() {
        boolean ok = hasApiKey();
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(99));
        if (ok) {
            statusBadge.setText(L("API SIAP", "API READY"));
            statusBadge.setTextColor(0xFF052E16);
            bg.setColor(0xFF4ADE80);
        } else {
            statusBadge.setText(L("BELUM ADA API KEY", "NO API KEY"));
            statusBadge.setTextColor(0xFF451A03);
            bg.setColor(0xFFFBBF24);
        }
        statusBadge.setBackground(bg);
    }

    private void styleChatScroll(boolean focused) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(16));
        if (focused) {
            bg.setColor(0x14FFFFFF);
            bg.setStroke(dp(1.5f), 0xB87DD3FC);
        } else {
            bg.setColor(0x00000000);
            bg.setStroke(dp(1), 0x14FFFFFF);
        }
        chatScroll.setBackground(bg);
    }

    private void styleInput(boolean focused) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(99));
        bg.setColor(focused ? 0x2EFFFFFF : 0x1AFFFFFF);
        bg.setStroke(dp(1), focused ? 0xCC7DD3FC : 0x33FFFFFF);
        inputBox.setBackground(bg);
    }

    private View makeChip(String text, Runnable onClick) {
        TextView tv = label(text, 11.5f, 500, 0xE6FFFFFF);
        tv.setSingleLine(true);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(10), dp(8), dp(10), dp(8));
        tv.setFocusable(true);
        tv.setClickable(true);
        stylePill(tv, null, false);
        tv.setOnFocusChangeListener((v, f) -> {
            stylePill(tv, null, f);
            v.animate().scaleX(f ? 1.03f : 1f).scaleY(f ? 1.03f : 1f).setDuration(120).start();
        });
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private View makeActionPill(String text, int iconRes, Runnable onClick) {
        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER);
        pill.setPadding(dp(15), dp(9), dp(15), dp(9));
        pill.setFocusable(true);
        pill.setClickable(true);

        ImageView iv = null;
        if (iconRes != 0) {
            iv = new ImageView(this);
            iv.setImageResource(iconRes);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(16), dp(16));
            ilp.rightMargin = dp(7);
            pill.addView(iv, ilp);
        }
        TextView tv = label(text, 12.5f, 600, Color.WHITE);
        tv.setSingleLine(true);
        pill.addView(tv);

        final ImageView finalIv = iv;
        stylePill(tv, finalIv, false);
        pill.setBackground(pillBg(false));
        pill.setOnFocusChangeListener((v, f) -> {
            pill.setBackground(pillBg(f));
            stylePill(tv, finalIv, f);
            v.animate().scaleX(f ? 1.04f : 1f).scaleY(f ? 1.04f : 1f).setDuration(120).start();
        });
        pill.setOnClickListener(v -> onClick.run());
        return pill;
    }

    private GradientDrawable pillBg(boolean focused) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(99));
        if (focused) {
            bg.setColor(0xF2FFFFFF);
        } else {
            bg.setColor(0x1FFFFFFF);
            bg.setStroke(dp(1), 0x33FFFFFF);
        }
        return bg;
    }

    private void stylePill(TextView tv, ImageView iv, boolean focused) {
        if (tv.getParent() == null || !(tv.getParent() instanceof LinearLayout) || iv == null) {
            // Standalone chip
            if (iv == null && !(tv.getParent() instanceof LinearLayout && ((LinearLayout) tv.getParent()).isFocusable())) {
                tv.setBackground(pillBg(focused));
            }
        }
        tv.setTextColor(focused ? 0xFF0A0D14 : Color.WHITE);
        if (iv != null) iv.setImageTintList(ColorStateList.valueOf(focused ? 0xFF0A0D14 : Color.WHITE));
    }

    private TextView label(String text, float sp, int weight, int color) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        tv.setTypeface(font(weight));
        return tv;
    }

    private Typeface font(int weight) {
        try {
            Typeface base = getResources().getFont(R.font.google_sans_flex);
            return Build.VERSION.SDK_INT >= 28 ? Typeface.create(base, weight, false) : base;
        } catch (Throwable ignored) {
            return Typeface.DEFAULT;
        }
    }

    private int dp(float v) {
        return Math.round(v * density);
    }

    @Override
    public void finish() {
        super.finish();
        overridePendingTransition(0, 0);
    }
}
