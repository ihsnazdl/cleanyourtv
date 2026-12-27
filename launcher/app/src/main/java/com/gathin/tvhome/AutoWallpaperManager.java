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
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Manages:
 * 1) Zero-cache online rotating wallpapers (Bing Daily Archive 1920x1080 URLs, Lorem Picsum fallback).
 *    Only tiny URL strings are stored in SharedPreferences — ZERO image files written to STB storage.
 *    If offline or any error occurs, WallpaperPlayer cleanly falls back to the default gradient.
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
    static final String KEY_MANUAL_PATH = "wallpaper_manual_path";

    static final int[] INTERVAL_MINUTES = {5, 15, 30, 60, 360, 1440};
    static final int DEFAULT_INTERVAL_MIN = 30;
    private static final String PICSUM_BASE = "https://picsum.photos/1920/1080?random=";

    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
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

    /** Any custom wallpaper uploaded from Web/APK remote (supports image, GIF, video). */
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

    /** Active local file (Uploaded HP -> Manual STB). Null when using online Auto Wallpaper or Default. */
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

    /** Active online wallpaper URL (streamed straight to RAM, zero disk cache). */
    static String activeOnlineUrl(Context ctx) {
        if (activeFile(ctx) != null) return null;
        if (!isAutoEnabled(ctx)) return null;
        String cur = prefs(ctx).getString(KEY_AUTO_CURRENT_URL, "");
        return (cur != null && cur.startsWith("http")) ? cur : null;
    }

    static String statusLabel(Context ctx) {
        File uploaded = uploadedMediaFile(ctx);
        if (uploaded != null) {
            String k = kindOf(uploaded);
            return "HP (" + k.toUpperCase(Locale.ROOT) + ")";
        }
        String mp = manualPath(ctx);
        if (mp != null && !mp.isEmpty()) {
            File mf = new File(mp);
            if (isSupportedMedia(mf)) return "STB: " + mf.getName();
        }
        if (isAutoEnabled(ctx)) {
            return "Online · " + intervalLabel(getIntervalMinutes(ctx));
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
                    List<String> fresh = fetchBingUrls();
                    if (!fresh.isEmpty()) {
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
                    // Fallback URL (streamed on demand; if offline too, WallpaperPlayer falls back to gradient)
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

    private static List<String> fetchBingUrls() {
        List<String> out = new ArrayList<>();
        for (int idx : new int[]{0, 8}) {
            try {
                String api = "https://www.bing.com/HPImageArchive.aspx?format=js&idx=" + idx + "&n=8&mkt=en-US";
                String json = httpGetString(api);
                if (json == null || json.isEmpty()) continue;
                JSONObject obj = new JSONObject(json);
                JSONArray imgs = obj.optJSONArray("images");
                if (imgs == null) continue;
                for (int i = 0; i < imgs.length(); i++) {
                    JSONObject it = imgs.optJSONObject(i);
                    if (it == null) continue;
                    String base = it.optString("urlbase", "");
                    if (base.isEmpty()) continue;
                    String fullUrl = "https://www.bing.com" + base + "_1920x1080.jpg";
                    if (!out.contains(fullUrl)) out.add(fullUrl);
                }
            } catch (Throwable t) {
                Log.w(TAG, "Bing list fetch failed: " + t.getMessage());
            }
        }
        return out;
    }

    private static String httpGetString(String urlStr) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(urlStr).openConnection();
            c.setConnectTimeout(7000);
            c.setReadTimeout(9000);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 10)");
            if (c.getResponseCode() != 200) return null;
            try (InputStream is = c.getInputStream(); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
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
        String[] items = {
                "Wallpaper Otomatis (Online, tanpa cache): " + (autoOn ? "AKTIF" : "MATI"),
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
                            Toast.makeText(act, "Wallpaper Online AKTIF (" + intervalLabel(interval) + ")", Toast.LENGTH_SHORT).show();
                            rotateAsync(act, true, () -> {
                                if (player != null) player.reloadCustomWallpaper();
                            });
                        } else {
                            Toast.makeText(act, "Wallpaper Otomatis dimatikan", Toast.LENGTH_SHORT).show();
                        }
                    } else if (which == 1) {
                        showIntervalDialog(act, player);
                    } else if (which == 2) {
                        if (!autoOn) setAutoEnabled(act, true);
                        Toast.makeText(act, "Memuat wallpaper online baru...", Toast.LENGTH_SHORT).show();
                        rotateAsync(act, true, () -> {
                            if (player != null) player.reloadCustomWallpaper();
                        });
                    } else if (which == 3) {
                        showStbQuickFolders(act, player);
                    } else if (which == 4) {
                        clearAllManual(act);
                        setAutoEnabled(act, false);
                        if (player != null) player.reloadCustomWallpaper();
                        Toast.makeText(act, "Wallpaper dikembalikan ke default tema", Toast.LENGTH_SHORT).show();
                    }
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
