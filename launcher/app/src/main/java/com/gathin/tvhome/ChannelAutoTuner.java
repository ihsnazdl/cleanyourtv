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
     * Tunes directly to a Live TV channel (used by Jadwal TV / EPG Hub when clicking a LIVE show).
     * Prioritizes exact Sparkle TV / Live TV channels (including full Sparkle base.db lookup)
     * BEFORE OTT apps so channels like HBO, RCTI, Kompas TV, Metro TV, CNN Indonesia, BeIN Sports
     * switch immediately inside Sparkle TV!
     */
    static TuneResult tuneLiveChannel(Context ctx, String rawChannel) {
        if (ctx == null || rawChannel == null || rawChannel.trim().isEmpty()) {
            return new TuneResult(false, false, "", "Nama channel kosong");
        }
        Context appCtx = ctx.getApplicationContext();
        String query = rawChannel.trim();
        Log.i(TAG, "tuneLiveChannel target='" + query + "'");

        // 1. Fast local catalog (Recent / preview_program / saved directory / TIF)
        List<ChannelEntry> catalog = loadChannelCatalog(appCtx);
        ChannelEntry bestLocal = findBestChannel(catalog, query);
        int localScore = bestLocal != null ? scoreChannelMatch(query, bestLocal.title) : 0;

        // If local match is exact/alias (>= 96), tune instantaneously (0ms)!
        if (bestLocal != null && localScore >= 96 && launchChannelEntry(appCtx, bestLocal)) {
            Log.i(TAG, "Tuned exact local Live TV channel: " + bestLocal.title + " (" + bestLocal.pkg + ")");
            return new TuneResult(true, true, bestLocal.title, "Pindah ke " + bestLocal.title);
        }

        // 2. Full Sparkle TV base.db lookup (zero-copy read-only SQLite across all 23,000+ channels,
        //    prioritizing Home TV / primary enabled source!)
        ChannelEntry sparkleHit = findChannelInSparkleDb(appCtx, query);
        if (sparkleHit != null) {
            int spScore = scoreChannelMatch(query, sparkleHit.title);
            if (spScore >= localScore && launchChannelEntry(appCtx, sparkleHit)) {
                rememberSingleSparkleChannel(appCtx, sparkleHit.title, sparkleHit.intentUri);
                Log.i(TAG, "Tuned exact Sparkle DB channel: " + sparkleHit.title);
                return new TuneResult(true, true, sparkleHit.title, "Pindah ke " + sparkleHit.title);
            }
        }

        // 3. Fallback to weaker local match if available
        if (bestLocal != null && launchChannelEntry(appCtx, bestLocal)) {
            Log.i(TAG, "Tuned local Live TV channel: " + bestLocal.title);
            return new TuneResult(true, true, bestLocal.title, "Pindah ke " + bestLocal.title);
        }

        // 4. Fallback to general tune (OTT app or active Live TV app + auto-search)
        return tune(appCtx, query);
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
        int localScore = best != null ? scoreChannelMatch(query, best.title) : 0;
        if (best != null && localScore >= 96) {
            if (launchChannelEntry(appCtx, best)) {
                Log.i(TAG, "Tuned exact channel: " + best.title + " (" + best.pkg + ")");
                return new TuneResult(true, true, best.title, "Pindah otomatis ke " + best.title);
            }
        }

        // 2b. Full Sparkle TV base.db lookup (covers channels not currently in top 30 Recent)
        ChannelEntry sparkleHit = findChannelInSparkleDb(appCtx, query);
        if (sparkleHit != null && scoreChannelMatch(query, sparkleHit.title) >= localScore) {
            if (launchChannelEntry(appCtx, sparkleHit)) {
                rememberSingleSparkleChannel(appCtx, sparkleHit.title, sparkleHit.intentUri);
                Log.i(TAG, "Tuned exact Sparkle DB channel: " + sparkleHit.title);
                return new TuneResult(true, true, sparkleHit.title, "Pindah otomatis ke " + sparkleHit.title);
            }
        }

        if (best != null) {
            if (launchChannelEntry(appCtx, best)) {
                Log.i(TAG, "Tuned channel: " + best.title + " (" + best.pkg + ")");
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

    private static final String[][] ALIAS_GROUPS = {
            {"trans7", "transseven", "transtujuh"},
            {"transtv", "trans"},
            {"metrotv", "metro"},
            {"tvone", "tvoneid"},
            {"inews", "inewstv"},
            {"kompastv", "kompas"},
            {"mnctv", "mnc"},
            {"gtv", "globaltv"},
            {"rtv", "rajawalitv"},
            {"btv", "beritasatu"},
            {"moji", "mojitv", "ochannel"},
            {"mentaritv", "mentari"},
            {"net", "nettv", "mdtv"},
            {"daaitv", "daai"},
            {"nusantaratv", "ntv", "nusantara"},
            {"sindonews", "sindonewstv", "mncnews"},
            {"garudatv", "garuda"},
            {"jawapostv", "jawapos"},
            {"sinpotv", "sinpo"},
            {"elshintatv", "elshinta"},
            {"idx", "idxchannel"},
            {"cnnindonesia", "cnnid"},
            {"cnbcindonesia", "cnbcid"},
            {"tvri", "tvrinasional"},
            {"tvrisport", "tvrisports"},
            {"tv9nu", "tv9nusantara"},
            {"tv9", "tv9my", "tv9malaysia"},
            {"hbo", "hboasia"},
            {"hbosignature", "hbosign"},
            {"hbofamily", "hbofam"},
            {"beinsports1", "bein1", "beinsport1", "bein1id"},
            {"beinsports2", "bein2", "beinsport2", "bein2id"},
            {"beinsports3", "bein3", "beinsport3", "bein3id"},
            {"spotv", "spotv1", "spotv1id"},
            {"spotv2", "spotvtwo", "spotv2id"}
    };

    private static boolean aliasMatches(String qNorm, String tNorm) {
        for (String[] g : ALIAS_GROUPS) {
            boolean hasQ = false, hasT = false;
            for (String a : g) {
                if (a.equals(qNorm)) hasQ = true;
                if (a.equals(tNorm)) hasT = true;
            }
            if (hasQ && hasT) return true;
        }
        return false;
    }

    private static void rememberSingleSparkleChannel(Context ctx, String title, String uri) {
        if (ctx == null || title == null || title.trim().isEmpty() || uri == null || uri.trim().isEmpty()) return;
        try {
            SharedPreferences prefs = ctx.getSharedPreferences(PREF_CHANNEL_DIR, Context.MODE_PRIVATE);
            String raw = prefs.getString(KEY_DIR_MAP, "");
            JSONObject map = (raw != null && !raw.isEmpty()) ? new JSONObject(raw) : new JSONObject();
            map.put(title.trim(), uri.trim());
            prefs.edit().putString(KEY_DIR_MAP, map.toString()).apply();
        } catch (Throwable ignored) {}
    }

    private static ChannelEntry findChannelInSparkleDb(Context ctx, String query) {
        if (ctx == null || query == null || query.trim().isEmpty()) return null;
        String clean = cleanChannelName(query);
        String qNorm = normalize(clean);
        if (qNorm.length() < 2) return null;

        java.util.LinkedHashSet<String> pats = new java.util.LinkedHashSet<>();
        pats.add(clean);
        if (!qNorm.equals(clean)) pats.add(qNorm);
        // Add space-inserted variants for common compound names ("mnctv" -> "mnc", "tvone" -> "tv one", "transtv" -> "trans tv")
        if ("mnctv".equals(qNorm)) pats.add("mnc tv");
        if ("tvone".equals(qNorm)) pats.add("tv one");
        if ("transtv".equals(qNorm)) pats.add("trans tv");
        if ("trans7".equals(qNorm)) pats.add("trans 7");
        if ("metrotv".equals(qNorm)) pats.add("metro tv");
        if ("kompastv".equals(qNorm)) pats.add("kompas tv");
        if ("daaitv".equals(qNorm)) pats.add("daai tv");
        if ("mentaritv".equals(qNorm)) pats.add("mentari");
        if ("sindonews".equals(qNorm) || "sindonewstv".equals(qNorm)) pats.add("sindo");
        if (qNorm.startsWith("bein")) pats.add("bein");
        if (qNorm.startsWith("spotv")) pats.add("spo tv");
        for (String[] g : ALIAS_GROUPS) {
            boolean inGroup = false;
            for (String a : g) {
                if (a.equals(qNorm)) { inGroup = true; break; }
            }
            if (inGroup) {
                for (String a : g) {
                    if (a.length() >= 3) pats.add(a);
                }
            }
        }
        StringBuilder patArg = new StringBuilder();
        int count = 0;
        for (String p : pats) {
            if (count >= 8) break;
            if (count > 0) patArg.append('|');
            patArg.append(p);
            count++;
        }
        JSONObject resp = invokeSparkleDump(ctx, "find", patArg.toString());
        JSONArray arr = resp != null ? resp.optJSONArray("matches") : null;
        if (arr == null || arr.length() == 0) return null;

        ChannelEntry best = null;
        int bestTotal = 0;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String nm = o.optString("name", "").trim();
            String uri = o.optString("uri", "").trim();
            if (nm.isEmpty() || uri.isEmpty()) continue;
            int matchScore = scoreChannelMatch(query, nm);
            if (matchScore < 72) continue;
            int srcRank = o.optInt("sourceRank", 99);
            long watched = o.optLong("watchedMs", 0L);
            // Strongly prefer exact/alias match, then user's #1 source (Home TV, srcRank=0), then watched
            int total = matchScore * 100
                    + Math.max(0, 30 - srcRank * 6)
                    + (watched > 0L ? 12 : 0)
                    - Math.min(20, nm.length() / 3);
            if (total > bestTotal) {
                bestTotal = total;
                best = new ChannelEntry(nm, SPARKLE_PKG, uri, -1L);
            }
        }
        return best;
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

    private static final class SparkleSourcesCache {
        final List<LiveSourceInfo> sources;
        final int totalAll;
        final int totalFavorites;
        final long loadedAtMs;

        SparkleSourcesCache(List<LiveSourceInfo> sources, int totalAll, int totalFavorites, long loadedAtMs) {
            this.sources = sources;
            this.totalAll = totalAll;
            this.totalFavorites = totalFavorites;
            this.loadedAtMs = loadedAtMs;
        }
    }

    private static final class SparkleScopeRow {
        final String num;
        final String name;
        final String nameLower;
        final String group;
        final String groupsPacked; // '\u001f'-delimited categories
        final String sourceLabel;
        final String iconUrl;
        final String uri;
        final boolean favorite;
        final String epg;
        final String epgLower;
        final int epgProgress;
        final boolean watched;

        SparkleScopeRow(JSONObject o) {
            this.num = o.optString("num", "");
            this.name = o.optString("name", "");
            this.nameLower = this.name.toLowerCase(Locale.ROOT);
            this.group = o.optString("group", "");
            this.groupsPacked = o.optString("groups", this.group);
            this.sourceLabel = o.optString("sourceLabel", "Sparkle TV");
            this.iconUrl = o.optString("iconUrl", "");
            this.uri = o.optString("uri", "");
            this.favorite = o.optBoolean("favorite", false);
            this.epg = o.optString("epg", "").trim();
            this.epgLower = this.epg.toLowerCase(Locale.ROOT);
            this.epgProgress = o.optInt("epgProgress", -1);
            this.watched = o.optLong("watchedMs", 0L) > 0L;
        }

        boolean hasCategory(String cat) {
            if (cat.isEmpty() || "Semua".equalsIgnoreCase(cat)) return true;
            if (cat.equalsIgnoreCase(group)) return true;
            if (groupsPacked.isEmpty()) return false;
            for (String p : groupsPacked.split("\u001f")) {
                if (cat.equalsIgnoreCase(p)) return true;
            }
            return false;
        }
    }

    /** Single-slot, GC-reclaimable SoftReference cache (~150 KB max, 3-minute TTL) for instant paging/search. */
    private static final class SparkleScopeCache {
        final String key;
        final String activeLabel;
        final int totalInDb;
        final boolean complete;
        final List<String> categories;
        final List<SparkleScopeRow> rows;
        final SparkleSourcesCache sourcesCache;
        final long loadedAtMs;

        SparkleScopeCache(String key, String activeLabel, int totalInDb, boolean complete,
                          List<String> categories, List<SparkleScopeRow> rows,
                          SparkleSourcesCache sourcesCache, long loadedAtMs) {
            this.key = key;
            this.activeLabel = activeLabel;
            this.totalInDb = totalInDb;
            this.complete = complete;
            this.categories = categories;
            this.rows = rows;
            this.sourcesCache = sourcesCache;
            this.loadedAtMs = loadedAtMs;
        }
    }

    private static final Object LIVE_CACHE_LOCK = new Object();
    private static java.lang.ref.SoftReference<List<LiveChannelItem>> liveCacheRef =
            new java.lang.ref.SoftReference<>(null);
    private static java.lang.ref.SoftReference<SparkleScopeCache> sparkleScopeRef =
            new java.lang.ref.SoftReference<>(null);
    private static long liveCacheAtMs;
    private static String liveCacheSource = "";
    private static SparkleSourcesCache sparkleSourcesCache;
    private static long sparkleDbLastTryMs;
    private static final long LIVE_CACHE_TTL_MS = 5L * 60_000L;
    private static final long SPARKLE_DB_TTL_MS = 5L * 60_000L;
    private static final long SPARKLE_SCOPE_TTL_MS = 3L * 60_000L;
    private static final long SPARKLE_DB_RETRY_MS = 60_000L;
    private static final int MAX_FULL_CHANNELS = 1200;

    private static final java.util.concurrent.ConcurrentHashMap<Long, String> SPARKLE_LOGO_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final int MAX_SPARKLE_LOGO_CACHE = 160;

    /** Frees in-memory live channel caches immediately (invoked by Boost RAM / low memory). */
    static void clearLiveCache() {
        synchronized (LIVE_CACHE_LOCK) {
            liveCacheRef = new java.lang.ref.SoftReference<>(null);
            sparkleScopeRef = new java.lang.ref.SoftReference<>(null);
        }
        SPARKLE_LOGO_CACHE.clear();
    }

    static long extractSparkleChannelId(String uri) {
        if (uri == null || uri.isEmpty()) return -1L;
        int idx = uri.indexOf("/channel/");
        int start = idx >= 0 ? idx + "/channel/".length() : -1;
        if (start < 0) {
            idx = uri.indexOf("preview_program/");
            if (idx >= 0) start = idx + "preview_program/".length();
        }
        if (start < 0 || start >= uri.length()) return -1L;
        int end = start;
        while (end < uri.length() && Character.isDigit(uri.charAt(end))) end++;
        if (end == start) return -1L;
        try {
            return Long.parseLong(uri.substring(start, end));
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    /**
     * Resolves exact Sparkle TV {@code channel.logotype} HTTP URLs for a small batch of channel IDs
     * (e.g. the 20-30 Recent Channels) via zero-copy read-only SQLite query, cached in RAM (<8 KB).
     */
    static Map<Long, String> resolveSparkleLogosByIds(Context ctx, java.util.Collection<Long> ids) {
        Map<Long, String> result = new LinkedHashMap<>();
        if (ctx == null || ids == null || ids.isEmpty()) return result;
        List<Long> missing = new ArrayList<>();
        for (Long id : ids) {
            if (id == null || id <= 0L) continue;
            String cached = SPARKLE_LOGO_CACHE.get(id);
            if (cached != null) {
                if (!cached.isEmpty()) result.put(id, cached);
            } else if (!missing.contains(id)) {
                missing.add(id);
            }
        }
        if (!missing.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < missing.size() && i < 60; i++) {
                if (i > 0) sb.append(',');
                sb.append(missing.get(i));
            }
            JSONObject resp = invokeSparkleDump(ctx.getApplicationContext(), "logos", sb.toString());
            JSONObject logos = resp != null ? resp.optJSONObject("logos") : null;
            if (SPARKLE_LOGO_CACHE.size() > MAX_SPARKLE_LOGO_CACHE) SPARKLE_LOGO_CACHE.clear();
            for (int i = 0; i < missing.size() && i < 60; i++) {
                long id = missing.get(i);
                String u = logos != null ? logos.optString(String.valueOf(id), "") : "";
                if (resp != null) {
                    SPARKLE_LOGO_CACHE.put(id, u);
                }
                if (!u.isEmpty()) result.put(id, u);
            }
        }
        return result;
    }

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

    /** Reads recently watched Sparkle TV channels directly from base.db (zero-copy, ordered by watched_time DESC). */
    static List<LiveChannelItem> fetchSparkleRecentFromDb(Context ctx, int limit) {
        List<LiveChannelItem> out = new ArrayList<>();
        if (ctx == null || limit <= 0) return out;
        JSONObject resp = invokeSparkleDump(ctx.getApplicationContext(), "recent", String.valueOf(Math.min(60, limit)));
        JSONArray arr = resp != null ? resp.optJSONArray("channels") : null;
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String name = o.optString("name", "").trim();
            String uri = o.optString("uri", "").trim();
            if (name.isEmpty() || uri.isEmpty()) continue;
            out.add(new LiveChannelItem(
                    String.valueOf(i + 1),
                    name, "", "Recent", "recent", "Sparkle TV",
                    o.optString("iconUrl", ""), false,
                    SPARKLE_PKG, uri, -1L, o.optLong("watchedMs", 0L)));
        }
        return out;
    }

    private static List<LiveChannelItem> loadRecentChannelsFresh(Context ctx, String preferredPkg) {
        List<LiveChannelItem> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        String srcLabel = "";
        ContentResolver cr = ctx.getContentResolver();
        int maxRecent = TvChannels.getSparkleRecentLimit(ctx);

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
                    if (out.size() >= maxRecent) break;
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
                    for (int i = 0; i < arr.length() && out.size() < maxRecent; i++) {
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

        // Top up from Sparkle base.db watched history if user chose a larger limit (e.g. 30/40/50)
        if ((prefPkg.isEmpty() || SPARKLE_PKG.equals(prefPkg)) && out.size() < maxRecent) {
            List<LiveChannelItem> dbRec = fetchSparkleRecentFromDb(ctx, maxRecent + 10);
            int idx = out.size() + 1;
            for (LiveChannelItem it : dbRec) {
                if (out.size() >= maxRecent) break;
                String k = normalize(it.name);
                if (k.isEmpty()) k = it.uri;
                if (!seen.add(k)) continue;
                out.add(new LiveChannelItem(String.valueOf(idx++), it.name, "", "Recent",
                        "recent", "Sparkle TV", it.iconUrl, false, SPARKLE_PKG, it.uri, -1L, it.watchedMs));
            }
            if (srcLabel.isEmpty() && !out.isEmpty()) srcLabel = "Recent Channels · Sparkle TV";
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

        // Enrich Sparkle Recent Channels with their exact logotype URLs from base.db (<15ms, cached!)
        if (!out.isEmpty()) {
            List<Long> sparkleIds = new ArrayList<>();
            for (LiveChannelItem it : out) {
                if (SPARKLE_PKG.equals(it.pkg) && (it.iconUrl == null || it.iconUrl.isEmpty())) {
                    long cid = extractSparkleChannelId(it.uri);
                    if (cid > 0L) sparkleIds.add(cid);
                }
            }
            if (!sparkleIds.isEmpty()) {
                Map<Long, String> resolved = resolveSparkleLogosByIds(ctx, sparkleIds);
                if (!resolved.isEmpty()) {
                    for (int i = 0; i < out.size(); i++) {
                        LiveChannelItem it = out.get(i);
                        if (SPARKLE_PKG.equals(it.pkg) && (it.iconUrl == null || it.iconUrl.isEmpty())) {
                            long cid = extractSparkleChannelId(it.uri);
                            String realLogo = cid > 0L ? resolved.get(cid) : null;
                            if (realLogo != null && !realLogo.isEmpty()) {
                                out.set(i, new LiveChannelItem(it.num, it.name, it.category, it.group,
                                        it.sourceId, it.sourceLabel, realLogo, it.favorite,
                                        it.pkg, it.uri, it.tifId, it.watchedMs));
                            }
                        }
                    }
                }
            }
        }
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

    private static String shQuote(String s) {
        if (s == null) return "''";
        return "'" + s.replace("'", "'\\''") + "'";
    }

    /**
     * Zero-copy, read-only SQLite query against Sparkle TV's base.db using app_process via su.
     * Never copies the 69 MB database to /data and never reads credentials/URLs.
     */
    private static JSONObject invokeSparkleDump(Context ctx, String... args) {
        Process p = null;
        try {
            String apk = ctx.getApplicationInfo().sourceDir;
            if (apk == null || apk.isEmpty()) return null;
            StringBuilder cmd = new StringBuilder();
            cmd.append("CLASSPATH=").append(shQuote(apk))
                    .append(" app_process /system/bin com.gathin.tvhome.SparkleDbDump");
            for (String a : args) {
                cmd.append(' ').append(shQuote(a == null ? "" : a));
            }
            p = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd.toString()});
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            try (java.io.InputStream is = p.getInputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) != -1) bos.write(buf, 0, n);
            }
            boolean finished = p.waitFor(10, java.util.concurrent.TimeUnit.SECONDS);
            if (!finished) {
                p.destroyForcibly();
                return null;
            }
            String out = new String(bos.toByteArray(), java.nio.charset.StandardCharsets.UTF_8).trim();
            int jsonStart = out.indexOf('{');
            if (jsonStart < 0) return null;
            JSONObject obj = new JSONObject(out.substring(jsonStart));
            return obj.optBoolean("ok", false) ? obj : null;
        } catch (Throwable t) {
            Log.d(TAG, "SparkleDbDump skipped: " + t.getMessage());
            return null;
        } finally {
            if (p != null) {
                try { p.destroy(); } catch (Throwable ignored) {}
            }
        }
    }

    private static SparkleSourcesCache loadSparkleSourcesCached(Context ctx, boolean forceRefresh) {
        synchronized (LIVE_CACHE_LOCK) {
            long now = System.currentTimeMillis();
            if (!forceRefresh && sparkleSourcesCache != null
                    && (now - sparkleSourcesCache.loadedAtMs) < SPARKLE_DB_TTL_MS) {
                return sparkleSourcesCache;
            }
            if (!forceRefresh && sparkleSourcesCache == null
                    && sparkleDbLastTryMs > 0L && (now - sparkleDbLastTryMs) < SPARKLE_DB_RETRY_MS) {
                return null;
            }
            sparkleDbLastTryMs = now;
        }
        JSONObject j = invokeSparkleDump(ctx, "sources");
        if (j == null) return sparkleSourcesCache;
        SparkleSourcesCache built = parseSparkleSources(j);
        synchronized (LIVE_CACHE_LOCK) {
            sparkleSourcesCache = built;
        }
        return built;
    }

    private static SparkleSourcesCache parseSparkleSources(JSONObject j) {
        List<LiveSourceInfo> list = new ArrayList<>();
        JSONArray arr = j.optJSONArray("sources");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                list.add(new LiveSourceInfo(
                        o.optString("id", ""),
                        o.optString("label", "Sparkle TV"),
                        o.optString("sub", ""),
                        "source",
                        o.optInt("count", 0)));
            }
        }
        return new SparkleSourcesCache(list, j.optInt("totalAll", 0),
                j.optInt("totalFavorites", 0), System.currentTimeMillis());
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
            String qRaw = query == null ? "" : query.trim();
            int off = Math.max(0, offset);
            int lim = Math.max(10, Math.min(80, limit));

            List<LiveChannelItem> recent = loadRecentChannelsFresh(appCtx, activePkg);
            boolean useSparkle = activePkg.isEmpty() || SPARKLE_PKG.equals(activePkg);
            LiveEpg epgEngine = LiveEpg.latest();

            // Fast zero-copy SQL + single-slot SoftReference scope cache for Sparkle TV!
            if (useSparkle && !"recent".equals(reqMode)
                    && (reqSrc.isEmpty() || reqSrc.startsWith("sparkle:src:"))) {
                String scopeKey = reqMode + "|" + reqSrc;
                SparkleScopeCache cachedScope = null;
                if (!refresh) {
                    synchronized (LIVE_CACHE_LOCK) {
                        SparkleScopeCache cur = sparkleScopeRef.get();
                        if (cur != null && scopeKey.equals(cur.key)
                                && (System.currentTimeMillis() - cur.loadedAtMs) < SPARKLE_SCOPE_TTL_MS) {
                            cachedScope = cur;
                        }
                    }
                } else {
                    synchronized (LIVE_CACHE_LOCK) {
                        sparkleScopeRef = new java.lang.ref.SoftReference<>(null);
                    }
                }

                // Populate single-slot scope cache on first open (up to 1500 rows ≈ ~150 KB, auto-freed by GC!)
                if (cachedScope == null && qRaw.isEmpty() && reqCat.isEmpty() && off == 0) {
                    JSONObject dump = invokeSparkleDump(appCtx, "scope", reqMode, reqSrc);
                    if (dump != null) {
                        SparkleSourcesCache sc = parseSparkleSources(dump);
                        synchronized (LIVE_CACHE_LOCK) { sparkleSourcesCache = sc; }
                        List<LiveSourceInfo> srcList = buildSparkleSourceList(recent.size(), sc);
                        String activeLabel = resolveSparkleActiveLabel(reqMode, reqSrc, srcList);
                        List<String> cats = new ArrayList<>();
                        JSONArray rawCats = dump.optJSONArray("categories");
                        if (rawCats != null) {
                            for (int i = 0; i < rawCats.length(); i++) {
                                String ct = rawCats.optString(i, "").trim();
                                if (!ct.isEmpty()) cats.add(ct);
                            }
                        }
                        List<SparkleScopeRow> rows = new ArrayList<>();
                        JSONArray rawCh = dump.optJSONArray("channels");
                        if (rawCh != null) {
                            for (int i = 0; i < rawCh.length(); i++) {
                                JSONObject o = rawCh.optJSONObject(i);
                                if (o != null) rows.add(new SparkleScopeRow(o));
                            }
                        }
                        int totalInDb = dump.optInt("matched", rows.size());
                        boolean complete = rows.size() >= totalInDb;
                        cachedScope = new SparkleScopeCache(scopeKey, activeLabel, totalInDb, complete,
                                cats, rows, sc, System.currentTimeMillis());
                        synchronized (LIVE_CACHE_LOCK) {
                            sparkleScopeRef = new java.lang.ref.SoftReference<>(cachedScope);
                        }
                    }
                }

                // Serve instantaneously (<30ms, ZERO app_process spawn!) from SoftReference scope cache when covered
                boolean canServeFromCache = cachedScope != null && (cachedScope.complete
                        || (qRaw.isEmpty() && reqCat.isEmpty() && (off + lim) <= cachedScope.rows.size()));
                if (canServeFromCache) {
                    String qLow = qRaw.toLowerCase(Locale.ROOT);
                    List<SparkleScopeRow> matchedRows = new ArrayList<>();
                    for (SparkleScopeRow r : cachedScope.rows) {
                        if (!reqCat.isEmpty() && !r.hasCategory(reqCat)) continue;
                        if (!qLow.isEmpty()) {
                            boolean hit = r.nameLower.contains(qLow)
                                    || (!r.num.isEmpty() && r.num.equals(qLow))
                                    || (!r.epgLower.isEmpty() && r.epgLower.contains(qLow))
                                    || (!r.groupsPacked.isEmpty() && r.groupsPacked.toLowerCase(Locale.ROOT).contains(qLow));
                            if (!hit) continue;
                        }
                        matchedRows.add(r);
                    }
                    int totalMatched = (qLow.isEmpty() && reqCat.isEmpty() && !cachedScope.complete)
                            ? cachedScope.totalInDb : matchedRows.size();
                    int end = Math.min(matchedRows.size(), off + lim);
                    JSONArray outCh = new JSONArray();
                    for (int i = off; i < end; i++) {
                        SparkleScopeRow r = matchedRows.get(i);
                        String curEpg = r.epg;
                        int progPct = r.epgProgress;
                        String nextEpg = "";
                        if (epgEngine != null) {
                            if (curEpg.isEmpty()) curEpg = epgEngine.currentShow(r.name);
                            if (progPct < 0) {
                                float pr = epgEngine.currentProgress(r.name);
                                if (pr >= 0f) progPct = Math.round(pr * 100f);
                            }
                            List<LiveEpg.ShowSlot> up = epgEngine.upcomingShows(r.name, 2);
                            for (LiveEpg.ShowSlot sl : up) {
                                if (!sl.isLive && sl.title != null && !sl.title.isEmpty()) {
                                    nextEpg = sl.timeLabel + " · " + sl.title;
                                    break;
                                }
                            }
                        }
                        String logoUrl = "/api/ch_logo?name=" + java.net.URLEncoder.encode(r.name, "UTF-8");
                        if (!r.iconUrl.isEmpty()) {
                            logoUrl += "&url=" + java.net.URLEncoder.encode(r.iconUrl, "UTF-8");
                        }
                        boolean lightBg = TvChannelLogos.isLightBgNeeded(appCtx, r.name, r.iconUrl);
                        outCh.put(new JSONObject()
                                .put("num", r.num)
                                .put("name", r.name)
                                .put("cat", r.group.isEmpty() ? cachedScope.activeLabel : r.group)
                                .put("group", r.group)
                                .put("sourceLabel", r.sourceLabel)
                                .put("favorite", r.favorite)
                                .put("epg", curEpg)
                                .put("epgNext", nextEpg)
                                .put("epgProgress", progPct)
                                .put("logoUrl", logoUrl)
                                .put("logoLightBg", lightBg)
                                .put("pkg", SPARKLE_PKG)
                                .put("uri", r.uri)
                                .put("tifId", -1L)
                                .put("watched", r.watched));
                    }
                    List<LiveSourceInfo> srcList = buildSparkleSourceList(recent.size(), cachedScope.sourcesCache);
                    JSONArray catArr = new JSONArray();
                    for (String ct : cachedScope.categories) catArr.put(ct);
                    res.put("ok", true)
                            .put("total", cachedScope.sourcesCache.totalAll)
                            .put("matched", totalMatched)
                            .put("offset", off)
                            .put("hasMore", (off + outCh.length()) < totalMatched)
                            .put("source", cachedScope.activeLabel)
                            .put("mode", reqMode)
                            .put("selectedSource", reqSrc)
                            .put("liveTvPkg", activePkg)
                            .put("liveTvApp", activeAppLbl)
                            .put("sources", sourcesToJson(srcList))
                            .put("categories", catArr)
                            .put("channels", outCh);
                    return res;
                }

                // Direct SQL fallback for huge (>1500) scopes when searching/filtering or paging past 1500
                JSONObject dump = invokeSparkleDump(appCtx, "channels", reqMode, reqSrc, reqCat, qRaw,
                        String.valueOf(off), String.valueOf(lim));
                if (dump != null) {
                    SparkleSourcesCache sc = parseSparkleSources(dump);
                    synchronized (LIVE_CACHE_LOCK) { sparkleSourcesCache = sc; }
                    List<LiveSourceInfo> sources = buildSparkleSourceList(recent.size(), sc);
                    String activeLabel = resolveSparkleActiveLabel(reqMode, reqSrc, sources);

                    JSONArray rawCh = dump.optJSONArray("channels");
                    JSONArray outCh = new JSONArray();
                    if (rawCh != null) {
                        for (int i = 0; i < rawCh.length(); i++) {
                            JSONObject o = rawCh.optJSONObject(i);
                            if (o == null) continue;
                            String name = o.optString("name", "");
                            String grp = o.optString("group", "");
                            String icon = o.optString("iconUrl", "");
                            String curEpg = o.optString("epg", "").trim();
                            int progPct = o.optInt("epgProgress", -1);
                            String nextEpg = "";
                            if (epgEngine != null) {
                                if (curEpg.isEmpty()) curEpg = epgEngine.currentShow(name);
                                if (progPct < 0) {
                                    float pr = epgEngine.currentProgress(name);
                                    if (pr >= 0f) progPct = Math.round(pr * 100f);
                                }
                                List<LiveEpg.ShowSlot> up = epgEngine.upcomingShows(name, 2);
                                for (LiveEpg.ShowSlot sl : up) {
                                    if (!sl.isLive && sl.title != null && !sl.title.isEmpty()) {
                                        nextEpg = sl.timeLabel + " · " + sl.title;
                                        break;
                                    }
                                }
                            }
                            String logoUrl = "/api/ch_logo?name=" + java.net.URLEncoder.encode(name, "UTF-8");
                            if (!icon.isEmpty()) {
                                logoUrl += "&url=" + java.net.URLEncoder.encode(icon, "UTF-8");
                            }
                            boolean lightBg = TvChannelLogos.isLightBgNeeded(appCtx, name, icon);
                            outCh.put(new JSONObject()
                                    .put("num", o.optString("num", ""))
                                    .put("name", name)
                                    .put("cat", grp.isEmpty() ? activeLabel : grp)
                                    .put("group", grp)
                                    .put("sourceLabel", o.optString("sourceLabel", "Sparkle TV"))
                                    .put("favorite", o.optBoolean("favorite", false))
                                    .put("epg", curEpg)
                                    .put("epgNext", nextEpg)
                                    .put("epgProgress", progPct)
                                    .put("logoUrl", logoUrl)
                                    .put("logoLightBg", lightBg)
                                    .put("pkg", SPARKLE_PKG)
                                    .put("uri", o.optString("uri", ""))
                                    .put("tifId", -1L)
                                    .put("watched", o.optLong("watchedMs", 0L) > 0L));
                        }
                    }

                    int matched = dump.optInt("matched", outCh.length());
                    JSONArray srcArr = sourcesToJson(sources);
                    JSONArray catArr = dump.optJSONArray("categories");
                    if (catArr == null) catArr = new JSONArray();
                    res.put("ok", true)
                            .put("total", sc.totalAll)
                            .put("matched", matched)
                            .put("offset", off)
                            .put("hasMore", (off + outCh.length()) < matched)
                            .put("source", activeLabel)
                            .put("mode", reqMode)
                            .put("selectedSource", reqSrc)
                            .put("liveTvPkg", activePkg)
                            .put("liveTvApp", activeAppLbl)
                            .put("sources", srcArr)
                            .put("categories", catArr)
                            .put("channels", outCh);
                    return res;
                }
            }

            // Recent mode (or non-root / non-Sparkle Live TV app fallback)
            SparkleSourcesCache sc = useSparkle ? loadSparkleSourcesCached(appCtx, refresh) : null;
            List<LiveChannelItem> tifAll = Collections.emptyList();
            List<LiveChannelItem> dirAll = Collections.emptyList();
            if (sc == null) {
                tifAll = loadTifChannels(appCtx, activePkg);
                if (useSparkle) dirAll = loadSavedDirectoryChannels(appCtx, null);
            }

            List<LiveSourceInfo> sources;
            List<LiveChannelItem> fullPool = new ArrayList<>();
            if (sc != null && sc.totalAll > 0) {
                sources = buildSparkleSourceList(recent.size(), sc);
            } else {
                sources = new ArrayList<>();
                sources.add(new LiveSourceInfo("recent", "Recent", activeAppLbl, "recent", recent.size()));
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

            List<LiveChannelItem> chosen;
            String activeLabel = liveCacheSource;
            if ("all".equals(reqMode)) {
                chosen = fullPool.isEmpty() ? recent : fullPool;
                activeLabel = "All channels · " + activeAppLbl;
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

            String q = qRaw.toLowerCase(Locale.ROOT);
            List<JSONObject> enriched = new ArrayList<>();
            for (LiveChannelItem it : chosen) {
                if (!reqCat.isEmpty() && !reqCat.equalsIgnoreCase("Semua") && !reqCat.equalsIgnoreCase(it.group)) {
                    continue;
                }
                String curEpg = it.category == null ? "" : it.category.trim();
                String nextEpg = "";
                int progPct = -1;
                if (epgEngine != null) {
                    if (curEpg.isEmpty()) curEpg = epgEngine.currentShow(it.name);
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
                boolean lightBg = TvChannelLogos.isLightBgNeeded(appCtx, it.name, it.iconUrl);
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
                    .put("sources", sourcesToJson(sources))
                    .put("categories", new JSONArray())
                    .put("channels", arr);
        } catch (Throwable t) {
            try {
                res.put("ok", false).put("msg", "Gagal memuat daftar channel TV").put("channels", new JSONArray());
            } catch (Throwable ignored) {}
        }
        return res;
    }

    private static String resolveSparkleActiveLabel(String reqMode, String reqSrc, List<LiveSourceInfo> sources) {
        if ("favorites".equals(reqMode)) return "Favorites · Sparkle TV";
        if ("source".equals(reqMode) && !reqSrc.isEmpty()) {
            for (LiveSourceInfo s : sources) {
                if (s.id.equals(reqSrc)) {
                    return s.sub.isEmpty() ? s.label : (s.label + " · " + s.sub);
                }
            }
        }
        return "All channels · Sparkle TV";
    }

    private static List<LiveSourceInfo> buildSparkleSourceList(int recentCount, SparkleSourcesCache sc) {
        List<LiveSourceInfo> list = new ArrayList<>();
        list.add(new LiveSourceInfo("recent", "Recent", "Sparkle TV", "recent", recentCount));
        if (sc.totalAll > 0) {
            list.add(new LiveSourceInfo("all", "All channels", "Sparkle TV", "all", sc.totalAll));
        }
        if (sc.totalFavorites > 0) {
            list.add(new LiveSourceInfo("favorites", "Favorites", "Sparkle TV", "favorites", sc.totalFavorites));
        }
        list.addAll(sc.sources);
        return list;
    }

    private static JSONArray sourcesToJson(List<LiveSourceInfo> sources) {
        JSONArray srcArr = new JSONArray();
        for (LiveSourceInfo s : sources) {
            try {
                srcArr.put(new JSONObject()
                        .put("id", s.id)
                        .put("label", s.label)
                        .put("sub", s.sub)
                        .put("kind", s.kind)
                        .put("count", s.count));
            } catch (Throwable ignored) {}
        }
        return srcArr;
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
