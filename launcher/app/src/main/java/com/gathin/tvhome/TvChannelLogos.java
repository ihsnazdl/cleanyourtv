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
            ".id", ".my", ".sg", ".ph", ".kr", ".jp", ".qa", ".uk", ".us", ".au", ".fr", ".de", ".hk", ".tw", ".th", ".in", ".ru"
    ));

    /**
     * Canonical rebrand & abbreviation aliases so channels stay accurate even when playlists
     * rename, abbreviate, or use old/new station names.
     */
    private static final Map<String, String> CANONICAL_ALIASES = new HashMap<>();
    static {
        CANONICAL_ALIASES.put("hbosign", "hbosignature");
        CANONICAL_ALIASES.put("hbofam", "hbofamily");
        CANONICAL_ALIASES.put("natgeo", "nationalgeographic");
        CANONICAL_ALIASES.put("natgeowild", "nationalgeographicwild");
        CANONICAL_ALIASES.put("cn", "cartoonnetwork");
        CANONICAL_ALIASES.put("nick", "nickelodeon");
        CANONICAL_ALIASES.put("net", "mdtv");
        CANONICAL_ALIASES.put("nettv", "mdtv");
        CANONICAL_ALIASES.put("ochannel", "moji");
        CANONICAL_ALIASES.put("mncnews", "sindonews");
        CANONICAL_ALIASES.put("beritasatu", "btv");
        CANONICAL_ALIASES.put("globaltv", "gtv");
        CANONICAL_ALIASES.put("rajawalitv", "rtv");
        CANONICAL_ALIASES.put("matchfutbol1", "matchfootball1");
        CANONICAL_ALIASES.put("matchfutbol2", "matchfootball2");
        CANONICAL_ALIASES.put("matchfutbol3", "matchfootball3");
        CANONICAL_ALIASES.put("tv9my", "tv9");
        CANONICAL_ALIASES.put("tv9malaysia", "tv9");
        CANONICAL_ALIASES.put("ch5sg", "ch5");
        CANONICAL_ALIASES.put("ch8sg", "ch8");
        CANONICAL_ALIASES.put("chusg", "chu");
        CANONICAL_ALIASES.put("channel5sg", "channel5");
        CANONICAL_ALIASES.put("channel8sg", "channel8");
        CANONICAL_ALIASES.put("channelusg", "channelu");
        CANONICAL_ALIASES.put("tvnkr", "tvn");
        CANONICAL_ALIASES.put("tvnasia", "tvn");
        CANONICAL_ALIASES.put("tvnmoviesasia", "tvnmovies");
    }

    /**
     * Strictly safe prefix families ONLY for Indonesian national quality/regional variants
     * (never short ambiguous prefixes like "rtv", "btv", "astro", "hbo", "bein", "disney").
     */
    private static final String[] SAFE_ID_PREFIXES = {
            "tvrisport", "tvriworld", "tvri", "rcti", "sctv", "indosiar", "transtv", "trans7",
            "mnctv", "inews", "antv", "tvone", "metrotv", "kompastv",
            "mdtv", "mentaritv", "sindonews", "nusantara", "garuda",
            "cnnindonesia", "cnbcindonesia", "jawapos", "sinpo", "elshinta"
    };

    private static final Set<String> SAFE_QUALITY_SUFFIXES = new HashSet<>(Arrays.asList(
            "id", "hd", "fhd", "uhd", "sd", "4k", "v", "vplus", "plus", "digital", "dens",
            "vision", "visionplus", "vidio", "indihome", "mnc", "transvision", "kvision",
            "nasional", "utama", "1", "2", "3", "4", "a", "b", "c", "s1", "s2", "s3", "tv"
    ));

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
    static final class LogoStyle {
        final boolean lightCard;
        final int accentColor;
        LogoStyle(boolean lightCard, int accentColor) {
            this.lightCard = lightCard;
            this.accentColor = accentColor;
        }
    }

    private static volatile TvChannelLogos latestInstance;

    private final LruCache<String, Bitmap> mem = new LruCache<String, Bitmap>(4 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };
    private final Map<String, LogoStyle> styleCache = new ConcurrentHashMap<>();
    private final Map<String, String> bundled = new HashMap<>(1024);
    private final Map<String, String> dynamicIndex = new ConcurrentHashMap<>();
    private final Set<String> failedKeys = Collections.synchronizedSet(new HashSet<>());
    private volatile boolean indexLoaded;
    private volatile boolean indexLoading;

    TvChannelLogos(Context ctx, Handler mainHandler, Runnable onIndexReady) {
        this.appCtx = ctx.getApplicationContext();
        this.cacheDir = new File(appCtx.getCacheDir(), "tv_ch_logos_v11");
        if (!cacheDir.exists()) cacheDir.mkdirs();
        this.indexFile = new File(appCtx.getCacheDir(), "tv_logos_idx_v4.txt");
        this.main = mainHandler;
        this.onIndexReady = onIndexReady;
        latestInstance = this;
        loadBundledSync();
        cleanupOldCacheDirsAsync();
        ensureIndexAsync();
    }

    private void cleanupOldCacheDirsAsync() {
        exec.execute(() -> {
            for (String old : new String[]{"tv_ch_logos_v2", "tv_ch_logos_v3", "tv_ch_logos_v4", "tv_ch_logos_v5", "tv_ch_logos_v6", "tv_ch_logos_v7", "tv_ch_logos_v8", "tv_ch_logos_v9", "tv_ch_logos_v10"}) {
                try {
                    File d = new File(appCtx.getCacheDir(), old);
                    if (d.exists() && d.isDirectory()) {
                        File[] files = d.listFiles();
                        if (files != null) {
                            for (File f : files) {
                                //noinspection ResultOfMethodCallIgnored
                                f.delete();
                            }
                        }
                        //noinspection ResultOfMethodCallIgnored
                        d.delete();
                    }
                } catch (Throwable ignored) {}
            }
            for (String oldIdxName : new String[]{"tv_logos_idx_v2.txt", "tv_logos_idx_v3.txt"}) {
                try {
                    File oldIdx = new File(appCtx.getCacheDir(), oldIdxName);
                    //noinspection ResultOfMethodCallIgnored
                    if (oldIdx.exists()) oldIdx.delete();
                } catch (Throwable ignored) {}
            }
        });
    }

    /** Returns PNG bytes of the station logo for Web/APK Remote (/api/ch_logo), loading & caching on demand. */
    static byte[] loadLogoPngBytes(Context ctx, String channelName, String epgIconUrl) {
        return loadLogoPngBytes(ctx, channelName, null, epgIconUrl);
    }

    /** Returns PNG bytes prioritizing exact Sparkle/playlist directHttpUrl for non-core channels. */
    static byte[] loadLogoPngBytes(Context ctx, String channelName, String directHttpUrl, String epgIconUrl) {
        if (ctx == null || channelName == null || channelName.trim().isEmpty()) return null;
        String primaryKey = normaliseChannelKey(channelName);
        TvChannelLogos inst = latestInstance;
        if (inst == null) {
            inst = new TvChannelLogos(ctx.getApplicationContext(),
                    new Handler(android.os.Looper.getMainLooper()), null);
        }
        String cacheKey = inst.buildCacheKey(channelName, primaryKey, directHttpUrl);
        if (cacheKey.isEmpty()) return null;
        File f = new File(inst.cacheDir, cacheKey + ".png");
        if (f.exists() && f.length() > 100) {
            byte[] disk = readFileBytes(f);
            if (disk != null && disk.length > 100) return disk;
        }
        List<String> urls = inst.resolveUrls(channelName, primaryKey, directHttpUrl, epgIconUrl);
        if (urls.isEmpty()) return null;
        Bitmap bmp = inst.loadFromDiskOrUrls(cacheKey, urls);
        if (bmp != null) {
            LogoStyle st = analyzeLogoStyle(bmp);
            inst.mem.put(cacheKey, bmp);
            inst.styleCache.put(cacheKey, st);
            if (f.exists() && f.length() > 100) {
                byte[] disk = readFileBytes(f);
                if (disk != null && disk.length > 100) return disk;
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream(4096);
            bmp.compress(Bitmap.CompressFormat.PNG, 92, bos);
            return bos.toByteArray();
        }
        return null;
    }

    /** True if this channel's cached logo is dark-colored (e.g. MNCTV, Kompas TV) and needs a light frosted card/pill background. */
    static boolean isLightBgNeeded(Context ctx, String channelName) {
        return isLightBgNeeded(ctx, channelName, null);
    }

    static boolean isLightBgNeeded(Context ctx, String channelName, String directHttpUrl) {
        if (ctx == null || channelName == null || channelName.trim().isEmpty()) return false;
        String primaryKey = normaliseChannelKey(channelName);
        TvChannelLogos inst = latestInstance;
        String cacheKey = inst != null
                ? inst.buildCacheKey(channelName, primaryKey, directHttpUrl)
                : primaryKey;
        if (cacheKey.isEmpty()) return false;
        if (inst != null) {
            LogoStyle cached = inst.styleCache.get(cacheKey);
            if (cached != null) return cached.lightCard;
            Bitmap bmp = inst.mem.get(cacheKey);
            if (bmp != null) {
                LogoStyle st = analyzeLogoStyle(bmp);
                inst.styleCache.put(cacheKey, st);
                return st.lightCard;
            }
            File f = new File(inst.cacheDir, cacheKey + ".png");
            if (f.exists() && f.length() > 100) {
                Bitmap diskBmp = decodeLogoFile(f);
                if (diskBmp != null) {
                    LogoStyle st = analyzeLogoStyle(diskBmp);
                    inst.mem.put(cacheKey, diskBmp);
                    inst.styleCache.put(cacheKey, st);
                    return st.lightCard;
                }
            }
        }
        // Fast hint before first download for well-known dark/low-contrast transparent ID logos
        return "mnctv".equals(primaryKey) || "kompastv".equals(primaryKey) || "cnbcindonesia".equals(primaryKey)
                || "cnbcid".equals(primaryKey) || "cnnindonesia".equals(primaryKey) || "cnnid".equals(primaryKey)
                || "tvri".equals(primaryKey) || "ntv".equals(primaryKey) || "nusantaratv".equals(primaryKey)
                || "sindonews".equals(primaryKey) || "sindonewstv".equals(primaryKey);
    }

    private static byte[] readFileBytes(File f) {
        try (FileInputStream fis = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream((int) Math.min(f.length(), 262144));
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        } catch (Throwable ignored) {
            return null;
        }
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
                    boolean isSea = ".id".equals(suffix) || ".my".equals(suffix) || ".sg".equals(suffix);
                    boolean isAsia = isSea || ".hk".equals(suffix) || ".kr".equals(suffix) || ".jp".equals(suffix) || ".tw".equals(suffix) || ".ph".equals(suffix) || ".th".equals(suffix);
                    // Prevent foreign countries (e.g. German n-tv, Russian RTVi, Canadian GTV) from ever
                    // hijacking Indonesian bundled channels or short ambiguous <=4-char acronyms!
                    if (!isSea && (bundled.containsKey(normKey) || normKey.length() <= 4)) continue;
                    int score = (".id".equals(suffix) ? 55 : (isSea ? 35 : (isAsia ? 22 : 10)))
                            + ("PNG".equals(fmt) || lowUrl.endsWith(".png") ? 10 : 0)
                            + (lowUrl.contains("wikimedia.org") || lowUrl.contains("githubusercontent.com") ? 10
                            : (lowUrl.contains("i.imgur.com") ? -4 : 0));
                    Integer cur = prio.get(normKey);
                    if (cur == null || score > cur) {
                        prio.put(normKey, score);
                        collected.put(normKey, url);
                    }
                    // Also index regional Asia suffix stripped (e.g. tvNAsia.hk -> tvn, HBOAsia.sg -> hbo)
                    if (isAsia && normKey.endsWith("asia") && normKey.length() >= 7) {
                        String strippedAsia = normKey.substring(0, normKey.length() - 4);
                        if (!bundled.containsKey(strippedAsia)) {
                            Integer curA = prio.get(strippedAsia);
                            int sA = score - 2;
                            if (curA == null || sA > curA) {
                                prio.put(strippedAsia, sA);
                                collected.put(strippedAsia, url);
                            }
                        }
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
        styleCache.clear();
        failedKeys.clear();
    }

    void shutdown() {
        exec.shutdownNow();
        mem.evictAll();
        styleCache.clear();
    }

    void bind(ImageView logoView, TextView titleView, String channelName,
              String directHttpUrl, String epgIconUrl) {
        bind(logoView, titleView, null, null, null, channelName, directHttpUrl, epgIconUrl);
    }

    void bind(ImageView logoView, TextView titleView, View cardBgView, TextView badgeView, TextView epgView,
              String channelName, String directHttpUrl, String epgIconUrl) {
        if (logoView == null) return;
        String primaryKey = normaliseChannelKey(channelName);
        String cacheKey = buildCacheKey(channelName, primaryKey, directHttpUrl);
        logoView.setTag(cacheKey);
        if (cacheKey.isEmpty()) {
            logoView.setImageBitmap(null);
            logoView.setVisibility(View.GONE);
            if (titleView != null) titleView.setVisibility(View.VISIBLE);
            return;
        }
        Bitmap hit = mem.get(cacheKey);
        if (hit != null) {
            logoView.setImageBitmap(hit);
            logoView.setVisibility(View.VISIBLE);
            if (titleView != null) titleView.setVisibility(View.GONE);
            LogoStyle st = styleCache.get(cacheKey);
            if (st == null) {
                st = analyzeLogoStyle(hit);
                styleCache.put(cacheKey, st);
            }
            applyAdaptiveCardBg(cardBgView, badgeView, titleView, epgView, st);
            return;
        }
        logoView.setImageBitmap(null);
        logoView.setVisibility(View.GONE);
        if (titleView != null) titleView.setVisibility(View.VISIBLE);
        if (failedKeys.contains(cacheKey) || exec.isShutdown()) return;

        final List<String> candidates = resolveUrls(channelName, primaryKey, directHttpUrl, epgIconUrl);
        if (candidates.isEmpty()) {
            Log.i(TAG, "No logo URL matched for channel='" + channelName + "' key='" + primaryKey + "'");
            if (indexLoaded) failedKeys.add(cacheKey);
            return;
        }
        exec.execute(() -> {
            Bitmap bmp = loadFromDiskOrUrls(cacheKey, candidates);
            if (bmp != null) {
                LogoStyle st = analyzeLogoStyle(bmp);
                mem.put(cacheKey, bmp);
                styleCache.put(cacheKey, st);
                final Bitmap ready = bmp;
                final LogoStyle readyStyle = st;
                main.post(() -> {
                    if (cacheKey.equals(logoView.getTag())) {
                        logoView.setImageBitmap(ready);
                        logoView.setVisibility(View.VISIBLE);
                        if (titleView != null) titleView.setVisibility(View.GONE);
                        applyAdaptiveCardBg(cardBgView, badgeView, titleView, epgView, readyStyle);
                    }
                });
            } else {
                Log.w(TAG, "Failed downloading logo for channel='" + channelName + "' key='" + cacheKey + "' urls=" + candidates.size());
                if (indexLoaded) failedKeys.add(cacheKey);
            }
        });
    }

    private static void applyAdaptiveCardBg(View cardBgView, TextView badgeView, TextView titleView,
                                            TextView epgView, LogoStyle style) {
        // ONLY adapt card background for dark colored logos (e.g. MNCTV, Kompas TV, CNBC ID, TVRI)
        // that previously needed a white sticker pill. Leave bright/normal logos (ANTV, Indosiar,
        // tvOne, RCTI, SCTV, RTV, etc.) 100% untouched on their original sleek dark card!
        if (cardBgView == null || style == null || !style.lightCard) return;
        float d = cardBgView.getResources().getDisplayMetrics().density;
        int acc = style.accentColor;
        int topCol = blendRgb(0xF4F1F6FE, acc, 0.12f, 0xEC);
        int botCol = blendRgb(0xECE1ECFA, acc, 0.18f, 0xE4);
        if (badgeView != null) badgeView.setTextColor(darkenColor(acc, 0.65f));
        if (epgView != null) epgView.setTextColor(0xE00F172A);
        if (titleView != null) titleView.setTextColor(0xFF0F172A);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                new int[]{topCol, botCol});
        bg.setCornerRadius(14f * d);
        cardBgView.setBackground(bg);
    }

    private static int blendRgb(int base, int accent, float ratio, int alpha) {
        int br = Color.red(base), bg = Color.green(base), bb = Color.blue(base);
        int ar = Color.red(accent), ag = Color.green(accent), ab = Color.blue(accent);
        int r = Math.round(br * (1f - ratio) + ar * ratio);
        int g = Math.round(bg * (1f - ratio) + ag * ratio);
        int b = Math.round(bb * (1f - ratio) + ab * ratio);
        return Color.argb(alpha, Math.max(0, Math.min(255, r)),
                Math.max(0, Math.min(255, g)), Math.max(0, Math.min(255, b)));
    }

    private static int darkenColor(int col, float factor) {
        float[] hsv = new float[3];
        Color.colorToHSV(col, hsv);
        hsv[1] = Math.max(hsv[1], 0.45f);
        hsv[2] = Math.min(hsv[2] * factor, 0.52f);
        return Color.HSVToColor(0xFF, hsv);
    }

    private static int brightenColor(int col) {
        float[] hsv = new float[3];
        Color.colorToHSV(col, hsv);
        if (hsv[1] < 0.18f) return 0xFF5CE1E6;
        hsv[1] = Math.min(0.85f, Math.max(0.45f, hsv[1]));
        hsv[2] = Math.max(0.88f, hsv[2]);
        return Color.HSVToColor(0xFF, hsv);
    }

    private static boolean isHttpUrl(String u) {
        return u != null && (u.startsWith("http://") || u.startsWith("https://"));
    }

    private static String shortUrlHash(String url) {
        int h1 = 0x811c9dc5;
        int h2 = 0x01000193;
        for (int i = 0; i < url.length(); i++) {
            int c = url.charAt(i);
            h1 = (h1 ^ c) * 0x01000193;
            h2 = ((h2 << 5) - h2) ^ c;
        }
        return String.format(Locale.ROOT, "%08x%04x", h1, h2 & 0xFFFF);
    }

    private boolean hasCatalogTransparentMatch(String rawName, String primaryKey) {
        for (String k : buildLookupKeys(rawName, primaryKey)) {
            if (bundled.containsKey(k)) return true;
        }
        if (!dynamicIndex.isEmpty()) {
            if (primaryKey != null && !primaryKey.isEmpty() && dynamicIndex.containsKey(primaryKey)) return true;
            String compact = compactOnly(stripDecorations(rawName));
            if (!compact.isEmpty() && dynamicIndex.containsKey(compact)) return true;
        }
        return false;
    }

    private String buildCacheKey(String rawName, String primaryKey, String directHttpUrl) {
        // Use clean primaryKey when a verified wide transparent catalog logo exists;
        // append short URL hash ONLY when falling back to direct Sparkle/playlist URLs
        // (e.g. niche/unbundled channels or live event streams) so they never collide.
        if (isHttpUrl(directHttpUrl) && !hasCatalogTransparentMatch(rawName, primaryKey)) {
            String base = primaryKey == null ? "" : primaryKey;
            if (base.length() > 28) base = base.substring(0, 28);
            return (base.isEmpty() ? "u" : base) + "_" + shortUrlHash(directHttpUrl);
        }
        return primaryKey == null ? "" : primaryKey;
    }

    private List<String> resolveUrls(String rawName, String primaryKey, String directHttpUrl, String epgIconUrl) {
        LinkedHashSet<String> urls = new LinkedHashSet<>();
        boolean hasDirect = isHttpUrl(directHttpUrl);
        boolean hasContentDirect = directHttpUrl != null && directHttpUrl.startsWith("content://");
        List<String> keys = buildLookupKeys(rawName, primaryKey);

        // 1. Verified wide transparent bundled PNGs FIRST (crisp, full-size on horizontal TV cards!)
        for (String k : keys) {
            String u = bundled.get(k);
            if (u != null) urls.add(u);
        }

        // 2. Global iptv-org dynamicIndex: ONLY exact normalized key when no bundled logo matched
        //    (never synthetic +tv guesses that could hijack unrelated channels!)
        if (urls.isEmpty() && !dynamicIndex.isEmpty()) {
            String uExact = primaryKey.isEmpty() ? null : dynamicIndex.get(primaryKey);
            if (uExact != null) {
                urls.add(uExact);
            } else {
                String compact = compactOnly(stripDecorations(rawName));
                if (!compact.isEmpty()) {
                    String uComp = dynamicIndex.get(compact);
                    if (uComp != null) urls.add(uComp);
                }
            }
        }

        // 3. Strictly safe Indonesian national prefix fallback (e.g. "tvrijawatimur" -> "tvri", "indosiardigital" -> "indosiar")
        //    NEVER hijacks foreign stations like "rtvzenica" or sibling subchannels like "hbosign" / "astrofootball"!
        if (urls.isEmpty() && !primaryKey.isEmpty()) {
            for (String fam : SAFE_ID_PREFIXES) {
                if (primaryKey.startsWith(fam) && primaryKey.length() > fam.length()) {
                    String rest = primaryKey.substring(fam.length());
                    boolean allowed = "tvri".equals(fam) || SAFE_QUALITY_SUFFIXES.contains(rest);
                    if (allowed) {
                        String u = bundled.get(fam);
                        if (u != null) {
                            urls.add(u);
                            break;
                        }
                    }
                }
            }
        }

        // 4. XMLTV EPG <icon src=...> fallback
        if (isHttpUrl(epgIconUrl)) {
            urls.add(epgIconUrl);
        }

        // 5. Direct Sparkle/playlist logotype URL fallback (for niche/unbundled channels like ROLL, FITRAH, INFO ..!, live events)
        if (hasDirect || hasContentDirect) {
            urls.add(directHttpUrl);
        }
        return new ArrayList<>(urls);
    }

    private static List<String> buildLookupKeys(String rawName, String primaryKey) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (!primaryKey.isEmpty()) out.add(primaryKey);

        String stripped = stripDecorations(rawName);
        String rawCompact = compactOnly(stripped);
        if (!rawCompact.isEmpty()) out.add(rawCompact);

        // Only strip country suffix (id/my/sg) if the raw name genuinely ended with a separate country token!
        String lowWords = stripped.toLowerCase(Locale.ROOT).trim();
        boolean hasTrailingCountryToken = lowWords.matches(".*\\b(id|my|sg)$");

        List<String> base = new ArrayList<>(out);
        for (String k : base) {
            String alias = CANONICAL_ALIASES.get(k);
            if (alias != null) out.add(alias);
            if (hasTrailingCountryToken && k.length() >= 5 && (k.endsWith("id") || k.endsWith("my") || k.endsWith("sg"))) {
                String trimmed = k.substring(0, k.length() - 2);
                out.add(trimmed);
                String tAlias = CANONICAL_ALIASES.get(trimmed);
                if (tAlias != null) out.add(tAlias);
            }
            if (k.endsWith("asia") && k.length() >= 7) {
                out.add(k.substring(0, k.length() - 4));
            }
            if (k.endsWith("tv") && k.length() >= 5) {
                out.add(k.substring(0, k.length() - 2));
            } else if (!k.endsWith("tv") && k.length() >= 4) {
                out.add(k + "tv");
            }
            if (k.endsWith("channel") && k.length() > 9) {
                out.add(k.substring(0, k.length() - 7));
            }
        }
        return new ArrayList<>(out);
    }

    private static String stripDecorations(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        // Strip emoji/flag surrogate pairs & pictographs (e.g. 🇮🇩, ⭕️, ✔️)
        s = s.replaceAll("[\\uD83C-\\uDBFF\\uDC00-\\uDFFF\\u2600-\\u27BF\\uFE0F]", " ").trim();
        // Strip bracketed tags like [HD], (ID), (Backup), (1)
        s = s.replaceAll("\\[[^\\]]*\\]", " ").replaceAll("\\([^)]*\\)", " ").trim();
        // Strip short country/category prefix before | (e.g. "UK | MUTV", "ID | RCTI", "MY | ASTRO")
        // NEVER discard the match/channel title before "| 01/01/2027 10:55 WIB"!
        int firstPipe = s.indexOf('|');
        if (firstPipe > 0 && firstPipe <= 12 && firstPipe + 1 < s.length()) {
            String left = s.substring(0, firstPipe).trim();
            String right = s.substring(firstPipe + 1).trim();
            if (!right.matches(".*\\b(wib|wita|wit|utc|gmt|\\d{2}:\\d{2})\\b.*") && left.length() <= 10) {
                s = right;
            }
        }
        int trailingPipe = s.indexOf('|');
        if (trailingPipe > 0) {
            s = s.substring(0, trailingPipe).trim();
        }
        int colon = s.indexOf(':');
        if (colon > 0 && colon <= 10 && colon + 1 < s.length()) s = s.substring(colon + 1).trim();
        int dash = s.indexOf(" - ");
        if (dash > 0 && dash <= 10 && dash + 3 < s.length()) s = s.substring(dash + 3).trim();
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
                .replaceAll("\\b(fhd|uhd|hd|sd|4k|vip|raw|hevc|h265|50fps|60fps|backup|alt|live|nasional|lokal|local|2024|2025|2026|2027)\\b", " ");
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
            Bitmap decoded = urlStr.startsWith("content://")
                    ? loadContentUriAndDecode(appCtx, urlStr)
                    : downloadAndDecode(urlStr);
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

    private static Bitmap loadContentUriAndDecode(Context ctx, String uriStr) {
        try (InputStream in = ctx.getContentResolver().openInputStream(android.net.Uri.parse(uriStr))) {
            if (in == null) return null;
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n, total = 0;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > 1536 * 1024) return null;
                bos.write(buf, 0, n);
            }
            byte[] bytes = bos.toByteArray();
            if (bytes.length < 100) return null;
            return decodeAndEnhance(bytes);
        } catch (Throwable ignored) {
            return null;
        }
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

        bmp = trimTransparentPadding(bmp);
        bmp = cropWhitePaddedBadge(bmp);

        int w = bmp.getWidth(), h = bmp.getHeight();
        if (w > 240 || h > 84) {
            float sc = Math.min(240f / w, 84f / h);
            int nw = Math.max(1, Math.round(w * sc));
            int nh = Math.max(1, Math.round(h * sc));
            Bitmap scaled = Bitmap.createScaledBitmap(bmp, nw, nh, true);
            if (scaled != bmp) bmp.recycle();
            bmp = scaled;
        }

        // Pure dark monochrome wordmarks (e.g., all-black HBO) -> crisp white.
        // All other logos (ANTV, Indosiar, tvOne, RCTI, SCTV, MNCTV, Kompas TV, etc.) keep their
        // original untouched transparent PNG pixels — dark colored ones adapt the card background
        // instead of adding a white rectangular sticker behind the logo!
        int darkMode = classifyDarkness(bmp);
        if (darkMode == 1) {
            Bitmap white = Bitmap.createBitmap(bmp.getWidth(), bmp.getHeight(), Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(white);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            p.setColorFilter(new PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN));
            c.drawBitmap(bmp, 0, 0, p);
            bmp.recycle();
            return white;
        }
        return bmp;
    }

    /**
     * Non-destructively crops excessive empty pure-white outer margins on square white-padded
     * fallback badges (e.g. ROLL, Fitrah) so the wordmark renders ~2.5x larger & cleanly rounded,
     * WITHOUT deleting any white pixels inside logos or leaving jagged halos.
     */
    private static Bitmap cropWhitePaddedBadge(Bitmap src) {
        int w = src.getWidth(), h = src.getHeight();
        if (w < 40 || h < 40 || w * h > 400_000) return src;
        // Only apply to roughly square badges whose 4 outer mid-edges are opaque pure white
        float ratio = (float) Math.max(w, h) / (float) Math.min(w, h);
        if (ratio > 1.35f) return src;
        int[] edgeSamples = {
                src.getPixel(w / 2, 2), src.getPixel(w / 2, h - 3),
                src.getPixel(2, h / 2), src.getPixel(w - 3, h / 2),
                src.getPixel(w / 4, 2), src.getPixel(3 * w / 4, h - 3)
        };
        for (int c : edgeSamples) {
            if (Color.alpha(c) < 245 || Color.red(c) < 246 || Color.green(c) < 246 || Color.blue(c) < 246) {
                return src;
            }
        }
        int[] px = new int[w * h];
        src.getPixels(px, 0, w, 0, 0, w, h);
        int top = h, bottom = -1, left = w, right = -1;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                int c = px[row + x];
                int a = (c >>> 24) & 0xFF;
                if (a < 20) continue;
                int r = (c >>> 16) & 0xFF, g = (c >>> 8) & 0xFF, b = c & 0xFF;
                if (r < 242 || g < 242 || b < 242) {
                    if (y < top) top = y;
                    if (y > bottom) bottom = y;
                    if (x < left) left = x;
                    if (x > right) right = x;
                }
            }
        }
        if (bottom <= top || right <= left) return src;
        int cw = right - left + 1;
        int ch = bottom - top + 1;
        // Only crop when there is substantial wasted white margin (content < 72% of width or height)
        if (cw > w * 0.78 && ch > h * 0.72) return src;
        int padX = Math.max(8, Math.round(cw * 0.14f));
        int padY = Math.max(8, Math.round(ch * 0.16f));
        int x0 = Math.max(0, left - padX);
        int y0 = Math.max(0, top - padY);
        int x1 = Math.min(w - 1, right + padX);
        int y1 = Math.min(h - 1, bottom + padY);
        int nw = x1 - x0 + 1;
        int nh = y1 - y0 + 1;
        if (nw < 16 || nh < 16) return src;
        Bitmap out = Bitmap.createBitmap(nw, nh, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        float rad = Math.min(nw, nh) * 0.18f;
        android.graphics.RectF rect = new android.graphics.RectF(0, 0, nw, nh);
        paint.setColor(Color.WHITE);
        canvas.drawRoundRect(rect, rad, rad, paint);
        paint.setXfermode(new android.graphics.PorterDuffXfermode(PorterDuff.Mode.SRC_IN));
        canvas.drawBitmap(src, new android.graphics.Rect(x0, y0, x1 + 1, y1 + 1),
                new android.graphics.Rect(0, 0, nw, nh), paint);
        src.recycle();
        return out;
    }

    /** Crops wasted outer transparent margins so transparent PNG wordmarks render full-size cleanly. */
    private static Bitmap trimTransparentPadding(Bitmap src) {
        int w = src.getWidth(), h = src.getHeight();
        if (w < 8 || h < 8) return src;
        int[] px = new int[w * h];
        src.getPixels(px, 0, w, 0, 0, w, h);
        int top = h, bottom = -1, left = w, right = -1;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                if ((px[row + x] >>> 24) >= 16) {
                    if (y < top) top = y;
                    if (y > bottom) bottom = y;
                    if (x < left) left = x;
                    if (x > right) right = x;
                }
            }
        }
        if (bottom < top || right < left) return src;
        int cw = right - left + 1;
        int ch = bottom - top + 1;
        // Skip if already tight (<6% padding) or crop would be degenerate
        if (cw < 4 || ch < 4 || (cw >= w * 0.94 && ch >= h * 0.94)) return src;
        Bitmap cropped = Bitmap.createBitmap(src, left, top, cw, ch);
        if (cropped != src) src.recycle();
        return cropped;
    }

    private static LogoStyle analyzeLogoStyle(Bitmap bmp) {
        int darkMode = classifyDarkness(bmp);
        int w = bmp.getWidth(), h = bmp.getHeight();
        int stepX = Math.max(1, w / 24), stepY = Math.max(1, h / 14);
        double rSum = 0, gSum = 0, bSum = 0, wSum = 0;
        float[] hsv = new float[3];
        for (int y = 0; y < h; y += stepY) {
            for (int x = 0; x < w; x += stepX) {
                int px = bmp.getPixel(x, y);
                if (Color.alpha(px) < 110) continue;
                int r = Color.red(px), g = Color.green(px), b = Color.blue(px);
                Color.RGBToHSV(r, g, b, hsv);
                if (hsv[1] < 0.20f || hsv[2] < 0.14f) continue;
                double weight = hsv[1] * (0.4 + hsv[2]);
                rSum += r * weight;
                gSum += g * weight;
                bSum += b * weight;
                wSum += weight;
            }
        }
        int accent = 0xFF38BDF8;
        if (wSum > 0.5) {
            accent = Color.rgb(
                    Math.max(0, Math.min(255, (int) Math.round(rSum / wSum))),
                    Math.max(0, Math.min(255, (int) Math.round(gSum / wSum))),
                    Math.max(0, Math.min(255, (int) Math.round(bSum / wSum))));
        }
        return new LogoStyle(darkMode == 2, accent);
    }

    /**
     * Returns 0 = bright/high-contrast enough on dark card as-is,
     * 1 = pure dark monochrome (tint crisp white),
     * 2 = dark or deep-toned colored logo on transparent background (e.g. MNCTV, Kompas TV,
     *     CNN Indonesia 2023 red, Nusantara TV navy, CNBC ID, SindoNews) -> adapt card to light frosted.
     */
    private static int classifyDarkness(Bitmap bmp) {
        int w = bmp.getWidth(), h = bmp.getHeight();
        int stepX = Math.max(1, w / 36);
        int stepY = Math.max(1, h / 20);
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
        if (avgLum < 0.27 || (avgLum < 0.42 && darkRatio > 0.62)) return 2;
        return 0;
    }
}
