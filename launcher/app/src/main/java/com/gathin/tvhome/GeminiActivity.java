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
    private static final String KEY_API = "api_key";
    private static final String KEY_HISTORY = "chat_history";
    private static final int MAX_SAVED_TURNS = 30;
    private static final String KEY_FILE = "gemini_api_key.txt";
    private static final String PRIMARY_MODEL = "gemini-3.5-flash-lite";
    private static final String FALLBACK_MODEL = "gemini-flash-lite-latest";
    private static final int VOICE_REQ = 7701;

    private static final String SYSTEM_PROMPT =
            "Kamu adalah Gemini AI Agent di Android TV (CleanYourTV). Jawab dalam Bahasa Indonesia yang santai, "
            + "jelas, padat, dan mudah dibaca di layar TV. Hindari simbol markdown ** atau ###.\n"
            + "KAMU BISA MENGENDALIKAN TV! Jika pengguna meminta melakukan aksi di TV, tambahkan TEPAT SATU tag aksi "
            + "di baris paling akhir jawabanmu:\n"
            + "- Pasang pengingat acara TV: [[ACTION:REMINDER|<jam dan acara dalam bahasa Indonesia, misal 20:00 Persib vs Persija di Indosiar>]]\n"
            + "- Buka aplikasi (sparkle/youtube/netflix/vidio/visionplus/ott/spotify/sholat/sleeptimer): [[ACTION:OPEN_APP|<nama>]]\n"
            + "- Cari video di YouTube TV: [[ACTION:YOUTUBE|<kata kunci pencarian>]]\n"
            + "- Nyalakan screensaver TV: [[ACTION:SCREENSAVER]]\n"
            + "- Bersihkan RAM & cache TV: [[ACTION:BOOST_RAM]]\n"
            + "- Buka setelan TV: [[ACTION:SETTINGS]]\n"
            + "- Tes popup live score bola: [[ACTION:LIVE_SCORE]]\n"
            + "Jangan tampilkan tag [[ACTION:...]] jika pengguna hanya bertanya informasi biasa.";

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
    private EditText inputBox;
    private View btnVoice;
    private View btnSend;
    private View btnApiKey;
    private TextView thinkingView;
    private boolean busy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        density = getResources().getDisplayMetrics().density;

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xA8030509);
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
        layout.setPadding(dp(26), dp(22), dp(26), dp(20));

        // 1. Header
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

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

        TextView tvSub = label("Model " + PRIMARY_MODEL + " · Arahkan ke area chat lalu tekan Atas/Bawah untuk gulir", 11.5f, 400, 0xA6FFFFFF);
        tvSub.setPadding(0, dp(2), 0, 0);
        titleCol.addView(tvSub);
        header.addView(titleCol);

        btnApiKey = makeActionPill("Atur API Key", 0, this::showApiKeyDialog);
        btnApiKey.setId(View.generateViewId());
        LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        klp.rightMargin = dp(8);
        header.addView(btnApiKey, klp);

        View btnReset = makeActionPill("Reset", 0, this::resetChat);
        btnReset.setId(View.generateViewId());
        header.addView(btnReset);

        layout.addView(header);

        // Subtle divider
        View div = new View(this);
        div.setBackgroundColor(0x1EFFFFFF);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        dlp.setMargins(0, dp(14), 0, dp(10));
        layout.addView(div, dlp);

        // 2. Scrollable chat area (D-pad focusable so TV remote Up/Down scrolls smoothly through history)
        chatScroll = new ScrollView(this);
        chatScroll.setId(View.generateViewId());
        chatScroll.setVerticalScrollBarEnabled(true);
        chatScroll.setScrollbarFadingEnabled(false);
        chatScroll.setFocusable(true);
        chatScroll.setClickable(false);
        chatScroll.setPadding(dp(8), dp(6), dp(10), dp(6));
        chatScroll.setClipToPadding(false);
        styleChatScroll(false);
        chatScroll.setOnFocusChangeListener((v, focused) -> styleChatScroll(focused));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        layout.addView(chatScroll, clp);

        chatList = new LinearLayout(this);
        chatList.setOrientation(LinearLayout.VERTICAL);
        chatList.setPadding(0, dp(2), 0, dp(8));
        chatScroll.addView(chatList, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 3. Quick prompt chips
        LinearLayout chipsRow = new LinearLayout(this);
        chipsRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams chlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chlp.setMargins(0, dp(8), 0, dp(10));
        String[] prompts = {
                "Buka YouTube highlight Timnas",
                "Ingatkan jam 20.00 bola di Indosiar",
                "Bersihkan RAM TV sekarang",
                "Rekomendasi film malam ini"
        };
        View firstChip = null;
        for (int i = 0; i < prompts.length; i++) {
            final String q = prompts[i];
            View chip = makeChip(q, () -> submitPrompt(q));
            chip.setId(View.generateViewId());
            chip.setNextFocusUpId(chatScroll.getId());
            if (i == 0) firstChip = chip;
            LinearLayout.LayoutParams itemLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) itemLp.leftMargin = dp(8);
            chipsRow.addView(chip, itemLp);
        }
        layout.addView(chipsRow, chlp);

        final View targetChip = firstChip;
        btnApiKey.setNextFocusDownId(chatScroll.getId());
        btnReset.setNextFocusDownId(chatScroll.getId());
        chatScroll.setNextFocusUpId(btnApiKey.getId());
        if (targetChip != null) chatScroll.setNextFocusDownId(targetChip.getId());

        chatScroll.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                if (chatScroll.canScrollVertically(-1)) {
                    chatScroll.smoothScrollBy(0, -dp(135));
                    return true;
                }
                btnApiKey.requestFocus();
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

        btnVoice = makeActionPill("Bicara", R.drawable.ic_mic, this::launchVoice);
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

        btnSend = makeActionPill("Kirim", R.drawable.ic_gemini, this::sendInputText);
        bar.addView(btnSend, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));

        layout.addView(bar);

        card.addView(layout, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(dp(780), dp(486), Gravity.CENTER);
        root.addView(card, cardLp);
        setContentView(root);

        refreshApiStatus();
        restoreHistoryOrWelcome();

        // Focus Voice button when API key is configured, or API Key button when not yet set
        if (hasApiKey()) {
            btnVoice.post(btnVoice::requestFocus);
        } else {
            btnApiKey.post(btnApiKey::requestFocus);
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
            Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "id-ID");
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
        sParts.put(new JSONObject().put("text", SYSTEM_PROMPT));
        sysInst.put("parts", sParts);

        JSONObject body = new JSONObject();
        body.put("systemInstruction", sysInst);
        body.put("contents", reqContents);
        body.put("generationConfig", new JSONObject()
                .put("temperature", 0.7)
                .put("maxOutputTokens", 512));

        String responseText = postModel(PRIMARY_MODEL, apiKey, body.toString());
        if (responseText == null) {
            responseText = postModel(FALLBACK_MODEL, apiKey, body.toString());
        }
        if (responseText == null) {
            throw new Exception("Tidak ada respons dari server Gemini.");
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

    private String postModel(String model, String apiKey, String jsonBody) throws Exception {
        String urlStr = "https://generativelanguage.googleapis.com/v1beta/models/"
                + model + ":generateContent?key=" + apiKey;
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(25000);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            InputStream stream = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
            String resp = readAll(stream);
            if (code == 404 && PRIMARY_MODEL.equals(model)) return null;
            if (code == 400 || code == 403) {
                throw new Exception("API Key tidak valid atau ditolak (" + code + "). Cek kembali di Atur API Key.");
            }
            if (code == 429) {
                throw new Exception("Batas kuota Gemini API sementara tercapai (429). Coba beberapa saat lagi.");
            }
            if (code < 200 || code >= 300) {
                throw new Exception("HTTP " + code + (resp.isEmpty() ? "" : ": " + extractApiError(resp)));
            }
            JSONObject json = new JSONObject(resp);
            JSONArray candidates = json.optJSONArray("candidates");
            if (candidates == null || candidates.length() == 0) return "Gemini tidak mengembalikan jawaban.";
            JSONObject content = candidates.getJSONObject(0).optJSONObject("content");
            JSONArray parts = content != null ? content.optJSONArray("parts") : null;
            if (parts == null || parts.length() == 0) return "Gemini tidak mengembalikan teks.";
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
            return out.toString().trim();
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

    private String executeAgentActions(String rawReply) {
        if (rawReply == null) return "";
        java.util.regex.Matcher m = ACTION_TAG.matcher(rawReply);
        if (!m.find()) return "";
        String cmd = m.group(1);
        String arg = m.group(2) == null ? "" : m.group(2).trim();
        try {
            if ("REMINDER".equals(cmd) && !arg.isEmpty()) {
                ShowReminders.Item it = ShowReminders.addFromText(this, arg);
                if (it != null) {
                    return "Pengingat otomatis disetel: " + it.timeLabel + " · " + it.title
                            + (it.channel.isEmpty() ? "" : " di " + it.channel);
                }
                return "Format waktu belum terbaca, buka menu Pengingat TV untuk atur manual";
            }
            if ("OPEN_APP".equals(cmd)) {
                String pkg = resolveAppPackage(arg);
                if (pkg != null) {
                    Intent i = getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
                    if (i == null) i = getPackageManager().getLaunchIntentForPackage(pkg);
                    if (i != null) {
                        final Intent launchIntent = i;
                        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        main.postDelayed(() -> {
                            try { startActivity(launchIntent); } catch (Throwable ignored) {}
                        }, 600L);
                        return "Membuka " + arg + "...";
                    }
                }
                return "Aplikasi " + arg + " tidak ditemukan di TV";
            }
            if ("YOUTUBE".equals(cmd) && !arg.isEmpty()) {
                String url = "https://www.youtube.com/results?search_query=" + android.net.Uri.encode(arg);
                Intent i = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url));
                i.setPackage("com.google.android.youtube.tv");
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                main.postDelayed(() -> {
                    try { startActivity(i); } catch (Throwable ignored) {}
                }, 600L);
                return "Mencari \"" + arg + "\" di YouTube TV...";
            }
            if ("SCREENSAVER".equals(cmd)) {
                Intent i = new Intent(Intent.ACTION_MAIN);
                i.setClassName("com.android.systemui", "com.android.systemui.Somnambulator");
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                main.postDelayed(() -> {
                    try { startActivity(i); } catch (Throwable ignored) {}
                }, 500L);
                return "Menyalakan Screensaver TV...";
            }
            if ("BOOST_RAM".equals(cmd)) {
                TvBooster.Result res = TvBooster.boost(this);
                boolean deep = HomeKeyService.running != null;
                if (deep) {
                    main.postDelayed(() -> HomeKeyService.startAllAppsCacheClean(res.freedRamMb, res.killedApps), 500L);
                    return res.summary() + " · Membersihkan cache semua aplikasi...";
                }
                return res.summary();
            }
            if ("SETTINGS".equals(cmd)) {
                Intent i = new Intent(android.provider.Settings.ACTION_SETTINGS);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                main.postDelayed(() -> {
                    try { startActivity(i); } catch (Throwable ignored) {}
                }, 500L);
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

    private static String resolveAppPackage(String raw) {
        String l = raw == null ? "" : raw.toLowerCase(Locale.ROOT).trim();
        if (l.contains("sparkle") || l.equals("tv") || l.contains("live tv")) return "se.hedekonsult.sparkle";
        if (l.contains("youtube")) return "com.google.android.youtube.tv";
        if (l.contains("netflix")) return "com.netflix.ninja";
        if (l.contains("vidio")) return "com.vidio.android.tv";
        if (l.contains("vision")) return "id.visionplus.android.atv";
        if (l.contains("ott")) return "studio.scillarium.ottnavigator";
        if (l.contains("spotify")) return "com.spotify.tv.android";
        if (l.contains("sholat") || l.contains("prayer")) return "com.majnioui.tv.prayer";
        if (l.contains("sleep")) return "io.github.luyzfernando08.sleeptimer";
        if (l.contains("viu")) return "com.vuclip.viu.tv";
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
        thinkingView = label("✨ Gemini sedang berpikir…", 13f, 500, 0xFF7DD3FC);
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
            statusBadge.setText("API SIAP");
            statusBadge.setTextColor(0xFF052E16);
            bg.setColor(0xFF4ADE80);
        } else {
            statusBadge.setText("BELUM ADA API KEY");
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
}
