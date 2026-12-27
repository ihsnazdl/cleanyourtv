package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.util.Log;
import android.util.LruCache;
import android.widget.ImageView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Privacy-first TMDB v3 client & image cache for Home widget highlights and the 11-tab Movie Hub.
 * The API key is NEVER hardcoded in source or APK assets; it lives exclusively in private
 * SharedPreferences on the device (configurable via Control Center / Web Remote).
 */
final class TmdbCatalog {
    private static final String TAG = "TvHomeTmdb";
    private static final String PREFS = "tvhome_tmdb";
    private static final String KEY_API = "api_key";
    private static final String KEY_HIGHLIGHTS_JSON = "highlights_cache_v1";
    private static final String KEY_HIGHLIGHTS_TS = "highlights_ts_v1";
    private static final long HIGHLIGHTS_TTL_MS = 3 * 3_600_000L;
    private static final String BASE = "https://api.themoviedb.org/3";
    private static final String IMG_POSTER = "https://image.tmdb.org/t/p/w342";
    private static final String IMG_BACKDROP = "https://image.tmdb.org/t/p/w780";
    private static final String IMG_PROFILE = "https://image.tmdb.org/t/p/w185";

    static final String[][] CATEGORIES = {
            {"trending", "Trending ID"},
            {"now_playing_id", "Bioskop ID"},
            {"film_id", "Film Indonesia"},
            {"horor_id", "Horor Indonesia"},
            {"komedi_drama_id", "Komedi & Drama ID"},
            {"terbaru_id", "Film ID Terbaru"},
            {"series_id", "Series Indonesia"},
            {"drakor", "Drakor"},
            {"anime", "Anime"},
            {"aksi_scifi", "Aksi & Sci-Fi"},
            {"upcoming_id", "Segera Tayang"},
            {"app_netflix", "Netflix"},
            {"app_vidio", "Vidio"},
            {"app_viu", "Viu"},
            {"app_max", "HBO Max"},
            {"app_disney", "Disney+"},
            {"app_prime", "Prime Video"},
            {"app_appletv", "Apple TV+"},
            {"app_catchplay", "CATCHPLAY+"},
            {"app_wetv_iqiyi", "WeTV & iQIYI"}
    };

    static int appTabColor(String catId) {
        if (catId == null) return 0;
        switch (catId) {
            case "app_netflix": return 0xFFE50914;
            case "app_vidio": return 0xFFF43F5E;
            case "app_viu": return 0xFFF59E0B;
            case "app_max": return 0xFF818CF8;
            case "app_disney": return 0xFF3B82F6;
            case "app_prime": return 0xFF0EA5E9;
            case "app_appletv": return 0xFFE2E8F0;
            case "app_catchplay": return 0xFFFB923C;
            case "app_wetv_iqiyi": return 0xFF34D399;
            default: return 0;
        }
    }

    static final class Item {
        final int id;
        final String mediaType; // "movie" or "tv"
        final String title;
        final String year;
        final double rating;
        final String overview;
        final String posterPath;
        final String backdropPath;
        final String watchLabel; // e.g. "Tonton di Netflix / Vidio" or "Tayang di Bioskop"
        final String kicker;     // e.g. "TRENDING FILM" / "FILM INDONESIA"

        Item(int id, String mediaType, String title, String year, double rating,
             String overview, String posterPath, String backdropPath, String watchLabel, String kicker) {
            this.id = id;
            this.mediaType = mediaType;
            this.title = title;
            this.year = year;
            this.rating = rating;
            this.overview = overview;
            this.posterPath = posterPath;
            this.backdropPath = backdropPath;
            this.watchLabel = watchLabel;
            this.kicker = kicker;
        }

        String posterUrl() {
            return (posterPath == null || posterPath.isEmpty()) ? "" : IMG_POSTER + posterPath;
        }

        String backdropUrl() {
            return (backdropPath == null || backdropPath.isEmpty()) ? "" : IMG_BACKDROP + backdropPath;
        }

        String ratingText() {
            return rating > 0.1 ? String.format(Locale.US, "\u2605 %.1f", rating) : "";
        }
    }

    static final class CastMember {
        final String name;
        final String character;
        final String profilePath;

        CastMember(String name, String character, String profilePath) {
            this.name = name == null ? "" : name.trim();
            this.character = character == null ? "" : character.trim();
            this.profilePath = profilePath == null ? "" : profilePath.trim();
        }

        String profileUrl() {
            return profilePath.isEmpty() ? "" : IMG_PROFILE + profilePath;
        }

        String initials() {
            String[] parts = name.split("\\s+");
            StringBuilder sb = new StringBuilder();
            for (String p : parts) {
                if (!p.isEmpty() && Character.isLetterOrDigit(p.charAt(0))) {
                    sb.append(Character.toUpperCase(p.charAt(0)));
                    if (sb.length() == 2) break;
                }
            }
            return sb.length() > 0 ? sb.toString() : "?";
        }
    }

    static final class Detail {
        final Item base;
        final String originalTitle;
        final String metaLine;       // e.g. "2026 · 2j 14m"
        final String synopsis;
        final String trailerYoutubeKey;
        final List<String> idProviders;      // Streaming (flatrate/free/ads) in Indonesia
        final List<String> rentBuyProviders; // Rent/Buy (Apple TV / Google TV) in Indonesia
        final List<String> genres;           // Genre pills (e.g. Thriller, Mystery, Drama)
        final List<CastMember> cast;         // Top billed cast members

        Detail(Item base, String originalTitle, String metaLine, String synopsis,
               String trailerYoutubeKey, List<String> idProviders, List<String> rentBuyProviders) {
            this(base, originalTitle, metaLine, synopsis, trailerYoutubeKey,
                    idProviders, rentBuyProviders, Collections.emptyList(), Collections.emptyList());
        }

        Detail(Item base, String originalTitle, String metaLine, String synopsis,
               String trailerYoutubeKey, List<String> idProviders, List<String> rentBuyProviders,
               List<String> genres, List<CastMember> cast) {
            this.base = base;
            this.originalTitle = originalTitle;
            this.metaLine = metaLine;
            this.synopsis = synopsis;
            this.trailerYoutubeKey = trailerYoutubeKey;
            this.idProviders = idProviders;
            this.rentBuyProviders = rentBuyProviders;
            this.genres = genres;
            this.cast = cast;
        }
    }

    private static volatile TmdbCatalog shared;

    static synchronized TmdbCatalog get(Context ctx) {
        if (shared == null) shared = new TmdbCatalog(ctx.getApplicationContext());
        return shared;
    }

    static String getApiKey(Context ctx) {
        SharedPreferences p = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String k = p.getString(KEY_API, "");
        return k == null ? "" : k.trim();
    }

    static boolean hasApiKey(Context ctx) {
        return !getApiKey(ctx).isEmpty();
    }

    static void setApiKey(Context ctx, String key) {
        String clean = key == null ? "" : key.trim();
        ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_API, clean)
                .remove(KEY_HIGHLIGHTS_TS)
                .apply();
        if (shared != null) {
            shared.catCache.clear();
            shared.cachedHighlights = Collections.emptyList();
        }
    }

    private final Context appCtx;
    private final File imgCacheDir;
    private final ExecutorService netExec = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "tvhome-tmdb");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService imgExec = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "tvhome-tmdb-img");
        t.setDaemon(true);
        return t;
    });
    private final LruCache<String, Bitmap> mem = new LruCache<String, Bitmap>(6 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };
    private final Map<String, List<Item>> catCache = new ConcurrentHashMap<>();
    private final Map<String, String> translationCache = new ConcurrentHashMap<>();
    private final Map<String, String> resolvedMovieProviderIds = new ConcurrentHashMap<>();
    private final Map<String, String> resolvedTvProviderIds = new ConcurrentHashMap<>();
    private volatile long providersLoadedAtMs = 0L;
    private volatile List<Item> cachedHighlights = Collections.emptyList();
    private volatile boolean highlightsLoading;

    private TmdbCatalog(Context ctx) {
        this.appCtx = ctx;
        this.imgCacheDir = new File(ctx.getCacheDir(), "tmdb_img_v1");
        if (!imgCacheDir.exists()) imgCacheDir.mkdirs();
        loadHighlightsFromDisk();
    }

    List<Item> highlightsSnapshot() {
        if (!hasApiKey(appCtx)) return Collections.emptyList();
        return cachedHighlights;
    }

    void refreshHighlightsIfNeeded(Handler main, Runnable onUpdated) {
        if (!hasApiKey(appCtx) || highlightsLoading) return;
        SharedPreferences p = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long ts = p.getLong(KEY_HIGHLIGHTS_TS, 0L);
        boolean stale = cachedHighlights.isEmpty() || (System.currentTimeMillis() - ts > HIGHLIGHTS_TTL_MS);
        if (!stale) return;
        highlightsLoading = true;
        netExec.execute(() -> {
            try {
                List<Item> picked = buildHomeHighlights();
                if (!picked.isEmpty()) {
                    cachedHighlights = picked;
                    saveHighlightsToDisk(picked);
                    if (main != null && onUpdated != null) main.post(onUpdated);
                }
            } catch (Throwable t) {
                Log.w(TAG, "refreshHighlights error: " + t);
            } finally {
                highlightsLoading = false;
            }
        });
    }

    private List<Item> buildHomeHighlights() throws Exception {
        List<Item> out = new ArrayList<>();
        LinkedHashSet<String> seen = new LinkedHashSet<>();

        List<Item> trending = fetchCategorySync("trending");
        List<Item> filmId = fetchCategorySync("film_id");
        List<Item> bioskop = fetchCategorySync("now_playing_id");

        // Interleave 2 Trending + 2 Film Indonesia + 1 Bioskop ID = 5 rich home cards
        addUniqueWithProviders(out, seen, trending, 2, "TRENDING FILM");
        addUniqueWithProviders(out, seen, filmId, 2, "FILM INDONESIA");
        addUniqueWithProviders(out, seen, bioskop, 1, "BIOSKOP INDONESIA");
        return out;
    }

    private void addUniqueWithProviders(List<Item> dest, LinkedHashSet<String> seen,
                                        List<Item> src, int maxTake, String kicker) {
        int added = 0;
        for (Item it : src) {
            if (added >= maxTake) break;
            String uid = it.mediaType + ":" + it.id;
            if (!seen.add(uid)) continue;
            if (it.posterPath == null || it.posterPath.isEmpty()) continue;
            String watch = fetchWatchLabelSync(it.mediaType, it.id, kicker);
            dest.add(new Item(it.id, it.mediaType, it.title, it.year, it.rating,
                    it.overview, it.posterPath, it.backdropPath, watch, kicker));
            added++;
        }
    }

    private String fetchWatchLabelSync(String mediaType, int id, String fallbackKicker) {
        try {
            String path = "/" + ("tv".equals(mediaType) ? "tv" : "movie") + "/" + id + "/watch/providers";
            JSONObject root = apiGet(path, "");
            if (root != null) {
                JSONObject results = root.optJSONObject("results");
                JSONObject idReg = results != null ? results.optJSONObject("ID") : null;
                List<String> provs = extractProviders(idReg);
                if (!provs.isEmpty()) {
                    if (provs.size() == 1) return "Tonton di " + provs.get(0);
                    return "Tonton di " + provs.get(0) + " / " + provs.get(1);
                }
            }
        } catch (Throwable ignored) {
        }
        if (fallbackKicker != null && fallbackKicker.contains("BIOSKOP")) return "Sedang Tayang di Bioskop";
        return "tv".equals(mediaType) ? "Series Populer" : "Film Populer";
    }

    List<Item> fetchCategorySync(String catId) throws Exception {
        return fetchCategoryPageSync(catId, 1);
    }

    private synchronized void ensureIndonesiaProvidersLoaded() {
        long now = System.currentTimeMillis();
        if (providersLoadedAtMs > 0L && (now - providersLoadedAtMs) < 12 * 3_600_000L
                && !resolvedMovieProviderIds.isEmpty()) {
            return;
        }
        try {
            loadProviderMap("/watch/providers/movie", resolvedMovieProviderIds);
            loadProviderMap("/watch/providers/tv", resolvedTvProviderIds);
            providersLoadedAtMs = System.currentTimeMillis();
            Log.i(TAG, "Resolved TMDB ID providers movie=" + resolvedMovieProviderIds.size()
                    + " tv=" + resolvedTvProviderIds.size());
        } catch (Throwable t) {
            Log.w(TAG, "ensureIndonesiaProvidersLoaded error: " + t.getMessage());
        }
    }

    private void loadProviderMap(String path, Map<String, String> dest) throws Exception {
        JSONObject root = apiGetWithLang(path, "&watch_region=ID", "en-US");
        if (root == null) return;
        JSONArray arr = root.optJSONArray("results");
        if (arr == null) return;
        Map<String, LinkedHashSet<String>> grouped = new java.util.HashMap<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject p = arr.optJSONObject(i);
            if (p == null) continue;
            int id = p.optInt("provider_id", 0);
            String name = p.optString("provider_name", "").toLowerCase(Locale.ROOT).trim();
            if (id <= 0 || name.isEmpty()) continue;
            String bucket = matchAppTabBucket(name);
            if (bucket != null) {
                LinkedHashSet<String> set = grouped.get(bucket);
                if (set == null) {
                    set = new LinkedHashSet<>();
                    grouped.put(bucket, set);
                }
                set.add(String.valueOf(id));
            }
        }
        for (Map.Entry<String, LinkedHashSet<String>> e : grouped.entrySet()) {
            StringBuilder sb = new StringBuilder();
            for (String idStr : e.getValue()) {
                if (sb.length() > 0) sb.append('|');
                sb.append(idStr);
            }
            if (sb.length() > 0) dest.put(e.getKey(), sb.toString());
        }
    }

    private static String matchAppTabBucket(String lowName) {
        if (lowName.contains("netflix")) return "app_netflix";
        if (lowName.contains("vidio")) return "app_vidio";
        if (lowName.contains("viu")) return "app_viu";
        if (lowName.contains("hbo") || lowName.equals("max") || lowName.startsWith("max ")) return "app_max";
        if (lowName.contains("disney") || lowName.contains("hotstar")) return "app_disney";
        if (lowName.contains("amazon") || lowName.contains("prime video")) return "app_prime";
        if (lowName.contains("apple tv")) return "app_appletv";
        if (lowName.contains("catchplay")) return "app_catchplay";
        if (lowName.contains("wetv") || lowName.contains("tencent") || lowName.contains("iqiyi")) return "app_wetv_iqiyi";
        return null;
    }

    private static String fallbackProviderIds(String catId) {
        switch (catId) {
            case "app_netflix": return "8";
            case "app_vidio": return "489";
            case "app_viu": return "158";
            case "app_max": return "1899|384|425";
            case "app_disney": return "122|337";
            case "app_prime": return "119";
            case "app_appletv": return "350";
            case "app_catchplay": return "159";
            case "app_wetv_iqiyi": return "589|581";
            default: return "";
        }
    }

    private List<Item> fetchProviderCatalogPage(String catId, int safePage) throws Exception {
        ensureIndonesiaProvidersLoaded();
        String movieIds = resolvedMovieProviderIds.get(catId);
        String tvIds = resolvedTvProviderIds.get(catId);
        String fb = fallbackProviderIds(catId);
        if (movieIds == null || movieIds.isEmpty()) movieIds = fb;
        if (tvIds == null || tvIds.isEmpty()) tvIds = fb;
        if (movieIds.isEmpty() && tvIds.isEmpty()) return Collections.emptyList();

        String kicker = catId.replace("app_", "").toUpperCase(Locale.ROOT);
        for (String[] c : CATEGORIES) {
            if (catId.equals(c[0])) {
                kicker = c[1].toUpperCase(Locale.ROOT);
                break;
            }
        }
        String encMovie = URLEncoder.encode(movieIds, "UTF-8");
        String encTv = URLEncoder.encode(tvIds, "UTF-8");
        List<Item> movies = Collections.emptyList();
        List<Item> tvShows = Collections.emptyList();
        try {
            JSONObject mRoot = apiGetWithLang("/discover/movie",
                    "&watch_region=ID&with_watch_providers=" + encMovie
                            + "&sort_by=popularity.desc&page=" + safePage, "en-US");
            movies = parseItems(mRoot, "movie", kicker);
        } catch (Throwable ignored) {}
        try {
            JSONObject tRoot = apiGetWithLang("/discover/tv",
                    "&watch_region=ID&with_watch_providers=" + encTv
                            + "&sort_by=popularity.desc&page=" + safePage, "en-US");
            tvShows = parseItems(tRoot, "tv", kicker);
        } catch (Throwable ignored) {}

        // Interleave popular Movies & Series available on this platform in Indonesia
        List<Item> merged = new ArrayList<>(movies.size() + tvShows.size());
        int max = Math.max(movies.size(), tvShows.size());
        for (int i = 0; i < max; i++) {
            if (i < movies.size()) merged.add(movies.get(i));
            if (i < tvShows.size()) merged.add(tvShows.get(i));
        }
        return merged;
    }

    List<Item> fetchCategoryPageSync(String catId, int page) throws Exception {
        int safePage = Math.max(1, page);
        String cacheKey = catId + ":p" + safePage;
        List<Item> cached = catCache.get(cacheKey);
        if (cached != null && !cached.isEmpty()) return cached;

        if (catId != null && catId.startsWith("app_")) {
            List<Item> provList = fetchProviderCatalogPage(catId, safePage);
            if (!provList.isEmpty()) catCache.put(cacheKey, provList);
            return provList;
        }

        String today = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT)
                .format(LocalDate.now(ZoneId.of("Asia/Jakarta")));
        String path;
        String extra = "";
        String defaultType = "movie";
        String kicker = "KATALOG FILM";

        switch (catId) {
            case "trending":
                path = "/trending/all/week";
                defaultType = "movie";
                kicker = "TRENDING ID";
                break;
            case "now_playing_id":
                path = "/movie/now_playing";
                extra = "&region=ID";
                kicker = "BIOSKOP ID";
                break;
            case "film_id":
                path = "/discover/movie";
                extra = "&with_origin_country=ID&sort_by=popularity.desc";
                kicker = "FILM INDONESIA";
                break;
            case "horor_id":
                path = "/discover/movie";
                extra = "&with_origin_country=ID&with_genres=27&sort_by=popularity.desc";
                kicker = "HOROR INDONESIA";
                break;
            case "komedi_drama_id":
                path = "/discover/movie";
                extra = "&with_origin_country=ID&with_genres=35|18&sort_by=popularity.desc";
                kicker = "KOMEDI & DRAMA ID";
                break;
            case "terbaru_id":
                path = "/discover/movie";
                extra = "&with_origin_country=ID&sort_by=primary_release_date.desc&vote_count.gte=2&primary_release_date.lte=" + today;
                kicker = "FILM ID TERBARU";
                break;
            case "series_id":
                path = "/discover/tv";
                extra = "&with_origin_country=ID&sort_by=popularity.desc";
                defaultType = "tv";
                kicker = "SERIES INDONESIA";
                break;
            case "drakor":
                path = "/discover/tv";
                extra = "&with_origin_country=KR&sort_by=popularity.desc";
                defaultType = "tv";
                kicker = "DRAKOR";
                break;
            case "anime":
                path = "/discover/tv";
                extra = "&with_origin_country=JP&with_genres=16&sort_by=popularity.desc";
                defaultType = "tv";
                kicker = "ANIME";
                break;
            case "aksi_scifi":
                path = "/discover/movie";
                extra = "&with_genres=28,878&sort_by=popularity.desc";
                kicker = "AKSI & SCI-FI";
                break;
            case "upcoming_id":
                path = "/movie/upcoming";
                extra = "&region=ID";
                kicker = "SEGERA TAYANG";
                break;
            default:
                path = "/trending/all/week";
                kicker = "TRENDING ID";
                break;
        }

        String lang = ("drakor".equals(catId) || "anime".equals(catId)) ? "en-US" : "id-ID";
        JSONObject root = apiGetWithLang(path, extra + "&page=" + safePage, lang);
        List<Item> list = parseItems(root, defaultType, kicker);
        if (!list.isEmpty()) catCache.put(cacheKey, list);
        return list;
    }

    List<Item> searchSync(String query) throws Exception {
        return searchPageSync(query, 1);
    }

    List<Item> searchPageSync(String query, int page) throws Exception {
        if (query == null || query.trim().isEmpty()) return Collections.emptyList();
        int safePage = Math.max(1, page);
        String enc = URLEncoder.encode(query.trim(), "UTF-8");
        JSONObject root = apiGet("/search/multi", "&include_adult=false&page=" + safePage + "&query=" + enc);
        return parseItems(root, "movie", "HASIL PENCARIAN");
    }

    Detail fetchDetailSync(Item item) throws Exception {
        String type = "tv".equals(item.mediaType) ? "tv" : "movie";
        JSONObject idObj = apiGet("/" + type + "/" + item.id, "&append_to_response=videos,watch/providers,credits");
        if (idObj == null) {
            return new Detail(item, "", item.year, item.overview, "", Collections.emptyList(), Collections.emptyList());
        }

        String title = "tv".equals(type) ? idObj.optString("name", item.title) : idObj.optString("title", item.title);
        String orig = "tv".equals(type) ? idObj.optString("original_name", "") : idObj.optString("original_title", "");
        if (orig.equalsIgnoreCase(title)) orig = "";

        String date = "tv".equals(type) ? idObj.optString("first_air_date", "") : idObj.optString("release_date", "");
        String year = date.length() >= 4 ? date.substring(0, 4) : item.year;
        double rating = idObj.optDouble("vote_average", item.rating);

        String duration = "";
        if ("tv".equals(type)) {
            int seasons = idObj.optInt("number_of_seasons", 0);
            int eps = idObj.optInt("number_of_episodes", 0);
            if (seasons > 0) duration = seasons + " Season" + (eps > 0 ? " (" + eps + " Eps)" : "");
        } else {
            int mins = idObj.optInt("runtime", 0);
            if (mins >= 60) duration = (mins / 60) + "j " + (mins % 60) + "m";
            else if (mins > 0) duration = mins + " menit";
        }

        List<String> genreList = new ArrayList<>();
        JSONArray ga = idObj.optJSONArray("genres");
        if (ga != null) {
            for (int i = 0; i < Math.min(6, ga.length()); i++) {
                JSONObject g = ga.optJSONObject(i);
                String gn = g != null ? g.optString("name", "").trim() : "";
                if (!gn.isEmpty() && !genreList.contains(gn)) {
                    genreList.add(gn);
                }
            }
        }

        List<CastMember> castList = new ArrayList<>();
        JSONObject credits = idObj.optJSONObject("credits");
        JSONArray ca = credits != null ? credits.optJSONArray("cast") : null;
        if (ca != null) {
            for (int i = 0; i < ca.length() && castList.size() < 14; i++) {
                JSONObject c = ca.optJSONObject(i);
                if (c == null) continue;
                String cname = c.optString("name", "").trim();
                if (cname.isEmpty()) continue;
                String role = c.optString("character", "").trim();
                String pp = c.optString("profile_path", "").trim();
                if ("null".equals(pp)) pp = "";
                castList.add(new CastMember(cname, role, pp));
            }
        }

        StringBuilder meta = new StringBuilder();
        if (!year.isEmpty()) meta.append(year);
        if (!duration.isEmpty()) {
            if (meta.length() > 0) meta.append("  ·  ");
            meta.append(duration);
        }

        String synopsis = idObj.optString("overview", "").trim();
        String trailerKey = extractYoutubeTrailer(idObj.optJSONObject("videos"));

        // If Indonesian synopsis or trailer is missing, fetch English and auto-translate synopsis to Indonesian
        if (synopsis.isEmpty() || trailerKey.isEmpty()) {
            JSONObject enObj = apiGetWithLang("/" + type + "/" + item.id, "&append_to_response=videos", "en-US");
            if (enObj != null) {
                if (synopsis.isEmpty()) {
                    String enOv = enObj.optString("overview", "").trim();
                    if (!enOv.isEmpty()) {
                        synopsis = translateToIndonesian(enOv);
                    }
                }
                if (trailerKey.isEmpty()) trailerKey = extractYoutubeTrailer(enObj.optJSONObject("videos"));
            }
        }
        if (synopsis.isEmpty()) synopsis = "Sinopsis belum tersedia di TMDB.";

        JSONObject wp = idObj.optJSONObject("watch/providers");
        JSONObject wpRes = wp != null ? wp.optJSONObject("results") : null;
        JSONObject idReg = wpRes != null ? wpRes.optJSONObject("ID") : null;
        List<String> streamProvs = extractProvidersBuckets(idReg, new String[]{"flatrate", "free", "ads"});
        List<String> rentBuyProvs = extractProvidersBuckets(idReg, new String[]{"rent", "buy"});
        rentBuyProvs.removeAll(streamProvs);

        String poster = idObj.optString("poster_path", item.posterPath);
        String backdrop = idObj.optString("backdrop_path", item.backdropPath);
        String watchLbl = !streamProvs.isEmpty() ? "Tonton di " + streamProvs.get(0)
                : (!rentBuyProvs.isEmpty() ? "Sewa/Beli di " + rentBuyProvs.get(0) : item.watchLabel);
        Item enriched = new Item(item.id, type, title, year, rating, synopsis, poster, backdrop, watchLbl, item.kicker);
        return new Detail(enriched, orig, meta.toString(), synopsis, trailerKey, streamProvs, rentBuyProvs, genreList, castList);
    }

    private String translateToIndonesian(String text) {
        if (text == null || text.trim().isEmpty()) return "";
        String key = Integer.toHexString(text.hashCode()) + ":" + text.length();
        String cached = translationCache.get(key);
        if (cached != null) return cached;
        HttpURLConnection conn = null;
        try {
            String trimmed = text.length() > 1400 ? text.substring(0, 1400) : text;
            String urlStr = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=id&dt=t&q="
                    + URLEncoder.encode(trimmed, "UTF-8");
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(7000);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36");
            if (conn.getResponseCode() != 200) return text;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                char[] buf = new char[4096];
                int n;
                while ((n = br.read(buf)) >= 0) sb.append(buf, 0, n);
            }
            JSONArray root = new JSONArray(sb.toString());
            JSONArray segs = root.optJSONArray(0);
            if (segs != null) {
                StringBuilder out = new StringBuilder();
                for (int i = 0; i < segs.length(); i++) {
                    JSONArray seg = segs.optJSONArray(i);
                    if (seg != null && seg.length() > 0 && !seg.isNull(0)) {
                        out.append(seg.optString(0, ""));
                    }
                }
                String res = out.toString().trim();
                if (!res.isEmpty()) {
                    translationCache.put(key, res);
                    return res;
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return text;
    }

    private static String extractYoutubeTrailer(JSONObject videosObj) {
        if (videosObj == null) return "";
        JSONArray arr = videosObj.optJSONArray("results");
        if (arr == null) return "";
        String fallback = "";
        for (int i = 0; i < arr.length(); i++) {
            JSONObject v = arr.optJSONObject(i);
            if (v == null) continue;
            if (!"YouTube".equalsIgnoreCase(v.optString("site", ""))) continue;
            String key = v.optString("key", "").trim();
            if (key.isEmpty()) continue;
            String type = v.optString("type", "");
            if ("Trailer".equalsIgnoreCase(type)) return key;
            if (fallback.isEmpty() && "Teaser".equalsIgnoreCase(type)) fallback = key;
        }
        return fallback;
    }

    private static List<String> extractProviders(JSONObject idReg) {
        return extractProvidersBuckets(idReg, new String[]{"flatrate", "free", "ads", "rent", "buy"});
    }

    private static List<String> extractProvidersBuckets(JSONObject idReg, String[] buckets) {
        if (idReg == null) return new ArrayList<>();
        LinkedHashSet<String> set = new LinkedHashSet<>();
        for (String bucket : buckets) {
            JSONArray arr = idReg.optJSONArray(bucket);
            if (arr == null) continue;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject p = arr.optJSONObject(i);
                String name = p != null ? p.optString("provider_name", "").trim() : "";
                if (!name.isEmpty()) set.add(shortenProvider(name));
            }
        }
        return new ArrayList<>(set);
    }

    private static String shortenProvider(String name) {
        String l = name.toLowerCase(Locale.ROOT);
        if (l.contains("netflix")) return "Netflix";
        if (l.contains("hotstar") || l.contains("disney")) return "Disney+ Hotstar";
        if (l.contains("amazon") || l.contains("prime video")) return "Prime Video";
        if (l.contains("hbo") || l.equals("max") || l.startsWith("max ")) return "HBO Max";
        if (l.contains("apple tv")) return "Apple TV+";
        if (l.contains("vidio")) return "Vidio";
        if (l.contains("viu")) return "Viu";
        if (l.contains("vision")) return "Vision+";
        if (l.contains("catchplay")) return "CATCHPLAY+";
        if (l.contains("wetv") || l.contains("tencent")) return "WeTV";
        if (l.contains("iqiyi")) return "iQIYI";
        if (l.contains("bilibili") || l.contains("bstation")) return "Bstation";
        if (l.contains("klikfilm")) return "KlikFilm";
        if (l.contains("rcti")) return "RCTI+";
        if (l.contains("lionsgate")) return "Lionsgate Play";
        if (l.contains("mubi")) return "MUBI";
        if (l.contains("google play") || l.contains("google tv")) return "Google TV";
        if (l.contains("youtube")) return "YouTube";
        return name;
    }

    private static List<Item> parseItems(JSONObject root, String defaultType, String kicker) {
        List<Item> out = new ArrayList<>();
        if (root == null) return out;
        JSONArray arr = root.optJSONArray("results");
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String mt = o.optString("media_type", defaultType);
            if ("person".equals(mt)) continue;
            if (!"movie".equals(mt) && !"tv".equals(mt)) mt = defaultType;
            int id = o.optInt("id", 0);
            if (id <= 0) continue;
            String title = "tv".equals(mt) ? o.optString("name", "") : o.optString("title", "");
            if (title.trim().isEmpty()) {
                title = o.optString("original_title", o.optString("original_name", "")).trim();
            }
            if (title.isEmpty()) continue;
            String date = "tv".equals(mt) ? o.optString("first_air_date", "") : o.optString("release_date", "");
            String year = date.length() >= 4 ? date.substring(0, 4) : "";
            double rating = o.optDouble("vote_average", 0.0);
            String overview = o.optString("overview", "").trim();
            String poster = o.optString("poster_path", "");
            String backdrop = o.optString("backdrop_path", "");
            if ("null".equals(poster)) poster = "";
            if ("null".equals(backdrop)) backdrop = "";
            out.add(new Item(id, mt, title.trim(), year, rating, overview, poster, backdrop, "", kicker));
        }
        return out;
    }

    private JSONObject apiGet(String path, String extraQuery) throws Exception {
        return apiGetWithLang(path, extraQuery, "id-ID");
    }

    private JSONObject apiGetWithLang(String path, String extraQuery, String lang) throws Exception {
        String key = getApiKey(appCtx);
        if (key.isEmpty()) return null;
        boolean isBearer = key.length() > 48 && key.contains(".");
        String urlStr = BASE + path + "?language=" + lang
                + (isBearer ? "" : "&api_key=" + URLEncoder.encode(key, "UTF-8"))
                + (extraQuery == null ? "" : extraQuery);
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(10000);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", "CleanYourTV/3.0");
            if (isBearer) conn.setRequestProperty("Authorization", "Bearer " + key);
            if (conn.getResponseCode() != 200) return null;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                char[] buf = new char[4096];
                int n;
                while ((n = br.read(buf)) >= 0) sb.append(buf, 0, n);
            }
            return new JSONObject(sb.toString());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** Async cached image loader for posters & backdrops. */
    void bindImage(ImageView view, String urlStr, int maxW, int maxH, Handler main) {
        if (view == null) return;
        view.setTag(urlStr);
        if (urlStr == null || urlStr.isEmpty()) {
            view.setImageBitmap(null);
            return;
        }
        String cacheKey = urlStr + "@" + maxW;
        Bitmap hit = mem.get(cacheKey);
        if (hit != null && !hit.isRecycled()) {
            view.setImageBitmap(hit);
            return;
        }
        view.setImageBitmap(null);
        imgExec.execute(() -> {
            Bitmap bmp = loadBitmapDiskOrNet(urlStr, maxW, maxH);
            if (bmp != null) {
                mem.put(cacheKey, bmp);
                main.post(() -> {
                    if (urlStr.equals(view.getTag())) {
                        view.setImageBitmap(bmp);
                    }
                });
            }
        });
    }

    private Bitmap loadBitmapDiskOrNet(String urlStr, int maxW, int maxH) {
        String fname = Integer.toHexString(urlStr.hashCode()) + "_" + maxW + ".jpg";
        File f = new File(imgCacheDir, fname);
        if (f.exists() && f.length() > 256) {
            try {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inPreferredConfig = Bitmap.Config.RGB_565;
                Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
                if (b != null) return b;
            } catch (Throwable ignored) {
            }
        }
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(7000);
            conn.setReadTimeout(9000);
            conn.setRequestProperty("User-Agent", "CleanYourTV/3.0");
            if (conn.getResponseCode() != 200) return null;
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (InputStream in = conn.getInputStream()) {
                byte[] buf = new byte[8192];
                int n, total = 0;
                while ((n = in.read(buf)) >= 0) {
                    total += n;
                    if (total > 2 * 1024 * 1024) return null;
                    bos.write(buf, 0, n);
                }
            }
            byte[] bytes = bos.toByteArray();
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
            int sample = 1;
            while (bounds.outWidth / (sample * 2) >= maxW && bounds.outHeight / (sample * 2) >= maxH) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
            if (bmp != null) {
                try (FileOutputStream fos = new FileOutputStream(f)) {
                    bmp.compress(Bitmap.CompressFormat.JPEG, 86, fos);
                } catch (Throwable ignored) {
                }
            }
            return bmp;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private void saveHighlightsToDisk(List<Item> list) {
        try {
            JSONArray arr = new JSONArray();
            for (Item it : list) {
                JSONObject o = new JSONObject();
                o.put("id", it.id);
                o.put("mt", it.mediaType);
                o.put("t", it.title);
                o.put("y", it.year);
                o.put("r", it.rating);
                o.put("ov", it.overview);
                o.put("p", it.posterPath);
                o.put("b", it.backdropPath);
                o.put("w", it.watchLabel);
                o.put("k", it.kicker);
                arr.put(o);
            }
            appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY_HIGHLIGHTS_JSON, arr.toString())
                    .putLong(KEY_HIGHLIGHTS_TS, System.currentTimeMillis())
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    private void loadHighlightsFromDisk() {
        try {
            String raw = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(KEY_HIGHLIGHTS_JSON, "");
            if (raw == null || raw.isEmpty()) return;
            JSONArray arr = new JSONArray(raw);
            List<Item> out = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                out.add(new Item(
                        o.optInt("id", 0),
                        o.optString("mt", "movie"),
                        o.optString("t", ""),
                        o.optString("y", ""),
                        o.optDouble("r", 0.0),
                        o.optString("ov", ""),
                        o.optString("p", ""),
                        o.optString("b", ""),
                        o.optString("w", ""),
                        o.optString("k", "TRENDING FILM")
                ));
            }
            if (!out.isEmpty()) cachedHighlights = out;
        } catch (Throwable ignored) {
        }
    }
}
