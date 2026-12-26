package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fetches & caches the official BWF World Tour (Super 1000 / Super 750 / Super 500 / World Tour Finals)
 * calendar live from Wikipedia's structured BWF World Tour season pages (with verified 2027 offline fallback)
 * and exposes upcoming/live tournaments as {@link GameDay.Turn} slides for the Game Day widget.
 */
final class BwfWorldTour {
    private static final String TAG = "TvHomeBwf";
    private static final String PREFS = "tvhome_bwf_v1";
    private static final String KEY_JSON = "events_json";
    private static final String KEY_TS = "events_ts";
    private static final long TTL_MS = 24 * 3_600_000L;
    private static final int BWF_RED = 0xFFE11D48;

    private static final Map<String, Integer> MONTHS = new HashMap<>();
    static {
        MONTHS.put("january", 1); MONTHS.put("february", 2); MONTHS.put("march", 3);
        MONTHS.put("april", 4); MONTHS.put("may", 5); MONTHS.put("june", 6);
        MONTHS.put("july", 7); MONTHS.put("august", 8); MONTHS.put("september", 9);
        MONTHS.put("october", 10); MONTHS.put("november", 11); MONTHS.put("december", 12);
    }

    private static final Pattern TOURNAMENT_ROW = Pattern.compile(
            "rowspan=\"\\d+\"\\s*\\|\\s*([0-9]{1,2}\\s*[\\u2013\\-]\\s*[0-9]{1,2}\\s+[A-Za-z]+|[0-9]{1,2}\\s+[A-Za-z]+\\s*[\\u2013\\-]\\s*[0-9]{1,2}\\s+[A-Za-z]+)\\s*\\n"
                    + "\\|[^\\n]*\\n"
                    + "(.*?(?=\\*'''Level:'''[^\\n]+))",
            Pattern.DOTALL
    );
    private static final Pattern P_LEVEL = Pattern.compile("\\*'''Level:'''\\s*([^\\n]+)");
    private static final Pattern P_NAME = Pattern.compile("'''\\[\\[(?:[^\\]|]*\\|)?([^\\]]+)\\]\\]'''");
    private static final Pattern P_HOST = Pattern.compile("\\*'''Host:'''\\s*([^\\n]+)");
    private static final Pattern P_WIKILINK = Pattern.compile("\\[\\[[^\\]|]*\\|([^\\]]+)\\]\\]|\\[\\[([^\\]]+)\\]\\]");
    private static final Pattern P_SAME_MONTH = Pattern.compile("(\\d{1,2})\\s*[\\u2013\\-]\\s*(\\d{1,2})\\s+([A-Za-z]+)");
    private static final Pattern P_CROSS_MONTH = Pattern.compile("(\\d{1,2})\\s+([A-Za-z]+)\\s*[\\u2013\\-]\\s*(\\d{1,2})\\s+([A-Za-z]+)");

    static final class Event {
        final String name;
        final String level;
        final String host;
        final long startMs;
        final long endMs;

        Event(String name, String level, String host, long startMs, long endMs) {
            this.name = name;
            this.level = level;
            this.host = host;
            this.startMs = startMs;
            this.endMs = endMs;
        }
    }

    private final Context appCtx;
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tvhome-bwf");
        t.setDaemon(true);
        return t;
    });
    private volatile List<Event> cachedEvents = Collections.emptyList();
    private volatile boolean fetching;

    BwfWorldTour(Context ctx) {
        this.appCtx = ctx.getApplicationContext();
        loadFromDisk();
        if (cachedEvents.isEmpty()) {
            cachedEvents = builtinFallback2027();
        }
    }

    void refreshIfNeeded(Handler main, Runnable onUpdated) {
        if (fetching || io.isShutdown()) return;
        long ts = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_TS, 0L);
        if (System.currentTimeMillis() - ts < TTL_MS && !cachedEvents.isEmpty()) return;
        fetching = true;
        io.execute(() -> {
            try {
                Calendar cal = Calendar.getInstance();
                int year = cal.get(Calendar.YEAR);
                int month = cal.get(Calendar.MONTH) + 1;
                List<Event> parsed = new ArrayList<>();
                parsed.addAll(fetchYear(year));
                if (month >= 11) {
                    parsed.addAll(fetchYear(year + 1));
                }
                if (!parsed.isEmpty()) {
                    Collections.sort(parsed, Comparator.comparingLong(e -> e.startMs));
                    cachedEvents = parsed;
                    saveToDisk(parsed);
                    if (main != null && onUpdated != null) main.post(onUpdated);
                }
            } catch (Throwable t) {
                Log.w(TAG, "BWF refresh failed: " + t);
            } finally {
                fetching = false;
            }
        });
    }

    /** Returns up to {@code maxCount} live/upcoming BWF World Tour turns sorted soonest-first. */
    List<GameDay.Turn> upcomingTurns(long nowMs, int maxCount) {
        List<Event> src = cachedEvents;
        if (src == null || src.isEmpty()) return Collections.emptyList();
        List<GameDay.Turn> out = new ArrayList<>();
        for (Event e : src) {
            if (e.endMs <= nowMs) continue;
            String title = e.name + " · " + e.level;
            String city = shortHost(e.host);
            out.add(new GameDay.Turn(title, city, e.startMs, e.endMs, BWF_RED, "BWF World Tour"));
            if (out.size() >= maxCount) break;
        }
        return out;
    }

    void shutdown() {
        io.shutdownNow();
    }

    private static String shortHost(String host) {
        if (host == null || host.trim().isEmpty()) return "BWF";
        String h = host.trim();
        if (h.equalsIgnoreCase("TBC") || h.startsWith("TBC")) {
            int comma = h.indexOf(',');
            return comma > 0 ? h.substring(comma + 1).trim() : "BWF";
        }
        int comma = h.indexOf(',');
        return comma > 0 ? h.substring(0, comma).trim() : h;
    }

    private static List<Event> fetchYear(int year) {
        List<Event> out = new ArrayList<>();
        HttpURLConnection conn = null;
        try {
            String urlStr = "https://en.wikipedia.org/w/api.php?action=parse&page="
                    + year + "_BWF_World_Tour&prop=wikitext&format=json";
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(12000);
            conn.setRequestProperty("User-Agent", "CleanYourTV/3.0 (AndroidTV)");
            if (conn.getResponseCode() != 200) return out;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                char[] buf = new char[4096];
                int n;
                while ((n = br.read(buf)) >= 0) sb.append(buf, 0, n);
            }
            JSONObject root = new JSONObject(sb.toString());
            JSONObject parse = root.optJSONObject("parse");
            JSONObject wtObj = parse != null ? parse.optJSONObject("wikitext") : null;
            String wt = wtObj != null ? wtObj.optString("*", "") : "";
            if (wt.isEmpty()) return out;

            Matcher m = TOURNAMENT_ROW.matcher(wt);
            while (m.find()) {
                String dateStr = m.group(1).trim();
                int endIdx = Math.min(wt.length(), m.end() + 90);
                String block = m.group(2) + wt.substring(m.end(), endIdx);
                Matcher lm = P_LEVEL.matcher(block);
                if (!lm.find()) continue;
                String level = stripWikiLinks(lm.group(1)).trim();
                if (!isPremierLevel(level)) continue;

                Matcher nm = P_NAME.matcher(block);
                if (!nm.find()) continue;
                String name = nm.group(1).trim();
                if (name.isEmpty()) continue;

                String host = "";
                Matcher hm = P_HOST.matcher(block);
                if (hm.find()) host = stripWikiLinks(hm.group(1)).trim();

                long[] range = parseDateRange(year, dateStr);
                if (range == null) continue;
                out.add(new Event(name, normalizeLevel(level), host, range[0], range[1]));
            }
        } catch (Throwable ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return out;
    }

    private static boolean isPremierLevel(String lvl) {
        String l = lvl.toLowerCase(Locale.ROOT);
        return l.contains("super 1000") || l.contains("super 750")
                || l.contains("super 500") || l.contains("world tour finals");
    }

    private static String normalizeLevel(String lvl) {
        String l = lvl.toLowerCase(Locale.ROOT);
        if (l.contains("world tour finals")) return "World Tour Finals";
        if (l.contains("1000")) return "Super 1000";
        if (l.contains("750")) return "Super 750";
        if (l.contains("500")) return "Super 500";
        return lvl;
    }

    private static String stripWikiLinks(String s) {
        Matcher m = P_WIKILINK.matcher(s);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String rep = m.group(1) != null ? m.group(1) : (m.group(2) != null ? m.group(2) : "");
            m.appendReplacement(sb, Matcher.quoteReplacement(rep));
        }
        m.appendTail(sb);
        return sb.toString().replaceAll("<[^>]+>", "").trim();
    }

    private static long[] parseDateRange(int year, String raw) {
        try {
            ZoneId wib = ZoneId.of("Asia/Jakarta");
            Matcher sm = P_SAME_MONTH.matcher(raw);
            if (sm.find()) {
                int d1 = Integer.parseInt(sm.group(1));
                int d2 = Integer.parseInt(sm.group(2));
                Integer mo = MONTHS.get(sm.group(3).toLowerCase(Locale.ROOT));
                if (mo == null) return null;
                long s = LocalDate.of(year, mo, d1).atTime(9, 0).atZone(wib).toInstant().toEpochMilli();
                long e = LocalDate.of(year, mo, d2).atTime(23, 0).atZone(wib).toInstant().toEpochMilli();
                return new long[]{s, e};
            }
            Matcher cm = P_CROSS_MONTH.matcher(raw);
            if (cm.find()) {
                int d1 = Integer.parseInt(cm.group(1));
                Integer m1 = MONTHS.get(cm.group(2).toLowerCase(Locale.ROOT));
                int d2 = Integer.parseInt(cm.group(3));
                Integer m2 = MONTHS.get(cm.group(4).toLowerCase(Locale.ROOT));
                if (m1 == null || m2 == null) return null;
                int endYear = m2 < m1 ? year + 1 : year;
                long s = LocalDate.of(year, m1, d1).atTime(9, 0).atZone(wib).toInstant().toEpochMilli();
                long e = LocalDate.of(endYear, m2, d2).atTime(23, 0).atZone(wib).toInstant().toEpochMilli();
                return new long[]{s, e};
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private void saveToDisk(List<Event> list) {
        try {
            JSONArray arr = new JSONArray();
            for (Event e : list) {
                JSONObject o = new JSONObject();
                o.put("n", e.name);
                o.put("l", e.level);
                o.put("h", e.host);
                o.put("s", e.startMs);
                o.put("e", e.endMs);
                arr.put(o);
            }
            appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY_JSON, arr.toString())
                    .putLong(KEY_TS, System.currentTimeMillis())
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    private void loadFromDisk() {
        try {
            String raw = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_JSON, "");
            if (raw == null || raw.isEmpty()) return;
            JSONArray arr = new JSONArray(raw);
            List<Event> list = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                list.add(new Event(
                        o.optString("n", ""),
                        o.optString("l", ""),
                        o.optString("h", ""),
                        o.optLong("s", 0L),
                        o.optLong("e", 0L)
                ));
            }
            if (!list.isEmpty()) cachedEvents = list;
        } catch (Throwable ignored) {
        }
    }

    /** Official 2027 BWF World Tour Super 1000 / 750 / 500 / Finals offline fallback. */
    private static List<Event> builtinFallback2027() {
        List<Event> out = new ArrayList<>();
        Object[][] rows = {
                {"Malaysia Open", "Super 1000", "Kuala Lumpur, Malaysia", 2027, 1, 21, 1, 31},
                {"India Open", "Super 750", "New Delhi, India", 2027, 2, 2, 2, 7},
                {"Indonesia Masters", "Super 500", "Jakarta, Indonesia", 2027, 2, 9, 2, 14},
                {"German Open", "Super 500", "Mülheim, Germany", 2027, 2, 23, 2, 28},
                {"All England Open", "Super 1000", "Birmingham, England", 2027, 3, 4, 3, 14},
                {"Korea Open", "Super 500", "South Korea", 2027, 5, 11, 5, 16},
                {"Hong Kong Open", "Super 750", "Hong Kong", 2027, 5, 18, 5, 23},
                {"Indonesia Open", "Super 1000", "Jakarta, Indonesia", 2027, 5, 27, 6, 6},
                {"Singapore Open", "Super 500", "Singapore", 2027, 6, 8, 6, 13},
                {"Thailand Open", "Super 500", "Bangkok, Thailand", 2027, 8, 10, 8, 15},
                {"Malaysia Masters", "Super 500", "Kuala Lumpur, Malaysia", 2027, 8, 17, 8, 22},
                {"Japan Open", "Super 750", "Tokyo, Japan", 2027, 8, 24, 8, 29},
                {"China Open", "Super 1000", "Chengdu, China", 2027, 9, 2, 9, 12},
                {"Arctic Open", "Super 500", "Vantaa, Finland", 2027, 9, 28, 10, 3},
                {"French Open", "Super 750", "Paris, France", 2027, 10, 5, 10, 10},
                {"Denmark Open", "Super 1000", "Odense, Denmark", 2027, 10, 14, 10, 24},
                {"China Masters", "Super 750", "Shenzhen, China", 2027, 11, 2, 11, 7},
                {"Japan Masters", "Super 500", "Kumamoto, Japan", 2027, 11, 9, 11, 14},
                {"Australian Open", "Super 500", "Sydney, Australia", 2027, 11, 16, 11, 21},
                {"BWF World Tour Finals", "World Tour Finals", "BWF Finals", 2027, 12, 1, 12, 5}
        };
        ZoneId wib = ZoneId.of("Asia/Jakarta");
        for (Object[] r : rows) {
            int y = (Integer) r[3];
            long s = LocalDate.of(y, (Integer) r[4], (Integer) r[5]).atTime(9, 0).atZone(wib).toInstant().toEpochMilli();
            long e = LocalDate.of(y, (Integer) r[6], (Integer) r[7]).atTime(23, 0).atZone(wib).toInstant().toEpochMilli();
            out.add(new Event((String) r[0], (String) r[1], (String) r[2], s, e));
        }
        return out;
    }
}
