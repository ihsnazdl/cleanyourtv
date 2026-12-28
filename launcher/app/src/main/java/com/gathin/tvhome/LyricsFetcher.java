package com.gathin.tvhome;

import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.util.Base64;
import android.util.LruCache;
import android.util.Xml;

import org.json.JSONArray;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.StringReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fetches word-by-word & time-synced lyrics with lrc.red (TTML Word/Line) as primary source
 * and LRCLIB (lyricsfile word-sync + LRC + plain) as automatic fallback.
 */
final class LyricsFetcher {
    private static final String UA = "CleanYourTV/2.5 (https://github.com/Gathin23/cleanyourtv)";
    private static final Pattern LRC_TIME = Pattern.compile("\\[(\\d{1,2}):(\\d{2})(?:\\.(\\d{1,3}))?]");
    private static final Pattern NOISE = Pattern.compile(
            "\\s*[\\(\\[](?:official\\s*(?:music\\s*)?video|official\\s*audio|lyric\\s*video|lyrics?|mv|hd|4k|remastered[^\\)\\]]*|feat\\.?[^\\)\\]]*|ft\\.?[^\\)\\]]*|live[^\\)\\]]*|audio)[\\)\\]]",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern FEAT_TAIL = Pattern.compile(
            "\\s+(?:feat\\.?|ft\\.?|featuring)\\s+.*$", Pattern.CASE_INSENSITIVE);

    static final class WordSpan {
        final int startChar;
        final int endChar;
        final long startMs;
        final long endMs;

        WordSpan(int startChar, int endChar, long startMs, long endMs) {
            this.startChar = startChar;
            this.endChar = endChar;
            this.startMs = startMs;
            this.endMs = endMs;
        }
    }

    static final class Line implements Comparable<Line> {
        final long timeMs;
        long endMs;
        final String text;
        final List<WordSpan> words;
        final boolean trueWordTiming;
        final boolean oppositeTurn;   // true = duet singer 2 (right-aligned, from ttm:agent)
        final boolean isBackground;   // true = backing / harmony vocal (Suara 2, from ttm:role="x-bg")

        Line(long timeMs, long endMs, String text, List<WordSpan> words, boolean trueWordTiming) {
            this(timeMs, endMs, text, words, trueWordTiming, false, false);
        }

        Line(long timeMs, long endMs, String text, List<WordSpan> words, boolean trueWordTiming,
             boolean oppositeTurn, boolean isBackground) {
            this.timeMs = timeMs;
            this.endMs = endMs;
            this.text = text;
            this.words = words == null ? Collections.emptyList() : words;
            this.trueWordTiming = trueWordTiming;
            this.oppositeTurn = oppositeTurn;
            this.isBackground = isBackground;
        }

        @Override
        public int compareTo(Line o) {
            int c = Long.compare(this.timeMs, o.timeMs);
            if (c != 0) return c;
            // Lead line always sorts before simultaneous backing vocal
            return Boolean.compare(this.isBackground, o.isBackground);
        }
    }

    static final class Result {
        final String key;
        final String source;       // "BETTERLYRICS", "BINILYRICS", "LRC.RED", or "LRCLIB"
        final boolean synced;
        final boolean wordSynced;  // true if genuine word/syllable timestamps exist
        final boolean instrumental;
        final List<Line> lines;
        final String songwriters;  // optional credits from TTML <songwriter> or LRC [au:]

        Result(String key, String source, boolean synced, boolean wordSynced, boolean instrumental, List<Line> lines) {
            this(key, source, synced, wordSynced, instrumental, lines, "");
        }

        Result(String key, String source, boolean synced, boolean wordSynced, boolean instrumental,
               List<Line> lines, String songwriters) {
            this.key = key;
            this.source = source;
            this.synced = synced;
            this.wordSynced = wordSynced;
            this.instrumental = instrumental;
            this.lines = lines;
            this.songwriters = songwriters == null ? "" : songwriters.trim();
        }

        boolean isEmpty() {
            return !instrumental && (lines == null || lines.isEmpty());
        }

        int activeIndexAt(long positionMs) {
            if (!synced || lines == null || lines.isEmpty()) return -1;
            long target = positionMs + 140L;
            int lo = 0, hi = lines.size() - 1, ans = -1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                if (lines.get(mid).timeMs <= target) {
                    ans = mid;
                    lo = mid + 1;
                } else {
                    hi = mid - 1;
                }
            }
            return ans;
        }

        /**
         * Returns the active LEAD line index (skipping ttm:role="x-bg" backing vocals).
         * Prevents Suara 2 from hijacking lead vocal focus, blur depth, or scroll position
         * when Suara 1 and Suara 2 sing simultaneously.
         */
        int activeLeadIndexAt(long positionMs) {
            if (!synced || lines == null || lines.isEmpty()) return -1;
            long target = positionMs + 140L;
            int ans = -1;
            for (int i = 0; i < lines.size(); i++) {
                Line ln = lines.get(i);
                if (ln.isBackground) continue;
                if (ln.timeMs <= target) {
                    ans = i;
                } else {
                    break;
                }
            }
            return ans;
        }

        /** Returns the next LEAD line index strictly after leadIdx (or -1). */
        int nextLeadIndexAfter(int leadIdx) {
            if (lines == null) return -1;
            for (int i = Math.max(0, leadIdx + 1); i < lines.size(); i++) {
                if (!lines.get(i).isBackground) return i;
            }
            return -1;
        }

        Line activeLineAt(long positionMs) {
            if (lines == null || lines.isEmpty()) return null;
            if (!synced) return lines.get(0);
            int idx = activeIndexAt(positionMs);
            if (idx < 0) return lines.get(0);
            return lines.get(idx);
        }
    }

    private static final LruCache<String, Result> CACHE = new LruCache<>(24);

    static String trackKey(String title, String artist) {
        String t = title == null ? "" : title.trim().toLowerCase(Locale.ROOT);
        String a = artist == null ? "" : artist.trim().toLowerCase(Locale.ROOT);
        return t + "|" + a;
    }

    static String normalizeSource(String preferredSource) {
        if (preferredSource == null) return "AUTO";
        String s = preferredSource.trim().toUpperCase(Locale.ROOT);
        if ("BETTERLYRICS".equals(s) || "BINILYRICS".equals(s) || "LYRICSPLUS".equals(s)
                || "UNISON".equals(s) || "LRC.RED".equals(s) || "NETEASE".equals(s)
                || "LRCLIB".equals(s) || "QQ".equals(s) || "KUGOU".equals(s) || "LYRICS.OVH".equals(s)) {
            return s;
        }
        return "AUTO";
    }

    private static String cacheKey(String trackKey, String preferredSource) {
        String pref = normalizeSource(preferredSource);
        return "AUTO".equals(pref) ? trackKey : (trackKey + "::" + pref);
    }

    static Result getCached(String title, String artist) {
        return getCached(title, artist, "AUTO");
    }

    static Result getCached(String title, String artist, String preferredSource) {
        String k = trackKey(title, artist);
        return k.equals("|") ? null : CACHE.get(cacheKey(k, preferredSource));
    }

    /**
     * Builds a word-by-word karaoke SpannableString for the currently active line.
     * Words/syllables already reached light up in litColor; upcoming words stay in unlitColor.
     */
    static CharSequence buildKaraokeSpan(Line line, long posMs, int litColor, int unlitColor) {
        if (line == null || line.text == null || line.text.isEmpty()) return "";
        // Faithful display: only highlight word-by-word when provider supplied genuine word timestamps
        if (!line.trueWordTiming || line.words.isEmpty()) return line.text;
        SpannableString ss = new SpannableString(line.text);
        int len = line.text.length();
        // Default whole line to unlitColor
        ss.setSpan(new ForegroundColorSpan(unlitColor), 0, len, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        long now = posMs + 120L;
        int litUpTo = 0;
        for (WordSpan ws : line.words) {
            if (now >= ws.startMs) {
                litUpTo = Math.max(litUpTo, Math.min(len, ws.endChar));
            } else {
                break;
            }
        }
        if (litUpTo > 0) {
            ss.setSpan(new ForegroundColorSpan(litColor), 0, litUpTo, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return ss;
    }

    static Result fetchBlocking(String rawTitle, String rawArtist, long durationMs) {
        return fetchBlocking(rawTitle, rawArtist, "", durationMs);
    }

    static Result fetchBlocking(String rawTitle, String rawArtist, String rawAlbum, long durationMs) {
        return fetchBlocking(rawTitle, rawArtist, rawAlbum, durationMs, "AUTO");
    }

    static Result fetchBlocking(String rawTitle, String rawArtist, String rawAlbum, long durationMs,
                                String preferredSource) {
        String key = trackKey(rawTitle, rawArtist);
        if (key.equals("|")) return null;
        String pref = normalizeSource(preferredSource);
        String cKey = cacheKey(key, pref);
        Result cached = CACHE.get(cKey);
        if (cached != null) return cached;

        String title = rawTitle == null ? "" : rawTitle.trim();
        String artist = rawArtist == null ? "" : rawArtist.trim();
        String album = rawAlbum == null ? "" : rawAlbum.trim();
        int durSec = durationMs > 5_000L ? (int) Math.round(durationMs / 1000.0) : 0;

        String splitArtist = artist;
        String splitTitle = title;
        int dash = title.indexOf(" - ");
        if (dash > 1 && dash + 3 < title.length()) {
            splitArtist = title.substring(0, dash).trim();
            splitTitle = title.substring(dash + 3).trim();
        }

        String cleanTitle = cleanQuery(title);
        String cleanArtist = cleanArtist(artist);
        String cleanSplitTitle = cleanQuery(splitTitle);
        String cleanSplitArtist = cleanArtist(splitArtist);
        String cleanAlbum = cleanQuery(album);

        // Explicit manual provider mode: query ONLY the chosen provider so selection is honest & predictable.
        if (!"AUTO".equals(pref)) {
            Result picked = null;
            if ("BETTERLYRICS".equals(pref)) {
                picked = fetchFromBetterLyrics(key, cleanTitle, cleanArtist, cleanAlbum, durSec);
            } else if ("BINILYRICS".equals(pref)) {
                picked = fetchFromBiniLyrics(key, cleanTitle, cleanArtist, cleanSplitTitle, cleanSplitArtist, durSec);
            } else if ("LYRICSPLUS".equals(pref)) {
                picked = fetchFromLyricsPlus(key, cleanTitle, cleanArtist, cleanAlbum, durSec);
            } else if ("UNISON".equals(pref)) {
                picked = fetchFromUnison(key, cleanTitle, cleanArtist);
            } else if ("LRC.RED".equals(pref)) {
                picked = fetchFromLrcRed(key, cleanTitle, cleanArtist, cleanSplitTitle, cleanSplitArtist, durSec);
            } else if ("NETEASE".equals(pref)) {
                picked = fetchFromNetEase(key, cleanTitle, cleanArtist, cleanSplitTitle, cleanSplitArtist, durSec);
            } else if ("LRCLIB".equals(pref)) {
                picked = fetchFromLrclib(key, cleanTitle, cleanArtist, cleanSplitTitle, cleanSplitArtist, durSec);
            } else if ("QQ".equals(pref)) {
                picked = fetchFromQq(key, cleanTitle, cleanArtist, cleanSplitTitle, cleanSplitArtist, durSec);
            } else if ("KUGOU".equals(pref)) {
                picked = fetchFromKuGou(key, cleanTitle, cleanArtist, cleanSplitTitle, cleanSplitArtist, durSec);
            } else if ("LYRICS.OVH".equals(pref)) {
                picked = fetchFromLyricsOvh(key, cleanTitle, cleanArtist, cleanSplitTitle, cleanSplitArtist);
            }
            if (picked == null) {
                picked = new Result(key, pref, false, false, false, Collections.emptyList(), "");
            }
            CACHE.put(cKey, picked);
            return picked;
        }

        // 1. BetterLyrics (lyrics-api.boidu.dev — Apple Music Word/Syllable TTML)
        Result better = fetchFromBetterLyrics(key, cleanTitle, cleanArtist, cleanAlbum, durSec);
        if (better != null && !better.isEmpty() && better.wordSynced) {
            CACHE.put(cKey, better);
            return better;
        }

        // 2. BiniLyrics (lyrics-api.binimum.org — ISRC -> Word TTML)
        Result bini = fetchFromBiniLyrics(key, cleanTitle, cleanArtist, cleanSplitTitle, cleanSplitArtist, durSec);
        if (bini != null && !bini.isEmpty() && bini.wordSynced) {
            CACHE.put(cKey, bini);
            return bini;
        }

        // 3. LyricsPlus (lyricsplus.binimum.org — Word-by-word JSON + songWriters + duet/bg)
        Result lyricsPlus = fetchFromLyricsPlus(key, cleanTitle, cleanArtist, cleanAlbum, durSec);
        if (lyricsPlus != null && !lyricsPlus.isEmpty() && lyricsPlus.wordSynced) {
            CACHE.put(cKey, lyricsPlus);
            return lyricsPlus;
        }

        // 4. Unison (unison.betterlyrics.org — crowdsourced Word TTML + curator attribution)
        Result unison = fetchFromUnison(key, cleanTitle, cleanArtist);
        if (unison != null && !unison.isEmpty() && unison.wordSynced) {
            CACHE.put(cKey, unison);
            return unison;
        }

        // 5. lrc.red (search.json + /s/{isrc}.ttml)
        Result lrcRed = fetchFromLrcRed(key, cleanTitle, cleanArtist, cleanSplitTitle, cleanSplitArtist, durSec);
        if (lrcRed != null && !lrcRed.isEmpty() && lrcRed.wordSynced) {
            CACHE.put(cKey, lrcRed);
            return lrcRed;
        }

        // 4. NetEase Cloud Music (true word-by-word YRC + synced LRC + credits!)
        Result netease = fetchFromNetEase(key, cleanTitle, cleanArtist, cleanSplitTitle, cleanSplitArtist, durSec);
        if (netease != null && !netease.isEmpty() && netease.wordSynced) {
            CACHE.put(cKey, netease);
            return netease;
        }

        // 5. LRCLIB (word-sync lyricsfile + synced LRC + plain)
        Result lrclib = fetchFromLrclib(key, cleanTitle, cleanArtist, cleanSplitTitle, cleanSplitArtist, durSec);
        if (lrclib != null && !lrclib.isEmpty() && lrclib.wordSynced) {
            CACHE.put(cKey, lrclib);
            return lrclib;
        }

        // Pick best line-synced hit before querying additional LRC providers
        Result best = null;
        for (Result r : new Result[]{better, bini, lyricsPlus, unison, lrcRed, netease, lrclib}) {
            if (r != null && !r.isEmpty() && r.synced) { best = r; break; }
        }

        // 6. QQ Music (synced LRC)
        Result qq = null;
        if (best == null) {
            qq = fetchFromQq(key, cleanTitle, cleanArtist, cleanSplitTitle, cleanSplitArtist, durSec);
            if (qq != null && !qq.isEmpty() && qq.synced) best = qq;
        }

        // 7. KuGou (synced LRC HTTPS)
        Result kugou = null;
        if (best == null) {
            kugou = fetchFromKuGou(key, cleanTitle, cleanArtist, cleanSplitTitle, cleanSplitArtist, durSec);
            if (kugou != null && !kugou.isEmpty() && kugou.synced) best = kugou;
        }

        // 8. Lyrics.ovh (plain text fallback)
        Result ovh = null;
        if (best == null) {
            for (Result r : new Result[]{better, bini, lyricsPlus, unison, lrcRed, netease, lrclib, qq, kugou}) {
                if (r != null && !r.isEmpty()) { best = r; break; }
            }
        }
        if (best == null) {
            ovh = fetchFromLyricsOvh(key, cleanTitle, cleanArtist, cleanSplitTitle, cleanSplitArtist);
            if (ovh != null && !ovh.isEmpty()) best = ovh;
        }
        if (best == null) {
            best = new Result(key, "10 SUMBER", false, false, false, Collections.emptyList(), "");
        }
        CACHE.put(cKey, best);
        return best;
    }

    // ---- LyricsPlus (https://lyricsplus.binimum.org/v2/lyrics/get) ----

    private static Result fetchFromLyricsPlus(String key, String title, String artist, String album, int durSec) {
        if (title.isEmpty() || artist.isEmpty()) return null;
        try {
            StringBuilder u = new StringBuilder("https://lyricsplus.binimum.org/v2/lyrics/get?title=")
                    .append(enc(title)).append("&artist=").append(enc(artist));
            if (!album.isEmpty()) u.append("&album=").append(enc(album));
            if (durSec > 0) u.append("&duration=").append(durSec);
            String body = httpGet(u.toString());
            if (body == null || body.isEmpty()) return null;
            JSONObject obj = new JSONObject(body);
            JSONArray arr = obj.optJSONArray("lyrics");
            if (arr == null || arr.length() == 0) return null;

            String typeStr = obj.optString("type", "").toLowerCase(Locale.ROOT);
            boolean synced = "word".equals(typeStr) || "line".equals(typeStr);
            boolean hasAnyWord = false;
            List<String> writers = new ArrayList<>();
            JSONObject meta = obj.optJSONObject("metadata");
            if (meta != null) {
                JSONArray swArr = meta.optJSONArray("songWriters");
                if (swArr != null) {
                    for (int i = 0; i < swArr.length(); i++) {
                        String sw = swArr.optString(i, "").trim();
                        if (!sw.isEmpty() && !writers.contains(sw)) writers.add(sw);
                    }
                }
            }

            List<Line> lines = new ArrayList<>();
            List<String> singersOrdered = new ArrayList<>();
            List<String> lineSingers = new ArrayList<>();
            String firstSinger = null;

            for (int i = 0; i < arr.length(); i++) {
                JSONObject lo = arr.optJSONObject(i);
                if (lo == null) continue;
                String text = lo.optString("text", "").trim();
                if (text.isEmpty()) continue;
                long tMs = lo.optLong("time", 0L);
                long dMs = lo.optLong("duration", 0L);
                long endMs = tMs + Math.max(400L, dMs);

                JSONObject el = lo.optJSONObject("element");
                boolean isBg = el != null && el.optBoolean("isBackground", false);
                String singer = el != null ? el.optString("singer", "").trim() : "";
                if (!singer.isEmpty()) {
                    if (firstSinger == null) firstSinger = singer;
                    if (!singersOrdered.contains(singer)) singersOrdered.add(singer);
                }

                List<WordSpan> words = new ArrayList<>();
                JSONArray syl = lo.optJSONArray("syllabus");
                if (syl != null && syl.length() > 0) {
                    int cursor = 0;
                    for (int j = 0; j < syl.length(); j++) {
                        JSONObject so = syl.optJSONObject(j);
                        if (so == null) continue;
                        String st = so.optString("text", "");
                        if (st.isEmpty()) continue;
                        long wt = so.optLong("time", tMs);
                        long wd = so.optLong("duration", 0L);
                        int found = text.indexOf(st.trim(), cursor);
                        int sc = found >= 0 ? found : cursor;
                        int ec = Math.min(text.length(), sc + st.trim().length());
                        if (ec > sc) {
                            words.add(new WordSpan(sc, ec, wt, wt + Math.max(60L, wd)));
                            cursor = ec;
                        }
                    }
                    if (!words.isEmpty()) hasAnyWord = true;
                }
                lines.add(new Line(tMs, endMs, text, words, !words.isEmpty(), false, isBg));
                lineSingers.add(singer);
            }
            if (lines.isEmpty()) return null;

            if (singersOrdered.size() >= 2 && firstSinger != null) {
                List<Line> aligned = new ArrayList<>(lines.size());
                for (int i = 0; i < lines.size(); i++) {
                    Line ln = lines.get(i);
                    String sg = i < lineSingers.size() ? lineSingers.get(i) : "";
                    boolean opp = !sg.isEmpty() && !sg.equals(firstSinger);
                    aligned.add(opp
                            ? new Line(ln.timeMs, ln.endMs, ln.text, ln.words, ln.trueWordTiming, true, ln.isBackground)
                            : ln);
                }
                lines = aligned;
            }
            Collections.sort(lines);
            fillMissingEndTimes(lines);
            return new Result(key, "LYRICSPLUS", synced, hasAnyWord, false, lines, joinNonEmpty(writers));
        } catch (Throwable ignored) {
        }
        return null;
    }

    // ---- Unison (https://unison.betterlyrics.org/lyrics — crowdsourced TTML) ----

    private static Result fetchFromUnison(String key, String title, String artist) {
        if (title.isEmpty() || artist.isEmpty()) return null;
        try {
            String url = "https://unison.betterlyrics.org/lyrics?song=" + enc(title)
                    + "&artist=" + enc(artist);
            String body = httpGet(url);
            if (body == null || body.isEmpty()) return null;
            JSONObject obj = new JSONObject(body);
            if (!obj.optBoolean("success", false)) return null;
            JSONObject data = obj.optJSONObject("data");
            if (data == null) return null;
            String ttml = data.optString("lyrics", "");
            if (ttml.isEmpty() || "null".equals(ttml)) return null;

            // Mandatory attribution per Unison terms: credit Unison + submitter displayName
            String label = "UNISON";
            JSONObject sub = data.optJSONObject("submitter");
            if (sub != null) {
                String name = sub.optString("displayName", "").trim();
                if (!name.isEmpty()) label = "UNISON (kurator: " + name + ")";
            }
            Result parsed = parseTtml(key, ttml, label);
            if (parsed != null && !parsed.isEmpty()) return parsed;
        } catch (Throwable ignored) {
        }
        return null;
    }

    // ---- BetterLyrics (https://lyrics-api.boidu.dev/getLyrics) ----

    private static Result fetchFromBetterLyrics(String key, String title, String artist, String album, int durSec) {
        if (title.isEmpty() || artist.isEmpty()) return null;
        try {
            StringBuilder u = new StringBuilder("https://lyrics-api.boidu.dev/getLyrics?s=")
                    .append(enc(title)).append("&a=").append(enc(artist));
            if (!album.isEmpty()) u.append("&al=").append(enc(album));
            if (durSec > 0) u.append("&d=").append(durSec);
            String body = httpGet(u.toString());
            if (body == null || body.isEmpty()) return null;
            JSONObject obj = new JSONObject(body);
            String ttml = obj.optString("ttml", "");
            if (ttml.isEmpty() || "null".equals(ttml)) return null;
            Result parsed = parseTtml(key, ttml, "BETTERLYRICS");
            if (parsed != null && !parsed.isEmpty()) return parsed;
        } catch (Throwable ignored) {
        }
        return null;
    }

    // ---- BiniLyrics (https://lyrics-api.binimum.org/?artist=...&track=...) ----

    private static Result fetchFromBiniLyrics(String key, String title, String artist,
                                              String splitTitle, String splitArtist, int durSec) {
        String[][] pairs = {
                {artist, title},
                {splitArtist, splitTitle}
        };
        for (String[] pair : pairs) {
            String a = pair[0] == null ? "" : pair[0].trim();
            String t = pair[1] == null ? "" : pair[1].trim();
            if (t.isEmpty()) continue;
            try {
                String url = "https://lyrics-api.binimum.org/?track=" + enc(t)
                        + (a.isEmpty() ? "" : "&artist=" + enc(a));
                String body = httpGet(url);
                if (body == null || body.isEmpty()) continue;
                JSONArray results = new JSONObject(body).optJSONArray("results");
                if (results == null || results.length() == 0) continue;
                JSONObject pick = pickBestBiniHit(results, t, a, durSec);
                if (pick == null) continue;
                String lyricsUrl = pick.optString("lyricsUrl", "").trim();
                if (!lyricsUrl.startsWith("http")) {
                    String isrc = pick.optString("isrc", "").trim();
                    if (!isrc.isEmpty()) lyricsUrl = "https://lrc.red/s/" + enc(isrc) + ".ttml";
                }
                if (!lyricsUrl.startsWith("http")) continue;
                String ttml = httpGet(lyricsUrl);
                if (ttml == null || ttml.isEmpty()) continue;
                Result parsed = parseTtml(key, ttml, "BINILYRICS");
                if (parsed != null && !parsed.isEmpty()) return parsed;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static JSONObject pickBestBiniHit(JSONArray hits, String title, String artist, int durSec) {
        String tLow = title.toLowerCase(Locale.ROOT);
        String aLow = artist.toLowerCase(Locale.ROOT);
        JSONObject best = null;
        double bestScore = -1e9;
        for (int i = 0; i < Math.min(hits.length(), 10); i++) {
            JSONObject h = hits.optJSONObject(i);
            if (h == null) continue;
            String ht = h.optString("track_name", "").toLowerCase(Locale.ROOT);
            String ha = h.optString("artist_name", "").toLowerCase(Locale.ROOT);
            String timing = h.optString("timing_type", "").toLowerCase(Locale.ROOT);
            double hd = h.optDouble("duration", 0);
            double score = 0;
            if (ht.equals(tLow)) score += 60;
            else if (ht.contains(tLow) || tLow.contains(ht)) score += 30;
            if (!aLow.isEmpty() && (ha.contains(aLow) || aLow.contains(ha))) score += 40;
            if ("word".equals(timing)) score += 25;
            if (ht.contains("acoustic") || ht.contains("remix") || ht.contains("karaoke")) score -= 25;
            if (durSec > 0 && hd > 0) {
                double diff = Math.abs(hd - durSec);
                if (diff <= 3.0) score += 50;
                else if (diff <= 8.0) score += 20;
                else score -= Math.min(60, diff);
            }
            score -= i * 0.5;
            if (score > bestScore) {
                bestScore = score;
                best = h;
            }
        }
        return best;
    }

    // ---- lrc.red (search.json + /s/{isrc}.ttml) ----

    private static Result fetchFromLrcRed(String key, String title, String artist,
                                          String splitTitle, String splitArtist, int durSec) {
        String[] queries = new String[]{
                (title + " " + artist).trim(),
                title.trim(),
                (splitTitle + " " + splitArtist).trim(),
                splitTitle.trim()
        };
        List<String> tried = new ArrayList<>();
        for (String q : queries) {
            if (q.isEmpty() || tried.contains(q)) continue;
            tried.add(q);
            try {
                String body = httpGet("https://lrc.red/search.json?q=" + enc(q));
                if (body == null || body.isEmpty()) continue;
                JSONObject obj = new JSONObject(body);
                JSONArray hits = obj.optJSONArray("hits");
                if (hits == null || hits.length() == 0) continue;

                JSONObject pick = pickBestLrcRedHit(hits, title, artist, durSec);
                if (pick == null) continue;
                String isrc = pick.optString("isrc", "").trim();
                if (isrc.isEmpty()) continue;

                String ttml = httpGet("https://lrc.red/s/" + enc(isrc) + ".ttml");
                if (ttml == null || ttml.isEmpty()) continue;
                Result parsed = parseTtml(key, ttml);
                if (parsed != null && !parsed.isEmpty()) return parsed;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static JSONObject pickBestLrcRedHit(JSONArray hits, String title, String artist, int durSec) {
        String tLow = title.toLowerCase(Locale.ROOT);
        String aLow = artist.toLowerCase(Locale.ROOT);
        JSONObject best = null;
        double bestScore = -1e9;
        for (int i = 0; i < Math.min(hits.length(), 10); i++) {
            JSONObject h = hits.optJSONObject(i);
            if (h == null) continue;
            String ht = h.optString("title", "").toLowerCase(Locale.ROOT);
            String ha = h.optString("artist", "").toLowerCase(Locale.ROOT);
            double hd = h.optDouble("duration", 0);
            double score = 0;
            if (ht.equals(tLow)) score += 60;
            else if (ht.contains(tLow) || tLow.contains(ht)) score += 30;
            if (!aLow.isEmpty() && (ha.contains(aLow) || aLow.contains(ha))) score += 40;
            if (ht.contains("acoustic") || ht.contains("remix") || ht.contains("karaoke")) score -= 25;
            if (durSec > 0 && hd > 0) {
                double diff = Math.abs(hd - durSec);
                if (diff <= 3.0) score += 50;
                else if (diff <= 8.0) score += 20;
                else score -= Math.min(60, diff);
            }
            score -= i * 0.5;
            if (score > bestScore) {
                bestScore = score;
                best = h;
            }
        }
        return best;
    }

    static Result parseTtml(String key, String ttml) {
        return parseTtml(key, ttml, "LRC.RED");
    }

    static Result parseTtml(String key, String ttml, String sourceName) {
        try {
            XmlPullParser p = Xml.newPullParser();
            p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
            p.setInput(new StringReader(ttml));

            List<Line> lines = new ArrayList<>();
            List<String> agentsOrdered = new ArrayList<>();
            List<String> lineAgents = new ArrayList<>();
            List<String> songwriters = new ArrayList<>();
            StringBuilder swBuf = new StringBuilder();
            boolean inSongwriter = false;
            String firstAgent = null;
            boolean hasAnyTrueWord = false;
            boolean inP = false;
            boolean inSpan = false;
            boolean inBgSpan = false;
            boolean inBgWordSpan = false;
            boolean pIsBg = false;
            String pAgent = "";
            long pBegin = 0, pEnd = 0;
            long spanBegin = 0, spanEnd = 0;
            long bgBegin = 0, bgEnd = 0;
            long bgWordBegin = 0, bgWordEnd = 0;
            StringBuilder lineBuf = new StringBuilder();
            StringBuilder bgBuf = new StringBuilder();
            List<WordSpan> spanList = new ArrayList<>();
            List<WordSpan> bgSpanList = new ArrayList<>();
            int spanStartChar = 0;
            int bgWordStartChar = 0;
            int spanDepth = 0;
            int bgStartDepth = -1;

            int ev = p.getEventType();
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    String tag = stripNs(p.getName());
                    if ("songwriter".equals(tag)) {
                        inSongwriter = true;
                        swBuf.setLength(0);
                    } else if ("p".equals(tag)) {
                        inP = true;
                        inSpan = false;
                        inBgSpan = false;
                        inBgWordSpan = false;
                        spanDepth = 0;
                        bgStartDepth = -1;
                        pBegin = parseTtmlTime(p.getAttributeValue(null, "begin"));
                        pEnd = parseTtmlTime(p.getAttributeValue(null, "end"));
                        String role = p.getAttributeValue(null, "ttm:role");
                        pIsBg = "x-bg".equals(role);
                        String ag = p.getAttributeValue(null, "ttm:agent");
                        pAgent = ag == null ? "" : ag.trim();
                        if (!pAgent.isEmpty()) {
                            if (firstAgent == null) firstAgent = pAgent;
                            if (!agentsOrdered.contains(pAgent)) agentsOrdered.add(pAgent);
                        }
                        lineBuf.setLength(0);
                        bgBuf.setLength(0);
                        spanList = new ArrayList<>();
                        bgSpanList = new ArrayList<>();
                    } else if (inP && "span".equals(tag)) {
                        spanDepth++;
                        String role = p.getAttributeValue(null, "ttm:role");
                        if ("x-translation".equals(role) || "x-roman".equals(role)) {
                            skipSubtree(p);
                            spanDepth--;
                        } else if (!inBgSpan && "x-bg".equals(role)) {
                            inBgSpan = true;
                            bgStartDepth = spanDepth;
                            bgBegin = parseTtmlTime(p.getAttributeValue(null, "begin"));
                            bgEnd = parseTtmlTime(p.getAttributeValue(null, "end"));
                            bgBuf.setLength(0);
                            bgSpanList = new ArrayList<>();
                        } else if (inBgSpan) {
                            String bAttr = p.getAttributeValue(null, "begin");
                            if (bAttr != null) {
                                inBgWordSpan = true;
                                bgWordBegin = parseTtmlTime(bAttr);
                                bgWordEnd = parseTtmlTime(p.getAttributeValue(null, "end"));
                                bgWordStartChar = bgBuf.length();
                            }
                        } else {
                            String bAttr = p.getAttributeValue(null, "begin");
                            if (bAttr != null) {
                                inSpan = true;
                                spanBegin = parseTtmlTime(bAttr);
                                spanEnd = parseTtmlTime(p.getAttributeValue(null, "end"));
                                spanStartChar = lineBuf.length();
                            }
                        }
                    }
                } else if (ev == XmlPullParser.TEXT && inSongwriter) {
                    String txt = p.getText();
                    if (txt != null) swBuf.append(txt);
                } else if (ev == XmlPullParser.TEXT && inP) {
                    String txt = p.getText();
                    if (txt != null) {
                        if (inBgSpan) bgBuf.append(txt);
                        else lineBuf.append(txt);
                    }
                } else if (ev == XmlPullParser.END_TAG) {
                    String tag = stripNs(p.getName());
                    if ("songwriter".equals(tag) && inSongwriter) {
                        String sw = swBuf.toString().trim();
                        if (!sw.isEmpty() && !songwriters.contains(sw)) songwriters.add(sw);
                        inSongwriter = false;
                    } else if ("span".equals(tag) && inP) {
                        if (inBgSpan && spanDepth == bgStartDepth) {
                            String bgRaw = bgBuf.toString();
                            String bgTrim = bgRaw.trim();
                            if (!bgTrim.isEmpty()) {
                                int leadTrim = bgRaw.indexOf(bgTrim);
                                boolean bgTrueWord = !bgSpanList.isEmpty();
                                long startMs = bgBegin > 0 ? bgBegin : (!bgSpanList.isEmpty() ? bgSpanList.get(0).startMs : pBegin);
                                long endMs = bgEnd > startMs ? bgEnd : (!bgSpanList.isEmpty() ? bgSpanList.get(bgSpanList.size() - 1).endMs : startMs + 2600L);
                                List<WordSpan> bgWords;
                                if (bgTrueWord) {
                                    hasAnyTrueWord = true;
                                    bgWords = new ArrayList<>(bgSpanList.size());
                                    for (WordSpan ws : bgSpanList) {
                                        int s = Math.max(0, ws.startChar - leadTrim);
                                        int e = Math.min(bgTrim.length(), ws.endChar - leadTrim);
                                        if (e > s) bgWords.add(new WordSpan(s, e, ws.startMs, ws.endMs));
                                    }
                                } else {
                                    // Keep faithful line-sync when provider gives no word timestamps
                                    bgWords = Collections.emptyList();
                                }
                                lines.add(new Line(startMs, endMs, bgTrim, bgWords, bgTrueWord, false, true));
                                lineAgents.add(pAgent);
                            }
                            inBgSpan = false;
                            inBgWordSpan = false;
                            bgStartDepth = -1;
                        } else if (inBgWordSpan) {
                            int endChar = bgBuf.length();
                            if (endChar > bgWordStartChar) {
                                long eMs = bgWordEnd > bgWordBegin ? bgWordEnd : bgWordBegin + 200L;
                                bgSpanList.add(new WordSpan(bgWordStartChar, endChar, bgWordBegin, eMs));
                            }
                            inBgWordSpan = false;
                        } else if (inSpan) {
                            int endChar = lineBuf.length();
                            if (endChar > spanStartChar) {
                                long eMs = spanEnd > spanBegin ? spanEnd : spanBegin + 200L;
                                spanList.add(new WordSpan(spanStartChar, endChar, spanBegin, eMs));
                            }
                            inSpan = false;
                        }
                        if (spanDepth > 0) spanDepth--;
                    } else if ("p".equals(tag) && inP) {
                        String raw = lineBuf.toString();
                        String trimmed = raw.trim();
                        if (!trimmed.isEmpty()) {
                            int leadTrim = raw.indexOf(trimmed);
                            List<WordSpan> finalWords;
                            boolean trueWord = !spanList.isEmpty();
                            if (trueWord) {
                                hasAnyTrueWord = true;
                                finalWords = new ArrayList<>(spanList.size());
                                for (WordSpan ws : spanList) {
                                    int s = Math.max(0, ws.startChar - leadTrim);
                                    int e = Math.min(trimmed.length(), ws.endChar - leadTrim);
                                    if (e > s) finalWords.add(new WordSpan(s, e, ws.startMs, ws.endMs));
                                }
                            } else {
                                // Keep faithful line-sync when provider gives no word timestamps
                                finalWords = Collections.emptyList();
                            }
                            lines.add(new Line(pBegin, pEnd > pBegin ? pEnd : pBegin + 3200L,
                                    trimmed, finalWords, trueWord, false, pIsBg));
                            lineAgents.add(pAgent);
                        }
                        inP = false;
                    }
                }
                ev = p.next();
            }
            if (lines.isEmpty()) return null;

            // Apply duet left/right alignment ONLY when song genuinely has 2+ distinct person agents
            if (agentsOrdered.size() >= 2 && firstAgent != null) {
                List<Line> aligned = new ArrayList<>(lines.size());
                for (int i = 0; i < lines.size(); i++) {
                    Line ln = lines.get(i);
                    String ag = i < lineAgents.size() ? lineAgents.get(i) : "";
                    boolean opp = !ag.isEmpty() && !ag.equals(firstAgent);
                    aligned.add(opp
                            ? new Line(ln.timeMs, ln.endMs, ln.text, ln.words, ln.trueWordTiming, true, ln.isBackground)
                            : ln);
                }
                lines = aligned;
            }

            Collections.sort(lines);
            fillMissingEndTimes(lines);
            String swJoined = joinNonEmpty(songwriters);
            return new Result(key, sourceName, true, hasAnyTrueWord, false, lines, swJoined);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void skipSubtree(XmlPullParser p) throws Exception {
        int depth = 1;
        while (depth > 0) {
            int ev = p.next();
            if (ev == XmlPullParser.START_TAG) depth++;
            else if (ev == XmlPullParser.END_TAG) depth--;
            else if (ev == XmlPullParser.END_DOCUMENT) break;
        }
    }

    private static String stripNs(String name) {
        if (name == null) return "";
        int c = name.indexOf(':');
        return c >= 0 ? name.substring(c + 1) : name;
    }

    /** Parses TTML time expressions: "16.530", "1:06.100", "0:01:06.100", "16.53s". */
    private static long parseTtmlTime(String s) {
        if (s == null || s.trim().isEmpty()) return 0L;
        String t = s.trim();
        if (t.endsWith("ms")) {
            return (long) parseDoubleSafe(t.substring(0, t.length() - 2));
        }
        if (t.endsWith("s")) t = t.substring(0, t.length() - 1);
        String[] parts = t.split(":");
        try {
            if (parts.length == 1) {
                return Math.round(Double.parseDouble(parts[0]) * 1000.0);
            } else if (parts.length == 2) {
                return Math.round((Integer.parseInt(parts[0]) * 60.0 + Double.parseDouble(parts[1])) * 1000.0);
            } else if (parts.length == 3) {
                return Math.round((Integer.parseInt(parts[0]) * 3600.0
                        + Integer.parseInt(parts[1]) * 60.0
                        + Double.parseDouble(parts[2])) * 1000.0);
            }
        } catch (Throwable ignored) {
        }
        return 0L;
    }

    // ---- LRCLIB fallback (with lyricsfile YAML word-sync + LRC + plain) ----

    private static Result fetchFromLrclib(String key, String title, String artist,
                                          String splitTitle, String splitArtist, int durSec) {
        Result res = null;
        if (!artist.isEmpty() && !title.isEmpty()) {
            res = fetchLrclibGet(key, artist, title, durSec);
            if (res == null && durSec > 0) res = fetchLrclibGet(key, artist, title, 0);
        }
        if (res == null && !splitTitle.equals(title)) {
            res = fetchLrclibGet(key, splitArtist, splitTitle, durSec);
            if (res == null && durSec > 0) res = fetchLrclibGet(key, splitArtist, splitTitle, 0);
        }
        if (res == null) {
            String q = (artist.isEmpty() ? "" : artist + " ") + title;
            res = fetchLrclibSearch(key, q.trim(), durSec);
        }
        if (res == null && !artist.isEmpty() && !splitTitle.isEmpty()) {
            res = fetchLrclibSearch(key, splitTitle, durSec);
        }
        return res;
    }

    private static Result fetchLrclibGet(String key, String artist, String track, int durSec) {
        try {
            StringBuilder u = new StringBuilder("https://lrclib.net/api/get?artist_name=")
                    .append(enc(artist)).append("&track_name=").append(enc(track));
            if (durSec > 0) u.append("&duration=").append(durSec);
            String body = httpGet(u.toString());
            if (body == null || body.isEmpty()) return null;
            return parseLrclibObject(key, new JSONObject(body));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Result fetchLrclibSearch(String key, String query, int durSec) {
        if (query == null || query.isEmpty()) return null;
        try {
            String body = httpGet("https://lrclib.net/api/search?q=" + enc(query));
            if (body == null || body.isEmpty()) return null;
            JSONArray arr = new JSONArray(body);
            if (arr.length() == 0) return null;

            JSONObject bestWord = null, bestSynced = null, bestPlain = null;
            double bestDiff = Double.MAX_VALUE;
            for (int i = 0; i < Math.min(arr.length(), 10); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                double d = o.optDouble("duration", 0);
                double diff = (durSec > 0 && d > 0) ? Math.abs(d - durSec) : i * 0.1;
                if (o.optBoolean("hasWordSync", false) && !o.optString("lyricsfile", "").isEmpty()) {
                    if (bestWord == null || diff < bestDiff) {
                        bestWord = o;
                        bestDiff = diff;
                    }
                }
                String synced = o.optString("syncedLyrics", "");
                if (!synced.isEmpty() && !"null".equals(synced)) {
                    if (bestSynced == null || diff < bestDiff) {
                        bestSynced = o;
                        bestDiff = diff;
                    }
                } else if (bestPlain == null) {
                    String plain = o.optString("plainLyrics", "");
                    if (!plain.isEmpty() && !"null".equals(plain)) bestPlain = o;
                }
            }
            JSONObject pick = bestWord != null ? bestWord : (bestSynced != null ? bestSynced : bestPlain);
            if (pick == null) pick = arr.optJSONObject(0);
            return pick == null ? null : parseLrclibObject(key, pick);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Result parseLrclibObject(String key, JSONObject o) {
        if (o == null) return null;
        if (o.optBoolean("instrumental", false)) {
            return new Result(key, "LRCLIB", false, false, true, Collections.emptyList());
        }
        String lf = o.optString("lyricsfile", "");
        if (o.optBoolean("hasWordSync", false) && !lf.isEmpty() && !"null".equals(lf)) {
            List<Line> wordLines = parseLyricsfileYaml(lf);
            if (!wordLines.isEmpty()) {
                return new Result(key, "LRCLIB", true, true, false, wordLines);
            }
        }
        String synced = o.optString("syncedLyrics", "");
        if (!synced.isEmpty() && !"null".equals(synced)) {
            List<Line> lines = parseLrc(synced);
            String credits = extractLrcCredits(synced);
            if (!lines.isEmpty()) return new Result(key, "LRCLIB", true, false, false, lines, credits);
        }
        String plain = o.optString("plainLyrics", "");
        if (!plain.isEmpty() && !"null".equals(plain)) {
            List<Line> lines = parsePlain(plain);
            if (!lines.isEmpty()) return new Result(key, "LRCLIB", false, false, false, lines);
        }
        return null;
    }

    /** Parses LRCLIB's YAML `lyricsfile` word-sync format. */
    private static List<Line> parseLyricsfileYaml(String yaml) {
        List<Line> out = new ArrayList<>();
        if (yaml == null) return out;
        String curText = null;
        long curStart = 0, curEnd = 0;
        StringBuilder wordBuf = new StringBuilder();
        List<WordSpan> curWords = new ArrayList<>();
        String pendingWordText = null;
        boolean inWords = false;

        for (String raw : yaml.split("\r?\n")) {
            String t = raw.trim();
            if (raw.startsWith("- text:")) {
                flushYamlLine(out, curText, curStart, curEnd, wordBuf, curWords);
                curText = unquoteYaml(raw.substring(7).trim());
                curStart = 0;
                curEnd = 0;
                wordBuf.setLength(0);
                curWords = new ArrayList<>();
                pendingWordText = null;
                inWords = false;
            } else if (curText != null && !inWords && t.startsWith("start_ms:")) {
                curStart = parseLongSafe(t.substring(9).trim());
            } else if (curText != null && !inWords && t.startsWith("end_ms:")) {
                curEnd = parseLongSafe(t.substring(7).trim());
            } else if (curText != null && t.equals("words:")) {
                inWords = true;
            } else if (inWords && t.startsWith("- text:")) {
                pendingWordText = unquoteYaml(t.substring(7).trim());
            } else if (inWords && pendingWordText != null && t.startsWith("start_ms:")) {
                long ws = parseLongSafe(t.substring(9).trim());
                int sc = wordBuf.length();
                wordBuf.append(pendingWordText);
                int ec = wordBuf.length();
                curWords.add(new WordSpan(sc, ec, ws, ws + 250L));
                pendingWordText = null;
            }
        }
        flushYamlLine(out, curText, curStart, curEnd, wordBuf, curWords);
        Collections.sort(out);
        fillMissingEndTimes(out);
        return out;
    }

    private static void flushYamlLine(List<Line> out, String text, long start, long end,
                                      StringBuilder wordBuf, List<WordSpan> words) {
        if (text == null || text.trim().isEmpty()) return;
        String finalText = wordBuf.length() > 0 ? wordBuf.toString().trim() : text.trim();
        long e = end > start ? end : start + 3000L;
        if (!words.isEmpty()) {
            // Refine each word's endMs to next word's startMs
            List<WordSpan> refined = new ArrayList<>(words.size());
            for (int i = 0; i < words.size(); i++) {
                WordSpan w = words.get(i);
                long we = (i + 1 < words.size()) ? words.get(i + 1).startMs : e;
                refined.add(new WordSpan(w.startChar, Math.min(finalText.length(), w.endChar), w.startMs, Math.max(w.startMs, we)));
            }
            out.add(new Line(start, e, finalText, refined, true));
        } else {
            out.add(new Line(start, e, finalText, Collections.emptyList(), false));
        }
    }

    private static String unquoteYaml(String s) {
        if (s == null) return "";
        if ((s.startsWith("'") && s.endsWith("'") && s.length() >= 2)
                || (s.startsWith("\"") && s.endsWith("\"") && s.length() >= 2)) {
            return s.substring(1, s.length() - 1).replace("''", "'");
        }
        return s;
    }

    static List<Line> parseLrc(String lrc) {
        List<Line> out = new ArrayList<>();
        if (lrc == null) return out;
        for (String rawLine : lrc.split("\r?\n")) {
            Matcher m = LRC_TIME.matcher(rawLine);
            List<Long> times = new ArrayList<>();
            int lastEnd = 0;
            while (m.find()) {
                long min = parseLongSafe(m.group(1));
                long sec = parseLongSafe(m.group(2));
                String frac = m.group(3);
                long ms = 0;
                if (frac != null) {
                    if (frac.length() == 1) ms = parseLongSafe(frac) * 100L;
                    else if (frac.length() == 2) ms = parseLongSafe(frac) * 10L;
                    else ms = parseLongSafe(frac.substring(0, 3));
                }
                times.add((min * 60L + sec) * 1000L + ms);
                lastEnd = m.end();
            }
            if (times.isEmpty()) continue;
            String text = rawLine.substring(lastEnd).trim();
            if (text.isEmpty()) continue;
            for (long t : times) out.add(new Line(t, 0L, text, null, false));
        }
        Collections.sort(out);
        fillMissingEndTimes(out);
        // Faithful line-synced lyrics: do NOT fabricate fake per-word timestamps!
        return out;
    }

    private static void fillMissingEndTimes(List<Line> lines) {
        for (int i = 0; i < lines.size(); i++) {
            Line cur = lines.get(i);
            if (cur.endMs <= cur.timeMs) {
                long nextT = (i + 1 < lines.size()) ? lines.get(i + 1).timeMs : cur.timeMs + 4000L;
                cur.endMs = Math.min(cur.timeMs + 6500L, Math.max(cur.timeMs + 1200L, nextT - 120L));
            }
        }
    }

    /** Distributes word timestamps smoothly across [startMs, endMs] proportional to each word's length. */
    private static List<WordSpan> synthesizeWordSpans(String text, long startMs, long endMs) {
        List<WordSpan> spans = new ArrayList<>();
        if (text == null || text.isEmpty()) return spans;
        long totalDur = Math.max(600L, Math.min(6500L, endMs - startMs));
        List<int[]> wordRanges = new ArrayList<>();
        int totalChars = 0;
        int i = 0, n = text.length();
        while (i < n) {
            while (i < n && Character.isWhitespace(text.charAt(i))) i++;
            int s = i;
            while (i < n && !Character.isWhitespace(text.charAt(i))) i++;
            if (i > s) {
                wordRanges.add(new int[]{s, i});
                totalChars += (i - s);
            }
        }
        if (wordRanges.isEmpty() || totalChars == 0) return spans;
        long cursor = startMs;
        for (int idx = 0; idx < wordRanges.size(); idx++) {
            int[] r = wordRanges.get(idx);
            long wDur = Math.round(totalDur * ((r[1] - r[0]) / (double) totalChars));
            long wEnd = (idx == wordRanges.size() - 1) ? startMs + totalDur : cursor + Math.max(80L, wDur);
            spans.add(new WordSpan(r[0], r[1], cursor, wEnd));
            cursor = wEnd;
        }
        return spans;
    }

    private static List<Line> parsePlain(String plain) {
        List<Line> out = new ArrayList<>();
        for (String s : plain.split("\r?\n")) {
            String t = s.trim();
            if (!t.isEmpty()) out.add(new Line(0L, 0L, t, null, false));
        }
        return out;
    }

    private static long parseLongSafe(String s) {
        try {
            return Long.parseLong(s);
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private static double parseDoubleSafe(String s) {
        try {
            return Double.parseDouble(s);
        } catch (Throwable ignored) {
            return 0.0;
        }
    }

    private static String cleanQuery(String s) {
        if (s == null) return "";
        String c = NOISE.matcher(s).replaceAll("");
        c = FEAT_TAIL.matcher(c).replaceAll("");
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

    private static String extractLrcCredits(String lrc) {
        if (lrc == null) return "";
        List<String> out = new ArrayList<>();
        Pattern p = Pattern.compile("^\\[(?:au|wr|composer|lyricist)\\s*:\\s*([^\\]]+)]", Pattern.CASE_INSENSITIVE);
        for (String raw : lrc.split("\r?\n")) {
            Matcher m = p.matcher(raw.trim());
            if (m.find()) {
                String v = m.group(1) == null ? "" : m.group(1).trim();
                if (!v.isEmpty() && !out.contains(v)) out.add(v);
            }
        }
        return joinNonEmpty(out);
    }

    private static String joinNonEmpty(List<String> items) {
        if (items == null || items.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (String s : items) {
            String t = s == null ? "" : s.trim();
            if (t.isEmpty()) continue;
            if (sb.length() > 0) sb.append(", ");
            sb.append(t);
        }
        return sb.toString();
    }

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s, "UTF-8");
    }

    // ---- NetEase Cloud Music (true word-by-word YRC + synced LRC + credits) ----

    private static final Pattern YRC_LINE_RX = Pattern.compile("^\\[(\\d+),(\\d+)](.*)$");
    private static final Pattern YRC_WORD_RX = Pattern.compile("\\((\\d+),(\\d+),\\d+\\)([^\\(]*)");
    private static final Pattern CREDIT_LINE_RX = Pattern.compile(
            "^(?:作词|作曲|制作人|编曲|词|曲|Producer|Lyricist|Composer|Written\\s+by)\\s*[:：]\\s*(.+)$",
            Pattern.CASE_INSENSITIVE);

    private static Result fetchFromNetEase(String key, String title, String artist,
                                           String splitTitle, String splitArtist, int durSec) {
        String[] queries = {
                (artist + " " + title).trim(),
                (splitArtist + " " + splitTitle).trim(),
                title.trim()
        };
        List<String> tried = new ArrayList<>();
        for (String q : queries) {
            if (q.isEmpty() || tried.contains(q)) continue;
            tried.add(q);
            try {
                String body = httpGet("https://music.163.com/api/search/get?type=1&limit=5&s=" + enc(q),
                        "https://music.163.com/");
                if (body == null || body.isEmpty()) continue;
                JSONObject resObj = new JSONObject(body).optJSONObject("result");
                if (resObj == null) continue;
                JSONArray songs = resObj.optJSONArray("songs");
                if (songs == null || songs.length() == 0) continue;

                long pickId = pickBestNetEaseId(songs, title, artist, durSec);
                if (pickId <= 0) continue;

                String lBody = httpGet("https://music.163.com/api/song/lyric?id=" + pickId
                        + "&lv=1&kv=1&tv=-1&yv=1", "https://music.163.com/");
                if (lBody == null || lBody.isEmpty()) continue;
                JSONObject lj = new JSONObject(lBody);
                List<String> credits = new ArrayList<>();

                JSONObject yrcObj = lj.optJSONObject("yrc");
                String yrc = yrcObj != null ? yrcObj.optString("lyric", "") : "";
                if (!yrc.isEmpty() && !"null".equals(yrc)) {
                    List<Line> yLines = parseNetEaseYrc(yrc, credits);
                    if (!yLines.isEmpty()) {
                        return new Result(key, "NETEASE", true, true, false, yLines, joinNonEmpty(credits));
                    }
                }
                JSONObject lrcObj = lj.optJSONObject("lrc");
                String lrc = lrcObj != null ? lrcObj.optString("lyric", "") : "";
                if (!lrc.isEmpty() && !"null".equals(lrc)) {
                    List<Line> raw = parseLrc(lrc);
                    List<Line> cleaned = stripCreditsAndKeepLines(raw, credits);
                    String lrcCred = extractLrcCredits(lrc);
                    if (!lrcCred.isEmpty() && !credits.contains(lrcCred)) credits.add(lrcCred);
                    if (!cleaned.isEmpty()) {
                        return new Result(key, "NETEASE", true, false, false, cleaned, joinNonEmpty(credits));
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static long pickBestNetEaseId(JSONArray songs, String title, String artist, int durSec) {
        String tLow = title.toLowerCase(Locale.ROOT);
        String aLow = artist.toLowerCase(Locale.ROOT);
        long bestId = -1L;
        double bestScore = -1e9;
        for (int i = 0; i < Math.min(songs.length(), 6); i++) {
            JSONObject s = songs.optJSONObject(i);
            if (s == null) continue;
            String st = s.optString("name", "").toLowerCase(Locale.ROOT);
            double sd = s.optDouble("duration", 0) / 1000.0;
            String sa = "";
            JSONArray arts = s.optJSONArray("artists");
            if (arts != null && arts.length() > 0) {
                sa = arts.optJSONObject(0).optString("name", "").toLowerCase(Locale.ROOT);
            }
            double score = 0;
            if (st.equals(tLow)) score += 60;
            else if (st.contains(tLow) || tLow.contains(st)) score += 30;
            if (!aLow.isEmpty() && (sa.contains(aLow) || aLow.contains(sa))) score += 40;
            if (durSec > 0 && sd > 0) {
                double diff = Math.abs(sd - durSec);
                if (diff <= 3.0) score += 50;
                else if (diff <= 8.0) score += 20;
                else score -= Math.min(60, diff);
            }
            score -= i * 0.5;
            if (score > bestScore) {
                bestScore = score;
                bestId = s.optLong("id", -1L);
            }
        }
        return bestId;
    }

    private static List<Line> parseNetEaseYrc(String yrc, List<String> credits) {
        List<Line> out = new ArrayList<>();
        for (String raw : yrc.split("\r?\n")) {
            String t = raw.trim();
            if (t.isEmpty() || t.startsWith("{")) continue;
            Matcher lm = YRC_LINE_RX.matcher(t);
            if (!lm.find()) continue;
            long lineStart = parseLongSafe(lm.group(1));
            long lineDur = parseLongSafe(lm.group(2));
            long lineEnd = lineStart + Math.max(400L, lineDur);
            String body = lm.group(3);
            if (body == null || body.isEmpty()) continue;

            Matcher wm = YRC_WORD_RX.matcher(body);
            StringBuilder sb = new StringBuilder();
            List<WordSpan> words = new ArrayList<>();
            while (wm.find()) {
                long wStart = parseLongSafe(wm.group(1));
                long wDur = parseLongSafe(wm.group(2));
                String wTxt = wm.group(3);
                if (wTxt == null || wTxt.isEmpty()) continue;
                int s = sb.length();
                sb.append(wTxt);
                int e = sb.length();
                words.add(new WordSpan(s, e, wStart, wStart + Math.max(40L, wDur)));
            }
            String full = sb.toString().trim();
            if (full.isEmpty()) continue;
            Matcher cm = CREDIT_LINE_RX.matcher(full);
            if (cm.matches()) {
                String c = cm.group(1) == null ? "" : cm.group(1).trim();
                if (!c.isEmpty() && !credits.contains(c)) credits.add(c);
                continue;
            }
            int leadTrim = sb.toString().indexOf(full);
            List<WordSpan> adj = new ArrayList<>(words.size());
            for (WordSpan ws : words) {
                int s = Math.max(0, ws.startChar - leadTrim);
                int e = Math.min(full.length(), ws.endChar - leadTrim);
                if (e > s) adj.add(new WordSpan(s, e, ws.startMs, ws.endMs));
            }
            out.add(new Line(lineStart, lineEnd, full, adj, !adj.isEmpty()));
        }
        Collections.sort(out);
        fillMissingEndTimes(out);
        return out;
    }

    private static List<Line> stripCreditsAndKeepLines(List<Line> in, List<String> credits) {
        List<Line> out = new ArrayList<>(in.size());
        for (Line ln : in) {
            Matcher cm = CREDIT_LINE_RX.matcher(ln.text.trim());
            if (cm.matches()) {
                String c = cm.group(1) == null ? "" : cm.group(1).trim();
                if (!c.isEmpty() && !credits.contains(c)) credits.add(c);
            } else {
                out.add(ln);
            }
        }
        return out;
    }

    // ---- QQ Music (synced LRC) ----

    private static Result fetchFromQq(String key, String title, String artist,
                                      String splitTitle, String splitArtist, int durSec) {
        String[] queries = {
                (artist + " " + title).trim(),
                (splitArtist + " " + splitTitle).trim()
        };
        List<String> tried = new ArrayList<>();
        for (String q : queries) {
            if (q.isEmpty() || tried.contains(q)) continue;
            tried.add(q);
            try {
                String body = httpGet("https://c.y.qq.com/soso/fcgi-bin/client_search_cp?w="
                        + enc(q) + "&format=json&n=5", "https://y.qq.com/");
                if (body == null || body.isEmpty()) continue;
                JSONObject data = new JSONObject(body).optJSONObject("data");
                JSONObject songObj = data != null ? data.optJSONObject("song") : null;
                JSONArray list = songObj != null ? songObj.optJSONArray("list") : null;
                if (list == null || list.length() == 0) continue;

                String bestMid = "";
                double bestScore = -1e9;
                String tLow = title.toLowerCase(Locale.ROOT);
                String aLow = artist.toLowerCase(Locale.ROOT);
                for (int i = 0; i < Math.min(list.length(), 5); i++) {
                    JSONObject s = list.optJSONObject(i);
                    if (s == null) continue;
                    String st = s.optString("songname", "").toLowerCase(Locale.ROOT);
                    int sd = s.optInt("interval", 0);
                    String sa = "";
                    JSONArray sg = s.optJSONArray("singer");
                    if (sg != null && sg.length() > 0) sa = sg.optJSONObject(0).optString("name", "").toLowerCase(Locale.ROOT);
                    double sc = 0;
                    if (st.equals(tLow)) sc += 60;
                    else if (st.contains(tLow) || tLow.contains(st)) sc += 30;
                    if (!aLow.isEmpty() && (sa.contains(aLow) || aLow.contains(sa))) sc += 40;
                    if (durSec > 0 && sd > 0) {
                        double diff = Math.abs(sd - durSec);
                        sc += diff <= 3 ? 50 : (diff <= 8 ? 20 : -Math.min(60, diff));
                    }
                    sc -= i * 0.5;
                    if (sc > bestScore) {
                        bestScore = sc;
                        bestMid = s.optString("songmid", "");
                    }
                }
                if (bestMid.isEmpty()) continue;

                String lBody = httpGet("https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid="
                        + enc(bestMid) + "&format=json&nobase64=1", "https://y.qq.com/");
                if (lBody == null || lBody.isEmpty()) continue;
                String lrc = new JSONObject(lBody).optString("lyric", "");
                if (lrc.isEmpty() || "null".equals(lrc)) continue;
                lrc = decodeHtmlEntities(lrc);
                List<Line> lines = parseLrc(lrc);
                if (!lines.isEmpty()) {
                    return new Result(key, "QQ", true, false, false, lines, extractLrcCredits(lrc));
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    // ---- KuGou Music (HTTPS synced LRC) ----

    private static Result fetchFromKuGou(String key, String title, String artist,
                                         String splitTitle, String splitArtist, int durSec) {
        String[] queries = {
                (artist + " - " + title).trim(),
                (splitArtist + " - " + splitTitle).trim()
        };
        List<String> tried = new ArrayList<>();
        for (String q : queries) {
            if (q.equals("-") || q.isEmpty() || tried.contains(q)) continue;
            tried.add(q);
            try {
                String url = "https://lyrics.kugou.com/search?ver=1&man=yes&client=pc&keyword=" + enc(q)
                        + (durSec > 0 ? "&duration=" + (durSec * 1000L) : "");
                String body = httpGet(url);
                if (body == null || body.isEmpty()) continue;
                JSONArray cands = new JSONObject(body).optJSONArray("candidates");
                if (cands == null || cands.length() == 0) continue;
                JSONObject pick = cands.optJSONObject(0);
                if (pick == null) continue;
                String cid = pick.optString("id", "");
                String accesskey = pick.optString("accesskey", "");
                if (cid.isEmpty() || accesskey.isEmpty()) continue;

                String dl = httpGet("https://lyrics.kugou.com/download?ver=1&client=pc&id="
                        + enc(cid) + "&accesskey=" + enc(accesskey) + "&fmt=lrc&charset=utf8");
                if (dl == null || dl.isEmpty()) continue;
                String contentB64 = new JSONObject(dl).optString("content", "");
                if (contentB64.isEmpty()) continue;
                String lrc = new String(Base64.decode(contentB64, Base64.DEFAULT), StandardCharsets.UTF_8);
                List<Line> lines = parseLrc(lrc);
                if (!lines.isEmpty()) {
                    return new Result(key, "KUGOU", true, false, false, lines, extractLrcCredits(lrc));
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    // ---- Lyrics.ovh (plain text fallback) ----

    private static Result fetchFromLyricsOvh(String key, String title, String artist,
                                             String splitTitle, String splitArtist) {
        String[][] pairs = {{artist, title}, {splitArtist, splitTitle}};
        for (String[] pair : pairs) {
            String a = pair[0] == null ? "" : pair[0].trim();
            String t = pair[1] == null ? "" : pair[1].trim();
            if (a.isEmpty() || t.isEmpty()) continue;
            try {
                String body = httpGet("https://api.lyrics.ovh/v1/" + enc(a) + "/" + enc(t));
                if (body == null || body.isEmpty()) continue;
                String lyrics = new JSONObject(body).optString("lyrics", "");
                if (lyrics.isEmpty() || "null".equals(lyrics)) continue;
                List<Line> lines = parsePlain(lyrics);
                if (!lines.isEmpty()) {
                    return new Result(key, "LYRICS.OVH", false, false, false, lines, "");
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static String decodeHtmlEntities(String s) {
        return s.replace("&apos;", "'")
                .replace("&#39;", "'")
                .replace("&quot;", "\"")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">");
    }

    private static String httpGet(String urlStr) throws Exception {
        return httpGet(urlStr, null);
    }

    private static String httpGet(String urlStr, String referer) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(6000);
        conn.setReadTimeout(7000);
        conn.setRequestProperty("User-Agent", UA);
        conn.setRequestProperty("Accept", "*/*");
        if (referer != null && !referer.isEmpty()) {
            conn.setRequestProperty("Referer", referer);
        }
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
}
