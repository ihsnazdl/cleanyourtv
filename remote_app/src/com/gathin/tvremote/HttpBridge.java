package com.gathin.tvremote;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Lightweight HTTP bridge talking to CleanYourTV Web Remote (:8765) alongside native ATV Remote. */
final class HttpBridge {
    private static final int PORT = 8765;
    private static final int DISCOVERY_PORT = 8766;
    private static final String DISCOVERY_MAGIC = "CLEANYOURTV_DISCOVER";
    private final ExecutorService exec = Executors.newFixedThreadPool(6);
    private final ExecutorService logoExec = Executors.newFixedThreadPool(3);
    private final java.util.concurrent.atomic.AtomicInteger logoGen = new java.util.concurrent.atomic.AtomicInteger(0);
    private final ExecutorService keyExec = Executors.newSingleThreadExecutor();
    private final ExecutorService mouseExec = Executors.newSingleThreadExecutor();
    private final ExecutorService liveTextExec = Executors.newSingleThreadExecutor();
    private final ExecutorService gamepadExec = Executors.newSingleThreadExecutor();
    private final ExecutorService touchExec = Executors.newSingleThreadExecutor();
    private final Object mouseLock = new Object();
    private int pendingMouseDx;
    private int pendingMouseDy;
    private boolean mouseDraining;
    private final Object liveTextLock = new Object();
    private String pendingLiveText;
    private boolean liveTextDraining;
    private final LruCache<String, Bitmap> iconCache = new LruCache<>(120);
    private volatile String host = "";

    static final class DiscoveredTv {
        final String ip;
        final String name;
        final int port;
        DiscoveredTv(String ip, String name, int port) {
            this.ip = ip;
            this.name = (name == null || name.isEmpty()) ? "CleanYourTV" : name;
            this.port = port > 0 ? port : PORT;
        }
    }

    interface DiscoverCb {
        void onFound(List<DiscoveredTv> tvs);
    }

    interface JsonCb {
        void onDone(boolean ok, JSONObject json, String msg);
    }

    interface ProgressCb {
        void onProgress(int pct);
    }

    interface BitmapCb {
        void onBitmap(Bitmap bmp);
    }

    interface BinaryCb {
        void onResult(boolean ok, byte[] bytes, String contentType, Map<String, String> headers, String msg);
    }

    static final class ScreenFrame {
        final Bitmap bitmap;
        final int tvWidth;
        final int tvHeight;
        final String error;
        ScreenFrame(Bitmap bitmap, int tvWidth, int tvHeight, String error) {
            this.bitmap = bitmap;
            this.tvWidth = tvWidth;
            this.tvHeight = tvHeight;
            this.error = error;
        }
    }

    String getHost() {
        return host;
    }

    void setHost(String h) {
        if (h != null && !h.trim().isEmpty()) {
            host = h.trim();
            iconCache.evictAll();
        }
    }

    String baseUrl() {
        String h = host == null ? "" : host.trim();
        return h.isEmpty() ? "" : ("http://" + h + ":" + PORT);
    }

    void postKey(String codeStr, JsonCb cb) {
        keyExec.execute(() -> doPost("/api/key", "code=" + enc(codeStr), cb));
    }

    void postGamepad(String code, String action) {
        gamepadExec.execute(() -> doPost("/api/gamepad",
                "code=" + enc(code) + "&action=" + enc(action == null ? "tap" : action), null));
    }

    void postScreenTouch(String type, float nx, float ny, float nx2, float ny2, int dur) {
        touchExec.execute(() -> {
            String body = "type=" + enc(type)
                    + "&nx=" + String.format(java.util.Locale.US, "%.4f", nx)
                    + "&ny=" + String.format(java.util.Locale.US, "%.4f", ny)
                    + "&nx2=" + String.format(java.util.Locale.US, "%.4f", nx2)
                    + "&ny2=" + String.format(java.util.Locale.US, "%.4f", ny2)
                    + "&dur=" + dur;
            doPost("/api/screen/touch", body, null);
        });
    }

    void downloadBinary(String path, BinaryCb cb) {
        exec.execute(() -> {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(baseUrl() + path).openConnection();
                c.setConnectTimeout(4000);
                c.setReadTimeout(12000);
                c.setRequestMethod("GET");
                int code = c.getResponseCode();
                String ct = c.getContentType() == null ? "" : c.getContentType();
                Map<String, String> hdrs = new LinkedHashMap<>();
                for (Map.Entry<String, List<String>> e : c.getHeaderFields().entrySet()) {
                    if (e.getKey() != null && e.getValue() != null && !e.getValue().isEmpty()) {
                        hdrs.put(e.getKey().toLowerCase(java.util.Locale.ROOT), e.getValue().get(0));
                    }
                }
                InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(32 * 1024);
                if (is != null) {
                    byte[] buf = new byte[16 * 1024];
                    int n;
                    while ((n = is.read(buf)) >= 0) bos.write(buf, 0, n);
                    is.close();
                }
                byte[] data = bos.toByteArray();
                if (ct.toLowerCase(java.util.Locale.ROOT).contains("application/json")) {
                    String raw = new String(data, StandardCharsets.UTF_8).trim();
                    JSONObject j = raw.startsWith("{") ? new JSONObject(raw) : null;
                    boolean ok = code >= 200 && code < 300 && (j == null || j.optBoolean("ok", true));
                    String msg = j != null ? j.optString("msg", ok ? "OK" : "Gagal") : (ok ? "OK" : "HTTP " + code);
                    if (cb != null) cb.onResult(ok, data, ct, hdrs, msg);
                } else {
                    boolean ok = code >= 200 && code < 300 && data.length > 0;
                    if (cb != null) cb.onResult(ok, data, ct, hdrs, ok ? "OK" : "HTTP " + code);
                }
            } catch (Throwable t) {
                if (cb != null) cb.onResult(false, null, "", new LinkedHashMap<>(),
                        "Gagal menghubungi TV (" + (t.getMessage() == null ? "timeout" : t.getMessage()) + ")");
            } finally {
                if (c != null) c.disconnect();
            }
        });
    }

    ScreenFrame fetchScreenFrameSync(int width, int quality) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(baseUrl() + "/api/screen/frame?w=" + width + "&q=" + quality).openConnection();
            c.setConnectTimeout(2200);
            c.setReadTimeout(4500);
            c.setRequestMethod("GET");
            int code = c.getResponseCode();
            if (code != 200) {
                String err = "HTTP " + code;
                InputStream es = c.getErrorStream();
                if (es != null) {
                    StringBuilder sb = new StringBuilder();
                    try (BufferedReader br = new BufferedReader(new InputStreamReader(es, StandardCharsets.UTF_8))) {
                        String ln;
                        while ((ln = br.readLine()) != null) sb.append(ln);
                    }
                    String raw = sb.toString().trim();
                    if (raw.startsWith("{")) {
                        err = new JSONObject(raw).optString("msg", err);
                    }
                }
                return new ScreenFrame(null, 1920, 1080, err);
            }
            int tvW = 1920, tvH = 1080;
            try {
                String hw = c.getHeaderField("X-TV-Width");
                String hh = c.getHeaderField("X-TV-Height");
                if (hw != null) tvW = Integer.parseInt(hw.trim());
                if (hh != null) tvH = Integer.parseInt(hh.trim());
            } catch (Throwable ignored) {}
            try (InputStream is = c.getInputStream()) {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inPreferredConfig = Bitmap.Config.RGB_565;
                Bitmap b = BitmapFactory.decodeStream(is, null, opts);
                if (b == null) return new ScreenFrame(null, tvW, tvH, "Frame kosong");
                return new ScreenFrame(b, tvW, tvH, null);
            }
        } catch (Throwable t) {
            return new ScreenFrame(null, 1920, 1080, "TV tidak merespons");
        } finally {
            if (c != null) c.disconnect();
        }
    }

    boolean postRawBytesSync(String path, byte[] data, String contentType) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(baseUrl() + path).openConnection();
            c.setConnectTimeout(1800);
            c.setReadTimeout(2500);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", contentType);
            c.setFixedLengthStreamingMode(data.length);
            try (OutputStream os = c.getOutputStream()) {
                os.write(data);
            }
            int code = c.getResponseCode();
            InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (is != null) {
                byte[] skip = new byte[256];
                while (is.read(skip) > 0) {}
                is.close();
            }
            return code >= 200 && code < 300;
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /**
     * Coalescing, single-lane mouse move sender: merges any delta arriving while a previous HTTP
     * POST is in-flight so cursor motion stays silky-smooth with zero out-of-order jumps or queue lag.
     */
    void postMouseMove(int dx, int dy) {
        if (dx == 0 && dy == 0) return;
        boolean startDrain = false;
        synchronized (mouseLock) {
            pendingMouseDx += dx;
            pendingMouseDy += dy;
            if (!mouseDraining) {
                mouseDraining = true;
                startDrain = true;
            }
        }
        if (startDrain) {
            mouseExec.execute(this::drainMouseMoves);
        }
    }

    private void drainMouseMoves() {
        while (true) {
            int dx, dy;
            synchronized (mouseLock) {
                dx = pendingMouseDx;
                dy = pendingMouseDy;
                pendingMouseDx = 0;
                pendingMouseDy = 0;
                if (dx == 0 && dy == 0) {
                    mouseDraining = false;
                    return;
                }
            }
            HttpURLConnection c = null;
            try {
                byte[] body = ("dx=" + dx + "&dy=" + dy).getBytes(StandardCharsets.UTF_8);
                c = (HttpURLConnection) new URL(baseUrl() + "/api/mouse/move").openConnection();
                c.setConnectTimeout(1200);
                c.setReadTimeout(1200);
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8");
                c.setRequestProperty("Connection", "keep-alive");
                c.setFixedLengthStreamingMode(body.length);
                try (OutputStream os = c.getOutputStream()) {
                    os.write(body);
                }
                int code = c.getResponseCode();
                InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
                if (is != null) {
                    byte[] skip = new byte[256];
                    while (is.read(skip) > 0) { /* drain so HTTP keep-alive socket is reused */ }
                    is.close();
                }
            } catch (Throwable ignored) {
                // Drop stale delta on transient Wi-Fi hiccup instead of freezing the lane
            } finally {
                if (c != null) c.disconnect();
            }
        }
    }

    /**
     * Single-lane coalescing live text injector for real-time phone-to-TV typing:
     * merges rapid keystrokes so only the freshest full text is sent, with zero out-of-order lag.
     */
    void postLiveText(String text) {
        String safe = text == null ? "" : text;
        boolean start = false;
        synchronized (liveTextLock) {
            pendingLiveText = safe;
            if (!liveTextDraining) {
                liveTextDraining = true;
                start = true;
            }
        }
        if (start) {
            liveTextExec.execute(this::drainLiveText);
        }
    }

    void cancelPendingLiveText() {
        synchronized (liveTextLock) {
            pendingLiveText = null;
        }
    }

    private void drainLiveText() {
        while (true) {
            String next;
            synchronized (liveTextLock) {
                next = pendingLiveText;
                pendingLiveText = null;
                if (next == null) {
                    liveTextDraining = false;
                    return;
                }
            }
            HttpURLConnection c = null;
            try {
                byte[] body = ("text=" + enc(next) + "&submit=0&live=1").getBytes(StandardCharsets.UTF_8);
                c = (HttpURLConnection) new URL(baseUrl() + "/api/text").openConnection();
                c.setConnectTimeout(1800);
                c.setReadTimeout(2200);
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8");
                c.setFixedLengthStreamingMode(body.length);
                try (OutputStream os = c.getOutputStream()) {
                    os.write(body);
                }
                int code = c.getResponseCode();
                InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
                if (is != null) {
                    byte[] skip = new byte[256];
                    while (is.read(skip) > 0) {}
                    is.close();
                }
            } catch (Throwable ignored) {
            } finally {
                if (c != null) c.disconnect();
            }
        }
    }

    /**
     * Auto-discovers CleanYourTV STBs on the local Wi-Fi network:
     * 1) Instant UDP broadcast on port 8766 (global + per-interface subnet broadcast, ~0.2-1.1s)
     * 2) Fallback parallel /24 HTTP :8765 scan ONLY if router blocks UDP broadcast.
     */
    void discoverTvs(boolean allowSubnetFallback, DiscoverCb cb) {
        new Thread(() -> {
            Map<String, DiscoveredTv> found = new LinkedHashMap<>();
            // Phase 1: UDP broadcast discovery (fast, <1.1s)
            DatagramSocket ds = null;
            try {
                ds = new DatagramSocket();
                ds.setBroadcast(true);
                ds.setSoTimeout(320);
                byte[] req = DISCOVERY_MAGIC.getBytes(StandardCharsets.UTF_8);
                List<InetAddress> targets = new ArrayList<>();
                try { targets.add(InetAddress.getByName("255.255.255.255")); } catch (Throwable ignored) {}
                String localPrefix = null;
                try {
                    Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
                    while (ifaces != null && ifaces.hasMoreElements()) {
                        NetworkInterface ni = ifaces.nextElement();
                        if (!ni.isUp() || ni.isLoopback()) continue;
                        for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                            InetAddress a = ia.getAddress();
                            if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                                String ip = a.getHostAddress();
                                if (localPrefix == null && ip != null) {
                                    int dot = ip.lastIndexOf('.');
                                    if (dot > 0) localPrefix = ip.substring(0, dot + 1);
                                }
                                InetAddress bc = ia.getBroadcast();
                                if (bc != null && !targets.contains(bc)) targets.add(bc);
                            }
                        }
                    }
                } catch (Throwable ignored) {}

                // Send 2 broadcast bursts 120ms apart for Wi-Fi reliability
                for (int burst = 0; burst < 2; burst++) {
                    for (InetAddress addr : targets) {
                        try { ds.send(new DatagramPacket(req, req.length, addr, DISCOVERY_PORT)); }
                        catch (Throwable ignored) {}
                    }
                    long waitEnd = System.currentTimeMillis() + (burst == 0 ? 420L : 750L);
                    byte[] buf = new byte[512];
                    while (System.currentTimeMillis() < waitEnd) {
                        try {
                            DatagramPacket resp = new DatagramPacket(buf, buf.length);
                            ds.receive(resp);
                            String raw = new String(resp.getData(), resp.getOffset(), resp.getLength(), StandardCharsets.UTF_8).trim();
                            if (!raw.startsWith("{")) continue;
                            JSONObject j = new JSONObject(raw);
                            if (!"CleanYourTV".equals(j.optString("app"))) continue;
                            String ip = j.optString("ip", "").trim();
                            if (ip.isEmpty() && resp.getAddress() != null) ip = resp.getAddress().getHostAddress();
                            if (ip != null && !ip.isEmpty()) {
                                found.put(ip, new DiscoveredTv(ip, j.optString("name", "CleanYourTV"), j.optInt("port", PORT)));
                            }
                        } catch (SocketTimeoutException ste) {
                            break;
                        } catch (Throwable ignored) {}
                    }
                    if (!found.isEmpty()) break;
                }

                // Phase 2: Fallback /24 subnet probe on :8765/api/status ONLY if UDP found nothing
                if (found.isEmpty() && allowSubnetFallback && localPrefix != null) {
                    final String prefix = localPrefix;
                    ExecutorService pool = Executors.newFixedThreadPool(28);
                    CountDownLatch latch = new CountDownLatch(254);
                    for (int h = 1; h <= 254; h++) {
                        final String candidate = prefix + h;
                        pool.execute(() -> {
                            HttpURLConnection hc = null;
                            try {
                                hc = (HttpURLConnection) new URL("http://" + candidate + ":" + PORT + "/api/status").openConnection();
                                hc.setConnectTimeout(260);
                                hc.setReadTimeout(380);
                                hc.setRequestMethod("GET");
                                if (hc.getResponseCode() == 200) {
                                    StringBuilder sb = new StringBuilder();
                                    try (BufferedReader br = new BufferedReader(new InputStreamReader(hc.getInputStream(), StandardCharsets.UTF_8))) {
                                        char[] ch = new char[1024];
                                        int n;
                                        while ((n = br.read(ch)) >= 0 && sb.length() < 4096) sb.append(ch, 0, n);
                                    }
                                    String s = sb.toString().trim();
                                    if (s.startsWith("{")) {
                                        JSONObject sj = new JSONObject(s);
                                        if (sj.has("availRamMb") || "CleanYourTV".equals(sj.optString("app"))) {
                                            String nm = sj.optString("deviceName", "CleanYourTV");
                                            synchronized (found) {
                                                found.put(candidate, new DiscoveredTv(candidate, nm, PORT));
                                            }
                                        }
                                    }
                                }
                            } catch (Throwable ignored) {
                            } finally {
                                if (hc != null) hc.disconnect();
                                latch.countDown();
                            }
                        });
                    }
                    try { latch.await(3200L, TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) {}
                    pool.shutdownNow();
                }
            } catch (Throwable ignored) {
            } finally {
                if (ds != null) { try { ds.close(); } catch (Throwable ignored) {} }
            }
            if (cb != null) cb.onFound(new ArrayList<>(found.values()));
        }, "tvremote-discover").start();
    }

    void post(String path, String formBody, JsonCb cb) {
        exec.execute(() -> doPost(path, formBody, cb));
    }

    void get(String path, JsonCb cb) {
        exec.execute(() -> doGet(path, cb));
    }

    /** Blocking long-poll GET for dedicated background watcher threads (never starves exec pool). */
    JSONObject getLongPollSync(String path, int readTimeoutMs) {
        String base = baseUrl();
        if (base.isEmpty()) return null;
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(base + path).openConnection();
            c.setConnectTimeout(2500);
            c.setReadTimeout(Math.max(4000, readTimeoutMs));
            c.setRequestMethod("GET");
            int code = c.getResponseCode();
            InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (is == null) return null;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                char[] buf = new char[2048];
                int n;
                while ((n = br.read(buf)) >= 0) sb.append(buf, 0, n);
            }
            String raw = sb.toString().trim();
            return raw.startsWith("{") ? new JSONObject(raw) : null;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    void uploadBytes(String path, byte[] data, String contentType, ProgressCb pcb, JsonCb cb) {
        exec.execute(() -> {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(baseUrl() + path).openConnection();
                c.setConnectTimeout(4000);
                c.setReadTimeout(30000);
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", contentType);
                c.setFixedLengthStreamingMode(data.length);
                try (OutputStream os = c.getOutputStream()) {
                    int chunk = 16 * 1024;
                    int off = 0;
                    while (off < data.length) {
                        int len = Math.min(chunk, data.length - off);
                        os.write(data, off, len);
                        off += len;
                        if (pcb != null) pcb.onProgress(Math.min(100, (off * 100) / Math.max(1, data.length)));
                    }
                    os.flush();
                }
                readJson(c, cb);
            } catch (Throwable t) {
                if (cb != null) cb.onDone(false, null, "Upload gagal: " + (t.getMessage() == null ? "timeout" : t.getMessage()));
            } finally {
                if (c != null) c.disconnect();
            }
        });
    }

    void cancelPendingLogos() {
        logoGen.incrementAndGet();
    }

    void fetchIcon(String pkg, BitmapCb cb) {
        if (pkg == null || pkg.isEmpty() || baseUrl().isEmpty()) return;
        Bitmap cached = iconCache.get(pkg);
        if (cached != null) {
            cb.onBitmap(cached);
            return;
        }
        logoExec.execute(() -> {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(baseUrl() + "/api/icon?pkg=" + enc(pkg)).openConnection();
                c.setConnectTimeout(2500);
                c.setReadTimeout(4000);
                if (c.getResponseCode() == 200) {
                    try (InputStream is = c.getInputStream()) {
                        Bitmap b = BitmapFactory.decodeStream(is);
                        if (b != null) {
                            iconCache.put(pkg, b);
                            cb.onBitmap(b);
                        }
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (c != null) c.disconnect();
            }
        });
    }

    void fetchChannelLogo(String logoPath, BitmapCb cb) {
        if (logoPath == null || logoPath.isEmpty() || cb == null) return;
        final String key = "ch:" + logoPath;
        Bitmap cached = iconCache.get(key);
        if (cached != null) {
            cb.onBitmap(cached);
            return;
        }
        final int gen = logoGen.get();
        logoExec.execute(() -> {
            if (logoGen.get() != gen) return;
            HttpURLConnection c = null;
            try {
                String full = logoPath.startsWith("http") ? logoPath : (baseUrl() + logoPath);
                c = (HttpURLConnection) new URL(full).openConnection();
                c.setConnectTimeout(2000);
                c.setReadTimeout(4000);
                if (c.getResponseCode() == 200) {
                    try (InputStream is = c.getInputStream()) {
                        Bitmap b = BitmapFactory.decodeStream(is);
                        if (b != null) {
                            iconCache.put(key, b);
                            if (logoGen.get() == gen) cb.onBitmap(b);
                        }
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (c != null) c.disconnect();
            }
        });
    }

    static String enc(String v) {
        try {
            return URLEncoder.encode(v == null ? "" : v, "UTF-8");
        } catch (Throwable ignored) {
            return "";
        }
    }

    private void doGet(String path, JsonCb cb) {
        String base = baseUrl();
        if (base.isEmpty()) {
            if (cb != null) cb.onDone(false, null, "Mencari IP TV otomatis...");
            return;
        }
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(base + path).openConnection();
            c.setConnectTimeout(3000);
            c.setReadTimeout(path.startsWith("/api/tv_channels") ? 20000 : 5000);
            c.setRequestMethod("GET");
            readJson(c, cb);
        } catch (Throwable t) {
            if (cb != null) cb.onDone(false, null, "HTTP tidak terjangkau (" + host + ":" + PORT + ")");
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private void doPost(String path, String formBody, JsonCb cb) {
        String base = baseUrl();
        if (base.isEmpty()) {
            if (cb != null) cb.onDone(false, null, "IP TV belum ditemukan. Ketuk Pair TV untuk cari otomatis.");
            return;
        }
        HttpURLConnection c = null;
        try {
            byte[] body = (formBody == null ? "" : formBody).getBytes(StandardCharsets.UTF_8);
            c = (HttpURLConnection) new URL(base + path).openConnection();
            c.setConnectTimeout(2500);
            c.setReadTimeout(5000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8");
            c.setFixedLengthStreamingMode(body.length);
            try (OutputStream os = c.getOutputStream()) {
                os.write(body);
            }
            readJson(c, cb);
        } catch (Throwable t) {
            if (cb != null) cb.onDone(false, null, "Gagal terhubung ke " + host + ":" + PORT);
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private void readJson(HttpURLConnection c, JsonCb cb) throws Exception {
        int code = c.getResponseCode();
        InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
        StringBuilder sb = new StringBuilder();
        if (is != null) {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                char[] buf = new char[4096];
                int n;
                while ((n = br.read(buf)) >= 0) sb.append(buf, 0, n);
            }
        }
        String raw = sb.toString().trim();
        JSONObject j = null;
        try {
            if (raw.startsWith("{")) j = new JSONObject(raw);
        } catch (Throwable ignored) {}
        boolean ok = code >= 200 && code < 300 && (j == null || j.optBoolean("ok", true));
        String msg = j != null ? j.optString("msg", ok ? "OK" : "Gagal") : (ok ? "OK" : "HTTP " + code);
        if (cb != null) cb.onDone(ok, j, msg);
    }

    void destroy() {
        exec.shutdownNow();
        logoExec.shutdownNow();
        keyExec.shutdownNow();
        mouseExec.shutdownNow();
        liveTextExec.shutdownNow();
        gamepadExec.shutdownNow();
        touchExec.shutdownNow();
    }
}
