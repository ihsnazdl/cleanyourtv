package com.gathin.tvhome;

import android.os.Handler;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Resilient, anti-stall multi-source realtime live scoreboard & popular-event aggregator
 * for the Home Game Day widget.
 *
 * Failover chain (with automatic per-host circuit breaker cooldown):
 *  1. Flashscore Ninja mirrors (37.flashscore.ninja -> global.flashscore.ninja -> 2.flashscore.ninja):
 *     unblocked on Indonesian ISPs, covers ALL live football, basketball, & badminton worldwide.
 *  2. ESPN public API mirrors (site.api.espn.com -> site.web.api.espn.com):
 *     covers soccer/all + NBA exact quarter/clock + European leagues.
 *  3. BBC Sport CloudFront CDN (web-cdn.api.bbci.co.uk):
 *     automatic failover for Premier League, Championship, Scottish Premiership, A-League.
 *
 * Also exposes {@link #livePopularTurns(long, int)} so popular ongoing LIVE matches automatically
 * appear at the front of the Game Day widget carousel even if missing from the calendar add-on.
 */
final class LiveMatchScores {
    private static final String TAG = "TvHomeLiveScore";
    private static final long POLL_LIVE_MS = 15_000L;
    private static final long POLL_GLOBAL_MS = 30_000L;
    private static final long HOST_COOLDOWN_MS = 120_000L;
    private static final int MAX_POPULAR_LIVE = 12;

    private static final String[] FS_HOSTS = {
            "https://37.flashscore.ninja/37/x/feed/",
            "https://global.flashscore.ninja/2/x/feed/",
            "https://2.flashscore.ninja/2/x/feed/"
    };
    private static final String[] ESPN_HOSTS = {
            "https://site.api.espn.com/apis/site/v2/sports/",
            "https://site.web.api.espn.com/apis/site/v2/sports/"
    };

    private static final String KEY_FS_SOCCER = "__fs_soccer__";
    private static final String KEY_FS_BASKET = "__fs_basket__";
    private static final String KEY_FS_BADMINTON = "__fs_badminton__";
    private static final String KEY_FS_VOLLEY = "__fs_volley__";
    private static final String KEY_ESPN_ALL_SOCCER = "soccer/all";
    private static final String KEY_BBC_SOCCER = "__bbc_soccer__";

    static final class LiveScore {
        final String leagueLabel;
        final String homeName;
        final String awayName;
        final String scoreLine;
        final String clockLine;
        final boolean inProgress;
        final int priority; // higher = more popular league

        LiveScore(String leagueLabel, String homeName, String awayName,
                  String scoreLine, String clockLine, boolean inProgress, int priority) {
            this.leagueLabel = leagueLabel == null ? "" : leagueLabel;
            this.homeName = homeName;
            this.awayName = awayName;
            this.scoreLine = scoreLine;
            this.clockLine = clockLine;
            this.inProgress = inProgress;
            this.priority = priority;
        }
    }

    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tvhome-widget-scores");
        t.setDaemon(true);
        return t;
    });
    private final Map<String, List<LiveScore>> byLeague = new ConcurrentHashMap<>();
    private final Map<String, Long> lastFetchMs = new ConcurrentHashMap<>();
    private final Map<String, Integer> hostFailCount = new ConcurrentHashMap<>();
    private final Map<String, Long> hostCooldownUntil = new ConcurrentHashMap<>();

    /** Always-on background refresh of popular live matches across football, basketball & badminton. */
    void refreshGlobalPopular(Handler main, Runnable onUpdated) {
        if (io.isShutdown()) return;
        long now = System.currentTimeMillis();
        Long prev = lastFetchMs.get(KEY_FS_SOCCER);
        if (prev != null && now - prev < POLL_GLOBAL_MS) return;
        lastFetchMs.put(KEY_FS_SOCCER, now);
        lastFetchMs.put(KEY_FS_BASKET, now);

        io.execute(() -> {
            boolean changed = false;
            try {
                List<LiveScore> soc = fetchFlashscore(1);
                if (soc.isEmpty()) soc = fetchEspnScoreboard(KEY_ESPN_ALL_SOCCER, "Sepak Bola");
                if (soc.isEmpty()) soc = fetchBbcSoccer();
                if (!soc.isEmpty()) {
                    byLeague.put(KEY_FS_SOCCER, soc);
                    changed = true;
                }
                Log.i(TAG, "Global soccer feed count=" + soc.size());
            } catch (Throwable t) {
                Log.w(TAG, "global soccer err: " + t.getMessage());
            }
            try {
                List<LiveScore> bsk = fetchFlashscore(3);
                if (bsk.isEmpty()) bsk = fetchEspnScoreboard("basketball/nba", "NBA");
                if (!bsk.isEmpty()) {
                    byLeague.put(KEY_FS_BASKET, bsk);
                    changed = true;
                }
            } catch (Throwable ignored) {}
            try {
                List<LiveScore> bdm = fetchFlashscore(21);
                if (!bdm.isEmpty()) {
                    byLeague.put(KEY_FS_BADMINTON, bdm);
                    changed = true;
                }
            } catch (Throwable ignored) {}
            try {
                List<LiveScore> vly = fetchFlashscore(12);
                if (!vly.isEmpty()) {
                    byLeague.put(KEY_FS_VOLLEY, vly);
                    changed = true;
                }
            } catch (Throwable ignored) {}
            try {
                ILeagueClient.refreshAll();
                changed = true;
            } catch (Throwable ignored) {}
            if (changed && main != null && onUpdated != null) {
                main.post(onUpdated);
            }
        });
    }

    void refreshIfNeeded(String leagueName, Handler main, Runnable onUpdated) {
        if (io.isShutdown()) return;
        long now = System.currentTimeMillis();
        String low = leagueName == null ? "" : leagueName.toLowerCase(Locale.ROOT);
        final boolean isBasket = low.contains("nba") || low.contains("basket");
        final boolean isBadminton = low.contains("badminton") || low.contains("bwf")
                || low.contains("thomas") || low.contains("uber") || low.contains("sudirman");

        final int fsSportId = isBasket ? 3 : (isBadminton ? 21 : 1);
        final String fsKey = isBasket ? KEY_FS_BASKET : (isBadminton ? KEY_FS_BADMINTON : KEY_FS_SOCCER);
        Long prevFs = lastFetchMs.get(fsKey);
        if (prevFs == null || now - prevFs >= POLL_LIVE_MS) {
            lastFetchMs.put(fsKey, now);
            io.execute(() -> {
                try {
                    List<LiveScore> list = fetchFlashscore(fsSportId);
                    if (list.isEmpty() && !isBasket && !isBadminton) {
                        list = fetchBbcSoccer();
                        if (!list.isEmpty()) byLeague.put(KEY_BBC_SOCCER, list);
                    }
                    if (!list.isEmpty()) {
                        byLeague.put(fsKey, list);
                        if (main != null && onUpdated != null) main.post(onUpdated);
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "fetchFlashscore(" + fsSportId + ") error: " + t.getMessage());
                }
            });
        }

        String path = espnPathFor(leagueName);
        if (path != null) {
            Long prev = lastFetchMs.get(path);
            if (prev == null || now - prev >= POLL_LIVE_MS) {
                lastFetchMs.put(path, now);
                final String lbl = leagueName == null ? "" : leagueName.trim();
                io.execute(() -> {
                    try {
                        List<LiveScore> list = fetchEspnScoreboard(path, lbl);
                        if (!list.isEmpty()) {
                            byLeague.put(path, list);
                            if (main != null && onUpdated != null) main.post(onUpdated);
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "fetchEspnScoreboard(" + path + ") error: " + t.getMessage());
                    }
                });
            }
        }
    }

    /**
     * Returns popular currently LIVE matches as GameDay.Turn cards so the widget
     * always highlights real ongoing sports events even if missing from the calendar add-on.
     */
    List<GameDay.Turn> livePopularTurns(long nowMs, int maxItems) {
        List<LiveScore> candidates = new ArrayList<>();
        collectPopularLive(byLeague.get(KEY_FS_SOCCER), candidates);
        collectPopularLive(byLeague.get(KEY_FS_BASKET), candidates);
        collectPopularLive(byLeague.get(KEY_FS_BADMINTON), candidates);
        collectPopularLive(byLeague.get(KEY_FS_VOLLEY), candidates);
        collectPopularLive(byLeague.get(KEY_BBC_SOCCER), candidates);
        collectPopularLive(byLeague.get("basketball/nba"), candidates);
        collectPopularLive(byLeague.get(KEY_ESPN_ALL_SOCCER), candidates);

        Collections.sort(candidates, (a, b) -> Integer.compare(b.priority, a.priority));

        List<GameDay.Turn> out = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        int cap = Math.max(1, Math.min(MAX_POPULAR_LIVE, maxItems));
        for (LiveScore sc : candidates) {
            if (out.size() >= cap) break;
            String key = pairKey(sc.homeName, sc.awayName);
            if (seen.contains(key)) continue;
            seen.add(key);
            int color = sc.priority >= 90 ? 0xFFFF3B2F : (sc.priority >= 70 ? 0xFF38BDF8 : 0xFF4ADE80);
            String title = sc.homeName + " vs " + sc.awayName;
            out.add(new GameDay.Turn(title, "", nowMs - 10 * 60_000L, nowMs + 65 * 60_000L, color, sc.leagueLabel));
        }
        // Append official upcoming Indonesian matches (BRI Super League, Pegadaian Championship, I.League Cup)
        try {
            List<GameDay.Turn> indo = ILeagueClient.upcomingTurns(nowMs, 6);
            for (GameDay.Turn it : indo) {
                if (out.size() >= cap + 10) break;
                String[] parts = it.topLine.split(" vs ", 2);
                String k = parts.length == 2 ? pairKey(parts[0], parts[1]) : it.topLine.toLowerCase(Locale.ROOT);
                if (seen.contains(k)) continue;
                seen.add(k);
                out.add(it);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static void collectPopularLive(List<LiveScore> src, List<LiveScore> dst) {
        if (src == null) return;
        for (LiveScore sc : src) {
            // Strict >= 80 whitelist prevents obscure foreign/youth leagues from appearing in Game Day widget.
            if (sc.inProgress && sc.priority >= 80) {
                dst.add(sc);
            }
        }
    }

    static String pairKey(String home, String away) {
        String a = norm(home);
        String b = norm(away);
        return a.compareTo(b) <= 0 ? (a + "|" + b) : (b + "|" + a);
    }

    LiveScore find(String leagueName, String home, String away) {
        // 1. Check league-specific ESPN feed first (best clock precision for NBA/EPL/La Liga/UCL)
        String path = espnPathFor(leagueName);
        if (path != null) {
            LiveScore hit = searchInList(byLeague.get(path), home, away);
            if (hit != null) return hit;
        }
        // 2. Check Flashscore Ninja global feed for the matching sport
        String low = leagueName == null ? "" : leagueName.toLowerCase(Locale.ROOT);
        String fsKey = (low.contains("nba") || low.contains("basket")) ? KEY_FS_BASKET
                : ((low.contains("badminton") || low.contains("bwf")) ? KEY_FS_BADMINTON : KEY_FS_SOCCER);
        LiveScore hit = searchInList(byLeague.get(fsKey), home, away);
        if (hit != null) return hit;

        // 3. Check BBC Sport failover & ESPN soccer/all
        hit = searchInList(byLeague.get(KEY_BBC_SOCCER), home, away);
        if (hit != null) return hit;
        hit = searchInList(byLeague.get(KEY_ESPN_ALL_SOCCER), home, away);
        if (hit != null) return hit;

        // 4. Cross-sport fallback
        if (!KEY_FS_SOCCER.equals(fsKey)) {
            return searchInList(byLeague.get(KEY_FS_SOCCER), home, away);
        }
        return null;
    }

    private static LiveScore searchInList(List<LiveScore> list, String home, String away) {
        if (list == null || list.isEmpty()) return null;
        String nh = norm(home);
        String na = norm(away);
        for (LiveScore sc : list) {
            String sh = norm(sc.homeName);
            String sa = norm(sc.awayName);
            boolean direct = matchTeam(nh, sh) && matchTeam(na, sa);
            boolean swapped = matchTeam(nh, sa) && matchTeam(na, sh);
            if (direct) return sc;
            if (swapped) {
                String[] parts = sc.scoreLine.split("-");
                String rev = parts.length == 2 ? (parts[1].trim() + " - " + parts[0].trim()) : sc.scoreLine;
                return new LiveScore(sc.leagueLabel, sc.awayName, sc.homeName, rev, sc.clockLine, sc.inProgress, sc.priority);
            }
        }
        return null;
    }

    void shutdown() {
        io.shutdownNow();
    }

    private static int popularLeaguePriority(String rawLeague, int sportId) {
        if (rawLeague == null || rawLeague.isEmpty()) return 0;
        String l = rawLeague.toLowerCase(Locale.ROOT);
        // Reject youth/women/reserve/amateur/friendly noise unless a major senior cup
        if (l.contains("u17") || l.contains("u18") || l.contains("u19") || l.contains("u20")
                || l.contains("u21") || l.contains("u23") || l.contains("youth") || l.contains("junior")
                || l.contains("reserve") || l.contains("cadangan") || l.contains("wanita")
                || l.contains("women") || l.contains("putri") || l.contains("futsal")
                || l.contains("beach") || l.contains("pantai") || l.contains("esoccer")) {
            return 0;
        }
        // Volleyball (sport=12): only top-tier leagues/events
        if (sportId == 12) {
            if (l.contains("proliga") || l.contains("vnl") || l.contains("nations league")
                    || l.contains("world championship") || l.contains("kejuaraan dunia")
                    || l.contains("livoli") || l.contains("avc")) return 83;
            return 0;
        }
        // Badminton (sport=21): only major BWF / World Tour / Indonesia events
        if (sportId == 21) {
            if (l.contains("bwf") || l.contains("world tour") || l.contains("super 1000")
                    || l.contains("super 750") || l.contains("super 500") || l.contains("super 300")
                    || l.contains("indonesia") || l.contains("all england") || l.contains("thomas")
                    || l.contains("uber") || l.contains("sudirman") || l.contains("world championship")
                    || l.contains("finals")) return 84;
            return 0;
        }
        // Basketball (sport=3): NBA & IBL Indonesia only
        if (sportId == 3) {
            if (l.contains("nba") && !l.contains("g league") && !l.contains("summer") && !l.contains("wnba")) return 93;
            if (l.contains("ibl") && l.contains("indonesia")) return 90;
            if (l.contains("euroleague")) return 80;
            return 0;
        }
        // Football (sport=1): STRICT country-qualified whitelist of genuinely popular competitions
        if (l.contains("bri super") || l.contains("pegadaian") || l.contains("i.league cup")
                || (l.contains("indonesia") && (l.contains("super league") || l.contains("liga 1")
                || l.contains("liga 2") || l.contains("championship")))) return 100;
        if (l.contains("world cup") || l.contains("piala dunia") || l.contains("asean")
                || l.contains("aff") || l.contains("sea games") || l.contains("afc champions")
                || l.contains("asian cup") || l.contains("piala asia")) return 96;
        if (l.contains("champions league") && (l.contains("uefa") || l.contains("eropa") || l.contains("europe"))) return 95;
        if ((l.contains("england") || l.contains("inggris"))
                && (l.contains("premier league") || l.contains("liga primer"))) return 94;
        if ((l.contains("spain") || l.contains("spanyol"))
                && (l.contains("laliga") || l.contains("la liga"))
                && !l.contains("hypermotion") && !l.contains("2")) return 91;
        if ((l.contains("italy") || l.contains("italia"))
                && l.contains("serie a")) return 90;
        if ((l.contains("germany") || l.contains("jerman"))
                && l.contains("bundesliga") && !l.contains("2.")) return 89;
        if (l.contains("europa league") || l.contains("conference league")) return 87;
        if ((l.contains("france") || l.contains("prancis"))
                && l.contains("ligue 1")) return 86;
        if ((l.contains("netherlands") || l.contains("belanda"))
                && l.contains("eredivisie")) return 82;
        if ((l.contains("england") || l.contains("inggris"))
                && (l.contains("fa cup") || l.contains("efl cup") || l.contains("carabao"))) return 82;
        if ((l.contains("saudi") || l.contains("arab saudi"))
                && (l.contains("professional") || l.contains("profesional") || l.contains("pro league"))) return 81;
        if ((l.contains("usa") || l.contains("amerika")) && l.contains("mls")) return 80;
        if ((l.contains("spain") || l.contains("spanyol")) && l.contains("copa del rey")) return 80;
        if ((l.contains("italy") || l.contains("italia")) && l.contains("coppa italia")) return 80;
        return 0;
    }

    private static String friendlyLeagueLabel(String za, int sportId) {
        if (za == null || za.trim().isEmpty()) {
            return sportId == 3 ? "NBA" : (sportId == 21 ? "BWF Badminton" : (sportId == 12 ? "Voli" : "Sepak Bola"));
        }
        String clean = za.trim();
        String low = clean.toLowerCase(Locale.ROOT);
        if (low.contains("i.league cup")) return "I.League Cup";
        if (low.contains("indonesia") && (low.contains("super league") || low.contains("liga 1"))) return "BRI Super League";
        if (low.contains("indonesia") && (low.contains("championship") || low.contains("liga 2"))) return "Pegadaian Championship";
        if ((low.contains("premier league") || low.contains("liga primer")) && (low.contains("england") || low.contains("inggris"))) return "Premier League";
        if ((low.contains("la liga") || low.contains("laliga")) && (low.contains("spain") || low.contains("spanyol"))) return "La Liga";
        if (low.contains("serie a") && (low.contains("italy") || low.contains("italia"))) return "Serie A";
        if (low.contains("bundesliga") && (low.contains("germany") || low.contains("jerman"))) return "Bundesliga";
        if (low.contains("ligue 1") && (low.contains("france") || low.contains("prancis"))) return "Ligue 1";
        if (low.contains("champions league")) return low.contains("afc") ? "AFC Champions League" : "Champions League";
        if (low.contains("europa league")) return "Europa League";
        if (low.contains("conference league")) return "Conference League";
        if (low.contains("saudi") || low.contains("arab saudi")) return "Saudi Pro League";
        if (low.contains("usa") && low.contains("mls")) return "MLS";
        if (low.contains("nba")) return "NBA";
        if (low.contains("eredivisie")) return "Eredivisie";
        if (sportId == 21 && !low.contains("bwf")) {
            int colon = clean.indexOf(':');
            return "BWF " + (colon > 0 ? clean.substring(colon + 1).trim() : clean);
        }
        int colon = clean.indexOf(':');
        if (colon > 0 && colon + 1 < clean.length()) {
            return clean.substring(colon + 1).trim();
        }
        return clean;
    }

    private static String espnPathFor(String league) {
        if (league == null) return null;
        String l = league.toLowerCase(Locale.ROOT);
        if (l.contains("nba")) return "basketball/nba";
        if (l.contains("bri super") || l.contains("liga 1 indonesia") || "liga 1".equals(l)
                || (l.contains("indonesia") && l.contains("super league"))) return "soccer/idn.1";
        if (l.contains("premier")) return "soccer/eng.1";
        if (l.contains("la liga")) return "soccer/esp.1";
        if (l.contains("serie a")) return "soccer/ita.1";
        if (l.contains("bundesliga")) return "soccer/ger.1";
        if (l.contains("ligue 1")) return "soccer/fra.1";
        if (l.contains("eredivisie")) return "soccer/ned.1";
        if (l.contains("champions")) return l.contains("afc") ? "soccer/afc.champions" : "soccer/uefa.champions";
        if (l.contains("conference")) return "soccer/uefa.europa.conf";
        if (l.contains("europa")) return "soccer/uefa.europa";
        if (l.contains("fa cup")) return "soccer/eng.fa";
        if (l.contains("carabao") || l.contains("efl")) return "soccer/eng.league_cup";
        if (l.contains("timnas") || l.contains("wcq")) return "soccer/fifa.worldq.afc";
        if (l.contains("saudi")) return "soccer/ksa.1";
        if (l.contains("mls")) return "soccer/usa.1";
        if (l.contains("a-league")) return "soccer/aus.1";
        return null;
    }

    private List<LiveScore> fetchFlashscore(int sportId) {
        String raw = null;
        for (String host : FS_HOSTS) {
            if (isHostCoolingDown(host)) continue;
            String url = host + "f_" + sportId + "_0_7_id_1";
            raw = httpGet(host, url, true);
            if (raw != null && (raw.contains("AA÷") || raw.contains("SA÷"))) break;
        }
        List<LiveScore> out = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return out;

        long nowSec = System.currentTimeMillis() / 1000L;
        String currentZa = "";
        String currentLabel = sportId == 3 ? "NBA" : (sportId == 21 ? "BWF Badminton" : "Sepak Bola");
        int currentPrio = 0;

        String[] chunks = raw.split("~");
        for (String chunk : chunks) {
            if (chunk.contains("ZA÷")) {
                for (String kv : chunk.split("¬")) {
                    if (kv.startsWith("ZA÷")) {
                        currentZa = kv.substring(3).trim();
                        currentLabel = friendlyLeagueLabel(currentZa, sportId);
                        currentPrio = popularLeaguePriority(currentZa, sportId);
                        break;
                    }
                }
            }
            if (!chunk.contains("AA÷")) continue;
            Map<String, String> f = new HashMap<>(24);
            for (String kv : chunk.split("¬")) {
                int pos = kv.indexOf('÷');
                if (pos > 0 && pos + 1 <= kv.length()) {
                    f.put(kv.substring(0, pos), kv.substring(pos + 1));
                }
            }
            String ab = f.get("AB");
            if (!"2".equals(ab) && !"3".equals(ab)) continue;
            String home = safeStr(f.get("AE"));
            String away = safeStr(f.get("AF"));
            String sh = safeStr(f.get("AG"));
            String sa = safeStr(f.get("AH"));
            if (home.isEmpty() || away.isEmpty() || sh.isEmpty() || sa.isEmpty()) continue;
            if (!sh.matches("\\d+") || !sa.matches("\\d+")) continue;

            String oa = safeStr(f.get("OA"));
            String ob = safeStr(f.get("OB"));
            if (!oa.isEmpty()) {
                String u = "https://static.flashscore.com/res/image/data/" + oa;
                TeamLogos.registerCrestUrl(home, u);
                if (home.toLowerCase(Locale.ROOT).contains("java united")) TeamLogos.registerCrestUrl("Malut United", u);
            }
            if (!ob.isEmpty()) {
                TeamLogos.registerCrestUrl(away, "https://static.flashscore.com/res/image/data/" + ob);
            }

            boolean inProgress = "2".equals(ab);
            String ac = safeStr(f.get("AC"));
            long ao = parseLongSafe(f.get("AO"));
            String clock = formatFlashscoreClock(sportId, inProgress, ac, ao, nowSec);
            out.add(new LiveScore(currentLabel, home, away, sh + " - " + sa, clock, inProgress, currentPrio));
        }
        return out;
    }

    private List<LiveScore> fetchEspnScoreboard(String espnPath, String defaultLabel) {
        String body = null;
        for (String host : ESPN_HOSTS) {
            if (isHostCoolingDown(host)) continue;
            String urlStr = host + espnPath + "/scoreboard?_t=" + (System.currentTimeMillis() / 1000L);
            body = httpGet(host, urlStr, false);
            if (body != null && !body.isEmpty()) break;
        }
        List<LiveScore> out = new ArrayList<>();
        if (body == null || body.isEmpty()) return out;
        try {
            JSONObject root = new JSONObject(body);
            JSONArray events = root.optJSONArray("events");
            if (events == null) return out;
            for (int i = 0; i < events.length(); i++) {
                JSONObject ev = events.optJSONObject(i);
                if (ev == null) continue;
                JSONArray comps = ev.optJSONArray("competitions");
                JSONObject comp = (comps != null && comps.length() > 0) ? comps.optJSONObject(0) : null;
                if (comp == null) continue;
                JSONObject status = comp.optJSONObject("status");
                JSONObject stType = status != null ? status.optJSONObject("type") : null;
                String state = stType != null ? stType.optString("state", "") : "";
                if (!"in".equalsIgnoreCase(state) && !"post".equalsIgnoreCase(state)) continue;
                String shortDetail = stType != null ? stType.optString("shortDetail", "").trim() : "";

                String leagueLbl = defaultLabel;
                JSONObject season = ev.optJSONObject("season");
                if (leagueLbl.isEmpty() && season != null) leagueLbl = season.optString("slug", "Sepak Bola");
                int prio = popularLeaguePriority(leagueLbl + " " + espnPath, espnPath.contains("basket") ? 3 : 1);

                JSONArray teams = comp.optJSONArray("competitors");
                if (teams == null || teams.length() < 2) continue;
                String homeName = "", awayName = "", homeScore = "0", awayScore = "0";
                for (int k = 0; k < teams.length(); k++) {
                    JSONObject t = teams.optJSONObject(k);
                    if (t == null) continue;
                    String ha = t.optString("homeAway", "");
                    JSONObject teamObj = t.optJSONObject("team");
                    String dn = teamObj != null ? teamObj.optString("displayName", "") : "";
                    String logo = teamObj != null ? teamObj.optString("logo", "") : "";
                    if (!dn.isEmpty() && logo.startsWith("http")) TeamLogos.registerCrestUrl(dn, logo);
                    String sc = t.optString("score", "0");
                    if ("home".equalsIgnoreCase(ha)) {
                        homeName = dn;
                        homeScore = sc;
                    } else {
                        awayName = dn;
                        awayScore = sc;
                    }
                }
                if (!homeName.isEmpty() && !awayName.isEmpty()) {
                    String clock = shortDetail.replace(" - ", " · ");
                    out.add(new LiveScore(leagueLbl, homeName, awayName, homeScore + " - " + awayScore,
                            clock.isEmpty() ? ("in".equalsIgnoreCase(state) ? "Live" : "FT") : clock,
                            "in".equalsIgnoreCase(state), prio));
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private List<LiveScore> fetchBbcSoccer() {
        List<LiveScore> out = new ArrayList<>();
        String host = "https://web-cdn.api.bbci.co.uk/";
        if (isHostCoolingDown(host)) return out;
        String today = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date());
        String url = host + "wc-poll-data/container/sport-data-scores-fixtures?selectedEndDate=" + today
                + "&selectedStartDate=" + today + "&todayDate=" + today
                + "&urn=urn%3Abbc%3Asportsdata%3Afootball%3Atournament-collection%3Acollated";
        String body = httpGet(host, url, false);
        if (body == null || body.isEmpty()) return out;
        try {
            JSONObject root = new JSONObject(body);
            JSONArray groups = root.optJSONArray("eventGroups");
            if (groups == null) return out;
            for (int g = 0; g < groups.length(); g++) {
                JSONObject grp = groups.optJSONObject(g);
                if (grp == null) continue;
                String lbl = grp.optString("displayLabel", "").trim();
                int prio = popularLeaguePriority(lbl, 1);
                JSONArray sgs = grp.optJSONArray("secondaryGroups");
                if (sgs == null) continue;
                for (int s = 0; s < sgs.length(); s++) {
                    JSONArray evs = sgs.optJSONObject(s) != null ? sgs.optJSONObject(s).optJSONArray("events") : null;
                    if (evs == null) continue;
                    for (int i = 0; i < evs.length(); i++) {
                        JSONObject e = evs.optJSONObject(i);
                        if (e == null) continue;
                        String st = e.optString("status", "");
                        if (!"MidEvent".equalsIgnoreCase(st) && !"PostEvent".equalsIgnoreCase(st)) continue;
                        JSONObject h = e.optJSONObject("home");
                        JSONObject a = e.optJSONObject("away");
                        if (h == null || a == null) continue;
                        String hs = h.optString("score", "").trim();
                        String as = a.optString("score", "").trim();
                        if (hs.isEmpty() || as.isEmpty() || "null".equalsIgnoreCase(hs)) continue;
                        JSONObject pl = e.optJSONObject("periodLabel");
                        String clock = pl != null ? pl.optString("value", "Live") : "Live";
                        boolean inProg = "MidEvent".equalsIgnoreCase(st);
                        out.add(new LiveScore(lbl, h.optString("fullName", ""), a.optString("fullName", ""),
                                hs + " - " + as, clock, inProg, prio));
                    }
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private boolean isHostCoolingDown(String host) {
        Long until = hostCooldownUntil.get(host);
        return until != null && System.currentTimeMillis() < until;
    }

    private void recordHostResult(String host, boolean ok) {
        if (ok) {
            hostFailCount.remove(host);
            hostCooldownUntil.remove(host);
        } else {
            int fails = (hostFailCount.getOrDefault(host, 0)) + 1;
            hostFailCount.put(host, fails);
            if (fails >= 2) {
                hostCooldownUntil.put(host, System.currentTimeMillis() + HOST_COOLDOWN_MS);
                Log.w(TAG, "Circuit breaker opened for " + host + " (cooldown 120s)");
            }
        }
    }

    private String httpGet(String hostKey, String urlStr, boolean flashscoreHeaders) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(4500);
            conn.setReadTimeout(6500);
            conn.setUseCaches(false);
            conn.setRequestProperty("Cache-Control", "no-cache");
            conn.setRequestProperty("Pragma", "no-cache");
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 10) CleanYourTV/3.0");
            if (flashscoreHeaders) conn.setRequestProperty("X-Fsign", "SW9D1eZo");
            int code = conn.getResponseCode();
            if (code != 200) {
                recordHostResult(hostKey, false);
                return null;
            }
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                char[] buf = new char[4096];
                int n;
                while ((n = br.read(buf)) >= 0) sb.append(buf, 0, n);
            }
            recordHostResult(hostKey, true);
            return sb.toString();
        } catch (Throwable t) {
            recordHostResult(hostKey, false);
            Log.w(TAG, "httpGet error (" + hostKey + "): " + t.getMessage());
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String formatFlashscoreClock(int sportId, boolean inProgress, String ac, long ao, long nowSec) {
        if (!inProgress) return "FT";
        if (sportId == 1) {
            if ("38".equals(ac)) return "HT";
            if ("12".equals(ac) && ao > 0) {
                return Math.max(1, Math.min(45, (nowSec - ao) / 60L + 1)) + "'";
            }
            if ("13".equals(ac) && ao > 0) {
                return Math.max(46, Math.min(90, 45 + (nowSec - ao) / 60L + 1)) + "'";
            }
            if ("14".equals(ac) || "15".equals(ac)) return "ET";
            if ("16".equals(ac)) return "PEN";
            return "LIVE";
        }
        if (sportId == 3) {
            if ("1".equals(ac)) return "Q1";
            if ("2".equals(ac)) return "Q2";
            if ("3".equals(ac)) return "Q3";
            if ("4".equals(ac)) return "Q4";
            if ("38".equals(ac)) return "HT";
            if ("6".equals(ac)) return "OT";
            return "LIVE";
        }
        return "LIVE";
    }

    private static String safeStr(String s) {
        return s == null ? "" : s.trim();
    }

    private static long parseLongSafe(String s) {
        if (s == null || s.trim().isEmpty()) return 0L;
        try { return Long.parseLong(s.trim()); } catch (Throwable ignored) { return 0L; }
    }

    private static String norm(String s) {
        if (s == null) return "";
        String c = s.toLowerCase(Locale.ROOT)
                .replaceAll("\\b(fc|sc|cf|ac|as|sv|ps|pers|united|city|utd)\\b", " ")
                .replaceAll("[^a-z0-9]+", " ").trim();
        if (c.equals("java") || c.equals("malut")) return "malut";
        return c;
    }

    private static boolean matchTeam(String a, String b) {
        if (a.isEmpty() || b.isEmpty()) return false;
        if (a.equals(b) || a.contains(b) || b.contains(a)) return true;
        for (String tok : a.split(" ")) {
            if (tok.length() >= 4 && b.contains(tok)) return true;
        }
        return false;
    }
}
