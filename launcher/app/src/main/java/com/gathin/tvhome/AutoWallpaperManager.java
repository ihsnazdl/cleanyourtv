package com.gathin.tvhome;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Manages:
 * 1) Zero-cache online rotating wallpapers from 7 selectable keyless HD/4K sources:
 *    Bing Daily HD, Windows Spotlight, Google Earth View, Wallhaven Toplist,
 *    Wikimedia Featured Landscapes, NASA Space & Nebula, and Lorem Picsum.
 *    Only tiny URL strings are kept in SharedPreferences — ZERO image files written to STB storage.
 * 2) Manual wallpaper selection from STB File Manager (images, animated GIFs, and looping videos).
 */
final class AutoWallpaperManager {
    private static final String TAG = "TvHome.AutoWP";
    static final String KEY_AUTO_ENABLED = "wallpaper_auto_enabled";
    static final String KEY_AUTO_INTERVAL = "wallpaper_auto_interval_min";
    static final String KEY_AUTO_LAST_MS = "wallpaper_auto_last_ms";
    static final String KEY_AUTO_INDEX = "wallpaper_auto_index";
    static final String KEY_AUTO_CURRENT_URL = "wallpaper_auto_current_url";
    static final String KEY_AUTO_URLS_JSON = "wallpaper_auto_urls_json";
    static final String KEY_AUTO_FETCH_MS = "wallpaper_auto_fetch_ms";
    static final String KEY_SOURCES_CSV = "wallpaper_auto_sources_csv";
    static final String KEY_MANUAL_PATH = "wallpaper_manual_path";

    static final String[][] SOURCES = {
            {"bing", "Bing Daily HD"},
            {"spotlight", "Windows Spotlight"},
            {"earthview", "Google Earth View"},
            {"wallhaven", "Wallhaven (16:9 HD)"},
            {"wikimedia", "Wikimedia Landscape"},
            {"nasa", "NASA Space & Nebula"},
            {"picsum", "Lorem Picsum"}
    };
    static final String DEFAULT_SOURCES_CSV = "bing,spotlight,earthview,wallhaven,wikimedia,nasa,picsum";

    static final int[] INTERVAL_MINUTES = {5, 15, 30, 60, 360, 1440};
    static final int DEFAULT_INTERVAL_MIN = 30;
    private static final String PICSUM_BASE = "https://picsum.photos/1920/1080?random=";

    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Random RNG = new Random();
    private static volatile boolean fetching;

    private AutoWallpaperManager() {
    }

    static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(Config.SETTINGS_NAME, Context.MODE_PRIVATE);
    }

    static boolean isAutoEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_AUTO_ENABLED, false);
    }

    static int getIntervalMinutes(Context ctx) {
        int m = prefs(ctx).getInt(KEY_AUTO_INTERVAL, DEFAULT_INTERVAL_MIN);
        for (int valid : INTERVAL_MINUTES) if (valid == m) return m;
        return DEFAULT_INTERVAL_MIN;
    }

    static String intervalLabel(int minutes) {
        if (minutes < 60) return minutes + " Menit";
        if (minutes == 60) return "1 Jam";
        if (minutes < 1440) return (minutes / 60) + " Jam";
        return "24 Jam (Harian)";
    }

    static Set<String> getEnabledSources(Context ctx) {
        String csv = prefs(ctx).getString(KEY_SOURCES_CSV, DEFAULT_SOURCES_CSV);
        Set<String> out = new HashSet<>();
        if (csv != null) {
            for (String p : csv.split(",")) {
                String k = p.trim().toLowerCase(Locale.ROOT);
                for (String[] row : SOURCES) {
                    if (row[0].equals(k)) { out.add(k); break; }
                }
            }
        }
        if (out.isEmpty()) out.add("bing");
        return out;
    }

    static String getEnabledSourcesCsv(Context ctx) {
        Set<String> set = getEnabledSources(ctx);
        StringBuilder sb = new StringBuilder();
        for (String[] row : SOURCES) {
            if (set.contains(row[0])) {
                if (sb.length() > 0) sb.append(',');
                sb.append(row[0]);
            }
        }
        return sb.length() == 0 ? "bing" : sb.toString();
    }

    static void setEnabledSourcesCsv(Context ctx, String csv) {
        Set<String> valid = new HashSet<>();
        if (csv != null) {
            for (String p : csv.split(",")) {
                String k = p.trim().toLowerCase(Locale.ROOT);
                for (String[] row : SOURCES) {
                    if (row[0].equals(k)) { valid.add(k); break; }
                }
            }
        }
        if (valid.isEmpty()) valid.add("bing");
        StringBuilder sb = new StringBuilder();
        for (String[] row : SOURCES) {
            if (valid.contains(row[0])) {
                if (sb.length() > 0) sb.append(',');
                sb.append(row[0]);
            }
        }
        prefs(ctx).edit()
                .putString(KEY_SOURCES_CSV, sb.toString())
                .remove(KEY_AUTO_URLS_JSON)
                .remove(KEY_AUTO_FETCH_MS)
                .putInt(KEY_AUTO_INDEX, -1)
                .apply();
    }

    static void setAutoEnabled(Context ctx, boolean enabled) {
        SharedPreferences.Editor ed = prefs(ctx).edit().putBoolean(KEY_AUTO_ENABLED, enabled);
        if (enabled) {
            ed.remove(KEY_MANUAL_PATH);
            deleteUploadedMedia(ctx);
        } else {
            ed.remove(KEY_AUTO_CURRENT_URL);
        }
        ed.apply();
        clearLegacyCache(ctx);
    }

    static void setIntervalMinutes(Context ctx, int minutes) {
        prefs(ctx).edit().putInt(KEY_AUTO_INTERVAL, Math.max(5, minutes)).apply();
    }

    /** Removes any legacy auto_wallpapers disk cache so zero storage is used for online wallpapers. */
    static void clearLegacyCache(Context ctx) {
        try {
            File d = new File(ctx.getApplicationContext().getFilesDir(), "auto_wallpapers");
            if (!d.exists()) return;
            File[] arr = d.listFiles();
            if (arr != null) {
                for (File f : arr) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
            //noinspection ResultOfMethodCallIgnored
            d.delete();
        } catch (Throwable ignored) {
        }
    }

    static String kindOf(File f) {
        return f == null ? "none" : kindOfName(f.getName());
    }

    static String kindOfName(String name) {
        if (name == null) return "none";
        String low = name.toLowerCase(Locale.ROOT);
        if (low.endsWith(".gif")) return "gif";
        if (low.endsWith(".mp4") || low.endsWith(".webm") || low.endsWith(".mkv") || low.endsWith(".m4v")) return "video";
        if (low.endsWith(".jpg") || low.endsWith(".jpeg") || low.endsWith(".png")
                || low.endsWith(".webp") || low.endsWith(".bmp")) return "image";
        return "none";
    }

    static boolean isSupportedMedia(File f) {
        return f != null && f.isFile() && f.length() > 100 && !"none".equals(kindOf(f));
    }

    static File uploadedMediaFile(Context ctx) {
        File dir = ctx.getApplicationContext().getFilesDir();
        String[] exts = {".mp4", ".webm", ".mkv", ".m4v", ".gif", ".jpg", ".jpeg", ".png", ".webp"};
        for (String ext : exts) {
            File f = new File(dir, "custom_wallpaper" + ext);
            if (f.exists() && f.length() >= 200) return f;
        }
        return null;
    }

    static void deleteUploadedMedia(Context ctx) {
        File dir = ctx.getApplicationContext().getFilesDir();
        String[] exts = {".mp4", ".webm", ".mkv", ".m4v", ".gif", ".jpg", ".jpeg", ".png", ".webp", ".tmp"};
        for (String ext : exts) {
            File f = new File(dir, "custom_wallpaper" + ext);
            if (f.exists()) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
    }

    static String manualPath(Context ctx) {
        return prefs(ctx).getString(KEY_MANUAL_PATH, "");
    }

    static void setManualFile(Context ctx, File file) {
        if (file == null || !isSupportedMedia(file)) return;
        deleteUploadedMedia(ctx);
        clearLegacyCache(ctx);
        prefs(ctx).edit()
                .putString(KEY_MANUAL_PATH, file.getAbsolutePath())
                .putBoolean(KEY_AUTO_ENABLED, false)
                .remove(KEY_AUTO_CURRENT_URL)
                .apply();
    }

    static void markUploadedManual(Context ctx) {
        clearLegacyCache(ctx);
        prefs(ctx).edit()
                .remove(KEY_MANUAL_PATH)
                .putBoolean(KEY_AUTO_ENABLED, false)
                .remove(KEY_AUTO_CURRENT_URL)
                .apply();
    }

    static void clearAllManual(Context ctx) {
        deleteUploadedMedia(ctx);
        clearLegacyCache(ctx);
        prefs(ctx).edit().remove(KEY_MANUAL_PATH).remove(KEY_AUTO_CURRENT_URL).apply();
    }

    static File activeFile(Context ctx) {
        File uploaded = uploadedMediaFile(ctx);
        if (uploaded != null) return uploaded;
        String mp = manualPath(ctx);
        if (mp != null && !mp.isEmpty()) {
            File mf = new File(mp);
            if (isSupportedMedia(mf)) return mf;
        }
        return null;
    }

    static String activeOnlineUrl(Context ctx) {
        if (activeFile(ctx) != null) return null;
        if (!isAutoEnabled(ctx)) return null;
        String cur = prefs(ctx).getString(KEY_AUTO_CURRENT_URL, "");
        return (cur != null && cur.startsWith("http")) ? cur : null;
    }

    static String statusLabel(Context ctx) {
        File uploaded = uploadedMediaFile(ctx);
        if (uploaded != null) {
            return "HP (" + kindOf(uploaded).toUpperCase(Locale.ROOT) + ")";
        }
        String mp = manualPath(ctx);
        if (mp != null && !mp.isEmpty()) {
            File mf = new File(mp);
            if (isSupportedMedia(mf)) return "STB: " + mf.getName();
        }
        if (isAutoEnabled(ctx)) {
            Set<String> srcs = getEnabledSources(ctx);
            return "Online (" + srcs.size() + "/" + SOURCES.length + ") · " + intervalLabel(getIntervalMinutes(ctx));
        }
        return "Default";
    }

    static boolean hasCustomOrAuto(Context ctx) {
        return activeFile(ctx) != null || isAutoEnabled(ctx);
    }

    private static List<String> loadUrls(Context ctx) {
        List<String> out = new ArrayList<>();
        try {
            String raw = prefs(ctx).getString(KEY_AUTO_URLS_JSON, "[]");
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                String u = arr.optString(i, "");
                if (u.startsWith("http")) out.add(u);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    static boolean isDue(Context ctx) {
        if (!isAutoEnabled(ctx)) return false;
        if (activeFile(ctx) != null) return false;
        String cur = activeOnlineUrl(ctx);
        if (cur == null) return true;
        long last = prefs(ctx).getLong(KEY_AUTO_LAST_MS, 0L);
        long intervalMs = getIntervalMinutes(ctx) * 60_000L;
        return System.currentTimeMillis() - last >= intervalMs;
    }

    private static final int MAX_BAD_RETRIES = 2;
    private static int badRetryCount;

    static void skipBadUrlAndRotate(Context ctx, String badUrl, Runnable onUpdated) {
        if (fetching || !isAutoEnabled(ctx)) return;
        if (badRetryCount >= MAX_BAD_RETRIES) return;
        badRetryCount++;
        final Context app = ctx.getApplicationContext();
        try {
            List<String> urls = loadUrls(app);
            if (badUrl != null && !badUrl.isEmpty()) {
                urls.remove(badUrl);
                JSONArray arr = new JSONArray();
                for (String u : urls) arr.put(u);
                prefs(app).edit()
                        .putString(KEY_AUTO_URLS_JSON, arr.toString())
                        .remove(KEY_AUTO_CURRENT_URL)
                        .apply();
            }
        } catch (Throwable ignored) {}
        rotateAsync(app, true, onUpdated);
    }

    static void markOnlineWallpaperSuccess() {
        badRetryCount = 0;
    }

    static void rotateAsync(Context ctx, boolean force, Runnable onUpdated) {
        if (fetching) return;
        if (!force && !isDue(ctx)) return;
        fetching = true;
        final Context app = ctx.getApplicationContext();
        EXEC.execute(() -> {
            try {
                clearLegacyCache(app);
                long now = System.currentTimeMillis();
                List<String> urls = loadUrls(app);
                long lastFetch = prefs(app).getLong(KEY_AUTO_FETCH_MS, 0L);
                if (urls.isEmpty() || now - lastFetch > 6L * 3600_000L) {
                    List<String> fresh = fetchFromEnabledSources(app);
                    if (!fresh.isEmpty()) {
                        Collections.shuffle(fresh, RNG);
                        // Keep at most 48 tiny URL strings in SharedPreferences
                        if (fresh.size() > 48) fresh = fresh.subList(0, 48);
                        urls = fresh;
                        JSONArray arr = new JSONArray();
                        for (String u : urls) arr.put(u);
                        prefs(app).edit()
                                .putString(KEY_AUTO_URLS_JSON, arr.toString())
                                .putLong(KEY_AUTO_FETCH_MS, now)
                                .apply();
                    }
                }
                String chosen;
                if (!urls.isEmpty()) {
                    int idx = prefs(app).getInt(KEY_AUTO_INDEX, -1);
                    String curUrl = prefs(app).getString(KEY_AUTO_CURRENT_URL, "");
                    int next = (idx + 1) % urls.size();
                    if (urls.size() > 1 && urls.get(next).equals(curUrl)) {
                        next = (next + 1) % urls.size();
                    }
                    chosen = urls.get(next);
                    prefs(app).edit()
                            .putInt(KEY_AUTO_INDEX, next)
                            .putString(KEY_AUTO_CURRENT_URL, chosen)
                            .putLong(KEY_AUTO_LAST_MS, now)
                            .apply();
                } else {
                    chosen = PICSUM_BASE + (now / 1000L);
                    prefs(app).edit()
                            .putString(KEY_AUTO_CURRENT_URL, chosen)
                            .putLong(KEY_AUTO_LAST_MS, now)
                            .apply();
                }
                if (onUpdated != null) MAIN.post(onUpdated);
            } catch (Throwable t) {
                Log.w(TAG, "Auto wallpaper rotate failed", t);
            } finally {
                fetching = false;
            }
        });
    }

    private static List<String> fetchFromEnabledSources(Context ctx) {
        Set<String> srcs = getEnabledSources(ctx);
        List<String> out = new ArrayList<>();
        if (srcs.contains("bing")) addUnique(out, fetchBingUrls(), 10);
        if (srcs.contains("spotlight")) addUnique(out, fetchSpotlightUrls(), 8);
        if (srcs.contains("earthview")) addUnique(out, fetchEarthViewUrls(), 10);
        if (srcs.contains("wallhaven")) addUnique(out, fetchWallhavenUrls(), 10);
        if (srcs.contains("wikimedia")) addUnique(out, fetchWikimediaUrls(), 8);
        if (srcs.contains("nasa")) addUnique(out, fetchNasaUrls(), 8);
        if (srcs.contains("picsum")) addUnique(out, fetchPicsumUrls(), 8);
        return out;
    }

    private static void addUnique(List<String> dest, List<String> items, int cap) {
        int added = 0;
        for (String u : items) {
            if (added >= cap) break;
            if (u != null && u.startsWith("http") && !dest.contains(u)) {
                dest.add(u);
                added++;
            }
        }
    }

    private static List<String> fetchBingUrls() {
        List<String> out = new ArrayList<>();
        for (int idx : new int[]{0, 8}) {
            try {
                String json = httpGetString("https://www.bing.com/HPImageArchive.aspx?format=js&idx=" + idx + "&n=8&mkt=en-US");
                if (json == null) continue;
                JSONArray imgs = new JSONObject(json).optJSONArray("images");
                if (imgs == null) continue;
                for (int i = 0; i < imgs.length(); i++) {
                    JSONObject it = imgs.optJSONObject(i);
                    String base = it != null ? it.optString("urlbase", "") : "";
                    if (!base.isEmpty()) out.add("https://www.bing.com" + base + "_1920x1080.jpg");
                }
            } catch (Throwable ignored) {}
        }
        return out;
    }

    private static List<String> fetchSpotlightUrls() {
        List<String> out = new ArrayList<>();
        try {
            String json = httpGetString("https://fd.api.iris.microsoft.com/v4/api/selection?&placement=88000820&bcnt=4&country=US&locale=en-US&fmt=json");
            if (json == null) return out;
            JSONArray items = new JSONObject(json).optJSONObject("batchrsp").optJSONArray("items");
            if (items == null) return out;
            for (int i = 0; i < items.length(); i++) {
                String inner = items.optJSONObject(i).optString("item", "");
                if (inner.isEmpty()) continue;
                String asset = new JSONObject(inner).optJSONObject("ad").optJSONObject("landscapeImage").optString("asset", "");
                if (asset.startsWith("http")) out.add(asset);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static List<String> fetchEarthViewUrls() {
        List<String> out = new ArrayList<>();
        try {
            String json = httpGetString("https://raw.githubusercontent.com/limhenry/earthview/master/earthview.json");
            if (json == null) return out;
            JSONArray arr = new JSONArray(json);
            if (arr.length() == 0) return out;
            for (int i = 0; i < 12; i++) {
                JSONObject it = arr.optJSONObject(RNG.nextInt(arr.length()));
                String img = it != null ? it.optString("image", "") : "";
                if (img.startsWith("http")) out.add(img);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static List<String> fetchWallhavenUrls() {
        List<String> out = new ArrayList<>();
        try {
            // Restrict to clean scenic photography (avoid code/terminal/text/meme uploads) and <=5.5MB for 2GB STB
            String json = httpGetString("https://wallhaven.cc/api/v1/search?q=landscape+nature+-code+-programming+-terminal+-text+-screenshot&ratios=16x9&atleast=1920x1080&sorting=toplist&purity=100&categories=100");
            if (json == null) return out;
            JSONArray arr = new JSONObject(json).optJSONArray("data");
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject it = arr.optJSONObject(i);
                if (it == null) continue;
                long size = it.optLong("file_size", 0L);
                String mime = it.optString("file_type", "");
                if (size > 5_500_000L) continue;
                if (!mime.isEmpty() && !mime.startsWith("image/jpeg") && !mime.startsWith("image/png")) continue;
                String path = it.optString("path", "");
                if (path.startsWith("http")) out.add(path);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static List<String> fetchWikimediaUrls() {
        List<String> out = new ArrayList<>();
        try {
            String json = httpGetString("https://commons.wikimedia.org/w/api.php?action=query&generator=categorymembers&gcmtitle=Category:Featured_pictures_of_landscapes&gcmtype=file&gcmlimit=20&prop=imageinfo&iiprop=url|size|mime&iiurlwidth=1920&format=json");
            if (json == null) return out;
            JSONObject pages = new JSONObject(json).optJSONObject("query").optJSONObject("pages");
            if (pages == null) return out;
            JSONArray names = pages.names();
            if (names == null) return out;
            for (int i = 0; i < names.length(); i++) {
                JSONObject pg = pages.optJSONObject(names.optString(i));
                JSONArray info = pg != null ? pg.optJSONArray("imageinfo") : null;
                if (info == null || info.length() == 0) continue;
                JSONObject ii = info.optJSONObject(0);
                String mime = ii.optString("mime", "");
                if (!"image/jpeg".equals(mime) && !"image/png".equals(mime)) continue;
                int w = ii.optInt("width", 0);
                int h = ii.optInt("height", 0);
                // Keep 16:9-friendly landscape photos only (skip extreme ultra-wide panoramas & portraits)
                if (w > 0 && h > 0) {
                    float aspect = (float) w / h;
                    if (aspect < 1.25f || aspect > 2.15f) continue;
                }
                String u = ii.optString("thumburl", ii.optString("url", ""));
                if (u.startsWith("http")) out.add(u);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static List<String> fetchNasaUrls() {
        List<String> out = new ArrayList<>();
        try {
            String json = httpGetString("https://images-api.nasa.gov/search?q=galaxy%20nebula&media_type=image&page_size=20");
            if (json == null) return out;
            JSONArray items = new JSONObject(json).optJSONObject("collection").optJSONArray("items");
            if (items == null) return out;
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null) continue;
                JSONArray dataArr = item.optJSONArray("data");
                String titleLow = "";
                if (dataArr != null && dataArr.length() > 0) {
                    titleLow = dataArr.optJSONObject(0).optString("title", "").toLowerCase(Locale.ROOT);
                }
                if (titleLow.contains("diagram") || titleLow.contains("chart") || titleLow.contains("graph")
                        || titleLow.contains("plot") || titleLow.contains("map") || titleLow.contains("spectra")
                        || titleLow.contains("code") || titleLow.contains("poster") || titleLow.contains("infographic")
                        || titleLow.contains("logo")) {
                    continue;
                }
                JSONArray links = item.optJSONArray("links");
                if (links == null || links.length() == 0) continue;
                String href = links.optJSONObject(0).optString("href", "");
                if (!href.startsWith("http")) continue;
                String low = href.toLowerCase(Locale.ROOT);
                if (!low.endsWith(".jpg") && !low.endsWith(".jpeg") && !low.endsWith(".png")) continue;
                String hi = href.replace("~small.jpg", "~medium.jpg");
                out.add(hi);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static List<String> fetchPicsumUrls() {
        List<String> out = new ArrayList<>();
        try {
            int page = 1 + RNG.nextInt(5);
            String json = httpGetString("https://picsum.photos/v2/list?page=" + page + "&limit=16");
            if (json == null) return out;
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject it = arr.optJSONObject(i);
                int w = it.optInt("width", 0);
                int h = it.optInt("height", 0);
                if (w > 0 && h > 0 && (float) w / h < 1.2f) continue;
                String id = it.optString("id", "");
                if (!id.isEmpty()) out.add("https://picsum.photos/id/" + id + "/1920/1080");
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static String httpGetString(String urlStr) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(urlStr).openConnection();
            c.setConnectTimeout(7000);
            c.setReadTimeout(9000);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 10; TV) CleanYourTV/1.0");
            if (c.getResponseCode() != 200) return null;
            try (InputStream is = c.getInputStream(); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                    if (bos.size() > 2 * 1024 * 1024) break;
                }
                return bos.toString("UTF-8");
            }
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    // ---- Remote-friendly Menu Home dialogs ----
    static void showSettingsDialog(Activity act, WallpaperPlayer player) {
        boolean autoOn = isAutoEnabled(act);
        int interval = getIntervalMinutes(act);
        Set<String> srcs = getEnabledSources(act);
        String[] items = {
                "Wallpaper Otomatis (Online, 0 Cache): " + (autoOn ? "AKTIF" : "MATI"),
                "Sumber Wallpaper Online: " + srcs.size() + "/" + SOURCES.length + " aktif",
                "Interval Ganti: " + intervalLabel(interval),
                "Ganti Wallpaper Sekarang",
                "Pilih File dari STB (Gambar / Video / GIF)",
                "Reset Wallpaper ke Default Tema"
        };
        new AlertDialog.Builder(act)
                .setTitle("Wallpaper  ·  " + statusLabel(act))
                .setItems(items, (dialog, which) -> {
                    if (which == 0) {
                        boolean next = !autoOn;
                        setAutoEnabled(act, next);
                        if (player != null) player.reloadCustomWallpaper();
                        if (next) {
                            Toast.makeText(act, "Wallpaper Online AKTIF (" + srcs.size() + " sumber)", Toast.LENGTH_SHORT).show();
                            rotateAsync(act, true, () -> {
                                if (player != null) player.reloadCustomWallpaper();
                            });
                        } else {
                            Toast.makeText(act, "Wallpaper Otomatis dimatikan", Toast.LENGTH_SHORT).show();
                        }
                    } else if (which == 1) {
                        showSourcesDialog(act, player);
                    } else if (which == 2) {
                        showIntervalDialog(act, player);
                    } else if (which == 3) {
                        if (!autoOn) setAutoEnabled(act, true);
                        Toast.makeText(act, "Memuat wallpaper online baru...", Toast.LENGTH_SHORT).show();
                        rotateAsync(act, true, () -> {
                            if (player != null) player.reloadCustomWallpaper();
                        });
                    } else if (which == 4) {
                        showStbQuickFolders(act, player);
                    } else if (which == 5) {
                        clearAllManual(act);
                        setAutoEnabled(act, false);
                        if (player != null) player.reloadCustomWallpaper();
                        Toast.makeText(act, "Wallpaper dikembalikan ke default tema", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    static void showSourcesDialog(Activity act, WallpaperPlayer player) {
        Set<String> enabled = getEnabledSources(act);
        String[] labels = new String[SOURCES.length];
        boolean[] checked = new boolean[SOURCES.length];
        for (int i = 0; i < SOURCES.length; i++) {
            labels[i] = SOURCES[i][1];
            checked[i] = enabled.contains(SOURCES[i][0]);
        }
        new AlertDialog.Builder(act)
                .setTitle("Pilih Sumber Wallpaper Online")
                .setMultiChoiceItems(labels, checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton("Simpan", (d, w) -> {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < SOURCES.length; i++) {
                        if (checked[i]) {
                            if (sb.length() > 0) sb.append(',');
                            sb.append(SOURCES[i][0]);
                        }
                    }
                    String csv = sb.length() == 0 ? "bing" : sb.toString();
                    setEnabledSourcesCsv(act, csv);
                    if (isAutoEnabled(act)) {
                        rotateAsync(act, true, () -> {
                            if (player != null) player.reloadCustomWallpaper();
                        });
                    }
                    Toast.makeText(act, "Sumber disimpan (" + getEnabledSources(act).size() + "/" + SOURCES.length + " aktif)", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private static void showIntervalDialog(Activity act, WallpaperPlayer player) {
        int cur = getIntervalMinutes(act);
        String[] labels = new String[INTERVAL_MINUTES.length];
        int checked = 0;
        for (int i = 0; i < INTERVAL_MINUTES.length; i++) {
            labels[i] = intervalLabel(INTERVAL_MINUTES[i]);
            if (INTERVAL_MINUTES[i] == cur) checked = i;
        }
        new AlertDialog.Builder(act)
                .setTitle("Interval Ganti Wallpaper Otomatis")
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    dialog.dismiss();
                    int chosen = INTERVAL_MINUTES[which];
                    setIntervalMinutes(act, chosen);
                    if (!isAutoEnabled(act)) setAutoEnabled(act, true);
                    if (player != null) player.reloadCustomWallpaper();
                    Toast.makeText(act, "Interval wallpaper: " + intervalLabel(chosen), Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private static void showStbQuickFolders(Activity act, WallpaperPlayer player) {
        File ext = Environment.getExternalStorageDirectory();
        List<File> folders = new ArrayList<>();
        List<String> names = new ArrayList<>();
        File[] candidates = {
                new File(ext, "Download/CleanYourTV"),
                new File(ext, "Download"),
                new File(ext, "Pictures"),
                new File(ext, "Movies"),
                new File(ext, "DCIM"),
                ext
        };
        for (File f : candidates) {
            if (f.exists() && f.isDirectory()) {
                folders.add(f);
                names.add(f.equals(ext) ? "Penyimpanan Internal (/sdcard)" : f.getAbsolutePath().replace(ext.getAbsolutePath() + "/", ""));
            }
        }
        if (folders.isEmpty()) {
            Toast.makeText(act, "Folder penyimpanan STB tidak dapat diakses", Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(act)
                .setTitle("Pilih Folder STB (Gambar / Video / GIF)")
                .setItems(names.toArray(new String[0]), (d, which) -> showFolderBrowser(act, folders.get(which), player))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private static void showFolderBrowser(Activity act, File dir, WallpaperPlayer player) {
        File[] raw = dir.listFiles();
        List<File> entries = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        File parent = dir.getParentFile();
        File root = Environment.getExternalStorageDirectory();
        if (parent != null && !dir.equals(root) && parent.canRead()) {
            entries.add(parent);
            labels.add(".. (Kembali ke atas)");
        }
        List<File> subDirs = new ArrayList<>();
        List<File> media = new ArrayList<>();
        if (raw != null) {
            for (File f : raw) {
                if (f.getName().startsWith(".")) continue;
                if (f.isDirectory()) subDirs.add(f);
                else if (isSupportedMedia(f)) media.add(f);
            }
        }
        Comparator<File> byName = (a, b) -> a.getName().compareToIgnoreCase(b.getName());
        Collections.sort(subDirs, byName);
        Collections.sort(media, byName);
        for (File d : subDirs) {
            entries.add(d);
            labels.add("[Folder] " + d.getName());
        }
        for (File m : media) {
            String k = kindOf(m).toUpperCase(Locale.ROOT);
            entries.add(m);
            labels.add("[" + k + "] " + m.getName());
        }
        if (entries.isEmpty()) {
            Toast.makeText(act, "Tidak ada gambar, GIF, atau video di folder ini", Toast.LENGTH_SHORT).show();
            return;
        }
        String title = dir.equals(root) ? "/sdcard" : dir.getName();
        new AlertDialog.Builder(act)
                .setTitle("Pilih Wallpaper  ·  " + title)
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    File picked = entries.get(which);
                    if (picked.isDirectory()) {
                        showFolderBrowser(act, picked, player);
                    } else {
                        setManualFile(act, picked);
                        if (player != null) player.reloadCustomWallpaper();
                        Toast.makeText(act, "Wallpaper dipasang: " + picked.getName(), Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }
}
