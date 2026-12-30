package com.gathin.tvhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Handler;
import android.util.Log;
import android.util.LruCache;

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
import java.nio.charset.StandardCharsets;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Resolves rich 16:9 content backdrops (NOT app icons) representing the focused app:
 * 1. Live TMDB textless 16:9 cinema backdrops tailored per streaming provider (Netflix, Vidio,
 *    Vision+, RCTI+, Viu, Bstation, MovieBox, Disney+, Prime Video, HBO Max, Apple TV+).
 * 2. Live Android TV Channel content thumbnails (YouTube, TizenTube, or any app publishing
 *    Preview Channels).
 * 3. Curated verified HD photography for Sports/IPTV, Music, Prayer Times, Weather, and Sleep Timer.
 * 4. Returns null for utility/system apps so the launcher falls back cleanly to its ambient gradient.
 */
final class AppBackdropProvider {
    private static final String TAG = "TvHomeBackdrop";
    private static final long DISK_TTL_MS = 24L * 60L * 60L * 1000L; // refresh daily
    private static final int TARGET_W = 960;
    private static final int TARGET_H = 540;

    // Verified 200 OK 16:9 photography URLs (no logos/icons)
    private static final String URL_STADIUM = "https://images.unsplash.com/photo-1522778119026-d647f0596c20?w=1280&h=720&fit=crop&q=80";
    private static final String URL_BROADCAST = "https://images.unsplash.com/photo-1593784991095-a205069470b6?w=1280&h=720&fit=crop&q=80";
    private static final String URL_MUSIC = "https://images.unsplash.com/photo-1511671782779-c97d3d27a1d4?w=1280&h=720&fit=crop&q=80";
    private static final String URL_MOSQUE = "https://images.unsplash.com/photo-1564769625905-50e93615e769?w=1280&h=720&fit=crop&q=80";
    private static final String URL_WEATHER = "https://images.unsplash.com/photo-1534088568595-a066f410bcda?w=1280&h=720&fit=crop&q=80";
    private static final String URL_NIGHT = "https://images.unsplash.com/photo-1519681393784-d120267933ba?w=1280&h=720&fit=crop&q=80";
    private static final String URL_CINEMA = "https://images.unsplash.com/photo-1489599849927-2ee91cede3ba?w=1280&h=720&fit=crop&q=80";
    private static final String URL_CREATOR = "https://images.unsplash.com/photo-1574717024653-61fd2cf4d44d?w=1280&h=720&fit=crop&q=80";
    private static final String URL_ANIME = "https://images.unsplash.com/photo-1540959733332-eab4deabeeaf?w=1280&h=720&fit=crop&q=80";
    private static final String URL_GAMING = "https://images.unsplash.com/photo-1542751371-adc38448a05e?w=1280&h=720&fit=crop&q=80";
    private static final String URL_NEWS = "https://images.unsplash.com/photo-1495020689067-958852a7765e?w=1280&h=720&fit=crop&q=80";

    interface Callback {
        void onBackdrop(String pkg, Bitmap bitmap);
    }

    private final Context appCtx;
    private final File cacheDir;
    private final ExecutorService io = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "tvhome-backdrop");
        t.setDaemon(true);
        return t;
    });
    private final LruCache<String, Bitmap> memCache = new LruCache<String, Bitmap>(8 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };
    private final Map<String, Boolean> negativeCache = new ConcurrentHashMap<>();
    private final Map<String, Boolean> inFlight = new ConcurrentHashMap<>();

    AppBackdropProvider(Context ctx) {
        this.appCtx = ctx.getApplicationContext();
        this.cacheDir = new File(appCtx.getCacheDir(), "app_backdrops_v2");
        if (!cacheDir.exists()) cacheDir.mkdirs();
    }

    /** Fast check: returns false for Sparkle TV (Live TV preview), Home TV, and non-content utility apps. */
    boolean supportsBackdrop(String pkg, TvChannels channels) {
        if (pkg == null || pkg.isEmpty()) return false;
        if (isExcludedFromBackdrop(pkg)) return false;
        if (tmdbQueryFor(pkg) != null) return true;
        if (curatedUrlFor(pkg) != null) return true;
        if (isYoutubePkg(pkg)) return true;
        if (channelPosterFor(pkg, channels) != null) return true;
        return autoCategoryFor(pkg) != 0;
    }

    private static boolean isExcludedFromBackdrop(String pkg) {
        String p = pkg.toLowerCase(Locale.ROOT);
        return p.equals("se.hedekonsult.sparkle")
                || p.equals("se.hedekonsult.pvrlive")
                || p.equals("com.google.android.tv")
                || p.equals("com.gathin.tvhome")
                || p.equals("com.ebsproject.drawer")
                || p.equals("com.wolf.google.lm")
                || p.contains("launcher")
                || p.contains("settings");
    }

    /** Returns immediately from RAM cache if ready; otherwise loads asynchronously and delivers on main. */
    void load(String pkg, TvChannels channels, Handler main, Callback cb) {
        if (pkg == null || pkg.isEmpty() || !supportsBackdrop(pkg, channels)) {
            if (cb != null) main.post(() -> cb.onBackdrop(pkg, null));
            return;
        }
        Bitmap cached = memCache.get(pkg);
        if (cached != null && !cached.isRecycled()) {
            if (cb != null) main.post(() -> cb.onBackdrop(pkg, cached));
            return;
        }
        if (Boolean.TRUE.equals(negativeCache.get(pkg))) {
            if (cb != null) main.post(() -> cb.onBackdrop(pkg, null));
            return;
        }
        if (io.isShutdown()) return;
        if (inFlight.putIfAbsent(pkg, Boolean.TRUE) != null) return;

        io.execute(() -> {
            Bitmap bmp = null;
            try {
                bmp = loadSync(pkg, channels);
            } catch (Throwable t) {
                Log.w(TAG, "Backdrop load error (" + pkg + "): " + t.getMessage());
            } finally {
                inFlight.remove(pkg);
            }
            if (bmp != null) {
                memCache.put(pkg, bmp);
            } else {
                negativeCache.put(pkg, Boolean.TRUE);
            }
            final Bitmap result = bmp;
            if (cb != null) main.post(() -> cb.onBackdrop(pkg, result));
        });
    }

    /** Quietly preloads backdrops for Dock apps so first swipe feels instant. */
    void prewarm(List<String> pkgs, TvChannels channels) {
        if (pkgs == null || io.isShutdown()) return;
        for (String pkg : pkgs) {
            if (pkg == null || !supportsBackdrop(pkg, channels)) continue;
            if (memCache.get(pkg) != null) continue;
            load(pkg, channels, new Handler(appCtx.getMainLooper()), null);
        }
    }

    void clearMemory() {
        memCache.evictAll();
    }

    void shutdown() {
        io.shutdownNow();
        memCache.evictAll();
    }

    private Bitmap loadSync(String pkg, TvChannels channels) {
        // 1. Check fresh disk cache first (instant after reboot)
        File disk = diskFileFor(pkg);
        if (disk.exists() && System.currentTimeMillis() - disk.lastModified() < DISK_TTL_MS && disk.length() > 4096) {
            Bitmap fromDisk = decodeFile(disk);
            if (fromDisk != null) return fromDisk;
        }

        // 2. YouTube / TizenTube: prefer live YouTube TvChannel video thumbnail first!
        if (isYoutubePkg(pkg)) {
            String ytArt = channelPosterFor("com.google.android.youtube.tv", channels);
            if (ytArt == null) ytArt = channelPosterFor(pkg, channels);
            if (ytArt != null) {
                Bitmap b = fetchAndCacheImage(ytArt, disk);
                if (b != null) return b;
            }
            return fetchAndCacheImage(URL_CREATOR, disk);
        }

        // 3. Streaming / Movie / Drama / Anime apps: prefer clean textless 16:9 TMDB backdrop!
        String tmdbQuery = tmdbQueryFor(pkg);
        if (tmdbQuery != null && TmdbCatalog.hasApiKey(appCtx)) {
            String backdropUrl = fetchTmdbBackdropUrl(tmdbQuery, pkg);
            if (backdropUrl != null) {
                Bitmap b = fetchAndCacheImage(backdropUrl, disk);
                if (b != null) return b;
            }
        }

        // 4. App's own live Android TV Preview Channel artwork (Netflix, Vidio, Viu, Vision+, etc.)
        String chArt = channelPosterFor(pkg, channels);
        if (chArt != null) {
            Bitmap b = fetchAndCacheImage(chArt, disk);
            if (b != null) return b;
        }

        // 5. Curated HD photography for Sports, IPTV, Music, Prayer, Weather, Sleep, Gaming, News, Cinema
        String curated = curatedUrlFor(pkg);
        if (curated != null) {
            return fetchAndCacheImage(curated, disk);
        }

        // 6. Universal Android ApplicationInfo.category detection for ANY newly installed app!
        int cat = autoCategoryFor(pkg);
        if (cat == android.content.pm.ApplicationInfo.CATEGORY_VIDEO) {
            if (TmdbCatalog.hasApiKey(appCtx)) {
                String backdropUrl = fetchTmdbBackdropUrl("trending/movie/week", pkg);
                if (backdropUrl != null) {
                    Bitmap b = fetchAndCacheImage(backdropUrl, disk);
                    if (b != null) return b;
                }
            }
            return fetchAndCacheImage(URL_CINEMA, disk);
        }
        if (cat == android.content.pm.ApplicationInfo.CATEGORY_GAME) {
            return fetchAndCacheImage(URL_GAMING, disk);
        }
        if (cat == android.content.pm.ApplicationInfo.CATEGORY_AUDIO) {
            return fetchAndCacheImage(URL_MUSIC, disk);
        }
        if (cat == android.content.pm.ApplicationInfo.CATEGORY_NEWS) {
            return fetchAndCacheImage(URL_NEWS, disk);
        }

        return null;
    }

    private int autoCategoryFor(String pkg) {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                android.content.pm.ApplicationInfo ai = appCtx.getPackageManager().getApplicationInfo(pkg, 0);
                if (ai != null) {
                    if (ai.category == android.content.pm.ApplicationInfo.CATEGORY_VIDEO
                            || ai.category == android.content.pm.ApplicationInfo.CATEGORY_GAME
                            || ai.category == android.content.pm.ApplicationInfo.CATEGORY_AUDIO
                            || ai.category == android.content.pm.ApplicationInfo.CATEGORY_NEWS) {
                        return ai.category;
                    }
                    if ((ai.flags & android.content.pm.ApplicationInfo.FLAG_IS_GAME) != 0) {
                        return android.content.pm.ApplicationInfo.CATEGORY_GAME;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return 0;
    }

    private String fetchTmdbBackdropUrl(String querySpec, String pkg) {
        String key = TmdbCatalog.getApiKey(appCtx);
        if (key == null || key.isEmpty()) return null;
        HttpURLConnection conn = null;
        try {
            String sep = querySpec.contains("?") ? "&" : "?";
            String urlStr = "https://api.themoviedb.org/3/" + querySpec + sep + "api_key=" + key + "&language=id-ID&page=1";
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(7000);
            conn.setRequestProperty("User-Agent", "CleanYourTV/3.0");
            if (conn.getResponseCode() != 200) return null;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                char[] buf = new char[4096];
                int n;
                while ((n = br.read(buf)) >= 0) sb.append(buf, 0, n);
            }
            JSONObject root = new JSONObject(sb.toString());
            JSONArray results = root.optJSONArray("results");
            if (results == null || results.length() == 0) return null;

            // Pick a distinct high-quality backdrop per app & day of year so apps don't collide
            int day = Calendar.getInstance().get(Calendar.DAY_OF_YEAR);
            int seed = Math.abs(pkg.hashCode() + day);
            String firstValid = null;
            int validCount = 0;
            String[] pool = new String[6];
            for (int i = 0; i < results.length() && validCount < pool.length; i++) {
                JSONObject it = results.optJSONObject(i);
                if (it == null) continue;
                String bp = it.optString("backdrop_path", "");
                if (bp != null && bp.startsWith("/")) {
                    if (firstValid == null) firstValid = bp;
                    pool[validCount++] = bp;
                }
            }
            if (validCount == 0) return null;
            String chosen = pool[seed % validCount];
            return "https://image.tmdb.org/t/p/w1280" + (chosen != null ? chosen : firstValid);
        } catch (Throwable t) {
            Log.w(TAG, "TMDB backdrop error (" + pkg + "): " + t.getMessage());
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private Bitmap fetchAndCacheImage(String uriStr, File disk) {
        try {
            byte[] bytes;
            if (uriStr.startsWith("http://") || uriStr.startsWith("https://")) {
                HttpURLConnection conn = (HttpURLConnection) new URL(uriStr).openConnection();
                conn.setConnectTimeout(7000);
                conn.setReadTimeout(9000);
                conn.setInstanceFollowRedirects(true);
                conn.setRequestProperty("User-Agent", "CleanYourTV/3.0");
                try {
                    if (conn.getResponseCode() != 200) return null;
                    try (InputStream in = conn.getInputStream()) {
                        bytes = readAll(in, 4 * 1024 * 1024);
                    }
                } finally {
                    conn.disconnect();
                }
            } else {
                try (InputStream in = appCtx.getContentResolver().openInputStream(Uri.parse(uriStr))) {
                    if (in == null) return null;
                    bytes = readAll(in, 4 * 1024 * 1024);
                }
            }
            if (bytes == null || bytes.length < 1024) return null;
            Bitmap bmp = decodeBytes(bytes);
            if (bmp == null) return null;
            try (FileOutputStream fos = new FileOutputStream(disk)) {
                bmp.compress(Bitmap.CompressFormat.JPEG, 82, fos);
            } catch (Throwable ignored) {}
            return bmp;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Bitmap decodeBytes(byte[] bytes) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        int sample = 1;
        while (bounds.outWidth / (sample * 2) >= TARGET_W && bounds.outHeight / (sample * 2) >= TARGET_H) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.RGB_565;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
    }

    private static Bitmap decodeFile(File f) {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inPreferredConfig = Bitmap.Config.RGB_565;
        return BitmapFactory.decodeFile(f.getAbsolutePath(), opts);
    }

    private static byte[] readAll(InputStream in, int maxBytes) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0, n;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > maxBytes) return null;
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private File diskFileFor(String pkg) {
        String safe = pkg.replaceAll("[^a-zA-Z0-9._-]", "_");
        return new File(cacheDir, safe + ".jpg");
    }

    private static boolean isYoutubePkg(String pkg) {
        String p = pkg.toLowerCase(Locale.ROOT);
        return p.equals("com.google.android.youtube.tv")
                || p.contains("tizentube")
                || p.contains("smarttube");
    }

    private static String channelPosterFor(String pkg, TvChannels channels) {
        if (channels == null || pkg == null || pkg.isEmpty()) return null;
        TvChannels.ChannelRow row = channels.channelForPackage(pkg);
        if (row == null || row.programs == null || row.programs.isEmpty()) return null;
        for (TvChannels.Program p : row.programs) {
            if (p.posterUri != null && !p.posterUri.isEmpty()) return p.posterUri;
            if (p.thumbnailUri != null && !p.thumbnailUri.isEmpty()) return p.thumbnailUri;
        }
        return null;
    }

    private static String tmdbQueryFor(String pkg) {
        String p = pkg.toLowerCase(Locale.ROOT);
        if (p.contains("netflix")) return "discover/tv?with_watch_providers=8&watch_region=ID&sort_by=popularity.desc";
        if (p.contains("vidio")) return "discover/tv?with_watch_providers=489&watch_region=ID&sort_by=popularity.desc";
        if (p.contains("visionplus") || p.contains("rctiplus") || p.contains("klikfilm")
                || p.contains("maxstream") || p.contains("indihome") || p.contains("useetv")
                || p.contains("cubmu") || p.contains("dens")) {
            return "discover/movie?with_original_language=id&region=ID&sort_by=popularity.desc";
        }
        if (p.contains("viu") || p.contains("viki") || p.contains("loklok")) {
            return "discover/tv?with_original_language=ko&sort_by=popularity.desc";
        }
        if (p.contains("bstar") || p.contains("bilibili") || p.contains("crunchyroll")
                || p.contains("aniyomi") || p.contains("anime")) {
            return "discover/tv?with_genres=16&with_original_language=ja&sort_by=popularity.desc";
        }
        if (p.contains("mbox") || p.contains("cloudxtream") || p.contains("stremio")
                || p.contains("kodi") || p.contains("plex") || p.contains("jellyfin")
                || p.contains("emby") || p.contains("nova") || p.contains("catchplay")
                || p.contains("onstream") || p.contains("hdo") || p.contains("cinema")
                || p.contains("movie") || p.contains("film") || p.contains("tubi")
                || p.contains("pluto") || p.contains("hulu") || p.contains("peacock")
                || p.contains("paramount")) {
            return "trending/movie/week";
        }
        if (p.contains("disney") || p.contains("hotstar")) {
            return "discover/movie?with_watch_providers=122&watch_region=ID&sort_by=popularity.desc";
        }
        if (p.contains("amazonvideo") || p.contains("primevideo")) {
            return "discover/tv?with_watch_providers=119&watch_region=ID&sort_by=popularity.desc";
        }
        if (p.contains("wbd.stream") || p.contains("hbo")) {
            return "discover/tv?with_watch_providers=1899&watch_region=ID&sort_by=popularity.desc";
        }
        if (p.contains("apple.atve")) {
            return "discover/tv?with_watch_providers=350&watch_region=ID&sort_by=popularity.desc";
        }
        if (p.contains("wetv") || p.contains("iqiyi") || p.contains("youku")) {
            return "discover/tv?with_original_language=zh&sort_by=popularity.desc";
        }
        return null;
    }

    private static String curatedUrlFor(String pkg) {
        String p = pkg.toLowerCase(Locale.ROOT);
        // Music & audio apps
        if (p.contains("spotify") || p.contains("tvmusic") || p.contains("music")
                || p.contains("soundcloud") || p.contains("deezer") || p.contains("tidal")
                || p.contains("joox") || p.contains("resso") || p.contains("radio")
                || p.contains("podcast")) return URL_MUSIC;
        // Gaming & cloud gaming / emulators
        if (p.contains("twitch") || p.contains("kick.com") || p.contains("retroarch")
                || p.contains("ppsspp") || p.contains("dolphin") || p.contains("moonlight")
                || p.contains("steamlink") || p.contains("geforce") || p.contains("xbox")
                || p.contains("psplay") || p.contains("game")) return URL_GAMING;
        // Sports streaming & scoreboard apps
        if (p.contains("cricfy") || p.contains("sportsfire") || p.contains("sporttv")
                || p.contains("gameday") || p.contains("sport") || p.contains("mola")
                || p.contains("dazn") || p.contains("espn") || p.contains("bein")) return URL_STADIUM;
        // Video creator / short video / local players
        if (p.contains("vimeo") || p.contains("dailymotion") || p.contains("tiktok")
                || p.contains("vlc") || p.contains("mxtech") || p.contains("mpv")) {
            return URL_CREATOR;
        }
        // News apps
        if (p.contains("news") || p.contains("cnn") || p.contains("bbc") || p.contains("detik")
                || p.contains("kompas")) return URL_NEWS;
        // Prayer Times
        if (p.contains("prayer") || p.contains("quran") || p.contains("adzan") || p.contains("muslim")) return URL_MOSQUE;
        // Weather
        if (p.contains("weather") || p.contains("cuaca") || p.contains("bmkg")) return URL_WEATHER;
        // Sleep Timer
        if (p.contains("sleeptimer")) return URL_NIGHT;
        // Anime fallback if no TMDB key
        if (p.contains("bstar") || p.contains("bilibili") || p.contains("crunchyroll")) return URL_ANIME;
        // Cinema / OTT fallback if no TMDB key
        if (tmdbQueryFor(pkg) != null) return URL_CINEMA;
        // Generic TV / utility / system apps return null -> clean fallback to ambient color gradient!
        return null;
    }
}
