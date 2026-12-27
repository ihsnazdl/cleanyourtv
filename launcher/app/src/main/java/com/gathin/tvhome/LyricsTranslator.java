package com.gathin.tvhome;

import android.content.Context;
import android.util.LruCache;

import org.json.JSONArray;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Lightweight keyless lyric translator (follows launcher/system language) and automatic
 * romanizer for non-Latin scripts (Korean, Japanese, Chinese, Arabic, Cyrillic, Thai, etc.).
 * Pure in-memory LruCache — zero disk cache.
 */
final class LyricsTranslator {
    private static final String UA = "Mozilla/5.0 (Linux; Android 10) CleanYourTV/1.0";
    private static final LruCache<String, String[]> TRANS_CACHE = new LruCache<>(16);
    private static final LruCache<String, String[]> ROM_CACHE = new LruCache<>(16);

    private LyricsTranslator() {
    }

    static String targetLang(Context ctx) {
        String tag = LauncherLocale.currentTag(ctx);
        if (tag == null || tag.trim().isEmpty()) {
            tag = Locale.getDefault().getLanguage();
        }
        String t = tag.trim().toLowerCase(Locale.ROOT);
        if (t.equals("in") || t.startsWith("in-") || t.startsWith("id")) return "id";
        if (t.startsWith("ms")) return "ms";
        if (t.startsWith("zh")) return "zh-CN";
        if (t.startsWith("ja")) return "ja";
        if (t.startsWith("ko")) return "ko";
        if (t.startsWith("ar")) return "ar";
        if (t.startsWith("vi")) return "vi";
        if (t.startsWith("en")) return "en";
        return t.contains("-") ? t.substring(0, t.indexOf('-')) : t;
    }

    static String langLabel(String tl) {
        if ("id".equals(tl)) return "ID";
        if ("ms".equals(tl)) return "MS";
        if ("en".equals(tl)) return "EN";
        if ("ja".equals(tl)) return "JA";
        if ("ko".equals(tl)) return "KO";
        if ("zh-CN".equals(tl)) return "ZH";
        if ("ar".equals(tl)) return "AR";
        if ("vi".equals(tl)) return "VI";
        return tl == null ? "ID" : tl.toUpperCase(Locale.ROOT);
    }

    /** Returns true if any line contains non-Latin scripts needing romanization. */
    static boolean hasNonLatin(List<LyricsFetcher.Line> lines) {
        if (lines == null) return false;
        int hits = 0;
        for (LyricsFetcher.Line ln : lines) {
            if (ln == null || ln.text == null) continue;
            if (containsNonLatin(ln.text)) {
                hits++;
                if (hits >= 1) return true;
            }
        }
        return false;
    }

    static boolean containsNonLatin(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            // CJK / Hangul / Hiragana / Katakana / Arabic / Hebrew / Cyrillic / Thai / Devanagari / Greek
            if ((c >= 0x0370 && c <= 0x03FF)       // Greek
                    || (c >= 0x0400 && c <= 0x04FF) // Cyrillic
                    || (c >= 0x0590 && c <= 0x06FF) // Hebrew & Arabic
                    || (c >= 0x0900 && c <= 0x097F) // Devanagari
                    || (c >= 0x0E00 && c <= 0x0E7F) // Thai
                    || (c >= 0x1100 && c <= 0x11FF) // Hangul Jamo
                    || (c >= 0x3040 && c <= 0x30FF) // Hiragana & Katakana
                    || (c >= 0x3400 && c <= 0x9FFF) // CJK Unified
                    || (c >= 0xAC00 && c <= 0xD7AF)) { // Hangul Syllables
                return true;
            }
        }
        return false;
    }

    static String[] translateBlocking(String trackKey, List<LyricsFetcher.Line> lines, String tl) {
        if (lines == null || lines.isEmpty()) return new String[0];
        String cacheKey = trackKey + "|t|" + tl;
        String[] cached = TRANS_CACHE.get(cacheKey);
        if (cached != null && cached.length == lines.size()) return cached;

        String[] out = new String[lines.size()];
        int chunkSize = 25;
        for (int start = 0; start < lines.size(); start += chunkSize) {
            int end = Math.min(lines.size(), start + chunkSize);
            StringBuilder sb = new StringBuilder();
            for (int i = start; i < end; i++) {
                if (i > start) sb.append('\n');
                String txt = lines.get(i).text == null ? "" : lines.get(i).text.replace('\n', ' ').trim();
                sb.append(txt);
            }
            String[] chunk = callTranslate(sb.toString(), tl);
            if (chunk != null) {
                for (int i = 0; i < chunk.length && start + i < end; i++) {
                    String orig = lines.get(start + i).text == null ? "" : lines.get(start + i).text.trim();
                    String tr = chunk[i].trim();
                    // Hide identical echo lines
                    out[start + i] = tr.equalsIgnoreCase(orig) ? "" : tr;
                }
            }
        }
        TRANS_CACHE.put(cacheKey, out);
        return out;
    }

    static String[] romanizeBlocking(String trackKey, List<LyricsFetcher.Line> lines) {
        if (lines == null || lines.isEmpty()) return new String[0];
        String cacheKey = trackKey + "|rm";
        String[] cached = ROM_CACHE.get(cacheKey);
        if (cached != null && cached.length == lines.size()) return cached;

        String[] out = new String[lines.size()];
        for (int i = 0; i < lines.size(); i++) {
            String txt = lines.get(i).text == null ? "" : lines.get(i).text.trim();
            if (!containsNonLatin(txt)) continue;
            // Per-line small batches? Batching via newline preserves order for Korean/Japanese/Arabic.
            String rom = callRomanizeSingle(txt);
            if (rom != null && !rom.isEmpty() && !rom.equalsIgnoreCase(txt)) {
                out[i] = rom;
            }
        }
        ROM_CACHE.put(cacheKey, out);
        return out;
    }

    private static String[] callTranslate(String text, String tl) {
        HttpURLConnection c = null;
        try {
            String u = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl="
                    + URLEncoder.encode(tl, "UTF-8")
                    + "&dt=t&q=" + URLEncoder.encode(text, "UTF-8");
            c = (HttpURLConnection) new URL(u).openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(9000);
            c.setRequestProperty("User-Agent", UA);
            if (c.getResponseCode() != 200) return null;
            String body = readBody(c);
            JSONArray root = new JSONArray(body);
            JSONArray segs = root.optJSONArray(0);
            if (segs == null) return null;
            StringBuilder full = new StringBuilder();
            for (int i = 0; i < segs.length(); i++) {
                JSONArray s = segs.optJSONArray(i);
                if (s != null && !s.isNull(0)) full.append(s.optString(0, ""));
            }
            return full.toString().split("\n", -1);
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String callRomanizeSingle(String text) {
        HttpURLConnection c = null;
        try {
            String u = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=en&dt=rm&q="
                    + URLEncoder.encode(text, "UTF-8");
            c = (HttpURLConnection) new URL(u).openConnection();
            c.setConnectTimeout(5000);
            c.setReadTimeout(7000);
            c.setRequestProperty("User-Agent", UA);
            if (c.getResponseCode() != 200) return null;
            String body = readBody(c);
            JSONArray root = new JSONArray(body);
            JSONArray segs = root.optJSONArray(0);
            if (segs == null) return null;
            for (int i = 0; i < segs.length(); i++) {
                JSONArray s = segs.optJSONArray(i);
                if (s == null) continue;
                // Source transliteration sits at index 3; target transliteration at index 2.
                if (s.length() > 3 && !s.isNull(3)) {
                    String r = s.optString(3, "").trim();
                    if (!r.isEmpty()) return r;
                }
            }
            return null;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String readBody(HttpURLConnection c) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
            char[] buf = new char[4096];
            int n;
            while ((n = br.read(buf)) >= 0) sb.append(buf, 0, n);
        }
        return sb.toString();
    }
}
