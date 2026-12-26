package com.gathin.tvhome;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.media.AudioManager;
import android.net.Uri;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lightweight zero-dependency local HTTP server on port 8765 serving:
 * - Realistic dark-glass physical TV Remote UI
 * - Tools & Keyboard tab (YouTube, Show Reminders, Glass Banners, RAM Boost, BMKG Quake, Weather, Speed Test)
 * - Fast Wi-Fi File Transfer (Send Files to TV replacement for APKs, videos, audio, M3U, photos, ZIPs)
 * - Direct Phone Gallery -> TV Home Wallpaper uploader
 */
final class TvWebRemoteServer {
    private static final String TAG = "TvWebRemote";
    static final int PORT = 8765;

    private static volatile TvWebRemoteServer instance;
    private static volatile WeakReference<Activity> activeRef = new WeakReference<>(null);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private final Context appCtx;
    private final Map<String, byte[]> iconCache = new ConcurrentHashMap<>();
    private volatile boolean running;
    private ServerSocket server;

    private TvWebRemoteServer(Context ctx) {
        this.appCtx = ctx.getApplicationContext();
    }

    static void setActiveActivity(Activity a) {
        activeRef = new WeakReference<>(a);
    }

    static void clearActiveActivity(Activity a) {
        Activity cur = activeRef.get();
        if (cur == a) activeRef = new WeakReference<>(null);
    }

    static synchronized void ensureStarted(Context ctx) {
        if (instance != null && instance.running) return;
        instance = new TvWebRemoteServer(ctx);
        instance.start();
    }

    static String localUrl(Context ctx) {
        String ip = detectIp(ctx);
        return "http://" + (ip == null || ip.isEmpty() ? "IP-TV" : ip) + ":" + PORT;
    }

    /** Directory where files sent from phone are stored (/storage/emulated/0/Download/CleanYourTV). */
    static File uploadDir(Context ctx) {
        try {
            File pub = new File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS), "CleanYourTV");
            if (pub.exists() || pub.mkdirs()) {
                File probe = new File(pub, ".w");
                if (probe.createNewFile()) {
                    //noinspection ResultOfMethodCallIgnored
                    probe.delete();
                    return pub;
                }
            }
        } catch (Throwable ignored) {
        }
        File fallback = new File(ctx.getApplicationContext().getExternalFilesDir(
                Environment.DIRECTORY_DOWNLOADS), "CleanYourTV");
        if (!fallback.exists()) fallback.mkdirs();
        return fallback;
    }

    private void start() {
        running = true;
        Thread t = new Thread(() -> {
            try {
                server = new ServerSocket(PORT);
                server.setReuseAddress(true);
                Log.i(TAG, "Web Remote listening on " + localUrl(appCtx));
                while (running) {
                    Socket sock = server.accept();
                    new Thread(() -> handleClient(sock), "tvhome-web-req").start();
                }
            } catch (Throwable e) {
                Log.w(TAG, "Web Remote stopped: " + e.getMessage());
                running = false;
            }
        }, "tvhome-web-srv");
        t.setDaemon(true);
        t.start();
    }

    private static String readAsciiLine(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(128);
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') bos.write(b);
            if (bos.size() > 8192) break;
        }
        if (b == -1 && bos.size() == 0) return null;
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    private void handleClient(Socket sock) {
        try (Socket s = sock) {
            s.setSoTimeout(15_000);
            BufferedInputStream bis = new BufferedInputStream(s.getInputStream(), 32768);
            String reqLine = readAsciiLine(bis);
            if (reqLine == null || reqLine.isEmpty()) return;
            String[] parts = reqLine.split(" ");
            String method = parts.length > 0 ? parts[0] : "GET";
            String fullPath = parts.length > 1 ? parts[1] : "/";

            long contentLen = 0;
            String line;
            while ((line = readAsciiLine(bis)) != null && !line.isEmpty()) {
                if (line.toLowerCase(Locale.ROOT).startsWith("content-length:")) {
                    try {
                        contentLen = Long.parseLong(line.substring(15).trim());
                    } catch (Throwable ignored) {
                    }
                }
            }

            String path = fullPath;
            Map<String, String> params = new HashMap<>();
            int qIdx = fullPath.indexOf('?');
            if (qIdx >= 0) {
                path = fullPath.substring(0, qIdx);
                parseParams(fullPath.substring(qIdx + 1), params);
            }

            OutputStream out = s.getOutputStream();

            // Binary streaming endpoints (large files & wallpaper — zero base64 / zero OOM)
            if ("POST".equals(method) && "/api/upload".equals(path)) {
                s.setSoTimeout(60_000);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        handleFileUpload(bis, contentLen, params.get("name")));
                return;
            }
            if ("POST".equals(method) && "/api/wallpaper".equals(path)) {
                s.setSoTimeout(30_000);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        handleWallpaperUpload(bis, contentLen));
                return;
            }

            String body = "";
            if (contentLen > 0 && contentLen < 65536) {
                byte[] buf = new byte[(int) contentLen];
                int read = 0;
                while (read < buf.length) {
                    int n = bis.read(buf, read, buf.length - read);
                    if (n < 0) break;
                    read += n;
                }
                body = new String(buf, 0, read, StandardCharsets.UTF_8);
            }
            if (!body.isEmpty() && body.contains("=")) {
                parseParams(body, params);
            }

            if (("GET".equals(method) || "HEAD".equals(method))
                    && ("/epg.xml".equals(path) || "/epg.xml.gz".equals(path))) {
                s.setSoTimeout(30_000);
                boolean gz = "/epg.xml.gz".equals(path);
                byte[] data = LiveEpg.exportCombinedXmltv(gz);
                String ctype = gz ? "application/gzip" : "application/xml; charset=utf-8";
                if ("HEAD".equals(method)) {
                    String hdr = "HTTP/1.1 200 OK\r\n"
                            + "Content-Type: " + ctype + "\r\n"
                            + "Content-Length: " + data.length + "\r\n"
                            + "Cache-Control: no-cache\r\n"
                            + "Connection: close\r\n\r\n";
                    out.write(hdr.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } else {
                    sendBinary(out, 200, ctype, data, "no-cache");
                }
                return;
            }
            if ("GET".equals(method) && ("/".equals(path) || "/index.html".equals(path))) {
                sendResponse(out, 200, "text/html; charset=utf-8", WEB_UI_HTML);
            } else if ("/api/status".equals(path)) {
                sendResponse(out, 200, "application/json; charset=utf-8", buildStatusJson());
            } else if ("/api/apps".equals(path)) {
                sendResponse(out, 200, "application/json; charset=utf-8", buildInstalledAppsJson());
            } else if ("/api/files".equals(path)) {
                sendResponse(out, 200, "application/json; charset=utf-8", buildFilesJson());
            } else if ("/api/file_open".equals(path)) {
                boolean ok = openUploadedFile(params.get("name"));
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", ok)
                                .put("msg", ok ? "Membuka file di layar TV..." : "Gagal membuka file di TV").toString());
            } else if ("/api/file_del".equals(path)) {
                boolean ok = deleteUploadedFile(params.get("name"));
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", ok)
                                .put("msg", ok ? "File dihapus dari TV" : "File tidak ditemukan").toString());
            } else if ("/api/wallpaper_clear".equals(path)) {
                File wf = WallpaperPlayer.customFile(appCtx);
                if (wf.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    wf.delete();
                }
                notifyWallpaperChanged();
                LiveScoreService.showCustomBanner(appCtx, "Wallpaper TV", "Wallpaper dikembalikan ke tampilan default", 6);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        "{\"ok\":true,\"msg\":\"Wallpaper TV dikembalikan ke default\"}");
            } else if ("/api/tmdb_key".equals(path)) {
                String k = params.get("key");
                if (k != null && !k.trim().isEmpty()) {
                    TmdbCatalog.setApiKey(appCtx, k.trim());
                    MAIN.post(() -> {
                        Activity a = activeRef.get();
                        if (a instanceof MainActivity) {
                            ((MainActivity) a).refreshMovieHighlights();
                        }
                    });
                    sendResponse(out, 200, "application/json; charset=utf-8",
                            "{\"ok\":true,\"msg\":\"API Key TMDB disimpan secara privat di TV\"}");
                } else {
                    sendResponse(out, 200, "application/json; charset=utf-8",
                            new JSONObject().put("ok", TmdbCatalog.hasApiKey(appCtx))
                                    .put("configured", TmdbCatalog.hasApiKey(appCtx)).toString());
                }
            } else if ("/api/bmkg_latest".equals(path)) {
                BmkgQuakeMonitor.showLatestNow(appCtx);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        "{\"ok\":true,\"msg\":\"Info gempa terbaru BMKG tampil di layar TV!\"}");
            } else if ("/api/bmkg_toggle".equals(path)) {
                boolean next = !BmkgQuakeMonitor.isEnabled(appCtx);
                BmkgQuakeMonitor.setEnabled(appCtx, next);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", true).put("enabled", next)
                                .put("msg", next ? "Peringatan Gempa BMKG diaktifkan" : "Peringatan Gempa BMKG dimatikan").toString());
            } else if ("/api/location_auto".equals(path)) {
                final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
                final String[] resultMsg = {"Memperbarui lokasi otomatis..."};
                final boolean[] okFlag = {true};
                DeviceLocation.refreshAuto(appCtx, (info, ok, msg) -> {
                    okFlag[0] = ok;
                    resultMsg[0] = msg;
                    notifyLocationChanged();
                    latch.countDown();
                });
                try { latch.await(8, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
                DeviceLocation.Info loc = DeviceLocation.get(appCtx);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", okFlag[0]).put("city", loc.displayPlace())
                                .put("mode", loc.modeLabel()).put("msg", resultMsg[0]).toString());
            } else if ("/api/location_manual".equals(path)) {
                String city = params.get("city");
                final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
                final String[] resultMsg = {"Mencari kota..."};
                final boolean[] okFlag = {false};
                DeviceLocation.setManualCity(appCtx, city, (info, ok, msg) -> {
                    okFlag[0] = ok;
                    resultMsg[0] = msg;
                    if (ok) notifyLocationChanged();
                    latch.countDown();
                });
                try { latch.await(8, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
                DeviceLocation.Info loc = DeviceLocation.get(appCtx);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", okFlag[0]).put("city", loc.displayPlace())
                                .put("mode", loc.modeLabel()).put("msg", resultMsg[0]).toString());
            } else if ("/api/icon".equals(path)) {
                byte[] png = getAppIconPng(params.get("pkg"));
                if (png != null && png.length > 0) {
                    sendBinary(out, 200, "image/png", png, "public, max-age=3600");
                } else {
                    sendResponse(out, 404, "text/plain; charset=utf-8", "");
                }
            } else if ("/api/key".equals(path)) {
                String codeStr = params.get("code");
                String res = handleRemoteKey(codeStr);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", true).put("msg", res).toString());
            } else if ("/api/mouse/move".equals(path)) {
                float dx = parseFloatSafe(params.get("dx"), 0f);
                float dy = parseFloatSafe(params.get("dy"), 0f);
                boolean ok = HomeKeyService.mouseMove(dx, dy);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", ok).put("msg", ok ? "OK" : "Aktifkan Accessibility TV").toString());
            } else if ("/api/mouse/click".equals(path)) {
                boolean ok = HomeKeyService.mouseClick();
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", ok).put("msg", ok ? "OK" : "Aktifkan Accessibility TV").toString());
            } else if ("/api/mouse/longclick".equals(path)) {
                boolean ok = HomeKeyService.mouseLongClick();
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", ok).put("msg", ok ? "Klik tahan dikirim" : "Aktifkan Accessibility TV").toString());
            } else if ("/api/mouse/scroll".equals(path)) {
                boolean ok = HomeKeyService.mouseScroll(params.get("dir"));
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", ok).put("msg", ok ? "OK" : "Aktifkan Accessibility TV").toString());
            } else if ("/api/mouse/toggle".equals(path)) {
                boolean show = !"0".equals(params.get("show"));
                boolean ok = HomeKeyService.mouseSetVisible(show);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", ok).put("msg", show ? "Kursor mouse ditampilkan" : "Kursor mouse disembunyikan").toString());
            } else if ("/api/launch".equals(path)) {
                String pkg = params.get("pkg");
                boolean ok = "_lyrics".equals(pkg) && params.containsKey("title")
                        ? launchLyricsPreview(params.get("title"), params.get("artist"))
                        : launchTarget(pkg);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        "{\"ok\":" + ok + ",\"msg\":\"" + (ok ? "Membuka di TV" : "Aplikasi tidak ditemukan") + "\"}");
            } else if ("/api/youtube".equals(path)) {
                String q = params.get("q");
                boolean ok = openYouTube(q);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        "{\"ok\":" + ok + ",\"msg\":\"" + (ok ? "Dikirim ke YouTube TV" : "Query kosong") + "\"}");
            } else if ("/api/open_url".equals(path)) {
                String rawUrl = params.get("url");
                sendResponse(out, 200, "application/json; charset=utf-8", openUrlInBrowser(rawUrl));
            } else if ("/api/reminder".equals(path)) {
                String text = params.get("text");
                ShowReminders.Item it = ShowReminders.addFromText(appCtx, text);
                if (it != null) {
                    String msg = "Pengingat disetel: " + it.timeLabel + " · " + it.title
                            + (it.channel.isEmpty() ? "" : " (" + it.channel + ")");
                    sendResponse(out, 200, "application/json; charset=utf-8",
                            new JSONObject().put("ok", true).put("msg", msg).toString());
                } else {
                    sendResponse(out, 200, "application/json; charset=utf-8",
                            "{\"ok\":false,\"msg\":\"Jam tidak terbaca. Contoh: 19:30 Terikat Janji di RCTI\"}");
                }
            } else if ("/api/reminder_del".equals(path)) {
                try {
                    ShowReminders.remove(appCtx, Integer.parseInt(params.get("id")));
                } catch (Throwable ignored) {
                }
                sendResponse(out, 200, "application/json; charset=utf-8", "{\"ok\":true,\"msg\":\"Pengingat dihapus\"}");
            } else if ("/api/notify".equals(path)) {
                String msg = params.get("msg");
                if (msg != null && !msg.trim().isEmpty()) {
                    LiveScoreService.showCustomBanner(appCtx, "Pesan dari HP", msg.trim());
                    sendResponse(out, 200, "application/json; charset=utf-8",
                            "{\"ok\":true,\"msg\":\"Pesan tampil di layar TV!\"}");
                } else {
                    sendResponse(out, 200, "application/json; charset=utf-8", "{\"ok\":false,\"msg\":\"Pesan kosong\"}");
                }
            } else if ("/api/volume".equals(path)) {
                adjustVolume(params.get("dir"));
                sendResponse(out, 200, "application/json; charset=utf-8", "{\"ok\":true,\"msg\":\"Volume diperbarui\"}");
            } else if ("/api/media".equals(path)) {
                dispatchMediaKey(params.get("cmd"));
                sendResponse(out, 200, "application/json; charset=utf-8", "{\"ok\":true,\"msg\":\"Media dikirim\"}");
            } else if ("/api/boost".equals(path)) {
                TvBooster.Result res = TvBooster.boost(appCtx);
                boolean startedCache = HomeKeyService.startAllAppsCacheClean(res.freedRamMb, res.killedApps);
                String msg = startedCache
                        ? "Membersihkan RAM & cache semua app di TV..."
                        : res.summary();
                if (!startedCache) LiveScoreService.showCustomBanner(appCtx, "Boost RAM TV", res.summary(), 10);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", true).put("msg", msg).toString());
            } else if ("/api/livescore_toggle".equals(path)) {
                boolean next = !LiveScoreService.isEnabled(appCtx);
                LiveScoreService.setEnabled(appCtx, next);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", true).put("enabled", next)
                                .put("msg", next ? "Live Score diaktifkan" : "Live Score dimatikan").toString());
            } else if ("/api/ambient_toggle".equals(path)) {
                boolean next = !StorageMonitor.isAmbientMusicEnabled(appCtx);
                StorageMonitor.setAmbientMusicEnabled(appCtx, next);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", true).put("enabled", next)
                                .put("msg", next ? "Ambient Musik Otomatis (60d) aktif" : "Ambient Musik Otomatis nonaktif").toString());
            } else if ("/api/autoclean_toggle".equals(path)) {
                boolean next = !StorageMonitor.isWeeklyCleanEnabled(appCtx);
                StorageMonitor.setWeeklyCleanEnabled(appCtx, next);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", true).put("enabled", next)
                                .put("msg", next ? "Auto-Clean Mingguan diaktifkan" : "Auto-Clean Mingguan dimatikan").toString());
            } else if ("/api/livescore_test".equals(path)) {
                LiveScoreService.showTestPreview(appCtx);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        "{\"ok\":true,\"msg\":\"Preview Live Score tampil di TV!\"}");
            } else {
                sendResponse(out, 404, "text/plain; charset=utf-8", "Not Found");
            }
        } catch (Throwable ignored) {
        }
    }

    private String handleFileUpload(InputStream in, long contentLen, String rawName) {
        try {
            if (contentLen <= 0) return "{\"ok\":false,\"msg\":\"File kosong\"}";
            String safeName = sanitiseFileName(rawName);
            File dir = uploadDir(appCtx);
            File dest = new File(dir, safeName);
            File tmp = new File(dir, safeName + ".part");
            long written = streamToFile(in, contentLen, tmp);
            if (written <= 0) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                return "{\"ok\":false,\"msg\":\"Transfer terputus\"}";
            }
            if (dest.exists()) {
                //noinspection ResultOfMethodCallIgnored
                dest.delete();
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.renameTo(dest);
            String sz = formatSize(written);
            String loc = dest.getParentFile() != null && dest.getParentFile().getPath().contains("/Download/")
                    ? "Download/CleanYourTV" : "Folder CleanYourTV";
            LiveScoreService.showCustomBanner(appCtx, "File Diterima dari HP",
                    safeName + " (" + sz + ") · tersimpan di " + loc, 10);
            return new JSONObject()
                    .put("ok", true)
                    .put("name", safeName)
                    .put("size", sz)
                    .put("path", dest.getAbsolutePath())
                    .put("msg", "Terkirim ke TV: " + safeName + " (" + sz + ")")
                    .toString();
        } catch (Throwable e) {
            return "{\"ok\":false,\"msg\":\"Gagal simpan file di TV\"}";
        }
    }

    private String handleWallpaperUpload(InputStream in, long contentLen) {
        try {
            if (contentLen <= 0 || contentLen > 12L * 1024 * 1024) {
                return "{\"ok\":false,\"msg\":\"Ukuran gambar tidak valid (maks 12 MB)\"}";
            }
            File dest = WallpaperPlayer.customFile(appCtx);
            File tmp = new File(dest.getParentFile(), "custom_wallpaper.tmp");
            long written = streamToFile(in, contentLen, tmp);
            if (written < 200) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                return "{\"ok\":false,\"msg\":\"Gagal menerima gambar\"}";
            }
            if (dest.exists()) {
                //noinspection ResultOfMethodCallIgnored
                dest.delete();
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.renameTo(dest);
            notifyWallpaperChanged();
            LiveScoreService.showCustomBanner(appCtx, "Wallpaper TV Diperbarui",
                    "Foto dari HP (" + formatSize(written) + ") langsung terpasang di beranda", 8);
            return new JSONObject()
                    .put("ok", true)
                    .put("msg", "Wallpaper baru langsung terpasang di layar TV!")
                    .toString();
        } catch (Throwable e) {
            return "{\"ok\":false,\"msg\":\"Gagal memasang wallpaper\"}";
        }
    }

    private void notifyWallpaperChanged() {
        Activity act = activeRef.get();
        if (act instanceof MainActivity) {
            ((MainActivity) act).refreshCustomWallpaperFromRemote();
        }
    }

    private void notifyLocationChanged() {
        Activity act = activeRef.get();
        if (act instanceof MainActivity) {
            ((MainActivity) act).refreshLocationWidgetsFromRemote();
        }
    }

    private static long streamToFile(InputStream in, long len, File dest) throws IOException {
        long rem = len;
        long total = 0;
        byte[] buf = new byte[32768];
        try (FileOutputStream fos = new FileOutputStream(dest)) {
            while (rem > 0) {
                int toRead = (int) Math.min(buf.length, rem);
                int n = in.read(buf, 0, toRead);
                if (n <= 0) break;
                fos.write(buf, 0, n);
                rem -= n;
                total += n;
            }
            fos.flush();
        }
        return total;
    }

    private static String sanitiseFileName(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return "file_" + System.currentTimeMillis();
        }
        String base = raw.replace('\\', '/');
        int slash = base.lastIndexOf('/');
        if (slash >= 0) base = base.substring(slash + 1);
        base = base.replaceAll("[^a-zA-Z0-9._\\- ()]", "_").trim();
        if (base.isEmpty() || base.startsWith(".")) base = "file_" + System.currentTimeMillis();
        return base.length() > 96 ? base.substring(base.length() - 96) : base;
    }

    private String buildFilesJson() {
        try {
            File dir = uploadDir(appCtx);
            File[] arr = dir.listFiles();
            JSONArray out = new JSONArray();
            if (arr != null) {
                Arrays.sort(arr, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
                for (File f : arr) {
                    if (!f.isFile() || f.getName().endsWith(".part") || f.getName().startsWith(".")) continue;
                    out.put(new JSONObject()
                            .put("name", f.getName())
                            .put("size", formatSize(f.length())));
                }
            }
            return new JSONObject()
                    .put("dir", dir.getAbsolutePath())
                    .put("files", out)
                    .toString();
        } catch (Throwable e) {
            return "{\"files\":[]}";
        }
    }

    private boolean openUploadedFile(String name) {
        try {
            String safe = sanitiseFileName(name);
            File f = new File(uploadDir(appCtx), safe);
            if (!f.exists() || !f.isFile()) return false;
            Uri uri = LocalFileProvider.uriFor(f);
            String mime = LocalFileProvider.mimeFor(safe);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, mime);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            appCtx.startActivity(i);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean deleteUploadedFile(String name) {
        try {
            String safe = sanitiseFileName(name);
            File f = new File(uploadDir(appCtx), safe);
            return f.exists() && f.isFile() && f.delete();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String formatSize(long bytes) {
        if (bytes >= 1024L * 1024 * 1024) return String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024 * 1024));
        if (bytes >= 1024L * 1024) return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024));
        if (bytes >= 1024L) return String.format(Locale.US, "%.0f KB", bytes / 1024.0);
        return bytes + " B";
    }

    private String handleRemoteKey(String codeStr) {
        if (codeStr == null) return "";
        String c = codeStr.trim().toUpperCase(Locale.ROOT);
        if ("HOME".equals(c)) {
            if (!HomeKeyService.performHome()) launchTarget("_home");
            return "Home";
        }
        if ("BACK".equals(c)) {
            Activity act = activeRef.get();
            if (act != null && !act.isFinishing()) {
                injectToActivity(act, KeyEvent.KEYCODE_BACK);
                return "Kembali";
            }
            if (HomeKeyService.performBack()) return "Kembali";
            return "Aktifkan layanan aksesibilitas untuk Back global";
        }
        if ("POWER".equals(c)) {
            if (HomeKeyService.canOpenPowerMenu()) {
                HomeKeyService.openPowerMenu();
                return "Menu Daya TV";
            }
            launchTarget("_screensaver");
            return "Screensaver";
        }
        if ("SETTINGS".equals(c)) {
            launchTarget("_settings");
            return "Setelan TV";
        }
        if ("CC".equals(c)) {
            Activity act = activeRef.get();
            if (act instanceof MainActivity) {
                ((MainActivity) act).openControlCenterFromRemote();
                return "Control Center";
            }
            launchTarget("_home");
            return "Beranda";
        }
        if ("LAUNCHER_MENU".equals(c)) {
            Activity act = activeRef.get();
            if (act instanceof MainActivity) {
                ((MainActivity) act).openLauncherMenuFromRemote();
                return "Menu Launcher";
            }
            launchTarget("_launcher_settings");
            return "Setelan Launcher";
        }
        if ("APP_LIBRARY".equals(c)) {
            Activity act = activeRef.get();
            if (act instanceof MainActivity) {
                ((MainActivity) act).openAppLibraryFromRemote();
                return "Pustaka Aplikasi";
            }
            launchTarget("_home");
            return "Beranda";
        }
        if ("QR_DIALOG".equals(c)) {
            Activity act = activeRef.get();
            if (act instanceof MainActivity) {
                ((MainActivity) act).showQrRemoteFromRemote();
                return "QR Remote Web";
            }
            return "Buka Beranda dulu";
        }
        if ("SPEED_TEST".equals(c)) {
            Activity act = activeRef.get();
            if (act instanceof MainActivity) {
                ((MainActivity) act).showSpeedTestFromRemote();
                return "Menjalankan Speed Test TV...";
            }
            return "Buka Beranda dulu";
        }

        int keyCode = mapKeyCode(c);
        if (keyCode == KeyEvent.KEYCODE_UNKNOWN) return "";
        Activity act = activeRef.get();
        if (act != null && !act.isFinishing()) {
            injectToActivity(act, keyCode);
            return "OK";
        }
        return "Navigasi D-pad aktif saat di beranda CleanYourTV";
    }

    private static void injectToActivity(Activity act, int keyCode) {
        MAIN.post(() -> {
            try {
                long now = SystemClock.uptimeMillis();
                act.dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
                act.dispatchKeyEvent(new KeyEvent(now, now + 20, KeyEvent.ACTION_UP, keyCode, 0));
            } catch (Throwable ignored) {
            }
        });
    }

    private static int mapKeyCode(String c) {
        switch (c) {
            case "UP": return KeyEvent.KEYCODE_DPAD_UP;
            case "DOWN": return KeyEvent.KEYCODE_DPAD_DOWN;
            case "LEFT": return KeyEvent.KEYCODE_DPAD_LEFT;
            case "RIGHT": return KeyEvent.KEYCODE_DPAD_RIGHT;
            case "OK": return KeyEvent.KEYCODE_DPAD_CENTER;
            case "MENU": return KeyEvent.KEYCODE_MENU;
            case "CH_UP": return KeyEvent.KEYCODE_CHANNEL_UP;
            case "CH_DOWN": return KeyEvent.KEYCODE_CHANNEL_DOWN;
            case "DEL": return KeyEvent.KEYCODE_DEL;
            case "0": return KeyEvent.KEYCODE_0;
            case "1": return KeyEvent.KEYCODE_1;
            case "2": return KeyEvent.KEYCODE_2;
            case "3": return KeyEvent.KEYCODE_3;
            case "4": return KeyEvent.KEYCODE_4;
            case "5": return KeyEvent.KEYCODE_5;
            case "6": return KeyEvent.KEYCODE_6;
            case "7": return KeyEvent.KEYCODE_7;
            case "8": return KeyEvent.KEYCODE_8;
            case "9": return KeyEvent.KEYCODE_9;
            default: return KeyEvent.KEYCODE_UNKNOWN;
        }
    }

    private void dispatchMediaKey(String cmd) {
        AudioManager am = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null || cmd == null) return;
        int code;
        if ("playpause".equals(cmd)) code = KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE;
        else if ("next".equals(cmd)) code = KeyEvent.KEYCODE_MEDIA_NEXT;
        else if ("prev".equals(cmd)) code = KeyEvent.KEYCODE_MEDIA_PREVIOUS;
        else return;
        long now = SystemClock.uptimeMillis();
        am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0));
        am.dispatchMediaKeyEvent(new KeyEvent(now, now + 20, KeyEvent.ACTION_UP, code, 0));
    }

    private String buildStatusJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("url", localUrl(appCtx));
            o.put("availRamMb", TvBooster.availMb(appCtx));
            o.put("freeStorageMb", StorageMonitor.freeStorageMb());
            o.put("liveScore", LiveScoreService.isEnabled(appCtx));
            o.put("ambientMusic", StorageMonitor.isAmbientMusicEnabled(appCtx));
            o.put("weeklyClean", StorageMonitor.isWeeklyCleanEnabled(appCtx));
            o.put("bmkg", BmkgQuakeMonitor.isEnabled(appCtx));
            o.put("hasWallpaper", WallpaperPlayer.customFile(appCtx).exists());
            DeviceLocation.Info loc = DeviceLocation.get(appCtx);
            o.put("locAuto", loc.auto);
            o.put("locCity", loc.displayPlace());
            o.put("locMode", loc.modeLabel());
            JSONArray rem = new JSONArray();
            List<ShowReminders.Item> list = ShowReminders.loadAll(appCtx);
            for (ShowReminders.Item it : list) {
                rem.put(new JSONObject()
                        .put("id", it.id)
                        .put("time", it.timeLabel)
                        .put("day", ShowReminders.dayLabel(it.triggerMs))
                        .put("title", it.title)
                        .put("channel", it.channel));
            }
            o.put("reminders", rem);
            return o.toString();
        } catch (Throwable e) {
            return "{}";
        }
    }

    private String buildInstalledAppsJson() {
        try {
            PackageManager pm = appCtx.getPackageManager();
            String selfPkg = appCtx.getPackageName();
            Map<String, String> found = new LinkedHashMap<>();

            Intent leanback = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
            collectApps(pm, leanback, selfPkg, found);

            Intent normal = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            collectApps(pm, normal, selfPkg, found);

            List<Map.Entry<String, String>> sorted = new ArrayList<>(found.entrySet());
            Collections.sort(sorted, (a, b) -> a.getValue().compareToIgnoreCase(b.getValue()));

            JSONArray arr = new JSONArray();
            for (Map.Entry<String, String> e : sorted) {
                arr.put(new JSONObject().put("pkg", e.getKey()).put("name", e.getValue()));
            }
            return new JSONObject().put("apps", arr).toString();
        } catch (Throwable e) {
            return "{\"apps\":[]}";
        }
    }

    private static void collectApps(PackageManager pm, Intent query, String selfPkg, Map<String, String> out) {
        try {
            List<ResolveInfo> list = pm.queryIntentActivities(query, 0);
            if (list == null) return;
            for (ResolveInfo ri : list) {
                if (ri == null || ri.activityInfo == null) continue;
                String pkg = ri.activityInfo.packageName;
                if (pkg == null || pkg.isEmpty() || pkg.equals(selfPkg) || out.containsKey(pkg)) continue;
                CharSequence lbl = ri.loadLabel(pm);
                String name = (lbl == null || lbl.length() == 0) ? pkg : lbl.toString().trim();
                out.put(pkg, name);
            }
        } catch (Throwable ignored) {
        }
    }

    private byte[] getAppIconPng(String pkg) {
        if (pkg == null || pkg.isEmpty()) return null;
        byte[] cached = iconCache.get(pkg);
        if (cached != null) return cached;
        try {
            Drawable d = appCtx.getPackageManager().getApplicationIcon(pkg);
            int sz = 64;
            Bitmap bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            d.setBounds(0, 0, sz, sz);
            d.draw(c);
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.PNG, 90, baos);
            bmp.recycle();
            byte[] data = baos.toByteArray();
            if (iconCache.size() < 120) iconCache.put(pkg, data);
            return data;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private boolean launchLyricsPreview(String title, String artist) {
        try {
            Intent i = new Intent(appCtx, LyricsActivity.class);
            if (title != null) i.putExtra(LyricsActivity.EXTRA_TITLE, title);
            if (artist != null) i.putExtra(LyricsActivity.EXTRA_ARTIST, artist);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appCtx.startActivity(i);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean launchTarget(String target) {
        if (target == null || target.isEmpty()) return false;
        try {
            Intent i;
            if ("_gemini".equals(target)) {
                i = new Intent(appCtx, GeminiActivity.class);
            } else if ("_reminder".equals(target)) {
                i = new Intent(appCtx, ShowReminderActivity.class);
            } else if ("_lyrics".equals(target)) {
                i = new Intent(appCtx, LyricsActivity.class);
            } else if ("_tvguide".equals(target)) {
                i = new Intent(appCtx, TvGuideActivity.class);
            } else if ("_sports".equals(target)) {
                i = new Intent(appCtx, SportsHubActivity.class);
            } else if ("_movies".equals(target)) {
                i = new Intent(appCtx, MovieHubActivity.class);
            } else if ("_weather".equals(target)) {
                i = new Intent(appCtx, WeatherForecastActivity.class);
            } else if ("_prayer".equals(target)) {
                i = new Intent(appCtx, PrayerHubActivity.class);
            } else if ("_monitor".equals(target)) {
                i = new Intent(appCtx, SystemMonitorActivity.class);
            } else if ("_launcher_settings".equals(target)) {
                i = new Intent(appCtx, LauncherSettingsActivity.class);
            } else if ("_wifi".equals(target)) {
                i = new Intent(Settings.ACTION_WIFI_SETTINGS);
            } else if ("_bluetooth".equals(target)) {
                i = new Intent(Settings.ACTION_BLUETOOTH_SETTINGS);
            } else if ("_storage".equals(target)) {
                i = new Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS);
            } else if ("_settings".equals(target)) {
                i = new Intent(Settings.ACTION_SETTINGS);
            } else if ("_screensaver".equals(target)) {
                i = new Intent(Intent.ACTION_MAIN);
                i.setClassName("com.android.systemui", "com.android.systemui.Somnambulator");
            } else if ("_home".equals(target)) {
                i = new Intent(Intent.ACTION_MAIN);
                i.addCategory(Intent.CATEGORY_HOME);
                i.setPackage(appCtx.getPackageName());
            } else {
                i = appCtx.getPackageManager().getLeanbackLaunchIntentForPackage(target);
                if (i == null) i = appCtx.getPackageManager().getLaunchIntentForPackage(target);
            }
            if (i == null) return false;
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appCtx.startActivity(i);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private String openUrlInBrowser(String raw) {
        try {
            if (raw == null || raw.trim().isEmpty()) {
                return "{\"ok\":false,\"msg\":\"Link website kosong\"}";
            }
            String s = raw.trim();
            // Extract first http(s) URL if user pasted a full shared message snippet
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("https?://[^\\s\"'<>]+",
                    java.util.regex.Pattern.CASE_INSENSITIVE).matcher(s);
            String url;
            if (m.find()) {
                url = m.group();
            } else {
                // Bare domain like "kompas.com" or "www.google.com/search?q=tv"
                String firstToken = s.split("\\s+")[0];
                if (!firstToken.contains(".")) {
                    url = "https://www.google.com/search?q=" + Uri.encode(s);
                } else {
                    url = "https://" + firstToken;
                }
            }
            Uri uri = Uri.parse(url);
            String host = uri.getHost();
            if (host == null || host.isEmpty()) host = url;

            PackageManager pm = appCtx.getPackageManager();
            Intent base = new Intent(Intent.ACTION_VIEW, uri);
            base.addCategory(Intent.CATEGORY_BROWSABLE);
            List<ResolveInfo> candidates = pm.queryIntentActivities(base, PackageManager.MATCH_DEFAULT_ONLY);
            if (candidates == null || candidates.isEmpty()) {
                candidates = pm.queryIntentActivities(new Intent(Intent.ACTION_VIEW, uri), 0);
            }

            // Prefer real installed TV browsers and skip Android TV's dead framework stub!
            String[] preferred = {
                    "com.tcl.browser",            // BrowseHere (fast Android TV browser)
                    "com.phlox.tvwebbrowser",     // TV Bro
                    "com.internet.tvbrowser",     // Internet TV Browser / Zeus
                    "com.android.chrome",
                    "org.mozilla.firefox",
                    "com.brave.browser",
                    "com.opera.browser",
                    "com.cloudmosa.puffinTV",
                    "com.microsoft.emmx"
            };
            ResolveInfo chosen = null;
            if (candidates != null) {
                for (String prefPkg : preferred) {
                    for (ResolveInfo ri : candidates) {
                        if (ri != null && ri.activityInfo != null && prefPkg.equals(ri.activityInfo.packageName)) {
                            chosen = ri;
                            break;
                        }
                    }
                    if (chosen != null) break;
                }
                if (chosen == null) {
                    for (ResolveInfo ri : candidates) {
                        if (ri == null || ri.activityInfo == null) continue;
                        String pkg = ri.activityInfo.packageName;
                        if (pkg == null || pkg.contains("frameworkpackagestubs") || pkg.equals(appCtx.getPackageName())) continue;
                        chosen = ri;
                        break;
                    }
                }
            }

            Intent launch = new Intent(Intent.ACTION_VIEW, uri);
            launch.addCategory(Intent.CATEGORY_BROWSABLE);
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            String browserName = "Browser TV";
            if (chosen != null && chosen.activityInfo != null) {
                launch.setClassName(chosen.activityInfo.packageName, chosen.activityInfo.name);
                CharSequence lbl = chosen.loadLabel(pm);
                if (lbl != null && lbl.length() > 0) browserName = lbl.toString().trim();
            } else {
                // Fallback direct check for known installed TV browser packages
                for (String prefPkg : preferred) {
                    Intent pi = pm.getLeanbackLaunchIntentForPackage(prefPkg);
                    if (pi == null) pi = pm.getLaunchIntentForPackage(prefPkg);
                    if (pi != null) {
                        launch.setPackage(prefPkg);
                        break;
                    }
                }
            }

            appCtx.startActivity(launch);
            LiveScoreService.showCustomBanner(appCtx, "Membuka di " + browserName, host, 6);
            return new JSONObject()
                    .put("ok", true)
                    .put("browser", browserName)
                    .put("msg", "Dibuka di " + browserName + ": " + host)
                    .toString();
        } catch (Throwable e) {
            return "{\"ok\":false,\"msg\":\"Browser TV tidak ditemukan atau link tidak valid\"}";
        }
    }

    private boolean openYouTube(String q) {
        if (q == null || q.trim().isEmpty()) return false;
        String s = q.trim();
        try {
            String url = (s.startsWith("http://") || s.startsWith("https://"))
                    ? s
                    : "https://www.youtube.com/results?search_query=" + Uri.encode(s);
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.setPackage("com.google.android.youtube.tv");
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appCtx.startActivity(i);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void adjustVolume(String dir) {
        AudioManager am = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null || dir == null) return;
        if ("up".equals(dir)) {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI);
        } else if ("down".equals(dir)) {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI);
        } else if ("mute".equals(dir)) {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI);
        }
    }

    private static float parseFloatSafe(String s, float def) {
        if (s == null || s.isEmpty()) return def;
        try { return Float.parseFloat(s); } catch (Throwable ignored) { return def; }
    }

    private static void parseParams(String qs, Map<String, String> out) {
        for (String pair : qs.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            try {
                String k = URLDecoder.decode(pair.substring(0, eq), "UTF-8");
                String v = URLDecoder.decode(pair.substring(eq + 1), "UTF-8");
                out.put(k, v);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void sendResponse(OutputStream out, int code, String contentType, String body) throws Exception {
        sendBinary(out, code, contentType, body.getBytes(StandardCharsets.UTF_8), null);
    }

    private static void sendBinary(OutputStream out, int code, String contentType, byte[] bytes, String cacheCtrl) throws Exception {
        StringBuilder h = new StringBuilder();
        h.append("HTTP/1.1 ").append(code).append(code == 200 ? " OK" : " Error").append("\r\n")
                .append("Content-Type: ").append(contentType).append("\r\n")
                .append("Content-Length: ").append(bytes.length).append("\r\n")
                .append("Access-Control-Allow-Origin: *\r\n");
        if (cacheCtrl != null) h.append("Cache-Control: ").append(cacheCtrl).append("\r\n");
        h.append("Connection: close\r\n\r\n");
        out.write(h.toString().getBytes(StandardCharsets.UTF_8));
        out.write(bytes);
        out.flush();
    }

    private static String detectIp(Context ctx) {
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                WifiInfo info = wm.getConnectionInfo();
                int ip = info != null ? info.getIpAddress() : 0;
                if (ip != 0) {
                    return String.format(Locale.ROOT, "%d.%d.%d.%d",
                            (ip & 0xff), (ip >> 8 & 0xff), (ip >> 16 & 0xff), (ip >> 24 & 0xff));
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface ni = ifaces.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                        return a.getHostAddress();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static final String WEB_UI_HTML =
            "<!doctype html><html lang='id'><head><meta charset='utf-8'>"
            + "<meta name='viewport' content='width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no'>"
            + "<title>CleanYourTV Remote</title><style>"
            + "*{box-sizing:border-box;-webkit-tap-highlight-color:transparent;user-select:none;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif}"
            + "body{margin:0;min-height:100vh;background:radial-gradient(circle at 50% 0%,#152234,#06080e 60%);color:#fff;padding:12px 12px 28px}"
            + ".wrap{max-width:360px;margin:0 auto}"
            + ".top{display:flex;align-items:center;justify-content:space-between;margin-bottom:10px}"
            + ".tabs{display:flex;background:rgba(255,255,255,.08);border:1px solid rgba(255,255,255,.12);border-radius:99px;padding:3px;gap:3px}"
            + ".tab{border:none;background:transparent;color:rgba(255,255,255,.7);padding:6px 11px;border-radius:99px;font-size:11.5px;font-weight:600;cursor:pointer}"
            + ".tab.on{background:#fff;color:#0a0d14}"
            + ".pad{position:relative;height:268px;border-radius:22px;background:radial-gradient(circle at 50% 35%,rgba(56,189,248,.13),rgba(10,14,24,.9) 75%);border:1.5px solid rgba(125,211,252,.28);touch-action:none;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:6px;margin-bottom:10px;overflow:hidden;box-shadow:inset 0 0 36px rgba(56,189,248,.07)}"
            + ".pad:active{border-color:rgba(125,211,252,.72)}"
            + ".pad-hint{font-size:13px;font-weight:700;color:rgba(255,255,255,.78);pointer-events:none}"
            + ".pad-sub{font-size:11px;color:rgba(255,255,255,.46);pointer-events:none}"
            + ".spd{display:flex;align-items:center;gap:8px;font-size:11px;color:rgba(255,255,255,.68);margin-top:8px}"
            + ".spd input{flex:1;accent-color:#38bdf8}"
            + ".ram{font-size:11px;background:rgba(74,222,128,.16);color:#4ade80;border:1px solid rgba(74,222,128,.35);padding:4px 9px;border-radius:99px;font-weight:600}"
            + ".remote{background:linear-gradient(180deg,#171c26,#0d1017 55%,#090b10);border:1px solid rgba(255,255,255,.16);border-radius:34px;padding:16px 18px 18px;box-shadow:0 22px 50px rgba(0,0,0,.65),inset 0 1px 0 rgba(255,255,255,.18)}"
            + ".pwr-row{display:flex;align-items:center;justify-content:space-between;margin-bottom:14px}"
            + ".pwr{width:46px;height:36px;border-radius:12px;border:1px solid rgba(255,255,255,.14);background:#1b202b;display:flex;align-items:center;justify-content:center;font-size:17px;cursor:pointer}"
            + ".pwr.tv{color:#f87171}.pwr.box{color:#4ade80}"
            + ".pwr-lbl{font-size:9px;color:rgba(255,255,255,.45);text-align:center;margin-bottom:3px;letter-spacing:.08em}"
            + ".led{width:7px;height:7px;border-radius:50%;background:#1e293b;box-shadow:inset 0 1px 2px #000;transition:.15s}"
            + ".led.lit{background:#38bdf8;box-shadow:0 0 10px #38bdf8}"
            + ".brands{display:grid;grid-template-columns:1fr 1fr;gap:9px;margin-bottom:11px}"
            + ".b-btn{height:38px;border-radius:11px;border:none;font-weight:800;font-size:13px;cursor:pointer;display:flex;align-items:center;justify-content:center;gap:5px;box-shadow:0 3px 10px rgba(0,0,0,.35)}"
            + ".b-yt{background:#f8fafc;color:#111}.b-yt span{color:#ef4444;font-size:14px}"
            + ".b-nf{background:#f8fafc;color:#dc2626;letter-spacing:.08em;font-size:14px}"
            + ".b-sp{background:linear-gradient(135deg,#2563eb,#4f46e5);color:#fff}"
            + ".b-ap{background:#1f2533;color:#e2e8f0;border:1px solid rgba(255,255,255,.14);letter-spacing:.06em}"
            + ".media4{display:grid;grid-template-columns:repeat(4,1fr);gap:7px;margin-bottom:15px}"
            + ".m-btn{height:34px;border-radius:10px;border:1px solid rgba(255,255,255,.12);background:#1b202b;color:#e2e8f0;font-size:13px;font-weight:700;cursor:pointer;display:flex;align-items:center;justify-content:center}"
            + ".dpad-box{position:relative;width:230px;height:212px;margin:0 auto 16px;display:flex;align-items:center;justify-content:center}"
            + ".corner{position:absolute;width:44px;height:40px;border-radius:13px;border:1px solid rgba(255,255,255,.12);background:#1b202b;color:#e2e8f0;font-size:17px;display:flex;align-items:center;justify-content:center;cursor:pointer}"
            + ".c-tl{top:0;left:0}.c-tr{top:0;right:0}.c-bl{bottom:0;left:0}.c-br{bottom:0;right:0}"
            + ".ring{position:relative;width:168px;height:168px;border-radius:50%;background:radial-gradient(circle at 30% 25%,#262d3d,#151923 70%);border:1.5px solid rgba(255,255,255,.16);box-shadow:0 10px 26px rgba(0,0,0,.6),inset 0 2px 3px rgba(255,255,255,.1)}"
            + ".dir{position:absolute;background:transparent;border:none;color:rgba(255,255,255,.78);font-size:17px;cursor:pointer;display:flex;align-items:center;justify-content:center}"
            + ".d-up{top:4px;left:50%;transform:translateX(-50%);width:64px;height:46px}"
            + ".d-dn{bottom:4px;left:50%;transform:translateX(-50%);width:64px;height:46px}"
            + ".d-lt{left:4px;top:50%;transform:translateY(-50%);width:46px;height:64px}"
            + ".d-rt{right:4px;top:50%;transform:translateY(-50%);width:46px;height:64px}"
            + ".ok{position:absolute;top:50%;left:50%;transform:translate(-50%,-50%);width:68px;height:68px;border-radius:50%;border:1.5px solid rgba(255,255,255,.22);background:linear-gradient(145deg,#2a3244,#161b26);color:#fff;font-size:16px;font-weight:800;letter-spacing:.04em;cursor:pointer;box-shadow:0 6px 16px rgba(0,0,0,.55)}"
            + ".rockers{display:grid;grid-template-columns:1fr 78px 1fr;gap:14px;align-items:center;margin-bottom:15px}"
            + ".rocker{background:#181d28;border:1px solid rgba(255,255,255,.13);border-radius:16px;overflow:hidden;display:flex;flex-direction:column}"
            + ".rocker button{height:38px;border:none;background:transparent;color:#fff;font-size:18px;font-weight:700;cursor:pointer}"
            + ".r-lbl{text-align:center;font-size:10px;font-weight:700;color:rgba(255,255,255,.5);letter-spacing:.12em;padding:2px 0}"
            + ".mic-btn{height:52px;border-radius:16px;border:1px solid rgba(125,211,252,.45);background:linear-gradient(135deg,rgba(56,189,248,.25),rgba(129,140,248,.25));color:#7dd3fc;font-size:20px;cursor:pointer;box-shadow:0 0 18px rgba(56,189,248,.18)}"
            + ".numpad{display:grid;grid-template-columns:repeat(3,1fr);gap:8px}"
            + ".num{height:38px;border-radius:11px;border:1px solid rgba(255,255,255,.11);background:#191e29;color:#f1f5f9;font-size:15px;font-weight:700;cursor:pointer}"
            + ".brand-foot{text-align:center;margin-top:13px;font-size:11px;letter-spacing:.18em;color:rgba(255,255,255,.35);font-weight:700}"
            + "button:active{transform:scale(.93)!important;filter:brightness(1.35)}"
            + ".ok:active{transform:translate(-50%,-50%) scale(.93)!important;background:#fff;color:#0a0d14}"
            + ".d-up:active,.d-dn:active{transform:translateX(-50%) scale(.88)!important;color:#38bdf8}"
            + ".d-lt:active,.d-rt:active{transform:translateY(-50%) scale(.88)!important;color:#38bdf8}"
            + ".pane{display:none}.pane.on{display:block}"
            + ".card{background:rgba(15,20,30,.78);border:1px solid rgba(255,255,255,.14);border-radius:20px;padding:14px;margin-bottom:12px}"
            + ".card-hd{display:flex;align-items:center;justify-content:space-between;margin-bottom:9px}"
            + ".card h2{font-size:11px;text-transform:uppercase;letter-spacing:.12em;color:rgba(255,255,255,.6);margin:0 0 9px}"
            + ".card-hd h2{margin:0}"
            + ".badge{font-size:10px;background:rgba(56,189,248,.16);color:#7dd3fc;border:1px solid rgba(56,189,248,.32);padding:2px 8px;border-radius:99px;font-weight:700}"
            + ".grid3{display:grid;grid-template-columns:repeat(3,1fr);gap:7px}"
            + ".grid2{display:grid;grid-template-columns:1fr 1fr;gap:8px}"
            + ".tbtn{border:1px solid rgba(255,255,255,.14);background:rgba(255,255,255,.08);color:#fff;padding:9px 5px;border-radius:13px;font-size:11.5px;font-weight:600;cursor:pointer;display:flex;align-items:center;justify-content:center;gap:4px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}"
            + ".tbtn.on{background:rgba(74,222,128,.16);border-color:rgba(74,222,128,.45);color:#86efac}"
            + ".tbtn.accent{background:linear-gradient(135deg,rgba(56,189,248,.28),rgba(99,102,241,.28));border-color:rgba(125,211,252,.45);color:#e0f2fe}"
            + ".prog{height:6px;background:rgba(255,255,255,.1);border-radius:99px;overflow:hidden;margin-top:8px;display:none}"
            + ".prog i{display:block;height:100%;width:0;background:linear-gradient(90deg,#38bdf8,#4ade80);transition:width .12s}"
            + ".fstat{font-size:11px;color:#7dd3fc;margin-top:6px;display:none}"
            + ".app-grid{display:grid;grid-template-columns:repeat(3,1fr);gap:7px;margin-top:9px;max-height:290px;overflow-y:auto;padding-right:2px}"
            + ".abtn{border:1px solid rgba(255,255,255,.12);background:rgba(255,255,255,.06);color:#fff;padding:8px 5px;border-radius:13px;cursor:pointer;display:flex;flex-direction:column;align-items:center;gap:5px}"
            + ".abtn img{width:30px;height:30px;border-radius:8px;object-fit:contain;background:rgba(255,255,255,.06)}"
            + ".abtn span{font-size:10.5px;font-weight:600;color:rgba(255,255,255,.92);width:100%;text-align:center;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}"
            + ".row{display:flex;gap:7px}"
            + "input[type=text],input:not([type]){flex:1;background:rgba(255,255,255,.08);border:1px solid rgba(255,255,255,.18);border-radius:13px;padding:10px 12px;color:#fff;font-size:13px;outline:none;user-select:text;-webkit-user-select:text}"
            + ".pri{background:linear-gradient(135deg,#38bdf8,#6366f1);border:none;color:#fff;padding:0 14px;border-radius:13px;font-weight:700;font-size:13px;cursor:pointer}"
            + ".rem{display:flex;justify-content:space-between;align-items:center;gap:8px;padding:8px 10px;border-radius:12px;background:rgba(255,255,255,.06);margin-top:8px;font-size:12px}"
            + ".rem>div{min-width:0;flex:1}.rem b{display:block;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}"
            + ".rem small{display:block;color:rgba(255,255,255,.58);font-size:10.5px}"
            + ".openb{padding:5px 9px;font-size:11px;border-radius:9px;background:rgba(56,189,248,.2);border:1px solid rgba(56,189,248,.45);color:#7dd3fc;cursor:pointer;font-weight:600}"
            + ".del{padding:5px 9px;font-size:11px;border-radius:9px;background:rgba(239,68,68,.2);border:1px solid rgba(239,68,68,.4);color:#fca5a5;cursor:pointer}"
            + "#toast{position:fixed;left:50%;bottom:18px;transform:translateX(-50%);background:#0f172a;border:1px solid rgba(125,211,252,.5);padding:9px 15px;border-radius:99px;font-size:12px;display:none;z-index:99;max-width:92vw;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}"
            + "</style></head><body><div class='wrap'>"
            + "<div class='top'><div class='tabs'>"
            + "<button class='tab on' id='t1' onclick='sw(1)'>🎮 Remote</button>"
            + "<button class='tab' id='t3' onclick='sw(3)'>🖱 Mouse</button>"
            + "<button class='tab' id='t2' onclick='sw(2)'>🧰 Tools</button>"
            + "</div><span class='ram' id='ram'>RAM ...</span></div>"
            /* TAB 1: PHYSICAL REMOTE */
            + "<div class='pane on' id='p1'><div class='remote'>"
            + "<div class='pwr-row'>"
            + "<div><div class='pwr-lbl'>LAYAR</div><button class='pwr tv' onclick=\"go('_screensaver')\">⏻</button></div>"
            + "<div class='led' id='led'></div>"
            + "<div><div class='pwr-lbl'>BOX</div><button class='pwr box' onclick=\"k('POWER')\">⏻</button></div>"
            + "</div>"
            + "<div class='brands'>"
            + "<button class='b-btn b-yt' onclick=\"go('com.google.android.youtube.tv')\"><span>▶</span>YouTube</button>"
            + "<button class='b-btn b-nf' onclick=\"go('com.netflix.ninja')\">NETFLIX</button>"
            + "<button class='b-btn b-sp' onclick=\"go('se.hedekonsult.sparkle')\">📺 Sparkle TV</button>"
            + "<button class='b-btn b-ap' onclick=\"go('com.vidio.android.tv')\">VIDIO</button>"
            + "</div>"
            + "<div class='media4'>"
            + "<button class='m-btn' onclick=\"vol('mute')\">🔇</button>"
            + "<button class='m-btn' onclick=\"med('prev')\">⏮</button>"
            + "<button class='m-btn' onclick=\"med('playpause')\">⏯</button>"
            + "<button class='m-btn' onclick=\"med('next')\">⏭</button>"
            + "</div>"
            + "<div class='dpad-box'>"
            + "<button class='corner c-tl' onclick=\"k('SETTINGS')\" title='Setelan'>⚙</button>"
            + "<button class='corner c-tr' onclick=\"k('CC')\" title='Control Center'>⋯</button>"
            + "<div class='ring'>"
            + "<button class='dir d-up' onclick=\"k('UP')\">▲</button>"
            + "<button class='dir d-dn' onclick=\"k('DOWN')\">▼</button>"
            + "<button class='dir d-lt' onclick=\"k('LEFT')\">◀</button>"
            + "<button class='dir d-rt' onclick=\"k('RIGHT')\">▶</button>"
            + "<button class='ok' onclick=\"k('OK')\">OK</button>"
            + "</div>"
            + "<button class='corner c-bl' onclick=\"k('BACK')\" title='Kembali'>←</button>"
            + "<button class='corner c-br' onclick=\"k('HOME')\" title='Beranda'>⌂</button>"
            + "</div>"
            + "<div class='rockers'>"
            + "<div class='rocker'><button onclick=\"vol('up')\">+</button><div class='r-lbl'>VOL</div><button onclick=\"vol('down')\">−</button></div>"
            + "<button class='mic-btn' onclick=\"go('_gemini')\" title='Gemini AI'>✦</button>"
            + "<div class='rocker'><button onclick=\"k('CH_UP')\">▲</button><div class='r-lbl'>CH</div><button onclick=\"k('CH_DOWN')\">▼</button></div>"
            + "</div>"
            + "<div class='numpad'>"
            + "<button class='num' onclick=\"k('1')\">1</button><button class='num' onclick=\"k('2')\">2</button><button class='num' onclick=\"k('3')\">3</button>"
            + "<button class='num' onclick=\"k('4')\">4</button><button class='num' onclick=\"k('5')\">5</button><button class='num' onclick=\"k('6')\">6</button>"
            + "<button class='num' onclick=\"k('7')\">7</button><button class='num' onclick=\"k('8')\">8</button><button class='num' onclick=\"k('9')\">9</button>"
            + "<button class='num' onclick=\"go('_reminder')\">🔔</button><button class='num' onclick=\"k('0')\">0</button><button class='num' onclick=\"k('DEL')\">⌫</button>"
            + "</div>"
            + "<div class='brand-foot'>CLEANYOURTV · SMART REMOTE</div>"
            + "</div></div>"
            /* TAB 2: TOOLS, FILE TRANSFER & WALLPAPER */
            + "<div class='pane' id='p2'>"
            + "<div class='card'><div class='card-hd'><h2>📁 Kirim File & Wallpaper ke TV</h2><span class='badge'>WI-FI CEPAT</span></div>"
            + "<input type='file' id='fAny' multiple style='display:none' onchange='sendFiles(this.files)'>"
            + "<input type='file' id='fWall' accept='image/*' style='display:none' onchange='sendWall(this.files[0])'>"
            + "<div class='grid2'>"
            + "<button class='tbtn accent' onclick=\"document.getElementById('fAny').click()\">📤 Kirim File / APK</button>"
            + "<button class='tbtn accent' onclick=\"document.getElementById('fWall').click()\">🖼 Pasang Wallpaper</button>"
            + "</div>"
            + "<div class='row' style='margin-top:7px'>"
            + "<button class='tbtn' style='flex:1' onclick=\"loadFiles()\">↻ Daftar File TV</button>"
            + "<button class='tbtn' id='wpReset' style='flex:1' onclick=\"post('/api/wallpaper_clear')\">↩ Reset Wallpaper</button>"
            + "</div>"
            + "<div class='prog' id='fProg'><i id='fBar'></i></div>"
            + "<div class='fstat' id='fStat'></div>"
            + "<div id='fList'></div></div>"
            + "<div class='card'><h2>Tools & Aksi Launcher</h2><div class='grid3'>"
            + "<button class='tbtn' onclick=\"go('_gemini')\">✨ Gemini AI</button>"
            + "<button class='tbtn' onclick=\"go('_reminder')\">🔔 Pengingat</button>"
            + "<button class='tbtn' onclick=\"go('_lyrics')\">🎵 Lirik TV</button>"
            + "<button class='tbtn' onclick=\"go('_tvguide')\">📺 Jadwal TV</button>"
            + "<button class='tbtn' onclick=\"go('_sports')\">🏆 Klasemen</button>"
            + "<button class='tbtn' onclick=\"go('_movies')\">🎬 Katalog Film</button>"
            + "<button class='tbtn' onclick=\"go('_weather')\">🌤 Cuaca 5H</button>"
            + "<button class='tbtn' onclick=\"go('_prayer')\">🕌 Sholat RI</button>"
            + "<button class='tbtn' onclick=\"go('_monitor')\">📊 Monitor TV</button>"
            + "<button class='tbtn' onclick=\"post('/api/bmkg_latest')\">🌋 Cek BMKG</button>"
            + "<button class='tbtn' id='bmkgBtn' onclick=\"post('/api/bmkg_toggle')\">🌋 BMKG: ON</button>"
            + "<button class='tbtn' onclick=\"k('SPEED_TEST')\">🚀 SpeedTest</button>"
            + "<button class='tbtn' onclick=\"k('QR_DIALOG')\">📱 QR TV</button>"
            + "<button class='tbtn' onclick=\"k('CC')\">🎛 Control</button>"
            + "<button class='tbtn' onclick=\"post('/api/boost')\">⚡ Boost RAM</button>"
            + "<button class='tbtn' id='lsBtn' onclick=\"post('/api/livescore_toggle')\">⚽ Skor: ON</button>"
            + "<button class='tbtn' onclick=\"post('/api/livescore_test')\">🎯 Tes Skor</button>"
            + "<button class='tbtn' id='ambBtn' onclick=\"post('/api/ambient_toggle')\">🎧 Ambient</button>"
            + "<button class='tbtn' id='acBtn' onclick=\"post('/api/autoclean_toggle')\">🧹 AutoClean</button>"
            + "<button class='tbtn' onclick=\"go('_screensaver')\">🖼 Screensaver</button>"
            + "<button class='tbtn' onclick=\"go('_wifi')\">📶 Wi-Fi</button>"
            + "<button class='tbtn' onclick=\"go('_bluetooth')\">🔵 Bluetooth</button>"
            + "<button class='tbtn' onclick=\"go('_storage')\">💾 Storage</button>"
            + "<button class='tbtn' onclick=\"go('_settings')\">⚙ Setelan TV</button>"
            + "<button class='tbtn' onclick=\"go('_launcher_settings')\">🎨 Setelan UI</button>"
            + "<button class='tbtn' onclick=\"k('LAUNCHER_MENU')\">☰ Menu Home</button>"
            + "<button class='tbtn' onclick=\"k('APP_LIBRARY')\">📦 Pustaka</button>"
            + "</div></div>"
            + "<div class='card'><div class='card-hd'><h2>📍 Lokasi TV (Cuaca, Sholat & BMKG)</h2><span class='badge' id='locBadge'>Otomatis</span></div>"
            + "<div style='font-size:12px;color:rgba(255,255,255,.8);margin-bottom:8px' id='locInfo'>Memuat lokasi...</div>"
            + "<div class='row' style='margin-bottom:8px'>"
            + "<button class='tbtn accent' id='locAutoBtn' style='flex:1' onclick=\"post('/api/location_auto')\">📍 Otomatis (GPS / Lokasi STB)</button>"
            + "</div>"
            + "<div class='row'>"
            + "<input id='locQ' placeholder='Atau ketik kota manual (misal: Medan, Jakarta)...'>"
            + "<button class='pri' onclick='setLocManual()'>Setel</button></div></div>"
            + "<div class='card'><div class='card-hd'><h2>Semua Aplikasi STB</h2><span class='badge' id='appCnt'>Memuat...</span></div>"
            + "<input id='appQ' placeholder='Cari aplikasi di STB...' oninput='renderApps()' style='width:100%'>"
            + "<div class='app-grid' id='apps'></div></div>"
            + "<div class='card'><div class='card-hd'><h2>🌐 Buka Link Website di Browser TV</h2><span class='badge'>TEMPEL = BUKA</span></div>"
            + "<div class='row'>"
            + "<input id='webUrl' placeholder='Tempel link website (otomatis buka di TV)...' onpaste='setTimeout(openWebUrl,90)' onkeydown=\"if(event.key==='Enter')openWebUrl()\">"
            + "<button class='tbtn' style='padding:0 11px' onclick='pasteUrl()' title='Tempel dari Clipboard'>📋</button>"
            + "<button class='pri' onclick='openWebUrl()'>Buka</button></div></div>"
            + "<div class='card'><h2>Kirim Link / Cari di YouTube TV</h2><div class='row'>"
            + "<input id='yt' placeholder='Tempel link YouTube atau ketik judul...'>"
            + "<button class='pri' onclick='sendYt()'>Putar</button></div></div>"
            + "<div class='card'><h2>Pengingat Tayangan TV</h2><div class='row'>"
            + "<input id='rm' placeholder='19:30 Sinetron Terikat Janji di RCTI'>"
            + "<button class='pri' onclick='addRem()'>Setel</button></div><div id='rems'></div></div>"
            + "<div class='card'><h2>Kirim Pesan Kaca ke Layar TV</h2><div class='row'>"
            + "<input id='nt' placeholder='Contoh: Makan malam sudah siap!'>"
            + "<button class='pri' onclick='sendMsg()'>Kirim</button></div></div>"
            + "</div>"
            /* TAB 3: VIRTUAL MOUSE & TOUCHPAD */
            + "<div class='pane' id='p3'>"
            + "<div class='card'><div class='card-hd'><h2>🖱 Touchpad & Mouse TV</h2><span class='badge'>GLOBAL SEMUA APP</span></div>"
            + "<div class='pad' id='mpad'><div class='pad-hint'>Geser jari untuk gerakkan kursor</div><div class='pad-sub'>Ketuk sekali = Klik Kiri</div></div>"
            + "<div class='grid2' style='margin-bottom:8px'>"
            + "<button class='tbtn accent' onclick=\"mClick()\">👆 Klik Kiri</button>"
            + "<button class='tbtn' onclick=\"mLong()\">✋ Klik Tahan</button>"
            + "</div>"
            + "<div class='grid3' style='margin-bottom:8px'>"
            + "<button class='tbtn' onclick=\"mScr('up')\">⬆ Scroll Atas</button>"
            + "<button class='tbtn' onclick=\"mScr('down')\">⬇ Scroll Bawah</button>"
            + "<button class='tbtn' onclick=\"mToggle()\">👁 Kursor</button>"
            + "</div>"
            + "<div class='grid3'>"
            + "<button class='tbtn' onclick=\"mScr('left')\">⬅ Geser Kiri</button>"
            + "<button class='tbtn' onclick=\"mScr('right')\">➡ Geser Kanan</button>"
            + "<button class='tbtn' onclick=\"k('BACK')\">← Kembali</button>"
            + "</div>"
            + "<div class='spd'><span>Kecepatan</span><input id='mSpd' type='range' min='1' max='4' step='0.2' value='2.2'><span id='mSpdV'>2.2x</span></div>"
            + "</div></div>"
            + "</div><div id='toast'></div><script>"
            + "var _apps=[];"
            + "function esc(s){return (s||'').replace(/[&<>\"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','\"':'&quot;',\"'\":'&#39;'}[c]))}"
            + "function sw(n){[1,2,3].forEach(i=>{document.getElementById('p'+i).classList.toggle('on',i===n);document.getElementById('t'+i).classList.toggle('on',i===n);});if(n===2){if(!_apps.length)loadApps();loadFiles();}if(n===3){post('/api/mouse/toggle','show=1',true);}}"
            + "var _mVis=true,_mDx=0,_mDy=0,_mTimer=null,_mLast=null,_mStart=null,_mMoved=0;"
            + "function mFlush(){_mTimer=null;if(!_mDx&&!_mDy)return;var dx=Math.round(_mDx),dy=Math.round(_mDy);_mDx=0;_mDy=0;fetch('/api/mouse/move',{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body:'dx='+dx+'&dy='+dy}).catch(()=>{});}"
            + "function mClick(){post('/api/mouse/click','',true)}"
            + "function mLong(){post('/api/mouse/longclick','')}"
            + "function mScr(d){post('/api/mouse/scroll','dir='+d,true)}"
            + "function mToggle(){_mVis=!_mVis;post('/api/mouse/toggle','show='+(_mVis?'1':'0'))}"
            + "(function(){var p=document.getElementById('mpad'),sp=document.getElementById('mSpd'),sv=document.getElementById('mSpdV');if(!p)return;if(sp&&sv)sp.oninput=()=>sv.textContent=parseFloat(sp.value).toFixed(1)+'x';function gain(){return sp?parseFloat(sp.value):2.2}"
            + "p.addEventListener('touchstart',e=>{if(!e.touches.length)return;var t=e.touches[0];_mLast={x:t.clientX,y:t.clientY};_mStart={x:t.clientX,y:t.clientY,ts:Date.now()};_mMoved=0;},{passive:false});"
            + "p.addEventListener('touchmove',e=>{e.preventDefault();if(!e.touches.length||!_mLast)return;var t=e.touches[0],g=gain(),dx=(t.clientX-_mLast.x)*g,dy=(t.clientY-_mLast.y)*g;_mLast={x:t.clientX,y:t.clientY};_mMoved+=Math.abs(dx)+Math.abs(dy);_mDx+=dx;_mDy+=dy;if(!_mTimer)_mTimer=setTimeout(mFlush,32);},{passive:false});"
            + "p.addEventListener('touchend',e=>{if(_mStart&&_mMoved<12&&(Date.now()-_mStart.ts)<260){mClick();}_mLast=null;_mStart=null;});"
            + "var md=false;p.addEventListener('mousedown',e=>{md=true;_mLast={x:e.clientX,y:e.clientY};_mStart={ts:Date.now()};_mMoved=0;});"
            + "window.addEventListener('mousemove',e=>{if(!md||!_mLast)return;var g=gain(),dx=(e.clientX-_mLast.x)*g,dy=(e.clientY-_mLast.y)*g;_mLast={x:e.clientX,y:e.clientY};_mMoved+=Math.abs(dx)+Math.abs(dy);_mDx+=dx;_mDy+=dy;if(!_mTimer)_mTimer=setTimeout(mFlush,32);});"
            + "window.addEventListener('mouseup',()=>{if(md&&_mStart&&_mMoved<8&&(Date.now()-_mStart.ts)<260)mClick();md=false;_mLast=null;});})();"
            + "function pulse(){if(navigator.vibrate)navigator.vibrate(14);var l=document.getElementById('led');if(l){l.classList.add('lit');setTimeout(()=>l.classList.remove('lit'),160)}}"
            + "function tip(m){if(!m||m==='OK')return;var t=document.getElementById('toast');t.textContent=m;t.style.display='block';clearTimeout(window._tt);window._tt=setTimeout(()=>t.style.display='none',2600)}"
            + "async function post(u,b,quiet){pulse();try{var r=await fetch(u,{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body:b||''});var j=await r.json();if(!quiet)tip(j.msg);if(u!=='/api/key')load();}catch(e){tip('TV tidak terjangkau')}}"
            + "function k(c){post('/api/key','code='+c,c==='UP'||c==='DOWN'||c==='LEFT'||c==='RIGHT'||c==='OK')}"
            + "function go(p){post('/api/launch','pkg='+encodeURIComponent(p))}"
            + "function vol(d){post('/api/volume','dir='+d,true)}"
            + "function med(c){post('/api/media','cmd='+c,true)}"
            + "function sendYt(){var v=document.getElementById('yt').value.trim();if(!v)return;post('/api/youtube','q='+encodeURIComponent(v));document.getElementById('yt').value=''}"
            + "function openWebUrl(){var el=document.getElementById('webUrl');if(!el)return;var v=el.value.trim();if(!v)return;post('/api/open_url','url='+encodeURIComponent(v));el.value='';}"
            + "async function pasteUrl(){try{if(navigator.clipboard&&navigator.clipboard.readText){var t=(await navigator.clipboard.readText()||'').trim();if(t){document.getElementById('webUrl').value=t;openWebUrl();return;}}}catch(e){}var el=document.getElementById('webUrl');if(el){el.focus();tip('Tahan kolom lalu pilih Tempel (langsung terbuka di TV)');}}"
            + "function addRem(){var v=document.getElementById('rm').value.trim();if(!v)return;post('/api/reminder','text='+encodeURIComponent(v));document.getElementById('rm').value=''}"
            + "function delRem(id){post('/api/reminder_del','id='+id)}"
            + "function sendMsg(){var v=document.getElementById('nt').value.trim();if(!v)return;post('/api/notify','msg='+encodeURIComponent(v));document.getElementById('nt').value=''}"
            + "function setLocManual(){var v=document.getElementById('locQ').value.trim();if(!v)return;post('/api/location_manual','city='+encodeURIComponent(v));document.getElementById('locQ').value=''}"
            + "function xhrUpload(url,blob,label){return new Promise((res,rej)=>{var p=document.getElementById('fProg'),b=document.getElementById('fBar'),st=document.getElementById('fStat');p.style.display='block';st.style.display='block';b.style.width='2%';st.textContent='Mengirim '+label+'...';var x=new XMLHttpRequest();x.open('POST',url,true);x.upload.onprogress=e=>{if(e.lengthComputable){var pct=Math.round(e.loaded*100/e.total);b.style.width=pct+'%';st.textContent='Mengirim '+label+' ('+pct+'%)';}};x.onload=()=>{try{res(JSON.parse(x.responseText));}catch(err){rej(err);}};x.onerror=rej;x.send(blob);});}"
            + "async function sendFiles(list){if(!list||!list.length)return;for(var i=0;i<list.length;i++){var f=list[i];try{var j=await xhrUpload('/api/upload?name='+encodeURIComponent(f.name),f,f.name);tip(j.msg||'Terkirim');}catch(e){tip('Gagal kirim '+f.name);}}document.getElementById('fAny').value='';setTimeout(()=>{document.getElementById('fProg').style.display='none';document.getElementById('fStat').style.display='none';},1400);loadFiles();}"
            + "function sendWall(f){if(!f)return;var rd=new FileReader();rd.onload=e=>{var im=new Image();im.onload=()=>{var maxW=1920,maxH=1080,sc=Math.min(1,maxW/im.width,maxH/im.height);var cv=document.createElement('canvas');cv.width=Math.round(im.width*sc);cv.height=Math.round(im.height*sc);cv.getContext('2d').drawImage(im,0,0,cv.width,cv.height);cv.toBlob(async bl=>{try{var j=await xhrUpload('/api/wallpaper',bl,'Wallpaper TV');tip(j.msg);load();}catch(err){tip('Gagal kirim wallpaper');}document.getElementById('fWall').value='';setTimeout(()=>{document.getElementById('fProg').style.display='none';document.getElementById('fStat').style.display='none';},1200);},'image/jpeg',0.86);};im.src=e.target.result;};rd.readAsDataURL(f);}"
            + "async function loadFiles(){try{var r=await fetch('/api/files');var j=await r.json();var h='';(j.files||[]).slice(0,12).forEach(x=>{h+='<div class=\"rem\"><div><b>'+esc(x.name)+'</b><small>'+esc(x.size)+'</small></div><button class=\"openb\" onclick=\"openF(\\''+esc(x.name)+'\\')\">Buka</button><button class=\"del\" onclick=\"delF(\\''+esc(x.name)+'\\')\">✕</button></div>'});document.getElementById('fList').innerHTML=h;}catch(e){}}"
            + "function openF(n){post('/api/file_open','name='+encodeURIComponent(n))}"
            + "async function delF(n){await post('/api/file_del','name='+encodeURIComponent(n));loadFiles();}"
            + "function renderApps(){var q=(document.getElementById('appQ').value||'').trim().toLowerCase();var list=_apps.filter(a=>!q||a.name.toLowerCase().includes(q)||a.pkg.toLowerCase().includes(q));document.getElementById('appCnt').textContent=list.length+' APP';var h='';list.forEach(a=>{h+='<button class=\"abtn\" onclick=\"go(\\''+esc(a.pkg)+'\\')\"><img loading=\"lazy\" src=\"/api/icon?pkg='+encodeURIComponent(a.pkg)+'\" alt=\"\"><span>'+esc(a.name)+'</span></button>'});document.getElementById('apps').innerHTML=h||'<div style=\"grid-column:1/-1;text-align:center;color:rgba(255,255,255,.45);font-size:12px;padding:12px\">Tidak ada aplikasi cocok</div>';}"
            + "async function loadApps(){try{var r=await fetch('/api/apps');var j=await r.json();_apps=j.apps||[];renderApps();}catch(e){}}"
            + "async function load(){try{var r=await fetch('/api/status');var j=await r.json();document.getElementById('ram').textContent='RAM '+j.availRamMb+' MB';var lb=document.getElementById('lsBtn');if(lb){lb.textContent=j.liveScore?'⚽ Skor: ON':'⚽ Skor: OFF';lb.classList.toggle('on',!!j.liveScore);}var ab=document.getElementById('ambBtn');if(ab){ab.textContent=j.ambientMusic?'🎧 Ambient: ON':'🎧 Ambient: OFF';ab.classList.toggle('on',!!j.ambientMusic);}var ac=document.getElementById('acBtn');if(ac){ac.textContent=j.weeklyClean?'🧹 Auto: ON':'🧹 Auto: OFF';ac.classList.toggle('on',!!j.weeklyClean);}var bm=document.getElementById('bmkgBtn');if(bm){bm.textContent=j.bmkg?'🌋 BMKG: ON':'🌋 BMKG: OFF';bm.classList.toggle('on',!!j.bmkg);}var wr=document.getElementById('wpReset');if(wr){wr.classList.toggle('on',!!j.hasWallpaper);}var lb2=document.getElementById('locBadge');if(lb2&&j.locMode){lb2.textContent=j.locAuto?'OTOMATIS':'MANUAL';}var li=document.getElementById('locInfo');if(li&&j.locCity){li.textContent=j.locCity+' · '+j.locMode;}var la=document.getElementById('locAutoBtn');if(la){la.classList.toggle('on',!!j.locAuto);}var h='';(j.reminders||[]).forEach(x=>{h+='<div class=\"rem\"><div><b>'+esc(x.time)+' · '+esc(x.title)+'</b><small>'+esc(x.day)+(x.channel?' · '+esc(x.channel):'')+'</small></div><button class=\"del\" onclick=\"delRem('+x.id+')\">Hapus</button></div>'});document.getElementById('rems').innerHTML=h;}catch(e){}}"
            + "load();loadApps();setInterval(load,15000);"
            + "</script></body></html>";
}
