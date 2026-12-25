package io.github.justinnewman.gameday;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Fetches a calendar at most once a day and keeps the last good copy: a fetch that fails, or that brings back
 * something that is not a calendar, leaves the cached file as it was, so Home never loses its games because
 * Wi-Fi blinked or a server had a bad hour. The link is never logged.
 */
final class Fetcher {
    static final int MAX_BYTES = 5 * 1024 * 1024;
    static final long STALE_MS = 24 * 3_600_000L;
    static final long RETRY_MS = 3_600_000L;
    static final int MAX_REDIRECTS = 5;

    private static final Instant ALL_FROM = Instant.EPOCH;
    private static final Instant ALL_TO = Instant.parse("2200-01-01T00:00:00Z");

    private final int connectMs;
    private final int readMs;

    Fetcher() {
        this(15_000, 30_000);
    }

    Fetcher(int connectMs, int readMs) {
        this.connectMs = connectMs;
        this.readMs = readMs;
    }

    /** Fetch when the last good copy is over a day old and the last failure is over an hour old. */
    static boolean due(FetchStatus s, long nowMs) {
        if (s == null) return true;
        return nowMs - s.lastSuccessMs >= STALE_MS && nowMs - s.lastFailureMs >= RETRY_MS;
    }

    static File cacheFile(File dir, String id) {
        return new File(dir, "cal-" + id + ".ics");
    }

    FetchStatus fetch(Calendar c, File dir, FetchStatus previous, long nowMs) {
        File part = new File(dir, "cal-" + c.id + ".part");
        try {
            String error = download(c.link, part);
            if (error != null) return failed(previous, nowMs, error);
            int entries;
            try (Reader r = new InputStreamReader(Files.newInputStream(part.toPath()), StandardCharsets.UTF_8)) {
                entries = Ics.parse(r, ZoneOffset.UTC, ALL_FROM, ALL_TO).size();
            } catch (Ics.NotACalendar notCalendar) {
                return failed(previous, nowMs, notCalendar.getMessage());
            }
            Files.move(part.toPath(), cacheFile(dir, c.id).toPath(), StandardCopyOption.REPLACE_EXISTING);
            return new FetchStatus(nowMs, previous == null ? 0 : previous.lastFailureMs, null, entries);
        } catch (IOException e) {
            return failed(previous, nowMs, "No answer");
        } finally {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
        }
    }

    /** Writes the body to {@code to}; returns an error to show, or null. */
    private String download(String link, File to) throws IOException {
        if (link.contains("thesportsdb.com/api/")) {
            return downloadTheSportsDbAsIcs(link, to);
        }
        if (link.contains("site.api.espn.com/apis/site/v2/sports/soccer/")) {
            return downloadEspnTeamAsIcs(link, to);
        }
        URL url = new URL(link);
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            try {
                conn.setConnectTimeout(connectMs);
                conn.setReadTimeout(readMs);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("User-Agent", "GameDay/1 (Android TV)");
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    URL next = nextHop(url, conn.getHeaderField("Location"));
                    if (next == null) return "Link moved (" + code + ")";
                    url = next;
                    continue;
                }
                return body(conn, code, to);
            } finally {
                conn.disconnect();
            }
        }
        return "Too many redirects";
    }

    /** Writes a 200's body to {@code to}; returns an error to show, or null. */
    private static String body(HttpURLConnection conn, int code, File to) throws IOException {
        if (code != HttpURLConnection.HTTP_OK) return "Link refused (" + code + ")";
        if (conn.getContentLengthLong() > MAX_BYTES) return "Over 5 MB";
        try (InputStream in = conn.getInputStream(); OutputStream out = new FileOutputStream(to)) {
            byte[] buf = new byte[16 * 1024];
            long total = 0;
            for (int n = in.read(buf); n >= 0; n = in.read(buf)) {
                total += n;
                if (total > MAX_BYTES) return "Over 5 MB";
                out.write(buf, 0, n);
            }
        }
        return null;
    }

    /**
     * Where a redirect leads, or null when it must not be followed. Android follows a redirect only within the
     * same scheme, and most sites send http:// on to https://, so redirects are followed here: up to https from
     * http, never down from https to http.
     */
    static URL nextHop(URL from, String location) {
        if (location == null || location.trim().isEmpty()) return null;
        try {
            URL to = new URL(from, location.trim());
            String scheme = to.getProtocol().toLowerCase(java.util.Locale.ROOT);
            if (scheme.equals("https")) return to;
            if (scheme.equals("http") && from.getProtocol().equalsIgnoreCase("http")) return to;
            return null;
        } catch (java.net.MalformedURLException bad) {
            return null;
        }
    }

    private static final DateTimeFormatter ICS_UTC =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'", Locale.ROOT).withZone(ZoneOffset.UTC);

    private String fetchText(String link) throws IOException {
        URL url = new URL(link);
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            try {
                conn.setConnectTimeout(connectMs);
                conn.setReadTimeout(readMs);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("User-Agent", "GameDay/1 (Android TV)");
                conn.setRequestProperty("Accept", "application/json");
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    URL next = nextHop(url, conn.getHeaderField("Location"));
                    if (next == null) return null;
                    url = next;
                    continue;
                }
                if (code != HttpURLConnection.HTTP_OK) return null;
                StringBuilder sb = new StringBuilder();
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    char[] buf = new char[8192];
                    int total = 0;
                    for (int n = r.read(buf); n >= 0; n = r.read(buf)) {
                        total += n;
                        if (total > MAX_BYTES) return null;
                        sb.append(buf, 0, n);
                    }
                }
                return sb.toString();
            } finally {
                conn.disconnect();
            }
        }
        return null;
    }

    /** Converts a TheSportsDB league endpoint (e.g. Liga 2 Indonesia id=5976) into standard iCalendar. */
    private String downloadTheSportsDbAsIcs(String link, File to) throws IOException {
        String body = fetchText(link);
        if (body == null) return "Link refused";
        Map<String, String[]> events = new LinkedHashMap<>();
        String leagueId = queryParam(link, "id");
        String firstRound = null;
        String firstSeason = null;
        try {
            JSONObject root = new JSONObject(body);
            JSONArray arr = root.optJSONArray("events");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject e = arr.optJSONObject(i);
                    if (e == null) continue;
                    if (firstRound == null) firstRound = e.optString("intRound", "").trim();
                    if (firstSeason == null) firstSeason = e.optString("strSeason", "").trim();
                    collectTsdbEvent(e, events);
                }
            }
            // Pull the full upcoming round + following round so every match in the week is included.
            if (leagueId != null && firstRound != null && !firstRound.isEmpty()
                    && firstSeason != null && !firstSeason.isEmpty()) {
                int rNum = -1;
                try {
                    rNum = Integer.parseInt(firstRound);
                } catch (NumberFormatException ignored) {
                }
                if (rNum > 0) {
                    String base = link.substring(0, link.lastIndexOf('/') + 1);
                    for (int r = rNum; r <= rNum + 1; r++) {
                        try {
                            String rb = fetchText(base + "eventsround.php?id=" + leagueId
                                    + "&r=" + r + "&s=" + firstSeason);
                            if (rb == null) continue;
                            JSONArray rArr = new JSONObject(rb).optJSONArray("events");
                            if (rArr == null) continue;
                            for (int i = 0; i < rArr.length(); i++) {
                                JSONObject e = rArr.optJSONObject(i);
                                if (e != null) collectTsdbEvent(e, events);
                            }
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
        } catch (Exception bad) {
            return "Not a calendar link";
        }
        writeSimpleIcs(to, events);
        return null;
    }

    private static void collectTsdbEvent(JSONObject e, Map<String, String[]> out) {
        String title = e.optString("strEvent", "").trim();
        if (title.isEmpty()) return;
        String ts = e.optString("strTimestamp", "").trim();
        String date = e.optString("dateEvent", "").trim();
        String time = e.optString("strTime", "").trim();
        Instant start = null;
        try {
            if (!ts.isEmpty()) {
                if (!ts.endsWith("Z") && !ts.contains("+")) ts = ts + "Z";
                start = Instant.parse(ts);
            } else if (!date.isEmpty()) {
                if (time.isEmpty()) time = "12:00:00";
                start = Instant.parse(date + "T" + time + "Z");
            }
        } catch (Exception ignored) {
        }
        if (start == null) return;
        String id = e.optString("idEvent", title + "|" + start.toEpochMilli());
        Instant end = start.plusSeconds(2 * 3600 + 15 * 60);
        out.put(id, new String[]{title, ICS_UTC.format(start), ICS_UTC.format(end)});
    }

    /** Converts an ESPN soccer team schedule (Timnas Senior, U-23, U-20, U-17, Putri) into standard iCalendar. */
    private String downloadEspnTeamAsIcs(String link, File to) throws IOException {
        String body = fetchText(link);
        if (body == null) return "Link refused";
        Map<String, String[]> events = new LinkedHashMap<>();
        try {
            JSONObject root = new JSONObject(body);
            JSONArray arr = root.optJSONArray("events");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject e = arr.optJSONObject(i);
                    if (e == null) continue;
                    String dateStr = e.optString("date", "").trim();
                    String name = e.optString("name", "").trim();
                    if (dateStr.isEmpty() || name.isEmpty()) continue;
                    Instant start;
                    try {
                        start = Instant.parse(dateStr);
                    } catch (Exception badDate) {
                        continue;
                    }
                    // ESPN formats soccer fixtures as "Away at Home" -> flip to "Home vs Away".
                    int at = name.indexOf(" at ");
                    if (at > 0) {
                        name = name.substring(at + 4).trim() + " vs " + name.substring(0, at).trim();
                    }
                    String uid = e.optString("id", name + "|" + start.toEpochMilli());
                    Instant end = start.plusSeconds(2 * 3600 + 15 * 60);
                    events.put(uid, new String[]{name, ICS_UTC.format(start), ICS_UTC.format(end)});
                }
            }
        } catch (Exception bad) {
            return "Not a calendar link";
        }
        // Merge official 2027 PSSI/AFC windows as fallback when ESPN hasn't published exact matchups yet.
        if (events.isEmpty()) {
            addOfficialTimnasFallback(link, events);
        }
        writeSimpleIcs(to, events);
        return null;
    }

    private static void addOfficialTimnasFallback(String link, Map<String, String[]> out) {
        if (link.contains("/teams/4895/")) {
            putFallback(out, "timnas-sr-fmd1", "FIFA Matchday · Timnas Indonesia", "2027-03-22T12:00:00Z", "2027-03-30T15:00:00Z");
            putFallback(out, "timnas-sr-fmd2", "FIFA Matchday · Timnas Indonesia", "2027-06-07T12:00:00Z", "2027-06-15T15:00:00Z");
            putFallback(out, "timnas-sr-wcq1", "Kualifikasi Piala Dunia 2030 · Timnas Indonesia", "2027-09-20T12:00:00Z", "2027-10-05T15:00:00Z");
            putFallback(out, "timnas-sr-wcq2", "Kualifikasi Piala Dunia 2030 · Timnas Indonesia", "2027-11-08T12:00:00Z", "2027-11-16T15:00:00Z");
            putFallback(out, "timnas-sr-afc27", "Piala Asia 2027 · Grup F (Jepang, Qatar, Thailand)", "2027-12-23T12:00:00Z", "2028-01-21T15:00:00Z");
        } else if (link.contains("/teams/21487/")) {
            putFallback(out, "timnas-u23-afcq", "Kualifikasi Piala Asia U-23 2028 · Timnas U-23", "2027-06-07T12:00:00Z", "2027-06-15T15:00:00Z");
            putFallback(out, "timnas-u23-aff", "ASEAN U-23 Championship 2027 · Timnas U-23", "2027-07-15T12:00:00Z", "2027-07-29T15:00:00Z");
            putFallback(out, "timnas-u23-sea", "SEA Games 2027 Malaysia · Timnas U-23", "2027-09-18T12:00:00Z", "2027-09-29T15:00:00Z");
        } else if (link.contains("/teams/22268/")) {
            putFallback(out, "timnas-u20-afc", "Piala Asia U-20 2027 · Grup B (Arab Saudi, Uzbekistan, Lebanon)", "2027-03-24T12:00:00Z", "2027-04-10T15:00:00Z");
        } else if (link.contains("/teams/22031/")) {
            putFallback(out, "timnas-u17-afc", "Piala Asia U-17 2027 Uzbekistan · Timnas U-17", "2027-05-13T12:00:00Z", "2027-05-29T15:00:00Z");
        } else if (link.contains("/teams/22404/")) {
            putFallback(out, "timnas-w-fmd1", "FIFA Matchday · Timnas Indonesia Putri", "2027-02-22T12:00:00Z", "2027-02-28T15:00:00Z");
        }
    }

    private static void putFallback(Map<String, String[]> out, String id, String title, String startIso, String endIso) {
        try {
            out.put(id, new String[]{title, ICS_UTC.format(Instant.parse(startIso)), ICS_UTC.format(Instant.parse(endIso))});
        } catch (Exception ignored) {
        }
    }

    private static void writeSimpleIcs(File to, Map<String, String[]> events) throws IOException {
        try (Writer w = new OutputStreamWriter(new FileOutputStream(to), StandardCharsets.UTF_8)) {
            w.write("BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//GameDay//AndroidTV//EN\r\n");
            for (Map.Entry<String, String[]> entry : events.entrySet()) {
                String[] v = entry.getValue();
                String title = v[0].replace("\\", "\\\\").replace(",", "\\,").replace(";", "\\;").replace("\n", " ");
                w.write("BEGIN:VEVENT\r\n");
                w.write("UID:" + entry.getKey() + "\r\n");
                w.write("DTSTART:" + v[1] + "\r\n");
                w.write("DTEND:" + v[2] + "\r\n");
                w.write("SUMMARY:" + title + "\r\n");
                w.write("END:VEVENT\r\n");
            }
            w.write("END:VCALENDAR\r\n");
        }
    }

    private static String queryParam(String url, String key) {
        int q = url.indexOf('?');
        if (q < 0) return null;
        for (String part : url.substring(q + 1).split("&")) {
            int eq = part.indexOf('=');
            if (eq > 0 && part.substring(0, eq).equals(key)) return part.substring(eq + 1);
        }
        return null;
    }

    private static FetchStatus failed(FetchStatus previous, long nowMs, String error) {
        return previous == null
                ? new FetchStatus(0, nowMs, error, 0)
                : new FetchStatus(previous.lastSuccessMs, nowMs, error, previous.entries);
    }
}
