package com.gathin.tvhome;

import android.util.LruCache;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lightweight, zero-disk-cache Apple Music animated artwork (Canvas) resolver.
 * Ported from m8tec/apple-music-animated-artworks:
 *   1. Public iTunes Search API -> storefront + albumId
 *   2. Public Apple Music web JS bundle -> short-lived in-RAM Bearer JWT
 *   3. AMP catalog API (?extend=editorialVideo) -> master .m3u8
 *   4. Pick lightest SDR H.264 (avc1) 360-486px variant -> direct contiguous -.mp4 loop URL
 *
 * Nothing is written to disk; only tiny URL strings live in an in-memory LruCache.
 */
final class AnimatedArtworkFetcher {
    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    private static final Pattern ALBUM_URL_RX = Pattern.compile(
            "music\\.apple\\.com/(?:([a-z]{2})/)?album/(?:[^/]+/)?(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern JS_ASSET_RX = Pattern.compile(
            "(/assets/[^\"]+\\.js)", Pattern.CASE_INSENSITIVE);
    private static final Pattern JWT_RX = Pattern.compile(
            "[\"'](eyJ[A-Za-z0-9\\-_=]+\\.[A-Za-z0-9\\-_=]+\\.[A-Za-z0-9\\-_=]+)[\"']");
    private static final Pattern RES_RX = Pattern.compile("RESOLUTION=(\\d+)x(\\d+)");
    private static final Pattern BW_RX = Pattern.compile("AVERAGE-BANDWIDTH=(\\d+)|BANDWIDTH=(\\d+)");
    private static final Pattern MAP_URI_RX = Pattern.compile("#EXT-X-MAP:URI=\"([^\"]+)\"");
    private static final Pattern NOISE_RX = Pattern.compile(
            "\\s*[\\(\\[](?:official\\s*(?:music\\s*)?video|official\\s*audio|lyric\\s*video|lyrics?|mv|hd|4k|remastered[^\\)\\]]*|feat\\.?[^\\)\\]]*|ft\\.?[^\\)\\]]*|live[^\\)\\]]*|audio)[\\)\\]]",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern FEAT_TAIL_RX = Pattern.compile(
            "\\s+(?:feat\\.?|ft\\.?|featuring)\\s+.*$", Pattern.CASE_INSENSITIVE);

    // RAM-only cache: maps track key -> direct MP4/M3U8 URL (or "" when none available).
    private static final LruCache<String, String> URL_CACHE = new LruCache<>(24);

    // RAM-only cached public Apple Music web JWT (refreshed automatically on expiry or 401/403).
    private static final Object TOKEN_LOCK = new Object();
    private static String cachedToken;
    private static long tokenExpiresAtMs;

    private AnimatedArtworkFetcher() {}

    static String key(String title, String artist, String album) {
        String t = title == null ? "" : title.trim().toLowerCase(Locale.ROOT);
        String a = artist == null ? "" : artist.trim().toLowerCase(Locale.ROOT);
        String al = album == null ? "" : album.trim().toLowerCase(Locale.ROOT);
        return t + "|" + a + "|" + al;
    }

    /** Returns null if not yet fetched, "" if known unavailable, or direct playable URL. */
    static String getCached(String title, String artist, String album) {
        String k = key(title, artist, album);
        return k.equals("||") ? "" : URL_CACHE.get(k);
    }

    /** Resolves a lightweight SDR H.264 animated cover URL online (returns "" if unavailable). */
    static String fetchBlocking(String rawTitle, String rawArtist, String rawAlbum) {
        String k = key(rawTitle, rawArtist, rawAlbum);
        if (k.equals("||")) return "";
        String cached = URL_CACHE.get(k);
        if (cached != null) return cached;

        String title = cleanQuery(rawTitle);
        String artist = cleanArtist(rawArtist);
        String album = cleanQuery(rawAlbum);
        if (title.isEmpty() && album.isEmpty()) {
            URL_CACHE.put(k, "");
            return "";
        }

        try {
            java.util.List<String[]> targets = findAlbumTargets(artist, album, title);
            if (targets.isEmpty()) {
                URL_CACHE.put(k, "");
                return "";
            }
            for (String[] target : targets) {
                String masterM3u8 = fetchEditorialVideoUrl(target[0], target[1], target[2]);
                if (masterM3u8 != null && !masterM3u8.isEmpty()) {
                    String playable = resolveLightweightStream(masterM3u8);
                    String out = (playable != null && !playable.isEmpty()) ? playable : masterM3u8;
                    URL_CACHE.put(k, out);
                    return out;
                }
            }
            URL_CACHE.put(k, "");
            return "";
        } catch (Throwable ignored) {
            URL_CACHE.put(k, "");
            return "";
        }
    }

    /** Returns up to 4 unique best-matching (storefront, albumId, albumUrl) candidates sorted by score. */
    private static java.util.List<String[]> findAlbumTargets(String artist, String album, String title) {
        java.util.List<String[]> out = new java.util.ArrayList<>();
        Set<String> seenIds = new LinkedHashSet<>();
        String[] queries = new String[]{
                (artist + " " + album + " " + title).trim(),
                (artist + " " + title).trim(),
                (artist + " " + album).trim()
        };
        Set<String> tried = new LinkedHashSet<>();
        String aLow = artist.toLowerCase(Locale.ROOT);
        String alLow = album.toLowerCase(Locale.ROOT);
        String tLow = title.toLowerCase(Locale.ROOT);
        java.util.List<Object[]> scored = new java.util.ArrayList<>();

        for (String q : queries) {
            if (q.isEmpty() || !tried.add(q)) continue;
            try {
                String url = "https://itunes.apple.com/search?term=" + enc(q)
                        + "&entity=song&limit=8&explicit=Yes";
                HttpRes res = httpGet(url, null, null);
                if (res.code != 200 || res.body == null) continue;
                JSONArray results = new JSONObject(res.body).optJSONArray("results");
                if (results == null || results.length() == 0) continue;

                for (int i = 0; i < Math.min(results.length(), 8); i++) {
                    JSONObject h = results.optJSONObject(i);
                    if (h == null) continue;
                    String cvu = h.optString("collectionViewUrl", "");
                    if (cvu.isEmpty()) continue;
                    Matcher m = ALBUM_URL_RX.matcher(cvu);
                    if (!m.find()) continue;
                    String aid = m.group(2);
                    if (!seenIds.add(aid)) continue;

                    double sc = scoreHit(h, aLow, alLow, tLow, i);
                    // Skip hits where the artist clearly mismatches (e.g. NIKI -> Phil Collins / Tarzan!)
                    if (!aLow.isEmpty() && sc < 15) continue;

                    String sf = m.group(1) != null && !m.group(1).isEmpty() ? m.group(1).toLowerCase(Locale.ROOT) : "us";
                    int qMark = cvu.indexOf('?');
                    String cleanUrl = qMark > 0 ? cvu.substring(0, qMark) : cvu;
                    scored.add(new Object[]{sc, new String[]{sf, aid, cleanUrl}});
                }
                if (scored.size() >= 4) break;
            } catch (Throwable ignored) {
            }
        }
        java.util.Collections.sort(scored, (x, y) -> Double.compare((Double) y[0], (Double) x[0]));
        for (int i = 0; i < Math.min(4, scored.size()); i++) {
            out.add((String[]) scored.get(i)[1]);
        }
        return out;
    }

    private static double scoreHit(JSONObject h, String aLow, String alLow, String tLow, int rank) {
        String ha = h.optString("artistName", "").toLowerCase(Locale.ROOT);
        String hal = h.optString("collectionName", "").toLowerCase(Locale.ROOT);
        String ht = h.optString("trackName", "").toLowerCase(Locale.ROOT);
        double score = 0;
        if (!tLow.isEmpty()) {
            if (ht.equals(tLow)) score += 50;
            else if (ht.contains(tLow) || tLow.contains(ht)) score += 26;
            else score -= 20;
        }
        if (!aLow.isEmpty()) {
            if (ha.equals(aLow)) score += 60;
            else if (ha.contains(aLow) || aLow.contains(ha)) score += 42;
            else score -= 65; // strongly penalize wrong artist covers!
        }
        if (!alLow.isEmpty()) {
            if (hal.equals(alLow)) score += 35;
            else if (hal.contains(alLow) || alLow.contains(hal)) score += 18;
        }
        // Slightly prefer full albums over singles because Apple attaches editorialVideo to albums more often
        if (!hal.contains("- single") && !hal.contains(" - ep")) score += 8;
        if (ht.contains("karaoke") || ht.contains("tribute")) score -= 45;
        score -= rank * 0.5;
        return score;
    }

    private static String getBearerToken(String albumUrl, boolean forceRefresh) {
        synchronized (TOKEN_LOCK) {
            long now = System.currentTimeMillis();
            if (!forceRefresh && cachedToken != null && now < tokenExpiresAtMs) {
                return cachedToken;
            }
            try {
                HttpRes page = httpGet(albumUrl, null, null);
                if (page.code != 200 || page.body == null) return null;
                Matcher jm = JS_ASSET_RX.matcher(page.body);
                Set<String> jsPaths = new LinkedHashSet<>();
                while (jm.find() && jsPaths.size() < 6) {
                    String p = jm.group(1);
                    if (p != null && (p.contains("index") || p.contains("web-client") || p.contains("apple-music"))) {
                        jsPaths.add(p);
                    }
                }
                for (String jp : jsPaths) {
                    HttpRes js = httpGet("https://music.apple.com" + jp, null, null);
                    if (js.code != 200 || js.body == null) continue;
                    Matcher tm = JWT_RX.matcher(js.body);
                    if (tm.find()) {
                        cachedToken = tm.group(1);
                        tokenExpiresAtMs = now + 6L * 3600_000L; // 6 hours in RAM only
                        return cachedToken;
                    }
                }
            } catch (Throwable ignored) {
            }
            return null;
        }
    }

    private static String fetchEditorialVideoUrl(String sf, String albumId, String albumUrl) {
        for (int attempt = 0; attempt < 2; attempt++) {
            String token = getBearerToken(albumUrl, attempt == 1);
            if (token == null || token.isEmpty()) return null;
            try {
                String api = "https://amp-api.music.apple.com/v1/catalog/" + sf
                        + "/albums/" + albumId + "?extend=editorialVideo&platform=web";
                HttpRes res = httpGet(api, "Bearer " + token, "https://music.apple.com");
                if (res.code == 401 || res.code == 403) continue; // token rotated, refresh once
                if (res.code != 200 || res.body == null) return null;

                JSONArray data = new JSONObject(res.body).optJSONArray("data");
                if (data == null || data.length() == 0) return null;
                JSONObject attrs = data.getJSONObject(0).optJSONObject("attributes");
                if (attrs == null) return null;
                JSONObject ev = attrs.optJSONObject("editorialVideo");
                if (ev == null) return null;

                String sq = extractVideoField(ev, "motionDetailSquare");
                if (sq == null) sq = extractVideoField(ev, "motionSquareVideo1x1");
                if (sq == null) sq = extractVideoField(ev, "motionDetailTall");
                if (sq == null) sq = extractVideoField(ev, "motionTallVideo3x4");
                return sq;
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    private static String extractVideoField(JSONObject ev, String key) {
        JSONObject obj = ev.optJSONObject(key);
        if (obj == null) return null;
        String v = obj.optString("video", "").trim();
        return v.startsWith("http") ? v : null;
    }

    /**
     * Parses Apple's master .m3u8 and selects the cleanest lightweight SDR H.264 (avc1) stream
     * closest to ~408px (crisp for a 172dp/344px album cover while keeping STB RAM/GPU low).
     * Then extracts the direct contiguous fMP4 (#EXT-X-MAP) URL so Android MediaPlayer loops
     * smoothly with zero HLS quirks and zero disk cache.
     */
    private static String resolveLightweightStream(String masterUrl) {
        try {
            HttpRes master = httpGet(masterUrl, null, null);
            if (master.code != 200 || master.body == null) return masterUrl;

            String[] lines = master.body.split("\r?\n");
            String bestAvcUrl = null;
            int bestAvcScore = Integer.MAX_VALUE;
            String fallbackUrl = null;

            for (int i = 0; i < lines.length; i++) {
                String ln = lines[i].trim();
                if (!ln.startsWith("#EXT-X-STREAM-INF:")) continue;
                String nextUrl = null;
                for (int j = i + 1; j < lines.length; j++) {
                    String cand = lines[j].trim();
                    if (!cand.isEmpty() && !cand.startsWith("#")) {
                        nextUrl = resolveRelative(masterUrl, cand);
                        break;
                    }
                }
                if (nextUrl == null) continue;
                if (fallbackUrl == null) fallbackUrl = nextUrl;

                boolean isAvc = ln.contains("avc1");
                boolean isSdr = !ln.contains("VIDEO-RANGE=PQ") && !ln.contains("VIDEO-RANGE=HLG");
                if (!isAvc || !isSdr) continue;

                int w = 0, h = 0;
                Matcher rm = RES_RX.matcher(ln);
                if (rm.find()) {
                    w = parseIntSafe(rm.group(1));
                    h = parseIntSafe(rm.group(2));
                }
                int maxDim = Math.max(w, h);
                int bw = 0;
                Matcher bm = BW_RX.matcher(ln);
                if (bm.find()) {
                    bw = parseIntSafe(bm.group(1) != null ? bm.group(1) : bm.group(2));
                }
                // Prefer crisp SDR H.264 (avc1) up to 768x768 (HG680FJ HW decoder limit-safe), faithful Apple loop
                int penalty = maxDim <= 0 ? 5000 : Math.abs(maxDim - 486);
                if (maxDim > 960) penalty += 2500;
                if (maxDim > 0 && maxDim < 300) penalty += 500;
                int score = penalty * 10 + (bw > 0 ? Math.min(999, bw / 10000) : 0);
                if (score < bestAvcScore) {
                    bestAvcScore = score;
                    bestAvcUrl = nextUrl;
                }
            }

            String chosenVariant = bestAvcUrl != null ? bestAvcUrl : fallbackUrl;
            if (chosenVariant == null) return masterUrl;

            // Check child playlist for contiguous fMP4 (#EXT-X-MAP:URI="...-.mp4")
            HttpRes child = httpGet(chosenVariant, null, null);
            if (child.code == 200 && child.body != null) {
                Matcher mm = MAP_URI_RX.matcher(child.body);
                if (mm.find()) {
                    String mapUri = mm.group(1);
                    if (mapUri != null && !mapUri.isEmpty()) {
                        return resolveRelative(chosenVariant, mapUri);
                    }
                }
            }
            return chosenVariant;
        } catch (Throwable ignored) {
            return masterUrl;
        }
    }

    private static String resolveRelative(String baseUrl, String rel) {
        if (rel.startsWith("http://") || rel.startsWith("https://")) return rel;
        try {
            return new URL(new URL(baseUrl), rel).toString();
        } catch (Throwable ignored) {
            return rel;
        }
    }

    private static String cleanQuery(String s) {
        if (s == null) return "";
        String c = NOISE_RX.matcher(s).replaceAll("");
        c = FEAT_TAIL_RX.matcher(c).replaceAll("");
        int sep = c.indexOf(" - Remaster");
        if (sep > 0) c = c.substring(0, sep);
        return c.replaceAll("\\s+", " ").trim();
    }

    private static String cleanArtist(String s) {
        if (s == null) return "";
        String c = s.trim();
        int comma = c.indexOf(',');
        if (comma > 1) c = c.substring(0, comma).trim();
        if (c.endsWith(" - Topic")) c = c.substring(0, c.length() - 8).trim();
        if (c.endsWith("VEVO")) c = c.substring(0, c.length() - 4).trim();
        return cleanQuery(c);
    }

    private static int parseIntSafe(String s) {
        try {
            return Integer.parseInt(s);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s, "UTF-8");
    }

    private static final class HttpRes {
        final int code;
        final String body;
        HttpRes(int code, String body) {
            this.code = code;
            this.body = body;
        }
    }

    private static HttpRes httpGet(String urlStr, String authHeader, String originHeader) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(6000);
        conn.setReadTimeout(7000);
        conn.setRequestProperty("User-Agent", UA);
        conn.setRequestProperty("Accept", "*/*");
        conn.setRequestProperty("Accept-Language", "en-US,en;q=0.9");
        if (authHeader != null) conn.setRequestProperty("Authorization", authHeader);
        if (originHeader != null) conn.setRequestProperty("Origin", originHeader);
        try {
            int code = conn.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) return new HttpRes(code, null);
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                char[] buf = new char[4096];
                int n;
                while ((n = br.read(buf)) >= 0) sb.append(buf, 0, n);
            }
            return new HttpRes(code, sb.toString());
        } finally {
            conn.disconnect();
        }
    }
}
