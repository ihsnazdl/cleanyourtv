package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Adaptive, offline-safe Indonesian TV & streaming broadcast-rights resolver for Game Day.
 * Fetches a tiny (~2 KB) JSON file from GitHub at most every 12 hours using ETag caching,
 * supports date-aware validUntil/afterLabel transitions, and always falls back to built-in
 * verified 2026–2027 defaults if offline, rate-limited, or unparsable.
 */
final class BroadcastRights {
    static final String DEFAULT_URL =
            "https://raw.githubusercontent.com/ihsnazdl/cleanyourtv/main/broadcast_rights_id.json";

    private static final String PREFS = "broadcast_rights_cache";
    private static final String KEY_JSON = "json";
    private static final String KEY_ETAG = "etag";
    private static final String KEY_LAST_OK_MS = "last_ok_ms";
    private static final String KEY_LAST_TRY_MS = "last_try_ms";

    private static final long REFRESH_MS = 12L * 60L * 60L * 1000L; // 12h
    private static final long RETRY_MS = 30L * 60L * 1000L;         // 30m backoff on error
    private static final int TIMEOUT_MS = 5000;
    private static final int MAX_BODY_BYTES = 64 * 1024;

    private static final AtomicBoolean LOADED = new AtomicBoolean(false);
    private static final AtomicBoolean FETCHING = new AtomicBoolean(false);
    private static volatile List<Rule> remoteRules = Collections.emptyList();

    private BroadcastRights() {}

    static final class Rule {
        final String[] match;
        final String[] exact;
        final String[] notMatch;
        final String label;
        final String validUntil;
        final String afterLabel;

        Rule(String[] match, String[] exact, String[] notMatch, String label, String validUntil, String afterLabel) {
            this.match = match;
            this.exact = exact;
            this.notMatch = notMatch;
            this.label = label;
            this.validUntil = validUntil;
            this.afterLabel = afterLabel;
        }

        boolean matches(String lowLeague) {
            boolean hit = false;
            for (String e : exact) {
                if (!e.isEmpty() && lowLeague.equals(e)) {
                    hit = true;
                    break;
                }
            }
            if (!hit) {
                for (String m : match) {
                    if (!m.isEmpty() && lowLeague.contains(m)) {
                        hit = true;
                        break;
                    }
                }
            }
            if (!hit) return false;
            for (String n : notMatch) {
                if (!n.isEmpty() && lowLeague.contains(n)) return false;
            }
            return true;
        }

        String resolveLabel(String todayIso) {
            if (!validUntil.isEmpty() && todayIso.compareTo(validUntil) > 0) {
                return afterLabel;
            }
            return label;
        }
    }

    /** Load cached rules immediately and refresh asynchronously in the background if stale. */
    static void ensureLoadedAndRefresh(Context context, Runnable onUpdated) {
        if (context == null) return;
        final Context app = context.getApplicationContext();
        SharedPreferences prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (LOADED.compareAndSet(false, true)) {
            String cached = prefs.getString(KEY_JSON, "");
            if (cached != null && !cached.isEmpty()) {
                List<Rule> parsed = parseRules(cached);
                if (!parsed.isEmpty()) {
                    remoteRules = parsed;
                }
            }
        }
        long now = System.currentTimeMillis();
        long lastOk = prefs.getLong(KEY_LAST_OK_MS, 0L);
        long lastTry = prefs.getLong(KEY_LAST_TRY_MS, 0L);
        boolean okFresh = (now - lastOk) < REFRESH_MS && lastOk > 0L && now >= lastOk;
        boolean tryRecent = (now - lastTry) < RETRY_MS && lastTry > 0L && now >= lastTry;
        if (okFresh || tryRecent) return;
        if (!FETCHING.compareAndSet(false, true)) return;

        Thread t = new Thread(() -> fetchRemote(app, onUpdated), "tvhome-rights");
        t.setDaemon(true);
        t.start();
    }

    /** Resolve the Indonesian broadcast hint for a league name using remote JSON first, then built-in defaults. */
    static String resolve(String league) {
        String l = league == null ? "" : league.trim().toLowerCase(Locale.ROOT);
        if (l.isEmpty()) return "";
        String today = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());

        List<Rule> rules = remoteRules;
        if (!rules.isEmpty()) {
            for (Rule r : rules) {
                if (r.matches(l)) {
                    String out = r.resolveLabel(today);
                    return out == null ? "" : out;
                }
            }
        }
        return defaultFor(l, today);
    }

    private static void fetchRemote(Context app, Runnable onUpdated) {
        HttpURLConnection conn = null;
        try {
            SharedPreferences prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            long now = System.currentTimeMillis();
            prefs.edit().putLong(KEY_LAST_TRY_MS, now).apply();

            String etag = prefs.getString(KEY_ETAG, "");
            URL url = new URL(DEFAULT_URL);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setUseCaches(false);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", "CleanYourTV-Launcher/3.8");
            if (etag != null && !etag.isEmpty() && !remoteRules.isEmpty()) {
                conn.setRequestProperty("If-None-Match", etag);
            }

            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_NOT_MODIFIED) {
                prefs.edit().putLong(KEY_LAST_OK_MS, now).apply();
                return;
            }
            if (code != HttpURLConnection.HTTP_OK) return;

            String body = readBoundedUtf8(conn.getInputStream());
            if (body == null || body.isEmpty()) return;

            List<Rule> parsed = parseRules(body);
            if (parsed.isEmpty()) return;

            String oldJson = prefs.getString(KEY_JSON, "");
            String newEtag = conn.getHeaderField("ETag");
            remoteRules = parsed;
            SharedPreferences.Editor ed = prefs.edit()
                    .putString(KEY_JSON, body)
                    .putLong(KEY_LAST_OK_MS, now);
            if (newEtag != null && !newEtag.isEmpty()) {
                ed.putString(KEY_ETAG, newEtag);
            }
            ed.apply();

            if (onUpdated != null && !body.equals(oldJson)) {
                onUpdated.run();
            }
        } catch (Throwable ignored) {
            // Stay safely on cached/built-in rules when offline or blocked.
        } finally {
            if (conn != null) {
                try { conn.disconnect(); } catch (Throwable ignored) {}
            }
            FETCHING.set(false);
        }
    }

    private static String readBoundedUtf8(InputStream in) throws Exception {
        if (in == null) return null;
        try (InputStream is = in; ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[2048];
            int total = 0;
            int n;
            while ((n = is.read(buf)) != -1) {
                total += n;
                if (total > MAX_BODY_BYTES) return null;
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    static List<Rule> parseRules(String json) {
        try {
            JSONObject root = new JSONObject(json);
            JSONArray arr = root.optJSONArray("rules");
            if (arr == null || arr.length() == 0) return Collections.emptyList();
            List<Rule> out = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject obj = arr.optJSONObject(i);
                if (obj == null) continue;
                String[] match = toLowerArray(obj.optJSONArray("match"));
                String[] exact = toLowerArray(obj.optJSONArray("exact"));
                String label = obj.optString("label", "").trim();
                if ((match.length == 0 && exact.length == 0) || label.isEmpty() || label.length() > 80) continue;
                String[] notMatch = toLowerArray(obj.optJSONArray("notMatch"));
                String validUntil = obj.optString("validUntil", "").trim();
                String afterLabel = obj.optString("afterLabel", "").trim();
                if (afterLabel.length() > 80) afterLabel = "";
                out.add(new Rule(match, exact, notMatch, label, validUntil, afterLabel));
            }
            return out.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(out);
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    private static String[] toLowerArray(JSONArray arr) {
        if (arr == null || arr.length() == 0) return new String[0];
        List<String> list = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            String s = arr.optString(i, "").trim().toLowerCase(Locale.ROOT);
            if (!s.isEmpty() && s.length() <= 48) list.add(s);
        }
        return list.toArray(new String[0]);
    }

    /** Verified built-in 2026–2027 Indonesian TV & streaming fallback rules. */
    private static String defaultFor(String l, String todayIso) {
        if (l.contains("timnas") || l.contains("aff") || l.contains("asean") || l.contains("wcq")) {
            return "Tonton di RCTI / GTV / Vision+";
        }
        if (l.contains("i.league cup") || l.contains("i-league cup")
                || l.contains("ileague cup") || l.contains("piala liga indonesia")) {
            return "Tonton di YouTube Liga1Match";
        }
        if (!l.contains("thai") && !l.contains("inggris") && !l.contains("england")
                && !l.contains("scotland") && !l.contains("skotlandia")
                && (l.contains("pegadaian") || l.contains("liga 2 indonesia") || "liga 2".equals(l)
                || (l.contains("indonesia") && (l.contains("liga 2") || l.contains("championship"))))) {
            return "Tonton di Indosiar / Vidio / Sin Po TV";
        }
        if (!l.contains("thai") && !l.contains("malaysia") && !l.contains("vietnam")
                && !l.contains("singap") && !l.contains("iran") && !l.contains("iraq")
                && (l.contains("bri super") || l.contains("liga 1 indonesia") || "liga 1".equals(l)
                || "super league".equals(l)
                || (l.contains("indonesia") && (l.contains("liga 1") || l.contains("super league"))))) {
            return "Tonton di Indosiar / Vidio";
        }
        if (l.contains("premier")) return "Tonton di SCTV / Moji / Vidio";
        if (l.contains("fa cup") || l.contains("carabao") || l.contains("efl")) return "Tonton di Vidio";
        if (l.contains("afc")) return "Tonton di RCTI / GTV / Vision+";
        if (l.contains("champions") || l.contains("europa") || l.contains("conference")) {
            return "Tonton di SCTV / Vidio / beIN";
        }
        if (l.contains("bundesliga")) return "Tonton di RCTI / iNews / Vision+";
        if (l.contains("la liga")) return "Tonton di beIN / Vidio / Vision+";
        if (l.contains("serie a")) return "Tonton di ANTV / Vidio";
        if (l.contains("eredivisie")) return "Tonton di KompasTV / Vidio";
        if (l.contains("ligue 1")) return "Tonton di Vidio";
        if (l.contains("saudi")) return "Tonton di SPOTV / Vidio / Vision+";
        if (l.contains("mls")) return "Tonton di Apple TV";
        if (l.contains("nba")) return "Tonton di Disney+ / ESPN / Prime Video";
        if (l.contains("proliga") || l.contains("voli") || l.contains("volley")) return "Tonton di Moji / Vidio";
        if (l.contains("bwf") || l.contains("badminton")) return "Tonton di Vidio / RCTI / Vision+";
        if (l.contains("motogp")) {
            return todayIso.compareTo("2026-12-31") > 0
                    ? "Tonton di SPOTV / Vidio / Vision+"
                    : "Tonton di Trans7 / SPOTV / Vidio / Vision+";
        }
        if (l.contains("formula 1") || l.equals("f1")) return "Tonton di beIN / Vidio / Vision+";
        return "";
    }
}
