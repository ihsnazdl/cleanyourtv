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
            {"idn.1", "BRI SUPER LEAGUE"},
            {"eng.1", "PREMIER LEAGUE"},
            {"uefa.champions", "CHAMPIONS LEAGUE"},
            {"esp.1", "LA LIGA"},
            {"ita.1", "SERIE A"},
            {"fifa.friendly", "TIMNAS INDONESIA"}
    };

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
        for (String[] lg : LEAGUES) {
            try {
                for (MatchState cur : fetchLeague(lg[0], lg[1])) {
                    MatchState prev = known.get(cur.id);
                    known.put(cur.id, cur);
                    if (!seeded || prev == null) continue;

                    String alertBadge = null;
                    if ("pre".equals(prev.state) && "in".equals(cur.state)) {
                        alertBadge = "KICKOFF · " + cur.league;
                    } else if ("in".equals(cur.state)
                            && (cur.homeScore > prev.homeScore || cur.awayScore > prev.awayScore)) {
                        alertBadge = "⚽ GOL! · " + cur.league;
                    } else if ("in".equals(prev.state) && "post".equals(cur.state)) {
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

        FrameLayout wrapper = new FrameLayout(this);
        wrapper.setClipChildren(false);
        wrapper.setClipToPadding(false);
        int shadowPad = dp(10);
        wrapper.setPadding(shadowPad, shadowPad, shadowPad, shadowPad);

        LiquidScoreCard card = new LiquidScoreCard(this, dp(20));
        card.setElevation(dp(14));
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
        tvBadge.setSingleLine(true);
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

        FrameLayout wrapper = new FrameLayout(this);
        int shadowPad = dp(10);
        wrapper.setPadding(shadowPad, shadowPad, shadowPad, shadowPad);

        LiquidScoreCard card = new LiquidScoreCard(this, dp(20));
        card.setElevation(dp(14));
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
        ey.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        top.addView(ey);
        timerView = label(secondsRemaining + "d", 10f, 400, 0x80FFFFFF);
        top.addView(timerView);
        pad.addView(top);

        TextView msg = label(bodyText, 14.5f, 500, Color.WHITE);
        msg.setPadding(0, dp(4), 0, 0);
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
        tv.setSingleLine(true);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(0, dp(4), 0, 0);
        col.addView(tv);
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
        private final RectF b = new RectF();
        private final RectF rb = new RectF();
        private final float sw;

        LiquidScoreCard(Context ctx, float r) {
            super(ctx);
            this.radius = r;
            this.sw = Math.max(1.5f, ctx.getResources().getDisplayMetrics().density * 1.15f);
            setWillNotDraw(false);
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(sw);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (w <= 0 || h <= 0) return;
            b.set(0, 0, w, h);
            rb.set(sw * 0.5f, sw * 0.5f, w - sw * 0.5f, h - sw * 0.5f);
            fill.setShader(new LinearGradient(0, 0, 0, h,
                    new int[]{0xDB0C1018, 0xE8070A10, 0xF005070C},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            sheen.setShader(new LinearGradient(0, 0, 0, h * 0.52f,
                    new int[]{0x26FFFFFF, 0x0AFFFFFF, 0x00FFFFFF},
                    new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
            glow.setShader(new RadialGradient(w * 0.5f, h * 0.15f, w * 0.65f,
                    new int[]{0x29FBBF24, 0x1034D399, 0x00000000},
                    new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
            rim.setShader(new LinearGradient(0, 0, 0, h,
                    new int[]{0x60FFFFFF, 0x26FFFFFF, 0x1AFFFFFF, 0x33FFFFFF},
                    new float[]{0f, 0.28f, 0.78f, 1f}, Shader.TileMode.CLAMP));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            canvas.drawRoundRect(b, radius, radius, fill);
            canvas.drawRoundRect(b, radius, radius, glow);
            canvas.drawRoundRect(b, radius, radius, sheen);
            canvas.drawRoundRect(rb, radius, radius, rim);
            super.onDraw(canvas);
        }
    }
}
