package com.gathin.tvhome;

import android.animation.ObjectAnimator;
import android.app.Activity;
import android.view.animation.DecelerateInterpolator;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Full-screen Sports Hub: Live Standings + Recent/Live/Upcoming Scores across 15 major leagues
 * (BRI Super League, Timnas WCQ Asia, AFC Champions, Premier League, La Liga, Serie A, Bundesliga,
 * Ligue 1, Eredivisie, UEFA Champions & Europa League, FA Cup, Saudi Pro League, MLS, and NBA).
 */
public class SportsHubActivity extends Activity {
    // {sportPath, leagueSlug, displayName}
    private static final String[][] LEAGUES = {
            {"timnas", "timnas_id", "Timnas Indonesia"},
            {"ileague", ILeagueClient.SLUG_BRI, "BRI Super League"},
            {"ileague", ILeagueClient.SLUG_PEGADAIAN, "Pegadaian Championship"},
            {"ileague", ILeagueClient.SLUG_CUP, "I.League Cup"},
            {"soccer", "fifa.worldq.afc", "WCQ Asia"},
            {"soccer", "aff.championship", "Piala AFF"},
            {"soccer", "afc.champions", "AFC Champions"},
            {"soccer", "eng.1", "Premier League"},
            {"soccer", "esp.1", "La Liga"},
            {"soccer", "ita.1", "Serie A"},
            {"soccer", "ger.1", "Bundesliga"},
            {"soccer", "fra.1", "Ligue 1"},
            {"soccer", "ned.1", "Eredivisie"},
            {"soccer", "uefa.champions", "Champions League"},
            {"soccer", "uefa.europa", "Europa League"},
            {"soccer", "eng.fa", "FA Cup"},
            {"soccer", "ksa.1", "Saudi Pro League"},
            {"soccer", "usa.1", "MLS"},
            {"basketball", "nba", "NBA Basket"},
            {"bwf", "bwf", "BWF Badminton"},
            {"volley", "volley", "Voli (Proliga/VNL)"},
            {"tennis", "atp", "Tenis ATP"},
            {"f1", "f1", "Formula 1"}
    };

    private static final class Row {
        String sectionHeader; // non-null if this row is a conference/group banner
        String rank, team, col3, col4, col5, col6;
    }

    private static final class MatchItem {
        String status, home, away, score, state;
    }

    private static final class LeagueData {
        final List<Row> standings;
        final List<MatchItem> matches;
        LeagueData(List<Row> s, List<MatchItem> m) { this.standings = s; this.matches = m; }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService net = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "tvhome-sports-hub");
        t.setDaemon(true);
        return t;
    });
    private final java.util.Map<String, LeagueData> cache = new java.util.concurrent.ConcurrentHashMap<>();
    private Runnable pendingFetch;

    private final List<TextView> tabs = new ArrayList<>();
    private HorizontalScrollView tabScroll;
    private LinearLayout tableHeaderHost;
    private LinearLayout standingsList;
    private LinearLayout scoresList;
    private TextView standingsTitle;
    private TextView scoresTitle;
    private int activeLeague = 0;
    private int loadSeq = 0;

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
        buildUi();
        selectLeague(0, true);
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

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setClipChildren(false);
        root.setClipToPadding(false);
        root.setBackground(GlassTheme.hubRootDrawable(this,
                new int[]{0xFF0A1424, 0xFF06080E, 0xFF101D2B},
                new int[]{0xFF26446B, 0xFF1E3454, 0xFF2B4D6F}
        ));

        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setClipChildren(false);
        outer.setClipToPadding(false);
        outer.setPadding(dp(44), dp(22), dp(44), dp(22));

        // Header Row
        LinearLayout titleBar = new LinearLayout(this);
        titleBar.setOrientation(LinearLayout.HORIZONTAL);
        titleBar.setGravity(Gravity.CENTER_VERTICAL);
        TextView ttl = label(L("PUSAT OLAHRAGA · KLASEMEN & SKOR", "SPORTS HUB · STANDINGS & SCORES"), 20f, 600, Color.WHITE);
        ttl.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        titleBar.addView(ttl);
        titleBar.addView(label(LEAGUES.length + " Liga & Kompetisi Live  ·  Geser Kiri/Kanan Pilih Liga", 11f, 400, 0xA8FFFFFF));
        LinearLayout.LayoutParams tblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tblp.bottomMargin = dp(10);
        outer.addView(titleBar, tblp);

        // Horizontally Scrollable League Tabs (strictly clipped to bounds so fade never bleeds past margin)
        tabScroll = new HorizontalScrollView(this);
        tabScroll.setHorizontalScrollBarEnabled(false);
        tabScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        tabScroll.setClipChildren(true);
        tabScroll.setClipToPadding(true);
        tabScroll.setOutlineProvider(android.view.ViewOutlineProvider.BOUNDS);
        tabScroll.setClipToOutline(true);
        tabScroll.setHorizontalFadingEdgeEnabled(true);
        tabScroll.setFadingEdgeLength(dp(44));
        LinearLayout tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setClipChildren(false);
        tabRow.setClipToPadding(false);
        tabRow.setPadding(dp(10), dp(10), dp(10), dp(10));
        for (int i = 0; i < LEAGUES.length; i++) {
            final int idx = i;
            TextView tab = label(LEAGUES[i][2], 12f, 600, Color.WHITE);
            tab.setPadding(dp(13), dp(7), dp(13), dp(7));
            tab.setSingleLine(true);
            tab.setFocusable(true);
            tab.setClickable(true);
            tab.setOnFocusChangeListener((v, f) -> {
                if (f) {
                    if (activeLeague != idx) selectLeague(idx, false);
                    tabScroll.post(() -> {
                        int targetX = Math.max(0, v.getLeft() - (tabScroll.getWidth() - v.getWidth()) / 2);
                        Object prevAnim = tabScroll.getTag();
                        if (prevAnim instanceof ObjectAnimator) ((ObjectAnimator) prevAnim).cancel();
                        ObjectAnimator oa = ObjectAnimator.ofInt(tabScroll, "scrollX", tabScroll.getScrollX(), targetX);
                        oa.setDuration(155L);
                        oa.setInterpolator(new DecelerateInterpolator(1.6f));
                        tabScroll.setTag(oa);
                        oa.start();
                    });
                }
                updateTabs();
            });
            tab.setOnClickListener(v -> selectLeague(idx, true));
            tab.setOnKeyListener((v, kc, ev) -> {
                if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (kc == KeyEvent.KEYCODE_DPAD_UP) return true;
                if (kc == KeyEvent.KEYCODE_DPAD_DOWN) {
                    int pane = (activeLeague >= 0 && activeLeague < lastPaneByLeague.length)
                            ? lastPaneByLeague[activeLeague] : lastFocusedPane;
                    View targetPane = (pane == 1 && scScrollRef != null) ? scScrollRef : stScrollRef;
                    if (targetPane != null) targetPane.requestFocus();
                    return true;
                }
                if (kc == KeyEvent.KEYCODE_DPAD_LEFT) {
                    if (idx > 0) tabs.get(idx - 1).requestFocus();
                    return true;
                }
                if (kc == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (idx + 1 < tabs.size()) tabs.get(idx + 1).requestFocus();
                    return true;
                }
                return false;
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(7);
            tabRow.addView(tab, lp);
            tabs.add(tab);
        }
        tabScroll.addView(tabRow);
        LinearLayout.LayoutParams topLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        topLp.bottomMargin = dp(14);
        outer.addView(tabScroll, topLp);

        // Two Light Liquid Glass Panes
        LinearLayout panes = new LinearLayout(this);
        panes.setOrientation(LinearLayout.HORIZONTAL);

        // Left: Standings table
        LiquidGlassWidgetLayout leftCard = new LiquidGlassWidgetLayout(this);
        leftCard.setLiquidAccent(0x1C38BDF8, 0x0A4ADE80, 0.25f);
        leftCard.setOrientation(LinearLayout.VERTICAL);
        leftCard.setPadding(dp(18), dp(14), dp(18), dp(14));
        standingsTitle = label(L("KLASEMEN", "STANDINGS"), 11f, 600, 0xFF7DD3FC);
        standingsTitle.setLetterSpacing(0.12f);
        standingsTitle.setPadding(0, 0, 0, dp(6));
        leftCard.addView(standingsTitle);

        tableHeaderHost = new LinearLayout(this);
        tableHeaderHost.setOrientation(LinearLayout.VERTICAL);
        leftCard.addView(tableHeaderHost);

        FrameLayout stWrap = new FrameLayout(this);
        stWrap.setClipChildren(true);
        stWrap.setClipToPadding(true);
        stWrap.setOutlineProvider(android.view.ViewOutlineProvider.BOUNDS);
        stWrap.setClipToOutline(true);
        ScrollView stScroll = new ScrollView(this);
        stScrollRef = stScroll;
        stScroll.setVerticalScrollBarEnabled(false);
        stScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        stScroll.setClipChildren(true);
        stScroll.setClipToPadding(true);
        stScroll.setOutlineProvider(android.view.ViewOutlineProvider.BOUNDS);
        stScroll.setClipToOutline(true);
        stScroll.setFocusable(true);
        stScroll.setOnFocusChangeListener((v, f) -> {
            if (f) {
                lastFocusedPane = 0;
                if (activeLeague >= 0 && activeLeague < lastPaneByLeague.length) lastPaneByLeague[activeLeague] = 0;
            }
            leftCard.setHighlightBorder(f);
        });
        stScroll.setOnKeyListener((v, kc, ev) -> {
            if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (kc == KeyEvent.KEYCODE_DPAD_RIGHT && scScrollRef != null) {
                scScrollRef.requestFocus();
                return true;
            }
            if (kc == KeyEvent.KEYCODE_DPAD_LEFT) return true;
            if (kc == KeyEvent.KEYCODE_DPAD_UP && !stScroll.canScrollVertically(-1)) {
                if (activeLeague >= 0 && activeLeague < tabs.size()) tabs.get(activeLeague).requestFocus();
                return true;
            }
            return false;
        });
        standingsList = new LinearLayout(this);
        standingsList.setOrientation(LinearLayout.VERTICAL);
        standingsList.setPadding(0, 0, dp(10), 0);
        stScroll.addView(standingsList, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        stWrap.addView(stScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        GlassScrollBar.attach(stWrap, stScroll, 0, false);
        leftCard.addView(stWrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.35f);
        leftLp.rightMargin = dp(18);
        panes.addView(leftCard, leftLp);

        // Right: Scores & Fixtures
        LiquidGlassWidgetLayout rightCard = new LiquidGlassWidgetLayout(this);
        rightCard.setLiquidAccent(0x1CFBBF24, 0x0A4ADE80, 0.78f);
        rightCard.setOrientation(LinearLayout.VERTICAL);
        rightCard.setPadding(dp(18), dp(14), dp(18), dp(14));
        scoresTitle = label(L("SKOR & JADWAL TERBARU", "LATEST SCORES & FIXTURES"), 11f, 600, 0xFFFDE68A);
        scoresTitle.setLetterSpacing(0.12f);
        scoresTitle.setPadding(0, 0, 0, dp(8));
        rightCard.addView(scoresTitle);

        FrameLayout scWrap = new FrameLayout(this);
        scWrap.setClipChildren(true);
        scWrap.setClipToPadding(true);
        scWrap.setOutlineProvider(android.view.ViewOutlineProvider.BOUNDS);
        scWrap.setClipToOutline(true);
        ScrollView scScroll = new ScrollView(this);
        scScrollRef = scScroll;
        scScroll.setVerticalScrollBarEnabled(false);
        scScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scScroll.setClipChildren(true);
        scScroll.setClipToPadding(true);
        scScroll.setOutlineProvider(android.view.ViewOutlineProvider.BOUNDS);
        scScroll.setClipToOutline(true);
        scScroll.setFocusable(true);
        scScroll.setOnFocusChangeListener((v, f) -> {
            if (f) {
                lastFocusedPane = 1;
                if (activeLeague >= 0 && activeLeague < lastPaneByLeague.length) lastPaneByLeague[activeLeague] = 1;
            }
            rightCard.setHighlightBorder(f);
        });
        scScroll.setOnKeyListener((v, kc, ev) -> {
            if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (kc == KeyEvent.KEYCODE_DPAD_LEFT && stScrollRef != null) {
                stScrollRef.requestFocus();
                return true;
            }
            if (kc == KeyEvent.KEYCODE_DPAD_RIGHT) return true;
            if (kc == KeyEvent.KEYCODE_DPAD_UP && !scScroll.canScrollVertically(-1)) {
                if (activeLeague >= 0 && activeLeague < tabs.size()) tabs.get(activeLeague).requestFocus();
                return true;
            }
            return false;
        });
        scoresList = new LinearLayout(this);
        scoresList.setOrientation(LinearLayout.VERTICAL);
        scoresList.setPadding(0, 0, dp(10), 0);
        scScroll.addView(scoresList, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        scWrap.addView(scScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        GlassScrollBar.attach(scWrap, scScroll, 0, false);
        rightCard.addView(scWrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        panes.addView(rightCard, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        outer.addView(panes, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        root.addView(outer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
        GlassTheme.enhanceLightReadability(root);

        tabs.get(0).requestFocus();
    }

    private int lastFocusedPane = 0;
    private final int[] lastPaneByLeague = new int[LEAGUES.length];
    private ScrollView stScrollRef;
    private ScrollView scScrollRef;

    private void updateTabs() {
        for (int i = 0; i < tabs.size(); i++) {
            TextView tv = tabs.get(i);
            boolean focused = tv.isFocused();
            boolean active = (i == activeLeague);
            GradientDrawable d = new GradientDrawable();
            d.setCornerRadius(dp(99));
            if (focused) {
                d.setColor(0xFFFFFFFF);
                tv.setTextColor(0xFF0A0D14);
            } else if (active) {
                d.setColor(0x3838BDF8);
                d.setStroke(dp(1), 0x807DD3FC);
                tv.setTextColor(Color.WHITE);
            } else {
                d.setColor(0x1AFFFFFF);
                tv.setTextColor(0xCCFFFFFF);
            }
            tv.setBackground(d);
        }
    }

    private void selectLeague(int idx, boolean immediate) {
        activeLeague = idx;
        updateTabs();
        if (pendingFetch != null) main.removeCallbacks(pendingFetch);
        final int seq = ++loadSeq;
        final String sport = LEAGUES[idx][0];
        final String slug = LEAGUES[idx][1];
        final String name = LEAGUES[idx][2];
        final String cacheKey = sport + "/" + slug;
        final boolean isBasket = "basketball".equals(sport);
        if ("bwf".equals(sport) || "volley".equals(sport) || "tennis".equals(sport) || "f1".equals(sport)) {
            standingsTitle.setText("INFO & JADWAL · " + name.toUpperCase(Locale.ROOT));
            scoresTitle.setText("LIVE & TERBARU · " + name.toUpperCase(Locale.ROOT));
        } else {
            standingsTitle.setText("ileague".equals(sport)
                    ? ("KLASEMEN RESMI · " + name.toUpperCase(Locale.ROOT) + " (ILEAGUE.ID)")
                    : ("KLASEMEN · " + name.toUpperCase(Locale.ROOT)));
            scoresTitle.setText("SKOR & JADWAL · " + name.toUpperCase(Locale.ROOT));
        }

        tableHeaderHost.removeAllViews();
        if (isBasket) {
            tableHeaderHost.addView(makeTableRow("#", "TIM", "W-L", "PCT", "DIFF", "STRK", true, 0));
        } else {
            tableHeaderHost.addView(makeTableRow("#", "KLUB", "M", "W-D-L", "SG", "PTS", true, 0));
        }

        LeagueData hit = cache.get(cacheKey);
        if (hit != null) {
            renderStandings(hit.standings, name);
            renderScores(hit.matches);
            return;
        }

        standingsList.removeAllViews();
        scoresList.removeAllViews();
        standingsList.addView(label(L("Memuat klasemen live...", "Loading live standings..."), 13f, 400, 0x99FFFFFF));
        scoresList.addView(label(L("Memuat skor terbaru...", "Loading latest scores..."), 13f, 400, 0x99FFFFFF));

        pendingFetch = () -> {
            if (seq != loadSeq || net.isShutdown()) return;
            net.execute(() -> {
                List<Row> rows;
                List<MatchItem> matches;
                if ("timnas".equals(sport)) {
                    rows = fetchTimnasStandings();
                    matches = fetchTimnasScores();
                } else if ("ileague".equals(sport)) {
                    ILeagueClient.CompData cd = ILeagueClient.fetch(slug);
                    rows = new ArrayList<>();
                    matches = new ArrayList<>();
                    if (cd != null) {
                        for (ILeagueClient.StandingRow sr : cd.standings) {
                            Row r = new Row();
                            r.sectionHeader = sr.sectionHeader;
                            r.rank = sr.rank;
                            r.team = sr.club;
                            r.col3 = sr.mp;
                            r.col4 = sr.wdl;
                            r.col5 = sr.gd;
                            r.col6 = sr.pts;
                            rows.add(r);
                        }
                        for (ILeagueClient.Fixture fx : cd.upcoming) {
                            MatchItem mi = new MatchItem();
                            mi.status = fx.dateIso + " · " + fx.timeWib + " WIB";
                            mi.home = fx.home;
                            mi.away = fx.away;
                            mi.score = fx.timeWib;
                            mi.state = "pre";
                            matches.add(mi);
                        }
                        for (ILeagueClient.Fixture fx : cd.recent) {
                            if (matches.size() >= 24) break;
                            MatchItem mi = new MatchItem();
                            mi.status = fx.dateIso + " · Selesai";
                            mi.home = fx.home;
                            mi.away = fx.away;
                            mi.score = "FT";
                            mi.state = "post";
                            matches.add(mi);
                        }
                    }
                    // Fallback to ESPN if ileague.id is temporarily unreachable for BRI Super League
                    if (ILeagueClient.SLUG_BRI.equals(slug) && rows.isEmpty()) {
                        rows = fetchStandings("soccer", "idn.1", false);
                    }
                    if (ILeagueClient.SLUG_BRI.equals(slug) && matches.isEmpty()) {
                        matches = fetchScores("soccer", "idn.1");
                    }
                } else if ("bwf".equals(sport)) {
                    rows = new ArrayList<>();
                    matches = fetchBwfScores();
                } else if ("volley".equals(sport)) {
                    rows = new ArrayList<>();
                    matches = fetchFlashscoreSimple(12, "Voli");
                } else if ("tennis".equals(sport)) {
                    rows = new ArrayList<>();
                    matches = fetchScores("tennis", "atp");
                } else if ("f1".equals(sport)) {
                    rows = new ArrayList<>();
                    matches = fetchScores("racing", "f1");
                } else {
                    rows = fetchStandings(sport, slug, isBasket);
                    matches = fetchScores(sport, slug);
                }
                final List<Row> finalRows = rows;
                final List<MatchItem> finalMatches = matches;
                if (!finalRows.isEmpty() || !finalMatches.isEmpty()) {
                    cache.put(cacheKey, new LeagueData(finalRows, finalMatches));
                }
                main.post(() -> {
                    if (seq != loadSeq) return;
                    renderStandings(finalRows, name);
                    renderScores(finalMatches);
                });
            });
        };
        if (immediate) pendingFetch.run();
        else main.postDelayed(pendingFetch, 260L);
    }

    private List<MatchItem> fetchBwfScores() {
        List<MatchItem> out = fetchFlashscoreSimple(21, "BWF Badminton");
        try {
            List<GameDay.Turn> turns = new BwfWorldTour(this).upcomingTurns(System.currentTimeMillis(), 10);
            if (turns != null) {
                for (GameDay.Turn t : turns) {
                    MatchItem mi = new MatchItem();
                    mi.status = t.calendar == null || t.calendar.isEmpty() ? "BWF World Tour" : t.calendar;
                    mi.home = t.topLine;
                    mi.away = t.word == null || t.word.isEmpty() ? "BWF" : t.word;
                    mi.score = t.startMs <= System.currentTimeMillis() ? "LIVE" : "Segera";
                    mi.state = t.startMs <= System.currentTimeMillis() ? "in" : "pre";
                    out.add(mi);
                    if (out.size() >= 18) break;
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private List<MatchItem> fetchFlashscoreSimple(int sportId, String fallbackLabel) {
        List<MatchItem> out = new ArrayList<>();
        try {
            String url = "https://global.flashscore.ninja/2/x/feed/f_" + sportId + "_0_7_en_1";
            java.net.HttpURLConnection conn = (java.net.HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(7000);
            conn.setRequestProperty("x-fsign", "SW9D1eZo");
            conn.setRequestProperty("User-Agent", "Mozilla/5.0");
            if (conn.getResponseCode() != 200) return out;
            BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[4096];
            int n;
            while ((n = br.read(buf)) > 0) sb.append(buf, 0, n);
            br.close();
            conn.disconnect();
            String league = fallbackLabel;
            for (String chunk : sb.toString().split("~")) {
                String home = "", away = "", hs = "", as = "", ab = "";
                for (String kv : chunk.split("¬")) {
                    if (kv.startsWith("ZA÷")) league = kv.substring(3).trim();
                    else if (kv.startsWith("AE÷")) home = kv.substring(3).trim();
                    else if (kv.startsWith("AF÷")) away = kv.substring(3).trim();
                    else if (kv.startsWith("AG÷")) hs = kv.substring(3).trim();
                    else if (kv.startsWith("AH÷")) as = kv.substring(3).trim();
                    else if (kv.startsWith("AB÷")) ab = kv.substring(3).trim();
                }
                if (home.isEmpty() || away.isEmpty()) continue;
                MatchItem mi = new MatchItem();
                mi.status = league;
                mi.home = home;
                mi.away = away;
                mi.score = (!hs.isEmpty() && !as.isEmpty()) ? (hs + " - " + as) : ("2".equals(ab) ? "LIVE" : "VS");
                mi.state = "2".equals(ab) ? "in" : ("3".equals(ab) ? "post" : "pre");
                out.add(mi);
                if (out.size() >= 20) break;
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private void renderStandings(List<Row> rows, String leagueName) {
        standingsList.removeAllViews();
        if (rows.isEmpty()) {
            standingsList.addView(label("Turnamen sistem gugur (" + leagueName + ") tidak memakai tabel klasemen. Lihat skor & jadwal di sebelah kanan.", 13f, 400, 0xB3FFFFFF));
            return;
        }
        int groupPos = 0;
        boolean multiGroup = false;
        for (Row r : rows) if (r.sectionHeader != null) { multiGroup = true; break; }
        int total = rows.size();
        for (int i = 0; i < total; i++) {
            Row r = rows.get(i);
            if (r.sectionHeader != null) {
                groupPos = 0;
                TextView sh = label(r.sectionHeader.toUpperCase(Locale.ROOT), 10f, 700, 0xFF7DD3FC);
                sh.setLetterSpacing(0.10f);
                sh.setPadding(dp(8), dp(i == 0 ? 2 : 10), dp(8), dp(4));
                standingsList.addView(sh);
                continue;
            }
            int zone = multiGroup
                    ? (groupPos < 4 ? 1 : 0)
                    : (groupPos < 4 ? 1 : (groupPos >= total - 3 && total >= 12 ? -1 : 0));
            standingsList.addView(makeTableRow(r.rank, r.team, r.col3, r.col4, r.col5, r.col6, false, zone));
            groupPos++;
        }
    }

    private void renderScores(List<MatchItem> matches) {
        scoresList.removeAllViews();
        if (matches.isEmpty()) {
            scoresList.addView(label(L("Belum ada pertandingan dalam jadwal terdekat.", "No upcoming matches scheduled."), 13f, 400, 0x99FFFFFF));
            return;
        }
        for (MatchItem m : matches) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(12), dp(9), dp(12), dp(9));
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(12));
            boolean live = "in".equals(m.state);
            bg.setColor(live ? 0x284ADE80 : 0x16FFFFFF);
            bg.setStroke(dp(1), live ? 0x664ADE80 : 0x26FFFFFF);
            card.setBackground(bg);

            TextView st = label(live ? "● LIVE · " + m.status : m.status, 9.5f, 600,
                    live ? 0xFF4ADE80 : 0xB3FFFFFF);
            card.addView(st);

            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(0, dp(3), 0, 0);
            TextView h = label(m.home, 13f, 500, Color.WHITE);
            h.setSingleLine(true);
            Marquee.apply(h);
            h.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView sc = label(m.score, 14f, 700, live ? 0xFF4ADE80 : 0xFFFDE68A);
            sc.setPadding(dp(8), 0, dp(8), 0);
            TextView a = label(m.away, 13f, 500, Color.WHITE);
            a.setSingleLine(true);
            Marquee.apply(a);
            a.setGravity(Gravity.END);
            a.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            r.addView(h);
            r.addView(sc);
            r.addView(a);
            card.addView(r);

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(7);
            scoresList.addView(card, lp);
        }
    }

    private LinearLayout makeTableRow(String rank, String team, String c3, String c4,
                                      String c5, String c6, boolean header, int zone) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(header ? 5 : 6), dp(8), dp(header ? 7 : 6));
        if (!header) {
            boolean isIndonesia = team != null && team.toLowerCase(Locale.ROOT).contains("indonesia");
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(8));
            if (isIndonesia) {
                bg.setColor(0x36EF4444);
                bg.setStroke(dp(1), 0x88FCA5A5);
            } else {
                bg.setColor(zone > 0 ? 0x184ADE80 : (zone < 0 ? 0x18F87171 : 0x0CFFFFFF));
            }
            row.setBackground(bg);
        }
        int c = header ? 0x99FFFFFF : Color.WHITE;
        int w = header ? 600 : 500;
        float sp = header ? 10.5f : 12.5f;

        TextView tRank = label(rank, sp, 700, zone > 0 ? 0xFF4ADE80 : (zone < 0 ? 0xFFF87171 : c));
        tRank.setLayoutParams(new LinearLayout.LayoutParams(dp(26), ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView tTeam = label(team, sp, w, c);
        tTeam.setSingleLine(true);
        Marquee.apply(tTeam);
        tTeam.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView tC3 = label(c3, sp, w, header ? c : 0xCCFFFFFF);
        tC3.setGravity(Gravity.CENTER);
        tC3.setLayoutParams(new LinearLayout.LayoutParams(dp(42), ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView tC4 = label(c4, sp, 400, header ? c : 0xB3FFFFFF);
        tC4.setGravity(Gravity.CENTER);
        tC4.setLayoutParams(new LinearLayout.LayoutParams(dp(60), ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView tC5 = label(c5, sp, w, header ? c : 0xCCFFFFFF);
        tC5.setGravity(Gravity.CENTER);
        tC5.setLayoutParams(new LinearLayout.LayoutParams(dp(40), ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView tC6 = label(c6, sp, 700, header ? c : 0xFF7DD3FC);
        tC6.setGravity(Gravity.END);
        tC6.setLayoutParams(new LinearLayout.LayoutParams(dp(38), ViewGroup.LayoutParams.WRAP_CONTENT));

        row.addView(tRank);
        row.addView(tTeam);
        row.addView(tC3);
        row.addView(tC4);
        row.addView(tC5);
        row.addView(tC6);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(4);
        row.setLayoutParams(lp);
        return row;
    }

    private static List<Row> fetchTimnasStandings() {
        List<Row> out = new ArrayList<>();
        appendIndonesiaGroup("KUALIFIKASI PIALA DUNIA AFC", "fifa.worldq.afc", out);
        appendIndonesiaGroup("PIALA AFF / ASEAN CUP", "aff.championship", out);
        return out;
    }

    private static void appendIndonesiaGroup(String titlePrefix, String slug, List<Row> out) {
        try {
            String body = httpGet("https://site.api.espn.com/apis/v2/sports/soccer/" + slug + "/standings");
            if (body == null) return;
            JSONObject root = new JSONObject(body);
            JSONArray children = root.optJSONArray("children");
            if (children == null) return;
            for (int ci = 0; ci < children.length(); ci++) {
                JSONObject ch = children.optJSONObject(ci);
                if (ch == null) continue;
                JSONObject stObj = ch.optJSONObject("standings");
                JSONArray entries = stObj != null ? stObj.optJSONArray("entries") : null;
                if (entries == null) continue;
                boolean hasId = false;
                for (int i = 0; i < entries.length(); i++) {
                    JSONObject e = entries.optJSONObject(i);
                    JSONObject team = e != null ? e.optJSONObject("team") : null;
                    String dn = team != null ? team.optString("displayName", "") : "";
                    if (dn.toLowerCase(Locale.ROOT).contains("indonesia")) {
                        hasId = true;
                        break;
                    }
                }
                if (hasId) {
                    Row hdr = new Row();
                    String gName = ch.optString("name", "").trim();
                    hdr.sectionHeader = titlePrefix + (gName.isEmpty() ? "" : "  ·  " + gName);
                    out.add(hdr);
                    parseEntries(entries, false, out);
                }
            }
        } catch (Throwable ignored) {}
    }

    private static List<MatchItem> fetchTimnasScores() {
        List<MatchItem> prioritized = new ArrayList<>();
        List<MatchItem> others = new ArrayList<>();
        for (String slug : new String[]{"fifa.worldq.afc", "aff.championship"}) {
            List<MatchItem> list = fetchScores("soccer", slug);
            for (MatchItem m : list) {
                String joined = (m.home + " " + m.away).toLowerCase(Locale.ROOT);
                if (joined.contains("indonesia")) prioritized.add(m);
                else others.add(m);
            }
        }
        prioritized.addAll(others);
        return prioritized;
    }

    private static List<Row> fetchStandings(String sport, String slug, boolean isBasket) {
        List<Row> out = new ArrayList<>();
        try {
            String body = httpGet("https://site.api.espn.com/apis/v2/sports/" + sport + "/" + slug + "/standings");
            if (body == null) return out;
            JSONObject root = new JSONObject(body);
            JSONArray children = root.optJSONArray("children");
            if (children == null || children.length() == 0) {
                JSONObject stObj = root.optJSONObject("standings");
                if (stObj != null) parseEntries(stObj.optJSONArray("entries"), isBasket, out);
                return out;
            }
            boolean multi = children.length() > 1;
            for (int ci = 0; ci < children.length(); ci++) {
                JSONObject ch = children.getJSONObject(ci);
                JSONObject stObj = ch.optJSONObject("standings");
                if (stObj == null) continue;
                JSONArray entries = stObj.optJSONArray("entries");
                if (entries == null || entries.length() == 0) continue;
                if (multi) {
                    Row hdr = new Row();
                    hdr.sectionHeader = ch.optString("name", ch.optString("abbreviation", "Grup " + (ci + 1)));
                    out.add(hdr);
                }
                parseEntries(entries, isBasket, out);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static void parseEntries(JSONArray entries, boolean isBasket, List<Row> out) {
        if (entries == null) return;
        List<Row> group = new ArrayList<>();
        for (int i = 0; i < entries.length(); i++) {
            JSONObject e = entries.optJSONObject(i);
            if (e == null) continue;
            JSONObject tm = e.optJSONObject("team");
            JSONArray stats = e.optJSONArray("stats");
            if (tm == null || stats == null) continue;
            Row r = new Row();
            r.team = tm.optString("shortDisplayName", tm.optString("displayName", ""));
            r.rank = String.valueOf(i + 1);
            if (isBasket) {
                String w = "0", l = "0", pct = ".000", diff = "0", strk = "-";
                for (int j = 0; j < stats.length(); j++) {
                    JSONObject s = stats.optJSONObject(j);
                    if (s == null) continue;
                    String n = s.optString("name", "");
                    String v = s.optString("displayValue", "");
                    if ("playoffSeed".equals(n)) r.rank = v;
                    else if ("wins".equals(n)) w = v;
                    else if ("losses".equals(n)) l = v;
                    else if ("winPercent".equals(n)) pct = v;
                    else if ("differential".equals(n)) diff = v;
                    else if ("streak".equals(n)) strk = v;
                }
                r.col3 = w + "-" + l;
                r.col4 = pct;
                r.col5 = diff;
                r.col6 = strk;
            } else {
                String gp = "0", w = "0", d = "0", l = "0", gd = "0", pts = "0";
                for (int j = 0; j < stats.length(); j++) {
                    JSONObject s = stats.optJSONObject(j);
                    if (s == null) continue;
                    String n = s.optString("name", "");
                    String v = s.optString("displayValue", "0");
                    if ("rank".equals(n)) r.rank = v;
                    else if ("gamesPlayed".equals(n)) gp = v;
                    else if ("wins".equals(n)) w = v;
                    else if ("ties".equals(n)) d = v;
                    else if ("losses".equals(n)) l = v;
                    else if ("pointDifferential".equals(n)) gd = v;
                    else if ("points".equals(n)) pts = v;
                }
                r.col3 = gp;
                r.col4 = w + "-" + d + "-" + l;
                r.col5 = gd;
                r.col6 = pts;
            }
            group.add(r);
        }
        group.sort((a, b) -> Integer.compare(parseRankInt(a.rank), parseRankInt(b.rank)));
        out.addAll(group);
    }

    private static int parseRankInt(String s) {
        if (s == null || s.isEmpty()) return 999;
        try { return Integer.parseInt(s.trim()); } catch (NumberFormatException e) { return 999; }
    }

    private static List<MatchItem> fetchScores(String sport, String slug) {
        List<MatchItem> out = new ArrayList<>();
        DateTimeFormatter wibFmt = DateTimeFormatter.ofPattern("dd MMM · HH:mm", Locale.forLanguageTag("id-ID"));
        try {
            String body = httpGet("https://site.api.espn.com/apis/site/v2/sports/" + sport + "/" + slug + "/scoreboard");
            if (body == null) return out;
            JSONArray events = new JSONObject(body).optJSONArray("events");
            if (events == null) return out;
            for (int i = 0; i < Math.min(events.length(), 18); i++) {
                JSONObject ev = events.getJSONObject(i);
                JSONArray comps = ev.optJSONArray("competitions");
                if (comps == null || comps.length() == 0) continue;
                JSONObject comp = comps.getJSONObject(0);
                JSONArray teams = comp.optJSONArray("competitors");
                if (teams == null || teams.length() < 2) continue;
                JSONObject home = null, away = null;
                for (int j = 0; j < teams.length(); j++) {
                    JSONObject c = teams.getJSONObject(j);
                    if ("home".equals(c.optString("homeAway"))) home = c; else away = c;
                }
                if (home == null || away == null) continue;
                JSONObject stType = comp.getJSONObject("status").getJSONObject("type");
                String state = stType.optString("state", "pre");
                MatchItem m = new MatchItem();
                m.state = state;
                m.home = home.getJSONObject("team").optString("shortDisplayName", "");
                m.away = away.getJSONObject("team").optString("shortDisplayName", "");
                if ("pre".equals(state)) {
                    m.score = "vs";
                    try {
                        Instant inst = Instant.parse(ev.optString("date", ""));
                        m.status = wibFmt.format(inst.atZone(ZoneId.of("Asia/Jakarta"))) + " WIB";
                    } catch (Throwable t) {
                        m.status = stType.optString("shortDetail", "Segera");
                    }
                } else {
                    m.score = home.optString("score", "0") + " - " + away.optString("score", "0");
                    m.status = stType.optString("shortDetail", "FT");
                }
                out.add(m);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static String httpGet(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(6000);
        conn.setReadTimeout(7000);
        conn.setRequestProperty("User-Agent", "CleanYourTV/2.5");
        try {
            if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) return null;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                char[] buf = new char[4096];
                int n;
                while ((n = br.read(buf)) >= 0) sb.append(buf, 0, n);
            }
            return sb.toString();
        } finally {
            conn.disconnect();
        }
    }

    private TextView label(String text, float sp, int weight, int color) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        try {
            Typeface base = getResources().getFont(R.font.google_sans_flex);
            tv.setTypeface(Build.VERSION.SDK_INT >= 28 ? Typeface.create(base, weight, false) : base);
        } catch (Throwable ignored) {}
        return tv;
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    public void finish() {
        super.finish();
        MotionFX.finishHub(this);
    }
}
