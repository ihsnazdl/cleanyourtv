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

    // ---- Full Live TV Channel Directory for Web & APK Remote Quick Switcher ----
    static final class LiveChannelItem {
        final String num;
        final int numInt;
        final String name;
        final String nameLower;
        final String category;
        final String pkg;
        final String uri;
        final long tifId;
        final long watchedMs;

        LiveChannelItem(String num, String name, String category, String pkg, String uri, long tifId, long watchedMs) {
            this.num = num == null ? "" : num.trim();
            int ni = Integer.MAX_VALUE;
            try { if (!this.num.isEmpty()) ni = Integer.parseInt(this.num.replaceAll("[^0-9]", "")); } catch (Throwable ignored) {}
            this.numInt = ni;
            this.name = name == null ? "" : name.trim();
            this.nameLower = this.name.toLowerCase(Locale.ROOT);
            this.category = category == null ? "" : category.trim();
            this.pkg = pkg == null ? "" : pkg.trim();
            this.uri = uri == null ? "" : uri.trim();
            this.tifId = tifId;
            this.watchedMs = watchedMs;
        }
    }

    private static final Object LIVE_CACHE_LOCK = new Object();
    private static java.lang.ref.SoftReference<List<LiveChannelItem>> liveCacheRef =
            new java.lang.ref.SoftReference<>(null);
    private static long liveCacheAtMs;
    private static String liveCacheSource = "";
    private static List<String> liveTopCategories = new ArrayList<>();
    private static final long LIVE_CACHE_TTL_MS = 5L * 60_000L;

    static List<LiveChannelItem> getAllLiveChannels(Context ctx, boolean forceRefresh) {
        synchronized (LIVE_CACHE_LOCK) {
            long now = System.currentTimeMillis();
            List<LiveChannelItem> cached = liveCacheRef.get();
            if (!forceRefresh && cached != null && !cached.isEmpty() && (now - liveCacheAtMs) < LIVE_CACHE_TTL_MS) {
                return cached;
            }
            List<LiveChannelItem> built = loadAllLiveChannelsFresh(ctx.getApplicationContext());
            liveCacheRef = new java.lang.ref.SoftReference<>(built);
            liveCacheAtMs = now;
            return built;
        }
    }

    private static List<LiveChannelItem> loadAllLiveChannelsFresh(Context ctx) {
        List<LiveChannelItem> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        String srcLabel = "";

        // 1. Primary: Sparkle TV Recent Channels (EXACT same list & recency order as Home Screen Recent Channels!)
        List<RecentRow> sparkleRows = new ArrayList<>();
        ContentResolver cr = ctx.getContentResolver();
        try (Cursor c = cr.query(PROGRAMS_URI,
                new String[]{"_id", "package_name", "title", "short_description", "episode_title", "intent_uri", "weight"},
                null, null, null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    String pkg = safe(c, "package_name");
                    if (!SPARKLE_PKG.equals(pkg)) continue;
                    String title = safe(c, "title");
                    String intentUri = safe(c, "intent_uri");
                    if (title.isEmpty() || intentUri.isEmpty()) continue;
                    String ep = safe(c, "episode_title");
                    String sd = safe(c, "short_description");
                    String rawEpg = !ep.isEmpty() ? ep : sd;
                    sparkleRows.add(new RecentRow(safeLong(c, "_id"), safeInt(c, "weight"),
                            title, rawEpg, pkg, intentUri));
                }
            }
        } catch (Throwable ignored) {}
        java.util.Collections.sort(sparkleRows, (a, b) -> {
            int cmp = Integer.compare(b.weight, a.weight);
            return cmp != 0 ? cmp : Long.compare(b.id, a.id);
        });
        int idx = 1;
        for (RecentRow r : sparkleRows) {
            String k = normalize(r.title);
            if (k.isEmpty()) k = r.intentUri;
            if (!seen.add(k)) continue;
            out.add(new LiveChannelItem(String.valueOf(idx++), r.title, r.epg, r.pkg, r.intentUri, -1L, r.weight));
            if (out.size() >= 30) break;
        }
        // Merge persisted Sparkle recent history (same SharedPreferences used by TvChannels)
        try {
            String saved = ctx.getSharedPreferences("sparkle_recent_history", Context.MODE_PRIVATE)
                    .getString("items_v1", "");
            if (saved != null && !saved.isEmpty()) {
                JSONArray arr = new JSONArray(saved);
                for (int i = 0; i < arr.length() && out.size() < 30; i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    String t = o.optString("t", "").trim();
                    String uri = o.optString("i", "").trim();
                    if (t.isEmpty() || uri.isEmpty()) continue;
                    String k = normalize(t);
                    if (k.isEmpty()) k = uri;
                    if (!seen.add(k)) continue;
                    out.add(new LiveChannelItem(String.valueOf(idx++), t, "", SPARKLE_PKG, uri, -1L, 1L));
                }
            }
        } catch (Throwable ignored) {}
        if (!out.isEmpty()) srcLabel = "Recent Channels · Sparkle TV";

        // 2. Fallback for other TVs/STBs without Sparkle TV: other Live TV preview_program or Android TV TIF channels
        if (out.isEmpty()) {
            try (Cursor c = cr.query(CHANNELS_URI,
                    new String[]{"_id", "package_name", "display_number", "display_name", "type"},
                    null, null, null)) {
                if (c != null) {
                    while (c.moveToNext() && out.size() < 40) {
                        String type = safe(c, "type");
                        if ("TYPE_PREVIEW".equals(type)) continue;
                        long id = safeLong(c, "_id");
                        String pkg = safe(c, "package_name");
                        String num = safe(c, "display_number");
                        String name = safe(c, "display_name");
                        if (id <= 0 || name.isEmpty()) continue;
                        String k = "tif:" + id;
                        if (!seen.add(k)) continue;
                        out.add(new LiveChannelItem(num.isEmpty() ? String.valueOf(idx++) : num,
                                name, "", pkg, "", id, 0L));
                    }
                    if (!out.isEmpty()) srcLabel = "Android Live TV";
                }
            } catch (Throwable ignored) {}
        }

        liveTopCategories = new ArrayList<>();
        liveCacheSource = srcLabel.isEmpty() ? "Recent Channels TV" : srcLabel;
        return out;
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
        JSONObject res = new JSONObject();
        try {
            // Always load fresh Recent Channels (takes <10ms from TvProvider + SharedPreferences)
            List<LiveChannelItem> all = loadAllLiveChannelsFresh(ctx.getApplicationContext());
            LiveEpg epgEngine = LiveEpg.latest();
            String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
            int off = Math.max(0, offset);
            int lim = Math.max(10, Math.min(60, limit));

            List<JSONObject> enriched = new ArrayList<>();
            for (LiveChannelItem it : all) {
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
                    if (!matchName && !matchNum && !matchEpg) continue;
                }
                String logoUrl = "/api/ch_logo?name=" + java.net.URLEncoder.encode(it.name, "UTF-8");
                boolean lightBg = TvChannelLogos.isLightBgNeeded(ctx, it.name);
                enriched.add(new JSONObject()
                        .put("num", it.num)
                        .put("name", it.name)
                        .put("cat", "Recent Channels")
                        .put("epg", curEpg)
                        .put("epgNext", nextEpg)
                        .put("epgProgress", progPct)
                        .put("logoUrl", logoUrl)
                        .put("logoLightBg", lightBg)
                        .put("pkg", it.pkg)
                        .put("uri", it.uri)
                        .put("tifId", it.tifId)
                        .put("watched", true));
            }

            int totalMatched = enriched.size();
            int end = Math.min(totalMatched, off + lim);
            JSONArray arr = new JSONArray();
            for (int i = off; i < end; i++) arr.put(enriched.get(i));
            res.put("ok", true)
                    .put("total", all.size())
                    .put("matched", totalMatched)
                    .put("offset", off)
                    .put("hasMore", end < totalMatched)
                    .put("source", liveCacheSource)
                    .put("categories", new JSONArray())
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
            return tune(appCtx, cleanTitle);
        }
        return new TuneResult(false, false, "", "Channel tidak valid");
    }
}
