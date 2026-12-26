package com.gathin.tvhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.os.Handler;
import android.util.Log;
import android.util.LruCache;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * High-coverage TV station logo resolver & disk cache for Sparkle TV Recent Channels.
 * - Tier 1 (instant, 0ms cold start): 880+ bundled Indonesian, Malaysian/Astro, Singapore,
 *   Sports, Movies, News, Religious, Kids & Docs channels in res/raw/tv_logos_bundled.tsv.
 * - Tier 2 (background): 7-day cached iptv-org global index (thousands of extra channels),
 *   firing onIndexReady so visible cards refresh automatically.
 * - Tier 3: Direct HTTP(S) URI from Sparkle TV or XMLTV <icon src="..."> from LiveEpg.
 * Automatically tries fallback URLs if a host fails, uses Wikimedia-compliant User-Agent,
 * and converts dark monochrome logos (such as black HBO wordmarks) to crisp white.
 */
final class TvChannelLogos {
    private static final String TAG = "TvChannelLogos";
    private static final String IPTV_ORG_LOGOS_CSV = "https://raw.githubusercontent.com/iptv-org/database/master/data/logos.csv";
    private static final long INDEX_REFRESH_MS = 7L * 24 * 3_600_000L;

    private static final Set<String> INDEX_REGIONS = new HashSet<>(Arrays.asList(
            ".id", ".my", ".sg", ".ph", ".kr", ".jp", ".qa", ".uk", ".us", ".au", ".fr", ".de", ".hk", ".tw", ".th", ".in"
    ));

    private static final String[] PREFIX_FAMILIES = {
            "tvrisport", "tvriworld", "tvri", "rcti", "sctv", "indosiar", "transtv", "trans7",
            "mnctv", "mncsports", "gtv", "inews", "antv", "tvone", "metrotv", "kompastv",
            "mdtv", "moji", "mentaritv", "btv", "rtv", "sindonews", "nusantara", "garuda",
            "cnnindonesia", "cnbcindonesia", "jawapos", "sinpo", "elshinta", "magna",
            "championstv", "sportstars", "soccerchannel", "bein1", "bein2", "bein3", "bein",
            "spotv2", "spotv", "assp1", "assp2", "assp3", "assp4", "astro",
            "hbohits", "hbosignature", "hbofamily", "hbo", "cinemax", "axn", "warnertv",
            "discovery", "natgeowild", "natgeo", "cartoonnetwork", "nickelodeon", "disney"
    };

    private final Context appCtx;
    private final File cacheDir;
    private final File indexFile;
    private final Handler main;
    private final Runnable onIndexReady;
    private final ExecutorService exec = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "tvhome-ch-logos");
        t.setDaemon(true);
        return t;
    });
    private final LruCache<String, Bitmap> mem = new LruCache<String, Bitmap>(4 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };
    private final Map<String, String> bundled = new HashMap<>(1024);
    private final Map<String, String> dynamicIndex = new ConcurrentHashMap<>();
    private final Set<String> failedKeys = Collections.synchronizedSet(new HashSet<>());
    private volatile boolean indexLoaded;
    private volatile boolean indexLoading;

    TvChannelLogos(Context ctx, Handler mainHandler, Runnable onIndexReady) {
        this.appCtx = ctx.getApplicationContext();
        this.cacheDir = new File(appCtx.getCacheDir(), "tv_ch_logos_v3");
        if (!cacheDir.exists()) cacheDir.mkdirs();
        this.indexFile = new File(appCtx.getCacheDir(), "tv_logos_idx_v2.txt");
        this.main = mainHandler;
        this.onIndexReady = onIndexReady;
        loadBundledSync();
        ensureIndexAsync();
    }

    private void loadBundledSync() {
        try (InputStream is = appCtx.getResources().openRawResource(R.raw.tv_logos_bundled);
             BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                int tab = line.indexOf('\t');
                if (tab > 0 && tab + 1 < line.length()) {
                    bundled.put(line.substring(0, tab), line.substring(tab + 1));
                }
            }
            Log.i(TAG, "Loaded " + bundled.size() + " bundled TV logos");
        } catch (Throwable t) {
            Log.w(TAG, "Failed loading bundled logos: " + t);
        }
    }

    private void ensureIndexAsync() {
        if (indexLoading || exec.isShutdown()) return;
        indexLoading = true;
        exec.execute(() -> {
            int before = dynamicIndex.size();
            try {
                if (indexFile.exists() && indexFile.length() > 1024) {
                    loadIndexFromDisk();
                }
                boolean stale = !indexFile.exists() || indexFile.length() < 1024
                        || (System.currentTimeMillis() - indexFile.lastModified() > INDEX_REFRESH_MS);
                if (stale) {
                    syncIptvOrgIndex();
                }
            } catch (Throwable ignored) {
            } finally {
                indexLoaded = true;
                indexLoading = false;
                if (dynamicIndex.size() > before) {
                    failedKeys.clear();
                    if (onIndexReady != null) main.post(onIndexReady);
                }
            }
        });
    }

    private void loadIndexFromDisk() {
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream(indexFile), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                int tab = line.indexOf('\t');
                if (tab > 0 && tab + 1 < line.length()) {
                    dynamicIndex.putIfAbsent(line.substring(0, tab), line.substring(tab + 1));
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void syncIptvOrgIndex() {
        HttpURLConnection conn = null;
        File tmp = new File(indexFile.getParentFile(), "tv_logos_idx_v2.tmp");
        try {
            conn = (HttpURLConnection) new URL(IPTV_ORG_LOGOS_CSV).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(20000);
            conn.setRequestProperty("User-Agent", "CleanYourTV/2.7 (https://github.com/ihsnazdl/cleanyourtv)");
            if (conn.getResponseCode() != 200) return;
            Map<String, String> collected = new HashMap<>();
            Map<String, Integer> prio = new HashMap<>();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                String line = br.readLine();
                while ((line = br.readLine()) != null) {
                    int c1 = line.indexOf(',');
                    if (c1 <= 0) continue;
                    String cid = line.substring(0, c1).trim();
                    int dot = cid.lastIndexOf('.');
                    if (dot <= 0) continue;
                    String suffix = cid.substring(dot).toLowerCase(Locale.ROOT);
                    if (!INDEX_REGIONS.contains(suffix)) continue;
                    int httpIdx = line.indexOf(",http");
                    if (httpIdx <= c1) continue;
                    String url = line.substring(httpIdx + 1).trim();
                    String lowUrl = url.toLowerCase(Locale.ROOT);
                    if (lowUrl.contains("postimg.cc") || lowUrl.contains("ibb.co")) continue;
                    if (lowUrl.endsWith(".svg") && !lowUrl.contains("/thumb/")) continue;
                    String beforeUrl = line.substring(0, httpIdx);
                    int fmtComma = beforeUrl.lastIndexOf(',');
                    String fmt = fmtComma >= 0 ? beforeUrl.substring(fmtComma + 1).trim().toUpperCase(Locale.ROOT) : "";
                    if ("SVG".equals(fmt)) continue;

                    String normKey = normaliseChannelKey(cid.substring(0, dot));
                    if (normKey.length() < 2) continue;
                    int score = (".id".equals(suffix) ? 40 : ((".my".equals(suffix) || ".sg".equals(suffix)) ? 25 : 10))
                            + ("PNG".equals(fmt) || lowUrl.endsWith(".png") ? 10 : 0)
                            + (lowUrl.contains("i.imgur.com") ? 6 : (lowUrl.contains("wikimedia.org") ? 4 : 0));
                    Integer cur = prio.get(normKey);
                    if (cur == null || score > cur) {
                        prio.put(normKey, score);
                        collected.put(normKey, url);
                    }
                }
            }
            if (collected.size() > 200) {
                try (FileOutputStream fos = new FileOutputStream(tmp)) {
                    StringBuilder sb = new StringBuilder();
                    for (Map.Entry<String, String> e : collected.entrySet()) {
                        sb.append(e.getKey()).append('\t').append(e.getValue()).append('\n');
                    }
                    fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                }
                //noinspection ResultOfMethodCallIgnored
                tmp.renameTo(indexFile);
                dynamicIndex.putAll(collected);
                Log.i(TAG, "Indexed " + collected.size() + " extra global TV logos");
            }
        } catch (Throwable ignored) {
        } finally {
            if (conn != null) conn.disconnect();
            //noinspection ResultOfMethodCallIgnored
            if (tmp.exists()) tmp.delete();
        }
    }

    void clearMemory() {
        mem.evictAll();
        failedKeys.clear();
    }

    void shutdown() {
        exec.shutdownNow();
        mem.evictAll();
    }

    void bind(ImageView logoView, TextView titleView, String channelName,
              String directHttpUrl, String epgIconUrl) {
        if (logoView == null) return;
        String key = normaliseChannelKey(channelName);
        logoView.setTag(key);
        if (key.isEmpty()) {
            logoView.setImageBitmap(null);
            logoView.setVisibility(View.GONE);
            if (titleView != null) titleView.setVisibility(View.VISIBLE);
            return;
        }
        Bitmap hit = mem.get(key);
        if (hit != null) {
            logoView.setImageBitmap(hit);
            logoView.setVisibility(View.VISIBLE);
            if (titleView != null) titleView.setVisibility(View.GONE);
            return;
        }
        logoView.setImageBitmap(null);
        logoView.setVisibility(View.GONE);
        if (titleView != null) titleView.setVisibility(View.VISIBLE);
        if (failedKeys.contains(key) || exec.isShutdown()) return;

        final List<String> candidates = resolveUrls(channelName, key, directHttpUrl, epgIconUrl);
        if (candidates.isEmpty()) {
            Log.i(TAG, "No logo URL matched for channel='" + channelName + "' key='" + key + "'");
            if (indexLoaded) failedKeys.add(key);
            return;
        }
        exec.execute(() -> {
            Bitmap bmp = loadFromDiskOrUrls(key, candidates);
            if (bmp != null) {
                mem.put(key, bmp);
                final Bitmap ready = bmp;
                main.post(() -> {
                    if (key.equals(logoView.getTag())) {
                        logoView.setImageBitmap(ready);
                        logoView.setVisibility(View.VISIBLE);
                        if (titleView != null) titleView.setVisibility(View.GONE);
                    }
                });
            } else {
                Log.w(TAG, "Failed downloading logo for channel='" + channelName + "' key='" + key + "' urls=" + candidates.size());
                if (indexLoaded) failedKeys.add(key);
            }
        });
    }

    private List<String> resolveUrls(String rawName, String primaryKey, String directHttpUrl, String epgIconUrl) {
        LinkedHashSet<String> urls = new LinkedHashSet<>();
        List<String> keys = buildLookupKeys(rawName, primaryKey);

        for (String k : keys) {
            String u = bundled.get(k);
            if (u != null) urls.add(u);
        }
        if (!dynamicIndex.isEmpty()) {
            for (String k : keys) {
                String u = dynamicIndex.get(k);
                if (u != null) urls.add(u);
            }
        }
        // Prefix family fallback (e.g. "tvrisumut" -> "tvri", "rctiplus" -> "rcti", "sindonewstvhd" -> "sindonews")
        if (urls.isEmpty()) {
            for (String fam : PREFIX_FAMILIES) {
                if (primaryKey.startsWith(fam)) {
                    String u = bundled.get(fam);
                    if (u != null) {
                        urls.add(u);
                        break;
                    }
                }
            }
        }
        if (directHttpUrl != null && (directHttpUrl.startsWith("http://") || directHttpUrl.startsWith("https://"))) {
            urls.add(directHttpUrl);
        }
        if (epgIconUrl != null && (epgIconUrl.startsWith("http://") || epgIconUrl.startsWith("https://"))) {
            urls.add(epgIconUrl);
        }
        return new ArrayList<>(urls);
    }

    private static List<String> buildLookupKeys(String rawName, String primaryKey) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (!primaryKey.isEmpty()) out.add(primaryKey);

        // Also keep a version without stripping "indonesia" for cnnindonesia / cnbcindonesia
        String rawCompact = compactOnly(stripDecorations(rawName));
        if (!rawCompact.isEmpty()) out.add(rawCompact);

        List<String> base = new ArrayList<>(out);
        for (String k : base) {
            if (k.length() > 3 && (k.endsWith("id") || k.endsWith("my") || k.endsWith("sg"))) {
                out.add(k.substring(0, k.length() - 2));
            }
            if (k.endsWith("tv") && k.length() > 3) {
                out.add(k.substring(0, k.length() - 2));
            } else if (!k.endsWith("tv") && k.length() >= 2) {
                out.add(k + "tv");
            }
            if (k.endsWith("channel") && k.length() > 8) {
                out.add(k.substring(0, k.length() - 7));
            }
            if (k.endsWith("indonesia") && k.length() > 10) {
                out.add(k.substring(0, k.length() - 9));
            }
        }
        return new ArrayList<>(out);
    }

    private static String stripDecorations(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        // Strip bracketed tags like [HD], (ID), (Backup)
        s = s.replaceAll("\\[[^\\]]*\\]", " ").replaceAll("\\([^)]*\\)", " ").trim();
        // Strip category/country prefix before | or : or " - "
        int pipe = s.lastIndexOf('|');
        if (pipe >= 0 && pipe + 1 < s.length()) s = s.substring(pipe + 1).trim();
        int colon = s.indexOf(':');
        if (colon > 0 && colon <= 12 && colon + 1 < s.length()) s = s.substring(colon + 1).trim();
        int dash = s.indexOf(" - ");
        if (dash > 0 && dash <= 12 && dash + 3 < s.length()) s = s.substring(dash + 3).trim();
        // Strip leading channel number like "01. RCTI", "12 RCTI"
        s = s.replaceFirst("^\\d{1,4}[\\.)\\-\\s]+(?=[A-Za-z])", "");
        return s.trim();
    }

    private static String compactOnly(String s) {
        String lower = s.toLowerCase(Locale.ROOT)
                .replaceAll("\\b(fhd|uhd|hd|sd|4k|vip|raw|hevc|h265|50fps|60fps|backup|alt|live)\\b", " ");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) sb.append(c);
        }
        return sb.toString();
    }

    static String normaliseChannelKey(String raw) {
        String s = stripDecorations(raw);
        String lower = s.toLowerCase(Locale.ROOT)
                .replaceAll("\\b(fhd|uhd|hd|sd|4k|vip|raw|hevc|h265|50fps|60fps|backup|alt|live|nasional|lokal|local)\\b", " ");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) sb.append(c);
        }
        return sb.toString();
    }

    private Bitmap loadFromDiskOrUrls(String key, List<String> urls) {
        File f = new File(cacheDir, key + ".png");
        if (f.exists() && f.length() > 100) {
            Bitmap cached = decodeLogoFile(f);
            if (cached != null) return cached;
        }
        for (String urlStr : urls) {
            Bitmap decoded = downloadAndDecode(urlStr);
            if (decoded != null) {
                try (FileOutputStream fos = new FileOutputStream(f)) {
                    decoded.compress(Bitmap.CompressFormat.PNG, 92, fos);
                } catch (Throwable ignored) {
                }
                return decoded;
            }
        }
        return null;
    }

    private static Bitmap downloadAndDecode(String urlStr) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(7000);
            conn.setInstanceFollowRedirects(true);
            if (urlStr.contains("wikimedia.org") || urlStr.contains("wikipedia.org")) {
                conn.setRequestProperty("User-Agent", "CleanYourTV/2.7 (https://github.com/ihsnazdl/cleanyourtv)");
            } else {
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 10; Android TV) AppleWebKit/537.36");
            }
            int code = conn.getResponseCode();
            if (code != 200) return null;
            byte[] bytes;
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n, total = 0;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > 1536 * 1024) return null;
                    bos.write(buf, 0, n);
                }
                bytes = bos.toByteArray();
            }
            if (bytes.length < 100) return null;
            return decodeAndEnhance(bytes);
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static Bitmap decodeLogoFile(File f) {
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeFile(f.getAbsolutePath(), opts);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Bitmap decodeAndEnhance(byte[] bytes) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

        int sample = 1;
        while (bounds.outWidth / (sample * 2) >= 260 && bounds.outHeight / (sample * 2) >= 120) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
        if (bmp == null) return null;

        int w = bmp.getWidth(), h = bmp.getHeight();
        if (w > 240 || h > 84) {
            float sc = Math.min(240f / w, 84f / h);
            int nw = Math.max(1, Math.round(w * sc));
            int nh = Math.max(1, Math.round(h * sc));
            Bitmap scaled = Bitmap.createScaledBitmap(bmp, nw, nh, true);
            if (scaled != bmp) bmp.recycle();
            bmp = scaled;
        }

        int darkMode = classifyDarkness(bmp);
        if (darkMode == 1) {
            // Pure dark monochrome wordmark (e.g. black HBO) -> crisp white
            Bitmap white = Bitmap.createBitmap(bmp.getWidth(), bmp.getHeight(), Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(white);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            p.setColorFilter(new PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN));
            c.drawBitmap(bmp, 0, 0, p);
            bmp.recycle();
            return white;
        } else if (darkMode == 2) {
            // Dark colored logo (e.g. dark-navy CNBC Indonesia, TVRI) -> subtle light-frosted pill so it pops on dark cards
            int padX = Math.max(12, Math.round(bmp.getWidth() * 0.10f));
            int padY = Math.max(7, Math.round(bmp.getHeight() * 0.12f));
            int pw = Math.min(248, bmp.getWidth() + padX * 2);
            int ph = Math.min(88, bmp.getHeight() + padY * 2);
            Bitmap pill = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(pill);
            Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
            bg.setColor(0xE8F2F6FC);
            float rad = Math.min(14f, ph * 0.24f);
            c.drawRoundRect(0, 0, pw, ph, rad, rad, bg);
            float left = (pw - bmp.getWidth()) * 0.5f;
            float top = (ph - bmp.getHeight()) * 0.5f;
            Paint imgPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            c.drawBitmap(bmp, left, top, imgPaint);
            bmp.recycle();
            return pill;
        }
        return bmp;
    }

    /**
     * Returns 0 = bright/opaque enough as-is, 1 = dark monochrome (tint white),
     * 2 = dark colored on transparent background (needs light-frosted pill).
     */
    private static int classifyDarkness(Bitmap bmp) {
        int w = bmp.getWidth(), h = bmp.getHeight();
        int stepX = Math.max(1, w / 20);
        int stepY = Math.max(1, h / 12);
        long opaque = 0, total = 0, darkOpaque = 0;
        double sumLum = 0, sumSat = 0;
        for (int y = 0; y < h; y += stepY) {
            for (int x = 0; x < w; x += stepX) {
                total++;
                int px = bmp.getPixel(x, y);
                int a = Color.alpha(px);
                if (a < 80) continue;
                opaque++;
                int r = Color.red(px), g = Color.green(px), b = Color.blue(px);
                int mx = Math.max(r, Math.max(g, b));
                int mn = Math.min(r, Math.min(g, b));
                double lum = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0;
                sumLum += lum;
                if (lum < 0.26) darkOpaque++;
                sumSat += mx == 0 ? 0.0 : (double) (mx - mn) / mx;
            }
        }
        if (opaque == 0 || opaque > total * 0.92) return 0;
        double avgLum = sumLum / opaque;
        double avgSat = sumSat / opaque;
        double darkRatio = (double) darkOpaque / opaque;
        if (avgLum < 0.28 && avgSat < 0.22) return 1;
        if (avgLum < 0.27 || (avgLum < 0.34 && darkRatio > 0.62)) return 2;
        return 0;
    }
}
