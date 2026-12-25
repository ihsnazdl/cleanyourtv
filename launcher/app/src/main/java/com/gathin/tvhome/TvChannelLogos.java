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
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Fetches, normalises, and disk-caches crisp transparent TV station logos for
 * Sparkle TV Recent Channels cards.
 * - Tier 1: 110+ instant curated transparent PNG logos (Indonesia, Malaysia/Astro, Sports, Movies, Kids, Docs, News).
 * - Tier 2: Auto-synced iptv-org global logo index (400+ Indonesian .id + 5,000+ regional/global channels cached for 7 days).
 * - Tier 3: Direct HTTP(S) poster URI or XMLTV <icon src="..."> from LiveEpg.
 * Automatically converts dark monochrome logos (such as black HBO wordmarks) to crisp white.
 */
final class TvChannelLogos {
    private static final String TAG = "TvHomePreview";
    private static final String BASE = "https://raw.githubusercontent.com/tv-logo/tv-logos/main/countries/";
    private static final String IPTV_ORG_LOGOS_CSV = "https://raw.githubusercontent.com/iptv-org/database/master/data/logos.csv";
    private static final long INDEX_REFRESH_MS = 7L * 24 * 3_600_000L;

    private static final Set<String> INDEX_REGIONS = new HashSet<>(Arrays.asList(
            ".id", ".my", ".sg", ".ph", ".kr", ".jp", ".qa", ".uk", ".us", ".au", ".fr", ".de", ".hk", ".tw", ".th", ".in"
    ));

    private static final Map<String, String> CURATED = new HashMap<>();

    static {
        // --- Indonesia National, News, Religious & Regional TV ---
        putRel("rcti", "indonesia/rcti-id.png");
        putRel("sctv", "indonesia/sctv-id.png");
        putRel("indosiar", "indonesia/indosiar-id.png");
        putRel("transtv", "indonesia/trans-tv-id.png");
        putRel("trans7", "indonesia/trans-7-id.png");
        putRel("rtv", "indonesia/rtv-id.png");
        putRel("rajawalitv", "indonesia/rtv-id.png");
        putRel("mnctv", "indonesia/mnc-tv-id.png");
        putRel("gtv", "indonesia/gtv-id.png");
        putRel("globaltv", "indonesia/gtv-id.png");
        putRel("inews", "indonesia/inews-id.png");
        putRel("inewstv", "indonesia/inews-id.png");
        putRel("antv", "indonesia/antv-id.png");
        putRel("tvone", "indonesia/tv-one-id.png");
        putRel("metrotv", "indonesia/metro-tv-id.png");
        putRel("kompastv", "indonesia/kompas-tv-id.png");
        putRel("kompas", "indonesia/kompas-tv-id.png");
        putRel("mdtv", "indonesia/mdtv-id.png");
        putRel("nettv", "indonesia/mdtv-id.png");
        putRel("net", "indonesia/mdtv-id.png");
        putRel("tvrisport", "indonesia/tvri-sport-id.png");
        putRel("tvrisporthd", "indonesia/tvri-sport-id.png");
        putRel("tvriworld", "indonesia/tvri-world-id.png");
        putRel("tvri", "indonesia/tvri-id.png");
        putRel("tvrinasional", "indonesia/tvri-id.png");
        putRel("moji", "indonesia/moji-id.png");
        putRel("mojitv", "indonesia/moji-id.png");
        putRel("ochannel", "indonesia/moji-id.png");
        putRel("mentaritv", "indonesia/mentari-tv-id.png");
        putRel("mentari", "indonesia/mentari-tv-id.png");
        putRel("btv", "indonesia/btv-id.png");
        putRel("beritasatu", "indonesia/btv-id.png");
        putRel("jaktv", "indonesia/jak-tv-id.png");
        putRel("jtv", "indonesia/jtv-id.png");
        putRel("daaitv", "indonesia/daai-tv-id.png");
        putRel("daai", "indonesia/daai-tv-id.png");
        putRel("ajwatv", "indonesia/ajwa-tv-id.png");
        putRel("ajwa", "indonesia/ajwa-tv-id.png");
        putRel("balitv", "indonesia/bali-tv-id.png");
        putRel("vtv", "indonesia/vtv-id.png");
        putRel("mytv", "indonesia/mytv-id.png");

        // Additional Indonesian channels from verified PNG sources
        putAbs("ntv", "https://i.imgur.com/viun5hj.png");
        putAbs("nusantaratv", "https://i.imgur.com/viun5hj.png");
        putAbs("sindonews", "https://upload.wikimedia.org/wikipedia/commons/thumb/5/5d/SindoNewsTV_2023.png/960px-SindoNewsTV_2023.png");
        putAbs("sindonewstv", "https://upload.wikimedia.org/wikipedia/commons/thumb/5/5d/SindoNewsTV_2023.png/960px-SindoNewsTV_2023.png");
        putAbs("mncnews", "https://upload.wikimedia.org/wikipedia/commons/thumb/5/5d/SindoNewsTV_2023.png/960px-SindoNewsTV_2023.png");
        putAbs("sinpo", "https://upload.wikimedia.org/wikipedia/commons/thumb/e/e8/Sin_Po_TV.svg/960px-Sin_Po_TV.svg.png");
        putAbs("sinpotv", "https://upload.wikimedia.org/wikipedia/commons/thumb/e/e8/Sin_Po_TV.svg/960px-Sin_Po_TV.svg.png");
        putAbs("cnnindonesia", "https://i.imgur.com/l0JyOrm.png");
        putAbs("cnbcindonesia", "https://upload.wikimedia.org/wikipedia/commons/thumb/5/51/CNBC_Indonesia_2025.svg/960px-CNBC_Indonesia_2025.svg.png");
        putAbs("garudatv", "https://i.imgur.com/sXsAcZ3.png");
        putAbs("garuda", "https://i.imgur.com/sXsAcZ3.png");
        putAbs("elshintatv", "https://i.imgur.com/x5uoy2H.png");
        putAbs("elshinta", "https://i.imgur.com/x5uoy2H.png");
        putAbs("magnachannel", "https://i.imgur.com/tfJo0SO.png");
        putAbs("magna", "https://i.imgur.com/tfJo0SO.png");
        putAbs("idxchannel", "https://i.imgur.com/xPvrcsr.png");
        putAbs("idx", "https://i.imgur.com/xPvrcsr.png");
        putAbs("okezonetv", "https://i.postimg.cc/SsXyDZkr/Okezone-TV.png");
        putAbs("okezone", "https://i.postimg.cc/SsXyDZkr/Okezone-TV.png");
        putAbs("tvmu", "https://upload.wikimedia.org/wikipedia/id/d/d0/TvMu.png");
        putAbs("rodjatv", "https://i.imgur.com/XwCeHlC.png");
        putAbs("rodja", "https://i.imgur.com/XwCeHlC.png");
        putAbs("wesaltv", "https://i.imgur.com/Uv8RWks.png");
        putAbs("wesal", "https://i.imgur.com/Uv8RWks.png");
        putAbs("tv9", "https://upload.wikimedia.org/wikipedia/id/e/ed/TV9_Nusantara.png");
        putAbs("tv9nusantara", "https://upload.wikimedia.org/wikipedia/id/e/ed/TV9_Nusantara.png");

        // --- Sports (beIN, SPOTV, Astro SuperSport, Eurosport, ESPN, Fox, Hub) ---
        putRel("bein1", "france/bein-sports-1-french-fr.png");
        putRel("bein1id", "france/bein-sports-1-french-fr.png");
        putRel("beinsports1", "france/bein-sports-1-french-fr.png");
        putRel("beinsport1", "france/bein-sports-1-french-fr.png");
        putRel("bein2", "france/bein-sports-2-french-fr.png");
        putRel("bein2id", "france/bein-sports-2-french-fr.png");
        putRel("beinsports2", "france/bein-sports-2-french-fr.png");
        putRel("beinsport2", "france/bein-sports-2-french-fr.png");
        putRel("bein3", "france/bein-sports-3-french-fr.png");
        putRel("bein3id", "france/bein-sports-3-french-fr.png");
        putRel("beinsports3", "france/bein-sports-3-french-fr.png");
        putRel("beinsport3", "france/bein-sports-3-french-fr.png");
        putRel("beinsports", "france/bein-sports-fr.png");
        putRel("beinsport", "france/bein-sports-fr.png");
        putRel("bein", "france/bein-sports-fr.png");
        putRel("spotv", "philippines/spotv-ph.png");
        putRel("spotv1", "philippines/spotv-ph.png");
        putRel("spotv2", "philippines/spotv2-ph.png");
        putRel("assp1", "malaysia/astro-sports-plus-my.png");
        putRel("assp2", "malaysia/astro-sports-plus-my.png");
        putRel("assp3", "malaysia/astro-sports-plus-my.png");
        putRel("assp4", "malaysia/astro-sports-plus-my.png");
        putRel("assp5", "malaysia/astro-sports-plus-my.png");
        putRel("astrosupersport1", "malaysia/astro-sports-plus-my.png");
        putRel("astrosupersport2", "malaysia/astro-sports-plus-my.png");
        putRel("astrosupersport3", "malaysia/astro-sports-plus-my.png");
        putRel("astrosupersport4", "malaysia/astro-sports-plus-my.png");
        putRel("astrosupersport", "malaysia/astro-sports-plus-my.png");
        putRel("astrosportsplus", "malaysia/astro-sports-plus-my.png");
        putRel("astrosportsuhd", "malaysia/astro-sports-uhd-my.png");
        putRel("astroarena", "malaysia/astro-arena-my.png");
        putRel("astroarena1", "malaysia/astro-arena-my.png");
        putRel("astroarena2", "malaysia/astro-arena-2-my.png");
        putRel("astroarenabola", "malaysia/astro-arena-bola-my.png");
        putRel("astroarenabola1", "malaysia/astro-arena-bola-my.png");
        putRel("astroarenabola2", "malaysia/astro-arena-bola-2-my.png");
        putRel("astrofootball", "malaysia/astro-football-my.png");
        putRel("astropremierleague", "malaysia/astro-premier-league-my.png");
        putRel("astropremierleague1", "malaysia/astro-premier-league-my.png");
        putRel("astropremierleague2", "malaysia/astro-premier-league-2-my.png");
        putRel("astropremierleague3", "malaysia/astro-premier-league-3-my.png");
        putRel("astrobadminton", "malaysia/astro-badminton-my.png");
        putRel("astrobadminton2", "malaysia/astro-badminton-2-my.png");
        putRel("astrograndstand", "malaysia/astro-grandstand-my.png");
        putRel("astroria", "malaysia/astro-ria-my.png");
        putRel("astroprima", "malaysia/astro-prima-my.png");
        putRel("astrowarna", "malaysia/astro-warna-my.png");
        putRel("astrocitra", "malaysia/astro-citra-my.png");
        putRel("astrooasis", "malaysia/astro-oasis-my.png");
        putRel("astroawani", "malaysia/astro-awani-my.png");
        putRel("astroceria", "malaysia/astro-ceria-my.png");
        putRel("astroaec", "malaysia/astro-aec-my.png");
        putRel("astroshowcase", "malaysia/astro-showcase-my.png");
        putRel("tv1", "malaysia/tv1-my.png");
        putRel("tv2", "malaysia/tv2-my.png");
        putRel("tv3", "malaysia/tv3-my.png");
        putRel("eurosport1", "france/eurosport-1-fr.png");
        putRel("eurosport2", "france/eurosport-2-fr.png");
        putRel("eurosport", "france/eurosport-1-fr.png");
        putRel("hubsports1", "singapore/hub-sports-1-sg.png");
        putRel("hubsports2", "singapore/hub-sports-2-sg.png");
        putRel("hubsports3", "singapore/hub-sports-3-sg.png");
        putRel("hubsports4", "singapore/hub-sports-4-sg.png");
        putRel("hubsports5", "singapore/hub-sports-5-sg.png");
        putRel("espn", "united-states/espn-us.png");
        putRel("espn2", "united-states/espn-2-us.png");
        putRel("foxsports", "australia/fox-sports-transparent-au.png");

        // --- Movies, Entertainment, Kids, Docs, News ---
        putRel("hbo", "philippines/hbo-ph.png");
        putRel("hbohits", "philippines/hbo-hits-ph.png");
        putRel("hbosignature", "philippines/hbo-signature-ph.png");
        putRel("hbofamily", "philippines/hbo-family-ph.png");
        putRel("cinemax", "philippines/cinemax-ph.png");
        putRel("warnertv", "philippines/warner-tv-ph.png");
        putRel("warner", "philippines/warner-tv-ph.png");
        putRel("axn", "germany/sony-axn-hz-de.png");
        putRel("celestialmovies", "philippines/celestial-movies-pinoy-ph.png");
        putRel("celestial", "philippines/celestial-movies-pinoy-ph.png");
        putRel("kbsworld", "international/kbs-world-int.png");
        putRel("one", "singapore/one-sg.png");
        putRel("onetv", "singapore/one-sg.png");
        putRel("cartoonnetwork", "international/cartoon-network-int.png");
        putRel("cn", "international/cartoon-network-int.png");
        putRel("nickelodeon", "united-states/nickelodeon-us.png");
        putRel("nickjr", "australia/nick-jr-au.png");
        putRel("disney", "international/disney-channel-int.png");
        putRel("disneychannel", "international/disney-channel-int.png");
        putRel("discovery", "united-states/discovery-channel-us.png");
        putRel("discoverychannel", "united-states/discovery-channel-us.png");
        putRel("natgeo", "united-states/national-geographic-us.png");
        putRel("nationalgeographic", "united-states/national-geographic-us.png");
        putRel("natgeowild", "australia/national-geographic-wild-au.png");
        putRel("bbcearth", "australia/bbc-earth-au.png");
        putRel("bbcnews", "international/bbc-world-news-white-hz-int.png");
        putRel("bbcworld", "international/bbc-world-news-white-hz-int.png");
        putRel("bbcworldnews", "international/bbc-world-news-white-hz-int.png");
        putRel("cnn", "international/cnn-international-int.png");
        putRel("cnbc", "australia/cnbc-australia-au.png");
        putAbs("aljazeera", "https://dtil.tmsimg.com/assets/s159135_ld_h15_aa.png?lock=720x540");
        putAbs("animalplanet", "https://upload.wikimedia.org/wikipedia/commons/thumb/2/20/2018_Animal_Planet_logo.svg/960px-2018_Animal_Planet_logo.svg.png");
        putAbs("animax", "https://upload.wikimedia.org/wikipedia/commons/thumb/6/6f/Animax.png/960px-Animax.png");
    }

    private static void putRel(String key, String relPath) {
        CURATED.put(key, BASE + relPath);
    }

    private static void putAbs(String key, String url) {
        CURATED.put(key, url);
    }

    private final File cacheDir;
    private final File indexFile;
    private final Handler main;
    private final ExecutorService exec = Executors.newFixedThreadPool(3, r -> {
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
    private final Map<String, String> dynamicIndex = new ConcurrentHashMap<>();
    private final Set<String> failedKeys = Collections.synchronizedSet(new HashSet<>());
    private volatile boolean indexLoaded;
    private volatile boolean indexLoading;

    TvChannelLogos(Context ctx, Handler mainHandler) {
        this.cacheDir = new File(ctx.getApplicationContext().getCacheDir(), "tv_ch_logos");
        if (!cacheDir.exists()) cacheDir.mkdirs();
        this.indexFile = new File(ctx.getApplicationContext().getCacheDir(), "tv_logos_idx_v1.txt");
        this.main = mainHandler;
        ensureIndexAsync();
    }

    private void ensureIndexAsync() {
        if (indexLoading || exec.isShutdown()) return;
        indexLoading = true;
        exec.execute(() -> {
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
                // Clear earlier misses once the global index arrives so newly-matched channels can resolve
                if (!dynamicIndex.isEmpty()) failedKeys.clear();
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
        File tmp = new File(indexFile.getParentFile(), "tv_logos_idx_v1.tmp");
        try {
            conn = (HttpURLConnection) new URL(IPTV_ORG_LOGOS_CSV).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(20000);
            conn.setRequestProperty("User-Agent", "CleanYourTV/2.6");
            if (conn.getResponseCode() != 200) return;
            Map<String, String> collected = new HashMap<>();
            Map<String, Integer> prio = new HashMap<>();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                String line = br.readLine(); // header
                while ((line = br.readLine()) != null) {
                    int c1 = line.indexOf(',');
                    if (c1 <= 0) continue;
                    String cid = line.substring(0, c1).trim();
                    int dot = cid.lastIndexOf('.');
                    if (dot <= 0) continue;
                    String suffix = cid.substring(dot).toLowerCase(Locale.ROOT);
                    if (!INDEX_REGIONS.contains(suffix)) continue;
                    int lastComma = line.lastIndexOf(',');
                    if (lastComma <= c1 || lastComma + 1 >= line.length()) continue;
                    String url = line.substring(lastComma + 1).trim();
                    if (!url.startsWith("http://") && !url.startsWith("https://")) continue;
                    String lowUrl = url.toLowerCase(Locale.ROOT);
                    if (lowUrl.endsWith(".svg") || lowUrl.contains(".svg?")) continue;
                    String beforeUrl = line.substring(0, lastComma);
                    int fmtComma = beforeUrl.lastIndexOf(',');
                    String fmt = fmtComma >= 0 ? beforeUrl.substring(fmtComma + 1).trim().toUpperCase(Locale.ROOT) : "";
                    if ("SVG".equals(fmt)) continue;

                    String normKey = normaliseChannelKey(cid.substring(0, dot));
                    if (normKey.length() < 2) continue;
                    // Prefer .id > .my/.sg > global, and PNG > JPEG
                    int score = (".id".equals(suffix) ? 30 : ((".my".equals(suffix) || ".sg".equals(suffix)) ? 20 : 10))
                            + ("PNG".equals(fmt) || lowUrl.endsWith(".png") ? 5 : 0);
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
                Log.i(TAG, "TvChannelLogos indexed " + collected.size() + " regional/global channels");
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

    /**
     * Binds the TV station logo into {@code logoView}. While loading (or if unavailable),
     * {@code titleView} remains visible; once the logo is ready, {@code titleView} hides
     * so only the crisp TV station logo replaces the channel name.
     */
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

        final String url = resolveUrl(key, directHttpUrl, epgIconUrl);
        if (url == null || url.isEmpty()) {
            if (indexLoaded) failedKeys.add(key);
            return;
        }
        exec.execute(() -> {
            Bitmap bmp = loadOrDownload(key, url);
            if (bmp == null && epgIconUrl != null && !epgIconUrl.isEmpty() && !epgIconUrl.equals(url)) {
                bmp = loadOrDownload(key, epgIconUrl);
            }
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
            } else if (indexLoaded) {
                failedKeys.add(key);
            }
        });
    }

    private String resolveUrl(String key, String directHttpUrl, String epgIconUrl) {
        // 1. Curated crisp transparent PNGs
        String curated = lookupMap(CURATED, key);
        if (curated != null) return curated;
        // 2. Auto-synced iptv-org regional/global index (400+ ID + 5,000+ global channels)
        if (!dynamicIndex.isEmpty()) {
            String dyn = lookupMap(dynamicIndex, key);
            if (dyn != null) return dyn;
            // Also try appending/stripping "tv" (e.g. "garuda" <-> "garudatv", "sindonews" <-> "sindonewstv")
            String withTv = key.endsWith("tv") ? key.substring(0, key.length() - 2) : key + "tv";
            dyn = dynamicIndex.get(withTv);
            if (dyn != null) return dyn;
        }
        // 3. Direct HTTP(S) poster URI from Sparkle TV M3U playlist if available
        if (directHttpUrl != null && (directHttpUrl.startsWith("http://") || directHttpUrl.startsWith("https://"))) {
            return directHttpUrl;
        }
        // 4. XMLTV <icon src="..."> captured by LiveEpg
        if (epgIconUrl != null && (epgIconUrl.startsWith("http://") || epgIconUrl.startsWith("https://"))) {
            return epgIconUrl;
        }
        return null;
    }

    private static String lookupMap(Map<String, String> map, String key) {
        String hit = map.get(key);
        if (hit != null) return hit;
        if (key.length() > 3 && (key.endsWith("id") || key.endsWith("my") || key.endsWith("sg"))) {
            hit = map.get(key.substring(0, key.length() - 2));
            if (hit != null) return hit;
        }
        if (map == CURATED) {
            for (Map.Entry<String, String> e : map.entrySet()) {
                String k = e.getKey();
                if (k.length() >= 4 && key.startsWith(k)) return e.getValue();
            }
        }
        return null;
    }

    static String normaliseChannelKey(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        int pipe = s.lastIndexOf('|');
        if (pipe >= 0 && pipe + 1 < s.length()) s = s.substring(pipe + 1).trim();
        int colon = s.indexOf(':');
        if (colon > 0 && colon <= 4 && colon + 1 < s.length()) s = s.substring(colon + 1).trim();
        int dash = s.indexOf(" - ");
        if (dash > 0 && dash <= 4 && dash + 3 < s.length()) s = s.substring(dash + 3).trim();

        String lower = s.toLowerCase(Locale.ROOT)
                .replaceAll("\\b(fhd|uhd|hd|sd|4k|vip|raw|hevc|h265|50fps|60fps|backup|alt|live)\\b", " ");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) sb.append(c);
        }
        return sb.toString();
    }

    private Bitmap loadOrDownload(String key, String urlStr) {
        File f = new File(cacheDir, key + ".png");
        if (f.exists() && f.length() > 100) {
            Bitmap cached = decodeLogoFile(f);
            if (cached != null) return cached;
        }
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(6000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 CleanYourTV/1.0");
            if (conn.getResponseCode() != 200) return null;
            byte[] bytes;
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n, total = 0;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > 1024 * 1024) return null;
                    bos.write(buf, 0, n);
                }
                bytes = bos.toByteArray();
            }
            if (bytes.length < 100) return null;
            Bitmap decoded = decodeAndEnhance(bytes);
            if (decoded != null) {
                try (FileOutputStream fos = new FileOutputStream(f)) {
                    decoded.compress(Bitmap.CompressFormat.PNG, 92, fos);
                } catch (Throwable ignored) {
                }
            }
            return decoded;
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

        if (isDarkMonochrome(bmp)) {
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

    private static boolean isDarkMonochrome(Bitmap bmp) {
        int w = bmp.getWidth(), h = bmp.getHeight();
        int stepX = Math.max(1, w / 20);
        int stepY = Math.max(1, h / 12);
        long opaque = 0, total = 0;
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
                sumLum += (0.299 * r + 0.587 * g + 0.114 * b) / 255.0;
                sumSat += mx == 0 ? 0.0 : (double) (mx - mn) / mx;
            }
        }
        if (opaque == 0 || opaque > total * 0.94) return false;
        double avgLum = sumLum / opaque;
        double avgSat = sumSat / opaque;
        return avgLum < 0.28 && avgSat < 0.22;
    }
}
