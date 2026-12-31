package com.gathin.tvhome;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.media.tv.TvContract;
import android.net.Uri;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Resolves and tunes live TV channels (Sparkle TV / Android TV TvProvider) or launches
 * OTT streaming apps (Vidio, RCTI+, Vision+, Netflix, Viu, YouTube, etc.) automatically.
 * Used by both TV Show Reminders (auto-switch at showtime) and Gemini AI Agent.
 */
final class ChannelAutoTuner {
    private static final String TAG = "ChannelAutoTuner";
    private static final String SPARKLE_PKG = "se.hedekonsult.sparkle";
    private static final String PREF_SPARKLE_HISTORY = "sparkle_recent_history";
    private static final String KEY_SPARKLE_HISTORY_JSON = "items_v1";
    private static final String PREF_CHANNEL_DIR = "sparkle_channel_directory_v1";
    private static final String KEY_DIR_MAP = "uri_by_title";
    private static final int MAX_DIR_ENTRIES = 160;

    private static final Uri PROGRAMS_URI = Uri.parse("content://android.media.tv/preview_program");
    private static final Uri CHANNELS_URI = Uri.parse("content://android.media.tv/channel");

    static final class TuneResult {
        final boolean ok;
        final boolean exactChannel;
        final String targetName;
        final String message;

        TuneResult(boolean ok, boolean exactChannel, String targetName, String message) {
            this.ok = ok;
            this.exactChannel = exactChannel;
            this.targetName = targetName;
            this.message = message;
        }
    }

    private static final class ChannelEntry {
        final String title;
        final String pkg;
        final String intentUri;
        final long tifChannelId;

        ChannelEntry(String title, String pkg, String intentUri, long tifChannelId) {
            this.title = title == null ? "" : title.trim();
            this.pkg = pkg == null ? "" : pkg.trim();
            this.intentUri = intentUri == null ? "" : intentUri.trim();
            this.tifChannelId = tifChannelId;
        }
    }

    private ChannelAutoTuner() {}

    /**
     * Remembers Sparkle TV channel titles -> intentUris persistently (up to 160 channels)
     * so auto-switch works even for channels that scrolled out of the top 20 recent row.
     */
    static void rememberSparkleChannels(Context ctx, List<TvChannels.Program> programs) {
        if (ctx == null || programs == null || programs.isEmpty()) return;
        try {
            SharedPreferences prefs = ctx.getApplicationContext()
                    .getSharedPreferences(PREF_CHANNEL_DIR, Context.MODE_PRIVATE);
            JSONObject map;
            String raw = prefs.getString(KEY_DIR_MAP, "");
            if (raw != null && !raw.isEmpty()) {
                map = new JSONObject(raw);
            } else {
                map = new JSONObject();
            }
            boolean changed = false;
            for (TvChannels.Program p : programs) {
                if (p == null || p.title == null || p.title.trim().isEmpty()) continue;
                if (p.intentUri == null || p.intentUri.trim().isEmpty()) continue;
                String title = p.title.trim();
                String prev = map.optString(title, "");
                if (!p.intentUri.equals(prev)) {
                    map.put(title, p.intentUri);
                    changed = true;
                }
            }
            if (!changed) return;
            // Cap directory size cleanly
            if (map.length() > MAX_DIR_ENTRIES) {
                JSONObject trimmed = new JSONObject();
                List<String> keys = new ArrayList<>();
                Iterator<String> it = map.keys();
                while (it.hasNext()) keys.add(it.next());
                int start = Math.max(0, keys.size() - MAX_DIR_ENTRIES);
                for (int i = start; i < keys.size(); i++) {
                    String k = keys.get(i);
                    trimmed.put(k, map.optString(k, ""));
                }
                map = trimmed;
            }
            prefs.edit().putString(KEY_DIR_MAP, map.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    /**
     * Tunes directly to the requested TV channel or OTT streaming app.
     */
    static TuneResult tune(Context ctx, String rawChannel) {
        if (ctx == null || rawChannel == null || rawChannel.trim().isEmpty()) {
            return new TuneResult(false, false, "", "Nama channel kosong");
        }
        Context appCtx = ctx.getApplicationContext();
        String query = rawChannel.trim();
        String qNorm = normalize(query);
        Log.i(TAG, "Auto-tuning target='" + query + "' (norm=" + qNorm + ")");

        // 1. Explicit OTT app names (e.g., "Netflix", "Vidio", "RCTI+", "Vision+", "Viu", "YouTube")
        String explicitOttPkg = explicitOttAppPackage(qNorm);
        if (explicitOttPkg != null) {
            if (launchPackage(appCtx, explicitOttPkg)) {
                String lbl = appLabel(appCtx, explicitOttPkg, query);
                return new TuneResult(true, true, lbl, "Membuka aplikasi " + lbl);
            }
        }

        // 2. Live TV channel resolution from TvProvider preview_program + persistent Sparkle directory + TIF channels
        List<ChannelEntry> catalog = loadChannelCatalog(appCtx);
        ChannelEntry best = findBestChannel(catalog, query);
        if (best != null) {
            if (launchChannelEntry(appCtx, best)) {
                Log.i(TAG, "Tuned exact channel: " + best.title + " (" + best.pkg + ")");
                return new TuneResult(true, true, best.title, "Pindah otomatis ke " + best.title);
            }
        }

        // 3. Fallback: match any installed app (e.g. RCTI+ when RCTI wasn't in Sparkle yet, or Disney+, Max, etc.)
        String matchedPkg = resolveInstalledAppPackage(appCtx, query);
        if (matchedPkg != null && launchPackage(appCtx, matchedPkg)) {
            String lbl = appLabel(appCtx, matchedPkg, query);
            Log.i(TAG, "Launched matched OTT app: " + lbl + " (" + matchedPkg + ")");
            return new TuneResult(true, true, lbl, "Membuka " + lbl);
        }

        // 4. Final fallback: open Sparkle TV directly + trigger Accessibility auto-search if available!
        if (launchPackage(appCtx, SPARKLE_PKG)) {
            boolean autoSearchStarted = HomeKeyService.startSparkleChannelSearch(query);
            Log.i(TAG, "Opened Sparkle TV fallback for unindexed channel: " + query
                    + " (autoSearch=" + autoSearchStarted + ")");
            if (autoSearchStarted) {
                return new TuneResult(true, true, query,
                        "Mencari & memindahkan ke " + query + " di Sparkle TV...");
            }
            return new TuneResult(true, false, query,
                    "Membuka Sparkle TV untuk " + query + " (otomatis instan setelah 1x ditonton)");
        }

        return new TuneResult(false, false, query, "Channel/aplikasi \"" + query + "\" tidak ditemukan");
    }

    /** Returns true if this channel is already indexed for instant direct switching. */
    static boolean isInstantChannelAvailable(Context ctx, String rawChannel) {
        if (ctx == null || rawChannel == null || rawChannel.trim().isEmpty()) return false;
        String qNorm = normalize(rawChannel.trim());
        String ott = explicitOttAppPackage(qNorm);
        if (ott != null && hasLaunchablePackage(ctx, ott)) return true;
        return findBestChannel(loadChannelCatalog(ctx.getApplicationContext()), rawChannel.trim()) != null;
    }

    private static List<ChannelEntry> loadChannelCatalog(Context ctx) {
        Map<String, ChannelEntry> unique = new LinkedHashMap<>();

        // A. Live Android TV preview_program (Sparkle TV & other live TV providers)
        ContentResolver cr = ctx.getContentResolver();
        try (Cursor c = cr.query(PROGRAMS_URI,
                new String[]{"package_name", "title", "intent_uri"},
                null, null, null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    String pkg = safe(c, "package_name");
                    String title = safe(c, "title");
                    String uri = safe(c, "intent_uri");
                    if (title.isEmpty() || uri.isEmpty()) continue;
                    // Prefer Sparkle TV & OTT Navigator channels first
                    if (SPARKLE_PKG.equals(pkg) || "studio.scillarium.ottnavigator".equals(pkg)) {
                        String key = "p:" + title.toLowerCase(Locale.ROOT);
                        if (!unique.containsKey(key)) {
                            unique.put(key, new ChannelEntry(title, pkg, uri, -1L));
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        // B. Persistent Sparkle channel directory (up to 160 previously seen channels)
        try {
            SharedPreferences dirPrefs = ctx.getSharedPreferences(PREF_CHANNEL_DIR, Context.MODE_PRIVATE);
            String rawDir = dirPrefs.getString(KEY_DIR_MAP, "");
            if (rawDir != null && !rawDir.isEmpty()) {
                JSONObject obj = new JSONObject(rawDir);
                Iterator<String> it = obj.keys();
                while (it.hasNext()) {
                    String title = it.next();
                    String uri = obj.optString(title, "");
                    if (title == null || title.trim().isEmpty() || uri.isEmpty()) continue;
                    String key = "p:" + title.trim().toLowerCase(Locale.ROOT);
                    if (!unique.containsKey(key)) {
                        unique.put(key, new ChannelEntry(title.trim(), SPARKLE_PKG, uri, -1L));
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        // C. Cached Sparkle Recent Channels history (20 items)
        try {
            SharedPreferences histPrefs = ctx.getSharedPreferences(PREF_SPARKLE_HISTORY, Context.MODE_PRIVATE);
            String rawHist = histPrefs.getString(KEY_SPARKLE_HISTORY_JSON, "");
            if (rawHist != null && !rawHist.isEmpty()) {
                JSONArray arr = new JSONArray(rawHist);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    String title = o.optString("t", "").trim();
                    String uri = o.optString("i", "").trim();
                    if (title.isEmpty() || uri.isEmpty()) continue;
                    String key = "p:" + title.toLowerCase(Locale.ROOT);
                    if (!unique.containsKey(key)) {
                        unique.put(key, new ChannelEntry(title, SPARKLE_PKG, uri, -1L));
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        // D. Android TV TIF Channels table (if Sparkle TV / Live Channels publishes TIF channels)
        try (Cursor c = cr.query(CHANNELS_URI,
                new String[]{"_id", "package_name", "display_name", "type"},
                null, null, null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    String type = safe(c, "type");
                    if ("TYPE_PREVIEW".equals(type)) continue;
                    long id = safeLong(c, "_id");
                    String pkg = safe(c, "package_name");
                    String name = safe(c, "display_name");
                    if (id <= 0 || name.isEmpty()) continue;
                    String key = "c:" + name.toLowerCase(Locale.ROOT);
                    if (!unique.containsKey(key)) {
                        unique.put(key, new ChannelEntry(name, pkg, "", id));
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        return new ArrayList<>(unique.values());
    }

    /** Scores how well a candidate Sparkle TV channel title matches a target channel query (0..100). */
    static int scoreChannelMatch(String query, String candidateTitle) {
        if (query == null || candidateTitle == null) return 0;
        String qClean = cleanChannelName(query);
        String qNorm = normalize(qClean);
        String qRawNorm = normalize(query);
        String tClean = cleanChannelName(candidateTitle);
        String tNorm = normalize(tClean);
        String tRawNorm = normalize(candidateTitle);
        if (qNorm.isEmpty() || tNorm.isEmpty()) return 0;

        boolean queryWantsIndo = qRawNorm.contains("indonesia") || qRawNorm.endsWith("id");
        if ((qRawNorm.contains("cnnindonesia") || qRawNorm.contains("cnbcindonesia"))
                && !tRawNorm.contains("indonesia") && !tRawNorm.contains("id")) {
            return 0;
        }
        if ((qNorm.equals("cnn") || qNorm.equals("cnbc")) && queryWantsIndo && !tRawNorm.contains("indonesia")) {
            return 0;
        }

        if (tNorm.equals(qNorm) || tRawNorm.equals(qRawNorm)) return 100;
        if (aliasMatches(qNorm, tNorm)) return 96;
        if (hasExactWord(tClean, qClean)) return 88;
        if (tNorm.startsWith(qNorm) && qNorm.length() >= 3) return 80;
        if (tNorm.contains(qNorm) && qNorm.length() >= 4) return 72;
        if (qNorm.contains(tNorm) && tNorm.length() >= 4) return 68;
        return 0;
    }

    private static ChannelEntry findBestChannel(List<ChannelEntry> catalog, String query) {
        if (catalog.isEmpty()) return null;
        ChannelEntry best = null;
        int bestScore = 0;

        for (ChannelEntry e : catalog) {
            int score = scoreChannelMatch(query, e.title);
            if (score > 0 && SPARKLE_PKG.equals(e.pkg)) {
                score += 4;
            }
            if (score > bestScore) {
                bestScore = score;
                best = e;
            }
        }
        return bestScore >= 68 ? best : null;
    }

    private static boolean aliasMatches(String qNorm, String tNorm) {
        String[][] groups = {
                {"trans7", "transseven", "transtujuh"},
                {"transtv", "trans"},
                {"metrotv", "metro"},
                {"tvone", "tv1"},
                {"inews", "inewstv"},
                {"kompastv", "kompas"},
                {"mnctv", "mnc"},
                {"gtv", "globaltv"},
                {"rtv", "rajawalitv"},
                {"btv", "beritasatu"},
                {"moji", "mojitv", "ochannel"},
                {"net", "nettv", "mdtv"},
                {"daaitv", "daai"},
                {"cnnindonesia", "cnnid"},
                {"cnbcindonesia", "cnbcid"},
                {"tvri", "tvrinasional"},
                {"tvrisport", "tvrisports"},
                {"beinsports1", "bein1", "beinsport1"},
                {"beinsports2", "bein2", "beinsport2"},
                {"beinsports3", "bein3", "beinsport3"},
                {"spotv", "spotv1"},
                {"spotv2", "spotvtwo"}
        };
        for (String[] g : groups) {
            boolean hasQ = false, hasT = false;
            for (String a : g) {
                if (a.equals(qNorm)) hasQ = true;
                if (a.equals(tNorm)) hasT = true;
            }
            if (hasQ && hasT) return true;
        }
        return false;
    }

    private static String cleanChannelName(String s) {
        if (s == null) return "";
        String c = s.toLowerCase(Locale.ROOT)
                .replaceAll("^\\s*(?:id|ina|indo|my|sg|uk|us|ch|channel)\\s*[:|\\-\\.]+\\s*", "")
                .replaceAll("\\b(?:uhd|4k|fhd|full\\s*hd|hd|sd|hevc|h265|50fps|60fps|vip|backup|bkp|id)\\b", " ")
                .replaceAll("[\\[\\](){}|•·]", " ")
                .replaceAll("\\s+", " ")
                .trim();
        return c.isEmpty() ? s.trim().toLowerCase(Locale.ROOT) : c;
    }

    private static boolean hasExactWord(String haystack, String needle) {
        if (needle.length() < 2) return false;
        String paddedH = " " + haystack.replaceAll("[^a-z0-9]+", " ").trim() + " ";
        String paddedN = " " + needle.replaceAll("[^a-z0-9]+", " ").trim() + " ";
        return paddedH.contains(paddedN);
    }

    private static String normalize(String s) {
        if (s == null) return "";
        return s.toLowerCase(Locale.ROOT)
                .replace("+", "plus")
                .replaceAll("[^a-z0-9]", "");
    }

    private static boolean launchChannelEntry(Context ctx, ChannelEntry entry) {
        try {
            Intent intent = null;
            if (!entry.intentUri.isEmpty()) {
                if (entry.intentUri.startsWith("intent:")) {
                    intent = Intent.parseUri(entry.intentUri, Intent.URI_INTENT_SCHEME);
                } else {
                    intent = new Intent(Intent.ACTION_VIEW, Uri.parse(entry.intentUri));
                    if (!entry.pkg.isEmpty()) intent.setPackage(entry.pkg);
                }
            } else if (entry.tifChannelId > 0) {
                // TIF channels (e.g. PVR Live / Android TV Live Channels) are opened via ACTION_VIEW
                // on the TvContract channel URI without setting the TvInputService package name.
                Uri chUri = TvContract.buildChannelUri(entry.tifChannelId);
                intent = new Intent(Intent.ACTION_VIEW, chUri);
                if (hasActivityForIntent(ctx, new Intent(Intent.ACTION_VIEW, chUri).setPackage("com.google.android.tv"))) {
                    intent.setPackage("com.google.android.tv");
                }
            }
            if (intent == null) return false;
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            return startActivitySafe(ctx, intent);
        } catch (Throwable t) {
            Log.w(TAG, "launchChannelEntry failed for " + entry.title + ": " + t);
            return false;
        }
    }

    private static boolean hasActivityForIntent(Context ctx, Intent intent) {
        try {
            return intent.resolveActivity(ctx.getPackageManager()) != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String explicitOttAppPackage(String qNorm) {
        if (qNorm.equals("netflix")) return "com.netflix.ninja";
        if (qNorm.equals("vidio")) return "com.vidio.android.tv";
        if (qNorm.equals("rctiplus")) return "com.rctiplus.atv";
        if (qNorm.equals("vision") || qNorm.equals("visionplus")) return "id.visionplus.android.atv";
        if (qNorm.equals("viu")) return "com.vuclip.viu.tv";
        if (qNorm.equals("youtube") || qNorm.equals("yt")) return "com.google.android.youtube.tv";
        if (qNorm.equals("tizentube") || qNorm.equals("tizen")) return "io.gh.reisxd.tizentube.cobalt";
        if (qNorm.equals("spotify")) return "com.spotify.tv.android";
        if (qNorm.equals("bstation") || qNorm.equals("bilibili")) return "com.bstar.intl.tv";
        if (qNorm.equals("moviebox") || qNorm.equals("mbox")) return "com.community.mbox.tv";
        if (qNorm.equals("disney") || qNorm.equals("disneyplus") || qNorm.equals("hotstar")) return "in.startv.hotstar";
        if (qNorm.equals("prime") || qNorm.equals("primevideo") || qNorm.equals("amazonprime")) return "com.amazon.amazonvideo.livingroom";
        if (qNorm.equals("max") || qNorm.equals("hbomax") || qNorm.equals("hbo")) return "com.wbd.stream";
        if (qNorm.equals("appletv") || qNorm.equals("appletvplus")) return "com.apple.atve.androidtv.appletv";
        if (qNorm.equals("wetv")) return "com.tencent.qqlivei18n.tv";
        if (qNorm.equals("iqiyi")) return "com.iqiyi.i18n.tv";
        if (qNorm.equals("ottnavigator") || qNorm.equals("ott")) return "studio.scillarium.ottnavigator";
        if (qNorm.equals("sparkle") || qNorm.equals("sparkletv")) return SPARKLE_PKG;
        return null;
    }

    private static String resolveInstalledAppPackage(Context ctx, String query) {
        String qNorm = normalize(query);
        if (qNorm.equals("rcti")) {
            if (hasLaunchablePackage(ctx, "com.rctiplus.atv")) return "com.rctiplus.atv";
        }
        PackageManager pm = ctx.getPackageManager();
        Intent[] queries = {
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER),
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        };
        String bestPkg = null;
        int bestScore = 0;
        for (Intent q : queries) {
            try {
                List<ResolveInfo> infos = pm.queryIntentActivities(q, 0);
                if (infos == null) continue;
                for (ResolveInfo ri : infos) {
                    if (ri.activityInfo == null) continue;
                    String pkg = ri.activityInfo.packageName;
                    if (pkg == null || pkg.equals(ctx.getPackageName())) continue;
                    CharSequence cs = ri.loadLabel(pm);
                    String lbl = cs == null ? "" : cs.toString().trim();
                    String ln = normalize(lbl);
                    int score = 0;
                    if (ln.equals(qNorm)) score = 100;
                    else if (ln.startsWith(qNorm) && qNorm.length() >= 3) score = 85;
                    else if (ln.contains(qNorm) && qNorm.length() >= 4) score = 70;
                    if (score > bestScore) {
                        bestScore = score;
                        bestPkg = pkg;
                    }
                }
            } catch (Throwable ignored) {}
        }
        return bestPkg;
    }

    private static boolean hasLaunchablePackage(Context ctx, String pkg) {
        PackageManager pm = ctx.getPackageManager();
        return pm.getLeanbackLaunchIntentForPackage(pkg) != null
                || pm.getLaunchIntentForPackage(pkg) != null;
    }

    private static boolean launchPackage(Context ctx, String pkg) {
        try {
            PackageManager pm = ctx.getPackageManager();
            Intent i = pm.getLeanbackLaunchIntentForPackage(pkg);
            if (i == null) i = pm.getLaunchIntentForPackage(pkg);
            if (i == null) return false;
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            return startActivitySafe(ctx, i);
        } catch (Throwable t) {
            Log.w(TAG, "launchPackage failed for " + pkg + ": " + t);
            return false;
        }
    }

    private static boolean startActivitySafe(Context ctx, Intent intent) {
        try {
            ctx.startActivity(intent);
            return true;
        } catch (Throwable first) {
            try {
                if (HomeKeyService.running != null) {
                    HomeKeyService.running.startActivity(intent);
                    return true;
                }
            } catch (Throwable ignored) {}
            try {
                if (InputKeyService.running != null) {
                    InputKeyService.running.startActivity(intent);
                    return true;
                }
            } catch (Throwable ignored) {}
            Log.w(TAG, "startActivitySafe failed: " + first);
            return false;
        }
    }

    private static String appLabel(Context ctx, String pkg, String fallback) {
        try {
            PackageManager pm = ctx.getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static String safe(Cursor c, String col) {
        int i = c.getColumnIndex(col);
        if (i < 0 || c.isNull(i)) return "";
        String v = c.getString(i);
        return v == null ? "" : v.trim();
    }

    private static long safeLong(Cursor c, String col) {
        int i = c.getColumnIndex(col);
        return (i < 0 || c.isNull(i)) ? 0L : c.getLong(i);
    }

    // ---- Adaptive Live TV Channel Directory (Recent + Active App Sources / Playlists) ----
    static final class LiveChannelItem {
        final String num;
        final int numInt;
        final String name;
        final String nameLower;
        final String category; // EPG text (recent) or raw group
        final String group;
        final String sourceId;
        final String sourceLabel;
        final String iconUrl;
        final boolean favorite;
        final String pkg;
        final String uri;
        final long tifId;
        final long watchedMs;

        LiveChannelItem(String num, String name, String category, String pkg, String uri, long tifId, long watchedMs) {
            this(num, name, category, "", "", "", "", false, pkg, uri, tifId, watchedMs);
        }

        LiveChannelItem(String num, String name, String category, String group, String sourceId,
                        String sourceLabel, String iconUrl, boolean favorite,
                        String pkg, String uri, long tifId, long watchedMs) {
            this.num = num == null ? "" : num.trim();
            int ni = Integer.MAX_VALUE;
            try { if (!this.num.isEmpty()) ni = Integer.parseInt(this.num.replaceAll("[^0-9]", "")); } catch (Throwable ignored) {}
            this.numInt = ni;
            this.name = name == null ? "" : name.trim();
            this.nameLower = this.name.toLowerCase(Locale.ROOT);
            this.category = category == null ? "" : category.trim();
            this.group = group == null ? "" : group.trim();
            this.sourceId = sourceId == null ? "" : sourceId.trim();
            this.sourceLabel = sourceLabel == null ? "" : sourceLabel.trim();
            this.iconUrl = iconUrl == null ? "" : iconUrl.trim();
            this.favorite = favorite;
            this.pkg = pkg == null ? "" : pkg.trim();
            this.uri = uri == null ? "" : uri.trim();
            this.tifId = tifId;
            this.watchedMs = watchedMs;
        }
    }

    static final class LiveSourceInfo {
        final String id;
        final String label;
        final String sub;
        final String kind; // "recent" | "all" | "favorites" | "source"
        final int count;

        LiveSourceInfo(String id, String label, String sub, String kind, int count) {
            this.id = id;
            this.label = label;
            this.sub = sub == null ? "" : sub;
            this.kind = kind;
            this.count = count;
        }
    }

    private static final class SparkleDbSnapshot {
        final List<LiveSourceInfo> sources;
        final List<LiveChannelItem> channels;
        final long loadedAtMs;

        SparkleDbSnapshot(List<LiveSourceInfo> sources, List<LiveChannelItem> channels, long loadedAtMs) {
            this.sources = sources;
            this.channels = channels;
            this.loadedAtMs = loadedAtMs;
        }
    }

    private static final Object LIVE_CACHE_LOCK = new Object();
    private static java.lang.ref.SoftReference<List<LiveChannelItem>> liveCacheRef =
            new java.lang.ref.SoftReference<>(null);
    private static long liveCacheAtMs;
    private static String liveCacheSource = "";
    private static java.lang.ref.SoftReference<SparkleDbSnapshot> sparkleDbRef =
            new java.lang.ref.SoftReference<>(null);
    private static long sparkleDbLastTryMs;
    private static final long LIVE_CACHE_TTL_MS = 5L * 60_000L;
    private static final long SPARKLE_DB_TTL_MS = 5L * 60_000L;
    private static final long SPARKLE_DB_RETRY_MS = 60_000L;
    private static final int MAX_FULL_CHANNELS = 1200;

    static List<LiveChannelItem> getAllLiveChannels(Context ctx, boolean forceRefresh) {
        synchronized (LIVE_CACHE_LOCK) {
            long now = System.currentTimeMillis();
            List<LiveChannelItem> cached = liveCacheRef.get();
            if (!forceRefresh && cached != null && !cached.isEmpty() && (now - liveCacheAtMs) < LIVE_CACHE_TTL_MS) {
                return cached;
            }
            String activePkg = resolveActiveLiveTvPkg(ctx.getApplicationContext());
            List<LiveChannelItem> built = loadRecentChannelsFresh(ctx.getApplicationContext(), activePkg);
            liveCacheRef = new java.lang.ref.SoftReference<>(built);
            liveCacheAtMs = now;
            return built;
        }
    }

    static String resolveActiveLiveTvPkg(Context ctx) {
        try {
            String fg = HomeKeyService.getForegroundLiveTvPkg(ctx);
            if (fg != null && !fg.isEmpty()) return fg;
        } catch (Throwable ignored) {}
        try {
            Config cfg = Config.load(ctx);
            if (cfg != null && cfg.liveTvPackage != null && !cfg.liveTvPackage.trim().isEmpty()) {
                return cfg.liveTvPackage.trim();
            }
        } catch (Throwable ignored) {}
        if (hasLaunchablePackage(ctx, SPARKLE_PKG)) return SPARKLE_PKG;
        String[] others = {
                "studio.scillarium.ottnavigator",
                "ar.tvplayer.tv",
                "com.televizo.app",
                "com.google.android.tv",
                "com.android.tv",
                "com.nst.iptvsmarterstvbox"
        };
        for (String p : others) {
            if (hasLaunchablePackage(ctx, p)) return p;
        }
        return "";
    }

    private static List<LiveChannelItem> loadRecentChannelsFresh(Context ctx, String preferredPkg) {
        List<LiveChannelItem> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        String srcLabel = "";
        ContentResolver cr = ctx.getContentResolver();

        String prefPkg = preferredPkg == null ? "" : preferredPkg.trim();
        List<String> tryPkgs = new ArrayList<>();
        if (!prefPkg.isEmpty()) tryPkgs.add(prefPkg);
        if (!tryPkgs.contains(SPARKLE_PKG)) tryPkgs.add(SPARKLE_PKG);

        // 1. Primary: Active Live TV app preview_program rows (exact same order as Home Recent Channels!)
        for (String targetPkg : tryPkgs) {
            List<RecentRow> rows = new ArrayList<>();
            try (Cursor c = cr.query(PROGRAMS_URI,
                    new String[]{"_id", "package_name", "title", "short_description", "episode_title", "intent_uri", "weight"},
                    null, null, null)) {
                if (c != null) {
                    while (c.moveToNext()) {
                        String pkg = safe(c, "package_name");
                        if (!targetPkg.equals(pkg)) continue;
                        String title = safe(c, "title");
                        String intentUri = safe(c, "intent_uri");
                        if (title.isEmpty() || intentUri.isEmpty()) continue;
                        String ep = safe(c, "episode_title");
                        String sd = safe(c, "short_description");
                        String rawEpg = !ep.isEmpty() ? ep : sd;
                        rows.add(new RecentRow(safeLong(c, "_id"), safeInt(c, "weight"),
                                title, rawEpg, pkg, intentUri));
                    }
                }
            } catch (Throwable ignored) {}
            if (!rows.isEmpty()) {
                java.util.Collections.sort(rows, (a, b) -> {
                    int cmp = Integer.compare(b.weight, a.weight);
                    return cmp != 0 ? cmp : Long.compare(b.id, a.id);
                });
                int idx = 1;
                for (RecentRow r : rows) {
                    String k = normalize(r.title);
                    if (k.isEmpty()) k = r.intentUri;
                    if (!seen.add(k)) continue;
                    out.add(new LiveChannelItem(String.valueOf(idx++), r.title, r.epg, "Recent",
                            "recent", appLabel(ctx, r.pkg, "Live TV"), "", false, r.pkg, r.intentUri, -1L, r.weight));
                    if (out.size() >= 30) break;
                }
                srcLabel = "Recent Channels · " + appLabel(ctx, targetPkg, "Live TV");
                break;
            }
        }

        // Merge persisted Sparkle recent history (only when Sparkle is active or list is still empty)
        if (prefPkg.isEmpty() || SPARKLE_PKG.equals(prefPkg) || out.isEmpty()) {
            try {
                String saved = ctx.getSharedPreferences(PREF_SPARKLE_HISTORY, Context.MODE_PRIVATE)
                        .getString(KEY_SPARKLE_HISTORY_JSON, "");
                if (saved != null && !saved.isEmpty()) {
                    JSONArray arr = new JSONArray(saved);
                    int idx = out.size() + 1;
                    for (int i = 0; i < arr.length() && out.size() < 30; i++) {
                        JSONObject o = arr.optJSONObject(i);
                        if (o == null) continue;
                        String t = o.optString("t", "").trim();
                        String uri = o.optString("i", "").trim();
                        if (t.isEmpty() || uri.isEmpty()) continue;
                        String k = normalize(t);
                        if (k.isEmpty()) k = uri;
                        if (!seen.add(k)) continue;
                        out.add(new LiveChannelItem(String.valueOf(idx++), t, "", "Recent",
                                "recent", "Sparkle TV", "", false, SPARKLE_PKG, uri, -1L, 1L));
                    }
                    if (srcLabel.isEmpty() && !out.isEmpty()) {
                        srcLabel = "Recent Channels · Sparkle TV";
                    }
                }
            } catch (Throwable ignored) {}
        }

        // 2. Fallback for other TVs/STBs without preview_program rows: TIF channels (prioritizing active Live TV app)
        if (out.isEmpty()) {
            List<LiveChannelItem> tif = loadTifChannels(ctx, prefPkg);
            if (!tif.isEmpty()) {
                for (LiveChannelItem it : tif) {
                    if (out.size() >= 40) break;
                    out.add(it);
                }
                String lbl = prefPkg.isEmpty() ? "Android Live TV" : appLabel(ctx, prefPkg, "Android Live TV");
                srcLabel = lbl;
            }
        }

        liveCacheSource = srcLabel.isEmpty() ? "Recent Channels TV" : srcLabel;
        return out;
    }

    private static List<LiveChannelItem> loadTifChannels(Context ctx, String preferredPkg) {
        List<LiveChannelItem> pref = new ArrayList<>();
        List<LiveChannelItem> others = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        ContentResolver cr = ctx.getContentResolver();
        try (Cursor c = cr.query(CHANNELS_URI,
                new String[]{"_id", "package_name", "display_number", "display_name", "type"},
                null, null, null)) {
            if (c != null) {
                int idx = 1;
                while (c.moveToNext() && (pref.size() + others.size()) < MAX_FULL_CHANNELS) {
                    String type = safe(c, "type");
                    if ("TYPE_PREVIEW".equals(type)) continue;
                    long id = safeLong(c, "_id");
                    String pkg = safe(c, "package_name");
                    String num = safe(c, "display_number");
                    String name = safe(c, "display_name");
                    if (id <= 0 || name.isEmpty()) continue;
                    if (!seen.add("tif:" + id)) continue;
                    String appLbl = pkg.isEmpty() ? "Android Live TV" : appLabel(ctx, pkg, pkg);
                    LiveChannelItem item = new LiveChannelItem(
                            num.isEmpty() ? String.valueOf(idx++) : num,
                            name, "", "", "tif:" + pkg, appLbl, "", false, pkg, "", id, 0L);
                    if (preferredPkg != null && !preferredPkg.isEmpty() && preferredPkg.equals(pkg)) {
                        pref.add(item);
                    } else {
                        others.add(item);
                    }
                }
            }
        } catch (Throwable ignored) {}
        pref.addAll(others);
        return pref;
    }

    private static List<LiveChannelItem> loadSavedDirectoryChannels(Context ctx, Map<String, ChannelEntry> instantLookup) {
        List<LiveChannelItem> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        try {
            String raw = ctx.getSharedPreferences(PREF_CHANNEL_DIR, Context.MODE_PRIVATE)
                    .getString(KEY_DIR_MAP, "");
            if (raw != null && !raw.isEmpty()) {
                JSONObject obj = new JSONObject(raw);
                Iterator<String> it = obj.keys();
                int idx = 1;
                while (it.hasNext() && out.size() < 300) {
                    String t = it.next();
                    String uri = obj.optString(t, "");
                    if (t == null || t.trim().isEmpty() || uri.isEmpty()) continue;
                    String k = normalize(t);
                    if (!seen.add(k)) continue;
                    out.add(new LiveChannelItem(String.valueOf(idx++), t.trim(), "", "",
                            "dir:sparkle", "Sparkle TV", "", false, SPARKLE_PKG, uri, -1L, 0L));
                    if (instantLookup != null && !instantLookup.containsKey(k)) {
                        instantLookup.put(k, new ChannelEntry(t.trim(), SPARKLE_PKG, uri, -1L));
                    }
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static Map<String, ChannelEntry> buildInstantLookup(Context ctx) {
        Map<String, ChannelEntry> map = new LinkedHashMap<>();
        List<ChannelEntry> catalog = loadChannelCatalog(ctx);
        for (ChannelEntry e : catalog) {
            String k = normalize(e.title);
            if (!k.isEmpty() && !map.containsKey(k)) {
                map.put(k, e);
            }
        }
        return map;
    }

    /**
     * Reads Sparkle TV's local SQLite database read-only via root (su -c) when available,
     * dynamically discovering playlists/sources (e.g. "Home TV / Xtream Codes"), favorites,
     * categories, and channels without hardcoding brittle table names.
     */
    private static SparkleDbSnapshot loadSparkleDbSnapshot(Context ctx, boolean forceRefresh) {
        synchronized (LIVE_CACHE_LOCK) {
            long now = System.currentTimeMillis();
            SparkleDbSnapshot cached = sparkleDbRef.get();
            if (!forceRefresh && cached != null && (now - cached.loadedAtMs) < SPARKLE_DB_TTL_MS) {
                return cached;
            }
            if (!forceRefresh && cached == null && (now - sparkleDbLastTryMs) < SPARKLE_DB_RETRY_MS && sparkleDbLastTryMs > 0L) {
                return null;
            }
            sparkleDbLastTryMs = now;
            SparkleDbSnapshot fresh = readSparkleDbViaRoot(ctx);
            if (fresh != null && !fresh.channels.isEmpty()) {
                sparkleDbRef = new java.lang.ref.SoftReference<>(fresh);
                return fresh;
            }
            return cached;
        }
    }

    private static String runSuOutput(String cmd) {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            try (java.io.InputStream is = p.getInputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = is.read(buf)) != -1) bos.write(buf, 0, n);
            }
            p.waitFor();
            return new String(bos.toByteArray(), java.nio.charset.StandardCharsets.UTF_8).trim();
        } catch (Throwable ignored) {
            return "";
        } finally {
            if (p != null) {
                try { p.destroy(); } catch (Throwable ignored) {}
            }
        }
    }

    private static SparkleDbSnapshot readSparkleDbViaRoot(Context ctx) {
        java.io.File dir = ctx.getCacheDir();
        String tmpPath = new java.io.File(dir, "sparkle_ro_tmp.db").getAbsolutePath();
        String tmpWal = tmpPath + "-wal";
        String tmpShm = tmpPath + "-shm";
        android.database.sqlite.SQLiteDatabase db = null;
        try {
            String ls = runSuOutput("ls -1 /data/data/" + SPARKLE_PKG + "/databases/ 2>/dev/null");
            if (ls.isEmpty()) return null;
            String bestDb = "";
            for (String line : ls.split("\\n")) {
                String f = line.trim();
                if (f.isEmpty() || f.endsWith("-wal") || f.endsWith("-shm") || f.endsWith("-journal")) continue;
                String low = f.toLowerCase(Locale.ROOT);
                if (low.contains("google") || low.contains("firebase") || low.contains("gms")
                        || low.contains("crash") || low.contains("workdb") || low.contains("analytics")
                        || low.contains("admob") || low.contains("billing")) continue;
                if (bestDb.isEmpty() || low.contains("sparkle") || low.contains("tv") || low.contains("channel")
                        || low.contains("iptv") || low.contains("main") || low.contains("app")) {
                    bestDb = f;
                    if (low.contains("sparkle") || low.contains("tv") || low.contains("iptv")) break;
                }
            }
            if (bestDb.isEmpty()) return null;

            String src = "/data/data/" + SPARKLE_PKG + "/databases/" + bestDb;
            int uid = android.os.Process.myUid();
            String copyCmd = "rm -f '" + tmpPath + "' '" + tmpWal + "' '" + tmpShm + "'"
                    + " && cp '" + src + "' '" + tmpPath + "'"
                    + " && ([ -f '" + src + "-wal' ] && cp '" + src + "-wal' '" + tmpWal + "' || true)"
                    + " && ([ -f '" + src + "-shm' ] && cp '" + src + "-shm' '" + tmpShm + "' || true)"
                    + " && chown " + uid + ":" + uid + " '" + tmpPath + "' 2>/dev/null || true"
                    + " && chmod 600 '" + tmpPath + "' 2>/dev/null || true"
                    + " && ([ -f '" + tmpWal + "' ] && chmod 600 '" + tmpWal + "' || true)"
                    + " && ([ -f '" + tmpShm + "' ] && chmod 600 '" + tmpShm + "' || true)";
            runSuOutput(copyCmd);

            java.io.File tf = new java.io.File(tmpPath);
            if (!tf.exists() || tf.length() < 4096) return null;

            db = android.database.sqlite.SQLiteDatabase.openDatabase(
                    tmpPath, null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY);

            List<String> tables = new ArrayList<>();
            try (Cursor c = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null)) {
                while (c.moveToNext()) {
                    String tn = c.getString(0);
                    if (tn == null || tn.startsWith("sqlite_") || tn.startsWith("android_") || tn.startsWith("room_")) continue;
                    tables.add(tn);
                }
            }

            // Collect columns per table
            Map<String, Set<String>> tableCols = new LinkedHashMap<>();
            for (String tn : tables) {
                Set<String> cols = new HashSet<>();
                try (Cursor c = db.rawQuery("PRAGMA table_info(\"" + tn.replace("\"", "\"\"") + "\")", null)) {
                    while (c.moveToNext()) {
                        String cn = c.getString(1);
                        if (cn != null) cols.add(cn.toLowerCase(Locale.ROOT));
                    }
                } catch (Throwable ignored) {}
                tableCols.put(tn, cols);
            }

            // 1. Detect sources / playlists table
            Map<String, LiveSourceInfo> sourceById = new LinkedHashMap<>();
            for (Map.Entry<String, Set<String>> e : tableCols.entrySet()) {
                String tn = e.getKey();
                String low = tn.toLowerCase(Locale.ROOT);
                Set<String> cols = e.getValue();
                if (!(low.contains("source") || low.contains("playlist") || low.contains("provider") || low.contains("account"))) {
                    continue;
                }
                String idCol = firstCol(cols, "_id", "id", "source_id", "playlist_id");
                String nameCol = firstCol(cols, "display_name", "name", "title", "label");
                String typeCol = firstCol(cols, "type", "source_type", "protocol", "format", "provider_type");
                if (idCol == null || nameCol == null) continue;
                try (Cursor c = db.query(tn, typeCol != null ? new String[]{idCol, nameCol, typeCol} : new String[]{idCol, nameCol},
                        null, null, null, null, null)) {
                    while (c.moveToNext()) {
                        String sid = safe(c, idCol);
                        String nm = safe(c, nameCol);
                        if (sid.isEmpty() || nm.isEmpty()) continue;
                        String rawType = typeCol != null ? safe(c, typeCol) : "";
                        String sub = prettySourceType(rawType);
                        sourceById.put(sid, new LiveSourceInfo("sparkle:src:" + sid, nm, sub, "source", 0));
                    }
                } catch (Throwable ignored) {}
                if (!sourceById.isEmpty()) break;
            }

            // 2. Detect optional category/group lookup table
            Map<String, String> groupById = new LinkedHashMap<>();
            for (Map.Entry<String, Set<String>> e : tableCols.entrySet()) {
                String tn = e.getKey();
                String low = tn.toLowerCase(Locale.ROOT);
                Set<String> cols = e.getValue();
                if (!(low.contains("group") || low.contains("categor") || low.contains("genre"))) continue;
                if (low.contains("channel") && low.contains("cross")) continue;
                String idCol = firstCol(cols, "_id", "id", "group_id", "category_id");
                String nameCol = firstCol(cols, "display_name", "name", "title", "label");
                if (idCol == null || nameCol == null) continue;
                try (Cursor c = db.query(tn, new String[]{idCol, nameCol}, null, null, null, null, null)) {
                    while (c.moveToNext()) {
                        String gid = safe(c, idCol);
                        String gnm = safe(c, nameCol);
                        if (!gid.isEmpty() && !gnm.isEmpty()) groupById.put(gid, gnm);
                    }
                } catch (Throwable ignored) {}
                if (!groupById.isEmpty()) break;
            }

            // 3. Detect main channels table
            String chTable = null;
            int bestChScore = 0;
            for (Map.Entry<String, Set<String>> e : tableCols.entrySet()) {
                String tn = e.getKey();
                String low = tn.toLowerCase(Locale.ROOT);
                if (low.contains("program") || low.contains("epg") || low.contains("record")
                        || low.contains("schedule") || low.contains("timer") || low.contains("fts")) continue;
                Set<String> cols = e.getValue();
                String nameCol = firstCol(cols, "display_name", "name", "title", "channel_name");
                if (nameCol == null) continue;
                int score = 0;
                if (low.equals("channel") || low.equals("channels")) score += 60;
                else if (low.contains("channel")) score += 40;
                else if (low.contains("stream")) score += 20;
                if (firstCol(cols, "logo", "logo_url", "icon", "icon_url", "tvg_logo", "image_url", "thumbnail") != null) score += 15;
                if (firstCol(cols, "source_id", "playlist_id", "provider_id", "account_id") != null) score += 20;
                if (firstCol(cols, "is_favorite", "favorite", "fav", "starred") != null) score += 10;
                if (firstCol(cols, "display_number", "number", "channel_number", "num", "lcn") != null) score += 10;
                if (score > bestChScore) {
                    bestChScore = score;
                    chTable = tn;
                }
            }
            if (chTable == null || bestChScore < 35) return null;

            Set<String> cols = tableCols.get(chTable);
            String nameCol = firstCol(cols, "display_name", "name", "title", "channel_name");
            String numCol = firstCol(cols, "display_number", "number", "channel_number", "num", "lcn");
            String logoCol = firstCol(cols, "logo", "logo_url", "icon", "icon_url", "tvg_logo", "image_url", "thumbnail");
            String srcCol = firstCol(cols, "source_id", "playlist_id", "provider_id", "account_id");
            String grpCol = firstCol(cols, "group_title", "group_name", "category_name", "category", "group", "genre", "group_id", "category_id");
            String favCol = firstCol(cols, "is_favorite", "favorite", "fav", "starred");
            String hiddenCol = firstCol(cols, "hidden", "is_hidden", "disabled", "deleted");

            List<String> proj = new ArrayList<>();
            proj.add(nameCol);
            if (numCol != null) proj.add(numCol);
            if (logoCol != null) proj.add(logoCol);
            if (srcCol != null) proj.add(srcCol);
            if (grpCol != null) proj.add(grpCol);
            if (favCol != null) proj.add(favCol);
            if (hiddenCol != null) proj.add(hiddenCol);

            Map<String, ChannelEntry> instantLookup = buildInstantLookup(ctx);
            List<LiveChannelItem> channels = new ArrayList<>();
            Map<String, Integer> countBySource = new LinkedHashMap<>();
            try (Cursor c = db.query(chTable, proj.toArray(new String[0]), null, null, null, null, null)) {
                int idx = 1;
                while (c.moveToNext() && channels.size() < MAX_FULL_CHANNELS) {
                    if (hiddenCol != null) {
                        int h = safeInt(c, hiddenCol);
                        if (h == 1) continue;
                    }
                    String nm = safe(c, nameCol);
                    if (nm.isEmpty()) continue;
                    String num = numCol != null ? safe(c, numCol) : "";
                    String icon = logoCol != null ? safe(c, logoCol) : "";
                    if (!icon.startsWith("http://") && !icon.startsWith("https://")) icon = "";
                    String sid = srcCol != null ? safe(c, srcCol) : "";
                    String grp = grpCol != null ? safe(c, grpCol) : "";
                    if (!grp.isEmpty() && groupById.containsKey(grp)) {
                        grp = groupById.get(grp);
                    }
                    boolean fav = favCol != null && (safeInt(c, favCol) > 0 || "true".equalsIgnoreCase(safe(c, favCol)));
                    String sIdKey = sid.isEmpty() ? "sparkle:all" : ("sparkle:src:" + sid);
                    LiveSourceInfo sInfo = sourceById.get(sid);
                    String sLabel = sInfo != null ? sInfo.label : "Sparkle TV";

                    String norm = normalize(nm);
                    ChannelEntry hit = instantLookup.get(norm);
                    String directUri = hit != null ? hit.intentUri : "";
                    long tifId = hit != null ? hit.tifChannelId : -1L;

                    channels.add(new LiveChannelItem(
                            num.isEmpty() ? String.valueOf(idx) : num,
                            nm, "", grp, sIdKey, sLabel, icon, fav,
                            SPARKLE_PKG, directUri, tifId, 0L));
                    idx++;
                    countBySource.put(sIdKey, countBySource.getOrDefault(sIdKey, 0) + 1);
                }
            }
            if (channels.isEmpty()) return null;

            List<LiveSourceInfo> builtSources = new ArrayList<>();
            for (LiveSourceInfo s : sourceById.values()) {
                int cnt = countBySource.getOrDefault(s.id, 0);
                if (cnt > 0) {
                    builtSources.add(new LiveSourceInfo(s.id, s.label, s.sub, "source", cnt));
                }
            }
            return new SparkleDbSnapshot(builtSources, channels, System.currentTimeMillis());
        } catch (Throwable t) {
            Log.d(TAG, "Sparkle DB read skipped: " + t.getMessage());
            return null;
        } finally {
            if (db != null) {
                try { db.close(); } catch (Throwable ignored) {}
            }
            try { new java.io.File(tmpPath).delete(); } catch (Throwable ignored) {}
            try { new java.io.File(tmpWal).delete(); } catch (Throwable ignored) {}
            try { new java.io.File(tmpShm).delete(); } catch (Throwable ignored) {}
        }
    }

    private static String firstCol(Set<String> cols, String... names) {
        for (String n : names) {
            if (cols.contains(n.toLowerCase(Locale.ROOT))) return n;
        }
        return null;
    }

    private static String prettySourceType(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String l = raw.toLowerCase(Locale.ROOT);
        if (l.contains("xtream") || l.contains("xc")) return "Xtream Codes";
        if (l.contains("m3u") || l.contains("playlist")) return "Playlist M3U";
        if (l.contains("stalker") || l.contains("ministra") || l.contains("mag")) return "Stalker Portal";
        if (l.contains("hdhomerun")) return "HDHomeRun";
        if (l.contains("jellyfin")) return "Jellyfin";
        if (l.contains("plex")) return "Plex";
        if (l.contains("tvheadend")) return "TVHeadend";
        if (l.matches("\\d+")) return "";
        return raw.length() > 24 ? raw.substring(0, 24) : raw;
    }

    private static final class RecentRow {
        final long id;
        final int weight;
        final String title;
        final String epg;
        final String pkg;
        final String intentUri;
        RecentRow(long id, int weight, String title, String epg, String pkg, String intentUri) {
            this.id = id;
            this.weight = weight;
            this.title = title;
            this.epg = epg;
            this.pkg = pkg;
            this.intentUri = intentUri;
        }
    }

    private static int safeInt(Cursor c, String col) {
        int i = c.getColumnIndex(col);
        return (i < 0 || c.isNull(i)) ? 0 : c.getInt(i);
    }

    static JSONObject queryLiveChannelsJson(Context ctx, String query, String category, int offset, int limit, boolean refresh) {
        return queryLiveChannelsJson(ctx, query, "recent", "", category, offset, limit, refresh);
    }

    static JSONObject queryLiveChannelsJson(Context ctx, String query, String mode, String sourceId,
                                            String category, int offset, int limit, boolean refresh) {
        JSONObject res = new JSONObject();
        try {
            Context appCtx = ctx.getApplicationContext();
            String activePkg = resolveActiveLiveTvPkg(appCtx);
            String activeAppLbl = activePkg.isEmpty() ? "Live TV" : appLabel(appCtx, activePkg, "Live TV");

            String reqMode = mode == null ? "recent" : mode.trim().toLowerCase(Locale.ROOT);
            String reqSrc = sourceId == null ? "" : sourceId.trim();
            String reqCat = category == null ? "" : category.trim();

            List<LiveChannelItem> recent = loadRecentChannelsFresh(appCtx, activePkg);
            boolean useSparkle = activePkg.isEmpty() || SPARKLE_PKG.equals(activePkg);
            SparkleDbSnapshot sdb = null;
            List<LiveChannelItem> tifAll = Collections.emptyList();
            List<LiveChannelItem> dirAll = Collections.emptyList();

            // Load full source catalog when browsing non-recent OR to advertise available sources smoothly
            if (useSparkle) {
                sdb = loadSparkleDbSnapshot(appCtx, refresh && !"recent".equals(reqMode));
            }
            if (sdb == null) {
                tifAll = loadTifChannels(appCtx, activePkg);
                if (useSparkle) {
                    dirAll = loadSavedDirectoryChannels(appCtx, null);
                }
            }

            // Build adaptive sources switcher list matching the device's Live TV app!
            List<LiveSourceInfo> sources = new ArrayList<>();
            sources.add(new LiveSourceInfo("recent", "Recent", activeAppLbl, "recent", recent.size()));

            List<LiveChannelItem> fullPool = new ArrayList<>();
            int favCount = 0;
            if (sdb != null && !sdb.channels.isEmpty()) {
                fullPool.addAll(sdb.channels);
                for (LiveChannelItem it : fullPool) if (it.favorite) favCount++;
                sources.add(new LiveSourceInfo("all", "All channels", "Sparkle TV", "all", fullPool.size()));
                if (favCount > 0) {
                    sources.add(new LiveSourceInfo("favorites", "Favorites", "Sparkle TV", "favorites", favCount));
                }
                sources.addAll(sdb.sources);
            } else {
                Set<String> mergedKeys = new HashSet<>();
                for (LiveChannelItem it : recent) {
                    if (mergedKeys.add(normalize(it.name) + "|" + it.pkg)) fullPool.add(it);
                }
                for (LiveChannelItem it : dirAll) {
                    if (mergedKeys.add(normalize(it.name) + "|" + it.pkg)) fullPool.add(it);
                }
                Map<String, List<LiveChannelItem>> byAppSrc = new LinkedHashMap<>();
                for (LiveChannelItem it : tifAll) {
                    if (mergedKeys.add(normalize(it.name) + "|" + it.pkg)) fullPool.add(it);
                    String sk = it.sourceId.isEmpty() ? ("tif:" + it.pkg) : it.sourceId;
                    byAppSrc.computeIfAbsent(sk, k -> new ArrayList<>()).add(it);
                }
                if (fullPool.size() > recent.size() || !tifAll.isEmpty() || !dirAll.isEmpty()) {
                    sources.add(new LiveSourceInfo("all", "All channels", activeAppLbl, "all", fullPool.size()));
                }
                for (Map.Entry<String, List<LiveChannelItem>> e : byAppSrc.entrySet()) {
                    String sLbl = e.getValue().get(0).sourceLabel;
                    sources.add(new LiveSourceInfo(e.getKey(), sLbl, "Live TV", "source", e.getValue().size()));
                }
                if (!dirAll.isEmpty() && byAppSrc.isEmpty()) {
                    sources.add(new LiveSourceInfo("dir:sparkle", "Riwayat Sparkle", "Tersimpan", "source", dirAll.size()));
                }
            }

            // Pick active channel pool
            List<LiveChannelItem> chosen;
            String activeLabel = liveCacheSource;
            if ("all".equals(reqMode)) {
                chosen = fullPool.isEmpty() ? recent : fullPool;
                activeLabel = "All channels · " + (sdb != null ? "Sparkle TV" : activeAppLbl);
            } else if ("favorites".equals(reqMode)) {
                chosen = new ArrayList<>();
                for (LiveChannelItem it : fullPool) if (it.favorite) chosen.add(it);
                activeLabel = "Favorites · " + (sdb != null ? "Sparkle TV" : activeAppLbl);
            } else if ("source".equals(reqMode) && !reqSrc.isEmpty()) {
                chosen = new ArrayList<>();
                String matchedLbl = activeAppLbl;
                for (LiveSourceInfo s : sources) {
                    if (s.id.equals(reqSrc)) {
                        matchedLbl = s.sub.isEmpty() ? s.label : (s.label + " · " + s.sub);
                        break;
                    }
                }
                for (LiveChannelItem it : fullPool) {
                    if (reqSrc.equals(it.sourceId)) chosen.add(it);
                }
                activeLabel = matchedLbl;
            } else {
                reqMode = "recent";
                chosen = recent;
                activeLabel = liveCacheSource;
            }

            // Collect top group/category chips for non-recent views
            Map<String, Integer> catCounts = new LinkedHashMap<>();
            if (!"recent".equals(reqMode)) {
                for (LiveChannelItem it : chosen) {
                    if (!it.group.isEmpty()) {
                        catCounts.put(it.group, catCounts.getOrDefault(it.group, 0) + 1);
                    }
                }
            }
            List<String> topCats = new ArrayList<>(catCounts.keySet());
            if (topCats.size() > 24) topCats = topCats.subList(0, 24);

            LiveEpg epgEngine = LiveEpg.latest();
            String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
            int off = Math.max(0, offset);
            int lim = Math.max(10, Math.min(80, limit));

            List<JSONObject> enriched = new ArrayList<>();
            for (LiveChannelItem it : chosen) {
                if (!reqCat.isEmpty() && !reqCat.equalsIgnoreCase("Semua") && !reqCat.equalsIgnoreCase(it.group)) {
                    continue;
                }
                String curEpg = it.category == null ? "" : it.category.trim();
                String nextEpg = "";
                int progPct = -1;
                if (epgEngine != null) {
                    if (curEpg.isEmpty()) {
                        curEpg = epgEngine.currentShow(it.name);
                    }
                    float pr = epgEngine.currentProgress(it.name);
                    if (pr >= 0f) progPct = Math.round(pr * 100f);
                    List<LiveEpg.ShowSlot> up = epgEngine.upcomingShows(it.name, 2);
                    for (LiveEpg.ShowSlot sl : up) {
                        if (!sl.isLive && sl.title != null && !sl.title.isEmpty()) {
                            nextEpg = sl.timeLabel + " · " + sl.title;
                            break;
                        }
                    }
                }
                if (!q.isEmpty()) {
                    boolean matchName = it.nameLower.contains(q);
                    boolean matchNum = !it.num.isEmpty() && it.num.equals(q);
                    boolean matchEpg = !curEpg.isEmpty() && curEpg.toLowerCase(Locale.ROOT).contains(q);
                    boolean matchGrp = !it.group.isEmpty() && it.group.toLowerCase(Locale.ROOT).contains(q);
                    if (!matchName && !matchNum && !matchEpg && !matchGrp) continue;
                }
                String logoUrl = "/api/ch_logo?name=" + java.net.URLEncoder.encode(it.name, "UTF-8");
                if (!it.iconUrl.isEmpty()) {
                    logoUrl += "&url=" + java.net.URLEncoder.encode(it.iconUrl, "UTF-8");
                }
                boolean lightBg = TvChannelLogos.isLightBgNeeded(appCtx, it.name);
                enriched.add(new JSONObject()
                        .put("num", it.num)
                        .put("name", it.name)
                        .put("cat", it.group.isEmpty() ? activeLabel : it.group)
                        .put("group", it.group)
                        .put("sourceLabel", it.sourceLabel)
                        .put("favorite", it.favorite)
                        .put("epg", curEpg)
                        .put("epgNext", nextEpg)
                        .put("epgProgress", progPct)
                        .put("logoUrl", logoUrl)
                        .put("logoLightBg", lightBg)
                        .put("pkg", it.pkg)
                        .put("uri", it.uri)
                        .put("tifId", it.tifId)
                        .put("watched", "recent".equals(reqMode)));
            }

            int totalMatched = enriched.size();
            int end = Math.min(totalMatched, off + lim);
            JSONArray arr = new JSONArray();
            for (int i = off; i < end; i++) arr.put(enriched.get(i));
            JSONArray srcArr = new JSONArray();
            for (LiveSourceInfo s : sources) {
                srcArr.put(new JSONObject()
                        .put("id", s.id)
                        .put("label", s.label)
                        .put("sub", s.sub)
                        .put("kind", s.kind)
                        .put("count", s.count));
            }
            JSONArray catArr = new JSONArray();
            for (String ct : topCats) catArr.put(ct);

            res.put("ok", true)
                    .put("total", chosen.size())
                    .put("matched", totalMatched)
                    .put("offset", off)
                    .put("hasMore", end < totalMatched)
                    .put("source", activeLabel)
                    .put("mode", reqMode)
                    .put("selectedSource", reqSrc)
                    .put("liveTvPkg", activePkg)
                    .put("liveTvApp", activeAppLbl)
                    .put("sources", srcArr)
                    .put("categories", catArr)
                    .put("channels", arr);
        } catch (Throwable t) {
            try {
                res.put("ok", false).put("msg", "Gagal memuat daftar channel TV").put("channels", new JSONArray());
            } catch (Throwable ignored) {}
        }
        return res;
    }

    static TuneResult tuneDirect(Context ctx, String uri, long tifId, String pkg, String title) {
        if (ctx == null) return new TuneResult(false, false, "", "Context kosong");
        Context appCtx = ctx.getApplicationContext();
        String cleanTitle = title == null ? "" : title.trim();
        String cleanUri = uri == null ? "" : uri.trim();
        String cleanPkg = pkg == null ? "" : pkg.trim();
        if (!cleanUri.isEmpty() || tifId > 0L) {
            ChannelEntry e = new ChannelEntry(cleanTitle, cleanPkg, cleanUri, tifId);
            if (launchChannelEntry(appCtx, e)) {
                return new TuneResult(true, true, cleanTitle,
                        "Pindah ke " + (cleanTitle.isEmpty() ? "channel TV" : cleanTitle));
            }
        }
        if (!cleanTitle.isEmpty()) {
            // If non-Sparkle active TV app requested, check instant catalog then open that app cleanly
            if (!cleanPkg.isEmpty() && !SPARKLE_PKG.equals(cleanPkg)) {
                List<ChannelEntry> catalog = loadChannelCatalog(appCtx);
                ChannelEntry best = findBestChannel(catalog, cleanTitle);
                if (best != null && launchChannelEntry(appCtx, best)) {
                    return new TuneResult(true, true, best.title, "Pindah otomatis ke " + best.title);
                }
                if (launchPackage(appCtx, cleanPkg)) {
                    return new TuneResult(true, false, cleanTitle,
                            "Membuka " + appLabel(appCtx, cleanPkg, "Live TV") + " untuk " + cleanTitle);
                }
            }
            return tune(appCtx, cleanTitle);
        }
        return new TuneResult(false, false, "", "Channel tidak valid");
    }
}
