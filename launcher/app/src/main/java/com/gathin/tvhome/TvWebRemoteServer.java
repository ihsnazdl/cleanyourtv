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
import android.view.FocusFinder;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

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
    static final int DISCOVERY_PORT = 8766;
    static final String DISCOVERY_MAGIC = "CLEANYOURTV_DISCOVER";

    private static volatile TvWebRemoteServer instance;
    private static volatile WeakReference<Activity> activeRef = new WeakReference<>(null);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ThreadLocal<Boolean> KEEP_ALIVE_TL = new ThreadLocal<>();

    private final Context appCtx;
    private final Map<String, byte[]> iconCache = new ConcurrentHashMap<>();
    private final ExecutorService httpPool = Executors.newCachedThreadPool();
    private final ExecutorService keyExec = Executors.newSingleThreadExecutor();
    private final ExecutorService touchExec = Executors.newSingleThreadExecutor();
    private final Object screenCapLock = new Object();
    private final Object capShellLock = new Object();
    private java.lang.Process capShellProc;
    private OutputStream capShellIn;
    private BufferedReader capShellOut;
    private final Object inputShellLock = new Object();
    private java.lang.Process inputShellProc;
    private OutputStream inputShellIn;
    private BufferedReader inputShellOut;
    private volatile Boolean rootInputCached;
    private byte[] lastMirrorJpeg;
    private long lastMirrorTs;
    private volatile boolean running;
    private ServerSocket server;

    private TvWebRemoteServer(Context ctx) {
        this.appCtx = ctx.getApplicationContext();
    }

    static void setActiveActivity(Activity a) {
        activeRef = new WeakReference<>(a);
        if (a != null) {
            HomeKeyService.setActiveForegroundPkg(a.getPackageName());
        }
    }

    static void clearActiveActivity(Activity a) {
        Activity cur = activeRef.get();
        if (cur == a) activeRef = new WeakReference<>(null);
    }

    static synchronized void ensureStarted(Context ctx) {
        if (instance != null && instance.running && instance.server != null && !instance.server.isClosed()) return;
        if (instance != null) {
            try { if (instance.server != null) instance.server.close(); } catch (Throwable ignored) {}
        }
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
        AtvRemoteV2.init(appCtx);
        // Probe root input availability once asynchronously so /api/status never blocks
        touchExec.execute(this::isRootInputAvailable);
        Thread t = new Thread(() -> {
            try {
                ServerSocket bound = null;
                for (int attempt = 0; attempt < 5 && running; attempt++) {
                    try {
                        ServerSocket ss = new ServerSocket();
                        ss.setReuseAddress(true);
                        ss.bind(new java.net.InetSocketAddress(PORT), 128);
                        bound = ss;
                        break;
                    } catch (Throwable bindErr) {
                        Log.w(TAG, "Bind :8765 attempt " + (attempt + 1) + " failed: " + bindErr.getMessage());
                        try { Thread.sleep(600L); } catch (InterruptedException ie) { break; }
                    }
                }
                if (bound == null) {
                    running = false;
                    return;
                }
                server = bound;
                Log.i(TAG, "Web Remote listening on " + localUrl(appCtx));
                while (running && !server.isClosed()) {
                    try {
                        Socket sock = server.accept();
                        try {
                            sock.setTcpNoDelay(true);
                        } catch (Throwable ignored) {
                        }
                        httpPool.execute(() -> handleClient(sock));
                    } catch (Throwable accErr) {
                        if (!running || server.isClosed()) break;
                    }
                }
            } catch (Throwable e) {
                Log.w(TAG, "Web Remote stopped: " + e.getMessage());
            } finally {
                running = false;
            }
        }, "tvhome-web-srv");
        t.setDaemon(true);
        t.start();
        startDiscoveryResponder();
    }

    /** Zero-CPU UDP broadcast responder on port 8766 so Remote APK auto-discovers ANY TV/STB IP on Wi-Fi. */
    private void startDiscoveryResponder() {
        Thread dt = new Thread(() -> {
            java.net.DatagramSocket ds = null;
            try {
                ds = new java.net.DatagramSocket(null);
                ds.setReuseAddress(true);
                ds.setBroadcast(true);
                ds.bind(new java.net.InetSocketAddress(DISCOVERY_PORT));
                byte[] buf = new byte[256];
                while (running && !ds.isClosed()) {
                    java.net.DatagramPacket pkt = new java.net.DatagramPacket(buf, buf.length);
                    ds.receive(pkt);
                    String msg = new String(pkt.getData(), pkt.getOffset(), pkt.getLength(), StandardCharsets.UTF_8).trim();
                    if (!msg.startsWith(DISCOVERY_MAGIC)) continue;
                    String ip = detectIp(appCtx);
                    if (ip == null || ip.isEmpty()) continue;
                    String model = android.os.Build.MODEL != null && !android.os.Build.MODEL.trim().isEmpty()
                            ? android.os.Build.MODEL.trim() : "Android TV";
                    byte[] reply = new JSONObject()
                            .put("app", "CleanYourTV")
                            .put("name", model)
                            .put("ip", ip)
                            .put("port", PORT)
                            .toString().getBytes(StandardCharsets.UTF_8);
                    java.net.DatagramPacket outPkt = new java.net.DatagramPacket(
                            reply, reply.length, pkt.getAddress(), pkt.getPort());
                    ds.send(outPkt);
                }
            } catch (Throwable e) {
                Log.w(TAG, "Discovery responder stopped: " + e.getMessage());
            } finally {
                if (ds != null) { try { ds.close(); } catch (Throwable ignored) {} }
            }
        }, "tvhome-udp-disc");
        dt.setDaemon(true);
        dt.start();
    }

    private static String readAsciiLine(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(128);
        int b;
        while ((b = in.read()) != -1) {
            // Immediately drop TLS ClientHello (0x16) or binary probes so Chrome HTTPS-First falls back to HTTP in <5ms
            if (bos.size() == 0 && b < 0x20 && b != '\r' && b != '\n') return null;
            if (b == '\n') break;
            if (b != '\r') bos.write(b);
            if (bos.size() > 8192) break;
        }
        if (b == -1 && bos.size() == 0) return null;
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    private void handleClient(Socket sock) {
        try (Socket s = sock) {
            BufferedInputStream bis = new BufferedInputStream(s.getInputStream(), 32768);
            OutputStream out = s.getOutputStream();
            for (int reqCount = 0; reqCount < 200 && running; reqCount++) {
                s.setSoTimeout(reqCount == 0 ? 15_000 : 65_000);
                String reqLine;
                try {
                    reqLine = readAsciiLine(bis);
                } catch (java.net.SocketTimeoutException ste) {
                    return;
                }
                if (reqLine == null || reqLine.isEmpty()) return;
                String[] parts = reqLine.split(" ");
                String method = parts.length > 0 ? parts[0] : "GET";
                String fullPath = parts.length > 1 ? parts[1] : "/";
                String proto = parts.length > 2 ? parts[2] : "HTTP/1.1";

                long contentLen = 0;
                boolean clientClose = "HTTP/1.0".equalsIgnoreCase(proto);
                boolean acceptGzip = false;
                String line;
                while ((line = readAsciiLine(bis)) != null && !line.isEmpty()) {
                    String low = line.toLowerCase(Locale.ROOT);
                    if (low.startsWith("content-length:")) {
                        try {
                            contentLen = Long.parseLong(line.substring(15).trim());
                        } catch (Throwable ignored) {
                        }
                    } else if (low.startsWith("connection:")) {
                        String val = low.substring(11).trim();
                        if (val.contains("close")) clientClose = true;
                        else if (val.contains("keep-alive")) clientClose = false;
                    } else if (low.startsWith("accept-encoding:")) {
                        if (low.contains("gzip")) acceptGzip = true;
                    }
                }

                String path = fullPath;
                Map<String, String> params = new HashMap<>();
                int qIdx = fullPath.indexOf('?');
                if (qIdx >= 0) {
                    path = fullPath.substring(0, qIdx);
                    parseParams(fullPath.substring(qIdx + 1), params);
                }

                boolean closeOnly = "POST".equals(method) && ("/api/upload".equals(path)
                        || "/api/wallpaper".equals(path)
                        || "/api/gemini_audio".equals(path)
                        || "/api/cast/frame".equals(path))
                        || "/epg.xml".equals(path) || "/epg.xml.gz".equals(path)
                        || "/api/input_focus".equals(path);
                boolean keepAlive = !clientClose && !closeOnly && reqCount < 199;
                KEEP_ALIVE_TL.set(keepAlive);

                if ("OPTIONS".equals(method) || "/favicon.ico".equals(path)) {
                    String hdr = "HTTP/1.1 204 No Content\r\n"
                            + "Access-Control-Allow-Origin: *\r\n"
                            + "Access-Control-Allow-Methods: GET, POST, HEAD, OPTIONS\r\n"
                            + "Access-Control-Allow-Headers: Content-Type\r\n"
                            + "Content-Length: 0\r\n"
                            + (keepAlive ? "Connection: keep-alive\r\nKeep-Alive: timeout=65, max=200\r\n\r\n" : "Connection: close\r\n\r\n");
                    out.write(hdr.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    if (!keepAlive) return;
                    continue;
                }

                if ("GET".equals(method) && ("/".equals(path) || "/index.html".equals(path))) {
                    if (acceptGzip) {
                        byte[] gz = getWebUiGzip();
                        if (gz != null) {
                            Map<String, String> ex = new LinkedHashMap<>();
                            ex.put("Content-Encoding", "gzip");
                            ex.put("Vary", "Accept-Encoding");
                            sendBinaryWithHeaders(out, 200, "text/html; charset=utf-8", gz, "no-store, no-cache, must-revalidate", ex);
                            if (!keepAlive) return;
                            continue;
                        }
                    }
                    sendBinary(out, 200, "text/html; charset=utf-8",
                            getWebUiHtml().getBytes(StandardCharsets.UTF_8), "no-store, no-cache, must-revalidate");
                    if (!keepAlive) return;
                    continue;
                }

                // Binary streaming endpoints (large files & wallpaper — zero base64 / zero OOM)
                if ("POST".equals(method) && "/api/upload".equals(path)) {
                    s.setSoTimeout(60_000);
                    boolean keepApk = !"0".equals(params.get("keep"));
                    sendResponse(out, 200, "application/json; charset=utf-8",
                            handleFileUpload(bis, contentLen, params.get("name"), keepApk));
                    return;
                }
                if ("POST".equals(method) && "/api/wallpaper".equals(path)) {
                    s.setSoTimeout(90_000);
                    sendResponse(out, 200, "application/json; charset=utf-8",
                            handleWallpaperUpload(bis, contentLen, params.get("name")));
                    return;
                }
                if ("POST".equals(method) && "/api/gemini_audio".equals(path)) {
                    s.setSoTimeout(45_000);
                    sendResponse(out, 200, "application/json; charset=utf-8",
                            handleAudioUpload(bis, contentLen, params.get("mime"), "reminder".equals(params.get("mode"))));
                    return;
                }
                if ("POST".equals(method) && "/api/cast/frame".equals(path)) {
                    s.setSoTimeout(10_000);
                    sendResponse(out, 200, "application/json; charset=utf-8",
                            handleCastFrameUpload(bis, contentLen));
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
                } else if (contentLen >= 65536) {
                    keepAlive = false;
                    KEEP_ALIVE_TL.set(false);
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
                dispatchRequest(s, out, method, path, params);
                if (!keepAlive) return;
            }
        } catch (Throwable ignored) {
        } finally {
            KEEP_ALIVE_TL.remove();
        }
    }

    private void dispatchRequest(Socket s, OutputStream out, String method, String path, Map<String, String> params) throws Exception {
            if ("GET".equals(method) && ("/".equals(path) || "/index.html".equals(path))) {
                sendResponse(out, 200, "text/html; charset=utf-8", getWebUiHtml());
            } else if ("/api/status".equals(path)) {
                sendResponse(out, 200, "application/json; charset=utf-8", buildStatusJson());
            } else if ("/api/input_focus".equals(path)) {
                int since = -1;
                if (params.containsKey("since")) {
                    try { since = Integer.parseInt(params.get("since").trim()); } catch (Throwable ignored) {}
                }
                boolean hasPrevActive = params.containsKey("active");
                boolean prevActive = "1".equals(params.get("active"));
                long waitMs = 0L;
                if (params.containsKey("wait")) {
                    try { waitMs = Math.max(0, Math.min(12, Integer.parseInt(params.get("wait").trim()))) * 1000L; }
                    catch (Throwable ignored) {}
                }
                if (waitMs > 0L) {
                    try { s.setSoTimeout((int) (waitMs + 8_000L)); } catch (Throwable ignored) {}
                }
                sendResponse(out, 200, "application/json; charset=utf-8",
                        HomeKeyService.waitForInputFocusJson(since, hasPrevActive, prevActive, waitMs));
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
                AutoWallpaperManager.clearAllManual(appCtx);
                AutoWallpaperManager.setAutoEnabled(appCtx, false);
                notifyWallpaperChanged();
                LiveScoreService.showCustomBanner(appCtx, "Wallpaper TV", "Wallpaper dikembalikan ke tampilan default", 6);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        "{\"ok\":true,\"msg\":\"Wallpaper TV dikembalikan ke default\"}");
            } else if ("/api/wallpaper_auto".equals(path)) {
                String en = params.get("enabled");
                String iv = params.get("interval");
                if (iv != null && !iv.trim().isEmpty()) {
                    try {
                        AutoWallpaperManager.setIntervalMinutes(appCtx, Integer.parseInt(iv.trim()));
                    } catch (Throwable ignored) {}
                }
                if ("1".equals(en) || "true".equalsIgnoreCase(en)) {
                    AutoWallpaperManager.setAutoEnabled(appCtx, true);
                    AutoWallpaperManager.rotateAsync(appCtx, true, this::notifyWallpaperChanged);
                } else if ("0".equals(en) || "false".equalsIgnoreCase(en)) {
                    AutoWallpaperManager.setAutoEnabled(appCtx, false);
                }
                notifyWallpaperChanged();
                boolean on = AutoWallpaperManager.isAutoEnabled(appCtx);
                int curIv = AutoWallpaperManager.getIntervalMinutes(appCtx);
                String msg = on
                        ? "Wallpaper Otomatis AKTIF (" + AutoWallpaperManager.intervalLabel(curIv) + ")"
                        : "Wallpaper Otomatis dimatikan";
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", true).put("enabled", on).put("interval", curIv)
                                .put("label", AutoWallpaperManager.statusLabel(appCtx)).put("msg", msg).toString());
            } else if ("/api/wallpaper_next".equals(path)) {
                if (!AutoWallpaperManager.isAutoEnabled(appCtx)) {
                    AutoWallpaperManager.setAutoEnabled(appCtx, true);
                }
                AutoWallpaperManager.rotateAsync(appCtx, true, this::notifyWallpaperChanged);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        "{\"ok\":true,\"msg\":\"Memuat wallpaper online baru...\"}");
            } else if ("/api/wallpaper_sources".equals(path)) {
                String csv = params.get("sources");
                AutoWallpaperManager.setEnabledSourcesCsv(appCtx, csv);
                if (AutoWallpaperManager.isAutoEnabled(appCtx)) {
                    AutoWallpaperManager.rotateAsync(appCtx, true, this::notifyWallpaperChanged);
                }
                String saved = AutoWallpaperManager.getEnabledSourcesCsv(appCtx);
                int cnt = AutoWallpaperManager.getEnabledSources(appCtx).size();
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", true).put("sources", saved).put("count", cnt)
                                .put("label", AutoWallpaperManager.statusLabel(appCtx))
                                .put("msg", "Sumber wallpaper disimpan (" + cnt + "/" + AutoWallpaperManager.SOURCES.length + " aktif)").toString());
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
                    sendBinary(out, 200, "image/png", png, "public, max-age=86400");
                } else {
                    sendResponse(out, 404, "text/plain; charset=utf-8", "");
                }
            } else if ("/api/ch_logo".equals(path)) {
                String chName = params.get("name");
                String directUrl = params.get("url");
                if (directUrl == null || (!directUrl.startsWith("http://") && !directUrl.startsWith("https://"))) {
                    directUrl = "";
                }
                LiveEpg epgInst = LiveEpg.latest();
                String epgIc = epgInst != null ? epgInst.iconUrl(chName) : "";
                byte[] png = TvChannelLogos.loadLogoPngBytes(appCtx, chName, directUrl, epgIc);
                if (png != null && png.length > 0) {
                    sendBinary(out, 200, "image/png", png, "public, max-age=3600");
                } else {
                    sendResponse(out, 404, "text/plain; charset=utf-8", "");
                }
            } else if ("/api/key".equals(path)) {
                String codeStr = params.get("code");
                JSONObject r = handleRemoteKeyJson(codeStr);
                sendResponse(out, 200, "application/json; charset=utf-8", r.toString());
            } else if ("/api/pair/status".equals(path)) {
                sendResponse(out, 200, "application/json; charset=utf-8", AtvRemoteV2.statusJson().toString());
            } else if ("/api/pair/start".equals(path)) {
                sendResponse(out, 200, "application/json; charset=utf-8", AtvRemoteV2.startPairing().toString());
            } else if ("/api/pair/finish".equals(path)) {
                sendResponse(out, 200, "application/json; charset=utf-8",
                        AtvRemoteV2.finishPairing(params.get("pin")).toString());
            } else if ("/api/pair/reset".equals(path)) {
                AtvRemoteV2.unpair();
                sendResponse(out, 200, "application/json; charset=utf-8",
                        "{\"ok\":true,\"msg\":\"Pairing Remote TV dihapus.\"}");
            } else if ("/api/focus_tv".equals(path)) {
                String target = params.get("target");
                boolean ok = launchWithMode(target, false);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", ok).put("msg", ok ? "Dibuka di TV" : "Gagal membuka").toString());
            } else if ("/api/voice_tv".equals(path)) {
                String target = params.get("target");
                String lang = params.get("lang");
                boolean ok = launchWithMode(target, true, lang);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", ok)
                                .put("msg", ok ? "Mode suara diaktifkan di TV" : "Gagal mengaktifkan suara TV").toString());
            } else if ("/api/assistant".equals(path)) {
                String q = params.get("q");
                String lang = params.get("lang");
                boolean ok = launchGoogleAssistant(q, lang);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", ok)
                                .put("msg", ok ? (q != null && !q.trim().isEmpty()
                                        ? "Membuka Asisten Google: " + q.trim()
                                        : "Asisten Google & suara diaktifkan di TV")
                                        : "Google Assistant tidak tersedia").toString());
            } else if ("/api/gemini".equals(path)) {
                String prompt = params.get("prompt");
                if (prompt == null || prompt.trim().isEmpty()) {
                    sendResponse(out, 200, "application/json; charset=utf-8",
                            "{\"ok\":false,\"msg\":\"Tulis atau ucapkan perintah dulu\"}");
                } else {
                    boolean ok = launchGeminiWithPrompt(prompt.trim());
                    sendResponse(out, 200, "application/json; charset=utf-8",
                            new JSONObject().put("ok", ok)
                                    .put("msg", ok ? "Perintah dikirim ke Gemini AI di TV" : "Gagal membuka Gemini AI").toString());
                }
            } else if ("/api/text".equals(path)) {
                String text = params.get("text");
                boolean submit = "1".equals(params.get("submit"));
                boolean clear = "1".equals(params.get("clear"));
                boolean live = "1".equals(params.get("live"));
                if (clear) {
                    boolean ok = injectTextIntoActiveActivity("", false) || HomeKeyService.clearFocusedInputNode();
                    sendResponse(out, 200, "application/json; charset=utf-8",
                            new JSONObject().put("ok", ok)
                                    .put("msg", ok ? "Kolom teks dibersihkan" : "Fokuskan kolom teks di TV terlebih dahulu").toString());
                } else if (live) {
                    String safeText = text == null ? "" : text;
                    boolean ok = injectTextIntoActiveActivity(safeText, false)
                            || HomeKeyService.inputTextToFocusedNode(safeText, false);
                    sendResponse(out, 200, "application/json; charset=utf-8",
                            new JSONObject().put("ok", ok).put("live", true)
                                    .put("msg", ok ? "OK" : "Mode ketik langsung tidak didukung di kolom ini").toString());
                } else if (text == null || text.isEmpty()) {
                    sendResponse(out, 200, "application/json; charset=utf-8",
                            "{\"ok\":false,\"msg\":\"Teks kosong\"}");
                } else {
                    boolean ok = injectTextIntoActiveActivity(text, submit)
                            || HomeKeyService.inputTextToFocusedNode(text, submit)
                            || (AtvRemoteV2.sendText(text) && (!submit || AtvRemoteV2.sendKey(KeyEvent.KEYCODE_ENTER) || true));
                    sendResponse(out, 200, "application/json; charset=utf-8",
                            new JSONObject().put("ok", ok)
                                    .put("msg", ok
                                            ? (submit ? "Teks dikirim & dicari di TV" : "Teks dimasukkan ke TV")
                                            : "Fokuskan kolom teks di TV terlebih dahulu").toString());
                }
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
                String openTv = params.get("open");
                ShowReminders.Item it = ShowReminders.addFromText(appCtx, text);
                if (it != null) {
                    String msg = "Pengingat disetel: " + it.timeLabel + " · " + it.title
                            + (it.channel.isEmpty() ? "" : " (" + it.channel + ")");
                    LiveScoreService.showCustomBanner(appCtx, "Pengingat TV", msg, 8);
                    if ("1".equals(openTv)) launchTarget("_reminder");
                    sendResponse(out, 200, "application/json; charset=utf-8",
                            new JSONObject().put("ok", true).put("msg", msg).toString());
                } else {
                    sendResponse(out, 200, "application/json; charset=utf-8",
                            "{\"ok\":false,\"msg\":\"Jam tidak terbaca. Contoh: 19:30 Berita Malam di TVRI\"}");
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
                JSONObject r = dispatchMediaKey(params.get("cmd"));
                sendResponse(out, 200, "application/json; charset=utf-8", r.toString());
            } else if ("/api/screenshot".equals(path)) {
                s.setSoTimeout(12_000);
                handleScreenshot(out, params.get("save"));
            } else if ("/api/screen/frame".equals(path)) {
                s.setSoTimeout(10_000);
                int reqW = parseIntSafe(params.get("w"), 720);
                int reqQ = parseIntSafe(params.get("q"), 58);
                handleScreenFrame(out, reqW, reqQ);
            } else if ("/api/screen/touch".equals(path)) {
                JSONObject r = handleScreenTouch(params);
                sendResponse(out, 200, "application/json; charset=utf-8", r.toString());
            } else if ("/api/cast/start".equals(path)) {
                ScreenCastActivity.startReceiver(appCtx);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        "{\"ok\":true,\"msg\":\"TV siap menerima Screencast dari HP\"}");
            } else if ("/api/cast/stop".equals(path)) {
                ScreenCastActivity.stopReceiver();
                sendResponse(out, 200, "application/json; charset=utf-8",
                        "{\"ok\":true,\"msg\":\"Screencast HP ke TV dihentikan\"}");
            } else if ("/api/gamepad".equals(path)) {
                JSONObject r = handleGamepadKey(params.get("code"), params.get("action"));
                sendResponse(out, 200, "application/json; charset=utf-8", r.toString());
            } else if ("/api/tv_channels".equals(path)) {
                s.setSoTimeout(22_000);
                String q = params.get("q");
                String mode = params.get("mode");
                String source = params.get("source");
                String cat = params.get("cat");
                int off = parseIntSafe(params.get("offset"), 0);
                int lim = parseIntSafe(params.get("limit"), 60);
                boolean ref = "1".equals(params.get("refresh"));
                JSONObject r = ChannelAutoTuner.queryLiveChannelsJson(appCtx, q, mode, source, cat, off, lim, ref);
                sendResponse(out, 200, "application/json; charset=utf-8", r.toString());
            } else if ("/api/tv_tune".equals(path)) {
                String uri = params.get("uri");
                long tifId = -1L;
                try {
                    if (params.containsKey("tifId")) tifId = Long.parseLong(params.get("tifId").trim());
                } catch (Throwable ignored) {}
                String pkg = params.get("pkg");
                String title = params.get("title");
                ChannelAutoTuner.TuneResult tr = ChannelAutoTuner.tuneDirect(appCtx, uri, tifId, pkg, title);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", tr.ok).put("msg", tr.message).put("channel", tr.targetName).toString());
            } else if ("/api/channel_sources".equals(path)) {
                sendResponse(out, 200, "application/json; charset=utf-8", buildChannelSourcesJson(null));
            } else if ("/api/channel_sources/set".equals(path)) {
                sendResponse(out, 200, "application/json; charset=utf-8", handleChannelSourcesSet(params));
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
                Activity act = activeRef.get();
                if (act instanceof MainActivity) ((MainActivity) act).refreshAmbientTimerFromRemote();
                int sec = StorageMonitor.getAmbientMusicSec(appCtx);
                String lbl = StorageMonitor.formatAmbientSec(appCtx, sec);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", true).put("enabled", next).put("sec", sec)
                                .put("label", lbl)
                                .put("msg", next ? ("Ambient Musik Otomatis (" + lbl + ") aktif")
                                        : "Ambient Musik Otomatis nonaktif").toString());
            } else if ("/api/ambient_sec".equals(path)) {
                int sec = parseIntSafe(params.get("sec"), StorageMonitor.DEFAULT_AMBIENT_MUSIC_SEC);
                StorageMonitor.setAmbientMusicSec(appCtx, sec);
                Activity act = activeRef.get();
                if (act instanceof MainActivity) ((MainActivity) act).refreshAmbientTimerFromRemote();
                int saved = StorageMonitor.getAmbientMusicSec(appCtx);
                String lbl = StorageMonitor.formatAmbientSec(appCtx, saved);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", true).put("enabled", saved > 0).put("sec", saved)
                                .put("label", lbl)
                                .put("msg", saved > 0
                                        ? ("Durasi Ambient Musik Now Playing Hub: " + lbl)
                                        : "Ambient Musik Otomatis dimatikan").toString());
            } else if ("/api/autoclean_toggle".equals(path)) {
                boolean next = !StorageMonitor.isWeeklyCleanEnabled(appCtx);
                StorageMonitor.setWeeklyCleanEnabled(appCtx, next);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", true).put("enabled", next)
                                .put("msg", next ? "Auto-Clean Mingguan diaktifkan" : "Auto-Clean Mingguan dimatikan").toString());
            } else if ("/api/glass_mode".equals(path)) {
                String dp = params.get("dark");
                boolean next;
                if ("1".equals(dp) || "true".equalsIgnoreCase(dp)) {
                    GlassTheme.setDark(appCtx, true);
                    next = true;
                } else if ("0".equals(dp) || "false".equalsIgnoreCase(dp)) {
                    GlassTheme.setDark(appCtx, false);
                    next = false;
                } else {
                    next = GlassTheme.toggle(appCtx);
                }
                Activity act = activeRef.get();
                if (act instanceof MainActivity) {
                    ((MainActivity) act).refreshGlassThemeFromRemote();
                } else if (act != null) {
                    act.runOnUiThread(() -> {
                        View decor = act.getWindow() != null ? act.getWindow().getDecorView() : null;
                        if (decor != null) LiquidGlassWidgetLayout.refreshTree(decor);
                    });
                }
                String lbl = GlassTheme.label(appCtx);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", true).put("darkGlass", next).put("glassLabel", lbl)
                                .put("msg", "Mode Liquid Glass: " + lbl).toString());
            } else if ("/api/perf_mode".equals(path)) {
                String lp = params.get("lite");
                boolean next;
                if ("1".equals(lp) || "true".equalsIgnoreCase(lp)) {
                    PerfMode.setLite(appCtx, true);
                    next = true;
                } else if ("0".equals(lp) || "false".equalsIgnoreCase(lp)) {
                    PerfMode.setLite(appCtx, false);
                    next = false;
                } else {
                    next = PerfMode.toggle(appCtx);
                }
                Activity act = activeRef.get();
                if (act instanceof MainActivity) {
                    ((MainActivity) act).refreshPerfModeFromRemote();
                } else if (act != null) {
                    act.runOnUiThread(() -> {
                        View decor = act.getWindow() != null ? act.getWindow().getDecorView() : null;
                        if (decor != null) LiquidGlassWidgetLayout.refreshTree(decor);
                    });
                }
                String lbl = PerfMode.label(appCtx);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", true).put("perfLite", next).put("perfLabel", lbl)
                                .put("msg", "Mode Performa: " + lbl).toString());
            } else if ("/api/auto_trim_toggle".equals(path)) {
                boolean next = MemoryTrimPolicy.toggleAutoTrim(appCtx);
                String lbl = MemoryTrimPolicy.label(appCtx);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", true).put("autoTrimRam", next).put("autoTrimLabel", lbl)
                                .put("msg", "Trim RAM Otomatis: " + lbl).toString());
            } else if ("/api/motion_toggle".equals(path)) {
                boolean next = MotionFX.toggle(appCtx);
                String lbl = MotionFX.label(appCtx);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", true).put("motionAnim", next).put("motionLabel", lbl)
                                .put("msg", "Animasi Transisi: " + lbl).toString());
            } else if ("/api/livescore_test".equals(path)) {
                LiveScoreService.showTestPreview(appCtx);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        "{\"ok\":true,\"msg\":\"Preview Live Score tampil di TV!\"}");
            } else if ("/api/prayer_test".equals(path)) {
                boolean ok = RemoteDialogHostActivity.previewPrayerPopupStatic(appCtx);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", ok)
                                .put("msg", ok ? "Preview Popup Sholat tampil di TV!" : "Aplikasi Jadwal Sholat belum terpasang")
                                .toString());
            } else if ("/api/launcher_lang".equals(path)) {
                String lang = params.get("lang");
                String safe = "";
                if (lang != null) {
                    String t = lang.trim();
                    for (String[] row : LauncherLocale.CHOICES) {
                        if (row[0].equalsIgnoreCase(t)) { safe = row[0]; break; }
                    }
                }
                LauncherLocale.setOverride(appCtx, safe);
                recreateMainActivity();
                String lbl = LauncherLocale.summaryLabel(appCtx);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", true).put("lang", safe).put("label", lbl)
                                .put("msg", "Bahasa launcher: " + lbl).toString());
            } else if ("/api/start_on_boot".equals(path)) {
                android.content.SharedPreferences sp = appCtx.getSharedPreferences(Config.SETTINGS_NAME, Context.MODE_PRIVATE);
                Config cfg = Config.load(appCtx);
                if ("1".equals(params.get("reset"))) {
                    sp.edit().remove(OpenOnStart.KEY).apply();
                } else {
                    String pkg = params.get("pkg");
                    String clean = pkg == null ? "" : pkg.trim();
                    if (clean.isEmpty()) {
                        sp.edit().putString(OpenOnStart.KEY, "").apply();
                    } else {
                        OpenOnStart.skipThisBoot(appCtx);
                        sp.edit().putString(OpenOnStart.KEY, clean).apply();
                    }
                }
                String eff = OpenOnStart.effective(appCtx, cfg.bootToLiveTv, cfg.liveTvPackage);
                String lbl = appLabelFor(eff);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", true).put("pkg", eff).put("label", lbl)
                                .put("override", OpenOnStart.hasOverride(appCtx))
                                .put("msg", "Start on Boot: " + lbl).toString());
            } else if ("/api/widget_slides".equals(path)) {
                if (params.containsKey("movie")) {
                    try { PopupDurations.setSlideMovieSec(appCtx, Integer.parseInt(params.get("movie").trim())); }
                    catch (Throwable ignored) {}
                }
                if (params.containsKey("monitor")) {
                    try { PopupDurations.setSlideMonitorSec(appCtx, Integer.parseInt(params.get("monitor").trim())); }
                    catch (Throwable ignored) {}
                }
                if (params.containsKey("prayer")) {
                    try {
                        int sp = Integer.parseInt(params.get("prayer").trim());
                        sp = sp <= 0 ? 0 : Math.max(3, Math.min(120, sp));
                        PrayerHome.setSlideDurations(appCtx, sp, Math.max(3, sp));
                    } catch (Throwable ignored) {}
                }
                Activity act = activeRef.get();
                if (act instanceof MainActivity && !act.isFinishing()) {
                    ((MainActivity) act).refreshWidgetSlidesFromRemote();
                }
                int sm = PopupDurations.slideMovieSec(appCtx);
                int sMon = PopupDurations.slideMonitorSec(appCtx);
                int sPray = PrayerHome.getSlideScheduleSec(appCtx);
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", true)
                                .put("slideMovieSec", sm)
                                .put("slideMonitorSec", sMon)
                                .put("slidePrayerSec", sPray)
                                .put("msg", "Slide Widget diperbarui (Film " + (sm <= 0 ? "Manual" : sm + "d")
                                        + " · Monitor " + (sMon <= 0 ? "Manual" : sMon + "d")
                                        + " · Sholat " + (sPray <= 0 ? "Manual" : sPray + "d") + ")")
                                .toString());
            } else if ("/api/app_uninstall".equals(path)) {
                String pkg = params.get("pkg");
                Intent del = (pkg == null || pkg.trim().isEmpty()) ? null : SystemSettings.uninstallApp(appCtx, pkg.trim());
                if (del == null) {
                    sendResponse(out, 200, "application/json; charset=utf-8",
                            "{\"ok\":false,\"msg\":\"Aplikasi sistem tidak dapat di-uninstall\"}");
                } else {
                    boolean updSys = SystemSettings.isUpdatedSystemApp(appCtx, pkg.trim());
                    del.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    boolean ok = false;
                    try { appCtx.startActivity(del); ok = true; } catch (Throwable ignored) {}
                    sendResponse(out, 200, "application/json; charset=utf-8",
                            new JSONObject().put("ok", ok)
                                    .put("msg", ok
                                            ? (updSys ? "Konfirmasi hapus pembaruan dibuka di TV"
                                                    : "Konfirmasi uninstall dibuka di TV")
                                            : "Gagal membuka dialog uninstall di TV").toString());
                }
            } else if ("/api/app_info".equals(path)) {
                String pkg = params.get("pkg");
                Intent info = (pkg == null || pkg.trim().isEmpty()) ? null : SystemSettings.appInfo(appCtx, pkg.trim());
                boolean ok = false;
                if (info != null) {
                    info.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    try { appCtx.startActivity(info); ok = true; } catch (Throwable ignored) {}
                }
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", ok)
                                .put("msg", ok ? "Membuka Info Aplikasi di TV" : "Info aplikasi tidak tersedia").toString());
            } else if ("/api/reminder_pre_min".equals(path)) {
                int m = PopupDurations.preReminderMin(appCtx);
                if (params.containsKey("min")) {
                    try {
                        m = Math.max(0, Math.min(120, Integer.parseInt(params.get("min").trim())));
                        PopupDurations.setPreReminderMin(appCtx, m);
                    } catch (Throwable ignored) {}
                }
                sendResponse(out, 200, "application/json; charset=utf-8",
                        new JSONObject().put("ok", true)
                                .put("preReminderMin", m)
                                .put("msg", m <= 0 ? "Pre-Alert Pengingat: Off (Tepat Waktu)"
                                        : "Pre-Alert Pengingat: " + m + " menit sebelum acara")
                                .toString());
            } else {
                sendResponse(out, 404, "text/plain; charset=utf-8", "Not Found");
            }
    }

    private String handleFileUpload(InputStream in, long contentLen, String rawName, boolean keepApk) {
        try {
            if (contentLen <= 0) return "{\"ok\":false,\"msg\":\"File kosong\"}";
            String safeName = sanitiseFileName(rawName);
            boolean isApk = safeName.toLowerCase(Locale.ROOT).endsWith(".apk");
            File dir = uploadDir(appCtx);

            if (isApk && !keepApk) {
                // Direct install without keeping APK file on STB storage
                String tmpApkName = ".tmp_apk_" + System.currentTimeMillis() + ".apk";
                File dest = new File(dir, tmpApkName);
                File part = new File(dir, tmpApkName + ".part");
                long written = streamToFile(in, contentLen, part);
                if (written <= 0) {
                    //noinspection ResultOfMethodCallIgnored
                    part.delete();
                    return "{\"ok\":false,\"msg\":\"Transfer terputus\"}";
                }
                //noinspection ResultOfMethodCallIgnored
                part.renameTo(dest);
                String sz = formatSize(written);
                LiveScoreService.showCustomBanner(appCtx, "Instal APK Tanpa Simpan",
                        safeName + " (" + sz + ") · menginstal & otomatis hapus file...", 8);
                installApkWithoutKeeping(dest, safeName, sz);
                return new JSONObject()
                        .put("ok", true)
                        .put("name", safeName)
                        .put("size", sz)
                        .put("isApk", true)
                        .put("keep", false)
                        .put("msg", "APK diterima (" + sz + ") — instal langsung tanpa simpan file di STB")
                        .toString();
            }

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
            if (isApk) {
                LiveScoreService.showCustomBanner(appCtx, "APK Disimpan & Dipasang",
                        safeName + " (" + sz + ") · tersimpan di " + loc, 8);
                MAIN.postDelayed(() -> openUploadedFile(safeName), 350L);
            } else {
                LiveScoreService.showCustomBanner(appCtx, "File Diterima dari HP",
                        safeName + " (" + sz + ") · tersimpan di " + loc, 10);
            }
            return new JSONObject()
                    .put("ok", true)
                    .put("name", safeName)
                    .put("size", sz)
                    .put("isApk", isApk)
                    .put("keep", true)
                    .put("path", dest.getAbsolutePath())
                    .put("msg", isApk
                            ? "APK tersimpan (" + sz + ") — membuka pemasang di TV..."
                            : "Terkirim ke TV: " + safeName + " (" + sz + ")")
                    .toString();
        } catch (Throwable e) {
            return "{\"ok\":false,\"msg\":\"Gagal simpan file di TV\"}";
        }
    }

    private void installApkWithoutKeeping(File tempApk, String displayName, String sz) {
        new Thread(() -> {
            // 1. Try silent root stream-install (`su -c "pm install -r -d -S <len>"`) so zero leftover file stays!
            boolean rootOk = false;
            Process proc = null;
            try {
                long len = tempApk.length();
                if (len > 0) {
                    proc = new ProcessBuilder("su", "-c", "pm install -r -d -S " + len)
                            .redirectErrorStream(true)
                            .start();
                    try (FileInputStream fis = new FileInputStream(tempApk);
                         OutputStream pos = proc.getOutputStream()) {
                        byte[] buf = new byte[32768];
                        int r;
                        while ((r = fis.read(buf)) > 0) pos.write(buf, 0, r);
                        pos.flush();
                    }
                    StringBuilder outTxt = new StringBuilder();
                    try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                        String ln;
                        while ((ln = br.readLine()) != null) outTxt.append(ln).append('\n');
                    }
                    boolean fin = proc.waitFor(45_000L, java.util.concurrent.TimeUnit.MILLISECONDS);
                    if (fin && proc.exitValue() == 0 && outTxt.toString().contains("Success")) {
                        rootOk = true;
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (proc != null) {
                    try { proc.destroy(); } catch (Throwable ignored) {}
                }
            }

            if (rootOk) {
                //noinspection ResultOfMethodCallIgnored
                tempApk.delete();
                MAIN.post(() -> LiveScoreService.showCustomBanner(appCtx, "APK Terinstal (Root)",
                        displayName + " (" + sz + ") · file APK otomatis dihapus", 8));
                return;
            }

            // 2. Fallback for non-root TV (or Magisk denied): open Package Installer & auto-delete temp APK after install
            MAIN.post(() -> {
                try {
                    final android.content.BroadcastReceiver[] recHolder = new android.content.BroadcastReceiver[1];
                    final Runnable cleanup = () -> {
                        try {
                            if (recHolder[0] != null) {
                                appCtx.unregisterReceiver(recHolder[0]);
                                recHolder[0] = null;
                            }
                        } catch (Throwable ignored) {}
                        try {
                            if (tempApk.exists()) {
                                //noinspection ResultOfMethodCallIgnored
                                tempApk.delete();
                            }
                        } catch (Throwable ignored) {}
                    };
                    recHolder[0] = new android.content.BroadcastReceiver() {
                        @Override
                        public void onReceive(Context c, Intent intent) {
                            MAIN.postDelayed(cleanup, 2000L);
                        }
                    };
                    android.content.IntentFilter f = new android.content.IntentFilter();
                    f.addAction(Intent.ACTION_PACKAGE_ADDED);
                    f.addAction(Intent.ACTION_PACKAGE_REPLACED);
                    f.addDataScheme("package");
                    appCtx.registerReceiver(recHolder[0], f);
                    // Safety max timeout (3 min) so temp APK never lingers if user cancels installer
                    MAIN.postDelayed(cleanup, 180_000L);

                    Uri uri = LocalFileProvider.uriFor(tempApk);
                    Intent i = new Intent(Intent.ACTION_VIEW);
                    i.setDataAndType(uri, "application/vnd.android.package-archive");
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    appCtx.startActivity(i);
                } catch (Throwable ignored) {
                    //noinspection ResultOfMethodCallIgnored
                    tempApk.delete();
                }
            });
        }, "tvhome-direct-apk-install").start();
    }

    private String handleWallpaperUpload(InputStream in, long contentLen, String rawName) {
        try {
            if (contentLen <= 0 || contentLen > 40L * 1024 * 1024) {
                return "{\"ok\":false,\"msg\":\"Ukuran media tidak valid (maks 40 MB)\"}";
            }
            String ext = ".jpg";
            if (rawName != null && !rawName.trim().isEmpty()) {
                String low = rawName.trim().toLowerCase(Locale.ROOT);
                for (String cand : new String[]{".mp4", ".webm", ".mkv", ".m4v", ".gif", ".png", ".webp", ".jpeg", ".jpg"}) {
                    if (low.endsWith(cand)) { ext = cand; break; }
                }
            }
            File dir = appCtx.getFilesDir();
            File tmp = new File(dir, "custom_wallpaper.tmp");
            long written = streamToFile(in, contentLen, tmp);
            if (written < 200) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                return "{\"ok\":false,\"msg\":\"Gagal menerima file wallpaper\"}";
            }
            AutoWallpaperManager.deleteUploadedMedia(appCtx);
            File dest = new File(dir, "custom_wallpaper" + ext);
            //noinspection ResultOfMethodCallIgnored
            tmp.renameTo(dest);
            AutoWallpaperManager.markUploadedManual(appCtx);
            notifyWallpaperChanged();
            String kind = AutoWallpaperManager.kindOfName(ext).toUpperCase(Locale.ROOT);
            LiveScoreService.showCustomBanner(appCtx, "Wallpaper TV Diperbarui",
                    kind + " dari HP (" + formatSize(written) + ") langsung terpasang di beranda", 8);
            return new JSONObject()
                    .put("ok", true)
                    .put("kind", kind)
                    .put("msg", "Wallpaper " + kind + " langsung terpasang di layar TV!")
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

    private void recreateMainActivity() {
        Activity act = activeRef.get();
        if (act instanceof MainActivity) {
            MAIN.post(() -> {
                try { act.recreate(); } catch (Throwable ignored) {}
            });
        }
    }

    private String appLabelFor(String pkg) {
        if (pkg == null || pkg.isEmpty()) return "Mati (Tetap di Beranda)";
        try {
            PackageManager pm = appCtx.getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Throwable ignored) {
            return pkg;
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

    private JSONObject handleRemoteKeyJson(String codeStr) {
        JSONObject out = new JSONObject();
        try {
            if (codeStr == null) {
                return out.put("ok", false).put("mode", "none").put("msg", "Tombol tidak dikenali");
            }
            String c = codeStr.trim().toUpperCase(Locale.ROOT);
            if ("HOME".equals(c)) {
                if (AtvRemoteV2.sendKey(KeyEvent.KEYCODE_HOME)) {
                    return out.put("ok", true).put("mode", "v2").put("msg", "Home");
                }
                boolean ok = HomeKeyService.performHome();
                if (!ok && isRootInputAvailable()) {
                    keyExec.execute(() -> runInputRootCmdSync("input keyevent " + KeyEvent.KEYCODE_HOME));
                    ok = true;
                }
                if (!ok) ok = launchTarget("_home");
                return out.put("ok", ok).put("mode", "global").put("msg", ok ? "Home" : "Gagal membuka Home");
            }
            if ("BACK".equals(c)) {
                if (AtvRemoteV2.sendKey(KeyEvent.KEYCODE_BACK)) {
                    return out.put("ok", true).put("mode", "v2").put("msg", "OK");
                }
                Activity act = activeRef.get();
                if (isActFocusable(act)) {
                    injectToActivity(act, KeyEvent.KEYCODE_BACK);
                    return out.put("ok", true).put("mode", "direct").put("msg", "OK");
                }
                if (isRootInputAvailable()) {
                    keyExec.execute(() -> runInputRootCmdSync("input keyevent " + KeyEvent.KEYCODE_BACK));
                    return out.put("ok", true).put("mode", "root").put("msg", "OK");
                }
                if (HomeKeyService.performBack()) {
                    return out.put("ok", true).put("mode", "global").put("msg", "OK");
                }
                return out.put("ok", false).put("mode", "none").put("msg", "Aktifkan layanan aksesibilitas untuk Back global");
            }
            if ("RECENTS".equals(c)) {
                if (AtvRemoteV2.sendKey(KeyEvent.KEYCODE_APP_SWITCH)) {
                    return out.put("ok", true).put("mode", "v2").put("msg", "Aplikasi Terbaru");
                }
                boolean ok = HomeKeyService.performRecents();
                return out.put("ok", ok).put("mode", "global").put("msg", ok ? "Aplikasi Terbaru" : "Aktifkan aksesibilitas TV");
            }
            if ("POWER".equals(c)) {
                if (AtvRemoteV2.sendKey(KeyEvent.KEYCODE_POWER)) {
                    return out.put("ok", true).put("mode", "v2").put("msg", "Daya TV");
                }
                if (HomeKeyService.canOpenPowerMenu()) {
                    HomeKeyService.openPowerMenu();
                    return out.put("ok", true).put("mode", "global").put("msg", "Menu Daya TV");
                }
                launchTarget("_screensaver");
                return out.put("ok", true).put("mode", "global").put("msg", "Screensaver");
            }
            if ("SETTINGS".equals(c)) {
                launchTarget("_settings");
                return out.put("ok", true).put("mode", "global").put("msg", "Setelan TV");
            }
            if ("CC".equals(c)) {
                Activity act = activeRef.get();
                if (act instanceof MainActivity && !act.isFinishing()) {
                    ((MainActivity) act).openControlCenterFromRemote();
                    return out.put("ok", true).put("mode", "direct").put("msg", "Control Center");
                }
                boolean ok = RemoteDialogHostActivity.launch(appCtx, RemoteDialogHostActivity.MODE_CONTROL_CENTER);
                return out.put("ok", ok).put("mode", "floating")
                        .put("msg", ok ? "Control Center" : "Gagal membuka Control Center");
            }
            if ("LAUNCHER_MENU".equals(c)) {
                Activity act = activeRef.get();
                if (act instanceof MainActivity && !act.isFinishing()) {
                    ((MainActivity) act).openLauncherMenuFromRemote();
                    return out.put("ok", true).put("mode", "direct").put("msg", "Menu Home");
                }
                boolean ok = RemoteDialogHostActivity.launch(appCtx, RemoteDialogHostActivity.MODE_LAUNCHER_MENU);
                return out.put("ok", ok).put("mode", "floating")
                        .put("msg", ok ? "Menu Home" : "Gagal membuka Menu Home");
            }
            if ("APP_LIBRARY".equals(c)) {
                Activity act = activeRef.get();
                if (act instanceof MainActivity && !act.isFinishing()) {
                    ((MainActivity) act).openAppLibraryFromRemote();
                    return out.put("ok", true).put("mode", "direct").put("msg", "Pustaka Aplikasi");
                }
                boolean ok = RemoteDialogHostActivity.launch(appCtx, RemoteDialogHostActivity.MODE_APP_LIBRARY);
                return out.put("ok", ok).put("mode", "floating")
                        .put("msg", ok ? "Pustaka Aplikasi" : "Gagal membuka Pustaka Aplikasi");
            }
            if ("QR_DIALOG".equals(c)) {
                Activity act = activeRef.get();
                if (act instanceof MainActivity && !act.isFinishing()) {
                    ((MainActivity) act).showQrRemoteFromRemote();
                    return out.put("ok", true).put("mode", "direct").put("msg", "QR Remote Web");
                }
                boolean ok = RemoteDialogHostActivity.launch(appCtx, RemoteDialogHostActivity.MODE_QR);
                return out.put("ok", ok).put("mode", "floating")
                        .put("msg", ok ? "QR Remote Web" : "Gagal membuka QR Remote");
            }
            if ("SPEED_TEST".equals(c)) {
                Activity act = activeRef.get();
                if (act instanceof MainActivity && !act.isFinishing()) {
                    ((MainActivity) act).showSpeedTestFromRemote();
                    return out.put("ok", true).put("mode", "direct").put("msg", "Menjalankan Speed Test TV...");
                }
                boolean ok = RemoteDialogHostActivity.launch(appCtx, RemoteDialogHostActivity.MODE_SPEED_TEST);
                return out.put("ok", ok).put("mode", "floating")
                        .put("msg", ok ? "Menjalankan Speed Test TV..." : "Gagal membuka Speed Test");
            }
            if ("POPUP_DURATIONS".equals(c)) {
                Activity act = activeRef.get();
                if (act instanceof MainActivity && !act.isFinishing()) {
                    ((MainActivity) act).openPopupDurationsFromRemote();
                    return out.put("ok", true).put("mode", "direct").put("msg", "Membuka Popup & Slide di TV...");
                }
                boolean ok = RemoteDialogHostActivity.launch(appCtx, RemoteDialogHostActivity.MODE_POPUP_DURATIONS);
                return out.put("ok", ok).put("mode", "floating")
                        .put("msg", ok ? "Membuka Popup & Slide di TV..." : "Gagal membuka Popup & Slide");
            }
            if ("CHANNEL_SOURCES".equals(c)) {
                boolean ok = RemoteDialogHostActivity.launch(appCtx, RemoteDialogHostActivity.MODE_CHANNEL_SOURCES);
                return out.put("ok", ok).put("mode", "floating")
                        .put("msg", ok ? "Sumber Saluran TV" : "Gagal membuka Saluran TV");
            }
            if ("LIVESCORE_FILTER".equals(c)) {
                boolean ok = RemoteDialogHostActivity.launch(appCtx, RemoteDialogHostActivity.MODE_LIVESCORE_FILTER);
                return out.put("ok", ok).put("mode", "floating")
                        .put("msg", ok ? "Filter Popup Bola" : "Gagal membuka Filter Bola");
            }
            if ("LOCATION_DIALOG".equals(c)) {
                boolean ok = RemoteDialogHostActivity.launch(appCtx, RemoteDialogHostActivity.MODE_LOCATION);
                return out.put("ok", ok).put("mode", "floating")
                        .put("msg", ok ? "Lokasi TV" : "Gagal membuka Lokasi TV");
            }

            int keyCode = mapKeyCode(c);
            if (keyCode == KeyEvent.KEYCODE_UNKNOWN) {
                return out.put("ok", false).put("mode", "none").put("msg", "Tombol tidak dikenal");
            }

            // 1. Official Android TV Remote v2 (port 6466) when paired -> works in 100% of apps!
            if (AtvRemoteV2.sendKey(keyCode)) {
                return out.put("ok", true).put("mode", "v2").put("msg", "OK");
            }

            // 2. Direct KeyEvent only when our launcher Activity genuinely owns window focus
            //    (dialogs & third-party apps fall through to Root Input / Accessibility below).
            Activity act = activeRef.get();
            if (isActFocusable(act)) {
                injectToActivity(act, keyCode);
                return out.put("ok", true).put("mode", "direct").put("msg", "OK");
            }

            // 3. Instant persistent Root Input Shell (works in 100% of 3rd-party apps even when AtvRemote v4.6 blocks loopback!)
            if (isRootInputAvailable()) {
                final int fkc = keyCode;
                keyExec.execute(() -> runInputRootCmdSync("input keyevent " + fkc));
                return out.put("ok", true).put("mode", "root").put("msg", "OK");
            }

            // 4. Global Accessibility navigation fallback (non-rooted devices)
            String res = HomeKeyService.performRemoteAction(c);
            if ("OK".equals(res)) {
                return out.put("ok", true).put("mode", "a11y").put("msg", "OK");
            }
            if ("GESTURE".equals(res)) {
                return out.put("ok", true).put("mode", "a11y_gesture").put("msg", "OK");
            }
            if ("NO_SERVICE".equals(res)) {
                return out.put("ok", false).put("mode", "none")
                        .put("msg", "Aktifkan layanan aksesibilitas CleanYourTV di Setelan TV");
            }
            String hint = res.startsWith("HINT:") ? res.substring(5) : "Gunakan tab Mouse untuk aplikasi ini";
            return out.put("ok", false).put("mode", "a11y_hint").put("msg", hint);
        } catch (Throwable t) {
            try { return out.put("ok", false).put("mode", "err").put("msg", "Gagal mengirim tombol"); }
            catch (Throwable ignored) { return out; }
        }
    }

    private static boolean isActFocusable(Activity act) {
        if (act == null || act.isFinishing()) return false;
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.JELLY_BEAN_MR1 && act.isDestroyed()) {
            return false;
        }
        return act.hasWindowFocus();
    }

    private void injectToActivity(Activity act, int keyCode) {
        keyExec.execute(() -> MAIN.post(() -> {
            try {
                if (!isActFocusable(act)) {
                    HomeKeyService.performRemoteAction(reverseKeyName(keyCode));
                    return;
                }
                long now = SystemClock.uptimeMillis();
                int src = (keyCode >= KeyEvent.KEYCODE_DPAD_UP && keyCode <= KeyEvent.KEYCODE_DPAD_CENTER)
                        ? InputDevice.SOURCE_DPAD : InputDevice.SOURCE_KEYBOARD;
                KeyEvent down = new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, 0,
                        android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, src);
                KeyEvent up = new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, 0,
                        android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, src);
                boolean handled = act.dispatchKeyEvent(down);
                act.dispatchKeyEvent(up);

                // act.dispatchKeyEvent() bypasses ViewRootImpl.ViewPostImeInputStage.processKeyEvent(),
                // which is what normally runs FocusFinder when an onKeyListener returns false (such as
                // mid-row LEFT/RIGHT across Apps Dock & Channels rows!). Perform default focus movement:
                int focusDir = dpadToFocusDir(keyCode);
                if (!handled && focusDir != 0) {
                    View focused = act.getCurrentFocus();
                    if (focused != null) {
                        View next = focused.focusSearch(focusDir);
                        if (next != null && next != focused) {
                            next.requestFocus();
                        }
                    } else if (act.getWindow() != null && act.getWindow().getDecorView() instanceof ViewGroup) {
                        View next = FocusFinder.getInstance().findNextFocus(
                                (ViewGroup) act.getWindow().getDecorView(), null, focusDir);
                        if (next != null) next.requestFocus();
                    }
                } else if (!handled && keyCode == KeyEvent.KEYCODE_DPAD_CENTER) {
                    View focused = act.getCurrentFocus();
                    if (focused != null && focused.isClickable()) focused.performClick();
                }
            } catch (Throwable t) {
                Log.w(TAG, "injectToActivity err: " + t.getMessage());
            }
        }));
    }

    private static int dpadToFocusDir(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP: return View.FOCUS_UP;
            case KeyEvent.KEYCODE_DPAD_DOWN: return View.FOCUS_DOWN;
            case KeyEvent.KEYCODE_DPAD_LEFT: return View.FOCUS_LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return View.FOCUS_RIGHT;
            default: return 0;
        }
    }

    private String handleAudioUpload(InputStream in, long contentLen, String rawMime, boolean asReminder) {
        try {
            if (contentLen <= 0 || contentLen > 6L * 1024L * 1024L) {
                return "{\"ok\":false,\"msg\":\"Audio kosong atau terlalu besar (maks 6 MB).\"}";
            }
            String mime = (rawMime == null || rawMime.trim().isEmpty()) ? "audio/mp4" : rawMime.trim();
            if (!mime.startsWith("audio/")) mime = "audio/mp4";
            File tmp = new File(appCtx.getCacheDir(), "remote_voice_" + System.currentTimeMillis() + ".bin");
            long left = contentLen;
            byte[] buf = new byte[16384];
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                while (left > 0) {
                    int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                    if (n < 0) break;
                    fos.write(buf, 0, n);
                    left -= n;
                }
            }
            if (tmp.length() < 64) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                return "{\"ok\":false,\"msg\":\"Rekaman suara terlalu pendek.\"}";
            }
            Intent i = new Intent(appCtx, GeminiActivity.class);
            i.putExtra(GeminiActivity.EXTRA_AUDIO_PATH, tmp.getAbsolutePath());
            i.putExtra(GeminiActivity.EXTRA_AUDIO_MIME, mime);
            i.putExtra(GeminiActivity.EXTRA_AUDIO_REMINDER, asReminder);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            appCtx.startActivity(i);
            return new JSONObject().put("ok", true)
                    .put("msg", asReminder ? "Audio pengingat dikirim ke TV..." : "Pesan suara dikirim ke Gemini AI di TV...").toString();
        } catch (Throwable t) {
            return "{\"ok\":false,\"msg\":\"Gagal mengirim rekaman suara ke TV.\"}";
        }
    }

    private static String reverseKeyName(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP: return "UP";
            case KeyEvent.KEYCODE_DPAD_DOWN: return "DOWN";
            case KeyEvent.KEYCODE_DPAD_LEFT: return "LEFT";
            case KeyEvent.KEYCODE_DPAD_RIGHT: return "RIGHT";
            case KeyEvent.KEYCODE_DPAD_CENTER: return "OK";
            case KeyEvent.KEYCODE_BACK: return "BACK";
            case KeyEvent.KEYCODE_MENU: return "MENU";
            case KeyEvent.KEYCODE_CHANNEL_UP: return "CH_UP";
            case KeyEvent.KEYCODE_CHANNEL_DOWN: return "CH_DOWN";
            case KeyEvent.KEYCODE_DEL: return "DEL";
            default: return "";
        }
    }

    private boolean launchGeminiWithPrompt(String prompt) {
        try {
            Intent i = new Intent(appCtx, GeminiActivity.class);
            i.putExtra(GeminiActivity.EXTRA_PROMPT, prompt);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            appCtx.startActivity(i);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "launchGeminiWithPrompt err: " + t.getMessage());
            return false;
        }
    }

    private boolean launchGoogleAssistant(String query, String lang) {
        try {
            String q = query == null ? "" : query.trim();
            if (!q.isEmpty()) {
                Activity act = activeRef.get();
                if (act instanceof MainActivity && !act.isFinishing()) {
                    ((MainActivity) act).runAssistantQueryFromRemote(q);
                    return true;
                }
                Intent home = new Intent(appCtx, MainActivity.class);
                home.putExtra(MainActivity.EXTRA_ASSIST_QUERY, q);
                home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                appCtx.startActivity(home);
                return true;
            }
            if (AtvRemoteV2.sendKey(KeyEvent.KEYCODE_VOICE_ASSIST)) {
                return true;
            }
            Activity act = activeRef.get();
            if (act instanceof MainActivity && !act.isFinishing()) {
                ((MainActivity) act).triggerAssistantVoiceFromRemote(lang);
                return true;
            }
            Intent voiceFallback = new Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                            android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Asisten Google TV")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (lang != null && !lang.isEmpty() && !"auto".equals(lang)) {
                voiceFallback.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, lang);
                voiceFallback.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang);
            } else {
                voiceFallback.putExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES", new String[]{"id-ID", "en-US"});
            }
            Intent[] tries = {
                    new Intent("android.speech.action.VOICE_SEARCH_HANDS_FREE")
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    new Intent().setClassName(
                            "com.google.android.katniss",
                            "com.google.android.apps.tvsearch.voice.voiceinput.VoiceInputActivity")
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    new Intent(Intent.ACTION_ASSIST)
                            .setPackage("com.google.android.katniss")
                            .putExtra("android.intent.extra.ASSIST_INPUT_HINT_KEYBOARD", false)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    voiceFallback
            };
            for (Intent ti : tries) {
                try {
                    if (ti.resolveActivity(appCtx.getPackageManager()) != null) {
                        appCtx.startActivity(ti);
                        return true;
                    }
                } catch (Throwable ignored) {}
            }
            return false;
        } catch (Throwable t) {
            Log.w(TAG, "launchGoogleAssistant err: " + t.getMessage());
            return false;
        }
    }

    private boolean launchWithMode(String target, boolean autoVoice) {
        return launchWithMode(target, autoVoice, "auto");
    }

    private boolean launchWithMode(String target, boolean autoVoice, String lang) {
        try {
            Intent i;
            if ("reminder".equals(target)) {
                i = new Intent(appCtx, ShowReminderActivity.class);
                i.putExtra(autoVoice ? ShowReminderActivity.EXTRA_AUTO_VOICE : ShowReminderActivity.EXTRA_FOCUS_INPUT, true);
                if (lang != null && !lang.isEmpty()) i.putExtra(ShowReminderActivity.EXTRA_VOICE_LANG, lang);
            } else {
                i = new Intent(appCtx, GeminiActivity.class);
                i.putExtra(autoVoice ? GeminiActivity.EXTRA_AUTO_VOICE : GeminiActivity.EXTRA_FOCUS_INPUT, true);
                if (lang != null && !lang.isEmpty()) i.putExtra(GeminiActivity.EXTRA_VOICE_LANG, lang);
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            appCtx.startActivity(i);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "launchWithMode err: " + t.getMessage());
            return false;
        }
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

    private JSONObject dispatchMediaKey(String cmd) {
        JSONObject res = new JSONObject();
        try {
            if (cmd == null || cmd.isEmpty()) {
                return res.put("ok", false).put("msg", "Perintah media kosong");
            }
            if ("open_hub".equals(cmd)) {
                boolean ok = launchTarget("_lyrics");
                return res.put("ok", ok).put("msg", ok ? "Membuka Now Playing Hub..." : "Gagal membuka Now Playing Hub");
            }
            if ("close_hub".equals(cmd)) {
                boolean ok = LyricsActivity.handleRemoteCommand("close_hub");
                return res.put("ok", ok).put("msg", ok ? "Now Playing Hub ditutup" : "Now Playing Hub sudah tertutup");
            }
            if ("toggle_mv".equals(cmd)) {
                if (LyricsActivity.isHubOpen()) {
                    LyricsActivity.handleRemoteCommand("toggle_mv");
                    return res.put("ok", true).put("msg", "Mode MV / Lirik diganti");
                }
                return res.put("ok", false).put("msg", "Buka Now Playing Hub dulu untuk mode MV");
            }
            if (LyricsActivity.isHubOpen() && ("playpause".equals(cmd) || "prev".equals(cmd)
                    || "next".equals(cmd) || "rew".equals(cmd) || "ff".equals(cmd))) {
                LyricsActivity.handleRemoteCommand(cmd);
                return res.put("ok", true).put("msg", "Kontrol musik dikirim");
            }
            // Direct MediaController transport controls if an active MediaSession exists
            android.media.session.MediaController mc = findActiveMediaController();
            if (mc != null) {
                android.media.session.MediaController.TransportControls tc = mc.getTransportControls();
                if ("playpause".equals(cmd)) {
                    android.media.session.PlaybackState ps = mc.getPlaybackState();
                    if (ps != null && ps.getState() == android.media.session.PlaybackState.STATE_PLAYING) tc.pause();
                    else tc.play();
                    return res.put("ok", true).put("msg", "Putar / Jeda dikirim");
                } else if ("next".equals(cmd)) {
                    tc.skipToNext();
                    return res.put("ok", true).put("msg", "Lagu berikutnya");
                } else if ("prev".equals(cmd)) {
                    tc.skipToPrevious();
                    return res.put("ok", true).put("msg", "Lagu sebelumnya");
                } else if ("rew".equals(cmd) || "ff".equals(cmd)) {
                    android.media.session.PlaybackState ps = mc.getPlaybackState();
                    if (ps != null) {
                        long pos = Math.max(0L, ps.getPosition() + ("ff".equals(cmd) ? 10_000L : -10_000L));
                        tc.seekTo(pos);
                        return res.put("ok", true).put("msg", "ff".equals(cmd) ? "+10 detik" : "-10 detik");
                    }
                }
            }
            int code;
            if ("playpause".equals(cmd)) code = KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE;
            else if ("next".equals(cmd)) code = KeyEvent.KEYCODE_MEDIA_NEXT;
            else if ("prev".equals(cmd)) code = KeyEvent.KEYCODE_MEDIA_PREVIOUS;
            else if ("rew".equals(cmd)) code = KeyEvent.KEYCODE_MEDIA_REWIND;
            else if ("ff".equals(cmd)) code = KeyEvent.KEYCODE_MEDIA_FAST_FORWARD;
            else return res.put("ok", false).put("msg", "Perintah tidak dikenal");
            if (!AtvRemoteV2.sendKey(code)) {
                AudioManager am = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
                if (am != null) {
                    long now = SystemClock.uptimeMillis();
                    am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0));
                    am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0));
                }
            }
            return res.put("ok", true).put("msg", "Media dikirim");
        } catch (Throwable t) {
            try { res.put("ok", false).put("msg", "Gagal mengirim media"); } catch (Throwable ignored) {}
            return res;
        }
    }

    private android.media.session.MediaController findActiveMediaController() {
        try {
            android.media.session.MediaSessionManager msm =
                    (android.media.session.MediaSessionManager) appCtx.getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm == null) return null;
            List<android.media.session.MediaController> list = msm.getActiveSessions(
                    new android.content.ComponentName(appCtx, GuardRevival.class));
            if (list == null || list.isEmpty()) return null;
            android.media.session.MediaController best = null;
            for (android.media.session.MediaController c : list) {
                if (c == null) continue;
                android.media.session.PlaybackState st = c.getPlaybackState();
                int s = st != null ? st.getState() : android.media.session.PlaybackState.STATE_NONE;
                if (s == android.media.session.PlaybackState.STATE_PLAYING
                        || s == android.media.session.PlaybackState.STATE_BUFFERING) {
                    return c;
                }
                if (best == null && s == android.media.session.PlaybackState.STATE_PAUSED) {
                    best = c;
                }
            }
            return best;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void populateNowPlayingStatus(JSONObject o) {
        try {
            boolean hubOpen = LyricsActivity.isHubOpen();
            String title = "";
            String artist = "";
            String source = "";
            boolean playing = false;
            boolean active = hubOpen;
            boolean mvActive = hubOpen && LyricsActivity.isLiveMvActive();

            if (hubOpen) {
                title = LyricsActivity.getLiveTitle();
                artist = LyricsActivity.getLiveArtist();
                source = LyricsActivity.getLiveSource();
                playing = LyricsActivity.isLivePlaying();
            }
            android.media.session.MediaController mc = findActiveMediaController();
            if (mc != null) {
                android.media.session.PlaybackState st = mc.getPlaybackState();
                int s = st != null ? st.getState() : android.media.session.PlaybackState.STATE_NONE;
                boolean isPl = (s == android.media.session.PlaybackState.STATE_PLAYING
                        || s == android.media.session.PlaybackState.STATE_BUFFERING);
                boolean isPa = (s == android.media.session.PlaybackState.STATE_PAUSED);
                if (isPl || isPa) {
                    android.media.MediaMetadata md = mc.getMetadata();
                    String mt = md != null ? md.getString(android.media.MediaMetadata.METADATA_KEY_TITLE) : null;
                    String ma = md != null ? md.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST) : null;
                    if (ma == null || ma.isEmpty()) {
                        ma = md != null ? md.getString(android.media.MediaMetadata.METADATA_KEY_ALBUM_ARTIST) : null;
                    }
                    String pkg = mc.getPackageName();
                    if (title.isEmpty() && mt != null) title = mt.trim();
                    if (artist.isEmpty() && ma != null) artist = ma.trim();
                    if (source.isEmpty() && pkg != null && !pkg.isEmpty()) source = appLabelFor(pkg);
                    playing = playing || isPl;
                    // Mark active for music/media sessions (even when Hub isn't open yet)
                    if (!title.isEmpty() || isPl) active = true;
                }
            }
            if (hubOpen && title.isEmpty()) title = "Now Playing Hub";
            if (source.isEmpty() && active) source = hubOpen ? "Now Playing Hub" : "Media TV";
            o.put("nowPlayingHubOpen", hubOpen);
            o.put("nowPlayingActive", active);
            o.put("npTitle", title);
            o.put("npArtist", artist);
            o.put("npSource", source);
            o.put("npPlaying", playing);
            o.put("npMvActive", mvActive);
        } catch (Throwable ignored) {}
    }

    /** Persistent root shell dedicated to screen capture (isolated from touch/key input!). */
    private boolean runCapRootCmdSync(String cmd) {
        synchronized (capShellLock) {
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    if (capShellProc == null || capShellIn == null || capShellOut == null) {
                        capShellProc = new ProcessBuilder("su").redirectErrorStream(true).start();
                        capShellIn = capShellProc.getOutputStream();
                        capShellOut = new BufferedReader(new InputStreamReader(capShellProc.getInputStream(), StandardCharsets.UTF_8));
                    }
                    String marker = "__CYTV_CAP_" + SystemClock.uptimeMillis() + "__";
                    capShellIn.write((cmd + "; echo " + marker + "\n").getBytes(StandardCharsets.UTF_8));
                    capShellIn.flush();
                    long deadline = SystemClock.uptimeMillis() + 4500L;
                    while (SystemClock.uptimeMillis() < deadline) {
                        String line = capShellOut.readLine();
                        if (line == null) throw new IOException("su cap EOF");
                        if (line.contains(marker)) return true;
                    }
                    return true;
                } catch (Throwable t) {
                    closeCapShellLocked();
                }
            }
            return false;
        }
    }

    private void closeCapShellLocked() {
        try { if (capShellIn != null) capShellIn.close(); } catch (Throwable ignored) {}
        try { if (capShellOut != null) capShellOut.close(); } catch (Throwable ignored) {}
        try { if (capShellProc != null) capShellProc.destroy(); } catch (Throwable ignored) {}
        capShellIn = null; capShellOut = null; capShellProc = null;
    }

    private boolean isRootInputAvailable() {
        Boolean cached = rootInputCached;
        if (cached != null) return cached;
        boolean ok = runInputRootCmdSync("id");
        rootInputCached = ok;
        return ok;
    }

    /** Dedicated instant root shell for touch/swipe/gamepad input — NEVER blocked by screencap! */
    private boolean runInputRootCmdSync(String cmd) {
        synchronized (inputShellLock) {
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    if (inputShellProc == null || inputShellIn == null || inputShellOut == null) {
                        inputShellProc = new ProcessBuilder("su").redirectErrorStream(true).start();
                        inputShellIn = inputShellProc.getOutputStream();
                        inputShellOut = new BufferedReader(new InputStreamReader(inputShellProc.getInputStream(), StandardCharsets.UTF_8));
                    }
                    String marker = "__CYTV_INP_" + SystemClock.uptimeMillis() + "__";
                    inputShellIn.write((cmd + "; echo " + marker + "\n").getBytes(StandardCharsets.UTF_8));
                    inputShellIn.flush();
                    long deadline = SystemClock.uptimeMillis() + 2500L;
                    while (SystemClock.uptimeMillis() < deadline) {
                        String line = inputShellOut.readLine();
                        if (line == null) throw new IOException("su inp EOF");
                        if (line.contains(marker)) return true;
                    }
                    return true;
                } catch (Throwable t) {
                    closeInputShellLocked();
                }
            }
            return false;
        }
    }

    private void closeInputShellLocked() {
        try { if (inputShellIn != null) inputShellIn.close(); } catch (Throwable ignored) {}
        try { if (inputShellOut != null) inputShellOut.close(); } catch (Throwable ignored) {}
        try { if (inputShellProc != null) inputShellProc.destroy(); } catch (Throwable ignored) {}
        inputShellIn = null; inputShellOut = null; inputShellProc = null;
    }

    private byte[] captureScreencapPngRawOnly() {
        File tmp = new File(appCtx.getCacheDir(), ".cytv_sc.png");
        String path = tmp.getAbsolutePath();
        try {
            if (runCapRootCmdSync("rm -f '" + path + "'; /system/bin/screencap -p '" + path + "' && chmod 644 '" + path + "'")) {
                if (tmp.exists() && tmp.length() > 64) {
                    byte[] data = readFileBytes(tmp, 12 * 1024 * 1024);
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                    if (data != null && data.length > 64 && (data[0] & 0xFF) == 0x89 && data[1] == 'P' && data[2] == 'N' && data[3] == 'G') {
                        return data;
                    }
                }
            }
        } catch (Throwable ignored) {
        } finally {
            //noinspection ResultOfMethodCallIgnored
            if (tmp.exists()) tmp.delete();
        }
        return null;
    }

    /**
     * Ultra-fast raw RGBA framebuffer capture (`/system/bin/screencap` WITHOUT `-p`) that skips
     * slow ~1.6s CPU zlib PNG compression and streams downsampled rows directly into a compact RGB_565 bitmap.
     */
    private Bitmap captureRawScreencapScaled(int targetW) {
        File tmp = new File(appCtx.getCacheDir(), ".cytv_raw");
        String path = tmp.getAbsolutePath();
        try {
            if (!runCapRootCmdSync("rm -f '" + path + "'; /system/bin/screencap '" + path + "' && chmod 644 '" + path + "'")) {
                return null;
            }
            long flen = tmp.length();
            if (flen < 1024) return null;
            try (FileInputStream fis = new FileInputStream(tmp)) {
                byte[] hdr = new byte[12];
                if (readFully(fis, hdr, 12) < 12) return null;
                int w = (hdr[0] & 0xFF) | ((hdr[1] & 0xFF) << 8) | ((hdr[2] & 0xFF) << 16) | ((hdr[3] & 0xFF) << 24);
                int h = (hdr[4] & 0xFF) | ((hdr[5] & 0xFF) << 8) | ((hdr[6] & 0xFF) << 16) | ((hdr[7] & 0xFF) << 24);
                int fmt = (hdr[8] & 0xFF) | ((hdr[9] & 0xFF) << 8) | ((hdr[10] & 0xFF) << 16) | ((hdr[11] & 0xFF) << 24);
                if (w <= 0 || h <= 0 || w > 4096 || h > 4096 || (fmt != 1 && fmt != 2 && fmt != 5)) return null;
                long pixelBytes = (long) w * (long) h * 4L;
                long extraHdr = flen - 12L - pixelBytes;
                if (extraHdr < 0 || extraHdr > 64) return null;
                if (extraHdr > 0) {
                    byte[] skip = new byte[(int) extraHdr];
                    readFully(fis, skip, (int) extraHdr);
                }
                int step = Math.max(1, (int) Math.round(w / (double) Math.max(320, targetW)));
                int outW = Math.max(1, w / step);
                int outH = Math.max(1, h / step);
                int[] pixels = new int[outW * outH];
                int rowBytes = w * 4;
                byte[] rowBuf = new byte[rowBytes];
                int outY = 0;
                for (int y = 0; y < h && outY < outH; y++) {
                    if (y % step != 0) {
                        long rem = rowBytes;
                        while (rem > 0) {
                            long skipped = fis.skip(rem);
                            if (skipped <= 0) {
                                int n = fis.read(rowBuf, 0, (int) Math.min(rem, rowBuf.length));
                                if (n <= 0) break;
                                rem -= n;
                            } else {
                                rem -= skipped;
                            }
                        }
                        continue;
                    }
                    if (readFully(fis, rowBuf, rowBytes) < rowBytes) break;
                    int dstOff = outY * outW;
                    int srcX = 0;
                    for (int ox = 0; ox < outW; ox++, srcX += step) {
                        int p = srcX << 2;
                        int r = rowBuf[p] & 0xFF;
                        int g = rowBuf[p + 1] & 0xFF;
                        int b = rowBuf[p + 2] & 0xFF;
                        pixels[dstOff + ox] = 0xFF000000 | (r << 16) | (g << 8) | b;
                    }
                    outY++;
                }
                Bitmap bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.RGB_565);
                bmp.setPixels(pixels, 0, outW, 0, 0, outW, outH);
                return bmp;
            }
        } catch (Throwable ignored) {
            return null;
        } finally {
            //noinspection ResultOfMethodCallIgnored
            if (tmp.exists()) tmp.delete();
        }
    }

    private static int readFully(InputStream in, byte[] buf, int len) throws IOException {
        int off = 0;
        while (off < len) {
            int n = in.read(buf, off, len - off);
            if (n < 0) break;
            off += n;
        }
        return off;
    }

    private byte[] captureScreencapPng() {
        byte[] raw = captureScreencapPngRawOnly();
        if (raw != null) return raw;
        // Tier 2: Seamless PixelCopy / Window fallback when a background DRM TvView locks SurfaceFlinger
        Bitmap winBmp = captureActiveActivityBitmap(1920);
        if (winBmp != null) {
            try {
                ByteArrayOutputStream bos = new ByteArrayOutputStream(256 * 1024);
                winBmp.compress(Bitmap.CompressFormat.PNG, 95, bos);
                return bos.toByteArray();
            } finally {
                winBmp.recycle();
            }
        }
        return null;
    }

    private static byte[] readFileBytes(File f, int maxBytes) {
        if (f == null || !f.exists() || f.length() <= 0 || f.length() > maxBytes) return null;
        try (FileInputStream fis = new FileInputStream(f);
             ByteArrayOutputStream bos = new ByteArrayOutputStream((int) f.length())) {
            byte[] buf = new byte[32 * 1024];
            int n;
            while ((n = fis.read(buf)) >= 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private Bitmap captureActiveActivityBitmap(int maxW) {
        Activity act = activeRef.get();
        if (act == null || act.isFinishing() || act.isDestroyed()) return null;
        final Bitmap[] out = new Bitmap[1];
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        MAIN.post(() -> {
            try {
                android.view.Window win = act.getWindow();
                View decor = win != null ? win.getDecorView() : null;
                if (decor == null || decor.getWidth() <= 0 || decor.getHeight() <= 0) {
                    latch.countDown();
                    return;
                }
                int vw = decor.getWidth();
                int vh = decor.getHeight();
                float sc = Math.min(1f, maxW / (float) Math.max(1, vw));
                int bw = Math.max(1, Math.round(vw * sc));
                int bh = Math.max(1, Math.round(vh * sc));
                Bitmap bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
                if (android.os.Build.VERSION.SDK_INT >= 26) {
                    try {
                        android.view.PixelCopy.request(win, bmp, copyRes -> {
                            if (copyRes == android.view.PixelCopy.SUCCESS) {
                                out[0] = bmp;
                            } else {
                                bmp.recycle();
                                out[0] = drawViewFallback(decor, bw, bh, sc);
                            }
                            latch.countDown();
                        }, MAIN);
                        return;
                    } catch (Throwable ignored) {
                        bmp.recycle();
                    }
                }
                out[0] = drawViewFallback(decor, bw, bh, sc);
            } catch (Throwable ignored) {
            }
            latch.countDown();
        });
        try { latch.await(800L, java.util.concurrent.TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) {}
        return out[0];
    }

    private static Bitmap drawViewFallback(View decor, int bw, int bh, float sc) {
        try {
            Bitmap b = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(b);
            c.drawColor(0xFF0A0F1A);
            if (sc < 0.999f) c.scale(sc, sc);
            decor.draw(c);
            return b;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private File screenshotDir() {
        try {
            File pub = new File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_PICTURES), "CleanYourTV");
            if (pub.exists() || pub.mkdirs()) return pub;
        } catch (Throwable ignored) {}
        File fb = new File(appCtx.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "CleanYourTV");
        if (!fb.exists()) fb.mkdirs();
        return fb;
    }

    private void handleScreenshot(OutputStream out, String saveMode) throws Exception {
        String mode = (saveMode == null || saveMode.trim().isEmpty()) ? "hp" : saveMode.trim().toLowerCase(Locale.ROOT);
        if (!"hp".equals(mode) && !"both".equals(mode) && !"stb".equals(mode)) mode = "hp";
        byte[] png = captureScreencapPng();
        if (png == null || png.length < 64) {
            sendResponse(out, 200, "application/json; charset=utf-8",
                    "{\"ok\":false,\"msg\":\"Gagal mengambil screenshot TV (layar sedang memutar video terproteksi DRM atau izin root tidak aktif).\"}");
            return;
        }
        String ts = new java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new java.util.Date());
        String fname = "CleanYourTV_" + ts + ".png";
        String savedPath = "";
        boolean savedStb = false;
        if ("stb".equals(mode) || "both".equals(mode)) {
            try {
                File dir = screenshotDir();
                File f = new File(dir, fname);
                try (FileOutputStream fos = new FileOutputStream(f)) {
                    fos.write(png);
                    fos.flush();
                }
                savedPath = f.getAbsolutePath();
                savedStb = true;
                try {
                    android.media.MediaScannerConnection.scanFile(appCtx, new String[]{savedPath}, new String[]{"image/png"}, null);
                } catch (Throwable ignored) {}
            } catch (Throwable t) {
                Log.w(TAG, "Save STB screenshot failed: " + t.getMessage());
            }
        }
        if ("stb".equals(mode)) {
            sendResponse(out, 200, "application/json; charset=utf-8",
                    new JSONObject()
                            .put("ok", savedStb)
                            .put("savedStb", savedStb)
                            .put("file", fname)
                            .put("path", savedPath)
                            .put("msg", savedStb ? ("Screenshot disimpan di STB: Pictures/CleanYourTV/" + fname)
                                    : "Gagal menyimpan screenshot ke penyimpanan STB")
                            .toString());
            return;
        }
        Map<String, String> extra = new LinkedHashMap<>();
        extra.put("Content-Disposition", "attachment; filename=\"" + fname + "\"");
        extra.put("X-Saved-STB", savedStb ? "1" : "0");
        extra.put("X-STB-Path", savedPath);
        extra.put("X-File-Name", fname);
        extra.put("Access-Control-Expose-Headers", "Content-Disposition, X-Saved-STB, X-STB-Path, X-File-Name");
        sendBinaryWithHeaders(out, 200, "image/png", png, "no-store", extra);
    }

    private void handleScreenFrame(OutputStream out, int reqW, int reqQ) throws Exception {
        int targetW = Math.max(360, Math.min(1280, reqW));
        int quality = Math.max(38, Math.min(88, reqQ));
        android.util.DisplayMetrics dm = appCtx.getResources().getDisplayMetrics();
        int tvW = Math.max(dm.widthPixels, dm.heightPixels);
        int tvH = Math.min(dm.widthPixels, dm.heightPixels);
        byte[] jpg;
        synchronized (screenCapLock) {
            long now = SystemClock.uptimeMillis();
            if (lastMirrorJpeg != null && (now - lastMirrorTs) < 40L) {
                jpg = lastMirrorJpeg;
            } else {
                Bitmap bmp = null;
                // Path A (Ultra-Fast ~30ms GPU PixelCopy): When CleanYourTV Launcher / Hub / ControlCenter is foreground!
                if (activeRef.get() != null) {
                    bmp = captureActiveActivityBitmap(targetW);
                }
                // Path B (Fast Raw RGBA screencap ~450-600ms, 3-4x faster than PNG): For ANY 3rd-party TV app!
                if (bmp == null) {
                    bmp = captureRawScreencapScaled(targetW);
                }
                // Path C (PNG fallback): If raw pixel format isn't RGBA_8888
                if (bmp == null) {
                    byte[] png = captureScreencapPngRawOnly();
                    if (png != null && png.length > 64) {
                        android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
                        o.inSampleSize = 2;
                        o.inPreferredConfig = Bitmap.Config.RGB_565;
                        bmp = android.graphics.BitmapFactory.decodeByteArray(png, 0, png.length, o);
                    }
                }
                if (bmp == null) {
                    sendResponse(out, 503, "application/json; charset=utf-8",
                            "{\"ok\":false,\"msg\":\"Layar TV sedang menampilkan video terproteksi DRM\"}");
                    return;
                }
                Bitmap scaled = bmp;
                if (bmp.getWidth() > targetW) {
                    int targetH = Math.max(1, Math.round(bmp.getHeight() * (targetW / (float) bmp.getWidth())));
                    scaled = Bitmap.createScaledBitmap(bmp, targetW, targetH, true);
                    if (scaled != bmp) bmp.recycle();
                }
                ByteArrayOutputStream bos = new ByteArrayOutputStream(64 * 1024);
                scaled.compress(Bitmap.CompressFormat.JPEG, quality, bos);
                scaled.recycle();
                jpg = bos.toByteArray();
                lastMirrorJpeg = jpg;
                lastMirrorTs = SystemClock.uptimeMillis();
            }
        }
        Map<String, String> extra = new LinkedHashMap<>();
        extra.put("X-TV-Width", String.valueOf(tvW));
        extra.put("X-TV-Height", String.valueOf(tvH));
        extra.put("Access-Control-Expose-Headers", "X-TV-Width, X-TV-Height");
        sendBinaryWithHeaders(out, 200, "image/jpeg", jpg, "no-store", extra);
    }

    private JSONObject handleScreenTouch(Map<String, String> params) {
        JSONObject res = new JSONObject();
        try {
            String type = params.get("type");
            if (type == null || type.isEmpty()) type = "tap";
            float nx = Math.max(0f, Math.min(1f, parseFloatSafe(params.get("nx"), 0.5f)));
            float ny = Math.max(0f, Math.min(1f, parseFloatSafe(params.get("ny"), 0.5f)));
            android.util.DisplayMetrics dm = appCtx.getResources().getDisplayMetrics();
            int tvW = Math.max(dm.widthPixels, dm.heightPixels);
            int tvH = Math.min(dm.widthPixels, dm.heightPixels);
            final int x1 = Math.max(0, Math.min(tvW - 1, Math.round(nx * tvW)));
            final int y1 = Math.max(0, Math.min(tvH - 1, Math.round(ny * tvH)));
            final String fType = type;
            final int x2 = Math.max(0, Math.min(tvW - 1, Math.round(
                    Math.max(0f, Math.min(1f, parseFloatSafe(params.get("nx2"), nx))) * tvW)));
            final int y2 = Math.max(0, Math.min(tvH - 1, Math.round(
                    Math.max(0f, Math.min(1f, parseFloatSafe(params.get("ny2"), ny))) * tvH)));
            final int dur = Math.max(80, Math.min(900, parseIntSafe(params.get("dur"), 260)));

            touchExec.execute(() -> {
                String cmd;
                if ("swipe".equals(fType)) {
                    cmd = "input swipe " + x1 + " " + y1 + " " + x2 + " " + y2 + " " + dur;
                } else if ("longpress".equals(fType)) {
                    cmd = "input swipe " + x1 + " " + y1 + " " + x1 + " " + y1 + " 650";
                } else {
                    cmd = "input tap " + x1 + " " + y1;
                }
                runInputRootCmdSync(cmd);
            });
            return res.put("ok", true).put("x", x1).put("y", y1).put("msg", "OK");
        } catch (Throwable t) {
            try { res.put("ok", false).put("msg", "Touch gagal"); } catch (Throwable ignored) {}
            return res;
        }
    }

    private String handleCastFrameUpload(InputStream in, long contentLen) {
        try {
            if (contentLen <= 0 || contentLen > 4 * 1024 * 1024) {
                return "{\"ok\":false,\"msg\":\"Ukuran frame tidak valid\"}";
            }
            byte[] data = new byte[(int) contentLen];
            int read = 0;
            while (read < data.length) {
                int n = in.read(data, read, data.length - read);
                if (n < 0) break;
                read += n;
            }
            if (read < 32) return "{\"ok\":false,\"msg\":\"Frame kosong\"}";
            if (read != data.length) data = Arrays.copyOf(data, read);
            ScreenCastActivity.pushFrame(appCtx, data);
            return "{\"ok\":true}";
        } catch (Throwable t) {
            return "{\"ok\":false,\"msg\":\"Gagal menerima frame\"}";
        }
    }

    private JSONObject handleGamepadKey(String codeStr, String actionStr) {
        JSONObject res = new JSONObject();
        try {
            int kc = mapGamepadKeyCode(codeStr);
            if (kc == KeyEvent.KEYCODE_UNKNOWN) {
                return res.put("ok", false).put("msg", "Tombol gamepad tidak dikenal: " + codeStr);
            }
            String act = actionStr == null ? "tap" : actionStr.trim().toLowerCase(Locale.ROOT);
            int actionInt = "down".equals(act) ? 0 : ("up".equals(act) ? 1 : 2);

            if (AtvRemoteV2.sendKeyAction(kc, actionInt)) {
                return res.put("ok", true).put("msg", "OK");
            }
            // Fallback on rooted STB: inject standard Android keyevent via dedicated input root shell
            if (actionInt == 2 || actionInt == 0) {
                final int fkc = kc;
                keyExec.execute(() -> runInputRootCmdSync("input keyevent " + fkc));
            }
            return res.put("ok", true).put("msg", "OK");
        } catch (Throwable t) {
            try { res.put("ok", false).put("msg", "Gagal mengirim tombol gamepad"); } catch (Throwable ignored) {}
            return res;
        }
    }

    private static int mapGamepadKeyCode(String s) {
        if (s == null || s.trim().isEmpty()) return KeyEvent.KEYCODE_UNKNOWN;
        String u = s.trim().toUpperCase(Locale.ROOT);
        try {
            int n = Integer.parseInt(u);
            if (n > 0 && n < 300) return n;
        } catch (Throwable ignored) {}
        switch (u) {
            case "A": case "BUTTON_A": return KeyEvent.KEYCODE_BUTTON_A;
            case "B": case "BUTTON_B": return KeyEvent.KEYCODE_BUTTON_B;
            case "X": case "BUTTON_X": return KeyEvent.KEYCODE_BUTTON_X;
            case "Y": case "BUTTON_Y": return KeyEvent.KEYCODE_BUTTON_Y;
            case "L1": case "BUTTON_L1": return KeyEvent.KEYCODE_BUTTON_L1;
            case "R1": case "BUTTON_R1": return KeyEvent.KEYCODE_BUTTON_R1;
            case "L2": case "BUTTON_L2": return KeyEvent.KEYCODE_BUTTON_L2;
            case "R2": case "BUTTON_R2": return KeyEvent.KEYCODE_BUTTON_R2;
            case "THUMBL": case "L3": return KeyEvent.KEYCODE_BUTTON_THUMBL;
            case "THUMBR": case "R3": return KeyEvent.KEYCODE_BUTTON_THUMBR;
            case "START": case "BUTTON_START": return KeyEvent.KEYCODE_BUTTON_START;
            case "SELECT": case "BUTTON_SELECT": return KeyEvent.KEYCODE_BUTTON_SELECT;
            case "MODE": return KeyEvent.KEYCODE_BUTTON_MODE;
            case "UP": case "DPAD_UP": return KeyEvent.KEYCODE_DPAD_UP;
            case "DOWN": case "DPAD_DOWN": return KeyEvent.KEYCODE_DPAD_DOWN;
            case "LEFT": case "DPAD_LEFT": return KeyEvent.KEYCODE_DPAD_LEFT;
            case "RIGHT": case "DPAD_RIGHT": return KeyEvent.KEYCODE_DPAD_RIGHT;
            case "CENTER": case "OK": return KeyEvent.KEYCODE_DPAD_CENTER;
            case "BACK": return KeyEvent.KEYCODE_BACK;
            case "HOME": return KeyEvent.KEYCODE_HOME;
            default: return KeyEvent.KEYCODE_UNKNOWN;
        }
    }

    private static int parseIntSafe(String s, int def) {
        if (s == null || s.trim().isEmpty()) return def;
        try { return Integer.parseInt(s.trim()); } catch (Throwable ignored) { return def; }
    }

    private boolean injectTextIntoActiveActivity(String text, boolean submit) {
        Activity act = activeRef.get();
        if (act == null || act.isFinishing()) return false;
        HomeKeyService.suppressInputRetrigger(2000L);
        final boolean[] done = new boolean[]{false};
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        MAIN.post(() -> {
            try {
                View focus = act.getCurrentFocus();
                if (focus instanceof android.widget.EditText) {
                    android.widget.EditText et = (android.widget.EditText) focus;
                    et.setText(text);
                    et.setSelection(text.length());
                    done[0] = true;
                    if (submit) {
                        et.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
                        long t = SystemClock.uptimeMillis();
                        act.dispatchKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0));
                        act.dispatchKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, 0));
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                latch.countDown();
            }
        });
        try { latch.await(800L, java.util.concurrent.TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) {}
        return done[0];
    }

    private String buildStatusJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("app", "CleanYourTV");
            o.put("deviceName", android.os.Build.MODEL != null ? android.os.Build.MODEL : "Android TV");
            o.put("ip", detectIp(appCtx));
            o.put("url", localUrl(appCtx));
            o.put("availRamMb", TvBooster.availMb(appCtx));
            o.put("freeStorageMb", StorageMonitor.freeStorageMb());
            o.put("liveScore", LiveScoreService.isEnabled(appCtx));
            o.put("ambientMusic", StorageMonitor.isAmbientMusicEnabled(appCtx));
            int ambSec = StorageMonitor.getAmbientMusicSec(appCtx);
            o.put("ambientMusicSec", ambSec);
            o.put("ambientMusicLabel", StorageMonitor.formatAmbientSec(appCtx, ambSec));
            o.put("weeklyClean", StorageMonitor.isWeeklyCleanEnabled(appCtx));
            o.put("darkGlass", GlassTheme.isDark(appCtx));
            o.put("glassLabel", GlassTheme.label(appCtx));
            o.put("perfLite", PerfMode.isLite(appCtx));
            o.put("perfLabel", PerfMode.label(appCtx));
            o.put("autoTrimRam", MemoryTrimPolicy.isAutoTrimEnabled(appCtx));
            o.put("autoTrimLabel", MemoryTrimPolicy.label(appCtx));
            o.put("motionAnim", MotionFX.isEnabled(appCtx));
            o.put("motionLabel", MotionFX.label(appCtx));
            o.put("bmkg", BmkgQuakeMonitor.isEnabled(appCtx));
            o.put("hasWallpaper", AutoWallpaperManager.hasCustomOrAuto(appCtx));
            o.put("wpAuto", AutoWallpaperManager.isAutoEnabled(appCtx));
            o.put("wpInterval", AutoWallpaperManager.getIntervalMinutes(appCtx));
            o.put("wpSources", AutoWallpaperManager.getEnabledSourcesCsv(appCtx));
            o.put("wpLabel", AutoWallpaperManager.statusLabel(appCtx));
            o.put("v2Paired", AtvRemoteV2.isPaired());
            o.put("v2Connected", AtvRemoteV2.isConnected());
            o.put("v2Pairing", AtvRemoteV2.isPairing());
            o.put("v2Blocked", AtvRemoteV2.statusJson().optBoolean("selfBlocked", false));
            o.put("rootInputReady", Boolean.TRUE.equals(rootInputCached));
            DeviceLocation.Info loc = DeviceLocation.get(appCtx);
            o.put("locAuto", loc.auto);
            o.put("locCity", loc.displayPlace());
            o.put("locMode", loc.modeLabel());
            Config cfg = Config.load(appCtx);
            o.put("launcherLang", LauncherLocale.getOverride(appCtx));
            o.put("launcherLangLabel", LauncherLocale.summaryLabel(appCtx));
            String bootPkg = OpenOnStart.effective(appCtx, cfg.bootToLiveTv, cfg.liveTvPackage);
            o.put("bootPkg", bootPkg);
            o.put("bootLabel", appLabelFor(bootPkg));
            o.put("bootOverride", OpenOnStart.hasOverride(appCtx));
            o.put("slideMovieSec", PopupDurations.slideMovieSec(appCtx));
            o.put("slideMonitorSec", PopupDurations.slideMonitorSec(appCtx));
            o.put("slidePrayerSec", PrayerHome.getSlideScheduleSec(appCtx));
            o.put("preReminderMin", PopupDurations.preReminderMin(appCtx));
            o.put("sparkleRecentLimit", TvChannels.getSparkleRecentLimit(appCtx));
            o.put("otherChannelLimit", TvChannels.getOtherChannelLimit(appCtx));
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
            o.put("castActive", ScreenCastActivity.isActive());
            Activity frontAct = activeRef.get();
            boolean launcherInFront = frontAct != null && !frontAct.isFinishing()
                    && (android.os.Build.VERSION.SDK_INT < 17 || !frontAct.isDestroyed());
            String livePkg = launcherInFront ? "" : HomeKeyService.getForegroundLiveTvPkg(appCtx);
            o.put("liveTvOpen", !livePkg.isEmpty());
            o.put("liveTvPkg", livePkg);
            o.put("liveTvApp", livePkg.isEmpty() ? "" : appLabelFor(livePkg));
            populateNowPlayingStatus(o);
            return o.toString();
        } catch (Throwable e) {
            return "{}";
        }
    }

    private String buildChannelSourcesJson(String msg) {
        try {
            List<TvChannels.ChannelAppOption> apps = TvChannels.discoverChannelApps(appCtx);
            int enabledCount = 0;
            JSONArray arr = new JSONArray();
            for (TvChannels.ChannelAppOption a : apps) {
                if (a.enabled) enabledCount++;
                arr.put(new JSONObject()
                        .put("pkg", a.pkg)
                        .put("label", a.label)
                        .put("enabled", a.enabled)
                        .put("itemCount", a.itemCount));
            }
            JSONObject o = new JSONObject();
            o.put("ok", true);
            if (msg != null && !msg.isEmpty()) o.put("msg", msg);
            o.put("sparkleLimit", TvChannels.getSparkleRecentLimit(appCtx));
            o.put("otherLimit", TvChannels.getOtherChannelLimit(appCtx));
            o.put("enabledCount", enabledCount);
            o.put("totalCount", apps.size());
            o.put("summary", apps.isEmpty() ? "Tidak ada" : (enabledCount + "/" + apps.size() + " aktif"));
            o.put("apps", arr);
            return o.toString();
        } catch (Throwable e) {
            return "{\"ok\":false,\"msg\":\"Gagal membaca sumber channel TV\"}";
        }
    }

    private String handleChannelSourcesSet(Map<String, String> params) {
        try {
            String msg = "Pengaturan channel diperbarui";
            boolean followUp = false;

            String pkg = params.get("pkg");
            if (pkg != null && !pkg.trim().isEmpty() && params.containsKey("enabled")) {
                String cleanPkg = pkg.trim();
                String enRaw = params.get("enabled");
                boolean en = "1".equals(enRaw) || "true".equalsIgnoreCase(enRaw);
                TvChannels.setPkgEnabled(appCtx, cleanPkg, en);
                if (en) {
                    TvChannels.initializePackageChannels(appCtx, cleanPkg);
                    followUp = true;
                }
                msg = appLabelFor(cleanPkg) + (en ? " diaktifkan di Beranda" : " dinonaktifkan dari Beranda");
            }

            String movePkg = params.get("move");
            if (movePkg != null && !movePkg.trim().isEmpty()) {
                String cleanMove = movePkg.trim();
                String dir = params.get("dir");
                List<TvChannels.ChannelAppOption> cur = TvChannels.discoverChannelApps(appCtx);
                int idx = -1;
                for (int i = 0; i < cur.size(); i++) {
                    if (cleanMove.equals(cur.get(i).pkg)) { idx = i; break; }
                }
                if (idx >= 0) {
                    int target = "up".equalsIgnoreCase(dir) ? idx - 1 : idx + 1;
                    if (target >= 0 && target < cur.size()) {
                        Collections.swap(cur, idx, target);
                        List<String> nextOrder = new ArrayList<>(cur.size());
                        for (TvChannels.ChannelAppOption a : cur) nextOrder.add(a.pkg);
                        TvChannels.savePkgOrder(appCtx, nextOrder);
                        msg = "Urutan " + cur.get(target).label + " diperbarui";
                    }
                }
            }

            String orderCsv = params.get("order");
            if (orderCsv != null && !orderCsv.trim().isEmpty()) {
                List<String> nextOrder = new ArrayList<>();
                for (String p : orderCsv.split(",")) {
                    String t = p.trim();
                    if (!t.isEmpty() && !nextOrder.contains(t)) nextOrder.add(t);
                }
                if (!nextOrder.isEmpty()) {
                    TvChannels.savePkgOrder(appCtx, nextOrder);
                    msg = "Urutan channel disimpan";
                }
            }

            if (params.containsKey("sparkleLimit")) {
                int v = parseIntSafe(params.get("sparkleLimit"), TvChannels.getSparkleRecentLimit(appCtx));
                TvChannels.setSparkleRecentLimit(appCtx, v);
                msg = "Batas kartu Sparkle TV Terbaru: " + TvChannels.getSparkleRecentLimit(appCtx) + " kartu";
            }

            if (params.containsKey("otherLimit")) {
                int v = parseIntSafe(params.get("otherLimit"), TvChannels.getOtherChannelLimit(appCtx));
                TvChannels.setOtherChannelLimit(appCtx, v);
                msg = "Batas kartu Channel Aplikasi Lain: " + TvChannels.getOtherChannelLimit(appCtx) + " kartu";
            }

            Activity act = activeRef.get();
            if (act instanceof MainActivity && !act.isFinishing()) {
                ((MainActivity) act).refreshChannelsFromRemote(followUp);
            }
            return buildChannelSourcesJson(msg);
        } catch (Throwable e) {
            return "{\"ok\":false,\"msg\":\"Gagal menyimpan pengaturan channel\"}";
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
                String p = e.getKey();
                boolean canUn = SystemSettings.uninstallApp(appCtx, p) != null;
                boolean updSys = canUn && SystemSettings.isUpdatedSystemApp(appCtx, p);
                arr.put(new JSONObject()
                        .put("pkg", p)
                        .put("name", e.getValue())
                        .put("canUninstall", canUn)
                        .put("updatedSystem", updSys));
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

    private boolean launchHomeRemoteAction(String action) {
        try {
            Intent i = new Intent(appCtx, MainActivity.class);
            i.putExtra(MainActivity.EXTRA_REMOTE_ACTION, action);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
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
            } else if ("_calendar".equals(target)) {
                i = new Intent(appCtx, CalendarHubActivity.class);
            } else if ("_recent".equals(target)) {
                i = new Intent(appCtx, RecentAppsActivity.class);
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
            } else if ("_sleeptimer".equals(target)) {
                i = appCtx.getPackageManager().getLeanbackLaunchIntentForPackage("io.github.luyzfernando08.sleeptimer");
                if (i == null) i = appCtx.getPackageManager().getLaunchIntentForPackage("io.github.luyzfernando08.sleeptimer");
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
        if (dir == null) return;
        if ("up".equals(dir) && AtvRemoteV2.sendKey(KeyEvent.KEYCODE_VOLUME_UP)) return;
        if ("down".equals(dir) && AtvRemoteV2.sendKey(KeyEvent.KEYCODE_VOLUME_DOWN)) return;
        if ("mute".equals(dir) && AtvRemoteV2.sendKey(KeyEvent.KEYCODE_VOLUME_MUTE)) return;
        AudioManager am = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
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
        String cache = (contentType != null && contentType.startsWith("application/json")) ? "no-store" : null;
        sendBinary(out, code, contentType, body.getBytes(StandardCharsets.UTF_8), cache);
    }

    private static void sendBinary(OutputStream out, int code, String contentType, byte[] bytes, String cacheCtrl) throws Exception {
        sendBinaryWithHeaders(out, code, contentType, bytes, cacheCtrl, null);
    }

    private static void sendBinaryWithHeaders(OutputStream out, int code, String contentType, byte[] bytes,
                                              String cacheCtrl, Map<String, String> extraHeaders) throws Exception {
        StringBuilder h = new StringBuilder();
        h.append("HTTP/1.1 ").append(code).append(code == 200 ? " OK" : " Error").append("\r\n")
                .append("Content-Type: ").append(contentType).append("\r\n")
                .append("Content-Length: ").append(bytes.length).append("\r\n")
                .append("Access-Control-Allow-Origin: *\r\n");
        if (cacheCtrl != null) h.append("Cache-Control: ").append(cacheCtrl).append("\r\n");
        if (extraHeaders != null) {
            for (Map.Entry<String, String> e : extraHeaders.entrySet()) {
                h.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            }
        }
        if (Boolean.TRUE.equals(KEEP_ALIVE_TL.get())) {
            h.append("Connection: keep-alive\r\nKeep-Alive: timeout=65, max=200\r\n\r\n");
        } else {
            h.append("Connection: close\r\n\r\n");
        }
        out.write(h.toString().getBytes(StandardCharsets.UTF_8));
        out.write(bytes);
        out.flush();
    }

    static String detectIpPublic(Context ctx) {
        return detectIp(ctx);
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

    private static String webUiHtmlCache;
    private static byte[] webUiGzipCache;
    private static String getWebUiHtml() {
        if (webUiHtmlCache == null) {
            webUiHtmlCache = new StringBuilder(WEB_UI_BODY_1.length() + WEB_UI_BODY_2.length() + WEB_UI_JS.length())
                    .append(WEB_UI_BODY_1).append(WEB_UI_BODY_2).append(WEB_UI_JS).toString();
        }
        return webUiHtmlCache;
    }
    private static synchronized byte[] getWebUiGzip() {
        if (webUiGzipCache != null) return webUiGzipCache;
        try {
            byte[] raw = getWebUiHtml().getBytes(StandardCharsets.UTF_8);
            ByteArrayOutputStream bos = new ByteArrayOutputStream(32768);
            try (java.util.zip.GZIPOutputStream gz = new java.util.zip.GZIPOutputStream(bos)) {
                gz.write(raw);
            }
            webUiGzipCache = bos.toByteArray();
            return webUiGzipCache;
        } catch (Throwable ignored) {
            return null;
        }
    }
    private static final String WEB_UI_BODY_1 = """
<!doctype html>
<html lang="id">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="color-scheme" content="dark light">
<title>CleanYourTV Remote</title>
<script>try{var _t=localStorage.getItem('tv_remote_theme');if(_t==='light')document.documentElement.setAttribute('data-theme','light');else document.documentElement.setAttribute('data-theme','dark');}catch(e){}</script>
<style>
:root,html[data-theme="dark"]{
  color-scheme:dark;
  --bg:#0F1115;
  --surface:#181B21;
  --key:#232730;
  --key-hover:#2C313C;
  --key-active:#363C49;
  --line:#2D323D;
  --ink:#F4F5F7;
  --muted:#A7B0BE;
  --accent:#F59E0B;
  --accent-ink:#111318;
  --ok:#4ADE80;
  --ok-bg:rgba(29,185,84,.2);
  --ok-border:rgba(74,222,128,.35);
  --info:#38BDF8;
  --info-bg:rgba(56,189,248,.18);
  --info-border:rgba(56,189,248,.48);
  --info-ink:#7DD3FC;
  --info-btn-ink:#E0F2FE;
  --np-bg1:rgba(29,185,84,.16);
  --np-bg2:rgba(56,189,248,.10);
  --np-btn-bg:rgba(15,23,42,.72);
  --tv-bg1:rgba(14,165,233,.20);
  --tv-bg2:rgba(99,102,241,.14);
  --gp-btn-bg:rgba(99,102,241,.16);
  --gp-btn-border:rgba(99,102,241,.55);
  --gp-btn-ink:#A5B4FC;
  --assist-border:#60A5FA;
  --assist-ink:#93C5FD;
  --danger:#F87171;
  --danger-bg:#2B181A;
  --danger-ink:#FCA5A5;
  --prog-track:rgba(148,163,184,.22);
  --backdrop:rgba(0,0,0,.68);
  --shadow-chassis:0 12px 30px rgba(0,0,0,.35);
  --shadow-toast:0 8px 28px rgba(0,0,0,.5);
  --shadow-sheet:0 20px 60px rgba(0,0,0,.6);
  --r-chassis:20px;
  --r-ctrl:10px;
  --r-chip:6px;
}
html[data-theme="light"]{
  color-scheme:light;
  --bg:#F1F5F9;
  --surface:#FFFFFF;
  --key:#F8FAFC;
  --key-hover:#E2E8F0;
  --key-active:#CBD5E1;
  --line:#CBD5E1;
  --ink:#0F172A;
  --muted:#475569;
  --accent:#D97706;
  --accent-ink:#FFFFFF;
  --ok:#15803D;
  --ok-bg:rgba(22,163,74,.14);
  --ok-border:rgba(22,163,74,.38);
  --info:#0284C7;
  --info-bg:rgba(2,132,199,.12);
  --info-border:rgba(2,132,199,.42);
  --info-ink:#0369A1;
  --info-btn-ink:#0C4A6E;
  --np-bg1:rgba(22,163,74,.11);
  --np-bg2:rgba(2,132,199,.08);
  --np-btn-bg:#FFFFFF;
  --tv-bg1:rgba(2,132,199,.11);
  --tv-bg2:rgba(79,70,229,.08);
  --gp-btn-bg:rgba(79,70,229,.10);
  --gp-btn-border:rgba(79,70,229,.42);
  --gp-btn-ink:#4338CA;
  --assist-border:#2563EB;
  --assist-ink:#1D4ED8;
  --danger:#DC2626;
  --danger-bg:#FEF2F2;
  --danger-ink:#B91C1C;
  --prog-track:rgba(15,23,42,.12);
  --backdrop:rgba(15,23,42,.45);
  --shadow-chassis:0 10px 26px rgba(15,23,42,.08);
  --shadow-toast:0 8px 24px rgba(15,23,42,.16);
  --shadow-sheet:0 20px 52px rgba(15,23,42,.22);
}
*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
html,body{margin:0;padding:0;background:var(--bg);color:var(--ink);font-family:system-ui,-apple-system,'Segoe UI',Roboto,sans-serif;font-size:15px;line-height:1.45;overflow-x:hidden}
body{min-height:100dvh;padding:16px 14px calc(86px + env(safe-area-inset-bottom))}
button,a[href],summary,select,label[for],input[type="range"],input[type="file"]{cursor:pointer}
button:disabled,input:disabled{cursor:not-allowed;opacity:.52}
button{font-family:inherit;color:inherit}
:focus-visible{outline:2px solid var(--accent);outline-offset:2px}
.sr-only{position:absolute;width:1px;height:1px;padding:0;margin:-1px;overflow:hidden;clip:rect(0,0,0,0);white-space:nowrap;border:0}
.app{max-width:420px;margin:0 auto}
.topbar{display:flex;align-items:center;justify-content:space-between;gap:10px;margin-bottom:14px;padding-bottom:12px;border-bottom:1px solid var(--line)}
.brand{min-width:0;flex:1}
.brand h1{margin:0;font-size:18px;font-weight:700;letter-spacing:-.02em;line-height:1.15;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.brand-meta{display:flex;align-items:center;gap:6px;margin-top:4px;min-width:0;flex-wrap:wrap}
.brand-meta p{margin:0;font-size:11.5px;color:var(--muted);white-space:nowrap;overflow:hidden;text-overflow:ellipsis;max-width:100%}
.top-actions{display:flex;align-items:center;gap:6px;flex-shrink:0}
.pair-top-btn{min-height:34px;padding:0 11px;border-radius:var(--r-ctrl);border:1px solid var(--line);background:var(--surface);color:var(--ink);font-size:12px;font-weight:700;display:inline-flex;align-items:center;justify-content:center;white-space:nowrap;transition:background .12s,border-color .12s}
.pair-top-btn:hover{background:var(--key-hover);border-color:var(--accent)}
.pair-top-btn.on{border-color:var(--ok);color:var(--ok)}
.theme-switch{position:relative;width:46px;height:28px;border-radius:999px;border:1px solid var(--line);background:var(--key);padding:0;display:inline-flex;align-items:center;flex-shrink:0;transition:background .18s,border-color .18s}
.theme-switch:hover{border-color:var(--accent)}
.theme-switch .ts-thumb{position:absolute;top:3px;left:3px;width:20px;height:20px;border-radius:50%;background:var(--accent);color:var(--accent-ink);display:inline-flex;align-items:center;justify-content:center;transition:transform .2s cubic-bezier(.2,.8,.2,1),background .18s;box-shadow:0 2px 5px rgba(0,0,0,.25)}
html[data-theme="light"] .theme-switch .ts-thumb{transform:translateX(18px)}
.status-chip{flex-shrink:0;display:inline-flex;align-items:center;gap:5px;padding:2px 8px;border-radius:var(--r-chip);background:var(--surface);border:1px solid var(--line);font-size:11px;font-weight:600;font-variant-numeric:tabular-nums;color:var(--ink)}
.status-chip .dot{width:7px;height:7px;border-radius:50%;background:var(--muted);flex-shrink:0}
.status-chip.live .dot{background:var(--ok)}
.status-chip.err{border-color:var(--danger);color:var(--danger-ink)}
.status-chip.err .dot{background:var(--danger)}
.tabs{position:fixed;left:0;right:0;bottom:0;z-index:60;display:grid;grid-template-columns:repeat(5,1fr);gap:4px;margin:0;padding:8px 8px calc(10px + env(safe-area-inset-bottom));background:var(--surface);border-top:1px solid var(--line)}
.tab{min-height:44px;border:1px solid transparent;background:transparent;color:var(--muted);border-radius:var(--r-ctrl);font-size:11.5px;font-weight:700;display:inline-flex;align-items:center;justify-content:center;gap:3px;padding:0 3px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;transition:background .12s,color .12s,border-color .12s}
.tab:hover{background:var(--key);color:var(--ink)}
.tab.active{background:var(--accent);border-color:var(--accent);color:var(--accent-ink)}
.layout{display:block}
.pane{display:none}
.pane.active{display:block}
/* Physical Hardware Remote Chassis */
.chassis{background:var(--surface);border:1px solid var(--line);border-radius:var(--r-chassis);padding:18px 16px 20px;box-shadow:var(--shadow-chassis)}
.power-bar{display:grid;grid-template-columns:1fr auto 1fr;align-items:center;gap:12px;margin-bottom:18px}
.pwr-group{display:flex;flex-direction:column;gap:4px}
.pwr-group.end{align-items:flex-end}
.pwr-label{font-size:11px;font-weight:600;color:var(--muted)}
.pwr-btn{width:64px;height:44px;border-radius:var(--r-ctrl);border:1px solid var(--line);background:var(--key);display:inline-flex;align-items:center;justify-content:center;gap:5px;font-size:12px;font-weight:600;transition:background .1s,transform .08s}
.pwr-btn:hover{background:var(--key-hover)}
.pwr-btn:active{background:var(--key-active);transform:translateY(1px)}
.pwr-btn.standby{color:var(--danger)}
.pwr-btn.box{color:var(--ok)}
.tx-led{width:8px;height:8px;border-radius:50%;background:var(--line);transition:background .1s}
.tx-led.lit{background:var(--accent)}
.quick-apps{display:grid;grid-template-columns:repeat(2,1fr);gap:8px;margin-bottom:12px}
.qbtn{min-height:46px;padding:8px 12px;border-radius:var(--r-ctrl);border:1px solid var(--line);background:var(--key);color:var(--ink);font-size:13px;font-weight:700;display:inline-flex;align-items:center;justify-content:center;gap:6px;transition:background .1s,transform .08s}
.qbtn:hover{background:var(--key-hover)}
.qbtn:active{background:var(--key-active);transform:translateY(1px)}
.qbtn.primary{border-color:var(--accent);color:var(--accent)}
.media-row{display:grid;grid-template-columns:repeat(4,1fr);gap:8px;margin-bottom:20px}
.mbtn{min-height:44px;border-radius:var(--r-ctrl);border:1px solid var(--line);background:var(--key);color:var(--ink);display:inline-flex;align-items:center;justify-content:center;transition:background .1s,transform .08s}
.mbtn:hover{background:var(--key-hover)}
.mbtn:active{background:var(--key-active);transform:translateY(1px)}
/* Recessed D-Pad Cluster */
.dpad-area{position:relative;width:252px;height:224px;margin:0 auto 20px;display:flex;align-items:center;justify-content:center}
.corner{position:absolute;width:48px;height:44px;border-radius:var(--r-ctrl);border:1px solid var(--line);background:var(--key);color:var(--ink);display:inline-flex;align-items:center;justify-content:center;transition:background .1s,transform .08s}
.corner:hover{background:var(--key-hover)}
.corner:active{background:var(--key-active);transform:translateY(1px)}
.c-tl{top:0;left:0}.c-tr{top:0;right:0}.c-bl{bottom:0;left:0}.c-br{bottom:0;right:0}
.ring{position:relative;width:184px;height:184px;border-radius:50%;background:var(--bg);border:1px solid var(--line);overflow:visible}
.dir{position:absolute;z-index:2;border:none;background:transparent;color:var(--ink);display:inline-flex;align-items:center;justify-content:center;border-radius:var(--r-ctrl);touch-action:manipulation;-webkit-tap-highlight-color:transparent;transition:color .1s,background .1s}
.dir:active{color:var(--accent);background:rgba(245,158,11,.22)}
@media (hover:hover) and (pointer:fine){
  .dir:hover{color:var(--accent);background:rgba(245,158,11,.12)}
  .ok:hover{background:var(--key-hover)}
  .corner:hover{background:var(--key-hover)}
  .qbtn:hover{background:var(--key-hover)}
  .mbtn:hover{background:var(--key-hover)}
  .rocker button:hover{background:var(--key)}
  .assist-btn:hover{background:var(--accent);color:var(--accent-ink)}
  .num:hover{background:var(--key-hover)}
  .btn:hover{background:var(--key-hover)}
  .chip:hover{border-color:var(--accent);color:var(--accent)}
  .app-btn:hover{background:var(--key);border-color:var(--muted)}
}
.d-up{top:2px;left:50%;transform:translateX(-50%);width:76px;height:56px}
.d-dn{bottom:2px;left:50%;transform:translateX(-50%);width:76px;height:56px}
.d-lt{left:2px;top:50%;transform:translateY(-50%);width:56px;height:76px}
.d-rt{right:2px;top:50%;transform:translateY(-50%);width:56px;height:76px}
.ok{position:absolute;z-index:3;top:50%;left:50%;transform:translate(-50%,-50%);width:64px;height:64px;border-radius:50%;border:2px solid var(--accent);background:var(--key);color:var(--ink);font-size:16px;font-weight:700;letter-spacing:.02em;touch-action:manipulation;-webkit-tap-highlight-color:transparent;transition:background .1s,color .1s}
.ok:hover{background:var(--key-hover)}
.ok:active{background:var(--accent);color:var(--accent-ink)}
/* Volume / AI / Channel Rockers */
.rockers{display:grid;grid-template-columns:1fr 1fr;gap:12px;align-items:stretch;margin-bottom:10px}
.ai-pair{display:grid;grid-template-columns:1fr 1fr;gap:10px;margin-bottom:16px}
.rocker{background:var(--bg);border:1px solid var(--line);border-radius:12px;display:flex;flex-direction:column;overflow:hidden}
.rocker button{min-height:46px;border:none;background:transparent;color:var(--ink);font-size:20px;font-weight:700;display:flex;align-items:center;justify-content:center;transition:background .1s}
.rocker button:hover{background:var(--key)}
.rocker button:active{background:var(--key-active)}
.r-lbl{text-align:center;font-size:11px;font-weight:600;color:var(--muted);padding:4px 0;border-top:1px solid var(--line);border-bottom:1px solid var(--line)}
.assist-btn{min-height:50px;border-radius:12px;border:1px solid var(--accent);background:var(--key);color:var(--accent);font-size:12.5px;font-weight:700;display:flex;align-items:center;justify-content:center;gap:7px;transition:background .1s,color .1s}
.assist-btn.g-assist{border-color:var(--assist-border);color:var(--assist-ink)}
.assist-btn.g-assist:active{background:#3b82f6;color:#fff}
.assist-btn:active{background:var(--accent);color:var(--accent-ink)}
/* Numeric Keypad */
.numpad{display:grid;grid-template-columns:repeat(3,1fr);gap:8px}
.num{min-height:46px;border-radius:var(--r-ctrl);border:1px solid var(--line);background:var(--key);color:var(--ink);font-size:16px;font-weight:700;font-variant-numeric:tabular-nums;display:inline-flex;align-items:center;justify-content:center;transition:background .1s,transform .08s}
.num:hover{background:var(--key-hover)}
.num:active{background:var(--key-active);transform:translateY(1px)}
.num.fn{font-size:12px;font-weight:600;color:var(--muted)}
.num.fn:hover{color:var(--ink)}
.foot-note{margin:14px 0 0;text-align:center;font-size:11px;color:var(--muted)}
/* Workspace Sections (no heavy nested boxes: flat hairline dividers) */
.section{background:var(--surface);border:1px solid var(--line);border-radius:var(--r-chassis);padding:16px;margin-bottom:14px}
.sec-head{display:flex;align-items:center;justify-content:space-between;gap:8px;margin-bottom:12px}
.sec-head h2,.section>h2{margin:0 0 10px;font-size:15px;font-weight:700;color:var(--ink);letter-spacing:-.01em}
.sec-head h2{margin:0}
.sec-meta{font-size:12px;font-weight:600;color:var(--muted);font-variant-numeric:tabular-nums}
.sec-desc{margin:-6px 0 12px;font-size:13px;color:var(--muted)}
.grid2{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:8px}
.grid3{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:8px}
.btn{min-height:44px;padding:8px 12px;border-radius:var(--r-ctrl);border:1px solid var(--line);background:var(--key);color:var(--ink);font-size:13px;font-weight:600;display:inline-flex;align-items:center;justify-content:center;gap:6px;text-align:center;transition:background .1s,border-color .1s,color .1s}
.btn:hover{background:var(--key-hover)}
.btn:active{background:var(--key-active)}
.btn.primary{background:var(--accent);border-color:var(--accent);color:var(--accent-ink);font-weight:700}
.btn.primary:hover{filter:brightness(1.06)}
.btn.active-state{border-color:var(--ok);color:var(--ok)}
.btn.danger{background:var(--danger-bg);border-color:var(--danger);color:var(--danger-ink)}
.field-group{display:flex;flex-direction:column;gap:6px;margin-bottom:10px}
.field-group:last-child{margin-bottom:0}
.field-label{font-size:12px;font-weight:600;color:var(--muted)}
.row{display:flex;gap:8px;align-items:stretch}
.row input,.row select{min-width:0;flex:1}
input[type=text],input[type=url],input[type=search],input:not([type]),select{width:100%;min-height:44px;background:var(--bg);border:1px solid var(--line);border-radius:var(--r-ctrl);padding:10px 12px;color:var(--ink);font-size:16px;font-family:inherit}
input::placeholder{color:var(--muted);opacity:.85}
/* Progress */
.prog-wrap{margin-top:10px;display:none}
.prog-wrap.show{display:block}
.prog-bar{height:6px;background:var(--bg);border:1px solid var(--line);border-radius:4px;overflow:hidden}
.prog-bar i{display:block;height:100%;width:0;background:var(--accent);transition:width .12s}
.prog-text{font-size:12px;color:var(--muted);margin-top:6px;font-variant-numeric:tabular-nums}
/* Lists (flat rows separated by hairlines, zero nested card boxes) */
.item-list{margin-top:10px;border-top:1px solid var(--line)}
.item-row{display:flex;align-items:center;justify-content:space-between;gap:10px;padding:10px 0;border-bottom:1px solid var(--line)}
.item-row:last-child{border-bottom:none}
.item-info{min-width:0;flex:1}
.item-info strong{display:block;font-size:13.5px;color:var(--ink);overflow-wrap:anywhere}
.item-info span{display:block;font-size:12px;color:var(--muted);margin-top:2px}
.item-actions{display:flex;gap:6px;flex-shrink:0}
.item-actions .btn{min-height:44px;padding:0 12px;font-size:12.5px}
.state-msg{padding:14px 4px;font-size:13px;color:var(--muted);text-align:center}
.state-msg.err{color:var(--danger-ink)}
/* App Launcher List */
.app-grid{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:8px;margin-top:10px}
.app-card{display:flex;align-items:stretch;border-radius:var(--r-ctrl);border:1px solid var(--line);background:var(--bg);overflow:hidden;min-width:0}
.app-card:hover{border-color:var(--muted)}
.app-btn{flex:1;min-height:48px;padding:8px 8px 8px 10px;border:none;background:transparent;color:var(--ink);display:flex;align-items:center;gap:8px;text-align:left;min-width:0;transition:background .1s}
.app-btn:hover{background:var(--key)}
.app-btn img{width:28px;height:28px;border-radius:6px;object-fit:contain;flex-shrink:0;background:var(--surface)}
.app-btn span{font-size:13px;font-weight:600;min-width:0;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.app-act{min-width:34px;min-height:48px;padding:0 6px;border:none;border-left:1px solid var(--line);background:transparent;color:var(--muted);font-size:13px;font-weight:700;display:inline-flex;align-items:center;justify-content:center;flex-shrink:0}
.app-act:hover{background:var(--key);color:var(--ink)}
.app-act.del{color:var(--danger-ink)}
.app-act.del:hover{background:var(--danger-bg)}
/* Touchpad */
.pad{height:260px;border-radius:14px;background:var(--bg);border:1px solid var(--line);touch-action:none;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:6px;margin-bottom:12px;text-align:center;padding:16px;transition:border-color .12s}
.pad:active,.pad.touching{border-color:var(--accent)}
.pad strong{font-size:14px;color:var(--ink);pointer-events:none}
.pad span{font-size:12px;color:var(--muted);pointer-events:none}
.slider-row{display:flex;align-items:center;gap:10px;margin-top:12px;font-size:13px;color:var(--muted)}
.slider-row input[type=range]{flex:1;min-height:44px;accent-color:var(--accent)}
.slider-row output{min-width:38px;text-align:right;font-weight:700;color:var(--ink);font-variant-numeric:tabular-nums}
/* Toast feedback (top position so it never blocks bottom sheet buttons) */
.toast{position:fixed;left:50%;top:14px;transform:translateX(-50%);background:var(--surface);border:1px solid var(--accent);color:var(--ink);padding:10px 16px;border-radius:var(--r-ctrl);font-size:13px;font-weight:600;max-width:calc(100vw - 28px);text-align:center;display:none;z-index:160;box-shadow:var(--shadow-toast)}
.toast.show{display:block}
.toast.err{border-color:var(--danger);color:var(--danger-ink)}
/* Bottom Sheet Command Modal (Gemini AI & Pengingat TV) */
.sheet-bg{position:fixed;inset:0;background:var(--backdrop);z-index:100;display:none;align-items:flex-end;justify-content:center;padding:16px}
.sheet-bg.open{display:flex}
.sheet{width:100%;max-width:480px;background:var(--surface);border:1px solid var(--line);border-radius:var(--r-chassis);padding:18px;box-shadow:var(--shadow-sheet)}
.sheet-head{display:flex;align-items:center;justify-content:space-between;gap:8px;margin-bottom:8px}
.sheet-head h3{margin:0;font-size:16px;font-weight:700;color:var(--ink);letter-spacing:-.01em}
.sheet-close{min-width:44px;min-height:44px;border-radius:var(--r-ctrl);border:1px solid var(--line);background:var(--key);color:var(--ink);display:inline-flex;align-items:center;justify-content:center}
.sheet-close:hover{background:var(--key-hover)}
.sheet-desc{margin:0 0 12px;font-size:13px;color:var(--muted);line-height:1.45}
.mic-btn{min-width:46px;min-height:46px;border-radius:var(--r-ctrl);border:1px solid var(--line);background:var(--key);color:var(--ink);display:inline-flex;align-items:center;justify-content:center;flex-shrink:0}
.mic-btn.rec{border-color:var(--accent);background:var(--accent);color:var(--accent-ink)}
.sheet-note{margin:8px 0 0;font-size:12px;color:var(--muted);min-height:18px}
.sheet-note.err{color:var(--danger-ink)}
/* Home Channel Sources Panel */
.seg-row{display:grid;gap:6px;margin:4px 0 10px}
.seg-row.c4{grid-template-columns:repeat(4,minmax(0,1fr))}
.seg-row.c3{grid-template-columns:repeat(3,minmax(0,1fr))}
.seg-btn{min-height:44px;padding:6px 4px;border-radius:var(--r-ctrl);border:1px solid var(--line);background:var(--key);color:var(--ink);font-size:13px;font-weight:700;font-variant-numeric:tabular-nums;display:inline-flex;align-items:center;justify-content:center;transition:background .1s,border-color .1s,color .1s}
.seg-btn:hover{background:var(--key-hover)}
.seg-btn.active-state{background:var(--accent);border-color:var(--accent);color:var(--accent-ink)}
.ch-src-row{display:flex;align-items:center;gap:8px;padding:10px 0;border-bottom:1px solid var(--line)}
.ch-src-row:last-child{border-bottom:none}
.ch-src-ic{width:28px;height:28px;border-radius:6px;object-fit:contain;flex-shrink:0;background:var(--bg)}
.ch-src-meta{min-width:0;flex:1}
.ch-src-name{display:block;font-size:13.5px;font-weight:700;color:var(--ink);overflow-wrap:anywhere}
.ch-src-badge{display:inline-block;margin-top:3px;padding:2px 7px;border-radius:var(--r-chip);font-size:11px;font-weight:700;font-variant-numeric:tabular-nums}
.ch-src-badge.on{background:var(--ok-bg);color:var(--ok);border:1px solid var(--ok-border)}
.ch-src-badge.empty{background:var(--info-bg);color:var(--info-ink);border:1px solid var(--info-border)}
.ch-src-badge.off{background:var(--key);color:var(--muted);border:1px solid var(--line)}
.ch-src-ctrls{display:flex;align-items:center;gap:5px;flex-shrink:0}
.ch-src-tog{min-height:44px;min-width:56px;padding:0 9px;border-radius:var(--r-ctrl);border:1px solid var(--line);background:var(--key);color:var(--muted);font-size:12px;font-weight:700}
.ch-src-tog.on{background:var(--ok-bg);border-color:var(--ok-border);color:var(--ok)}
.ch-src-mv{min-width:44px;min-height:44px;padding:0;border-radius:var(--r-ctrl);border:1px solid var(--line);background:var(--key);color:var(--ink);font-size:13px;font-weight:700;display:inline-flex;align-items:center;justify-content:center}
.ch-src-mv:hover:not(:disabled){background:var(--key-hover);border-color:var(--accent)}
.chips{display:flex;flex-wrap:wrap;gap:6px;margin:12px 0 14px}
.chip{min-height:36px;padding:6px 12px;border-radius:999px;border:1px solid var(--line);background:var(--bg);color:var(--ink);font-size:12.5px;font-weight:600}
.chip:hover{border-color:var(--accent);color:var(--accent)}
.sheet-foot{display:flex;gap:8px}
.sheet-foot .btn{flex:1}
.v2-bar{display:flex;align-items:center;justify-content:space-between;gap:8px;padding:8px 10px;margin-bottom:12px;border-radius:var(--r-ctrl);border:1px solid var(--line);background:var(--bg);font-size:12px;color:var(--muted)}
.v2-state{display:inline-flex;align-items:center;gap:6px;font-weight:600;min-width:0}
.v2-dot{width:8px;height:8px;border-radius:50%;background:var(--muted);flex-shrink:0}
.v2-bar.on{border-color:var(--ok);color:var(--ink)}
.v2-bar.on .v2-dot{background:var(--ok)}
.v2-act{min-height:32px;padding:4px 10px;border-radius:8px;border:1px solid var(--accent);background:var(--key);color:var(--accent);font-size:12px;font-weight:700;flex-shrink:0}
.v2-act:hover{background:var(--accent);color:var(--accent-ink)}
.v2-bar.on .v2-act{border-color:var(--line);color:var(--muted)}
.v2-bar.on .v2-act:hover{background:var(--key-hover);color:var(--ink)}
.pin-input{text-align:center;letter-spacing:.35em;font-size:22px!important;font-weight:700;text-transform:uppercase;font-variant-numeric:tabular-nums}
@media (min-width:600px){.sheet-bg{align-items:center}}
/* Toggle list divider */
.subhead{margin:16px 0 8px;font-size:12px;font-weight:600;color:var(--muted)}
/* Medium / Tablet Reflow: 3-column tools grid */
@media (min-width:520px){
  .grid3{grid-template-columns:repeat(3,minmax(0,1fr))}
  .app-grid{grid-template-columns:repeat(3,minmax(0,1fr))}
}
/* Desktop / Wide Tablet Reflow: Remote docked beside active workspace */
@media (min-width:760px){
  body{padding:24px 24px 48px}
  .app{max-width:960px}
  .tabs{position:static;background:transparent;border-top:none;padding:0;margin-bottom:16px;max-width:520px;grid-template-columns:repeat(4,1fr);gap:6px}
  .tab{border-color:var(--line);background:var(--surface);font-size:12.5px;padding:0 6px}
  #t1{display:none}
  .layout{display:grid;grid-template-columns:360px minmax(0,1fr);gap:24px;align-items:start}
  #p1{display:block!important;position:sticky;top:24px}
}
@media (prefers-reduced-motion:reduce){
  *{transition:none!important;animation:none!important}
}
/* Dynamic Now Playing Music Control Card */
.np-card{display:none;margin:0 0 12px;padding:12px;border-radius:14px;background:linear-gradient(135deg,var(--np-bg1),var(--np-bg2));border:1px solid var(--ok-border)}
.np-card.open{display:block}
.np-top{display:flex;align-items:center;justify-content:space-between;gap:8px;margin-bottom:8px}
.np-info{min-width:0;flex:1}
.np-title{font-size:13.5px;font-weight:700;color:var(--ink);white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.np-sub{font-size:11.5px;color:var(--muted);white-space:nowrap;overflow:hidden;text-overflow:ellipsis;margin-top:2px}
.np-pill{font-size:10.5px;font-weight:700;padding:3px 8px;border-radius:999px;background:var(--ok-bg);color:var(--ok);border:1px solid var(--ok-border);flex-shrink:0}
.np-ctrls{display:grid;grid-template-columns:repeat(5,1fr);gap:6px}
.np-btn{min-height:40px;border-radius:10px;border:1px solid var(--line);background:var(--np-btn-bg);color:var(--ink);font-size:12px;font-weight:700;display:inline-flex;align-items:center;justify-content:center}
.np-btn.play{background:var(--accent);border-color:var(--accent);color:var(--accent-ink)}
.np-extra{display:grid;grid-template-columns:1fr 1fr;gap:6px;margin-top:6px}
.np-btn.sm{min-height:34px;font-size:11.5px}
.np-btn.on{border-color:var(--info);color:var(--info-ink);background:var(--info-bg)}
/* Dynamic Live TV Channel Switcher Card & Modal */
.tv-bar{display:none;margin:0 0 10px;padding:10px 12px;border-radius:14px;background:linear-gradient(135deg,var(--tv-bg1),var(--tv-bg2));border:1px solid var(--info-border);align-items:center;justify-content:space-between;gap:10px}
.tv-bar.open{display:flex}
.tv-bar-info{min-width:0;flex:1}
.tv-bar-title{font-size:12.5px;font-weight:800;color:var(--info-ink);display:flex;align-items:center;gap:6px}
.tv-bar-dot{width:8px;height:8px;border-radius:50%;background:var(--info);box-shadow:0 0 8px var(--info);flex-shrink:0}
.tv-bar-sub{font-size:11.5px;color:var(--muted);margin-top:2px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.tv-bar-btn{min-height:38px;padding:0 12px;border-radius:10px;border:1px solid var(--info);background:var(--info-bg);color:var(--info-btn-ink);font-size:12px;font-weight:800;flex-shrink:0}
.ch-cats{display:flex;gap:6px;overflow-x:auto;padding:6px 0 4px;scrollbar-width:none}
.ch-cats::-webkit-scrollbar{display:none}
.ch-cat{white-space:nowrap;min-height:34px;padding:4px 12px;border-radius:999px;border:1px solid var(--line);background:var(--bg);color:var(--muted);font-size:11.5px;font-weight:700;flex-shrink:0;display:inline-flex;align-items:center;gap:5px}
.ch-cat.on{border-color:var(--info);background:var(--info-bg);color:var(--info-ink)}
.ch-cat small{font-size:10px;opacity:.78;font-weight:600}
.ch-src{min-height:42px;flex-direction:column;align-items:flex-start;justify-content:center;gap:0;border-radius:11px;padding:5px 11px;line-height:1.15}
.ch-src small{display:block;font-size:9.5px;font-weight:600;opacity:.8;margin-top:1px}
.ch-list{max-height:54vh;overflow-y:auto;display:flex;flex-direction:column;gap:7px;margin-top:6px}
.ch-item{display:flex;align-items:center;gap:11px;padding:10px 12px;border-radius:12px;border:1px solid var(--line);background:var(--bg);color:var(--ink);text-align:left;width:100%}
.ch-item:hover,.ch-item:active{border-color:var(--info);background:var(--info-bg)}
.ch-logo{width:62px;height:40px;border-radius:9px;background:linear-gradient(135deg,#152336,#0D1522);border:1px solid rgba(255,255,255,.10);display:flex;align-items:center;justify-content:center;padding:4px 6px;flex-shrink:0;overflow:hidden;position:relative}
.ch-logo.light{background:linear-gradient(135deg,rgba(236,244,254,.94),rgba(216,230,248,.90));border-color:rgba(148,163,184,.35)}
.ch-logo img{max-width:100%;max-height:100%;object-fit:contain;display:block}
.ch-logo .ch-fb{font-size:11px;font-weight:800;color:#7DD3FC;letter-spacing:.03em;text-align:center;line-height:1.1}
.ch-logo.light .ch-fb{color:#0F172A}
.ch-meta{min-width:0;flex:1}
.ch-meta strong{display:flex;align-items:center;gap:5px;font-size:13.5px;color:var(--ink);white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.ch-meta .ch-fav{color:var(--accent);font-size:12px;flex-shrink:0}
.ch-epg{display:block;font-size:11.5px;color:var(--info-ink);white-space:nowrap;overflow:hidden;text-overflow:ellipsis;margin-top:2px;font-weight:600}
.ch-next{display:block;font-size:10.5px;color:var(--muted);white-space:nowrap;overflow:hidden;text-overflow:ellipsis;margin-top:1px}
.ch-prog{height:3px;border-radius:3px;background:var(--prog-track);margin-top:5px;overflow:hidden}
.ch-prog i{display:block;height:100%;border-radius:3px;background:linear-gradient(90deg,#38BDF8,#22D3EE)}
/* Quick Action Strip (Screenshot + Gamepad) */
.quick-util{display:grid;grid-template-columns:1fr 1fr;gap:8px;margin-bottom:10px}
.util-btn{min-height:42px;border-radius:var(--r-ctrl);border:1px solid var(--line);background:var(--key);color:var(--ink);font-size:12.5px;font-weight:700;display:inline-flex;align-items:center;justify-content:center;gap:6px;padding:0 10px}
.util-btn:hover{border-color:var(--accent);color:var(--accent)}
.util-btn.gp{border-color:var(--gp-btn-border);background:var(--gp-btn-bg);color:var(--gp-btn-ink)}
.ss-modes{display:grid;grid-template-columns:repeat(3,1fr);gap:6px;margin-top:6px}
.ss-modes .btn{min-height:36px;font-size:11.5px;padding:0 6px}
/* Fullscreen Ergonomic Gamepad Overlay */
.gp-overlay{position:fixed;inset:0;z-index:200;background:#080B12;color:var(--ink);display:none;flex-direction:column;justify-content:space-between;padding:10px 14px 12px;touch-action:none;user-select:none;-webkit-user-select:none}
.gp-overlay.open{display:flex}
.gp-top{display:grid;grid-template-columns:1fr auto 1fr;align-items:center;gap:10px}
.gp-shoulders{display:flex;gap:8px}
.gp-shoulders.right{justify-content:flex-end}
.gp-sh{min-width:68px;min-height:44px;border-radius:14px;border:1px solid #2A3548;background:#151C2C;color:#E2E8F0;font-size:13px;font-weight:800;letter-spacing:.04em;touch-action:none}
.gp-sh.pressed,.gp-key.pressed,.gp-abxy.pressed,.gp-mid.pressed{transform:scale(.94);filter:brightness(1.28);border-color:var(--accent)!important;box-shadow:0 0 18px rgba(245,158,11,.35)}
.gp-bar{display:flex;align-items:center;gap:6px}
.gp-bar button{min-height:36px;padding:0 10px;border-radius:10px;border:1px solid #2A3548;background:#111827;color:#CBD5E1;font-size:11.5px;font-weight:700}
.gp-bar button.exit{border-color:rgba(239,68,68,.55);color:#FCA5A5}
.gp-main{flex:1;display:grid;grid-template-columns:1fr auto 1fr;align-items:center;gap:12px;min-height:0;padding:8px 0}
.gp-left,.gp-right{display:flex;align-items:center;justify-content:center}
.gp-dpad{position:relative;width:196px;height:196px;border-radius:50%;background:radial-gradient(circle,#172033 0%,#0E1422 72%);border:1px solid #243047}
.gp-key{position:absolute;border:1px solid #2A3548;background:#1A2438;color:#F8FAFC;font-size:18px;font-weight:800;display:flex;align-items:center;justify-content:center;border-radius:14px;touch-action:none}
.gp-up{top:8px;left:50%;transform:translateX(-50%);width:62px;height:62px}
.gp-dn{bottom:8px;left:50%;transform:translateX(-50%);width:62px;height:62px}
.gp-lt{left:8px;top:50%;transform:translateY(-50%);width:62px;height:62px}
.gp-rt{right:8px;top:50%;transform:translateY(-50%);width:62px;height:62px}
.gp-up.pressed{transform:translateX(-50%) scale(.94)}
.gp-dn.pressed{transform:translateX(-50%) scale(.94)}
.gp-lt.pressed{transform:translateY(-50%) scale(.94)}
.gp-rt.pressed{transform:translateY(-50%) scale(.94)}
.gp-stick-wrap{display:none;position:relative;width:186px;height:186px;border-radius:50%;background:radial-gradient(circle,#172033 0%,#0E1422 72%);border:2px solid #2D3B56;touch-action:none}
.gp-stick-knob{position:absolute;left:50%;top:50%;width:72px;height:72px;margin:-36px 0 0 -36px;border-radius:50%;background:radial-gradient(circle at 35% 30%,#475569,#1E293B);border:2px solid #64748B;box-shadow:0 6px 20px rgba(0,0,0,.5);pointer-events:none}
.gp-center{display:flex;flex-direction:column;align-items:center;gap:10px}
.gp-center-row{display:flex;gap:8px}
.gp-mid{min-width:68px;min-height:40px;padding:0 12px;border-radius:999px;border:1px solid #2A3548;background:#141C2B;color:#CBD5E1;font-size:11px;font-weight:800;letter-spacing:.04em;touch-action:none}
.gp-diamond{position:relative;width:196px;height:196px;border-radius:50%;background:radial-gradient(circle,#172033 0%,#0E1422 72%);border:1px solid #243047}
.gp-abxy{position:absolute;width:62px;height:62px;border-radius:50%;border:2px solid transparent;font-size:19px;font-weight:900;display:flex;align-items:center;justify-content:center;touch-action:none}
.gp-y{top:8px;left:50%;transform:translateX(-50%);background:rgba(245,158,11,.2);border-color:#F59E0B;color:#FCD34D}
.gp-a{bottom:8px;left:50%;transform:translateX(-50%);background:rgba(34,197,94,.2);border-color:#22C55E;color:#86EFAC}
.gp-x{left:8px;top:50%;transform:translateY(-50%);background:rgba(59,130,246,.2);border-color:#3B82F6;color:#93C5FD}
.gp-b{right:8px;top:50%;transform:translateY(-50%);background:rgba(239,68,68,.2);border-color:#EF4444;color:#FCA5A5}
.gp-y.pressed,.gp-a.pressed{transform:translateX(-50%) scale(.93)}
.gp-x.pressed,.gp-b.pressed{transform:translateY(-50%) scale(.93)}
.gp-hint{text-align:center;font-size:11px;color:#64748B}
@media (orientation:portrait) and (max-width:600px){
  .gp-main{grid-template-columns:1fr 1fr;grid-template-rows:auto 1fr}
  .gp-center{grid-column:1/-1;flex-direction:row;justify-content:center}
  .gp-dpad,.gp-diamond{width:154px;height:154px}
  .gp-key,.gp-abxy{width:50px;height:50px;font-size:16px}
}
</style>
</head>
<body>
<div class="app">
  <header class="topbar">
    <div class="brand">
      <h1>CleanYourTV Remote</h1>
      <div class="brand-meta">
        <div class="status-chip" id="ramChip" role="button" tabindex="0" title="Ketuk untuk menyambungkan ulang" onclick="forceReconnect()" aria-live="polite">
          <span class="dot" aria-hidden="true"></span>
          <span id="ramText">Memuat RAM</span>
        </div>
        <p id="connMeta">Menghubungkan ke TV...</p>
      </div>
    </div>
    <div class="top-actions">
      <button type="button" class="theme-switch" id="themeSw" role="switch" aria-checked="false" aria-label="Ganti tema Light atau Dark" title="Ganti tema Light / Dark" onclick="toggleTheme()">
        <span class="ts-thumb" id="themeThumb" aria-hidden="true"></span>
      </button>
      <button type="button" class="pair-top-btn" id="pairTopBtn" onclick="openPair()">Pair TV</button>
    </div>
  </header>

  <nav class="tabs" role="tablist" aria-label="Pilih panel remote">
    <button type="button" role="tab" class="tab active" id="t1" aria-selected="true" aria-controls="p1" onclick="sw(1)">Remote</button>
    <button type="button" role="tab" class="tab" id="t3" aria-selected="false" aria-controls="p3" onclick="sw(3)">Touchpad</button>
    <button type="button" role="tab" class="tab" id="t5" aria-selected="false" aria-controls="p5" onclick="sw(5)">Aplikasi</button>
    <button type="button" role="tab" class="tab" id="t2" aria-selected="false" aria-controls="p2" onclick="sw(2)">Alat</button>
    <button type="button" class="tab" id="t4" onclick="openGamepad()">Gamepad</button>
  </nav>

  <main class="layout">
    <!-- PANEL 1: PHYSICAL HARDWARE REMOTE -->
    <section class="pane active" id="p1" role="tabpanel" aria-labelledby="t1">
      <div class="chassis">
        <div class="v2-bar" id="v2Bar">
          <span class="v2-state"><span class="v2-dot" aria-hidden="true"></span><span id="v2Txt">Remote Penuh: Belum dipasangkan</span></span>
          <button type="button" class="v2-act" id="v2Btn" onclick="openPair()">Pasang PIN</button>
        </div>
        <div class="power-bar">
          <div class="pwr-group">
            <span class="pwr-label">Layar</span>
            <button type="button" class="pwr-btn standby" aria-label="Aktifkan screensaver layar TV" onclick="go('_screensaver')">
              <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" aria-hidden="true"><path d="M12 2v10"/><path d="M18.4 6.6a9 9 0 1 1-12.8 0"/></svg>
              <span>Idle</span>
            </button>
          </div>
          <span class="tx-led" id="led" aria-hidden="true"></span>
          <div class="pwr-group end">
            <span class="pwr-label">STB Box</span>
            <button type="button" class="pwr-btn box" aria-label="Buka menu daya STB" onclick="k('POWER')">
              <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" aria-hidden="true"><path d="M12 2v10"/><path d="M18.4 6.6a9 9 0 1 1-12.8 0"/></svg>
              <span>Daya</span>
            </button>
          </div>
        </div>

        <div class="quick-apps">
          <button type="button" class="qbtn" onclick="go('com.google.android.youtube.tv')">YouTube</button>
          <button type="button" class="qbtn" onclick="go('com.netflix.ninja')">Netflix</button>
          <button type="button" class="qbtn primary" onclick="go('se.hedekonsult.sparkle')">Sparkle TV</button>
          <button type="button" class="qbtn" onclick="go('com.vidio.android.tv')">Vidio</button>
        </div>

        <div class="media-row" role="group" aria-label="Kontrol media">
          <button type="button" class="mbtn" aria-label="Bisukan suara" onclick="vol('mute')">
            <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M11 5L6 9H2v6h4l5 4V5z"/><line x1="23" y1="9" x2="17" y2="15"/><line x1="17" y1="9" x2="23" y2="15"/></svg>
          </button>
          <button type="button" class="mbtn" aria-label="Track sebelumnya" onclick="med('prev')">
            <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><polygon points="19 20 9 12 19 4 19 20"/><line x1="5" y1="19" x2="5" y2="5"/></svg>
          </button>
          <button type="button" class="mbtn" aria-label="Putar atau jeda" onclick="med('playpause')">
            <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><polygon points="6 4 14 12 6 20 6 4"/><line x1="16" y1="5" x2="16" y2="19"/><line x1="20" y1="5" x2="20" y2="19"/></svg>
          </button>
          <button type="button" class="mbtn" aria-label="Track berikutnya" onclick="med('next')">
            <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><polygon points="5 4 15 12 5 20 5 4"/><line x1="19" y1="5" x2="19" y2="19"/></svg>
          </button>
        </div>

        <div class="quick-util" role="group" aria-label="Screenshot dan Gamepad">
          <button type="button" class="util-btn" id="ssQuickBtn" onclick="takeScreenshot()">&#128247; Screenshot TV</button>
          <button type="button" class="util-btn gp" onclick="openGamepad()">&#127918; Gamepad</button>
        </div>

        <div class="tv-bar" id="liveTvBar" aria-live="polite">
          <div class="tv-bar-info">
            <div class="tv-bar-title"><span class="tv-bar-dot" aria-hidden="true"></span><span id="liveTvAppLbl">Sparkle TV Aktif</span></div>
            <div class="tv-bar-sub">Ketuk untuk pilih &amp; pindah siaran TV langsung</div>
          </div>
          <button type="button" class="tv-bar-btn" onclick="openTvChannels()">Daftar Siaran</button>
        </div>

        <div class="np-card" id="npCard" aria-live="polite">
          <div class="np-top">
            <div class="np-info">
              <div class="np-title" id="npTitle">Now Playing Hub</div>
              <div class="np-sub" id="npSub">Musik aktif di TV</div>
            </div>
            <span class="np-pill" id="npBadge">MUSIK</span>
          </div>
          <div class="np-ctrls">
            <button type="button" class="np-btn" aria-label="Lagu sebelumnya" onclick="med('prev')">&#9198;</button>
            <button type="button" class="np-btn" aria-label="Mundur 10 detik" onclick="med('rew')">-10d</button>
            <button type="button" class="np-btn play" id="npPlayBtn" aria-label="Putar atau jeda" onclick="med('playpause')">&#9199;</button>
            <button type="button" class="np-btn" aria-label="Maju 10 detik" onclick="med('ff')">+10d</button>
            <button type="button" class="np-btn" aria-label="Lagu berikutnya" onclick="med('next')">&#9197;</button>
          </div>
          <div class="np-extra">
            <button type="button" class="np-btn sm" id="npMvBtn" onclick="med('toggle_mv')">Mode MV / Lirik</button>
            <button type="button" class="np-btn sm" id="npHubBtn" onclick="toggleNpHub()">Tutup Hub</button>
          </div>
        </div>

        <div class="dpad-area" role="group" aria-label="Navigasi arah TV">
          <button type="button" class="corner c-tl" aria-label="Setelan TV" onclick="k('SETTINGS')">
            <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="12" cy="12" r="3"/><path d="M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 1 1-2.83 2.83l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 1 1-4 0v-.09a1.65 1.65 0 0 0-1-1.51 1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 1 1-2.83-2.83l.06-.06a1.65 1.65 0 0 0 .33-1.82 1.65 1.65 0 0 0-1.51-1H3a2 2 0 1 1 0-4h.09a1.65 1.65 0 0 0 1.51-1 1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 1 1 2.83-2.83l.06.06a1.65 1.65 0 0 0 1.82.33H9a1.65 1.65 0 0 0 1-1.51V3a2 2 0 1 1 4 0v.09a1.65 1.65 0 0 0 1 1.51 1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 1 1 2.83 2.83l-.06.06a1.65 1.65 0 0 0-.33 1.82V9c.2.6.75 1 1.51 1H21a2 2 0 1 1 0 4h-.09a1.65 1.65 0 0 0-1.51 1z"/></svg>
          </button>
          <button type="button" class="corner c-tr" aria-label="Buka Control Center" onclick="k('CC')">
            <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" aria-hidden="true"><line x1="4" y1="7" x2="20" y2="7"/><line x1="4" y1="12" x2="20" y2="12"/><line x1="4" y1="17" x2="20" y2="17"/></svg>
          </button>
          <div class="ring">
            <button type="button" class="dir d-up" aria-label="Atas" onclick="k('UP')">
              <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><polyline points="18 15 12 9 6 15"/></svg>
            </button>
            <button type="button" class="dir d-dn" aria-label="Bawah" onclick="k('DOWN')">
              <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><polyline points="6 9 12 15 18 9"/></svg>
            </button>
            <button type="button" class="dir d-lt" aria-label="Kiri" onclick="k('LEFT')">
              <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><polyline points="15 18 9 12 15 6"/></svg>
            </button>
            <button type="button" class="dir d-rt" aria-label="Kanan" onclick="k('RIGHT')">
              <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><polyline points="9 18 15 12 9 6"/></svg>
            </button>
            <button type="button" class="ok" aria-label="Pilih OK" onclick="k('OK')">OK</button>
          </div>
          <button type="button" class="corner c-bl" aria-label="Kembali" onclick="k('BACK')">
            <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><polyline points="15 18 9 12 15 6"/></svg>
          </button>
          <button type="button" class="corner c-br" aria-label="Beranda" onclick="k('HOME')">
            <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M3 10.5L12 3l9 7.5"/><path d="M5 10v10h14V10"/></svg>
          </button>
        </div>

        <div class="rockers">
          <div class="rocker" role="group" aria-label="Volume">
            <button type="button" aria-label="Besarkan volume" onclick="vol('up')">+</button>
            <div class="r-lbl">VOL</div>
            <button type="button" aria-label="Kecilkan volume" onclick="vol('down')">-</button>
          </div>
          <div class="rocker" role="group" aria-label="Channel">
            <button type="button" aria-label="Channel berikutnya" onclick="k('CH_UP')">+</button>
            <div class="r-lbl">CH</div>
            <button type="button" aria-label="Channel sebelumnya" onclick="k('CH_DOWN')">-</button>
          </div>
        </div>

        <div class="ai-pair" role="group" aria-label="Asisten suara TV">
          <button type="button" class="assist-btn" aria-label="Ketik atau bicara ke Gemini AI di TV" onclick="openCmd('gemini')">
            <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M12 1a3 3 0 0 0-3 3v8a3 3 0 0 0 6 0V4a3 3 0 0 0-3-3z"/><path d="M19 10v2a7 7 0 0 1-14 0v-2"/><line x1="12" y1="19" x2="12" y2="23"/></svg>
            <span>Gemini AI</span>
          </button>
          <button type="button" class="assist-btn g-assist" aria-label="Ketik atau bicara ke Asisten Google di TV" onclick="openCmd('assistant')">
            <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="12" cy="12" r="9"/><path d="M12 7v10M8.5 9.5v5M15.5 9.5v5"/></svg>
            <span>Asisten Google</span>
          </button>
        </div>

        <div class="numpad" role="group" aria-label="Tombol angka">
          <button type="button" class="num" onclick="k('1')">1</button>
          <button type="button" class="num" onclick="k('2')">2</button>
          <button type="button" class="num" onclick="k('3')">3</button>
          <button type="button" class="num" onclick="k('4')">4</button>
          <button type="button" class="num" onclick="k('5')">5</button>
          <button type="button" class="num" onclick="k('6')">6</button>
          <button type="button" class="num" onclick="k('7')">7</button>
          <button type="button" class="num" onclick="k('8')">8</button>
          <button type="button" class="num" onclick="k('9')">9</button>
          <button type="button" class="num fn" aria-label="Tambah pengingat TV" onclick="openCmd('reminder')">Jadwal</button>
          <button type="button" class="num" onclick="k('0')">0</button>
          <button type="button" class="num fn" aria-label="Hapus karakter" onclick="k('DEL')">Hapus</button>
        </div>
        <p class="foot-note">Kontrol lokal via Wi-Fi. Tanpa server cloud.</p>
      </div>
    </section>

    <div id="rightCol">
      <!-- PANEL 3: TOUCHPAD & MOUSE -->
      <section class="pane" id="p3" role="tabpanel" aria-labelledby="t3">
        <div class="section">
          <div class="sec-head">
            <h2>Touchpad Kursor TV</h2>
            <span class="sec-meta">Lokal LAN</span>
          </div>
          <p class="sec-desc">Geser di area bawah untuk menggerakkan kursor, ketuk sekali untuk klik kiri.</p>
          <div class="pad" id="mpad" role="application" aria-label="Area touchpad kursor TV">
            <strong>Area Geser Kursor</strong>
            <span>Ketuk sekali untuk klik kiri</span>
          </div>
          <div class="grid2" style="margin-bottom:8px">
            <button type="button" class="btn primary" onclick="mClick()">Klik Kiri</button>
            <button type="button" class="btn" onclick="mLong()">Klik Tahan</button>
          </div>
          <div class="grid3">
            <button type="button" class="btn" onclick="mScr('up')">Scroll Atas</button>
            <button type="button" class="btn" onclick="mScr('down')">Scroll Bawah</button>
            <button type="button" class="btn" onclick="mScr('left')">Geser Kiri</button>
            <button type="button" class="btn" onclick="mScr('right')">Geser Kanan</button>
            <button type="button" class="btn" id="cursorBtn" aria-pressed="true" onclick="mToggle()">Kursor: Tampil</button>
            <button type="button" class="btn" onclick="k('BACK')">Kembali</button>
          </div>
          <div class="slider-row">
            <label for="mSpd">Kecepatan</label>
            <input id="mSpd" type="range" min="1" max="4" step="0.2" value="2.2">
            <output id="mSpdV" for="mSpd">2.2x</output>
          </div>
        </div>
      </section>

""";
    private static final String WEB_UI_BODY_2 = """
      <!-- PANEL 2: TOOLS, FILES, APPS & INPUTS -->
      <section class="pane" id="p2" role="tabpanel" aria-labelledby="t2">
        <div class="section">
          <div class="sec-head">
            <h2>Screenshot TV &amp; Gamepad</h2>
            <span class="sec-meta" id="ssModeBadge">Simpan: HP</span>
          </div>
          <p class="sec-desc">Ambil tangkapan layar TV langsung ke HP, barengan di STB &amp; HP, atau simpan di STB saja.</p>
          <div class="grid2">
            <button type="button" class="btn primary" onclick="takeScreenshot()">Ambil Screenshot TV</button>
            <button type="button" class="btn" onclick="openGamepad()">Buka Gamepad (Fullscreen)</button>
          </div>
          <button type="button" class="btn" style="width:100%;margin-top:8px;border-color:var(--info-border);color:var(--info-ink)" onclick="openTvChannels()">&#128250; Daftar Siaran TV (Ganti Channel)</button>
          <p class="subhead" style="margin-top:10px">Opsi Penyimpanan Screenshot</p>
          <div class="ss-modes" role="group" aria-label="Lokasi simpan screenshot">
            <button type="button" class="btn active-state" id="ssOptHp" onclick="setSsMode('hp')">HP Saja</button>
            <button type="button" class="btn" id="ssOptBoth" onclick="setSsMode('both')">HP + STB</button>
            <button type="button" class="btn" id="ssOptStb" onclick="setSsMode('stb')">STB Saja</button>
          </div>
        </div>

        <div class="section">
          <div class="sec-head">
            <h2>Kirim File &amp; Wallpaper</h2>
            <button type="button" class="btn" style="min-height:44px;padding:0 12px" onclick="loadFiles()">Muat Ulang</button>
          </div>
          <input type="file" id="fAny" multiple class="sr-only" onchange="sendFiles(this.files)">
          <input type="file" id="fWall" accept="image/*,video/*,.gif,.mp4,.webm,.mkv,.m4v" class="sr-only" onchange="sendWall(this.files[0])">
          <div class="grid2">
            <button type="button" class="btn primary" onclick="document.getElementById('fAny').click()">Kirim File / APK</button>
            <button type="button" class="btn" onclick="document.getElementById('fWall').click()">Pasang Wallpaper</button>
          </div>
          <p class="subhead" style="margin-top:10px">Opsi Instal File .APK (Sebelum Kirim)</p>
          <div class="grid2" style="margin-top:4px">
            <button type="button" class="btn active-state" id="apkKeepBtn" aria-pressed="true" onclick="setApkKeep(true)">Simpan di STB + Instal</button>
            <button type="button" class="btn" id="apkNoKeepBtn" aria-pressed="false" onclick="setApkKeep(false)">Instal Tanpa Simpan</button>
          </div>
          <div class="row" style="margin-top:8px">
            <button type="button" class="btn" id="wpAutoBtn" aria-pressed="false" style="flex:1" onclick="toggleWpAuto()">Auto Wallpaper: Mati</button>
            <button type="button" class="btn" onclick="nextWp()">Ganti</button>
          </div>
          <div class="row" style="margin-top:8px">
            <select id="wpIvSel" aria-label="Interval wallpaper otomatis" onchange="setWpInterval()">
              <option value="5">Tiap 5 Menit</option>
              <option value="15">Tiap 15 Menit</option>
              <option value="30">Tiap 30 Menit</option>
              <option value="60">Tiap 1 Jam</option>
              <option value="360">Tiap 6 Jam</option>
              <option value="1440">Tiap 24 Jam</option>
            </select>
            <button type="button" class="btn" id="wpReset" onclick="post('/api/wallpaper_clear')">Reset</button>
          </div>
          <p class="subhead" style="margin-top:10px">Sumber Wallpaper Online (0 Cache)</p>
          <div id="wpSrcBox" class="chips" style="gap:6px">
            <button type="button" class="chip" data-src="bing" aria-pressed="true" onclick="toggleWpSrc('bing')">Bing HD</button>
            <button type="button" class="chip" data-src="spotlight" aria-pressed="true" onclick="toggleWpSrc('spotlight')">Spotlight</button>
            <button type="button" class="chip" data-src="earthview" aria-pressed="true" onclick="toggleWpSrc('earthview')">Earth View</button>
            <button type="button" class="chip" data-src="wallhaven" aria-pressed="true" onclick="toggleWpSrc('wallhaven')">Wallhaven</button>
            <button type="button" class="chip" data-src="wikimedia" aria-pressed="true" onclick="toggleWpSrc('wikimedia')">Wikimedia</button>
            <button type="button" class="chip" data-src="nasa" aria-pressed="true" onclick="toggleWpSrc('nasa')">NASA</button>
            <button type="button" class="chip" data-src="picsum" aria-pressed="true" onclick="toggleWpSrc('picsum')">Picsum</button>
          </div>
          <div class="prog-wrap" id="fProg" role="status" aria-live="polite">
            <div class="prog-bar"><i id="fBar"></i></div>
            <div class="prog-text" id="fStat">Menyiapkan transfer...</div>
          </div>
          <div class="item-list" id="fList"><div class="state-msg">Memuat daftar file TV...</div></div>
        </div>

        <div class="section">
          <h2>Buka Link di Browser TV</h2>
          <form onsubmit="event.preventDefault();openWebUrl()">
            <div class="field-group">
              <label class="field-label" for="webUrl">Alamat website (tempel untuk langsung membuka di TV)</label>
              <div class="row">
                <input id="webUrl" type="url" inputmode="url" placeholder="https://contoh.com" onpaste="setTimeout(openWebUrl,90)">
                <button type="button" class="btn" onclick="pasteUrl()">Tempel</button>
                <button type="submit" class="btn primary">Buka</button>
              </div>
            </div>
          </form>

          <form onsubmit="event.preventDefault();sendYt()" style="margin-top:12px">
            <div class="field-group">
              <label class="field-label" for="yt">Cari atau putar di YouTube TV</label>
              <div class="row">
                <input id="yt" type="text" placeholder="Judul video atau link YouTube">
                <button type="submit" class="btn primary">Putar</button>
              </div>
            </div>
          </form>
        </div>

        <div class="section">
          <h2>Pintasan &amp; Pengaturan TV</h2>
          <div class="grid3">
            <button type="button" class="btn primary" onclick="k('CC')">Control Center</button>
            <button type="button" class="btn" onclick="go('_sports')">Klasemen Bola</button>
            <button type="button" class="btn" onclick="go('_movies')">Katalog Film</button>
            <button type="button" class="btn" onclick="go('_tvguide')">Jadwal TV</button>
            <button type="button" class="btn" onclick="go('_weather')">Cuaca 5 Hari</button>
            <button type="button" class="btn" onclick="go('_calendar')">Kalender Hub</button>
            <button type="button" class="btn" onclick="go('_prayer')">Jadwal Sholat</button>
            <button type="button" class="btn" onclick="go('_lyrics')">Lirik TV</button>
            <button type="button" class="btn" onclick="go('_monitor')">Monitor TV</button>
            <button type="button" class="btn" onclick="go('_recent')">Recent Apps</button>
            <button type="button" class="btn" onclick="openCmd('reminder')">Pengingat TV</button>
            <button type="button" class="btn" onclick="openCmd('gemini')">Gemini AI</button>
            <button type="button" class="btn" onclick="openCmd('assistant')">Asisten Google</button>
            <button type="button" class="btn" onclick="post('/api/boost')">Boost RAM</button>
            <button type="button" class="btn" onclick="k('SPEED_TEST')">Speed Test</button>
            <button type="button" class="btn" onclick="k('POPUP_DURATIONS')">Popup &amp; Slide</button>
            <button type="button" class="btn" onclick="post('/api/bmkg_latest')">Info BMKG</button>
            <button type="button" class="btn" onclick="go('_sleeptimer')">Sleep Timer</button>
          </div>
          <p class="subhead">Durasi Slide Widget &amp; Pre-Alert Pengingat</p>
          <div class="grid2" style="margin-top:4px">
            <select id="slMovieSel" aria-label="Slide Widget Film" onchange="saveWidgetSlides()">
              <option value="0">Film: Manual</option>
              <option value="5">Film: 5d</option>
              <option value="8">Film: 8d</option>
              <option value="10">Film: 10d</option>
              <option value="15">Film: 15d</option>
              <option value="20">Film: 20d</option>
              <option value="30">Film: 30d</option>
              <option value="60">Film: 60d</option>
            </select>
            <select id="slMonSel" aria-label="Slide Widget Monitor TV" onchange="saveWidgetSlides()">
              <option value="0">Monitor: Manual</option>
              <option value="5">Monitor: 5d</option>
              <option value="9">Monitor: 9d</option>
              <option value="12">Monitor: 12d</option>
              <option value="15">Monitor: 15d</option>
              <option value="20">Monitor: 20d</option>
              <option value="30">Monitor: 30d</option>
              <option value="60">Monitor: 60d</option>
            </select>
            <select id="slPrayerSel" aria-label="Slide Widget Sholat (4 Slide)" onchange="saveWidgetSlides()">
              <option value="0">Sholat 4-Slide: Manual</option>
              <option value="5">Sholat 4-Slide: 5d</option>
              <option value="8">Sholat 4-Slide: 8d</option>
              <option value="10">Sholat 4-Slide: 10d</option>
              <option value="15">Sholat 4-Slide: 15d</option>
              <option value="20">Sholat 4-Slide: 20d</option>
              <option value="30">Sholat 4-Slide: 30d</option>
              <option value="45">Sholat 4-Slide: 45d</option>
              <option value="60">Sholat 4-Slide: 60d</option>
            </select>
            <select id="preMinSel" aria-label="Pre-Alert Pengingat TV" onchange="savePreMin()">
              <option value="0">Pre-Alert: Off</option>
              <option value="1">H-1 Menit</option>
              <option value="2">H-2 Menit</option>
              <option value="3">H-3 Menit</option>
              <option value="5">H-5 Menit</option>
              <option value="10">H-10 Menit</option>
              <option value="15">H-15 Menit</option>
              <option value="30">H-30 Menit</option>
              <option value="60">H-60 Menit</option>
            </select>
            <select id="ambSecSel" aria-label="Durasi Ambient Musik Now Playing Hub" style="grid-column:1/-1" onchange="saveAmbSec()">
              <option value="0">Ambient Musik Now Playing Hub: Mati</option>
              <option value="15">Ambient Musik Now Playing Hub: 15 Detik</option>
              <option value="30">Ambient Musik Now Playing Hub: 30 Detik</option>
              <option value="45">Ambient Musik Now Playing Hub: 45 Detik</option>
              <option value="60">Ambient Musik Now Playing Hub: 60 Detik</option>
              <option value="90">Ambient Musik Now Playing Hub: 90 Detik</option>
              <option value="120">Ambient Musik Now Playing Hub: 2 Menit</option>
              <option value="180">Ambient Musik Now Playing Hub: 3 Menit</option>
              <option value="300">Ambient Musik Now Playing Hub: 5 Menit</option>
              <option value="600">Ambient Musik Now Playing Hub: 10 Menit</option>
            </select>
          </div>
          <p class="subhead">Sakelar Otomatis</p>
          <div class="grid2">
            <button type="button" class="btn" id="lsBtn" aria-pressed="false" onclick="post('/api/livescore_toggle')">Live Score: Memuat</button>
            <button type="button" class="btn" id="bmkgBtn" aria-pressed="false" onclick="post('/api/bmkg_toggle')">BMKG: Memuat</button>
            <button type="button" class="btn" id="ambBtn" aria-pressed="false" onclick="post('/api/ambient_toggle')">Ambient: Memuat</button>
            <button type="button" class="btn" id="acBtn" aria-pressed="false" onclick="post('/api/autoclean_toggle')">AutoClean: Memuat</button>
            <button type="button" class="btn" id="glassBtn" aria-pressed="false" onclick="post('/api/glass_mode')">Glass: Memuat</button>
            <button type="button" class="btn" id="perfBtn" aria-pressed="false" onclick="post('/api/perf_mode')">Performa: Memuat</button>
            <button type="button" class="btn" id="trimBtn" aria-pressed="false" onclick="post('/api/auto_trim_toggle')">Trim RAM: Memuat</button>
            <button type="button" class="btn" id="motionBtn" aria-pressed="true" onclick="post('/api/motion_toggle')">Animasi: Memuat</button>
            <button type="button" class="btn" id="autoKbBtn" aria-pressed="true" style="grid-column:1/-1" onclick="toggleAutoKb()">Auto Keyboard HP (Search TV): Aktif</button>
          </div>
          <p class="subhead">Sistem &amp; Tampilan</p>
          <div class="grid3">
            <button type="button" class="btn" onclick="k('LAUNCHER_MENU')">Menu Home</button>
            <button type="button" class="btn" onclick="k('APP_LIBRARY')">Pustaka App</button>
            <button type="button" class="btn" onclick="k('QR_DIALOG')">QR TV</button>
            <button type="button" class="btn" onclick="k('CHANNEL_SOURCES')">Saluran TV</button>
            <button type="button" class="btn" onclick="k('LIVESCORE_FILTER')">Filter Bola</button>
            <button type="button" class="btn" onclick="k('LOCATION_DIALOG')">Lokasi di TV</button>
            <button type="button" class="btn" onclick="post('/api/livescore_test')">Tes Skor</button>
            <button type="button" class="btn" onclick="post('/api/prayer_test')">Tes Sholat</button>
            <button type="button" class="btn" onclick="go('_screensaver')">Screensaver</button>
            <button type="button" class="btn" onclick="go('_wifi')">Wi-Fi</button>
            <button type="button" class="btn" onclick="go('_bluetooth')">Bluetooth</button>
            <button type="button" class="btn" onclick="go('_storage')">Penyimpanan</button>
            <button type="button" class="btn" onclick="go('_settings')">Setelan TV</button>
            <button type="button" class="btn" onclick="go('_launcher_settings')">Setelan UI</button>
            <button type="button" class="btn" onclick="k('RECENTS')">Aplikasi Baru</button>
          </div>
        </div>

        <div class="section" id="chSrcSec">
          <div class="sec-head">
            <h2>Sumber Channel Beranda</h2>
            <div style="display:flex;align-items:center;gap:8px">
              <span class="sec-meta" id="chSrcMeta">Memuat</span>
              <button type="button" class="btn" style="min-height:36px;padding:0 10px;font-size:12px" onclick="loadChannelSources(true)">Muat Ulang</button>
            </div>
          </div>
          <p class="sec-desc">Aktif/nonaktif aplikasi channel di Beranda TV, ubah urutan, dan atur jumlah kartu.</p>
          <p class="subhead" style="margin-top:4px">Sparkle TV Terbaru (kartu di Beranda &amp; Recent)</p>
          <div class="seg-row c4" id="spLimRow">
            <button type="button" class="seg-btn" data-sp="20" aria-pressed="false" onclick="setSparkleLimit(20)">20</button>
            <button type="button" class="seg-btn" data-sp="30" aria-pressed="true" onclick="setSparkleLimit(30)">30</button>
            <button type="button" class="seg-btn" data-sp="40" aria-pressed="false" onclick="setSparkleLimit(40)">40</button>
            <button type="button" class="seg-btn" data-sp="50" aria-pressed="false" onclick="setSparkleLimit(50)">50</button>
          </div>
          <p class="subhead" style="margin-top:4px">Channel Aplikasi Lain (Netflix, Vidio, Spotify, Nuvio, dll.)</p>
          <div class="seg-row c3" id="othLimRow">
            <button type="button" class="seg-btn" data-oth="12" aria-pressed="false" onclick="setOtherLimit(12)">12</button>
            <button type="button" class="seg-btn" data-oth="20" aria-pressed="true" onclick="setOtherLimit(20)">20</button>
            <button type="button" class="seg-btn" data-oth="30" aria-pressed="false" onclick="setOtherLimit(30)">30</button>
          </div>
          <div class="item-list" id="chSrcList"><div class="state-msg">Memuat daftar sumber channel TV...</div></div>
        </div>

        <div class="section">
          <div class="sec-head">
            <h2>Lokasi TV</h2>
            <span class="sec-meta" id="locBadge">Memuat</span>
          </div>
          <p class="sec-desc" id="locInfo">Memuat lokasi saat ini untuk cuaca, sholat, dan BMKG...</p>
          <button type="button" class="btn" id="locAutoBtn" aria-pressed="false" style="width:100%;margin-bottom:10px" onclick="post('/api/location_auto')">Gunakan Lokasi Otomatis (GPS / STB)</button>
          <form onsubmit="event.preventDefault();setLocManual()">
            <div class="field-group">
              <label class="field-label" for="locQ">Setel kota manual</label>
              <div class="row">
                <input id="locQ" type="text" placeholder="Contoh: Medan, Bandung">
                <button type="submit" class="btn primary">Simpan</button>
              </div>
            </div>
          </form>
        </div>

        <div class="section">
          <div class="sec-head">
            <h2>Bahasa Launcher &amp; Start on Boot</h2>
            <span class="sec-meta" id="bootBadge">Memuat</span>
          </div>
          <div class="field-group" style="margin-bottom:12px">
            <label class="field-label" for="langSel">Bahasa tampilan launcher TV</label>
            <div class="row">
              <select id="langSel">
                <option value="">Ikuti Sistem / Theme (Auto)</option>
                <option value="in">Bahasa Indonesia</option>
                <option value="en">English</option>
                <option value="ms">Bahasa Melayu</option>
                <option value="ar">العربية (Arabic)</option>
                <option value="ja">日本語 (Japanese)</option>
                <option value="ko">한국어 (Korean)</option>
                <option value="zh-CN">中文 (Mandarin)</option>
                <option value="vi">Tiếng Việt</option>
              </select>
              <button type="button" class="btn primary" onclick="saveLang()">Terapkan</button>
            </div>
          </div>
          <div class="field-group">
            <label class="field-label" for="bootSel">Start on Boot (aplikasi saat TV menyala)</label>
            <div class="row">
              <select id="bootSel">
                <option value="">Mati (Tetap di Beranda)</option>
              </select>
              <button type="button" class="btn primary" onclick="saveBoot()">Simpan</button>
            </div>
          </div>
          <button type="button" class="btn" id="bootResetBtn" style="width:100%;margin-top:8px" onclick="resetBoot()">Ikuti Default Tema (Reset)</button>
        </div>

        <div class="section">
          <h2>Pengingat Tayangan &amp; Pesan Layar</h2>
          <form onsubmit="event.preventDefault();addRem()">
            <div class="field-group">
              <label class="field-label" for="rm">Tambah pengingat (jam, judul, dan channel)</label>
              <div class="row">
                <input id="rm" type="text" placeholder="19:30 Berita Malam di TVRI">
                <button type="submit" class="btn primary">Setel</button>
              </div>
            </div>
          </form>
          <div class="item-list" id="rems"><div class="state-msg">Memuat pengingat...</div></div>

          <form onsubmit="event.preventDefault();sendMsg()" style="margin-top:14px">
            <div class="field-group">
              <label class="field-label" for="nt">Kirim pesan banner ke layar TV</label>
              <div class="row">
                <input id="nt" type="text" placeholder="Contoh: Makan malam siap">
                <button type="submit" class="btn primary">Kirim</button>
              </div>
            </div>
          </form>
        </div>
      </section>

      <!-- PANEL 5: INSTALLED STB APPS (DEDICATED TAB) -->
      <section class="pane" id="p5" role="tabpanel" aria-labelledby="t5">
        <div class="section">
          <div class="sec-head">
            <h2>Aplikasi Terpasang di STB</h2>
            <div style="display:flex;align-items:center;gap:8px">
              <span class="sec-meta" id="appCnt">Memuat</span>
              <button type="button" class="btn" style="min-height:36px;padding:0 10px;font-size:12px" onclick="loadApps()">Muat Ulang</button>
            </div>
          </div>
          <p class="sec-desc">Tap nama aplikasi untuk membuka · ⓘ Info · ✕ Uninstall (adaptif untuk aplikasi pengguna).</p>
          <div class="field-group">
            <label class="field-label" for="appQ">Cari aplikasi</label>
            <input id="appQ" type="search" placeholder="Nama atau paket aplikasi" oninput="renderApps()">
          </div>
          <div class="app-grid" id="apps"><div class="state-msg" style="grid-column:1/-1">Memuat daftar aplikasi STB...</div></div>
        </div>
      </section>
    </div>
  </main>
</div>
<div class="sheet-bg" id="cmdBg" role="dialog" aria-modal="true" aria-labelledby="cmdTitle" onclick="if(event.target===this)closeCmd()">
  <div class="sheet">
    <div class="sheet-head">
      <h3 id="cmdTitle">Gemini AI di TV</h3>
      <button type="button" class="sheet-close" aria-label="Tutup" onclick="closeCmd()">
        <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" aria-hidden="true"><line x1="18" y1="6" x2="6" y2="18"/><line x1="6" y1="6" x2="18" y2="18"/></svg>
      </button>
    </div>
    <p class="sheet-desc" id="cmdDesc">Ketik atau ucapkan perintah langsung dari HP ke TV.</p>
    <form onsubmit="event.preventDefault();submitCmd()">
      <div class="row">
        <input id="cmdIn" type="text" autocomplete="off" placeholder="Ketik perintah...">
        <button type="button" class="mic-btn" id="cmdMic" aria-label="Bicara lewat mikrofon HP" aria-pressed="false" onclick="toggleMic()">
          <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M12 1a3 3 0 0 0-3 3v8a3 3 0 0 0 6 0V4a3 3 0 0 0-3-3z"/><path d="M19 10v2a7 7 0 0 1-14 0v-2"/><line x1="12" y1="19" x2="12" y2="23"/></svg>
        </button>
      </div>
      <div class="field-group" style="margin-top:8px">
        <label class="field-label" for="cmdLang">Bahasa Suara</label>
        <select id="cmdLang" onchange="saveVoiceLang()" style="width:100%;min-height:42px;background:var(--bg);color:var(--ink);border:1px solid var(--line);border-radius:10px;padding:0 10px;font-size:14px">
          <option value="auto">Auto / Campuran (ID + EN)</option>
          <option value="id-ID">Bahasa Indonesia (id-ID)</option>
          <option value="en-US">English US (en-US)</option>
          <option value="en-GB">English UK (en-GB)</option>
          <option value="ms-MY">Bahasa Melayu (ms-MY)</option>
          <option value="ar-SA">العربية / Arab (ar-SA)</option>
          <option value="ja-JP">日本語 / Jepang (ja-JP)</option>
          <option value="ko-KR">한국어 / Korea (ko-KR)</option>
          <option value="zh-CN">中文 / Mandarin (zh-CN)</option>
        </select>
      </div>
      <div class="sheet-note" id="cmdNote" role="status" aria-live="polite"></div>
      <div class="chips" id="cmdChips"></div>
      <div class="sheet-foot">
        <button type="button" class="btn" id="cmdOpenTv" onclick="triggerTvVoice()">Aktifkan Suara TV + Mic HP</button>
        <button type="submit" class="btn primary" id="cmdSend">Kirim ke TV</button>
      </div>
    </form>
  </div>
</div>
<div class="sheet-bg" id="pairBg" role="dialog" aria-modal="true" aria-labelledby="pairTitle" onclick="if(event.target===this)closePair()">
  <div class="sheet">
    <div class="sheet-head">
      <h3 id="pairTitle">Pairing Remote TV Penuh (PIN)</h3>
      <button type="button" class="sheet-close" aria-label="Tutup" onclick="closePair()">
        <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" aria-hidden="true"><line x1="18" y1="6" x2="6" y2="18"/><line x1="6" y1="6" x2="18" y2="18"/></svg>
      </button>
    </div>
    <p class="sheet-desc" id="pairDesc">Aktifkan Remote Android TV v2 resmi (port 6466/6467) agar D-pad, OK, CH, angka, dan ketik teks berjalan di 100% aplikasi (Netflix, YouTube, Vidio, Sparkle TV, dll.).</p>
    <form onsubmit="event.preventDefault();submitPin()">
      <div class="field-group">
        <label class="field-label" id="pinLbl" for="pinIn">Kode PIN di layar TV (0-9, A-F)</label>
        <input id="pinIn" class="pin-input" type="text" maxlength="6" autocomplete="off" autocapitalize="characters" placeholder="A1B2">
      </div>
      <div class="sheet-note" id="pairNote" role="status" aria-live="polite"></div>
      <div class="sheet-foot" style="margin-top:14px">
        <button type="button" class="btn" id="pairStartBtn" onclick="startPair()">Tampilkan PIN</button>
        <button type="submit" class="btn primary" id="pairOkBtn">Pasangkan</button>
      </div>
      <div class="row" style="margin-top:8px">
        <button type="button" class="btn danger" id="pairResetBtn" style="flex:1;display:none" onclick="resetPair()">Putus / Reset Pairing</button>
      </div>
    </form>
  </div>
</div>
<div class="sheet-bg" id="kbBg" role="dialog" aria-modal="true" aria-labelledby="kbTitle" onclick="if(event.target===this)closeKb()">
  <div class="sheet">
    <div class="sheet-head">
      <h3 id="kbTitle">Keyboard HP &rarr; TV</h3>
      <button type="button" class="sheet-close" aria-label="Tutup" onclick="closeKb()">
        <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" aria-hidden="true"><line x1="18" y1="6" x2="6" y2="18"/><line x1="6" y1="6" x2="18" y2="18"/></svg>
      </button>
    </div>
    <p class="sheet-desc" id="kbDesc">Kolom pencarian terdeteksi di TV. Ketik di HP lalu tekan Kirim &amp; Cari.</p>
    <form onsubmit="event.preventDefault();sendKb(true)">
      <div class="row">
        <input id="kbIn" type="text" autocomplete="off" placeholder="Ketik teks untuk TV..." oninput="onKbInput()">
        <button type="button" class="mic-btn" id="kbMic" aria-label="Suara ke TV" aria-pressed="false" onclick="toggleKbMic()">
          <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M12 1a3 3 0 0 0-3 3v8a3 3 0 0 0 6 0V4a3 3 0 0 0-3-3z"/><path d="M19 10v2a7 7 0 0 1-14 0v-2"/><line x1="12" y1="19" x2="12" y2="23"/></svg>
        </button>
      </div>
      <div class="sheet-note" id="kbNote" role="status" aria-live="polite"></div>
      <div class="sheet-foot" style="margin-top:12px">
        <button type="button" class="btn" onclick="sendKb(false)">Kirim Saja</button>
        <button type="submit" class="btn primary">Kirim &amp; Cari</button>
      </div>
      <div class="row" style="margin-top:8px">
        <button type="button" class="btn" style="flex:1" onclick="clearKb()">Hapus Teks TV</button>
        <button type="button" class="btn" style="flex:1" onclick="closeKb()">Tutup</button>
      </div>
    </form>
  </div>
</div>
<div class="sheet-bg" id="chBg" role="dialog" aria-modal="true" aria-labelledby="chTitle" onclick="if(event.target===this)closeTvChannels()">
  <div class="sheet" style="max-width:520px">
    <div class="sheet-head">
      <h3 id="chTitle">Daftar Siaran TV</h3>
      <button type="button" class="sheet-close" aria-label="Tutup" onclick="closeTvChannels()">
        <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" aria-hidden="true"><line x1="18" y1="6" x2="6" y2="18"/><line x1="6" y1="6" x2="18" y2="18"/></svg>
      </button>
    </div>
    <p class="sheet-desc" id="chMeta">Pilih Recent atau sumber siaran dari aplikasi Live TV aktif.</p>
    <div class="row">
      <input id="chQ" type="search" autocomplete="off" placeholder="Cari channel, kategori, atau EPG..." oninput="onChSearch()">
      <button type="button" class="btn" style="padding:0 12px" onclick="loadTvChannels(true,true)">Segarkan</button>
    </div>
    <div class="ch-cats" id="chSources" role="tablist" aria-label="Pilih sumber siaran TV"></div>
    <div class="ch-cats" id="chCats" style="display:none;padding-top:0" aria-label="Filter kategori"></div>
    <div class="ch-list" id="chList"><div class="state-msg">Memuat daftar siaran TV...</div></div>
    <button type="button" class="btn" id="chMoreBtn" style="width:100%;margin-top:8px;display:none" onclick="loadTvChannels(false,false)">Muat Lainnya</button>
  </div>
</div>
<div class="gp-overlay" id="gpOverlay" role="dialog" aria-modal="true" aria-label="Gamepad TV Fullscreen">
  <div class="gp-top">
    <div class="gp-shoulders">
      <button type="button" class="gp-sh" data-gp="L2">L2</button>
      <button type="button" class="gp-sh" data-gp="L1">L1</button>
    </div>
    <div class="gp-bar">
      <button type="button" id="gpStickToggle" onclick="toggleGpStick()">Mode: D-Pad</button>
      <button type="button" onclick="reqGpFullscreen()">&#9974; Fullscreen</button>
      <button type="button" class="exit" onclick="closeGamepad()">&#10005; Tutup</button>
    </div>
    <div class="gp-shoulders right">
      <button type="button" class="gp-sh" data-gp="R1">R1</button>
      <button type="button" class="gp-sh" data-gp="R2">R2</button>
    </div>
  </div>
  <div class="gp-main">
    <div class="gp-left">
      <div class="gp-dpad" id="gpDpadBox">
        <button type="button" class="gp-key gp-up" data-gp="UP">&#9650;</button>
        <button type="button" class="gp-key gp-dn" data-gp="DOWN">&#9660;</button>
        <button type="button" class="gp-key gp-lt" data-gp="LEFT">&#9664;</button>
        <button type="button" class="gp-key gp-rt" data-gp="RIGHT">&#9654;</button>
      </div>
      <div class="gp-stick-wrap" id="gpStickBox">
        <div class="gp-stick-knob" id="gpStickKnob"></div>
      </div>
    </div>
    <div class="gp-center">
      <div class="gp-center-row">
        <button type="button" class="gp-mid" data-gp="SELECT">SELECT</button>
        <button type="button" class="gp-mid" data-gp="START">START</button>
      </div>
      <div class="gp-center-row">
        <button type="button" class="gp-mid" data-gp="BACK">BACK</button>
        <button type="button" class="gp-mid" data-gp="HOME">HOME</button>
      </div>
      <div class="gp-hint" id="gpStatusTxt">Multi-touch &amp; Gamepad Bluetooth aktif</div>
    </div>
    <div class="gp-right">
      <div class="gp-diamond">
        <button type="button" class="gp-abxy gp-y" data-gp="Y">Y</button>
        <button type="button" class="gp-abxy gp-x" data-gp="X">X</button>
        <button type="button" class="gp-abxy gp-b" data-gp="B">B</button>
        <button type="button" class="gp-abxy gp-a" data-gp="A">A</button>
      </div>
    </div>
  </div>
</div>
<div class="toast" id="toast" role="status" aria-live="polite"></div>
""";
    private static final String WEB_UI_JS = """
<script>
var _apps=[],_appsLoaded=false,_appsErr=false,_mVis=true,_mDx=0,_mDy=0,_mTimer=null,_mLast=null,_mStart=null,_mMoved=0;
var _keyQueue=Promise.resolve(),_keyPending=0,_cmdMode='gemini',_recog=null,_recActive=false;
var _loadBusy=false,_loadFails=0,_loadGen=0,_loadAbort=null,_kbAbort=null,_kbGen=0,_postLoadTimer=null;
function fetchJson(url,opts,timeoutMs,retries){
  var left=typeof retries==='number'?retries:1;
  var extSig=opts&&opts.signal;
  function attempt(){
    var ctrl=window.AbortController?new AbortController():null;
    var timedOut=false;
    var tm=ctrl?setTimeout(function(){timedOut=true;try{ctrl.abort();}catch(e){}},timeoutMs||6000):null;
    var onExt=null;
    if(extSig&&ctrl){
      if(extSig.aborted)ctrl.abort();
      else{onExt=function(){try{ctrl.abort();}catch(e){}};extSig.addEventListener('abort',onExt,{once:true});}
    }
    var cfg=Object.assign({cache:'no-store'},opts||{});
    if(ctrl)cfg.signal=ctrl.signal;
    return fetch(url,cfg).then(function(r){
      if(!r.ok)throw new Error('HTTP '+r.status);
      return r.json();
    }).catch(function(err){
      var isHttp=err&&err.message&&err.message.indexOf('HTTP ')===0;
      if(left>0&&!isHttp&&!timedOut&&!(extSig&&extSig.aborted)&&!document.hidden){
        left--;
        return new Promise(function(res){setTimeout(res,180);}).then(attempt);
      }
      throw err;
    }).finally(function(){if(tm)clearTimeout(tm);if(extSig&&onExt)extSig.removeEventListener('abort',onExt);});
  }
  return attempt();
}
function scheduleRefresh(){
  clearTimeout(_postLoadTimer);
  _postLoadTimer=setTimeout(function(){load(false);},260);
}
function forceReconnect(){
  pulse();
  _loadGen++;
  if(_loadAbort){try{_loadAbort.abort();}catch(e){}_loadAbort=null;}
  _kbGen++;
  if(_kbAbort){try{_kbAbort.abort();}catch(e){}_kbAbort=null;}
  _kbPolling=false;
  _loadBusy=false;_loadFails=0;
  var rt=document.getElementById('ramText');if(rt)rt.textContent='Menyambung...';
  load(true);
  var p5=document.getElementById('p5'),p2=document.getElementById('p2');
  if((!_appsLoaded||_appsErr)&&(p5&&p5.classList.contains('active')))loadApps();
  if((!_chSrcLoaded)&&(p2&&p2.classList.contains('active')))loadChannelSources(false);
  if(_autoKbOn)setTimeout(pollInputFocus,400);
}
function esc(s){return String(s||'').replace(/[&<>"']/g,function(c){return {'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c];});}
function isWide(){return window.matchMedia&&window.matchMedia('(min-width:760px)').matches;}
function sw(n){
  if(isWide()&&n===1)n=3;
  [1,2,3,5].forEach(function(i){
    var p=document.getElementById('p'+i),t=document.getElementById('t'+i);
    if(p)p.classList.toggle('active',i===n);
    if(t){t.classList.toggle('active',i===n);t.setAttribute('aria-selected',i===n?'true':'false');}
  });
  if(n===2){if(!_appsLoaded)loadApps();if(!_chSrcLoaded)loadChannelSources(false);loadFiles();}
  if(n===3){post('/api/mouse/toggle','show=1',true);}
  if(n===5){if(!_appsLoaded)loadApps();}
  try{if(!isWide())window.scrollTo(0,0);}catch(e){}
}
window.addEventListener('resize',function(){
  if(isWide()&&document.getElementById('t1').classList.contains('active'))sw(3);
});
document.querySelector('.tabs').addEventListener('keydown',function(e){
  if(e.key!=='ArrowRight'&&e.key!=='ArrowLeft')return;
  var vis=[1,3,5,2].filter(function(i){var el=document.getElementById('t'+i);return el&&el.offsetParent!==null;});
  var idx=vis.indexOf(vis.find(function(i){return document.getElementById('t'+i)===document.activeElement;}));
  if(idx<0)return;
  e.preventDefault();
  var next=vis[(idx+(e.key==='ArrowRight'?1:vis.length-1))%vis.length];
  sw(next);
  document.getElementById('t'+next).focus();
});
function mFlush(){_mTimer=null;if(!_mDx&&!_mDy)return;var dx=Math.round(_mDx),dy=Math.round(_mDy);_mDx=0;_mDy=0;fetch('/api/mouse/move',{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body:'dx='+dx+'&dy='+dy}).catch(function(){});}
function mClick(){post('/api/mouse/click','',true);}
function mLong(){post('/api/mouse/longclick','');}
function mScr(d){post('/api/mouse/scroll','dir='+d,true);}
function mToggle(){_mVis=!_mVis;var b=document.getElementById('cursorBtn');if(b){b.textContent=_mVis?'Kursor: Tampil':'Kursor: Sembunyi';b.setAttribute('aria-pressed',_mVis?'true':'false');}post('/api/mouse/toggle','show='+(_mVis?'1':'0'));}
(function(){
  var p=document.getElementById('mpad'),sp=document.getElementById('mSpd'),sv=document.getElementById('mSpdV');
  if(!p)return;
  if(sp&&sv)sp.oninput=function(){sv.textContent=parseFloat(sp.value).toFixed(1)+'x';};
  function gain(){return sp?parseFloat(sp.value):2.2;}
  p.addEventListener('touchstart',function(e){if(!e.touches.length)return;p.classList.add('touching');var t=e.touches[0];_mLast={x:t.clientX,y:t.clientY};_mStart={ts:Date.now()};_mMoved=0;},{passive:false});
  p.addEventListener('touchmove',function(e){e.preventDefault();if(!e.touches.length||!_mLast)return;var t=e.touches[0],g=gain(),dx=(t.clientX-_mLast.x)*g,dy=(t.clientY-_mLast.y)*g;_mLast={x:t.clientX,y:t.clientY};_mMoved+=Math.abs(dx)+Math.abs(dy);_mDx+=dx;_mDy+=dy;if(!_mTimer)_mTimer=setTimeout(mFlush,32);},{passive:false});
  p.addEventListener('touchend',function(){p.classList.remove('touching');if(_mStart&&_mMoved<12&&(Date.now()-_mStart.ts)<260)mClick();_mLast=null;_mStart=null;});
  var md=false;
  p.addEventListener('mousedown',function(e){md=true;p.classList.add('touching');_mLast={x:e.clientX,y:e.clientY};_mStart={ts:Date.now()};_mMoved=0;});
  window.addEventListener('mousemove',function(e){if(!md||!_mLast)return;var g=gain(),dx=(e.clientX-_mLast.x)*g,dy=(e.clientY-_mLast.y)*g;_mLast={x:e.clientX,y:e.clientY};_mMoved+=Math.abs(dx)+Math.abs(dy);_mDx+=dx;_mDy+=dy;if(!_mTimer)_mTimer=setTimeout(mFlush,32);});
  window.addEventListener('mouseup',function(){if(md){p.classList.remove('touching');if(_mStart&&_mMoved<8&&(Date.now()-_mStart.ts)<260)mClick();}md=false;_mLast=null;});
})();
function pulse(){if(navigator.vibrate)navigator.vibrate(12);var l=document.getElementById('led');if(l){l.classList.add('lit');setTimeout(function(){l.classList.remove('lit');},160);}}
function tip(m,isErr){if(!m||m==='OK')return;var t=document.getElementById('toast');t.textContent=m;t.classList.toggle('err',!!isErr);t.classList.add('show');clearTimeout(window._tt);window._tt=setTimeout(function(){t.classList.remove('show');},2800);}
async function post(u,b,quiet){
  pulse();
  try{
    var j=await fetchJson(u,{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body:b||''},6000,1);
    if(_loadFails>0){_loadFails=0;scheduleRefresh();}
    if(!quiet)tip(j.msg,j.ok===false);
    if(u!=='/api/key')scheduleRefresh();
  }catch(e){tip('Tidak dapat terhubung ke TV. Periksa koneksi Wi-Fi.',true);}
}
function k(c){
  pulse();
  var q=(c==='UP'||c==='DOWN'||c==='LEFT'||c==='RIGHT'||c==='OK');
  if(_keyPending>=4)return;
  _keyPending++;
  _keyQueue=_keyQueue.then(function(){
    return fetchJson('/api/key',{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body:'code='+encodeURIComponent(c)},4500,1)
      .then(function(j){if(_loadFails>0){_loadFails=0;scheduleRefresh();}if(j.ok===false||(!q&&j.msg&&j.msg!=='OK'))tip(j.msg,j.ok===false);})
      .catch(function(){tip('Koneksi ke TV terputus sementara. Ketuk status RAM untuk sambung ulang.',true);})
      .finally(function(){_keyPending=Math.max(0,_keyPending-1);});
  });
}
function openCmd(mode){
  _cmdMode=mode||'gemini';
  stopMic();
  if(_cmdMode!=='assistant'){
    fetch('/api/focus_tv',{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body:'target='+encodeURIComponent(_cmdMode)}).catch(function(){});
  }
  var bg=document.getElementById('cmdBg'),tt=document.getElementById('cmdTitle'),dd=document.getElementById('cmdDesc'),
      inp=document.getElementById('cmdIn'),send=document.getElementById('cmdSend'),openTv=document.getElementById('cmdOpenTv'),
      chips=document.getElementById('cmdChips'),note=document.getElementById('cmdNote');
  var isRem=_cmdMode==='reminder',isAs=_cmdMode==='assistant';
  tt.textContent=isRem?'Pengingat TV':(isAs?'Asisten Google di TV':'Gemini AI di TV');
  dd.textContent=isRem?'Menu sudah terbuka di TV. Ketik atau ucapkan jam, nama tayangan, dan channel.':(isAs?'Ketik atau ucapkan pertanyaan untuk langsung dijalankan Asisten Google di TV.':'Menu sudah terbuka di TV. Ketik atau ucapkan perintah langsung dari HP.');
  inp.value='';
  inp.placeholder=isRem?'Contoh: 19:30 Berita Malam di TVRI':(isAs?'Contoh: Cuaca hari ini atau buka YouTube':'Contoh: Buka RCTI+ atau putar TVRI Sports');
  send.textContent=isRem?'Setel Pengingat':'Kirim ke TV';
  openTv.textContent=isAs?'Buka Asisten di TV + Mic HP':'Aktifkan Suara TV + Mic HP';
  var ls=document.getElementById('cmdLang');if(ls)ls.value=getVoiceLang();
  window._autoSendMic=false;
  openTv.onclick=function(){triggerTvVoice();};
  note.textContent='';note.classList.remove('err');
  var list=isRem
    ?['19:30 Berita Malam di TVRI','20:00 Film di Trans TV','21:00 Bola di Indosiar','07:00 Kartun di RCTI']
    :(isAs?['Cuaca hari ini','Jadwal bola hari ini','Berita terbaru Indonesia','Buka YouTube']
          :['Buka RCTI+','Putar TVRI Sports','Jadwal sholat hari ini','Cuaca sekarang']);
  var ch='';
  list.forEach(function(txt){ch+='<button type="button" class="chip" data-txt="'+esc(txt)+'" onclick="pickChip(this.dataset.txt)">'+esc(txt)+'</button>';});
  chips.innerHTML=ch;
  bg.classList.add('open');
  inp.focus();
  setTimeout(function(){inp.focus();},120);
}
function closeCmd(){stopMic();document.getElementById('cmdBg').classList.remove('open');}
function pickChip(txt){var el=document.getElementById('cmdIn');el.value=txt;el.focus();}
function getVoiceLang(){try{return localStorage.getItem('tv_voice_lang')||'auto';}catch(e){return 'auto';}}
function saveVoiceLang(){var s=document.getElementById('cmdLang');if(s){try{localStorage.setItem('tv_voice_lang',s.value);}catch(e){}}}
function triggerTvVoice(){
  var note=document.getElementById('cmdNote');
  var lang=getVoiceLang();
  var url=_cmdMode==='assistant'?'/api/assistant':'/api/voice_tv';
  var body=_cmdMode==='assistant'?('lang='+encodeURIComponent(lang)):('target='+encodeURIComponent(_cmdMode)+'&lang='+encodeURIComponent(lang));
  note.textContent='Mengaktifkan mode suara di TV & mikrofon HP...';note.classList.remove('err');
  fetch(url,{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body:body})
    .then(function(r){return r.json();})
    .then(function(j){tip(j.msg,j.ok===false);})
    .catch(function(){tip('Gagal menghubungi TV.',true);});
  window._autoSendMic=true;
  if(!_recActive)toggleMic();
}
function openPair(){
  var bg=document.getElementById('pairBg'),note=document.getElementById('pairNote'),rb=document.getElementById('pairResetBtn'),pd=document.getElementById('pairDesc');
  note.textContent='';note.classList.remove('err');
  if(pd&&window._rootInputReady){pd.textContent='Remote Penuh sudah AKTIF via Root Input STB (D-pad, OK, CH, angka 0-9, Back, Home, dan Gamepad berjalan di 100% aplikasi seperti Netflix, YouTube, Vidio, dan Sparkle TV tanpa perlu pairing port 6466).';}
  else if(pd&&window._v2Blocked){pd.textContent='STB ini memakai AtvRemoteService v4.6 yang menolak koneksi port 6466 dari IP STB sendiri (127.0.0.1 / IP lokal). Kontrol D-pad Web Remote otomatis memakai Mode Aksesibilitas + Touchpad Mouse. Untuk kontrol hardware langsung dari HP, gunakan juga CleanYourTV Remote APK.';}
  if(rb)rb.style.display=window._v2Paired?'inline-flex':'none';
  bg.classList.add('open');
  if(!window._v2Paired&&!window._rootInputReady)startPair();
}
function closePair(){document.getElementById('pairBg').classList.remove('open');}
async function startPair(){
  var note=document.getElementById('pairNote'),inp=document.getElementById('pinIn'),lbl=document.getElementById('pinLbl');
  note.textContent='Menghubungi TV untuk menampilkan PIN...';note.classList.remove('err');
  try{
    var r=await fetch('/api/pair/start',{method:'POST'});
    var j=await r.json();
    if(j.pinLen){window._pinLen=j.pinLen;if(lbl)lbl.textContent='Kode '+j.pinLen+' karakter di layar TV (0-9, A-F)';inp.maxLength=j.pinLen;inp.placeholder=j.pinLen===4?'A1B2':'A1B2C3';}
    note.textContent=j.msg||'';note.classList.toggle('err',j.ok===false);
    if(j.ok){inp.value='';inp.focus();}
  }catch(e){note.textContent='Gagal menghubungi TV.';note.classList.add('err');}
}
async function submitPin(){
  var inp=document.getElementById('pinIn'),note=document.getElementById('pairNote');
  var pin=(inp.value||'').trim().toUpperCase();
  var re=window._pinLen===4?/^[0-9A-F]{4}$/:/^[0-9A-F]{4,6}$/;
  if(!re.test(pin)){note.textContent='Masukkan tepat '+(window._pinLen||4)+' karakter (0-9, A-F).';note.classList.add('err');inp.focus();return;}
  note.textContent='Memverifikasi PIN dengan TV...';note.classList.remove('err');
  try{
    var r=await fetch('/api/pair/finish',{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body:'pin='+encodeURIComponent(pin)});
    var j=await r.json();
    tip(j.msg,j.ok===false);
    note.textContent=j.msg||'';note.classList.toggle('err',j.ok===false);
    if(j.ok){closePair();load();}
  }catch(e){note.textContent='Gagal mengirim PIN ke TV.';note.classList.add('err');}
}
async function resetPair(){
  await post('/api/pair/reset','');
  closePair();
}
async function submitCmd(){
  var inp=document.getElementById('cmdIn'),note=document.getElementById('cmdNote'),v=(inp.value||'').trim();
  if(!v){note.textContent='Isi perintah terlebih dahulu.';note.classList.add('err');inp.focus();return;}
  stopMic();
  note.textContent='Mengirim ke TV...';note.classList.remove('err');
  try{
    var url=_cmdMode==='reminder'?'/api/reminder':(_cmdMode==='assistant'?'/api/assistant':'/api/gemini');
    var body=_cmdMode==='reminder'?('text='+encodeURIComponent(v)):(_cmdMode==='assistant'?('q='+encodeURIComponent(v)):('prompt='+encodeURIComponent(v)));
    var r=await fetch(url,{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body:body});
    var j=await r.json();
    tip(j.msg,j.ok===false);
    if(j.ok!==false){closeCmd();load();}
    else{note.textContent=j.msg||'Gagal mengirim';note.classList.add('err');}
  }catch(e){note.textContent='Gagal terhubung ke TV.';note.classList.add('err');}
}
function stopMic(){
  _recActive=false;
  var b=document.getElementById('cmdMic');
  if(b){b.classList.remove('rec');b.setAttribute('aria-pressed','false');}
  if(_recog){try{_recog.stop();}catch(e){}_recog=null;}
}
function toggleMic(){
  var note=document.getElementById('cmdNote'),inp=document.getElementById('cmdIn'),b=document.getElementById('cmdMic');
  if(_recActive){stopMic();return;}
  var SR=window.SpeechRecognition||window.webkitSpeechRecognition;
  if(!SR||!window.isSecureContext){
    inp.focus();
    note.textContent='Chrome memblokir popup izin mikrofon di HTTP lokal. Agar popup izin muncul di browser, buka chrome://flags/#unsafely-treat-insecure-origin-as-secure lalu tambahkan '+window.location.origin+' dan relaunch Chrome (atau gunakan ikon mic di keyboard HP).';
    note.classList.remove('err');
    return;
  }
  try{
    var rec=new SR();
    _recog=rec;
    var vl=getVoiceLang();
    if(vl&&vl!=='auto')rec.lang=vl;
    rec.interimResults=true;
    rec.maxAlternatives=1;
    _recActive=true;
    b.classList.add('rec');b.setAttribute('aria-pressed','true');
    note.textContent='Mendengarkan ('+(vl==='auto'?'Auto ID/EN':vl)+')... silakan bicara.';note.classList.remove('err');
    rec.onresult=function(ev){
      var t='';
      for(var i=0;i<ev.results.length;i++){t+=ev.results[i][0].transcript;}
      inp.value=t.trim();
    };
    rec.onerror=function(){
      stopMic();
      inp.focus();
      note.textContent='Mikrofon browser tidak tersedia. Pakai ikon mic di keyboard HP.';
      note.classList.add('err');
    };
    rec.onend=function(){
      var had=_recActive&&(inp.value||'').trim().length>0;
      var auto=!!window._autoSendMic;window._autoSendMic=false;
      stopMic();
      if(had&&auto){submitCmd();}
      else if(had){note.textContent='Selesai mendengar. Periksa teks lalu tekan Kirim.';}
    };
    rec.start();
  }catch(e){
    stopMic();inp.focus();
    note.textContent='Gunakan ikon mikrofon di keyboard HP untuk bicara.';
    note.classList.remove('err');
  }
}
document.addEventListener('keydown',function(e){
  if(e.key==='Escape'){
    if(_gpOpen)closeGamepad();
    if(document.getElementById('chBg')&&document.getElementById('chBg').classList.contains('open'))closeTvChannels();
    if(document.getElementById('cmdBg').classList.contains('open'))closeCmd();
    if(document.getElementById('pairBg').classList.contains('open'))closePair();
    if(document.getElementById('kbBg').classList.contains('open'))closeKb();
  }
});
var _autoKbOn=(function(){try{return localStorage.getItem('tv_auto_kb')!=='0';}catch(e){return true;}})();
var _kbSeq=-1,_kbActive=false,_kbDirty=false,_kbPwd=false,_kbLiveTimer=null,_kbLiveBusy=false,_kbLiveNext=null,_kbPolling=false,_kbRecog=null,_kbRecOn=false;
function syncAutoKbBtn(){
  var b=document.getElementById('autoKbBtn');if(!b)return;
  b.textContent='Auto Keyboard HP (Search TV): '+(_autoKbOn?'Aktif':'Mati');
  b.classList.toggle('active-state',_autoKbOn);
  b.setAttribute('aria-pressed',_autoKbOn?'true':'false');
}
function toggleAutoKb(){
  _autoKbOn=!_autoKbOn;
  try{localStorage.setItem('tv_auto_kb',_autoKbOn?'1':'0');}catch(e){}
  syncAutoKbBtn();
  tip('Auto Keyboard HP: '+(_autoKbOn?'Aktif':'Mati'));
  if(_autoKbOn&&!_kbPolling)pollInputFocus();
}
function openKbSheet(j){
  var bg=document.getElementById('kbBg'),tt=document.getElementById('kbTitle'),dd=document.getElementById('kbDesc'),inp=document.getElementById('kbIn'),nt=document.getElementById('kbNote');
  if(!bg||!inp)return;
  _kbPwd=!!j.password;
  tt.textContent='Keyboard HP → '+(j.app||'TV');
  dd.textContent=_kbPwd
    ?'Kolom sandi terdeteksi di TV. Ketik lalu tekan Kirim & Cari.'
    :(j.hint?('⚡ Live Sync · "'+j.hint+'" — ketikan langsung tampil real-time di TV.'):'⚡ Live Sync aktif — ketikan di HP langsung tampil real-time di TV.');
  inp.type=_kbPwd?'password':'text';
  inp.value=_kbPwd?'':(j.text||'');
  inp.placeholder=j.hint||'Ketik teks untuk TV...';
  _kbDirty=false;
  clearTimeout(_kbLiveTimer);_kbLiveTimer=null;_kbLiveNext=null;
  if(nt){nt.textContent='';nt.classList.remove('err');}
  bg.classList.add('open');
  pulse();
  try{inp.focus();inp.select();}catch(e){}
  setTimeout(function(){try{inp.focus();}catch(e){}},120);
}
function onKbInput(){
  _kbDirty=true;
  if(_kbPwd)return;
  var inp=document.getElementById('kbIn');if(!inp)return;
  var val=inp.value;
  clearTimeout(_kbLiveTimer);
  _kbLiveTimer=setTimeout(function(){queueLiveKb(val);},140);
}
function queueLiveKb(val){
  _kbLiveNext=val;
  if(_kbLiveBusy)return;
  drainLiveKb();
}
async function drainLiveKb(){
  _kbLiveBusy=true;
  while(_kbLiveNext!==null){
    var v=_kbLiveNext;_kbLiveNext=null;
    try{
      var r=await fetch('/api/text',{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body:'text='+encodeURIComponent(v)+'&submit=0&live=1'});
      var j=await r.json();
      var nt=document.getElementById('kbNote');
      if(nt&&j&&j.ok){nt.textContent='⚡ Tersinkron real-time ke TV';nt.classList.remove('err');}
    }catch(e){}
  }
  _kbLiveBusy=false;
}
function closeKb(){
  stopKbMic();
  clearTimeout(_kbLiveTimer);_kbLiveTimer=null;_kbLiveNext=null;
  var bg=document.getElementById('kbBg');if(bg)bg.classList.remove('open');
  _kbDirty=false;
}
function stopKbMic(){
  _kbRecOn=false;
  var b=document.getElementById('kbMic');if(b){b.classList.remove('rec');b.setAttribute('aria-pressed','false');}
  if(_kbRecog){try{_kbRecog.stop();}catch(e){}_kbRecog=null;}
}
function toggleKbMic(){
  var inp=document.getElementById('kbIn'),nt=document.getElementById('kbNote'),b=document.getElementById('kbMic');
  if(_kbRecOn){stopKbMic();return;}
  var SR=window.SpeechRecognition||window.webkitSpeechRecognition;
  if(!SR||!window.isSecureContext){
    if(inp)inp.focus();
    if(nt){nt.textContent='Gunakan ikon mikrofon pada keyboard HP untuk mendikte teks.';nt.classList.remove('err');}
    return;
  }
  try{
    var rec=new SR();_kbRecog=rec;
    var vl=getVoiceLang();if(vl&&vl!=='auto')rec.lang=vl;
    rec.interimResults=true;rec.maxAlternatives=1;
    _kbRecOn=true;if(b){b.classList.add('rec');b.setAttribute('aria-pressed','true');}
    if(nt){nt.textContent='Mendengarkan suara...';nt.classList.remove('err');}
    rec.onresult=function(ev){var t='';for(var i=0;i<ev.results.length;i++)t+=ev.results[i][0].transcript;if(inp){inp.value=t.trim();_kbDirty=true;}};
    rec.onerror=function(){stopKbMic();if(nt){nt.textContent='Gunakan mikrofon keyboard HP.';nt.classList.add('err');}};
    rec.onend=function(){var had=_kbRecOn&&inp&&inp.value.trim().length>0;stopKbMic();if(had)sendKb(true);};
    rec.start();
  }catch(e){stopKbMic();}
}
async function sendKb(submit){
  var inp=document.getElementById('kbIn'),nt=document.getElementById('kbNote');
  var v=(inp?inp.value:'').trim();
  if(!v){if(nt){nt.textContent='Ketik teks terlebih dahulu.';nt.classList.add('err');}if(inp)inp.focus();return;}
  stopKbMic();
  clearTimeout(_kbLiveTimer);_kbLiveTimer=null;_kbLiveNext=null;
  if(nt){nt.textContent='Mengirim ke TV...';nt.classList.remove('err');}
  try{
    var r=await fetch('/api/text',{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body:'text='+encodeURIComponent(v)+'&submit='+(submit?'1':'0')});
    var j=await r.json();
    tip(j.msg,j.ok===false);
    if(j.ok!==false){closeKb();}
    else if(nt){nt.textContent=j.msg||'Gagal mengirim teks.';nt.classList.add('err');}
  }catch(e){if(nt){nt.textContent='Gagal terhubung ke TV.';nt.classList.add('err');}}
}
async function clearKb(){
  var inp=document.getElementById('kbIn');if(inp){inp.value='';_kbDirty=false;inp.focus();}
  await post('/api/text','clear=1');
}
async function pollInputFocus(){
  if(_kbPolling)return;
  _kbPolling=true;
  var myGen=++_kbGen;
  while(_autoKbOn&&!document.hidden&&myGen===_kbGen){
    try{
      var q='/api/input_focus?wait=4'+(_kbSeq>=0?('&since='+_kbSeq+'&active='+(_kbActive?1:0)):'');
      var ctrl=window.AbortController?new AbortController():null;
      _kbAbort=ctrl;
      var tm=ctrl?setTimeout(function(){try{ctrl.abort();}catch(e){}},8000):null;
      var opts={cache:'no-store'};
      if(ctrl)opts.signal=ctrl.signal;
      var r=await fetch(q,opts);
      if(tm)clearTimeout(tm);
      if(_kbAbort===ctrl)_kbAbort=null;
      if(myGen!==_kbGen)break;
      var j=await r.json();
      if(j&&j.ok){
        var first=(_kbSeq<0);
        var prevSeq=_kbSeq;
        _kbSeq=j.seq||0;
        _kbActive=!!j.active;
        var kbOpen=document.getElementById('kbBg').classList.contains('open');
        var otherOpen=document.getElementById('cmdBg').classList.contains('open')||document.getElementById('pairBg').classList.contains('open');
        if(_autoKbOn&&_kbActive&&!otherOpen&&((first&&_kbActive)||(_kbSeq>prevSeq))){
          openKbSheet(j);
        }else if(!_kbActive&&kbOpen&&!_kbDirty){
          closeKb();
        }
      }
    }catch(e){
      if(myGen!==_kbGen)break;
      _kbAbort=null;
      if(document.hidden||!_autoKbOn)break;
      await new Promise(function(res){setTimeout(res,2000);});
    }
  }
  if(myGen===_kbGen)_kbPolling=false;
}
syncAutoKbBtn();
if(_autoKbOn)setTimeout(pollInputFocus,1200);
function go(p){post('/api/launch','pkg='+encodeURIComponent(p));}
function vol(d){post('/api/volume','dir='+encodeURIComponent(d),true);}
function med(c){post('/api/media','cmd='+encodeURIComponent(c),c!=='toggle_mv'&&c!=='close_hub'&&c!=='open_hub');}
var _npHubOpen=false;
var _sunSvg='<svg width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round"><circle cx="12" cy="12" r="4.5"/><path d="M12 2v2M12 20v2M4.93 4.93l1.41 1.41M17.66 17.66l1.41 1.41M2 12h2M20 12h2M4.93 19.07l1.41-1.41M17.66 6.34l1.41-1.41"/></svg>';
var _moonSvg='<svg width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round"><path d="M21 12.79A9 9 0 1 1 11.21 3 7 7 0 0 0 21 12.79z"/></svg>';
function applyTheme(t){
  var light=(t==='light');
  document.documentElement.setAttribute('data-theme',light?'light':'dark');
  var sw=document.getElementById('themeSw'),th=document.getElementById('themeThumb');
  if(sw){sw.setAttribute('aria-checked',light?'true':'false');sw.title=light?'Mode Terang (ketuk ke Gelap)':'Mode Gelap (ketuk ke Terang)';}
  if(th)th.innerHTML=light?_sunSvg:_moonSvg;
}
function toggleTheme(){
  var cur=document.documentElement.getAttribute('data-theme')==='light'?'light':'dark';
  var next=cur==='light'?'dark':'light';
  try{localStorage.setItem('tv_remote_theme',next);}catch(e){}
  applyTheme(next);
}
applyTheme((function(){try{return localStorage.getItem('tv_remote_theme')||'dark';}catch(e){return 'dark';}})());

function toggleNpHub(){med(_npHubOpen?'close_hub':'open_hub');}
var _chOff=0,_chSearchTm=null,_chItems=[],_chMode='recent',_chSource='',_chCat='',_chSourcesList=[],_chCatsList=[],_chLoading=false,_chGen=0;
function syncLiveTvBar(j){
  var bar=document.getElementById('liveTvBar'),lbl=document.getElementById('liveTvAppLbl');
  if(!bar)return;
  var open=!!(j&&j.liveTvOpen);
  bar.classList.toggle('open',open);
  if(open&&lbl)lbl.textContent=(j.liveTvApp||'Live TV')+' Sedang Aktif';
}
function openTvChannels(){
  var bg=document.getElementById('chBg');if(!bg)return;
  bg.classList.add('open');
  loadTvChannels(true,false);
}
function closeTvChannels(){
  var bg=document.getElementById('chBg');if(bg)bg.classList.remove('open');
}
function onChSearch(){
  clearTimeout(_chSearchTm);
  _chSearchTm=setTimeout(function(){loadTvChannels(true,false);},200);
}
function selectChSource(idx){
  var s=_chSourcesList[idx];if(!s)return;
  _chMode=s.kind||'recent';
  _chSource=s.kind==='source'?(s.id||''):'';
  _chCat='';
  loadTvChannels(true,false);
}
function selectChCat(idx){
  _chCat=idx<0?'':(_chCatsList[idx]||'');
  loadTvChannels(true,false);
}
function renderChSources(sources){
  var el=document.getElementById('chSources');if(!el)return;
  _chSourcesList=sources||[];
  if(_chSourcesList.length<=1){el.style.display='none';return;}
  el.style.display='flex';
  var h='';
  _chSourcesList.forEach(function(s,idx){
    var active=(s.kind===_chMode && (s.kind!=='source' || s.id===_chSource));
    var sub=s.sub?('<small>'+esc(s.sub)+'</small>'):(s.count?('<small>'+s.count+' siaran</small>'):'');
    h+='<button type="button" class="ch-cat ch-src'+(active?' on':'')+'" onclick="selectChSource('+idx+')"><span>'+esc(s.label||'Live TV')+'</span>'+sub+'</button>';
  });
  el.innerHTML=h;
}
function renderChCats(cats){
  var el=document.getElementById('chCats');if(!el)return;
  _chCatsList=cats||[];
  if(!_chCatsList.length||_chMode==='recent'){el.style.display='none';return;}
  el.style.display='flex';
  var h='<button type="button" class="ch-cat'+(!_chCat?' on':'')+'" onclick="selectChCat(-1)">Semua</button>';
  _chCatsList.forEach(function(ct,idx){
    h+='<button type="button" class="ch-cat'+(_chCat===ct?' on':'')+'" onclick="selectChCat('+idx+')">'+esc(ct)+'</button>';
  });
  el.innerHTML=h;
}
function onChLogoErr(img){
  img.style.display='none';
  if(img.nextElementSibling)img.nextElementSibling.style.display='block';
}
async function loadTvChannels(reset,refresh){
  var box=document.getElementById('chList'),meta=document.getElementById('chMeta'),more=document.getElementById('chMoreBtn');
  var q=(document.getElementById('chQ')?document.getElementById('chQ').value:'').trim();
  if(!reset&&_chLoading)return;
  var gen=++_chGen;
  _chLoading=true;
  if(reset){
    _chOff=0;_chItems=[];
    if(box){box.scrollTop=0;box.innerHTML='<div class="state-msg">Memuat daftar siaran TV...</div>';}
    if(more){more.style.display='none';more.disabled=false;more.textContent='Muat Lainnya';}
  }else if(more){
    more.disabled=true;
    more.textContent='Memuat siaran berikutnya...';
  }
  try{
    var url='/api/tv_channels?q='+encodeURIComponent(q)+'&mode='+encodeURIComponent(_chMode)+'&source='+encodeURIComponent(_chSource)+'&cat='+encodeURIComponent(_chCat)+'&offset='+_chOff+'&limit=40'+(refresh?'&refresh=1':'');
    var j=await fetchJson(url,{},20000);
    if(gen!==_chGen)return;
    if(!j||j.ok===false){
      if(reset){if(box)box.innerHTML='<div class="state-msg err">Gagal memuat daftar siaran TV.</div>';}
      else{tip('Gagal memuat siaran lainnya. Coba lagi.',true);}
      return;
    }
    renderChSources(j.sources||[]);
    renderChCats(j.categories||[]);
    var ttl=document.getElementById('chTitle');
    if(ttl&&j.liveTvApp)ttl.textContent='Siaran · '+j.liveTvApp;
    var arr=j.channels||[];
    var startIdx=reset?0:_chItems.length;
    if(reset)_chItems=arr.slice(); else _chItems=_chItems.concat(arr);
    _chOff=_chItems.length;
    var totalMatched=j.matched||_chItems.length;
    if(meta)meta.textContent=(j.source||'Live TV')+' · '+_chItems.length+'/'+totalMatched+' siaran';
    if(!_chItems.length){
      if(box)box.innerHTML='<div class="state-msg">Belum ada siaran yang cocok di sumber ini.</div>';
    }else{
      var h='';
      arr.forEach(function(c,i){
        var idx=startIdx+i;
        var nm=c.name||'Live TV';
        var shortNm=nm.slice(0,8).toUpperCase();
        var cls=c.logoLightBg?'ch-logo light':'ch-logo';
        var logoHtml='<span class="'+cls+'">'+(c.logoUrl?('<img src="'+esc(c.logoUrl)+'" alt="" loading="lazy" decoding="async" onerror="onChLogoErr(this)"><span class="ch-fb" style="display:none">'+esc(shortNm)+'</span>'):('<span class="ch-fb">'+esc(shortNm)+'</span>'))+'</span>';
        var favHtml=c.favorite?'<span class="ch-fav" aria-label="Favorit">&#9733;</span>':'';
        var grpInfo=(c.group&&_chMode!=='recent')?c.group:'';
        var epgHtml=c.epg?('<span class="ch-epg">&#9679; '+esc(c.epg)+'</span>'):(grpInfo?('<span class="ch-next">'+esc(grpInfo)+'</span>'):'<span class="ch-next">Ketuk untuk pindah ke siaran ini</span>');
        var nextHtml=c.epgNext?('<span class="ch-next">Berikutnya: '+esc(c.epgNext)+'</span>'):((c.epg&&grpInfo)?('<span class="ch-next">'+esc(grpInfo)+'</span>'):'');
        var progHtml=(typeof c.epgProgress==='number'&&c.epgProgress>=0)?('<div class="ch-prog"><i style="width:'+Math.max(3,Math.min(100,c.epgProgress))+'%"></i></div>'):'';
        h+='<button type="button" class="ch-item" onclick="tuneChannel('+idx+')">'+logoHtml+'<span class="ch-meta"><strong>'+favHtml+esc(nm)+'</strong>'+epgHtml+nextHtml+progHtml+'</span></button>';
      });
      if(box){
        if(reset)box.innerHTML=h;
        else if(h){
          box.insertAdjacentHTML('beforeend',h);
          try{box.scrollBy({top:160,behavior:'smooth'});}catch(e){box.scrollTop+=160;}
          tip('+'+arr.length+' siaran dimuat ('+_chItems.length+'/'+totalMatched+')');
        }
      }
    }
    if(more){
      more.disabled=false;
      more.textContent='Muat Lainnya ('+_chItems.length+'/'+totalMatched+')';
      more.style.display=j.hasMore?'inline-flex':'none';
    }
  }catch(e){
    if(gen!==_chGen)return;
    if(reset){
      if(box)box.innerHTML='<div class="state-msg err">Gagal memuat daftar siaran. Periksa koneksi Wi-Fi.</div>';
    }else{
      if(more){more.disabled=false;more.textContent='Muat Lainnya (Coba Lagi)';}
      tip('Gagal memuat siaran lainnya. Periksa koneksi Wi-Fi.',true);
    }
  }finally{
    if(gen===_chGen){
      _chLoading=false;
      if(more&&more.disabled){more.disabled=false;more.textContent='Muat Lainnya';}
    }
  }
}
function tuneChannel(idx){
  var c=_chItems[idx];if(!c)return;
  pulse();
  var body='uri='+encodeURIComponent(c.uri||'')+'&tifId='+encodeURIComponent(c.tifId||-1)+'&pkg='+encodeURIComponent(c.pkg||'')+'&title='+encodeURIComponent(c.name||'');
  fetchJson('/api/tv_tune',{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body:body},6000)
    .then(function(j){tip(j.msg||('Pindah ke '+c.name),j.ok===false);})
    .catch(function(){tip('Gagal memindahkan channel TV.',true);});
}
function syncNowPlaying(j){
  var card=document.getElementById('npCard');if(!card)return;
  var open=!!(j&&j.nowPlayingHubOpen),act=!!(j&&(j.nowPlayingHubOpen||j.nowPlayingActive));
  _npHubOpen=open;
  card.classList.toggle('open',act);
  if(!act)return;
  var tt=document.getElementById('npTitle'),sb=document.getElementById('npSub'),bg=document.getElementById('npBadge'),
      pb=document.getElementById('npPlayBtn'),mv=document.getElementById('npMvBtn'),hb=document.getElementById('npHubBtn');
  if(tt)tt.textContent=(j.npTitle&&j.npTitle.trim())?j.npTitle:'Now Playing Hub';
  var subParts=[];
  if(j.npArtist)subParts.push(j.npArtist);
  if(j.npSource)subParts.push(j.npSource);
  if(sb)sb.textContent=subParts.length?subParts.join(' · '):(open?'Lirik & Musik aktif di TV':'Media aktif di TV');
  if(bg)bg.textContent=j.npPlaying?'DIPUTAR':'JEDA';
  if(pb)pb.innerHTML=j.npPlaying?'&#9208;':'&#9654;';
  if(mv){mv.style.display=open?'inline-flex':'none';mv.classList.toggle('on',!!j.npMvActive);mv.textContent=j.npMvActive?'Lihat Lirik':'Mode MV';}
  if(hb){hb.textContent=open?'Tutup Hub':'Buka Now Playing Hub';hb.style.gridColumn=open?'':'1/-1';}
}
var _ssMode=(function(){try{var v=localStorage.getItem('tv_ss_mode');return (v==='both'||v==='stb')?v:'hp';}catch(e){return 'hp';}})();
function setSsMode(m){
  _ssMode=(m==='both'||m==='stb')?m:'hp';
  try{localStorage.setItem('tv_ss_mode',_ssMode);}catch(e){}
  var m1=document.getElementById('ssOptHp'),m2=document.getElementById('ssOptBoth'),m3=document.getElementById('ssOptStb'),bd=document.getElementById('ssModeBadge');
  if(m1)m1.classList.toggle('active-state',_ssMode==='hp');
  if(m2)m2.classList.toggle('active-state',_ssMode==='both');
  if(m3)m3.classList.toggle('active-state',_ssMode==='stb');
  if(bd)bd.textContent='Simpan: '+(_ssMode==='both'?'HP + STB':(_ssMode==='stb'?'STB Saja':'HP'));
}
setSsMode(_ssMode);
async function takeScreenshot(){
  pulse();
  tip('Mengambil screenshot layar TV...');
  try{
    var r=await fetch('/api/screenshot?save='+encodeURIComponent(_ssMode),{cache:'no-store'});
    var ct=(r.headers.get('content-type')||'').toLowerCase();
    if(ct.indexOf('image/png')>=0){
      var blob=await r.blob();
      var fn=r.headers.get('x-file-name')||('CleanYourTV_'+Date.now()+'.png');
      var savedStb=r.headers.get('x-saved-stb')==='1';
      var u=URL.createObjectURL(blob);
      var a=document.createElement('a');a.href=u;a.download=fn;document.body.appendChild(a);a.click();
      setTimeout(function(){document.body.removeChild(a);URL.revokeObjectURL(u);},1500);
      tip(savedStb?'Screenshot tersimpan di HP & STB!':'Screenshot tersimpan di HP ('+fn+')');
    }else{
      var j=await r.json();
      tip(j.msg||'Gagal mengambil screenshot',j.ok===false);
    }
  }catch(e){tip('Gagal mengambil screenshot TV.',true);}
}
var _gpOpen=false,_gpStickMode=false,_gpRaf=null,_gpPrevBtns={},_gpStickDir=null;
function reqGpFullscreen(){
  try{
    var el=document.documentElement;
    var fn=el.requestFullscreen||el.webkitRequestFullscreen||el.msRequestFullscreen;
    if(fn){var pr=fn.call(el);if(pr&&pr.catch)pr.catch(function(){});}
    if(screen.orientation&&screen.orientation.lock){screen.orientation.lock('landscape').catch(function(){});}
  }catch(e){}
}
function openGamepad(){
  reqGpFullscreen();
  var ov=document.getElementById('gpOverlay');if(!ov)return;
  ov.classList.add('open');_gpOpen=true;
  startHwGamepadPoll();
}
function closeGamepad(){
  var ov=document.getElementById('gpOverlay');if(ov)ov.classList.remove('open');
  _gpOpen=false;
  if(_gpRaf){cancelAnimationFrame(_gpRaf);_gpRaf=null;}
  try{
    if(document.fullscreenElement&&document.exitFullscreen)document.exitFullscreen().catch(function(){});
    else if(document.webkitFullscreenElement&&document.webkitExitFullscreen)document.webkitExitFullscreen();
    if(screen.orientation&&screen.orientation.unlock)screen.orientation.unlock();
  }catch(e){}
}
function toggleGpStick(){
  _gpStickMode=!_gpStickMode;
  var d=document.getElementById('gpDpadBox'),s=document.getElementById('gpStickBox'),b=document.getElementById('gpStickToggle');
  if(d)d.style.display=_gpStickMode?'none':'block';
  if(s)s.style.display=_gpStickMode?'block':'none';
  if(b)b.textContent=_gpStickMode?'Mode: Analog':'Mode: D-Pad';
}
function sendGp(code,act){
  if(_gpOpen&&!document.fullscreenElement&&!document.webkitFullscreenElement)reqGpFullscreen();
  if(act==='down'&&navigator.vibrate)navigator.vibrate(10);
  fetch('/api/gamepad',{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body:'code='+encodeURIComponent(code)+'&action='+encodeURIComponent(act)}).catch(function(){});
}
(function(){
  var ov=document.getElementById('gpOverlay');if(!ov)return;
  var activePtrs={};
  ov.querySelectorAll('[data-gp]').forEach(function(btn){
    var code=btn.dataset.gp;
    btn.addEventListener('pointerdown',function(e){
      e.preventDefault();
      try{btn.setPointerCapture(e.pointerId);}catch(err){}
      activePtrs[e.pointerId]={btn:btn,code:code};
      btn.classList.add('pressed');
      sendGp(code,'down');
    });
    function rel(e){
      var rec=activePtrs[e.pointerId];if(!rec)return;
      delete activePtrs[e.pointerId];
      rec.btn.classList.remove('pressed');
      sendGp(rec.code,'up');
    }
    btn.addEventListener('pointerup',rel);
    btn.addEventListener('pointercancel',rel);
  });
  var sb=document.getElementById('gpStickBox'),kn=document.getElementById('gpStickKnob');
  if(sb&&kn){
    var sPid=null;
    function updStick(cx,cy){
      var rc=sb.getBoundingClientRect(),mx=rc.left+rc.width/2,my=rc.top+rc.height/2;
      var dx=cx-mx,dy=cy-my,dist=Math.hypot(dx,dy),maxR=rc.width*0.32;
      if(dist>maxR){dx=dx*maxR/dist;dy=dy*maxR/dist;}
      kn.style.transform='translate('+dx.toFixed(1)+'px,'+dy.toFixed(1)+'px)';
      var dir=null;
      if(dist>18){dir=Math.abs(dx)>Math.abs(dy)?(dx>0?'RIGHT':'LEFT'):(dy>0?'DOWN':'UP');}
      if(dir!==_gpStickDir){
        if(_gpStickDir)sendGp(_gpStickDir,'up');
        _gpStickDir=dir;
        if(dir)sendGp(dir,'down');
      }
    }
    sb.addEventListener('pointerdown',function(e){e.preventDefault();sPid=e.pointerId;try{sb.setPointerCapture(sPid);}catch(err){}updStick(e.clientX,e.clientY);});
    sb.addEventListener('pointermove',function(e){if(e.pointerId!==sPid)return;e.preventDefault();updStick(e.clientX,e.clientY);});
    function endStick(e){if(e.pointerId!==sPid)return;sPid=null;kn.style.transform='translate(0,0)';if(_gpStickDir){sendGp(_gpStickDir,'up');_gpStickDir=null;}}
    sb.addEventListener('pointerup',endStick);sb.addEventListener('pointercancel',endStick);
  }
})();
function startHwGamepadPoll(){
  if(!navigator.getGamepads||_gpRaf)return;
  var map={0:'A',1:'B',2:'X',3:'Y',4:'L1',5:'R1',6:'L2',7:'R2',8:'SELECT',9:'START',12:'UP',13:'DOWN',14:'LEFT',15:'RIGHT',16:'HOME'};
  function tick(){
    if(!_gpOpen){_gpRaf=null;return;}
    var pads=navigator.getGamepads();
    for(var i=0;i<pads.length;i++){
      var p=pads[i];if(!p)continue;
      var st=document.getElementById('gpStatusTxt');
      if(st)st.textContent='Gamepad Fisik: '+p.id.slice(0,26);
      Object.keys(map).forEach(function(idx){
        var b=p.buttons[idx];if(!b)return;
        var k=i+':'+idx,on=!!b.pressed;
        if(on!==!!_gpPrevBtns[k]){_gpPrevBtns[k]=on;sendGp(map[idx],on?'down':'up');}
      });
    }
    _gpRaf=requestAnimationFrame(tick);
  }
  _gpRaf=requestAnimationFrame(tick);
}
function sendYt(){var el=document.getElementById('yt'),v=el.value.trim();if(!v){tip('Masukkan judul atau link YouTube dulu.',true);return;}post('/api/youtube','q='+encodeURIComponent(v));el.value='';}
function openWebUrl(){var el=document.getElementById('webUrl');if(!el)return;var v=el.value.trim();if(!v){tip('Masukkan link website dulu.',true);return;}post('/api/open_url','url='+encodeURIComponent(v));el.value='';}
async function pasteUrl(){try{if(navigator.clipboard&&navigator.clipboard.readText){var t=(await navigator.clipboard.readText()||'').trim();if(t){document.getElementById('webUrl').value=t;openWebUrl();return;}}}catch(e){}var el=document.getElementById('webUrl');if(el){el.focus();tip('Tahan kolom input lalu pilih Tempel.');}}
function addRem(){var el=document.getElementById('rm'),v=el.value.trim();if(!v){tip('Masukkan jam dan nama tayangan.',true);return;}post('/api/reminder','text='+encodeURIComponent(v));el.value='';}
function delRem(id){post('/api/reminder_del','id='+id);}
function sendMsg(){var el=document.getElementById('nt'),v=el.value.trim();if(!v){tip('Masukkan isi pesan terlebih dahulu.',true);return;}post('/api/notify','msg='+encodeURIComponent(v));el.value='';}
function setLocManual(){var el=document.getElementById('locQ'),v=el.value.trim();if(!v){tip('Masukkan nama kota terlebih dahulu.',true);return;}post('/api/location_manual','city='+encodeURIComponent(v));el.value='';}
function saveLang(){var el=document.getElementById('langSel');if(!el)return;post('/api/launcher_lang','lang='+encodeURIComponent(el.value));}
function saveBoot(){var el=document.getElementById('bootSel');if(!el)return;post('/api/start_on_boot','pkg='+encodeURIComponent(el.value));}
function resetBoot(){post('/api/start_on_boot','reset=1');}
function syncBootSelect(){
  var sel=document.getElementById('bootSel');if(!sel)return;
  var cur=window._bootPkg||'';
  var h='<option value="">Mati (Tetap di Beranda)</option>';
  var found=(cur==='');
  (_apps||[]).forEach(function(a){
    var selected=(a.pkg===cur)?' selected':'';
    if(a.pkg===cur)found=true;
    h+='<option value="'+esc(a.pkg)+'"'+selected+'>'+esc(a.name)+'</option>';
  });
  if(!found&&cur){h+='<option value="'+esc(cur)+'" selected>'+esc(window._bootLabel||cur)+'</option>';}
  sel.innerHTML=h;
  sel.value=cur;
}
function xhrUpload(url,blob,label){
  return new Promise(function(res,rej){
    var p=document.getElementById('fProg'),b=document.getElementById('fBar'),st=document.getElementById('fStat');
    p.classList.add('show');b.style.width='2%';st.textContent='Mengirim '+label+'...';
    var x=new XMLHttpRequest();x.open('POST',url,true);
    x.upload.onprogress=function(e){if(e.lengthComputable){var pct=Math.round(e.loaded*100/e.total);b.style.width=pct+'%';st.textContent='Mengirim '+label+' ('+pct+'%)';}};
    x.onload=function(){try{res(JSON.parse(x.responseText));}catch(err){rej(err);}};
    x.onerror=rej;x.send(blob);
  });
}
var _apkKeep=(function(){try{return localStorage.getItem('tv_apk_keep')!=='0';}catch(e){return true;}})();
function setApkKeep(keep){
  _apkKeep=!!keep;
  try{localStorage.setItem('tv_apk_keep',_apkKeep?'1':'0');}catch(e){}
  var b1=document.getElementById('apkKeepBtn'),b2=document.getElementById('apkNoKeepBtn');
  if(b1){b1.classList.toggle('active-state',_apkKeep);b1.setAttribute('aria-pressed',_apkKeep?'true':'false');}
  if(b2){b2.classList.toggle('active-state',!_apkKeep);b2.setAttribute('aria-pressed',!_apkKeep?'true':'false');}
}
setApkKeep(_apkKeep);
function saveWidgetSlides(){
  var m=document.getElementById('slMovieSel'),n=document.getElementById('slMonSel'),p=document.getElementById('slPrayerSel');
  post('/api/widget_slides','movie='+(m?m.value:8)+'&monitor='+(n?n.value:9)+'&prayer='+(p?p.value:15));
}
function savePreMin(){
  var p=document.getElementById('preMinSel');
  if(p)post('/api/reminder_pre_min','min='+encodeURIComponent(p.value));
}
function saveAmbSec(){
  var a=document.getElementById('ambSecSel');
  if(a)post('/api/ambient_sec','sec='+encodeURIComponent(a.value));
}
async function sendFiles(list){
  if(!list||!list.length)return;
  for(var i=0;i<list.length;i++){
    var f=list[i];
    var isApk=(f.name||'').toLowerCase().endsWith('.apk');
    var keepVal=_apkKeep?'1':'0';
    if(isApk){
      var msg='Pilih cara instal untuk '+f.name+':\\n\\nOK = Simpan file APK di STB lalu instal\\nBatal = Instal langsung TANPA simpan file (auto-hapus, hemat storage)';
      keepVal=window.confirm(msg)?'1':'0';
      setApkKeep(keepVal==='1');
    }
    try{
      var q='/api/upload?name='+encodeURIComponent(f.name)+(isApk?('&keep='+keepVal):'');
      var j=await xhrUpload(q,f,f.name);
      tip(j.msg||'File terkirim ke TV.',j.ok===false);
    }catch(e){tip('Gagal mengirim '+f.name+'. Periksa Wi-Fi TV.',true);}
  }
  document.getElementById('fAny').value='';
  setTimeout(function(){document.getElementById('fProg').classList.remove('show');},1400);
  loadFiles();
}
function toggleWpAuto(){var next=window._wpAuto?0:1;post('/api/wallpaper_auto','enabled='+next);}
function setWpInterval(){var el=document.getElementById('wpIvSel');if(!el)return;post('/api/wallpaper_auto','interval='+encodeURIComponent(el.value));}
function nextWp(){post('/api/wallpaper_next','');}
function syncWpSrcChips(csv){
  window._wpSrcs=(csv||'bing').split(',').filter(Boolean);
  var box=document.getElementById('wpSrcBox');if(!box)return;
  box.querySelectorAll('[data-src]').forEach(function(b){
    var on=window._wpSrcs.indexOf(b.dataset.src)>=0;
    b.classList.toggle('active-state',on);
    b.setAttribute('aria-pressed',on?'true':'false');
    b.style.borderColor=on?'var(--accent)':'var(--line)';
    b.style.color=on?'var(--accent)':'var(--muted)';
  });
}
function toggleWpSrc(k){
  var arr=(window._wpSrcs||['bing']).slice();
  var i=arr.indexOf(k);
  if(i>=0){if(arr.length<=1){tip('Minimal 1 sumber harus aktif.',true);return;}arr.splice(i,1);}
  else{arr.push(k);}
  syncWpSrcChips(arr.join(','));
  post('/api/wallpaper_sources','sources='+encodeURIComponent(arr.join(',')));
}
async function sendWall(f){
  if(!f)return;
  var nm=(f.name||'wallpaper.jpg'),low=nm.toLowerCase();
  var isRaw=low.endsWith('.gif')||low.endsWith('.mp4')||low.endsWith('.webm')||low.endsWith('.mkv')||low.endsWith('.m4v')||(f.type||'').startsWith('video/')||(f.type==='image/gif');
  if(isRaw){
    try{var j=await xhrUpload('/api/wallpaper?name='+encodeURIComponent(nm),f,'Wallpaper '+nm);tip(j.msg,j.ok===false);load();}
    catch(err){tip('Gagal memasang wallpaper.',true);}
    document.getElementById('fWall').value='';
    setTimeout(function(){document.getElementById('fProg').classList.remove('show');},1200);
    return;
  }
  var rd=new FileReader();
  rd.onload=function(e){
    var im=new Image();
    im.onload=function(){
      var sc=Math.min(1,1920/im.width,1080/im.height);
      var cv=document.createElement('canvas');cv.width=Math.round(im.width*sc);cv.height=Math.round(im.height*sc);
      cv.getContext('2d').drawImage(im,0,0,cv.width,cv.height);
      cv.toBlob(async function(bl){
        try{var j=await xhrUpload('/api/wallpaper?name=wallpaper.jpg',bl,'Wallpaper TV');tip(j.msg,j.ok===false);load();}
        catch(err){tip('Gagal memasang wallpaper.',true);}
        document.getElementById('fWall').value='';
        setTimeout(function(){document.getElementById('fProg').classList.remove('show');},1200);
      },'image/jpeg',0.86);
    };
    im.src=e.target.result;
  };
  rd.readAsDataURL(f);
}
async function loadFiles(){
  var box=document.getElementById('fList');
  try{
    var j=await fetchJson('/api/files',{},6000,1);var arr=j.files||[];
    if(!arr.length){box.innerHTML='<div class="state-msg">Belum ada file tersimpan. Pilih "Kirim File / APK" di atas.</div>';return;}
    var h='';
    arr.slice(0,12).forEach(function(x){
      var nm=esc(x.name);
      h+='<div class="item-row"><div class="item-info"><strong>'+nm+'</strong><span>'+esc(x.size)+'</span></div><div class="item-actions"><button type="button" class="btn" data-name="'+nm+'" onclick="openF(this.dataset.name)">Buka</button><button type="button" class="btn danger" data-name="'+nm+'" aria-label="Hapus '+nm+'" onclick="delF(this.dataset.name)">Hapus</button></div></div>';
    });
    box.innerHTML=h;
  }catch(e){box.innerHTML='<div class="state-msg err">Gagal membaca daftar file TV. Tekan Muat Ulang.</div>';}
}
function openF(n){post('/api/file_open','name='+encodeURIComponent(n));}
async function delF(n){await post('/api/file_del','name='+encodeURIComponent(n));loadFiles();}
function appInfo(pkg){post('/api/app_info','pkg='+encodeURIComponent(pkg));}
async function uninstallApp(pkg,name,updSys){
  var msg=(updSys?'Hapus pembaruan aplikasi "':'Uninstall aplikasi "')+name+'" di TV?\\n\\nDialog konfirmasi sistem akan muncul di layar TV.';
  if(!window.confirm(msg))return;
  await post('/api/app_uninstall','pkg='+encodeURIComponent(pkg));
  setTimeout(loadApps,4500);
}
function renderApps(){
  var box=document.getElementById('apps'),cnt=document.getElementById('appCnt');
  if(_appsErr){cnt.textContent='Gagal';box.innerHTML='<div class="state-msg err" style="grid-column:1/-1">Gagal memuat aplikasi STB. Muat ulang halaman untuk mencoba lagi.</div>';return;}
  if(!_appsLoaded){cnt.textContent='Memuat';return;}
  var q=(document.getElementById('appQ').value||'').trim().toLowerCase();
  var list=_apps.filter(function(a){return !q||a.name.toLowerCase().includes(q)||a.pkg.toLowerCase().includes(q);});
  cnt.textContent=list.length+' app';
  if(!list.length){box.innerHTML='<div class="state-msg" style="grid-column:1/-1">'+(q?'Tidak ada aplikasi yang cocok dengan pencarian.':'Belum ada aplikasi yang terdeteksi di STB.')+'</div>';return;}
  var h='';
  list.forEach(function(a){
    var ep=esc(a.pkg),en=esc(a.name);
    h+='<div class="app-card"><button type="button" class="app-btn" data-pkg="'+ep+'" onclick="go(this.dataset.pkg)"><img width="28" height="28" loading="lazy" decoding="async" src="/api/icon?pkg='+encodeURIComponent(a.pkg)+'" alt=""><span>'+en+'</span></button>';
    h+='<button type="button" class="app-act" title="Info Aplikasi" aria-label="Info '+en+'" data-pkg="'+ep+'" onclick="appInfo(this.dataset.pkg)">&#9432;</button>';
    if(a.canUninstall){
      h+='<button type="button" class="app-act del" title="'+(a.updatedSystem?'Hapus Pembaruan':'Uninstall')+'" aria-label="Uninstall '+en+'" data-pkg="'+ep+'" data-name="'+en+'" data-upd="'+(a.updatedSystem?'1':'0')+'" onclick="uninstallApp(this.dataset.pkg,this.dataset.name,this.dataset.upd==1)">&#10005;</button>';
    }
    h+='</div>';
  });
  box.innerHTML=h;
}
async function loadApps(){
  try{var j=await fetchJson('/api/apps',{},8000,1);_apps=j.apps||[];_appsLoaded=true;_appsErr=false;renderApps();syncBootSelect();}
  catch(e){_appsErr=true;renderApps();}
}
var _chSrcLoaded=false,_chSrcBusy=false;
function syncChLimitButtons(sp,oth){
  var sr=document.getElementById('spLimRow');
  if(sr&&typeof sp==='number'){
    sr.querySelectorAll('[data-sp]').forEach(function(b){
      var on=Number(b.dataset.sp)===sp;
      b.classList.toggle('active-state',on);
      b.setAttribute('aria-pressed',on?'true':'false');
    });
  }
  var or=document.getElementById('othLimRow');
  if(or&&typeof oth==='number'){
    or.querySelectorAll('[data-oth]').forEach(function(b){
      var on=Number(b.dataset.oth)===oth;
      b.classList.toggle('active-state',on);
      b.setAttribute('aria-pressed',on?'true':'false');
    });
  }
}
function renderChannelSources(j){
  var box=document.getElementById('chSrcList'),meta=document.getElementById('chSrcMeta');
  if(!box)return;
  if(!j||j.ok===false){
    if(meta)meta.textContent='Gagal';
    box.innerHTML='<div class="state-msg err">Gagal memuat sumber channel TV. Tekan Muat Ulang.</div>';
    return;
  }
  _chSrcLoaded=true;
  if(meta)meta.textContent=j.summary||'';
  syncChLimitButtons(j.sparkleLimit,j.otherLimit);
  var arr=j.apps||[];
  if(!arr.length){
    box.innerHTML='<div class="state-msg">Belum ada aplikasi yang mempublikasikan channel di TV ini.</div>';
    return;
  }
  var h='';
  for(var i=0;i<arr.length;i++){
    var a=arr[i],ep=esc(a.pkg),en=esc(a.label),on=!!a.enabled,cnt=Number(a.itemCount||0);
    var bCls=on?(cnt>0?'on':'empty'):'off';
    var bTxt=on?(cnt>0?('AKTIF · '+cnt):'AKTIF · 0'):'NONAKTIF';
    h+='<div class="ch-src-row">';
    h+='<img class="ch-src-ic" width="28" height="28" loading="lazy" decoding="async" src="/api/icon?pkg='+encodeURIComponent(a.pkg)+'" alt="">';
    h+='<div class="ch-src-meta"><strong class="ch-src-name">'+en+'</strong><span class="ch-src-badge '+bCls+'">'+bTxt+'</span></div>';
    h+='<div class="ch-src-ctrls">';
    h+='<button type="button" class="ch-src-tog'+(on?' on':'')+'" aria-pressed="'+(on?'true':'false')+'" data-pkg="'+ep+'" data-en="'+(on?'0':'1')+'" onclick="toggleChSrc(this.dataset.pkg,this.dataset.en==1)">'+(on?'Aktif':'Mati')+'</button>';
    h+='<button type="button" class="ch-src-mv" aria-label="Naikkan '+en+'"'+(i===0?' disabled':'')+' data-pkg="'+ep+'" data-dir="up" onclick="moveChSrc(this.dataset.pkg,this.dataset.dir)">&#9650;</button>';
    h+='<button type="button" class="ch-src-mv" aria-label="Turunkan '+en+'"'+(i===arr.length-1?' disabled':'')+' data-pkg="'+ep+'" data-dir="down" onclick="moveChSrc(this.dataset.pkg,this.dataset.dir)">&#9660;</button>';
    h+='</div></div>';
  }
  box.innerHTML=h;
}
async function loadChannelSources(showFeedback){
  var box=document.getElementById('chSrcList');
  if(!_chSrcLoaded&&box)box.innerHTML='<div class="state-msg">Memuat daftar sumber channel TV...</div>';
  try{
    var j=await fetchJson('/api/channel_sources',{},7000,1);
    renderChannelSources(j);
    if(showFeedback&&j&&j.ok!==false)tip('Daftar sumber channel diperbarui.');
  }catch(e){
    renderChannelSources(null);
    if(showFeedback)tip('Gagal memuat sumber channel TV.',true);
  }
}
async function postChannelSource(body,recheckDelay){
  if(_chSrcBusy)return;
  _chSrcBusy=true;
  try{
    var j=await fetchJson('/api/channel_sources/set',{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body:body},7000,1);
    if(j&&j.ok!==false){
      renderChannelSources(j);
      if(j.msg)tip(j.msg);
      if(recheckDelay)setTimeout(function(){loadChannelSources(false);},2400);
    }else{
      tip((j&&j.msg)||'Gagal menyimpan pengaturan channel.',true);
    }
  }catch(e){
    tip('Gagal menghubungi TV.',true);
  }finally{
    _chSrcBusy=false;
  }
}
function toggleChSrc(pkg,en){postChannelSource('pkg='+encodeURIComponent(pkg)+'&enabled='+(en?'1':'0'),en);}
function moveChSrc(pkg,dir){postChannelSource('move='+encodeURIComponent(pkg)+'&dir='+encodeURIComponent(dir),false);}
function setSparkleLimit(v){syncChLimitButtons(v,null);postChannelSource('sparkleLimit='+v,false);}
function setOtherLimit(v){syncChLimitButtons(null,v);postChannelSource('otherLimit='+v,false);}
function setToggle(id,label,on){
  var b=document.getElementById(id);if(!b)return;
  b.textContent=label+': '+(on?'Aktif':'Mati');
  b.classList.toggle('active-state',!!on);
  b.setAttribute('aria-pressed',on?'true':'false');
}
async function load(force){
  if(_loadBusy&&!force)return;
  if(document.hidden&&!force)return;
  if(force&&_loadAbort){try{_loadAbort.abort();}catch(e){}_loadAbort=null;}
  var myGen=++_loadGen;
  _loadBusy=true;
  var chip=document.getElementById('ramChip'),rt=document.getElementById('ramText'),meta=document.getElementById('connMeta'),rems=document.getElementById('rems');
  var ctrl=window.AbortController?new AbortController():null;
  var timedOut=false;
  var tm=ctrl?setTimeout(function(){timedOut=true;try{ctrl.abort();}catch(e){}},6500):null;
  try{
    _loadAbort=ctrl;
    var j=await fetchJson('/api/status',ctrl?{signal:ctrl.signal}:{},6500,1);
    if(tm)clearTimeout(tm);
    if(_loadAbort===ctrl)_loadAbort=null;
    if(myGen!==_loadGen)return;
    _loadFails=0;
    chip.classList.add('live');chip.classList.remove('err');
    rt.textContent='RAM '+j.availRamMb+' MB';
    meta.textContent='Terhubung ke '+(j.url||'TV lokal');
    setToggle('lsBtn','Live Score',!!j.liveScore);
    setToggle('bmkgBtn','BMKG',!!j.bmkg);
    var ambLbl=(j.ambientMusic&&j.ambientMusicSec>0)?('Ambient ('+(j.ambientMusicSec>=60&&j.ambientMusicSec%60===0?(j.ambientMusicSec/60)+'m':j.ambientMusicSec+'d')+')'):'Ambient';
    setToggle('ambBtn',ambLbl,!!j.ambientMusic);
    var asSel=document.getElementById('ambSecSel');
    if(asSel&&typeof j.ambientMusicSec==='number')asSel.value=String(j.ambientMusicSec);
    setToggle('acBtn','AutoClean',!!j.weeklyClean);
    var gb=document.getElementById('glassBtn');
    if(gb){var dg=!!j.darkGlass;gb.textContent='Glass: '+(j.glassLabel||(dg?'Dark Glass':'Light Glass'));gb.classList.toggle('active-state',dg);gb.setAttribute('aria-pressed',dg?'true':'false');}
    var pb=document.getElementById('perfBtn');
    if(pb){var pl=!!j.perfLite;pb.textContent='Performa: '+(j.perfLabel||(pl?'Lite (Ringan)':'Regular'));pb.classList.toggle('active-state',pl);pb.setAttribute('aria-pressed',pl?'true':'false');}
    setToggle('trimBtn','Trim RAM',!!j.autoTrimRam);
    setToggle('motionBtn','Animasi',j.motionAnim!==false);
    window._wpAuto=!!j.wpAuto;
    setToggle('wpAutoBtn','Auto Wallpaper',!!j.wpAuto);
    var wiv=document.getElementById('wpIvSel');if(wiv&&j.wpInterval)wiv.value=String(j.wpInterval);
    if(j.wpSources)syncWpSrcChips(j.wpSources);
    var wr=document.getElementById('wpReset');if(wr){wr.disabled=!j.hasWallpaper;wr.textContent=j.hasWallpaper?'Reset':'Default';}
    window._v2Paired=!!j.v2Paired;
    window._v2Blocked=!!j.v2Blocked;
    window._rootInputReady=!!j.rootInputReady;
    var vb=document.getElementById('v2Bar'),vt=document.getElementById('v2Txt'),vbtn=document.getElementById('v2Btn');
    if(vb&&vt&&vbtn){
      var vOn=!!(j.v2Paired&&j.v2Connected);
      var rOn=!!j.rootInputReady;
      vb.classList.toggle('on',vOn||rOn);
      var ptb=document.getElementById('pairTopBtn');
      if(ptb)ptb.classList.toggle('on',vOn||rOn);
      if(vOn){vt.textContent='Remote Penuh Aktif (TV v2)';vbtn.textContent='Kelola';}
      else if(rOn){vt.textContent='Remote Penuh Aktif (Root Input · Semua Aplikasi)';vbtn.textContent='Info';}
      else if(j.v2Blocked){vt.textContent='Mode Aksesibilitas (STB v4.6 blokir port 6466 lokal)';vbtn.textContent='Info';}
      else if(j.v2Paired){vt.textContent='Remote Penuh: Menyambungkan...';vbtn.textContent='Kelola';}
      else{vt.textContent='Remote Penuh: Belum dipasangkan';vbtn.textContent='Pasang PIN';}
    }
    var lb=document.getElementById('locBadge'),li=document.getElementById('locInfo'),la=document.getElementById('locAutoBtn');
    if(lb&&j.locMode)lb.textContent=j.locAuto?'Otomatis':'Manual';
    if(li&&j.locCity)li.textContent=j.locCity+' ('+j.locMode+')';
    if(la){la.classList.toggle('active-state',!!j.locAuto);la.setAttribute('aria-pressed',j.locAuto?'true':'false');}
    var ls=document.getElementById('langSel');
    if(ls&&typeof j.launcherLang==='string')ls.value=j.launcherLang;
    window._bootPkg=typeof j.bootPkg==='string'?j.bootPkg:'';
    window._bootLabel=j.bootLabel||'Mati';
    var bb=document.getElementById('bootBadge');
    if(bb)bb.textContent=(j.bootLabel||'Mati')+(j.bootOverride?'':' · Tema');
    var br=document.getElementById('bootResetBtn');
    if(br){br.disabled=!j.bootOverride;br.textContent=j.bootOverride?'Ikuti Default Tema (Reset)':'Mengikuti Default Tema';}
    var smSel=document.getElementById('slMovieSel');
    if(smSel&&typeof j.slideMovieSec==='number')smSel.value=String(j.slideMovieSec);
    var snSel=document.getElementById('slMonSel');
    if(snSel&&typeof j.slideMonitorSec==='number')snSel.value=String(j.slideMonitorSec);
    var spSel=document.getElementById('slPrayerSel');
    if(spSel&&typeof j.slidePrayerSec==='number')spSel.value=String(j.slidePrayerSec);
    var pmSel=document.getElementById('preMinSel');
    if(pmSel&&typeof j.preReminderMin==='number')pmSel.value=String(j.preReminderMin);
    if(typeof j.sparkleRecentLimit==='number'||typeof j.otherChannelLimit==='number'){
      syncChLimitButtons(j.sparkleRecentLimit,j.otherChannelLimit);
    }
    syncNowPlaying(j);
    syncLiveTvBar(j);
    syncBootSelect();
    var arr=j.reminders||[];
    if(!arr.length){rems.innerHTML='<div class="state-msg">Belum ada pengingat tayangan. Tambahkan lewat kolom di atas.</div>';}
    else{
      var h='';
      arr.forEach(function(x){
        h+='<div class="item-row"><div class="item-info"><strong>'+esc(x.time)+' · '+esc(x.title)+'</strong><span>'+esc(x.day)+(x.channel?' · '+esc(x.channel):'')+'</span></div><div class="item-actions"><button type="button" class="btn danger" onclick="delRem('+x.id+')">Hapus</button></div></div>';
      });
      rems.innerHTML=h;
    }
  }catch(e){
    if(tm)clearTimeout(tm);
    if(_loadAbort===ctrl)_loadAbort=null;
    if(myGen!==_loadGen)return;
    if(!timedOut&&e&&e.name==='AbortError')return;
    _loadFails++;
    if(_loadFails>=2){
      chip.classList.remove('live');chip.classList.add('err');
      rt.textContent='Terputus · Tap';
      meta.textContent='Menyambung ulang ke TV lokal... (ketuk RAM/Terputus untuk coba segera)';
      if(rems&&!rems.children.length)rems.innerHTML='<div class="state-msg err">Gagal memuat pengingat. Pastikan TV dan HP di Wi-Fi yang sama.</div>';
    }else if(force){
      setTimeout(function(){if(myGen===_loadGen&&!document.hidden)load(false);},500);
    }
  }finally{
    if(myGen===_loadGen)_loadBusy=false;
  }
}
document.addEventListener('visibilitychange',function(){
  if(document.hidden){
    _loadGen++;
    if(_loadAbort){try{_loadAbort.abort();}catch(e){}_loadAbort=null;}
    _kbGen++;
    if(_kbAbort){try{_kbAbort.abort();}catch(e){}_kbAbort=null;}
    _kbPolling=false;_loadBusy=false;
  }else{
    _loadBusy=false;_loadFails=0;
    load(true);
    if(_autoKbOn&&!_kbPolling)setTimeout(pollInputFocus,450);
  }
});
window.addEventListener('online',function(){forceReconnect();});
window.addEventListener('pageshow',function(e){if(e&&e.persisted)forceReconnect();});
window.addEventListener('focus',function(){if(!_loadBusy&&!document.hidden)load(false);});
if(isWide())sw(3);
load(true);
setInterval(function(){if(!document.hidden)load(false);},5000);
</script>
</body>
</html>
""";
}
