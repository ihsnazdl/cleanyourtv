package com.gathin.tvhome;

import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Official Indonesian football data source powered directly by ileague.id
 * (operator of BRI Super League, Pegadaian Championship, and I.League Cup).
 *
 * One lightweight HTML request per competition provides:
 *  - Official standings table (rank, club, MP, W, D, L, GD, PTS)
 *  - Official club crest PNG URLs (auto-registered in TeamLogos)
 *  - Upcoming fixtures with exact ISO dates & WIB kickoff times
 *  - Recent match results extracted from club form history
 */
final class ILeagueClient {
    private static final String TAG = "TvHomeILeague";
    static final String SLUG_BRI = "BRI_SUPER_LEAGUE_2026-27";
    static final String SLUG_PEGADAIAN = "PEGADAIAN_CHAMPIONSHIP_2026-27";
    static final String SLUG_CUP = "I.LEAGUE_CUP_2026-2027";

    private static final long CACHE_TTL_MS = 10 * 60_000L;

    static final class StandingRow {
        final String sectionHeader;
        final String rank;
        final String club;
        final String mp;
        final String wdl;
        final String gd;
        final String pts;

        StandingRow(String sectionHeader, String rank, String club, String mp, String wdl, String gd, String pts) {
            this.sectionHeader = sectionHeader;
            this.rank = rank;
            this.club = club;
            this.mp = mp;
            this.wdl = wdl;
            this.gd = gd;
            this.pts = pts;
        }
    }

    static final class Fixture {
        final String leagueName;
        final String home;
        final String away;
        final String dateIso;   // yyyy-MM-dd
        final String timeWib;   // HH:mm
        final long startMs;
        final String status;    // "pre" or "post"

        Fixture(String leagueName, String home, String away, String dateIso, String timeWib, long startMs, String status) {
            this.leagueName = leagueName;
            this.home = home;
            this.away = away;
            this.dateIso = dateIso;
            this.timeWib = timeWib;
            this.startMs = startMs;
            this.status = status;
        }
    }

    static final class CompData {
        final String leagueName;
        final List<StandingRow> standings;
        final List<Fixture> upcoming;
        final List<Fixture> recent;
        final long fetchedMs;

        CompData(String leagueName, List<StandingRow> standings, List<Fixture> upcoming, List<Fixture> recent) {
            this.leagueName = leagueName;
            this.standings = standings;
            this.upcoming = upcoming;
            this.recent = recent;
            this.fetchedMs = System.currentTimeMillis();
        }
    }

    private static final Map<String, CompData> CACHE = new ConcurrentHashMap<>();

    private static final Pattern TR_PATTERN = Pattern.compile("<tr[^>]*>(.*?)</tr>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern TD_PATTERN = Pattern.compile("<td[^>]*>(.*?)</td>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern IMG_URL_PATTERN = Pattern.compile("https://assets\\.ileague\\.id/uploads/images/logo/[^'\"\\s>]+\\.png");
    private static final Pattern CLUB_SPAN_PATTERN = Pattern.compile("standings-club[^>]*>.*?<span[^>]*>(.*?)</span>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern NEXT_LINK_PATTERN = Pattern.compile(
            "result/detail/[^/\"']+/(\\d{4}-\\d{2}-\\d{2})/([^/\"']+)/([^/\"'\\s>]+).*?badge[^>]*>\\s*(\\d{1,2}:\\d{2})\\s*<",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern FORM_LINK_PATTERN = Pattern.compile(
            "result/detail/[^/\"']+/(\\d{4}-\\d{2}-\\d{2})/([^/\"']+)/([^/\"']+)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern TAG_PATTERN = Pattern.compile("<[^>]+>");

    static String displayNameFor(String slug) {
        if (SLUG_BRI.equals(slug)) return "BRI Super League";
        if (SLUG_PEGADAIAN.equals(slug)) return "Pegadaian Championship";
        if (SLUG_CUP.equals(slug)) return "I.League Cup";
        return "Indonesia";
    }

    static CompData fetch(String slug) {
        long now = System.currentTimeMillis();
        CompData cached = CACHE.get(slug);
        if (cached != null && now - cached.fetchedMs < CACHE_TTL_MS && (!cached.standings.isEmpty() || !cached.upcoming.isEmpty())) {
            return cached;
        }
        String leagueName = displayNameFor(slug);
        String html = httpGet("https://ileague.id/table/index/" + slug);
        if (html == null || html.isEmpty()) {
            return cached;
        }
        try {
            CompData parsed = parse(slug, leagueName, html, now);
            CACHE.put(slug, parsed);
            Log.i(TAG, leagueName + " rows=" + parsed.standings.size()
                    + " upcoming=" + parsed.upcoming.size() + " recent=" + parsed.recent.size());
            return parsed;
        } catch (Throwable t) {
            Log.w(TAG, "parse(" + slug + ") err: " + t.getMessage());
            return cached;
        }
    }

    /** Refreshes all 3 official Indonesian competitions in the caller's background thread. */
    static void refreshAll() {
        fetch(SLUG_BRI);
        fetch(SLUG_PEGADAIAN);
        fetch(SLUG_CUP);
    }

    /** Builds GameDay.Turn cards for upcoming official Indonesian matches (BRI, Pegadaian, I.League Cup). */
    static List<GameDay.Turn> upcomingTurns(long nowMs, int maxPerComp) {
        List<GameDay.Turn> out = new ArrayList<>();
        String[] slugs = {SLUG_BRI, SLUG_PEGADAIAN, SLUG_CUP};
        int[] colors = {0xFF2563EB, 0xFF16A34A, 0xFFD97706};
        for (int i = 0; i < slugs.length; i++) {
            CompData cd = CACHE.get(slugs[i]);
            if (cd == null || cd.upcoming.isEmpty()) continue;
            int added = 0;
            long anchorStart = -1L;
            for (Fixture f : cd.upcoming) {
                if (added >= maxPerComp) break;
                // Keep matches currently live (started up to 2h ago) or upcoming within 25 days
                if (f.startMs > 0 && f.startMs < nowMs - 2 * 3600_000L) continue;
                if (f.startMs > nowMs + 25L * 24 * 3600_000L) continue;
                if (anchorStart < 0L) {
                    anchorStart = f.startMs;
                } else if (f.startMs > nowMs && f.startMs > anchorStart + 24 * 3600_000L) {
                    break;
                }
                String title = f.home + " vs " + f.away;
                long endMs = f.startMs + 2 * 3600_000L;
                out.add(new GameDay.Turn(title, "", f.startMs, endMs, colors[i], cd.leagueName));
                added++;
            }
        }
        Collections.sort(out, (a, b) -> Long.compare(a.startMs, b.startMs));
        return out;
    }

    private static CompData parse(String slug, String leagueName, String html, long nowMs) {
        List<StandingRow> standings = new ArrayList<>();
        List<Fixture> upcoming = new ArrayList<>();
        List<Fixture> recent = new ArrayList<>();
        Set<String> seenUpcoming = new HashSet<>();
        Set<String> seenRecent = new HashSet<>();

        int groupNum = 0;
        boolean isCup = SLUG_CUP.equals(slug);
        boolean isPegadaian = SLUG_PEGADAIAN.equals(slug);
        int lastRank = 999;

        Matcher trM = TR_PATTERN.matcher(html);
        while (trM.find()) {
            String tr = trM.group(1);
            List<String> tds = new ArrayList<>();
            Matcher tdM = TD_PATTERN.matcher(tr);
            while (tdM.find()) tds.add(tdM.group(1));
            if (tds.size() < 10) continue;

            String rank = cleanText(tds.get(0));
            if (!rank.matches("\\d+")) continue;
            int rankInt = Integer.parseInt(rank);

            // Detect new group/zone table restart (e.g. rank drops back to 1)
            if (rankInt == 1 && rankInt <= lastRank && (isCup || isPegadaian)) {
                groupNum++;
                String hdr = isCup
                        ? ("GRUP " + groupLabel(groupNum))
                        : ("GRUP " + groupNum);
                standings.add(new StandingRow(hdr, "", "", "", "", "", ""));
            }
            lastRank = rankInt;

            String clubTd = tds.get(1);
            String club = "";
            Matcher cm = CLUB_SPAN_PATTERN.matcher(clubTd);
            if (cm.find()) club = prettifyClub(cleanText(cm.group(1)));
            if (club.isEmpty()) club = prettifyClub(cleanText(clubTd));
            Matcher im = IMG_URL_PATTERN.matcher(clubTd);
            if (im.find() && !club.isEmpty()) {
                TeamLogos.registerCrestUrl(club, im.group(0));
            }

            String mp = cleanText(tds.get(2));
            String w = cleanText(tds.get(3));
            String d = cleanText(tds.get(4));
            String l = cleanText(tds.get(5));
            String gd = cleanText(tds.get(8));
            String pts = cleanText(tds.get(9));
            standings.add(new StandingRow(null, rank, club, mp, w + "-" + d + "-" + l, gd, pts));

            // Extract club crest URLs inside popover/form links too
            if (tds.size() >= 11) {
                String formTd = tds.get(10);
                Matcher fm = FORM_LINK_PATTERN.matcher(formTd);
                while (fm.find()) {
                    String dateIso = fm.group(1);
                    String home = prettifySlug(fm.group(2));
                    String away = prettifySlug(fm.group(3));
                    String key = dateIso + "|" + home + "|" + away;
                    if (seenRecent.add(key)) {
                        long ms = parseWibMs(dateIso, "19:00");
                        recent.add(new Fixture(leagueName, home, away, dateIso, "Selesai", ms, "post"));
                    }
                }
            }
            if (tds.size() >= 12) {
                String nextTd = tds.get(11);
                String unescaped = nextTd.replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">");
                Matcher nm = NEXT_LINK_PATTERN.matcher(unescaped);
                if (nm.find()) {
                    String dateIso = nm.group(1);
                    String home = prettifySlug(nm.group(2));
                    String away = prettifySlug(nm.group(3));
                    String timeWib = nm.group(4);
                    String key = dateIso + "|" + home + "|" + away;
                    if (seenUpcoming.add(key)) {
                        long ms = parseWibMs(dateIso, timeWib);
                        if (ms == 0 || ms >= nowMs - 2 * 3600_000L) {
                            upcoming.add(new Fixture(leagueName, home, away, dateIso, timeWib, ms, "pre"));
                        }
                    }
                }
            }
        }

        Collections.sort(upcoming, (a, b) -> Long.compare(a.startMs, b.startMs));
        Collections.sort(recent, (a, b) -> Long.compare(b.startMs, a.startMs));
        return new CompData(leagueName, standings, upcoming, recent);
    }

    private static String groupLabel(int n) {
        if (n >= 1 && n <= 26) return String.valueOf((char) ('A' + (n - 1)));
        return String.valueOf(n);
    }

    private static String cleanText(String s) {
        if (s == null) return "";
        return TAG_PATTERN.matcher(s).replaceAll(" ")
                .replace("&amp;", "&").replace("&nbsp;", " ")
                .replaceAll("\\s+", " ").trim();
    }

    private static String prettifySlug(String raw) {
        if (raw == null) return "";
        String cleaned = raw.replace('_', ' ').replace('-', ' ').trim();
        return prettifyClub(cleaned);
    }

    private static String prettifyClub(String raw) {
        if (raw == null) return "";
        String s = raw.replaceAll("\\s*\\([^)]*\\)\\s*", " ").replaceAll("\\s+", " ").trim();
        String[] parts = s.split(" ");
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            String up = p.toUpperCase(Locale.ROOT);
            if ("FC".equals(up) || "PSMS".equals(up) || "PSIS".equals(up) || "PSPS".equals(up)
                    || "PSS".equals(up) || "PSM".equals(up) || "PSIM".equals(up) || "PSBS".equals(up)
                    || "PSKC".equals(up) || "PSDS".equals(up) || "PSCS".equals(up) || "PSC".equals(up)
                    || "BFC".equals(up) || "MUFC".equals(up) || "KU".equals(up) || "U19".equals(up)
                    || "II".equals(up) || "AS".equals(up)) {
                sb.append(up);
            } else {
                sb.append(Character.toUpperCase(p.charAt(0)));
                if (p.length() > 1) sb.append(p.substring(1).toLowerCase(Locale.ROOT));
            }
        }
        return sb.toString();
    }

    private static long parseWibMs(String dateIso, String timeWib) {
        try {
            String t = (timeWib != null && timeWib.matches("\\d{1,2}:\\d{2}")) ? timeWib : "19:00";
            SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
            sdf.setTimeZone(TimeZone.getTimeZone("Asia/Jakarta"));
            Date d = sdf.parse(dateIso + " " + t);
            return d == null ? 0L : d.getTime();
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private static String httpGet(String urlStr) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(9000);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 10; TV) CleanYourTV/3.8");
            if (conn.getResponseCode() != 200) return null;
            BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[4096];
            int n;
            while ((n = br.read(buf)) > 0) sb.append(buf, 0, n);
            br.close();
            return sb.toString();
        } catch (Throwable t) {
            Log.w(TAG, "httpGet failed " + urlStr + ": " + t.getMessage());
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
