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
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Manages:
 * 1) Automatic rotating online wallpapers (Bing Daily Archive 1920x1080, Lorem Picsum fallback)
 *    with user-selectable ON/OFF and interval in Menu Home / Web Remote / APK Remote.
 * 2) Manual wallpaper selection from STB File Manager (images, animated GIFs, and looping videos).
 * 3) Cache pruning (max 12 cached online images) to keep low-storage STBs healthy.
 */
final class AutoWallpaperManager {
    private static final String TAG = "TvHome.AutoWP";
    static final String KEY_AUTO_ENABLED = "wallpaper_auto_enabled";
    static final String KEY_AUTO_INTERVAL = "wallpaper_auto_interval_min";
    static final String KEY_AUTO_LAST_MS = "wallpaper_auto_last_ms";
    static final String KEY_AUTO_INDEX = "wallpaper_auto_index";
    static final String KEY_AUTO_CURRENT = "wallpaper_auto_current";
    static final String KEY_MANUAL_PATH = "wallpaper_manual_path";

    static final int[] INTERVAL_MINUTES = {5, 15, 30, 60, 360, 1440};
    static final int DEFAULT_INTERVAL_MIN = 30;
    private static final int MAX_CACHED_FILES = 12;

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
            // Turning ON Auto Wallpaper clears manual pin so rotating wallpapers appear right away.
            ed.remove(KEY_MANUAL_PATH);
            deleteUploadedMedia(ctx);
        }
        ed.apply();
    }

    static void setIntervalMinutes(Context ctx, int minutes) {
        prefs(ctx).edit().putInt(KEY_AUTO_INTERVAL, Math.max(5, minutes)).apply();
    }

    static File cacheDir(Context ctx) {
        File d = new File(ctx.getApplicationContext().getFilesDir(), "auto_wallpapers");
        if (!d.exists()) {
            //noinspection ResultOfMethodCallIgnored
            d.mkdirs();
        }
        return d;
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
        prefs(ctx).edit()
                .putString(KEY_MANUAL_PATH, file.getAbsolutePath())
                .putBoolean(KEY_AUTO_ENABLED, false)
                .apply();
    }

    static void markUploadedManual(Context ctx) {
        prefs(ctx).edit()
                .remove(KEY_MANUAL_PATH)
                .putBoolean(KEY_AUTO_ENABLED, false)
                .apply();
    }

    static void clearAllManual(Context ctx) {
        deleteUploadedMedia(ctx);
        prefs(ctx).edit().remove(KEY_MANUAL_PATH).apply();
    }

    /** Active wallpaper file according to precedence: Uploaded (HP) -> Manual STB -> Auto Online. */
    static File activeFile(Context ctx) {
        File uploaded = uploadedMediaFile(ctx);
        if (uploaded != null) return uploaded;

        String mp = manualPath(ctx);
        if (mp != null && !mp.isEmpty()) {
            File mf = new File(mp);
            if (isSupportedMedia(mf)) return mf;
        }

        if (isAutoEnabled(ctx)) {
            String cur = prefs(ctx).getString(KEY_AUTO_CURRENT, "");
            if (cur != null && !cur.isEmpty()) {
                File cf = new File(cacheDir(ctx), cur);
                if (isSupportedMedia(cf)) return cf;
            }
            List<File> list = cachedFiles(ctx);
            if (!list.isEmpty()) return list.get(0);
        }
        return null;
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
            return "Auto · " + intervalLabel(getIntervalMinutes(ctx));
        }
        return "Default";
    }

    static boolean hasCustomOrAuto(Context ctx) {
        return activeFile(ctx) != null;
    }

    static List<File> cachedFiles(Context ctx) {
        File[] arr = cacheDir(ctx).listFiles();
        List<File> out = new ArrayList<>();
        if (arr == null) return out;
        for (File f : arr) {
            if (f.isFile() && f.length() > 10_000 && !f.getName().endsWith(".part")) {
                out.add(f);
            }
        }
        Collections.sort(out, Comparator.comparing(File::getName));
        return out;
    }

    static boolean isDue(Context ctx) {
        if (!isAutoEnabled(ctx)) return false;
        if (uploadedMediaFile(ctx) != null) return false;
        String mp = manualPath(ctx);
        if (mp != null && !mp.isEmpty() && isSupportedMedia(new File(mp))) return false;
        File cur = activeFile(ctx);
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
                List<File> local = cachedFiles(app);
                long now = System.currentTimeMillis();
                // Fetch fresh Bing archive when empty or every 6 hours so wallpapers stay fresh.
                long lastFetch = prefs(app).getLong("wallpaper_auto_fetch_ms", 0L);
                if (local.size() < 4 || now - lastFetch > 6L * 3600_000L || (force && local.size() < 8)) {
                    int downloaded = fetchBingBatch(app, 0);
                    if (downloaded < 2 && local.isEmpty()) {
                        fetchLoremPicsumFallback(app);
                    }
                    prefs(app).edit().putLong("wallpaper_auto_fetch_ms", now).apply();
                    pruneCache(app);
                    local = cachedFiles(app);
                }
                if (local.isEmpty()) {
                    // Last-resort single random fallback
                    fetchLoremPicsumFallback(app);
                    local = cachedFiles(app);
                }
                if (!local.isEmpty()) {
                    int idx = prefs(app).getInt(KEY_AUTO_INDEX, -1);
                    String curName = prefs(app).getString(KEY_AUTO_CURRENT, "");
                    int next = (idx + 1) % local.size();
                    if (local.size() > 1 && local.get(next).getName().equals(curName)) {
                        next = (next + 1) % local.size();
                    }
                    File chosen = local.get(next);
                    prefs(app).edit()
                            .putInt(KEY_AUTO_INDEX, next)
                            .putString(KEY_AUTO_CURRENT, chosen.getName())
                            .putLong(KEY_AUTO_LAST_MS, now)
                            .apply();
                    if (onUpdated != null) MAIN.post(onUpdated);
                }
            } catch (Throwable t) {
                Log.w(TAG, "Auto wallpaper rotate failed", t);
            } finally {
                fetching = false;
            }
        });
    }

    private static int fetchBingBatch(Context ctx, int idx) {
        int saved = 0;
        try {
            String api = "https://www.bing.com/HPImageArchive.aspx?format=js&idx=" + idx + "&n=8&mkt=en-US";
            String json = httpGetString(api);
            if (json == null || json.isEmpty()) return 0;
            JSONObject obj = new JSONObject(json);
            JSONArray imgs = obj.optJSONArray("images");
            if (imgs == null) return 0;
            File dir = cacheDir(ctx);
            for (int i = 0; i < imgs.length(); i++) {
                JSONObject it = imgs.optJSONObject(i);
                if (it == null) continue;
                String base = it.optString("urlbase", "");
                String date = it.optString("startdate", String.valueOf(i));
                if (base.isEmpty()) continue;
                String fileName = "bing_" + date + ".jpg";
                File dest = new File(dir, fileName);
                if (dest.exists() && dest.length() > 15_000) {
                    saved++;
                    continue;
                }
                String fullUrl = "https://www.bing.com" + base + "_1920x1080.jpg";
                if (downloadFile(fullUrl, dest)) {
                    saved++;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "Bing fetch failed: " + t.getMessage());
        }
        return saved;
    }

    private static boolean fetchLoremPicsumFallback(Context ctx) {
        try {
            File dir = cacheDir(ctx);
            String fileName = "picsum_" + (System.currentTimeMillis() / 1000L) + ".jpg";
            File dest = new File(dir, fileName);
            return downloadFile("https://picsum.photos/1920/1080", dest);
        } catch (Throwable t) {
            Log.w(TAG, "Picsum fallback failed: " + t.getMessage());
            return false;
        }
    }

    private static void pruneCache(Context ctx) {
        List<File> list = cachedFiles(ctx);
        if (list.size() <= MAX_CACHED_FILES) return;
        String cur = prefs(ctx).getString(KEY_AUTO_CURRENT, "");
        Collections.sort(list, Comparator.comparingLong(File::lastModified));
        int toRemove = list.size() - MAX_CACHED_FILES;
        for (File f : list) {
            if (toRemove <= 0) break;
            if (f.getName().equals(cur)) continue;
            if (f.delete()) toRemove--;
        }
    }

    private static String httpGetString(String urlStr) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(urlStr).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(10000);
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

    private static boolean downloadFile(String urlStr, File dest) {
        HttpURLConnection c = null;
        File tmp = new File(dest.getParentFile(), dest.getName() + ".part");
        try {
            c = (HttpURLConnection) new URL(urlStr).openConnection();
            c.setInstanceFollowRedirects(true);
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 10)");
            if (c.getResponseCode() != 200) return false;
            long total = 0;
            try (InputStream is = c.getInputStream(); FileOutputStream fos = new FileOutputStream(tmp)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = is.read(buf)) > 0) {
                    fos.write(buf, 0, n);
                    total += n;
                    if (total > 8L * 1024 * 1024) break;
                }
            }
            if (total < 15_000) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                return false;
            }
            if (dest.exists()) {
                //noinspection ResultOfMethodCallIgnored
                dest.delete();
            }
            return tmp.renameTo(dest);
        } catch (Throwable ignored) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    // ---- Remote-friendly Menu Home dialogs ----
    static void showSettingsDialog(Activity act, WallpaperPlayer player) {
        boolean autoOn = isAutoEnabled(act);
        int interval = getIntervalMinutes(act);
        String[] items = {
                "Wallpaper Otomatis (Bing HD): " + (autoOn ? "AKTIF" : "MATI"),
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
                            Toast.makeText(act, "Wallpaper Otomatis AKTIF (" + intervalLabel(interval) + ") — memuat...", Toast.LENGTH_SHORT).show();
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
                        Toast.makeText(act, "Mengambil wallpaper baru...", Toast.LENGTH_SHORT).show();
                        rotateAsync(act, true, () -> {
                            if (player != null) player.reloadCustomWallpaper();
                            Toast.makeText(act, "Wallpaper diperbarui", Toast.LENGTH_SHORT).show();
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
