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
    private static final String KEY_HIGHLIGHTS_JSON = "highlights_cache_v2";
    private static final String KEY_HIGHLIGHTS_TS = "highlights_ts_v2";
    private static final long HIGHLIGHTS_TTL_MS = 30 * 60_000L;
    private static final String BASE = "https://api.themoviedb.org/3";
    private static final String IMG_POSTER = "https://image.tmdb.org/t/p/w342";
    private static final String IMG_BACKDROP = "https://image.tmdb.org/t/p/w780";
    private static final String IMG_PROFILE = "https://image.tmdb.org/t/p/w185";

    static final String[][] CATEGORIES = {
            {"latest_all", "Terbaru"},
            {"trending", "Trending ID"},
            {"now_playing_id", "Bioskop ID"},
            {"ext_imdb", "IMDb Terbaru"},
            {"ext_appletv", "Apple TV"},
            {"ext_tvmaze", "TVMaze Live"},
            {"ext_anilist", "AniList Airing"},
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

    static String categoryLabel(Context ctx, String catId) {
        if (catId == null) return "";
        switch (catId) {
            case "latest_all": return LauncherLocale.pick(ctx, "Terbaru · Semua", "Latest · All");
            case "trending": return LauncherLocale.pick(ctx, "Trending Hari Ini", "Trending Today");
            case "now_playing_id": return LauncherLocale.pick(ctx, "Bioskop Terbaru", "Now in Theaters");
            case "ext_imdb": return LauncherLocale.pick(ctx, "IMDb Terbaru", "IMDb Latest");
            case "ext_appletv": return "Apple TV";
            case "ext_tvmaze": return LauncherLocale.pick(ctx, "TVMaze Tayang", "TVMaze Live");
            case "ext_anilist": return LauncherLocale.pick(ctx, "AniList Airing", "AniList Airing");
            case "film_id": return LauncherLocale.pick(ctx, "Film Indonesia", "Indonesian Movies");
            case "horor_id": return LauncherLocale.pick(ctx, "Horor Indonesia", "Indonesian Horror");
            case "komedi_drama_id": return LauncherLocale.pick(ctx, "Komedi & Drama ID", "ID Comedy & Drama");
            case "terbaru_id": return LauncherLocale.pick(ctx, "Rilis ID Terbaru", "Latest ID Releases");
            case "series_id": return LauncherLocale.pick(ctx, "Series Indonesia", "Indonesian Series");
            case "drakor": return LauncherLocale.pick(ctx, "Drakor", "K-Drama");
            case "anime": return "Anime";
            case "aksi_scifi": return LauncherLocale.pick(ctx, "Aksi & Sci-Fi", "Action & Sci-Fi");
            case "upcoming_id": return LauncherLocale.pick(ctx, "Segera Tayang", "Upcoming");
            default:
                for (String[] c : CATEGORIES) if (catId.equals(c[0])) return c[1];
                return catId;
        }
    }

    static int appTabColor(String catId) {
        if (catId == null) return 0;
        switch (catId) {
            case "latest_all": return 0xFF38BDF8;
            case "ext_imdb": return 0xFFF5C518;
            case "ext_appletv": return 0xFFE2E8F0;
            case "ext_tvmaze": return 0xFF3C948B;
            case "ext_anilist": return 0xFF02A9FF;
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
        final String kicker;     // e.g. "BIOSKOP TERBARU" / "RILIS TERBARU"
        final String sourceName; // e.g. "TMDB", "IMDb", "Apple TV", "TVMaze", "AniList"

        Item(int id, String mediaType, String title, String year, double rating,
             String overview, String posterPath, String backdropPath, String watchLabel, String kicker) {
            this(id, mediaType, title, year, rating, overview, posterPath, backdropPath, watchLabel, kicker, "TMDB");
        }

        Item(int id, String mediaType, String title, String year, double rating,
             String overview, String posterPath, String backdropPath, String watchLabel, String kicker, String sourceName) {
            this.id = id;
            this.mediaType = mediaType == null ? "movie" : mediaType;
            this.title = title == null ? "" : title;
            this.year = year == null ? "" : year;
            this.rating = rating;
            this.overview = overview == null ? "" : overview;
            this.posterPath = posterPath == null ? "" : posterPath;
            this.backdropPath = backdropPath == null ? "" : backdropPath;
            this.watchLabel = watchLabel == null ? "" : watchLabel;
            this.kicker = kicker == null ? "" : kicker;
            this.sourceName = (sourceName == null || sourceName.isEmpty()) ? "TMDB" : sourceName;
        }

        String posterUrl() {
            if (posterPath == null || posterPath.isEmpty()) return "";
            return posterPath.startsWith("http") ? posterPath : (IMG_POSTER + posterPath);
        }

        String backdropUrl() {
            if (backdropPath == null || backdropPath.isEmpty()) return "";
            return backdropPath.startsWith("http") ? backdropPath : (IMG_BACKDROP + backdropPath);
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
            shared.catCacheTs.clear();
            shared.cachedHighlights = Collections.emptyList();
        }
    }

    /** Clears cached locale-specific catalog labels & triggers fresh fetch after launcher language switch. */
    static void invalidateCacheForLocaleChange(Context ctx) {
        if (ctx != null) {
            try {
                ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .edit().remove(KEY_HIGHLIGHTS_TS).apply();
            } catch (Throwable ignored) {}
        }
        if (shared != null) {
            shared.catCache.clear();
            shared.catCacheTs.clear();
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
    private final Map<String, Long> catCacheTs = new ConcurrentHashMap<>();
    private static final long CAT_CACHE_TTL_MS = 30 * 60_000L;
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

    void clearMemory() {
        mem.evictAll();
    }

    List<Item> highlightsSnapshot() {
        return cachedHighlights;
    }

    void refreshHighlightsIfNeeded(Handler main, Runnable onUpdated) {
        if (highlightsLoading) return;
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
        boolean isId = LauncherLocale.isIndonesian(appCtx);
        // Rotate offset every 30 min so slides always feel fresh instead of repeating the same top 2 items all day
        int slot = (int) ((System.currentTimeMillis() / (30 * 60_000L)) % 6L);

        if (hasApiKey(appCtx)) {
            try {
                List<Item> bioskop = fetchCategorySync("now_playing_id");
                addRotatedUnique(out, seen, bioskop, slot, 2,
                        isId ? "BIOSKOP TERBARU" : "NOW IN THEATERS", true);
            } catch (Throwable ignored) {}
            try {
                List<Item> terbaru = fetchCategorySync("terbaru_id");
                addRotatedUnique(out, seen, terbaru, slot, 1,
                        isId ? "RILIS ID TERBARU" : "LATEST RELEASES", true);
            } catch (Throwable ignored) {}
            try {
                List<Item> trendingDay = fetchTmdbDailyAndOnAirSync();
                addRotatedUnique(out, seen, trendingDay, slot, 2,
                        isId ? "TRENDING HARI INI" : "TRENDING TODAY", true);
            } catch (Throwable ignored) {}
            try {
                List<Item> upcoming = fetchCategorySync("upcoming_id");
                addRotatedUnique(out, seen, upcoming, slot, 1,
                        isId ? "SEGERA TAYANG" : "COMING SOON", true);
            } catch (Throwable ignored) {}
        }

        // External keyless live catalogs (always fresh, work with or without TMDB API key!)
        try {
            List<Item> imdb = fetchCinemetaLatestSync();
            addRotatedUnique(out, seen, imdb, slot, hasApiKey(appCtx) ? 2 : 4,
                    isId ? "RILIS TERBARU" : "LATEST RELEASES", false);
        } catch (Throwable ignored) {}
        try {
            List<Item> apple = fetchAppleTvMoviesSync();
            addRotatedUnique(out, seen, apple, slot, hasApiKey(appCtx) ? 1 : 2,
                    isId ? "TOP FILM" : "TOP MOVIES", false);
        } catch (Throwable ignored) {}
        try {
            List<Item> tvmaze = fetchTvMazeLiveSync();
            addRotatedUnique(out, seen, tvmaze, slot, hasApiKey(appCtx) ? 1 : 2,
                    isId ? "TAYANG HARI INI" : "AIRING TODAY", false);
        } catch (Throwable ignored) {}
        try {
            List<Item> anilist = fetchAniListAiringSync();
            addRotatedUnique(out, seen, anilist, slot, 1,
                    isId ? "ANIME AIRING" : "AIRING ANIME", false);
        } catch (Throwable ignored) {}

        // Interleave sources so consecutive slides showcase different catalogs & categories
        if (out.size() > 3) {
            Collections.shuffle(out, new java.util.Random(System.currentTimeMillis() / (30 * 60_000L)));
        }
        return out;
    }

    private void addRotatedUnique(List<Item> dest, LinkedHashSet<String> seen,
                                  List<Item> src, int slotOffset, int maxTake,
                                  String kicker, boolean lookupTmdbProviders) {
        if (src == null || src.isEmpty() || maxTake <= 0) return;
        int n = src.size();
        int start = n > maxTake ? (slotOffset % Math.min(n, 6)) : 0;
        int added = 0;
        for (int step = 0; step < n && added < maxTake; step++) {
            Item it = src.get((start + step) % n);
            if (it == null || it.title.isEmpty()) continue;
            if ((it.posterPath == null || it.posterPath.isEmpty())
                    && (it.backdropPath == null || it.backdropPath.isEmpty())) continue;
            String normTitle = it.title.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
            if (normTitle.isEmpty() || !seen.add(normTitle)) continue;
            String watch = it.watchLabel;
            if ((watch == null || watch.isEmpty()) && lookupTmdbProviders && it.id > 0) {
                watch = fetchWatchLabelSync(it.mediaType, it.id, kicker);
            }
            String k = (kicker != null && !kicker.isEmpty()) ? kicker : it.kicker;
            dest.add(new Item(it.id, it.mediaType, it.title, it.year, it.rating,
                    it.overview, it.posterPath, it.backdropPath, watch, k, it.sourceName));
            added++;
        }
    }

    private List<Item> fetchTmdbDailyAndOnAirSync() throws Exception {
        String lang = LauncherLocale.isIndonesian(appCtx) ? "id-ID" : "en-US";
        List<Item> out = new ArrayList<>();
        try {
            JSONObject d = apiGetWithLang("/trending/all/day", "&page=1", lang);
            out.addAll(parseItems(d, "movie", LauncherLocale.pick(appCtx, "TRENDING HARI INI", "TRENDING TODAY")));
        } catch (Throwable ignored) {}
        try {
            JSONObject tv = apiGetWithLang("/tv/on_the_air", "&page=1", lang);
            List<Item> onAir = parseItems(tv, "tv", LauncherLocale.pick(appCtx, "SERIAL TERBARU", "NEW SERIES AIRING"));
            for (int i = 0; i < Math.min(8, onAir.size()); i++) {
                out.add(Math.min(out.size(), i * 2 + 1), onAir.get(i));
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private String httpGetRaw(String urlStr, int timeoutMs) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", "CleanYourTV/3.4");
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) return null;
                conn = (HttpURLConnection) new URL(loc).openConnection();
                conn.setConnectTimeout(timeoutMs);
                conn.setReadTimeout(timeoutMs);
                conn.setRequestProperty("Accept", "application/json");
                conn.setRequestProperty("User-Agent", "CleanYourTV/3.4");
                code = conn.getResponseCode();
            }
            if (code != 200) return null;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                char[] buf = new char[4096];
                int n;
                while ((n = br.read(buf)) >= 0) sb.append(buf, 0, n);
            }
            return sb.toString();
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** External Source 1: IMDb / Cinemeta live public catalog (movies + series, newest releases first). */
    private List<Item> fetchCinemetaLatestSync() {
        List<Item> movies = parseCinemetaEndpoint("https://v3-cinemeta.strem.io/catalog/movie/top.json", "movie");
        List<Item> series = parseCinemetaEndpoint("https://v3-cinemeta.strem.io/catalog/series/top.json", "tv");
        List<Item> merged = new ArrayList<>();
        int max = Math.max(movies.size(), series.size());
        for (int i = 0; i < max && merged.size() < 40; i++) {
            if (i < movies.size()) merged.add(movies.get(i));
            if (i < series.size()) merged.add(series.get(i));
        }
        return merged;
    }

    private List<Item> parseCinemetaEndpoint(String url, String mediaType) {
        List<Item> out = new ArrayList<>();
        try {
            String raw = httpGetRaw(url, 7000);
            if (raw == null || raw.isEmpty()) return out;
            JSONArray metas = new JSONObject(raw).optJSONArray("metas");
            if (metas == null) return out;
            String kicker = LauncherLocale.pick(appCtx,
                    "tv".equals(mediaType) ? "SERIES TERBARU" : "FILM TERBARU",
                    "tv".equals(mediaType) ? "LATEST SERIES" : "LATEST MOVIES");
            for (int i = 0; i < metas.length() && out.size() < 24; i++) {
                JSONObject o = metas.optJSONObject(i);
                if (o == null) continue;
                String title = o.optString("name", "").trim();
                if (title.isEmpty()) continue;
                String poster = o.optString("poster", "").trim();
                String bg = o.optString("background", "").trim();
                if (poster.isEmpty() && bg.isEmpty()) continue;
                String year = o.optString("releaseInfo", o.optString("year", "")).trim();
                if (year.length() >= 4) year = year.substring(0, 4);
                double rating = 0.0;
                try {
                    String rs = o.optString("imdbRating", "").trim();
                    if (!rs.isEmpty()) rating = Double.parseDouble(rs);
                } catch (Throwable ignored) {}
                String desc = o.optString("description", "").trim();
                int tmdbId = o.optInt("moviedb_id", 0);
                JSONArray gArr = o.optJSONArray("genre");
                String watch = "";
                if (gArr != null && gArr.length() > 0) {
                    watch = gArr.optString(0, "") + (gArr.length() > 1 ? " · " + gArr.optString(1, "") : "");
                }
                if (watch.isEmpty()) watch = LauncherLocale.pick(appCtx, "Katalog IMDb / Cinemeta", "IMDb / Cinemeta Catalog");
                out.add(new Item(tmdbId, mediaType, title, year, rating, desc, poster, bg, watch, kicker, "IMDb"));
            }
        } catch (Throwable t) {
            Log.w(TAG, "fetchCinemeta error: " + t.getMessage());
        }
        return out;
    }

    /** External Source 2: Apple TV / iTunes Store Top Movies RSS (region-adaptive ID/US). */
    private List<Item> fetchAppleTvMoviesSync() {
        List<Item> out = new ArrayList<>();
        try {
            String region = LauncherLocale.isIndonesian(appCtx) ? "id" : "us";
            String raw = httpGetRaw("https://itunes.apple.com/" + region + "/rss/topmovies/limit=25/json", 7000);
            if (raw == null || raw.isEmpty()) return out;
            JSONObject feed = new JSONObject(raw).optJSONObject("feed");
            JSONArray entries = feed != null ? feed.optJSONArray("entry") : null;
            if (entries == null) return out;
            String kicker = LauncherLocale.pick(appCtx, "TOP APPLE TV", "APPLE TV TOP");
            for (int i = 0; i < entries.length(); i++) {
                JSONObject e = entries.optJSONObject(i);
                if (e == null) continue;
                JSONObject nameObj = e.optJSONObject("im:name");
                String title = nameObj != null ? nameObj.optString("label", "").trim() : "";
                if (title.isEmpty()) continue;
                String poster = "";
                JSONArray imgs = e.optJSONArray("im:image");
                if (imgs != null && imgs.length() > 0) {
                    JSONObject lastImg = imgs.optJSONObject(imgs.length() - 1);
                    if (lastImg != null) {
                        poster = lastImg.optString("label", "").trim()
                                .replaceAll("/\\d+x\\d+bb\\.", "/600x900bb.");
                    }
                }
                if (poster.isEmpty()) continue;
                String year = "";
                JSONObject rel = e.optJSONObject("im:releaseDate");
                if (rel != null) {
                    String rl = rel.optString("label", "");
                    if (rl.length() >= 4) year = rl.substring(0, 4);
                }
                String genre = "";
                JSONObject cat = e.optJSONObject("category");
                if (cat != null) {
                    JSONObject attr = cat.optJSONObject("attributes");
                    if (attr != null) genre = attr.optString("label", "").trim();
                }
                JSONObject sumObj = e.optJSONObject("summary");
                String overview = sumObj != null ? sumObj.optString("label", "").trim() : "";
                String watch = genre.isEmpty()
                        ? LauncherLocale.pick(appCtx, "Tersedia di Apple TV", "Available on Apple TV")
                        : "Apple TV · " + genre;
                out.add(new Item(0, "movie", title, year, 0.0, overview, poster, "", watch, kicker, "Apple TV"));
            }
        } catch (Throwable t) {
            Log.w(TAG, "fetchAppleTv error: " + t.getMessage());
        }
        return out;
    }

    /** External Source 3: TVMaze Live Streaming/Web Episodes Airing Today (Netflix, HBO, Disney+, Apple TV+, Prime). */
    private List<Item> fetchTvMazeLiveSync() {
        List<Item> out = new ArrayList<>();
        try {
            String raw = httpGetRaw("https://api.tvmaze.com/schedule/web", 7000);
            if (raw == null || raw.isEmpty()) return out;
            JSONArray arr = new JSONArray(raw);
            LinkedHashSet<Integer> seenShows = new LinkedHashSet<>();
            String kicker = LauncherLocale.pick(appCtx, "TAYANG HARI INI", "AIRING TODAY");
            for (int i = 0; i < arr.length() && out.size() < 24; i++) {
                JSONObject ep = arr.optJSONObject(i);
                if (ep == null) continue;
                JSONObject emb = ep.optJSONObject("_embedded");
                JSONObject show = emb != null ? emb.optJSONObject("show") : null;
                if (show == null) continue;
                int showId = show.optInt("id", 0);
                if (showId <= 0 || !seenShows.add(showId)) continue;
                String lang = show.optString("language", "");
                if (!"English".equalsIgnoreCase(lang) && !"Korean".equalsIgnoreCase(lang)
                        && !"Japanese".equalsIgnoreCase(lang) && !"Indonesian".equalsIgnoreCase(lang)) {
                    continue;
                }
                JSONObject img = show.optJSONObject("image");
                String poster = img != null ? img.optString("original", img.optString("medium", "")).trim() : "";
                if (poster.isEmpty()) continue;
                String title = show.optString("name", "").trim();
                if (title.isEmpty()) continue;
                String premiered = show.optString("premiered", "");
                String year = premiered.length() >= 4 ? premiered.substring(0, 4) : "";
                JSONObject rObj = show.optJSONObject("rating");
                double rating = rObj != null && !rObj.isNull("average") ? rObj.optDouble("average", 0.0) : 0.0;
                JSONObject wc = show.optJSONObject("webChannel");
                String netName = wc != null ? wc.optString("name", "").trim() : "";
                int season = ep.optInt("season", 0);
                int num = ep.optInt("number", 0);
                String epTag = (season > 0 && num > 0) ? ("S" + season + "E" + num) : "";
                String watch = !netName.isEmpty()
                        ? LauncherLocale.pick(appCtx, "Tayang di ", "Airing on ") + netName + (epTag.isEmpty() ? "" : " · " + epTag)
                        : (epTag.isEmpty() ? LauncherLocale.pick(appCtx, "Episode Baru Hari Ini", "New Episode Today") : epTag);
                String summary = show.optString("summary", "").replaceAll("<[^>]+>", "").trim();
                out.add(new Item(0, "tv", title, year, rating, summary, poster, "", watch, kicker, "TVMaze"));
            }
        } catch (Throwable t) {
            Log.w(TAG, "fetchTvMaze error: " + t.getMessage());
        }
        return out;
    }

    /** External Source 4: AniList Currently Airing / Releasing Trending Anime (HD cover + 16:9 banner). */
    private List<Item> fetchAniListAiringSync() {
        List<Item> out = new ArrayList<>();
        HttpURLConnection conn = null;
        try {
            String query = "{\"query\":\"{ Page(page:1,perPage:20){ media(type:ANIME,status:RELEASING,sort:TRENDING_DESC){ id title{romaji english} coverImage{large} bannerImage averageScore seasonYear genres description(asHtml:false) } } }\"}";
            conn = (HttpURLConnection) new URL("https://graphql.anilist.co").openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(7000);
            conn.setReadTimeout(7000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", "CleanYourTV/3.4");
            try (java.io.OutputStream os = conn.getOutputStream()) {
                os.write(query.getBytes(StandardCharsets.UTF_8));
            }
            if (conn.getResponseCode() != 200) return out;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                char[] buf = new char[4096];
                int n;
                while ((n = br.read(buf)) >= 0) sb.append(buf, 0, n);
            }
            JSONObject data = new JSONObject(sb.toString()).optJSONObject("data");
            JSONObject page = data != null ? data.optJSONObject("Page") : null;
            JSONArray arr = page != null ? page.optJSONArray("media") : null;
            if (arr == null) return out;
            String kicker = LauncherLocale.pick(appCtx, "ANIME AIRING", "AIRING ANIME");
            for (int i = 0; i < arr.length(); i++) {
                JSONObject m = arr.optJSONObject(i);
                if (m == null) continue;
                JSONObject tObj = m.optJSONObject("title");
                String title = tObj != null ? tObj.optString("english", "").trim() : "";
                if (title.isEmpty() || "null".equals(title)) {
                    title = tObj != null ? tObj.optString("romaji", "").trim() : "";
                }
                if (title.isEmpty()) continue;
                JSONObject cov = m.optJSONObject("coverImage");
                String poster = cov != null ? cov.optString("large", "").trim() : "";
                String banner = m.optString("bannerImage", "").trim();
                if ("null".equals(banner)) banner = "";
                if (poster.isEmpty() && banner.isEmpty()) continue;
                int score = m.optInt("averageScore", 0);
                double rating = score > 0 ? (score / 10.0) : 0.0;
                int yr = m.optInt("seasonYear", 0);
                String year = yr > 0 ? String.valueOf(yr) : "";
                String desc = m.optString("description", "").replaceAll("<[^>]+>", "").trim();
                JSONArray gArr = m.optJSONArray("genres");
                String watch = "";
                if (gArr != null && gArr.length() > 0) {
                    watch = gArr.optString(0, "") + (gArr.length() > 1 ? " · " + gArr.optString(1, "") : "");
                }
                if (watch.isEmpty()) watch = LauncherLocale.pick(appCtx, "Anime Sedang Tayang", "Currently Airing Anime");
                out.add(new Item(0, "tv", title, year, rating, desc, poster, banner, watch, kicker, "AniList"));
            }
        } catch (Throwable t) {
            Log.w(TAG, "fetchAniList error: " + t.getMessage());
        } finally {
            if (conn != null) conn.disconnect();
        }
        return out;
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

    /** Unified Latest Multi-Source feed for MovieHub Tab 0 (TMDB daily/theaters/on-air + IMDb + Apple TV + TVMaze + AniList). */
    private List<Item> fetchUnifiedLatestSync() {
        List<List<Item>> buckets = new ArrayList<>();
        if (hasApiKey(appCtx)) {
            try { buckets.add(fetchCategoryPageSync("now_playing_id", 1)); } catch (Throwable ignored) {}
            try { buckets.add(fetchTmdbDailyAndOnAirSync()); } catch (Throwable ignored) {}
            try { buckets.add(fetchCategoryPageSync("terbaru_id", 1)); } catch (Throwable ignored) {}
            try { buckets.add(fetchCategoryPageSync("upcoming_id", 1)); } catch (Throwable ignored) {}
        }
        try { buckets.add(fetchCinemetaLatestSync()); } catch (Throwable ignored) {}
        try { buckets.add(fetchAppleTvMoviesSync()); } catch (Throwable ignored) {}
        try { buckets.add(fetchTvMazeLiveSync()); } catch (Throwable ignored) {}
        try { buckets.add(fetchAniListAiringSync()); } catch (Throwable ignored) {}

        List<Item> merged = new ArrayList<>();
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        int maxLen = 0;
        for (List<Item> b : buckets) if (b != null && b.size() > maxLen) maxLen = b.size();
        for (int idx = 0; idx < maxLen && merged.size() < 60; idx++) {
            for (List<Item> b : buckets) {
                if (b == null || idx >= b.size()) continue;
                Item it = b.get(idx);
                if (it == null || it.title.isEmpty()) continue;
                if (it.posterUrl().isEmpty() && it.backdropUrl().isEmpty()) continue;
                String norm = it.title.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
                if (norm.isEmpty() || !seen.add(norm)) continue;
                merged.add(it);
                if (merged.size() >= 60) break;
            }
        }
        return merged;
    }

    List<Item> fetchCategoryPageSync(String catId, int page) throws Exception {
        int safePage = Math.max(1, page);
        String cacheKey = catId + ":p" + safePage;
        List<Item> cached = catCache.get(cacheKey);
        Long ts = catCacheTs.get(cacheKey);
        if (cached != null && !cached.isEmpty() && ts != null
                && (System.currentTimeMillis() - ts) < CAT_CACHE_TTL_MS) {
            return cached;
        }

        if ("latest_all".equals(catId)) {
            List<Item> all = safePage == 1 ? fetchUnifiedLatestSync() : Collections.emptyList();
            if (!all.isEmpty()) {
                catCache.put(cacheKey, all);
                catCacheTs.put(cacheKey, System.currentTimeMillis());
            }
            return all;
        }
        if ("ext_imdb".equals(catId)) {
            List<Item> ext = safePage == 1 ? fetchCinemetaLatestSync() : Collections.emptyList();
            if (!ext.isEmpty()) {
                catCache.put(cacheKey, ext);
                catCacheTs.put(cacheKey, System.currentTimeMillis());
            }
            return ext;
        }
        if ("ext_appletv".equals(catId)) {
            List<Item> ext = safePage == 1 ? fetchAppleTvMoviesSync() : Collections.emptyList();
            if (!ext.isEmpty()) {
                catCache.put(cacheKey, ext);
                catCacheTs.put(cacheKey, System.currentTimeMillis());
            }
            return ext;
        }
        if ("ext_tvmaze".equals(catId)) {
            List<Item> ext = safePage == 1 ? fetchTvMazeLiveSync() : Collections.emptyList();
            if (!ext.isEmpty()) {
                catCache.put(cacheKey, ext);
                catCacheTs.put(cacheKey, System.currentTimeMillis());
            }
            return ext;
        }
        if ("ext_anilist".equals(catId)) {
            List<Item> ext = safePage == 1 ? fetchAniListAiringSync() : Collections.emptyList();
            if (!ext.isEmpty()) {
                catCache.put(cacheKey, ext);
                catCacheTs.put(cacheKey, System.currentTimeMillis());
            }
            return ext;
        }
        if (catId != null && catId.startsWith("app_")) {
            List<Item> provList = fetchProviderCatalogPage(catId, safePage);
            if (!provList.isEmpty()) {
                catCache.put(cacheKey, provList);
                catCacheTs.put(cacheKey, System.currentTimeMillis());
            }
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
                path = "/trending/all/day";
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
        if (!list.isEmpty()) {
            catCache.put(cacheKey, list);
            catCacheTs.put(cacheKey, System.currentTimeMillis());
        }
        return list;
    }

    List<Item> searchSync(String query) throws Exception {
        return searchPageSync(query, 1);
    }

    List<Item> searchPageSync(String query, int page) throws Exception {
        if (query == null || query.trim().isEmpty()) return Collections.emptyList();
        int safePage = Math.max(1, page);
        String qTrim = query.trim();
        List<Item> out = new ArrayList<>();
        LinkedHashSet<String> seen = new LinkedHashSet<>();

        if (hasApiKey(appCtx)) {
            String enc = URLEncoder.encode(qTrim, "UTF-8");
            JSONObject root = apiGet("/search/multi", "&include_adult=false&page=" + safePage + "&query=" + enc);
            for (Item it : parseItems(root, "movie", LauncherLocale.pick(appCtx, "HASIL PENCARIAN", "SEARCH RESULT"))) {
                String norm = it.title.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
                if (!norm.isEmpty() && seen.add(norm)) out.add(it);
            }
        }
        // On page 1 also search live across TVMaze & IMDb/Apple TV/AniList so results span all sources!
        if (safePage == 1) {
            try {
                String raw = httpGetRaw("https://api.tvmaze.com/search/shows?q=" + URLEncoder.encode(qTrim, "UTF-8"), 6000);
                if (raw != null && !raw.isEmpty()) {
                    JSONArray arr = new JSONArray(raw);
                    for (int i = 0; i < arr.length() && i < 12; i++) {
                        JSONObject row = arr.optJSONObject(i);
                        JSONObject show = row != null ? row.optJSONObject("show") : null;
                        if (show == null) continue;
                        String title = show.optString("name", "").trim();
                        JSONObject img = show.optJSONObject("image");
                        String poster = img != null ? img.optString("original", img.optString("medium", "")).trim() : "";
                        if (title.isEmpty() || poster.isEmpty()) continue;
                        String norm = title.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
                        if (norm.isEmpty() || !seen.add(norm)) continue;
                        String prem = show.optString("premiered", "");
                        String yr = prem.length() >= 4 ? prem.substring(0, 4) : "";
                        JSONObject rObj = show.optJSONObject("rating");
                        double rating = rObj != null && !rObj.isNull("average") ? rObj.optDouble("average", 0.0) : 0.0;
                        String sum = show.optString("summary", "").replaceAll("<[^>]+>", "").trim();
                        out.add(new Item(0, "tv", title, yr, rating, sum, poster, "", "TVMaze", "TVMAZE", "TVMaze"));
                    }
                }
            } catch (Throwable ignored) {}
            String qLow = qTrim.toLowerCase(Locale.ROOT);
            for (String cat : new String[]{"ext_imdb", "ext_appletv", "ext_anilist"}) {
                try {
                    for (Item it : fetchCategoryPageSync(cat, 1)) {
                        if (it != null && it.title.toLowerCase(Locale.ROOT).contains(qLow)) {
                            String norm = it.title.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
                            if (!norm.isEmpty() && seen.add(norm)) out.add(it);
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }
        return out;
    }

    Detail fetchDetailSync(Item item) throws Exception {
        String type = "tv".equals(item.mediaType) ? "tv" : "movie";
        JSONObject idObj = (item.id > 0 && hasApiKey(appCtx))
                ? apiGet("/" + type + "/" + item.id, "&append_to_response=videos,watch/providers,credits")
                : null;
        if (idObj == null) {
            String syn = item.overview != null ? item.overview.trim() : "";
            if (!syn.isEmpty() && LauncherLocale.isIndonesian(appCtx) && !"TMDB".equals(item.sourceName)) {
                syn = translateToIndonesian(syn);
            }
            if (syn.isEmpty()) {
                syn = LauncherLocale.pick(appCtx,
                        "Sinopsis belum tersedia dari sumber " + item.sourceName + ".",
                        "Synopsis not available from " + item.sourceName + ".");
            }
            String meta = (item.year.isEmpty() ? "" : item.year + "  ·  ") + item.sourceName;
            return new Detail(item, "", meta, syn, "", Collections.emptyList(), Collections.emptyList());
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
        String watchLbl = !streamProvs.isEmpty() ? LauncherLocale.pick(appCtx, "Tonton di ", "Watch on ") + streamProvs.get(0)
                : (!rentBuyProvs.isEmpty() ? LauncherLocale.pick(appCtx, "Sewa/Beli di ", "Rent/Buy on ") + rentBuyProvs.get(0) : item.watchLabel);
        Item enriched = new Item(item.id, type, title, year, rating, synopsis, poster, backdrop, watchLbl, item.kicker, item.sourceName);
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
                o.put("s", it.sourceName);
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
                        o.optString("k", "TRENDING FILM"),
                        o.optString("s", "TMDB")
                ));
            }
            if (!out.isEmpty()) cachedHighlights = out;
        } catch (Throwable ignored) {
        }
    }
}
