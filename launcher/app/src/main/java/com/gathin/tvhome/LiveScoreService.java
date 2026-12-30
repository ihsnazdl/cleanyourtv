package com.gathin.tvhome;

import android.animation.ValueAnimator;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Real-time football Live Score & Goal Notification overlay service.
 * Polls ESPN public scoreboard endpoints every 60 seconds for BRI Super League (Liga 1),
 * Premier League, UEFA Champions League, La Liga, Serie A, and Timnas Indonesia.
 * Whenever Kickoff, GOAL, or Full Time occurs, displays a sleek Dark Liquid Glass scoreboard
 * card at the bottom-right corner over any foreground TV app without interrupting playback.
 */
public class LiveScoreService extends Service {
    private static final String TAG = "LiveScore";
    private static final String PREFS = "tv_live_score";
    private static final String KEY_ENABLED = "enabled";
    private static final String CHANNEL_ID = "tv_live_score_ch";
    private static final int NOTIFICATION_ID = 2003;
    private static final int POPUP_SECONDS = 28;
    private static final long POLL_MS = 60_000L;

    static final String ACTION_START_MONITOR = "com.gathin.tvhome.LIVESCORE_START";
    static final String ACTION_TEST_PREVIEW = "com.gathin.tvhome.LIVESCORE_TEST";
    static final String ACTION_SHOW_BANNER = "com.gathin.tvhome.TV_BANNER";
    static final String EXTRA_BANNER_TITLE = "banner_title";
    static final String EXTRA_BANNER_BODY = "banner_body";
    static final String EXTRA_BANNER_SECONDS = "banner_seconds";

    private static final String[][] LEAGUES = {
            {"idn.1", "BRI Super League"},
            {"idn.2", "Pegadaian Championship"},
            {"eng.1", "Premier League"},
            {"uefa.champions", "Champions League"},
            {"uefa.europa", "Europa League"},
            {"esp.1", "La Liga"},
            {"ita.1", "Serie A"},
            {"fifa.friendly", "Timnas Indonesia"}
    };
    private static final String KEY_EV_KICKOFF = "ev_kickoff";
    private static final String KEY_EV_GOAL = "ev_goal";
    private static final String KEY_EV_FT = "ev_ft";

    private static boolean defaultLeagueEnabled(String slug) {
        return !"idn.2".equals(slug) && !"uefa.europa".equals(slug);
    }

    public static boolean isLeagueEnabled(Context ctx, String slug) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean("lg_" + slug, defaultLeagueEnabled(slug));
    }

    public static void setLeagueEnabled(Context ctx, String slug, boolean on) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean("lg_" + slug, on).apply();
    }

    public static boolean isEventEnabled(Context ctx, String key) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(key, true);
    }

    public static void setEventEnabled(Context ctx, String key, boolean on) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(key, on).apply();
    }

    public static String filterSummary(Context ctx) {
        if (!isEnabled(ctx)) return "Mati";
        int on = 0;
        for (String[] lg : LEAGUES) {
            if (isLeagueEnabled(ctx, lg[0])) on++;
        }
        return on + "/" + LEAGUES.length + LauncherLocale.pick(ctx, " liga", " leagues");
    }

    static void showFilterDialog(android.app.Activity host, Runnable onSaved) {
        showFilterDialog(host, onSaved, null);
    }

    static android.app.Dialog showFilterDialog(android.app.Activity host, Runnable onSaved, Runnable onDismiss) {
        if (host == null || host.isFinishing()) return null;
        final float d = host.getResources().getDisplayMetrics().density;
        final android.app.Dialog dlg = new android.app.Dialog(host, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(GlassTheme.modalBackdropColor(host)));
            dlg.getWindow().setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
        }

        final boolean[] master = {isEnabled(host)};
        final boolean[] ev = {
                isEventEnabled(host, KEY_EV_KICKOFF),
                isEventEnabled(host, KEY_EV_GOAL),
                isEventEnabled(host, KEY_EV_FT)
        };
        final boolean[] lgOn = new boolean[LEAGUES.length];
        for (int i = 0; i < LEAGUES.length; i++) lgOn[i] = isLeagueEnabled(host, LEAGUES[i][0]);

        FrameLayout outer = new FrameLayout(host);
        outer.setClipChildren(false);
        outer.setClipToPadding(false);
        LinearLayout modal = new LinearLayout(host);
        modal.setOrientation(LinearLayout.VERTICAL);
        modal.setClipChildren(false);
        modal.setClipToPadding(false);
        modal.setPadding(Math.round(24 * d), Math.round(16 * d), Math.round(24 * d), Math.round(16 * d));
        modal.setBackground(GlassTheme.modalPanelDrawable(host, 20 * d));

        TextView kicker = staticTv(host, "CONTROL CENTER · POPUP PERTANDINGAN", 10f, 600, 0xFFFBBF24);
        kicker.setLetterSpacing(0.12f);
        modal.addView(kicker);
        TextView hdr = staticTv(host, "Pilih Liga & Momen Popup Skor", 18f, 700, Color.WHITE);
        hdr.setPadding(0, Math.round(2 * d), 0, Math.round(8 * d));
        modal.addView(hdr);

        // Master + Event toggles row
        LinearLayout evRow = new LinearLayout(host);
        evRow.setOrientation(LinearLayout.HORIZONTAL);
        evRow.setClipChildren(false);
        evRow.setClipToPadding(false);
        evRow.setPadding(Math.round(4 * d), Math.round(4 * d), Math.round(4 * d), Math.round(4 * d));
        String[] evLabels = {"Popup Skor", "Kickoff", "GOL!", "Full Time"};
        final TextView[] evBtns = new TextView[4];
        for (int i = 0; i < 4; i++) {
            final int fi = i;
            boolean active = (i == 0) ? master[0] : ev[i - 1];
            TextView b = filterChip(host, d, evLabels[i], active);
            b.setOnClickListener(v -> {
                if (fi == 0) master[0] = !master[0];
                else ev[fi - 1] = !ev[fi - 1];
                boolean cur = (fi == 0) ? master[0] : ev[fi - 1];
                styleFilterChip(d, b, cur, b.isFocused());
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Math.round(36 * d), 1f);
            if (i < 3) lp.setMarginEnd(Math.round(6 * d));
            evBtns[i] = b;
            evRow.addView(b, lp);
        }
        modal.addView(evRow);

        TextView subLbl = staticTv(host, "Liga yang Memunculkan Popup (Polling ESPN 60 detik):", 11f, 600, 0xB8FFFFFF);
        subLbl.setPadding(0, Math.round(12 * d), 0, Math.round(6 * d));
        modal.addView(subLbl);

        // 2-column league toggle grid
        LinearLayout grid = new LinearLayout(host);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setClipChildren(false);
        grid.setClipToPadding(false);
        grid.setPadding(Math.round(4 * d), Math.round(2 * d), Math.round(4 * d), Math.round(4 * d));
        for (int i = 0; i < LEAGUES.length; i += 2) {
            LinearLayout r = new LinearLayout(host);
            r.setOrientation(LinearLayout.HORIZONTAL);
            r.setClipChildren(false);
            r.setClipToPadding(false);
            for (int c = 0; c < 2; c++) {
                int idx = i + c;
                if (idx < LEAGUES.length) {
                    final int fidx = idx;
                    TextView b = filterChip(host, d, LEAGUES[idx][1], lgOn[idx]);
                    b.setOnClickListener(v -> {
                        lgOn[fidx] = !lgOn[fidx];
                        styleFilterChip(d, b, lgOn[fidx], b.isFocused());
                    });
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Math.round(38 * d), 1f);
                    if (c == 0) lp.setMarginEnd(Math.round(6 * d));
                    r.addView(b, lp);
                } else {
                    r.addView(new View(host), new LinearLayout.LayoutParams(0, Math.round(38 * d), 1f));
                }
            }
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = Math.round(6 * d);
            grid.addView(r, rlp);
        }
        modal.addView(grid);

        // Action Buttons: Batal | Simpan
        LinearLayout foot = new LinearLayout(host);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setGravity(Gravity.END);
        foot.setClipChildren(false);
        foot.setClipToPadding(false);
        foot.setPadding(Math.round(4 * d), Math.round(10 * d), Math.round(4 * d), Math.round(4 * d));

        TextView btnCancel = staticTv(host, "Batal", 12.5f, 600, Color.WHITE);
        btnCancel.setGravity(Gravity.CENTER);
        btnCancel.setPadding(Math.round(18 * d), Math.round(8 * d), Math.round(18 * d), Math.round(8 * d));
        btnCancel.setFocusable(true);
        styleFilterChip(d, btnCancel, false, false);
        btnCancel.setOnFocusChangeListener((v, f) -> styleFilterChip(d, btnCancel, false, f));
        btnCancel.setOnClickListener(v -> dlg.dismiss());
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.setMarginEnd(Math.round(8 * d));
        foot.addView(btnCancel, clp);

        TextView btnSave = staticTv(host, "Simpan", 12.5f, 700, 0xFF0A0D14);
        btnSave.setGravity(Gravity.CENTER);
        btnSave.setPadding(Math.round(22 * d), Math.round(8 * d), Math.round(22 * d), Math.round(8 * d));
        btnSave.setFocusable(true);
        styleFilterChip(d, btnSave, true, false);
        btnSave.setOnFocusChangeListener((v, f) -> styleFilterChip(d, btnSave, true, f));
        btnSave.setOnClickListener(v -> {
            setEventEnabled(host, KEY_EV_KICKOFF, ev[0]);
            setEventEnabled(host, KEY_EV_GOAL, ev[1]);
            setEventEnabled(host, KEY_EV_FT, ev[2]);
            for (int i = 0; i < LEAGUES.length; i++) setLeagueEnabled(host, LEAGUES[i][0], lgOn[i]);
            setEnabled(host, master[0]);
            android.widget.Toast.makeText(host, "Filter popup pertandingan disimpan (" + filterSummary(host) + ")",
                    android.widget.Toast.LENGTH_SHORT).show();
            if (onSaved != null) onSaved.run();
            dlg.dismiss();
        });
        foot.addView(btnSave);
        modal.addView(foot);

        FrameLayout.LayoutParams mlp = new FrameLayout.LayoutParams(Math.round(620 * d), FrameLayout.LayoutParams.WRAP_CONTENT);
        mlp.gravity = Gravity.CENTER;
        outer.addView(modal, mlp);
        dlg.setContentView(outer);
        if (onDismiss != null) {
            dlg.setOnDismissListener(di -> onDismiss.run());
        }
        dlg.show();
        evBtns[0].post(evBtns[0]::requestFocus);
        return dlg;
    }

    private static TextView filterChip(Context ctx, float d, String text, boolean active) {
        TextView b = staticTv(ctx, text, 11.5f, 600, Color.WHITE);
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(true);
        b.setFocusable(true);
        b.setClickable(true);
        Marquee.apply(b);
        styleFilterChip(d, b, active, false);
        b.setOnFocusChangeListener((v, f) -> {
            boolean cur = Boolean.TRUE.equals(v.getTag());
            styleFilterChip(d, b, cur, f);
            float s = f ? 1.03f : 1f;
            v.animate().scaleX(s).scaleY(s).setDuration(100).start();
        });
        b.setTag(active);
        return b;
    }

    private static void styleFilterChip(float d, TextView b, boolean active, boolean focused) {
        b.setTag(active);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(10 * d);
        if (focused) {
            bg.setColor(0xF5FFFFFF);
            bg.setStroke(Math.max(1, Math.round(1.5f * d)), active ? 0xFFF59E0B : 0xFFFFFFFF);
            b.setTextColor(active ? 0xFF065F46 : 0xFF0A0D14);
        } else if (active) {
            bg.setColor(0x3334D399);
            bg.setStroke(Math.max(1, Math.round(d)), 0x804ADE80);
            b.setTextColor(0xFF86EFAC);
        } else {
            bg.setColor(0x1EFFFFFF);
            bg.setStroke(Math.max(1, Math.round(d)), 0x38FFFFFF);
            b.setTextColor(0xB8FFFFFF);
        }
        b.setBackground(bg);
    }

    private static TextView staticTv(Context ctx, String text, float sp, int weight, int color) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        try {
            Typeface base = ctx.getResources().getFont(R.font.google_sans_flex);
            tv.setTypeface(Build.VERSION.SDK_INT >= 28 ? Typeface.create(base, weight, false) : base);
        } catch (Throwable ignored) {}
        return tv;
    }

    private static final class MatchState {
        String id;
        String league;
        String state; // pre, in, post
        String clock;
        String homeName;
        String awayName;
        String homeLogo;
        String awayLogo;
        int homeScore;
        int awayScore;
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tvhome-livescore");
        t.setDaemon(true);
        return t;
    });
    private final Map<String, MatchState> known = new HashMap<>();

    private WindowManager wm;
    private View overlayRoot;
    private TextView timerView;
    private ValueAnimator progressAnim;
    private int secondsRemaining = POPUP_SECONDS;
    private boolean dismissing;
    private boolean seeded;

    private final Runnable pollTask = new Runnable() {
        @Override
        public void run() {
            if (!isEnabled(LiveScoreService.this)) {
                stopForeground(true);
                stopSelf();
                return;
            }
            io.execute(LiveScoreService.this::pollAllLeagues);
            main.postDelayed(this, POLL_MS);
        }
    };

    private final Runnable tickTask = new Runnable() {
        @Override
        public void run() {
            secondsRemaining--;
            if (secondsRemaining <= 0) {
                dismissOverlay();
            } else {
                if (timerView != null) timerView.setText(secondsRemaining + "d");
                main.postDelayed(this, 1000L);
            }
        }
    };

    public static boolean isEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, true);
    }

    public static void setEnabled(Context ctx, boolean enabled) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, enabled).apply();
        if (enabled) {
            startMonitor(ctx);
        } else {
            ctx.stopService(new Intent(ctx, LiveScoreService.class));
        }
    }

    public static void startMonitor(Context ctx) {
        if (!isEnabled(ctx)) return;
        Intent i = new Intent(ctx, LiveScoreService.class);
        i.setAction(ACTION_START_MONITOR);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Throwable ignored) {
        }
    }

    public static void showTestPreview(Context ctx) {
        Intent i = new Intent(ctx, LiveScoreService.class);
        i.setAction(ACTION_TEST_PREVIEW);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Throwable ignored) {
        }
    }

    public static void showCustomBanner(Context ctx, String title, String body) {
        showCustomBanner(ctx, title, body, PopupDurations.resolveBannerSec(ctx, title));
    }

    public static void showCustomBanner(Context ctx, String title, String body, int durationSeconds) {
        int resolved = PopupDurations.resolveBannerSec(ctx, title);
        Intent i = new Intent(ctx, LiveScoreService.class);
        i.setAction(ACTION_SHOW_BANNER);
        i.putExtra(EXTRA_BANNER_TITLE, title);
        i.putExtra(EXTRA_BANNER_BODY, body);
        i.putExtra(EXTRA_BANNER_SECONDS, resolved > 0 ? resolved : durationSeconds);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        startForeground(NOTIFICATION_ID, buildSilentNotification());
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(NOTIFICATION_ID, buildSilentNotification());
        String action = intent != null ? intent.getAction() : ACTION_START_MONITOR;

        if (ACTION_SHOW_BANNER.equals(action)) {
            String t = intent.getStringExtra(EXTRA_BANNER_TITLE);
            String b = intent.getStringExtra(EXTRA_BANNER_BODY);
            int sec = intent.getIntExtra(EXTRA_BANNER_SECONDS, 20);
            showSimpleGlassBanner(t == null ? "Pesan ke TV" : t, b == null ? "" : b, sec);
            return START_STICKY;
        }

        if (ACTION_TEST_PREVIEW.equals(action)) {
            io.execute(this::runTestPreview);
            return START_STICKY;
        }

        main.removeCallbacks(pollTask);
        if (isEnabled(this)) {
            main.postDelayed(pollTask, 4000L);
        }
        return START_STICKY;
    }

    private Notification buildSilentNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "Live Score & Web Remote", NotificationManager.IMPORTANCE_MIN);
            ch.setSound(null, null);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        Notification.Builder nb = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        return nb.setContentTitle("CleanYourTV Live Score")
                .setContentText("Memantau skor bola & notifikasi TV")
                .setSmallIcon(R.drawable.ic_trophy)
                .setPriority(Notification.PRIORITY_MIN)
                .build();
    }

    private void runTestPreview() {
        // Try showing a real live/recent match from ESPN first; fall back to crisp BRI Super League sample
        MatchState pick = null;
        for (String[] lg : LEAGUES) {
            try {
                for (MatchState ms : fetchLeague(lg[0], lg[1])) {
                    if ("in".equals(ms.state)) {
                        pick = ms;
                        break;
                    }
                    if (pick == null) pick = ms;
                }
            } catch (Throwable ignored) {
            }
            if (pick != null && "in".equals(pick.state)) break;
        }
        if (pick == null) {
            pick = new MatchState();
            pick.league = "BRI SUPER LEAGUE";
            pick.state = "in";
            pick.clock = "67'";
            pick.homeName = "Persib";
            pick.awayName = "Persija";
            pick.homeScore = 2;
            pick.awayScore = 1;
            pick.homeLogo = "https://a.espncdn.com/i/teamlogos/soccer/500/19707.png";
            pick.awayLogo = "https://a.espncdn.com/i/teamlogos/soccer/500/19708.png";
        }
        final MatchState m = pick;
        final String badge = "in".equals(m.state) ? "⚽ LIVE SCORE · " + m.league
                : ("post".equals(m.state) ? "FULL TIME · " + m.league : "⚽ GOL! · " + m.league);
        if ("pre".equals(m.state)) {
            m.homeScore = 2;
            m.awayScore = 1;
            m.clock = "67'";
        }
        Bitmap hBmp = downloadLogo(m.homeLogo);
        Bitmap aBmp = downloadLogo(m.awayLogo);
        main.post(() -> showScoreOverlay(badge, m, hBmp, aBmp));
    }

    private void pollAllLeagues() {
        boolean wantKo = isEventEnabled(this, KEY_EV_KICKOFF);
        boolean wantGoal = isEventEnabled(this, KEY_EV_GOAL);
        boolean wantFt = isEventEnabled(this, KEY_EV_FT);
        for (String[] lg : LEAGUES) {
            if (!isLeagueEnabled(this, lg[0])) continue;
            try {
                for (MatchState cur : fetchLeague(lg[0], lg[1].toUpperCase(Locale.ROOT))) {
                    MatchState prev = known.get(cur.id);
                    known.put(cur.id, cur);
                    if (!seeded || prev == null) continue;

                    String alertBadge = null;
                    if (wantKo && "pre".equals(prev.state) && "in".equals(cur.state)) {
                        alertBadge = "KICKOFF · " + cur.league;
                    } else if (wantGoal && "in".equals(cur.state)
                            && (cur.homeScore > prev.homeScore || cur.awayScore > prev.awayScore)) {
                        alertBadge = "⚽ GOL! · " + cur.league;
                    } else if (wantFt && "in".equals(prev.state) && "post".equals(cur.state)) {
                        alertBadge = "FULL TIME · " + cur.league;
                    }

                    if (alertBadge != null) {
                        final String b = alertBadge;
                        final MatchState snap = cur;
                        Bitmap hBmp = downloadLogo(snap.homeLogo);
                        Bitmap aBmp = downloadLogo(snap.awayLogo);
                        main.post(() -> showScoreOverlay(b, snap, hBmp, aBmp));
                        return; // One popup per poll cycle so popups never clash
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        seeded = true;
    }

    private static java.util.List<MatchState> fetchLeague(String slug, String leagueLabel) throws Exception {
        java.util.List<MatchState> out = new java.util.ArrayList<>();
        String url = "https://site.api.espn.com/apis/site/v2/sports/soccer/" + slug + "/scoreboard";
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(6000);
        conn.setReadTimeout(7000);
        conn.setRequestProperty("User-Agent", "CleanYourTV/2");
        try {
            if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) return out;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                char[] buf = new char[4096];
                int n;
                while ((n = br.read(buf)) >= 0) sb.append(buf, 0, n);
            }
            JSONObject root = new JSONObject(sb.toString());
            JSONArray events = root.optJSONArray("events");
            if (events == null) return out;
            for (int i = 0; i < events.length(); i++) {
                JSONObject ev = events.optJSONObject(i);
                if (ev == null) continue;
                JSONArray comps = ev.optJSONArray("competitions");
                if (comps == null || comps.length() == 0) continue;
                JSONObject comp = comps.getJSONObject(0);
                JSONArray teams = comp.optJSONArray("competitors");
                if (teams == null || teams.length() < 2) continue;

                JSONObject home = null, away = null;
                for (int j = 0; j < teams.length(); j++) {
                    JSONObject c = teams.getJSONObject(j);
                    if ("home".equals(c.optString("homeAway"))) home = c;
                    else away = c;
                }
                if (home == null || away == null) continue;
                String hName = home.getJSONObject("team").optString("shortDisplayName",
                        home.getJSONObject("team").optString("displayName", "Home"));
                String aName = away.getJSONObject("team").optString("shortDisplayName",
                        away.getJSONObject("team").optString("displayName", "Away"));

                if ("fifa.friendly".equals(slug)) {
                    String low = (hName + " " + aName).toLowerCase(Locale.ROOT);
                    if (!low.contains("indonesia")) continue;
                }

                JSONObject status = comp.optJSONObject("status");
                JSONObject stType = status != null ? status.optJSONObject("type") : null;
                String st = stType != null ? stType.optString("state", "pre") : "pre";
                String clock = stType != null ? stType.optString("shortDetail", "") : "";

                MatchState ms = new MatchState();
                ms.id = slug + "_" + ev.optString("id", hName + aName);
                ms.league = leagueLabel;
                ms.state = st;
                ms.clock = clock;
                ms.homeName = hName;
                ms.awayName = aName;
                ms.homeLogo = home.getJSONObject("team").optString("logo", "");
                ms.awayLogo = away.getJSONObject("team").optString("logo", "");
                ms.homeScore = parseScore(home.optString("score", "0"));
                ms.awayScore = parseScore(away.optString("score", "0"));
                out.add(ms);
            }
        } finally {
            conn.disconnect();
        }
        return out;
    }

    private static int parseScore(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static Bitmap downloadLogo(String urlStr) {
        if (urlStr == null || !urlStr.startsWith("http")) return null;
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(5000);
            if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = conn.getInputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
            }
            byte[] data = out.toByteArray();
            Bitmap raw = BitmapFactory.decodeByteArray(data, 0, data.length);
            if (raw == null) return null;
            return Bitmap.createScaledBitmap(raw, 72, 72, true);
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private void showScoreOverlay(String badge, MatchState m, Bitmap homeBmp, Bitmap awayBmp) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) return;
        removeViewNow();
        dismissing = false;
        main.removeCallbacks(tickTask);
        secondsRemaining = PopupDurations.liveScoreSec(this);

        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (wm == null) return;

        GlassTheme.SoftShadowFrame wrapper = new GlassTheme.SoftShadowFrame(this, dp(20));
        int shadowPad = wrapper.shadowPadPx();

        LiquidScoreCard card = new LiquidScoreCard(this, dp(20));
        card.setElevation(0f);
        card.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(20));
            }
        });
        card.setClipToOutline(true);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);

        LinearLayout pad = new LinearLayout(this);
        pad.setOrientation(LinearLayout.VERTICAL);
        pad.setPadding(dp(16), dp(12), dp(16), dp(12));

        // Header row: badge + clock + countdown
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvBadge = label(badge.toUpperCase(Locale.ROOT), 9.5f, 700, 0xFFFBBF24);
        tvBadge.setLetterSpacing(0.09f);
        Marquee.apply(tvBadge);
        tvBadge.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        top.addView(tvBadge);

        if (m.clock != null && !m.clock.isEmpty()) {
            TextView tvClk = label(m.clock, 10f, 600, 0xFF4ADE80);
            tvClk.setPadding(dp(6), 0, dp(8), 0);
            top.addView(tvClk);
        }

        timerView = label(secondsRemaining + "d", 10f, 400, 0x80FFFFFF);
        top.addView(timerView);
        pad.addView(top);

        // Scoreboard row: Home logo + Home name | Score | Away name + Away logo
        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.HORIZONTAL);
        mid.setGravity(Gravity.CENTER_VERTICAL);
        mid.setPadding(0, dp(8), 0, dp(2));

        mid.addView(teamCol(m.homeName, homeBmp));

        TextView score = label(m.homeScore + " - " + m.awayScore, 24f, 700, Color.WHITE);
        score.setGravity(Gravity.CENTER);
        score.setPadding(dp(12), 0, dp(12), 0);
        mid.addView(score);

        mid.addView(teamCol(m.awayName, awayBmp));
        pad.addView(mid);
        body.addView(pad);

        // Progress bar
        FrameLayout track = new FrameLayout(this);
        track.setBackgroundColor(0x18FFFFFF);
        body.addView(track, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(2.5f)));

        View fill = new View(this);
        fill.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFFFBBF24, 0xFF34D399}
        ));
        track.addView(fill, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        card.addView(body, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        wrapper.addView(card, new FrameLayout.LayoutParams(
                dp(348), FrameLayout.LayoutParams.WRAP_CONTENT));

        attachAndAnimate(wrapper, card, fill, shadowPad);
    }

    private void showSimpleGlassBanner(String title, String bodyText, int durationSeconds) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) return;
        removeViewNow();
        dismissing = false;
        main.removeCallbacks(tickTask);
        secondsRemaining = Math.max(3, durationSeconds);

        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (wm == null) return;

        GlassTheme.SoftShadowFrame wrapper = new GlassTheme.SoftShadowFrame(this, dp(20));
        int shadowPad = wrapper.shadowPadPx();

        LiquidScoreCard card = new LiquidScoreCard(this, dp(20));
        card.setElevation(0f);
        card.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(20));
            }
        });
        card.setClipToOutline(true);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);

        LinearLayout pad = new LinearLayout(this);
        pad.setOrientation(LinearLayout.VERTICAL);
        pad.setPadding(dp(16), dp(13), dp(16), dp(12));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        TextView ey = label(title.toUpperCase(Locale.ROOT), 10f, 600, 0xFF7DD3FC);
        ey.setLetterSpacing(0.09f);
        Marquee.apply(ey);
        ey.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        top.addView(ey);
        timerView = label(secondsRemaining + "d", 10f, 400, 0x80FFFFFF);
        top.addView(timerView);
        pad.addView(top);

        TextView msg = label(bodyText, 14f, 500, Color.WHITE);
        msg.setPadding(0, dp(4), 0, 0);
        msg.setMaxLines(3);
        msg.setLineSpacing(dp(1.5f), 1f);
        pad.addView(msg);
        body.addView(pad);

        FrameLayout track = new FrameLayout(this);
        track.setBackgroundColor(0x18FFFFFF);
        body.addView(track, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(2.5f)));

        View fill = new View(this);
        fill.setBackground(new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFF38BDF8, 0xFF818CF8}
        ));
        track.addView(fill, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        card.addView(body, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        wrapper.addView(card, new FrameLayout.LayoutParams(
                dp(336), FrameLayout.LayoutParams.WRAP_CONTENT));

        attachAndAnimate(wrapper, card, fill, shadowPad);
    }

    private LinearLayout teamCol(String name, Bitmap bmp) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        ImageView iv = new ImageView(this);
        if (bmp != null) {
            iv.setImageBitmap(bmp);
        } else {
            iv.setImageResource(R.drawable.ic_trophy);
            iv.setImageTintList(android.content.res.ColorStateList.valueOf(0xFFFBBF24));
        }
        col.addView(iv, new LinearLayout.LayoutParams(dp(30), dp(30)));

        TextView tv = label(name, 11.5f, 500, 0xE6FFFFFF);
        Marquee.apply(tv);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(0, dp(4), 0, 0);
        col.addView(tv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return col;
    }

    private void attachAndAnimate(FrameLayout wrapper, View card, View fill, int shadowPad) {
        int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_SYSTEM_ALERT;
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
        );
        lp.gravity = Gravity.BOTTOM | Gravity.END;
        lp.x = dp(34) - shadowPad;
        lp.y = dp(28) - shadowPad;

        try {
            Marquee.applyTree(card);
            GlassTheme.enhanceLightReadability(card);
            wm.addView(wrapper, lp);
            overlayRoot = wrapper;
        } catch (Throwable t) {
            Log.e(TAG, "addView failed: " + t);
            return;
        }

        card.setAlpha(0f);
        card.setTranslationY(dp(18));
        card.setScaleX(0.95f);
        card.setScaleY(0.95f);
        card.animate()
                .alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                .setDuration(360L)
                .setInterpolator(new DecelerateInterpolator(2.2f))
                .start();

        fill.setPivotX(0f);
        progressAnim = ValueAnimator.ofFloat(1f, 0f);
        progressAnim.setDuration(secondsRemaining * 1000L);
        progressAnim.setInterpolator(new LinearInterpolator());
        progressAnim.addUpdateListener(a -> fill.setScaleX((float) a.getAnimatedValue()));
        progressAnim.start();
        main.postDelayed(tickTask, 1000L);
    }

    private void dismissOverlay() {
        if (dismissing) return;
        dismissing = true;
        main.removeCallbacks(tickTask);
        if (progressAnim != null) {
            progressAnim.cancel();
            progressAnim = null;
        }
        final View root = overlayRoot;
        if (root == null) return;
        View card = root instanceof FrameLayout && ((FrameLayout) root).getChildCount() > 0
                ? ((FrameLayout) root).getChildAt(0) : root;
        card.animate()
                .alpha(0f).translationY(dp(12)).scaleX(0.97f).scaleY(0.97f)
                .setDuration(400L)
                .withEndAction(this::removeViewNow)
                .start();
    }

    private void removeViewNow() {
        if (progressAnim != null) {
            progressAnim.cancel();
            progressAnim = null;
        }
        if (overlayRoot != null && wm != null) {
            try {
                wm.removeViewImmediate(overlayRoot);
            } catch (Throwable ignored) {
            }
            overlayRoot = null;
        }
    }

    @Override
    public void onDestroy() {
        main.removeCallbacks(pollTask);
        main.removeCallbacks(tickTask);
        io.shutdownNow();
        removeViewNow();
        super.onDestroy();
    }

    private TextView label(String text, float sp, int weight, int color) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        try {
            Typeface base = getResources().getFont(R.font.google_sans_flex);
            tv.setTypeface(Build.VERSION.SDK_INT >= 28 ? Typeface.create(base, weight, false) : base);
        } catch (Throwable ignored) {
        }
        return tv;
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    static final class LiquidScoreCard extends FrameLayout {
        private final float radius;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sheen = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint innerRim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF b = new RectF();
        private final RectF rb = new RectF();
        private final RectF irb = new RectF();
        private final float sw;
        private final float innerInset;

        LiquidScoreCard(Context ctx, float r) {
            super(ctx);
            this.radius = r;
            float d = ctx.getResources().getDisplayMetrics().density;
            this.sw = Math.max(1.5f, d * 1.15f);
            this.innerInset = 1.6f * d;
            setWillNotDraw(false);
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(sw);
            innerRim.setStyle(Paint.Style.STROKE);
            innerRim.setStrokeWidth(Math.max(0.85f, d * 0.85f));
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (w <= 0 || h <= 0) return;
            b.set(0, 0, w, h);
            rb.set(sw * 0.5f, sw * 0.5f, w - sw * 0.5f, h - sw * 0.5f);
            float ih = innerInset + innerRim.getStrokeWidth() * 0.5f;
            irb.set(ih, ih, w - ih, h - ih);
            boolean dark = GlassTheme.isDark(getContext());
            int adaptGlow = GlassBackdrop.getTintArgb(dark ? 0x1E : 0x2A);
            if (dark) {
                fill.setShader(new LinearGradient(0, 0, 0, h,
                        new int[]{0xED090D16, 0xF3060910, 0xF804060B},
                        new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
                sheen.setShader(new LinearGradient(0, 0, 0, h * 0.52f,
                        new int[]{0x1AFFFFFF, 0x06FFFFFF, 0x00FFFFFF},
                        new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
                glow.setShader(new RadialGradient(w * 0.5f, h * 0.15f, w * 0.65f,
                        new int[]{adaptGlow, 0x10FBBF24, 0x00000000},
                        new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
                rim.setShader(new LinearGradient(0, 0, w * 0.35f, h,
                        new int[]{0x64FFFFFF, 0x22FFFFFF, 0x16FFFFFF, 0x3AFFFFFF},
                        new float[]{0f, 0.28f, 0.78f, 1f}, Shader.TileMode.CLAMP));
                innerRim.setShader(new LinearGradient(0, h, w * 0.25f, 0,
                        new int[]{0x22FFFFFF, 0x08FFFFFF, 0x1EFFFFFF},
                        new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
            } else {
                fill.setShader(new LinearGradient(0, 0, 0, h,
                        new int[]{0xD03C5678, 0xDC2E4564, 0xE4243752},
                        new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
                sheen.setShader(new LinearGradient(0, 0, 0, h * 0.50f,
                        new int[]{0x38FFFFFF, 0x10FFFFFF, 0x00FFFFFF},
                        new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
                glow.setShader(new RadialGradient(w * 0.5f, h * 0.15f, w * 0.65f,
                        new int[]{adaptGlow, 0x20FBBF24, 0x00000000},
                        new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
                rim.setShader(new LinearGradient(0, 0, w * 0.35f, h,
                        new int[]{0xE6FFFFFF, 0x5EFFFFFF, 0x3EFFFFFF, 0x98FFFFFF},
                        new float[]{0f, 0.28f, 0.78f, 1f}, Shader.TileMode.CLAMP));
                innerRim.setShader(new LinearGradient(0, h, w * 0.25f, 0,
                        new int[]{0x4CFFFFFF, 0x14FFFFFF, 0x46FFFFFF},
                        new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            canvas.drawRoundRect(b, radius, radius, fill);
            canvas.drawRoundRect(b, radius, radius, glow);
            canvas.drawRoundRect(b, radius, radius, sheen);
            canvas.drawRoundRect(irb, Math.max(0f, radius - innerInset), Math.max(0f, radius - innerInset), innerRim);
            canvas.drawRoundRect(rb, radius, radius, rim);
            super.onDraw(canvas);
        }
    }
}
