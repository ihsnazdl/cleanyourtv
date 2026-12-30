package com.gathin.tvhome;

import android.content.Context;
import android.os.Handler;
import android.util.Log;
import android.util.Xml;

import org.json.JSONArray;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Multi-source streaming EPG engine for Sparkle TV Recent Channels & TV Guide.
 * Sources:
 *  1. epgshare01.online XMLTV (ID1 + MY1 + SG1) — bulk 300+ Indonesian, Malaysian/Astro & Singapore channels
 *  2. CNN Indonesia Official API (cnnindonesia.com/api/v2/tv/jadwalv2) — exact Indonesian CNN schedule
 *  3. CNBC Indonesia Official API (cnbcindonesia.com/widget/tv_schedule) — exact Indonesian CNBC schedule
 *  4. Vidio Official Daily Schedules (vidio.com/live/{id}/schedules) — TVRI, Metro TV, RCTI, Sin Po TV,
 *     BTV, Garuda TV, Nusantara TV, Mentari TV, Jak TV, Magna TV & gap-filler for national FTA channels
 *  5. jadwaltv.net — lightweight fallback for Indonesian national FTA channels
 *
 * Strictly separates Indonesian local channels (CNN Indonesia, CNBC Indonesia) from foreign parent
 * feeds (CNN International, CNBC Asia) and filters out placeholder XMLTV entries.
 */
final class LiveEpg {
    private static final String TAG = "TvHomePreview";
    private static final String[][] XMLTV_FEEDS = {
            {"id", "https://epgshare01.online/epgshare01/epg_ripper_ID1.xml.gz", "epg_id_v3.xml.gz"},
            {"my", "https://epgshare01.online/epgshare01/epg_ripper_MY1.xml.gz", "epg_my_v1.xml.gz"},
            {"sg", "https://epgshare01.online/epgshare01/epg_ripper_SG1.xml.gz", "epg_sg_v1.xml.gz"},
            {"aqfad_all", "https://raw.githubusercontent.com/AqFad2811/epg/main/epg.xml", "epg_aqfad_all_v1.xml.gz"},
            {"aqfad_unifi", "https://raw.githubusercontent.com/AqFad2811/epg/main/unifitv.xml", "epg_aqfad_unifi_v1.xml.gz"}
    };
    private static final String CNN_ID_API = "https://www.cnnindonesia.com/api/v2/tv/jadwalv2";
    private static final String CNBC_ID_API = "https://www.cnbcindonesia.com/widget/tv_schedule";
    private static final String VIDIO_SCHED_FMT = "https://www.vidio.com/live/%s/schedules";
    private static final String JADWALTV_FMT = "https://www.jadwaltv.net/channel/%s";

    // Primary Vidio direct channels (missing or placeholder-only in XMLTV feeds)
    private static final String[][] VIDIO_PRIMARY = {
            {"tvri", "6441", "tvri"},
            {"metrotv", "777", "metrotv"},
            {"rcti", "665", "rcti"},
            {"sinpotv", "19046", ""},
            {"magnachannel", "7230", ""}
    };

    // Secondary Vidio gap-fillers (used if XMLTV has no valid current/upcoming slot for that channel)
    private static final String[][] VIDIO_FALLBACK = {
            {"sctv", "204", "sctv"},
            {"indosiar", "205", "indosiar"},
            {"transtv", "733", "transtv"},
            {"trans7", "734", "trans7"},
            {"moji", "206", "moji"},
            {"rtv", "1561", "rtv"},
            {"kompastv", "874", "kompastv"},
            {"mdtv", "875", "mdtv"},
            {"antv", "782", "antv"},
            {"tvone", "783", "tvone"},
            {"gtv", "778", "gtv"},
            {"mnctv", "870", "mnctv"},
            {"inews", "5409", "inewstv"},
            {"btv", "6165", ""},
            {"mentaritv", "8237", ""},
            {"garudatv", "18162", ""},
            {"nusantaratv", "7432", ""},
            {"jaktv", "5415", ""}
    };

    private static final long REFRESH_MS = 3 * 3_600_000L;
    private static final ZoneId WIB = ZoneId.of("Asia/Jakarta");
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT);
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT);
    private static final DateTimeFormatter YMD_FMT = DateTimeFormatter.ofPattern("yyyyMMdd", Locale.ROOT);
    private static final DateTimeFormatter XMLTV_TS_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss '+0700'", Locale.ROOT);

    private static final Pattern JADWAL_ROW = Pattern.compile(
            "<tr[^>]*><td>(\\d{2}:\\d{2})WIB</td><td>([^<]+)</td></tr>",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern VIDIO_ITEM = Pattern.compile(
            "b-livestreaming-daily-schedule__item-content-caption\">\\s*(\\d{2}:\\d{2})\\s*-\\s*(\\d{2}:\\d{2})\\s*WIB\\s*</div>.*?b-livestreaming-daily-schedule__item-content-title\">([^<]+)</div>",
            Pattern.DOTALL
    );
    private static final Pattern CNBC_LI = Pattern.compile("<li[^>]*>(.*?)</li>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern CNBC_TIME = Pattern.compile("(\\d{2})[.:](\\d{2})\\s*[-–]\\s*(\\d{2})[.:](\\d{2})");

    private static final Set<String> KEEP_UPPER_WORDS = new HashSet<>(Arrays.asList(
            "CNN", "CNBC", "TVRI", "RCTI", "SCTV", "MNCTV", "GTV", "ANTV", "RTV", "BTV", "NTV",
            "MDTV", "BRI", "WIB", "WITA", "WIT", "FTV", "VNL", "FIVB", "AVC", "AFC", "UEFA",
            "FIFA", "NBA", "UFC", "BWF", "BIG", "RI", "NKRI", "TNI", "POLRI", "KPK", "DPR", "MPR",
            "TV", "ID", "HD", "FHD", "AI", "EV", "IHSG", "BI", "OJK", "ASEAN", "PBB", "AS", "UK"
    ));

    static final class ShowSlot {
        final long startMs;
        final long stopMs;
        final String timeLabel;
        final String title;
        final boolean isLive;

        ShowSlot(long startMs, long stopMs, String timeLabel, String title, boolean isLive) {
            this.startMs = startMs;
            this.stopMs = stopMs;
            this.timeLabel = timeLabel;
            this.title = title;
            this.isLive = isLive;
        }
    }

    static final class ChannelGuide {
        final String displayName;
        final List<ShowSlot> shows;

        ChannelGuide(String displayName, List<ShowSlot> shows) {
            this.displayName = displayName;
            this.shows = shows;
        }
    }

    private static volatile LiveEpg latestInstance;

    private static final String[][] PRIORITY_CHANNELS = {
            // Indonesia National FTA & News
            {"rcti", "RCTI"},
            {"sctv", "SCTV"},
            {"indosiar", "Indosiar"},
            {"transtv", "Trans TV"},
            {"trans7", "Trans 7"},
            {"mnctv", "MNCTV"},
            {"gtv", "GTV"},
            {"antv", "ANTV"},
            {"rtv", "RTV"},
            {"tvone", "tvOne"},
            {"metrotv", "Metro TV"},
            {"kompastv", "Kompas TV"},
            {"inews", "iNews"},
            {"mdtv", "MDTV"},
            {"tvri", "TVRI"},
            {"moji", "Moji"},
            {"mentaritv", "Mentari TV"},
            {"cnnindonesia", "CNN Indonesia"},
            {"cnbcindonesia", "CNBC Indonesia"},
            {"btv", "BTV"},
            {"sindonewstv", "SindoNews TV"},
            {"nusantaratv", "Nusantara TV"},
            {"garudatv", "Garuda TV"},
            {"sinpotv", "Sin Po TV"},
            {"jawapostv", "Jawa Pos TV"},
            {"jaktv", "Jak TV"},
            {"daaitv", "DAAI TV"},
            {"magnachannel", "Magna Channel"},
            // Sports (Champions TV, beIN, SPOTV, Astro)
            {"championstv1", "Champions TV 1"},
            {"championstv2", "Champions TV 2"},
            {"championstv3", "Champions TV 3"},
            {"championstv5", "Champions TV 5"},
            {"championstv6", "Champions TV 6"},
            {"bein1", "beIN Sports 1"},
            {"bein2", "beIN Sports 2"},
            {"bein3", "beIN Sports 3"},
            {"spotv", "SPOTV"},
            {"spotv2", "SPOTV 2"},
            {"astrosportsplus", "Astro Sports Plus"},
            {"astropremierleague", "Astro Premier League"},
            {"astrofootball", "Astro Football"},
            {"astroarena", "Astro Arena"},
            {"astroarena2", "Astro Arena 2"},
            {"astrobadminton", "Astro Badminton"},
            // Movies & Entertainment
            {"hbo", "HBO"},
            {"hbohits", "HBO Hits"},
            {"hbofamily", "HBO Family"},
            {"hbosignature", "HBO Signature"},
            {"cinemax", "Cinemax"},
            {"axn", "AXN"},
            {"warnertv", "Warner TV"},
            {"tvn", "tvN"},
            {"kbsworld", "KBS World"},
            // International News, Kids & Docs
            {"cnninternational", "CNN International"},
            {"cnbc", "CNBC Asia"},
            {"cartoonnetwork", "Cartoon Network"},
            {"nickelodeon", "Nickelodeon"},
            {"discovery", "Discovery Channel"},
            {"natgeo", "National Geographic"},
            {"bbcearth", "BBC Earth"}
    };

    private static final Map<String, String[]> CHANNEL_ALIASES = new HashMap<>();
    static {
        // Sports
        CHANNEL_ALIASES.put("bein1", new String[]{"beinsports1", "beinsport1", "bein1id"});
        CHANNEL_ALIASES.put("bein1id", new String[]{"bein1", "beinsports1", "beinsport1"});
        CHANNEL_ALIASES.put("beinsports1", new String[]{"bein1", "beinsport1"});
        CHANNEL_ALIASES.put("bein2", new String[]{"beinsports2", "beinsport2", "bein2id"});
        CHANNEL_ALIASES.put("bein2id", new String[]{"bein2", "beinsports2", "beinsport2"});
        CHANNEL_ALIASES.put("beinsports2", new String[]{"bein2", "beinsport2"});
        CHANNEL_ALIASES.put("bein3", new String[]{"beinsports3", "beinsport3", "bein3id"});
        CHANNEL_ALIASES.put("bein3id", new String[]{"bein3", "beinsports3", "beinsport3"});
        CHANNEL_ALIASES.put("beinsports3", new String[]{"bein3", "beinsport3"});
        CHANNEL_ALIASES.put("spotv", new String[]{"spotv1", "spotvasia"});
        CHANNEL_ALIASES.put("spotv1", new String[]{"spotv"});
        CHANNEL_ALIASES.put("spotv2", new String[]{"spotv2asia"});
        CHANNEL_ALIASES.put("assp1", new String[]{"astrosportsplus", "astropremierleague", "astrofootball", "astroarena"});
        CHANNEL_ALIASES.put("assp2", new String[]{"astropremierleague2", "astroarena2", "astrograndstand", "astrosportsplus"});
        CHANNEL_ALIASES.put("assp3", new String[]{"astropremierleague3", "astrofootball", "astroarena"});
        CHANNEL_ALIASES.put("assp4", new String[]{"astropremierleague4", "astrobadminton", "astrograndstand"});
        CHANNEL_ALIASES.put("astrosupersport1", new String[]{"astrosportsplus", "astropremierleague", "astrofootball"});
        CHANNEL_ALIASES.put("astrosupersport2", new String[]{"astropremierleague2", "astroarena2", "astrograndstand"});
        CHANNEL_ALIASES.put("astrosupersport3", new String[]{"astropremierleague3", "astrofootball"});
        CHANNEL_ALIASES.put("astrosupersport4", new String[]{"astropremierleague4", "astrobadminton"});

        // Indonesian National & Regional (STRICT — never cross-link ID news to foreign parent!)
        CHANNEL_ALIASES.put("cnnindonesia", new String[]{"cnnindonesiatv", "cnnid"});
        CHANNEL_ALIASES.put("cnnindonesiatv", new String[]{"cnnindonesia"});
        CHANNEL_ALIASES.put("cnnid", new String[]{"cnnindonesia"});
        CHANNEL_ALIASES.put("cnbcindonesia", new String[]{"cnbcindonesiatv", "cnbcid"});
        CHANNEL_ALIASES.put("cnbcindonesiatv", new String[]{"cnbcindonesia"});
        CHANNEL_ALIASES.put("cnbcid", new String[]{"cnbcindonesia"});
        CHANNEL_ALIASES.put("cnn", new String[]{"cnninternational"});
        CHANNEL_ALIASES.put("cnninternational", new String[]{"cnn"});
        CHANNEL_ALIASES.put("cnbc", new String[]{"cnbcasia"});
        CHANNEL_ALIASES.put("cnbcasia", new String[]{"cnbc"});

        CHANNEL_ALIASES.put("tvri", new String[]{"tvrinasional"});
        CHANNEL_ALIASES.put("tvrinasional", new String[]{"tvri"});
        CHANNEL_ALIASES.put("mdtv", new String[]{"nettv", "net"});
        CHANNEL_ALIASES.put("nettv", new String[]{"mdtv", "net"});
        CHANNEL_ALIASES.put("moji", new String[]{"ochannel", "mojitv"});
        CHANNEL_ALIASES.put("mojitv", new String[]{"moji", "ochannel"});
        CHANNEL_ALIASES.put("gtv", new String[]{"globaltv"});
        CHANNEL_ALIASES.put("inews", new String[]{"inewstv"});
        CHANNEL_ALIASES.put("inewstv", new String[]{"inews"});
        CHANNEL_ALIASES.put("btv", new String[]{"beritasatu"});
        CHANNEL_ALIASES.put("beritasatu", new String[]{"btv"});
        CHANNEL_ALIASES.put("rtv", new String[]{"rajawalitv"});
        CHANNEL_ALIASES.put("sindonews", new String[]{"sindonewstv", "mncnews"});
        CHANNEL_ALIASES.put("sindonewstv", new String[]{"sindonews", "mncnews"});
        CHANNEL_ALIASES.put("mncnews", new String[]{"sindonewstv", "sindonews"});
        CHANNEL_ALIASES.put("ntv", new String[]{"nusantaratv"});
        CHANNEL_ALIASES.put("nusantaratv", new String[]{"ntv", "nusantaratvntv"});
        CHANNEL_ALIASES.put("magnachannel", new String[]{"magnatv"});
        CHANNEL_ALIASES.put("magnatv", new String[]{"magnachannel"});
        CHANNEL_ALIASES.put("sinpo", new String[]{"sinpotv"});
        CHANNEL_ALIASES.put("sinpotv", new String[]{"sinpo"});
        CHANNEL_ALIASES.put("jawapos", new String[]{"jawapostv", "jptv"});
        CHANNEL_ALIASES.put("jawapostv", new String[]{"jawapos", "jptv"});
        CHANNEL_ALIASES.put("jak", new String[]{"jaktv"});
        CHANNEL_ALIASES.put("daai", new String[]{"daaitv"});
        CHANNEL_ALIASES.put("garuda", new String[]{"garudatv"});
        CHANNEL_ALIASES.put("mentari", new String[]{"mentaritv"});
        CHANNEL_ALIASES.put("kompas", new String[]{"kompastv"});
        CHANNEL_ALIASES.put("metro", new String[]{"metrotv"});

        // Movies, Entertainment & Docs
        CHANNEL_ALIASES.put("hbo", new String[]{"hboasia"});
        CHANNEL_ALIASES.put("axn", new String[]{"sonyaxn"});
        CHANNEL_ALIASES.put("warnertv", new String[]{"warner"});
        CHANNEL_ALIASES.put("discovery", new String[]{"discoverychannel", "discoveryasia"});
        CHANNEL_ALIASES.put("discoverychannel", new String[]{"discovery", "discoveryasia"});
        CHANNEL_ALIASES.put("natgeo", new String[]{"nationalgeographic", "nationalgeographicchannel"});
        CHANNEL_ALIASES.put("nationalgeographic", new String[]{"natgeo", "nationalgeographicchannel"});
        CHANNEL_ALIASES.put("cn", new String[]{"cartoonnetwork"});
        CHANNEL_ALIASES.put("cartoonnetwork", new String[]{"cn"});
        CHANNEL_ALIASES.put("nick", new String[]{"nickelodeon"});
        CHANNEL_ALIASES.put("bbcnews", new String[]{"bbcworldnews", "bbcworld"});
    }

    private static final class Slot {
        final long startMs;
        final long stopMs;
        final String title;

        Slot(long startMs, long stopMs, String title) {
            this.startMs = startMs;
            this.stopMs = stopMs;
            this.title = title;
        }
    }

    private final File cacheDir;
    private final File directCacheFile;
    private final Handler main;
    private final Runnable onUpdated;
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tvhome-epg");
        t.setDaemon(true);
        return t;
    });

    private volatile Map<String, List<Slot>> byChannel = Collections.emptyMap();
    private volatile Map<String, String> iconByChannel = Collections.emptyMap();
    private volatile Map<String, String> displayNameByChannel = Collections.emptyMap();
    private volatile String loadedDay = "";
    private volatile boolean loading;

    LiveEpg(Context ctx, Handler main, Runnable onUpdated) {
        this.cacheDir = ctx.getCacheDir();
        this.directCacheFile = new File(cacheDir, "epg_direct_id_v2.txt");
        this.main = main;
        this.onUpdated = onUpdated;
        latestInstance = this;
    }

    static LiveEpg latest() {
        return latestInstance;
    }

    static List<ChannelGuide> guideSnapshot() {
        List<ChannelGuide> out = new ArrayList<>();
        LiveEpg inst = latestInstance;
        if (inst == null || inst.byChannel.isEmpty()) return out;
        Set<String> used = new HashSet<>();
        for (String[] p : PRIORITY_CHANNELS) {
            List<ShowSlot> shows = inst.upcomingShows(p[0], 18);
            if (!shows.isEmpty()) {
                out.add(new ChannelGuide(p[1], shows));
                used.add(p[0]);
                String[] al = CHANNEL_ALIASES.get(p[0]);
                if (al != null) Collections.addAll(used, al);
            }
        }
        List<String> keys = new ArrayList<>(inst.byChannel.keySet());
        Collections.sort(keys);
        for (String k : keys) {
            if (out.size() >= 90) break;
            if (used.contains(k) || k.length() < 3) continue;
            List<ShowSlot> shows = inst.upcomingShows(k, 14);
            if (!shows.isEmpty()) {
                out.add(new ChannelGuide(k.toUpperCase(Locale.ROOT), shows));
                used.add(k);
            }
        }
        return out;
    }

    void refreshIfNeeded() {
        if (loading || io.isShutdown()) return;
        String today = DATE_FMT.format(LocalDate.now(WIB));
        boolean anyXmlStale = false;
        for (String[] feed : XMLTV_FEEDS) {
            File f = new File(cacheDir, feed[2]);
            if (!f.exists() || f.length() < 1024 || (System.currentTimeMillis() - f.lastModified() > REFRESH_MS)) {
                anyXmlStale = true;
                break;
            }
        }
        boolean directStale = !directCacheFile.exists() || directCacheFile.length() < 64
                || !today.equals(loadedDay)
                || (System.currentTimeMillis() - directCacheFile.lastModified() > REFRESH_MS);
        if (!anyXmlStale && !directStale && !byChannel.isEmpty() && today.equals(loadedDay)) return;

        loading = true;
        io.execute(() -> {
            try {
                Map<String, List<Slot>> merged = new HashMap<>();
                Map<String, String> mergedIcons = new HashMap<>();
                Map<String, String> mergedNames = new HashMap<>();

                // Step 1: Load cached direct Indonesian schedules immediately if present for instant UI
                Map<String, List<Slot>> cachedDirect = readDirectCache(today);
                if (!cachedDirect.isEmpty()) {
                    merged.putAll(cachedDirect);
                }

                // Step 2: Parse XMLTV regional feeds (ID1 -> MY1 -> SG1 -> AqFad2811 Astro/UnifiTV)
                for (int fi = 0; fi < XMLTV_FEEDS.length; fi++) {
                    String[] feed = XMLTV_FEEDS[fi];
                    File f = new File(cacheDir, feed[2]);
                    boolean stale = !f.exists() || f.length() < 1024
                            || (System.currentTimeMillis() - f.lastModified() > REFRESH_MS);
                    if (stale) downloadToCache(feed[1], f);
                    if (f.exists() && f.length() > 1024) {
                        Map<String, String> feedIcons = new HashMap<>();
                        Map<String, String> feedNames = new HashMap<>();
                        Map<String, List<Slot>> feedSlots = parseWindow(f, feedIcons, feedNames);
                        for (Map.Entry<String, List<Slot>> e : feedSlots.entrySet()) {
                            if (!merged.containsKey(e.getKey()) && !e.getValue().isEmpty()) {
                                merged.put(e.getKey(), e.getValue());
                            }
                        }
                        for (Map.Entry<String, String> e : feedIcons.entrySet()) {
                            if (!mergedIcons.containsKey(e.getKey())) {
                                mergedIcons.put(e.getKey(), e.getValue());
                            }
                        }
                        for (Map.Entry<String, String> e : feedNames.entrySet()) {
                            if (!mergedNames.containsKey(e.getKey())) {
                                mergedNames.put(e.getKey(), e.getValue());
                            }
                        }
                        if (fi == 0 && !merged.isEmpty()) {
                            byChannel = new HashMap<>(merged);
                            iconByChannel = new HashMap<>(mergedIcons);
                            displayNameByChannel = new HashMap<>(mergedNames);
                            main.post(onUpdated);
                        }
                    }
                }

                // Step 3: Fetch fresh official Indonesian direct schedules (CNN ID, CNBC ID, TVRI, Metro TV, RCTI, Sin Po TV, Magna + gap-fillers)
                Map<String, List<Slot>> directFresh = directStale || cachedDirect.isEmpty()
                        ? fetchAllDirectIndonesian(today, merged)
                        : cachedDirect;
                if (!directFresh.isEmpty()) {
                    // Direct official Indonesian feeds take priority over XMLTV for those exact channels
                    merged.putAll(directFresh);
                    if (directStale || cachedDirect.isEmpty()) {
                        writeDirectCache(today, directFresh);
                    }
                }

                if (!merged.isEmpty()) {
                    byChannel = merged;
                    iconByChannel = mergedIcons;
                    displayNameByChannel = mergedNames;
                    loadedDay = today;
                    Log.i(TAG, "LiveEpg loaded channels=" + merged.size()
                            + " directID=" + directFresh.size()
                            + " icons=" + mergedIcons.size() + " day=" + today);
                    main.post(onUpdated);
                }
            } catch (Throwable t) {
                Log.w(TAG, "LiveEpg refresh error: " + t);
            } finally {
                loading = false;
            }
        });
    }

    void shutdown() {
        io.shutdownNow();
    }

    /** Returns XMLTV <icon src="..."> URL for a channel name if present, else "". */
    String iconUrl(String channelName) {
        if (channelName == null || channelName.isEmpty() || iconByChannel.isEmpty()) return "";
        for (String key : lookupCandidates(channelName)) {
            String url = iconByChannel.get(key);
            if (url != null) return url;
            String[] aliases = CHANNEL_ALIASES.get(key);
            if (aliases != null) {
                for (String a : aliases) {
                    url = iconByChannel.get(a);
                    if (url != null) return url;
                }
            }
        }
        return "";
    }

    private List<String> lookupCandidates(String channelName) {
        List<String> out = new ArrayList<>(4);
        String k1 = normalise(channelName);
        if (!k1.isEmpty()) out.add(k1);
        if (k1.length() > 3 && (k1.endsWith("my") || k1.endsWith("sg"))) {
            out.add(k1.substring(0, k1.length() - 2));
        }
        // Only trim trailing "id" when it is NOT cnnid/cnbcid (those are handled via strict aliases)
        if (k1.length() > 4 && k1.endsWith("id") && !k1.equals("cnnid") && !k1.equals("cnbcid")) {
            out.add(k1.substring(0, k1.length() - 2));
        }
        return out;
    }

    private List<Slot> resolveSlots(String channelName) {
        if (channelName == null || channelName.isEmpty() || byChannel.isEmpty()) return null;
        for (String key : lookupCandidates(channelName)) {
            List<Slot> s = byChannel.get(key);
            if (s != null && !s.isEmpty()) return s;
            String[] aliases = CHANNEL_ALIASES.get(key);
            if (aliases != null) {
                for (String a : aliases) {
                    s = byChannel.get(a);
                    if (s != null && !s.isEmpty()) return s;
                }
            }
        }
        return null;
    }

    private static boolean hasLiveSlot(List<Slot> slots, long nowMs) {
        if (slots == null || slots.isEmpty()) return false;
        for (Slot s : slots) {
            if (s.startMs <= nowMs && s.stopMs > nowMs) return true;
        }
        return false;
    }

    /** Returns the currently airing programme for this channel (e.g. "21:00 · Dunia Dalam Berita"), or "". */
    String currentShow(String channelName) {
        List<Slot> slots = resolveSlots(channelName);
        if (slots == null || slots.isEmpty()) return "";
        String key = normalise(channelName);
        long nowMs = System.currentTimeMillis();
        ZoneId localZone = ZoneId.systemDefault();
        for (Slot s : slots) {
            if (s.startMs <= nowMs && s.stopMs > nowMs) {
                if (isGarbageTitle(s.title, key)) continue;
                String time = TIME_FMT.format(ZonedDateTime.ofInstant(
                        Instant.ofEpochMilli(s.startMs), localZone));
                return time + " · " + s.title;
            }
        }
        return "";
    }

    /** Returns 0f..1f progress of the currently airing show, or -1f when unavailable. */
    float currentProgress(String channelName) {
        List<Slot> slots = resolveSlots(channelName);
        if (slots == null || slots.isEmpty()) return -1f;
        String key = normalise(channelName);
        long nowMs = System.currentTimeMillis();
        for (Slot s : slots) {
            if (s.startMs <= nowMs && s.stopMs > nowMs) {
                if (isGarbageTitle(s.title, key)) continue;
                long dur = s.stopMs - s.startMs;
                if (dur <= 0) continue;
                float p = (nowMs - s.startMs) / (float) dur;
                return Math.max(0.02f, Math.min(1f, p));
            }
        }
        return -1f;
    }

    /** Returns currently airing + upcoming shows for a channel. */
    List<ShowSlot> upcomingShows(String channelName, int maxCount) {
        List<ShowSlot> result = new ArrayList<>();
        List<Slot> slots = resolveSlots(channelName);
        if (slots == null || slots.isEmpty()) return result;
        String key = normalise(channelName);
        List<Slot> sorted = new ArrayList<>(slots);
        Collections.sort(sorted, (a, b) -> Long.compare(a.startMs, b.startMs));
        long nowMs = System.currentTimeMillis();
        ZoneId localZone = ZoneId.systemDefault();
        for (Slot s : sorted) {
            if (s.stopMs <= nowMs) continue;
            if (isGarbageTitle(s.title, key)) continue;
            boolean live = s.startMs <= nowMs && s.stopMs > nowMs;
            String hm = TIME_FMT.format(ZonedDateTime.ofInstant(
                    Instant.ofEpochMilli(s.startMs), localZone));
            result.add(new ShowSlot(s.startMs, s.stopMs, hm, s.title, live));
            if (result.size() >= maxCount) break;
        }
        return result;
    }

    /** Parallel fetch of official direct Indonesian EPG feeds + gap-fillers. */
    private Map<String, List<Slot>> fetchAllDirectIndonesian(String todayIso, Map<String, List<Slot>> existingXml) {
        Map<String, List<Slot>> out = new ConcurrentHashMap<>();
        long nowMs = System.currentTimeMillis();

        // Build task list: CNN ID + CNBC ID + VIDIO_PRIMARY + any VIDIO_FALLBACK missing live slot in XMLTV
        List<Runnable> tasks = new ArrayList<>();
        tasks.add(() -> {
            List<Slot> s = fetchCnnIndonesia(todayIso);
            if (!s.isEmpty()) out.put("cnnindonesia", s);
        });
        tasks.add(() -> {
            List<Slot> s = fetchCnbcIndonesia(todayIso);
            if (!s.isEmpty()) out.put("cnbcindonesia", s);
        });
        for (String[] row : VIDIO_PRIMARY) {
            final String chKey = row[0], vidId = row[1], jadwalSlug = row[2];
            tasks.add(() -> {
                List<Slot> s = fetchVidioSchedule(vidId, todayIso);
                if (s.isEmpty() && !jadwalSlug.isEmpty()) {
                    s = fetchJadwalTv(jadwalSlug, todayIso);
                }
                if (!s.isEmpty()) out.put(chKey, s);
            });
        }
        for (String[] row : VIDIO_FALLBACK) {
            final String chKey = row[0], vidId = row[1], jadwalSlug = row[2];
            if (hasLiveSlot(existingXml.get(chKey), nowMs)) continue;
            tasks.add(() -> {
                List<Slot> s = fetchVidioSchedule(vidId, todayIso);
                if (s.isEmpty() && !jadwalSlug.isEmpty()) {
                    s = fetchJadwalTv(jadwalSlug, todayIso);
                }
                if (!s.isEmpty()) out.put(chKey, s);
            });
        }

        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch latch = new CountDownLatch(tasks.size());
        for (Runnable r : tasks) {
            pool.execute(() -> {
                try {
                    r.run();
                } catch (Throwable ignored) {
                } finally {
                    latch.countDown();
                }
            });
        }
        try {
            latch.await(22, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        } finally {
            pool.shutdownNow();
        }
        return out;
    }

    /** Official CNN Indonesia JSON API: https://www.cnnindonesia.com/api/v2/tv/jadwalv2 */
    private static List<Slot> fetchCnnIndonesia(String todayIso) {
        List<Slot> out = new ArrayList<>();
        try {
            String body = httpGetString(CNN_ID_API,
                    "https://www.cnnindonesia.com/tv",
                    "application/json, text/plain, */*", true);
            if (body == null || body.isEmpty()) return out;
            JSONObject root = new JSONObject(body);
            JSONObject data = root.optJSONObject("data");
            if (data == null) return out;
            JSONArray arr = data.optJSONArray("jadwal");
            if (arr == null) return out;

            LocalDate today = LocalDate.parse(todayIso, DATE_FMT);
            LocalDate tomorrow = today.plusDays(1);
            int todayJs = toJsDayIndex(today.getDayOfWeek());
            int tomorrowJs = toJsDayIndex(tomorrow.getDayOfWeek());

            parseCnnDay(arr, todayJs, today, out);
            parseCnnDay(arr, tomorrowJs, tomorrow, out);
            Log.i(TAG, "Direct EPG CNN Indonesia slots=" + out.size());
        } catch (Throwable t) {
            Log.w(TAG, "fetchCnnIndonesia error: " + t);
        }
        return out;
    }

    private static void parseCnnDay(JSONArray arr, int targetDayIndex, LocalDate day, List<Slot> out) {
        for (int i = 0; i < arr.length(); i++) {
            JSONObject item = arr.optJSONObject(i);
            if (item == null) continue;
            if (item.optInt("day_index", -1) != targetDayIndex) continue;
            String st = item.optString("start_time", "").trim();
            String en = item.optString("end_time", "").trim();
            String title = prettifyTitle(decodeHtml(item.optString("title", "")).trim());
            if (st.length() < 4 || en.length() < 4 || title.isEmpty()) continue;
            long[] range = parseWibRange(day, st, en);
            if (range != null) out.add(new Slot(range[0], range[1], title));
        }
    }

    private static int toJsDayIndex(DayOfWeek dow) {
        // Java: Monday=1..Sunday=7 -> JS dayjs().day(): Sunday=0, Monday=1..Saturday=6
        return dow.getValue() % 7;
    }

    /** Official CNBC Indonesia Widget API: https://www.cnbcindonesia.com/widget/tv_schedule */
    private static List<Slot> fetchCnbcIndonesia(String todayIso) {
        List<Slot> out = new ArrayList<>();
        try {
            String body = httpGetString(CNBC_ID_API,
                    "https://www.cnbcindonesia.com/tv",
                    "application/json, text/plain, */*", true);
            if (body == null || body.isEmpty()) return out;
            JSONObject root = new JSONObject(body);
            String html = root.optString("content", "");
            if (html.isEmpty()) return out;

            LocalDate baseDay = LocalDate.parse(todayIso, DATE_FMT);
            LocalDate curDay = baseDay;
            long nowMs = System.currentTimeMillis();
            int prevStartMin = -1;

            Matcher m = CNBC_LI.matcher(html);
            while (m.find()) {
                String block = m.group(1);
                if (block == null) continue;
                Matcher tm = CNBC_TIME.matcher(block);
                if (!tm.find()) continue;
                int sh = Integer.parseInt(tm.group(1));
                int sm = Integer.parseInt(tm.group(2));
                int eh = Integer.parseInt(tm.group(3));
                int em = Integer.parseInt(tm.group(4));
                if (sh > 23 || sm > 59 || eh > 24 || em > 59) continue;

                // Extract title text (everything outside tags except the time range itself)
                String plain = block.replaceAll("<[^>]+>", "\n");
                String title = "";
                for (String part : plain.split("\n")) {
                    String p = decodeHtml(part).trim();
                    if (p.isEmpty()) continue;
                    if (CNBC_TIME.matcher(p).find()) continue;
                    if ("LIVE".equalsIgnoreCase(p) || "ON AIR".equalsIgnoreCase(p) || "SCHEDULE".equalsIgnoreCase(p)) continue;
                    title = p;
                    break;
                }
                if (title.isEmpty()) continue;

                int startMin = sh * 60 + sm;
                if (prevStartMin < 0) {
                    long probeStart = curDay.atTime(sh, sm).atZone(WIB).toInstant().toEpochMilli();
                    if (probeStart > nowMs + 6 * 3_600_000L) {
                        curDay = curDay.minusDays(1);
                    }
                } else if (startMin < prevStartMin) {
                    curDay = curDay.plusDays(1);
                }
                prevStartMin = startMin;

                long startMs = curDay.atTime(sh, sm).atZone(WIB).toInstant().toEpochMilli();
                LocalDate endDay = curDay;
                int endMin = (eh == 24 ? 24 * 60 : eh * 60 + em);
                if (eh == 24 || endMin <= startMin) {
                    endDay = curDay.plusDays(1);
                    if (eh == 24) eh = 0;
                }
                long stopMs = endDay.atTime(eh, em).atZone(WIB).toInstant().toEpochMilli();
                out.add(new Slot(startMs, stopMs, title));
            }
            Log.i(TAG, "Direct EPG CNBC Indonesia slots=" + out.size());
        } catch (Throwable t) {
            Log.w(TAG, "fetchCnbcIndonesia error: " + t);
        }
        return out;
    }

    /** Official Vidio Daily Schedule HTML: https://www.vidio.com/live/{id}/schedules */
    private static List<Slot> fetchVidioSchedule(String vidioId, String todayIso) {
        List<Slot> out = new ArrayList<>();
        try {
            String url = String.format(Locale.ROOT, VIDIO_SCHED_FMT, vidioId);
            String html = httpGetString(url, "https://www.vidio.com/live", "text/html,*/*", false);
            if (html == null || html.isEmpty()) return out;

            LocalDate today = LocalDate.parse(todayIso, DATE_FMT);
            LocalDate tomorrow = today.plusDays(1);
            parseVidioDayChunk(html, today, out);
            parseVidioDayChunk(html, tomorrow, out);
        } catch (Throwable t) {
            Log.w(TAG, "fetchVidioSchedule(" + vidioId + ") error: " + t);
        }
        return out;
    }

    private static void parseVidioDayChunk(String html, LocalDate day, List<Slot> out) {
        String marker = "id=\"schedule-content-" + YMD_FMT.format(day) + "\"";
        int idx = html.indexOf(marker);
        if (idx < 0) return;
        int nextIdx = html.indexOf("id=\"schedule-content-", idx + marker.length());
        String chunk = nextIdx > idx ? html.substring(idx, nextIdx) : html.substring(idx);
        Matcher m = VIDIO_ITEM.matcher(chunk);
        while (m.find()) {
            String st = m.group(1);
            String en = m.group(2);
            String title = decodeHtml(m.group(3)).trim();
            if (title.isEmpty() || isGarbageTitle(title, "")) continue;
            long[] range = parseWibRange(day, st, en);
            if (range != null) out.add(new Slot(range[0], range[1], title));
        }
    }

    /** Lightweight jadwaltv.net fallback for Indonesian national FTA stations. */
    private static List<Slot> fetchJadwalTv(String slug, String dateIso) {
        List<Slot> out = new ArrayList<>();
        try {
            String html = httpGetString(String.format(Locale.ROOT, JADWALTV_FMT, slug),
                    "https://www.jadwaltv.net/", "text/html,*/*", false);
            if (html == null || html.isEmpty()) return out;
            LocalDate day = LocalDate.parse(dateIso, DATE_FMT);
            List<Long> starts = new ArrayList<>();
            List<String> titles = new ArrayList<>();
            Matcher m = JADWAL_ROW.matcher(html);
            while (m.find()) {
                String hm = m.group(1);
                String title = decodeHtml(m.group(2)).trim();
                if (hm == null || title.isEmpty()) continue;
                int sh = Integer.parseInt(hm.substring(0, 2));
                int sm = Integer.parseInt(hm.substring(3, 5));
                if (sh > 23 || sm > 59) continue;
                starts.add(day.atTime(sh, sm).atZone(WIB).toInstant().toEpochMilli());
                titles.add(title);
            }
            long endOfDayMs = day.plusDays(1).atStartOfDay(WIB).toInstant().toEpochMilli();
            for (int i = 0; i < starts.size(); i++) {
                long stMs = starts.get(i);
                long stopMs = (i + 1 < starts.size() && starts.get(i + 1) > stMs)
                        ? starts.get(i + 1)
                        : endOfDayMs;
                out.add(new Slot(stMs, stopMs, titles.get(i)));
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static long[] parseWibRange(LocalDate day, String startHm, String endHm) {
        try {
            String[] sp = startHm.replace('.', ':').split(":");
            String[] ep = endHm.replace('.', ':').split(":");
            int sh = Integer.parseInt(sp[0].trim());
            int sm = Integer.parseInt(sp[1].trim());
            int eh = Integer.parseInt(ep[0].trim());
            int em = Integer.parseInt(ep[1].trim());
            if (sh > 23 || sm > 59 || eh > 24 || em > 59) return null;
            long startMs = day.atTime(sh, sm).atZone(WIB).toInstant().toEpochMilli();
            LocalDate endDay = day;
            int startMin = sh * 60 + sm;
            int endMin = (eh == 24 ? 24 * 60 : eh * 60 + em);
            if (eh == 24 || endMin <= startMin) {
                endDay = day.plusDays(1);
                if (eh == 24) eh = 0;
            }
            long stopMs = endDay.atTime(eh, em).atZone(WIB).toInstant().toEpochMilli();
            return new long[]{startMs, stopMs};
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String httpGetString(String urlStr, String referer, String accept, boolean xhr) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(7000);
            conn.setReadTimeout(10000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36");
            conn.setRequestProperty("Accept", accept);
            conn.setRequestProperty("Accept-Encoding", "gzip");
            if (referer != null) conn.setRequestProperty("Referer", referer);
            if (xhr) conn.setRequestProperty("X-Requested-With", "XMLHttpRequest");
            if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) return null;
            InputStream raw = conn.getInputStream();
            String enc = conn.getContentEncoding();
            InputStream in = (enc != null && enc.toLowerCase(Locale.ROOT).contains("gzip"))
                    ? new GZIPInputStream(raw)
                    : raw;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                char[] buf = new char[8192];
                int n;
                while ((n = br.read(buf)) >= 0) {
                    sb.append(buf, 0, n);
                    if (sb.length() > 600 * 1024) break;
                }
            }
            return sb.toString();
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private void downloadToCache(String urlStr, File destFile) {
        File tmp = new File(destFile.getParentFile(), destFile.getName() + ".tmp");
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(9000);
            conn.setReadTimeout(24000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "CleanYourTV/2.9");
            conn.setRequestProperty("Accept-Encoding", "gzip");
            if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) return;
            String enc = conn.getContentEncoding();
            boolean wireGz = (enc != null && enc.toLowerCase(Locale.ROOT).contains("gzip"))
                    || urlStr.toLowerCase(Locale.ROOT).endsWith(".gz");
            try (InputStream in = conn.getInputStream();
                 FileOutputStream fos = new FileOutputStream(tmp)) {
                byte[] first = new byte[2];
                int n0 = in.read(first);
                if (n0 <= 0) return;
                boolean isGzMagic = (n0 >= 2 && (first[0] & 0xFF) == 0x1F && (first[1] & 0xFF) == 0x8B);
                OutputStream out = (isGzMagic || wireGz) ? fos : new GZIPOutputStream(fos);
                try {
                    out.write(first, 0, n0);
                    byte[] buf = new byte[16 * 1024];
                    int total = n0;
                    for (int n = in.read(buf); n >= 0; n = in.read(buf)) {
                        total += n;
                        if (total > 24 * 1024 * 1024) return;
                        out.write(buf, 0, n);
                    }
                    if (out instanceof GZIPOutputStream) {
                        ((GZIPOutputStream) out).finish();
                    }
                    out.flush();
                } finally {
                    if (out != fos) out.close();
                }
            }
            if (tmp.length() > 1024) {
                //noinspection ResultOfMethodCallIgnored
                tmp.renameTo(destFile);
            }
        } catch (Throwable ignored) {
        } finally {
            if (conn != null) conn.disconnect();
            //noinspection ResultOfMethodCallIgnored
            if (tmp.exists()) tmp.delete();
        }
    }

    private void writeDirectCache(String today, Map<String, List<Slot>> map) {
        File tmp = new File(cacheDir, "epg_direct_id_v2.tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            StringBuilder sb = new StringBuilder();
            sb.append(today).append('\n');
            for (Map.Entry<String, List<Slot>> e : map.entrySet()) {
                String ch = e.getKey();
                for (Slot s : e.getValue()) {
                    sb.append(ch).append('\t').append(s.startMs).append('\t').append(s.stopMs).append('\t')
                            .append(s.title.replace('\n', ' ').replace('\t', ' ')).append('\n');
                }
            }
            fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            //noinspection ResultOfMethodCallIgnored
            tmp.renameTo(directCacheFile);
        } catch (Throwable ignored) {
            //noinspection ResultOfMethodCallIgnored
            if (tmp.exists()) tmp.delete();
        }
    }

    private Map<String, List<Slot>> readDirectCache(String expectedDay) {
        Map<String, List<Slot>> out = new HashMap<>();
        if (!directCacheFile.exists()) return out;
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream(directCacheFile), StandardCharsets.UTF_8))) {
            String first = br.readLine();
            if (first == null || !expectedDay.equals(first.trim())) return out;
            String line;
            while ((line = br.readLine()) != null) {
                String[] p = line.split("\t", 4);
                if (p.length < 4) continue;
                String ch = p[0];
                long st = Long.parseLong(p[1]);
                long en = Long.parseLong(p[2]);
                String title = p[3].trim();
                if (ch.isEmpty() || title.isEmpty()) continue;
                List<Slot> list = out.get(ch);
                if (list == null) {
                    list = new ArrayList<>();
                    out.put(ch, list);
                }
                list.add(new Slot(st, en, title));
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static String decodeHtml(String s) {
        if (s == null) return "";
        return s.replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&#039;", "'")
                .replace("&#39;", "'")
                .replace("&apos;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">");
    }

    /** Formats ALL-CAPS titles like "CNN INDONESIA PRIME NEWS" cleanly while preserving acronyms. */
    private static String prettifyTitle(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        boolean hasLower = false;
        for (int i = 0; i < raw.length(); i++) {
            if (Character.isLowerCase(raw.charAt(i))) {
                hasLower = true;
                break;
            }
        }
        if (hasLower) return raw;
        String[] words = raw.split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < words.length; i++) {
            String w = words[i];
            if (w.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            String cleanAlpha = w.replaceAll("[^A-Z0-9]", "");
            if (KEEP_UPPER_WORDS.contains(cleanAlpha)) {
                sb.append(w);
            } else if (w.length() == 1) {
                sb.append(w);
            } else {
                sb.append(Character.toUpperCase(w.charAt(0)))
                        .append(w.substring(1).toLowerCase(Locale.ROOT));
            }
        }
        return sb.toString();
    }

    private static boolean isGarbageTitle(String title, String channelKey) {
        if (title == null) return true;
        String t = title.trim();
        if (t.isEmpty()) return true;
        String low = t.toLowerCase(Locale.ROOT);
        if (low.contains("schedule is not available")
                || low.contains("schedule not available")
                || low.equals("no information")
                || low.equals("no program")
                || low.equals("tba")
                || low.equals("to be announced")) {
            return true;
        }
        if (channelKey != null && !channelKey.isEmpty() && normalise(t).equals(channelKey)) {
            return true;
        }
        return false;
    }

    private static Map<String, List<Slot>> parseWindow(File gzFile, Map<String, String> iconsOut,
                                                       Map<String, String> namesOut) throws Exception {
        long nowMs = System.currentTimeMillis();
        long minStopMs = nowMs - 2 * 3_600_000L;
        long maxStartMs = nowMs + 24 * 3_600_000L;

        Map<String, String> idToNormName = new HashMap<>();
        Map<String, String> idToIcon = new HashMap<>();
        Map<String, String> primaryCidForNorm = new HashMap<>();
        Map<String, List<Slot>> out = new HashMap<>();

        try (InputStream fis = new FileInputStream(gzFile);
             InputStream gzis = new GZIPInputStream(fis)) {
            XmlPullParser p = Xml.newPullParser();
            p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
            p.setInput(gzis, "UTF-8");

            String curChannelId = null;
            String progChannelId = null;
            long progStartMs = 0L;
            long progStopMs = 0L;
            boolean inChannel = false;
            boolean inProg = false;

            int ev = p.getEventType();
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    String tag = p.getName();
                    if ("channel".equals(tag)) {
                        inChannel = true;
                        curChannelId = p.getAttributeValue(null, "id");
                    } else if (inChannel && "display-name".equals(tag) && curChannelId != null) {
                        String dn = p.nextText();
                        if (dn != null && !dn.trim().isEmpty() && !idToNormName.containsKey(curChannelId)) {
                            String cleanDn = dn.trim().replaceAll("\",$", "").trim();
                            String norm = normalise(cleanDn);
                            if (!norm.isEmpty()) {
                                idToNormName.put(curChannelId, norm);
                                if (!namesOut.containsKey(norm)) namesOut.put(norm, cleanDn);
                                String ic = idToIcon.get(curChannelId);
                                if (ic != null && !iconsOut.containsKey(norm)) iconsOut.put(norm, ic);
                            }
                        }
                    } else if (inChannel && "icon".equals(tag) && curChannelId != null) {
                        String src = p.getAttributeValue(null, "src");
                        if (src != null && (src.startsWith("http://") || src.startsWith("https://"))) {
                            idToIcon.put(curChannelId, src);
                            String norm = idToNormName.get(curChannelId);
                            if (norm != null && !iconsOut.containsKey(norm)) iconsOut.put(norm, src);
                        }
                    } else if ("programme".equals(tag)) {
                        progChannelId = p.getAttributeValue(null, "channel");
                        String st = p.getAttributeValue(null, "start");
                        String en = p.getAttributeValue(null, "stop");
                        if (progChannelId != null && st != null && en != null) {
                            progStartMs = parseXmltvTime(st);
                            progStopMs = parseXmltvTime(en);
                            inProg = progStartMs > 0 && progStopMs > minStopMs && progStartMs < maxStartMs;
                        } else {
                            inProg = false;
                        }
                    } else if (inProg && "title".equals(tag)) {
                        String title = p.nextText();
                        String normName = idToNormName.get(progChannelId);
                        if (normName != null && !normName.isEmpty() && title != null && !isGarbageTitle(title, normName)) {
                            String chosenCid = primaryCidForNorm.get(normName);
                            if (chosenCid == null) {
                                primaryCidForNorm.put(normName, progChannelId);
                                chosenCid = progChannelId;
                            }
                            if (chosenCid.equals(progChannelId)) {
                                List<Slot> list = out.get(normName);
                                if (list == null) {
                                    list = new ArrayList<>();
                                    out.put(normName, list);
                                }
                                list.add(new Slot(progStartMs, progStopMs, title.trim()));
                            }
                        }
                        inProg = false;
                    }
                } else if (ev == XmlPullParser.END_TAG) {
                    String tag = p.getName();
                    if ("channel".equals(tag)) {
                        inChannel = false;
                        curChannelId = null;
                    } else if ("programme".equals(tag)) {
                        inProg = false;
                    }
                }
                ev = p.next();
            }
        }
        return out;
    }

    /** Parses XMLTV timestamp like "20261225140000 +0700" or "20261225070000 +0000" to UTC epoch millis. */
    private static long parseXmltvTime(String raw) {
        try {
            String s = raw.trim();
            if (s.length() < 14) return -1L;
            int y = Integer.parseInt(s.substring(0, 4));
            int mo = Integer.parseInt(s.substring(4, 6));
            int d = Integer.parseInt(s.substring(6, 8));
            int h = Integer.parseInt(s.substring(8, 10));
            int mi = Integer.parseInt(s.substring(10, 12));
            int se = Integer.parseInt(s.substring(12, 14));
            LocalDateTime ldt = LocalDateTime.of(y, mo, d, h, mi, se);

            String rest = s.substring(14).trim();
            if (rest.length() >= 5 && (rest.charAt(0) == '+' || rest.charAt(0) == '-')) {
                int sign = rest.charAt(0) == '-' ? -1 : 1;
                int oh = Integer.parseInt(rest.substring(1, 3));
                int om = Integer.parseInt(rest.substring(3, 5));
                ZoneOffset offset = ZoneOffset.ofTotalSeconds(sign * (oh * 3600 + om * 60));
                return ldt.toInstant(offset).toEpochMilli();
            }
            return ldt.atZone(WIB).toInstant().toEpochMilli();
        } catch (Throwable ignored) {
            return -1L;
        }
    }

    /**
     * Exact-station normaliser: strips playlist decorations ([HD], (ID), "ID | ", leading channel numbers,
     * and quality tags) while STRICTLY preserving "indonesia" so CNN Indonesia / CNBC Indonesia never collide
     * with foreign parent networks (CNN International / CNBC Asia).
     */
    private static String normalise(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        s = s.replaceAll("\\[[^\\]]*\\]", " ").replaceAll("\\([^)]*\\)", " ").trim();
        int pipe = s.lastIndexOf('|');
        if (pipe >= 0 && pipe + 1 < s.length()) s = s.substring(pipe + 1).trim();
        int colon = s.indexOf(':');
        if (colon > 0 && colon <= 12 && colon + 1 < s.length()) s = s.substring(colon + 1).trim();
        int dash = s.indexOf(" - ");
        if (dash > 0 && dash <= 12 && dash + 3 < s.length()) s = s.substring(dash + 3).trim();
        s = s.replaceFirst("^\\d{1,4}[\\.)\\-\\s]+(?=[A-Za-z])", "");

        String lower = s.toLowerCase(Locale.ROOT)
                .replaceAll("\\b(fhd|uhd|hd|sd|4k|vip|raw|hevc|h265|50fps|60fps|backup|alt|live|nasional|lokal|local)\\b", " ")
                .replaceAll("[^a-z0-9]+", "");
        if ("net".equals(lower) || "nettv".equals(lower)) return "mdtv";
        return lower;
    }

    // Extra <display-name> aliases emitted in combined XMLTV so Sparkle TV / TiviMate auto-matches any playlist naming
    private static final Map<String, String[]> EXPORT_DISPLAY_ALIASES = new HashMap<>();
    static {
        EXPORT_DISPLAY_ALIASES.put("rcti", new String[]{"RCTI", "RCTI HD", "RCTI.id"});
        EXPORT_DISPLAY_ALIASES.put("sctv", new String[]{"SCTV", "SCTV HD", "SCTV.id"});
        EXPORT_DISPLAY_ALIASES.put("indosiar", new String[]{"Indosiar", "INDOSIAR", "Indosiar HD"});
        EXPORT_DISPLAY_ALIASES.put("transtv", new String[]{"Trans TV", "TRANS TV", "TRANSTV"});
        EXPORT_DISPLAY_ALIASES.put("trans7", new String[]{"Trans 7", "TRANS 7", "TRANS7"});
        EXPORT_DISPLAY_ALIASES.put("mnctv", new String[]{"MNCTV", "MNC TV"});
        EXPORT_DISPLAY_ALIASES.put("gtv", new String[]{"GTV", "Global TV"});
        EXPORT_DISPLAY_ALIASES.put("antv", new String[]{"ANTV", "ANTV HD"});
        EXPORT_DISPLAY_ALIASES.put("rtv", new String[]{"RTV", "Rajawali TV"});
        EXPORT_DISPLAY_ALIASES.put("tvone", new String[]{"tvOne", "TVOne", "TV ONE"});
        EXPORT_DISPLAY_ALIASES.put("metrotv", new String[]{"Metro TV", "METRO TV", "MetroTV"});
        EXPORT_DISPLAY_ALIASES.put("kompastv", new String[]{"Kompas TV", "KOMPAS TV", "KompasTV"});
        EXPORT_DISPLAY_ALIASES.put("inews", new String[]{"iNews", "iNews TV", "INEWS"});
        EXPORT_DISPLAY_ALIASES.put("mdtv", new String[]{"MDTV", "NET TV", "NET", "NET."});
        EXPORT_DISPLAY_ALIASES.put("tvri", new String[]{"TVRI", "TVRI Nasional", "TVRI HD"});
        EXPORT_DISPLAY_ALIASES.put("moji", new String[]{"Moji", "Moji TV", "O Channel"});
        EXPORT_DISPLAY_ALIASES.put("mentaritv", new String[]{"Mentari TV", "MENTARI TV"});
        EXPORT_DISPLAY_ALIASES.put("cnnindonesia", new String[]{"CNN Indonesia", "CNN INDONESIA", "CNN Indonesia TV"});
        EXPORT_DISPLAY_ALIASES.put("cnbcindonesia", new String[]{"CNBC Indonesia", "CNBC INDONESIA", "CNBC Indonesia TV"});
        EXPORT_DISPLAY_ALIASES.put("btv", new String[]{"BTV", "Berita Satu", "BeritaSatu"});
        EXPORT_DISPLAY_ALIASES.put("sindonewstv", new String[]{"SindoNews TV", "Sindo News TV", "MNC News"});
        EXPORT_DISPLAY_ALIASES.put("nusantaratv", new String[]{"Nusantara TV", "NTV"});
        EXPORT_DISPLAY_ALIASES.put("garudatv", new String[]{"Garuda TV", "GARUDA TV"});
        EXPORT_DISPLAY_ALIASES.put("sinpotv", new String[]{"Sin Po TV", "SinPo TV"});
        EXPORT_DISPLAY_ALIASES.put("jawapostv", new String[]{"Jawa Pos TV", "JawaPos TV"});
        EXPORT_DISPLAY_ALIASES.put("jaktv", new String[]{"Jak TV", "JAKTV"});
        EXPORT_DISPLAY_ALIASES.put("daaitv", new String[]{"DAAI TV"});
        EXPORT_DISPLAY_ALIASES.put("magnachannel", new String[]{"Magna Channel", "Magna TV"});
        EXPORT_DISPLAY_ALIASES.put("astrosportsplus", new String[]{"Astro Sports Plus", "ASSP 1", "Astro SuperSport 1"});
        EXPORT_DISPLAY_ALIASES.put("astroarena", new String[]{"Astro Arena", "Astro Arena HD"});
        EXPORT_DISPLAY_ALIASES.put("astroarena2", new String[]{"Astro Arena 2", "ASSP 2"});
        EXPORT_DISPLAY_ALIASES.put("bein1", new String[]{"beIN Sports 1", "beIN 1", "BEIN 1"});
        EXPORT_DISPLAY_ALIASES.put("bein2", new String[]{"beIN Sports 2", "beIN 2", "BEIN 2"});
        EXPORT_DISPLAY_ALIASES.put("bein3", new String[]{"beIN Sports 3", "beIN 3", "BEIN 3"});
        EXPORT_DISPLAY_ALIASES.put("spotv", new String[]{"SPOTV", "SPOTV 1"});
        EXPORT_DISPLAY_ALIASES.put("spotv2", new String[]{"SPOTV 2"});
    }

    /**
     * Exports ALL merged EPG sources (CNN ID + CNBC ID + Vidio + epgshare01 ID/MY/SG + AqFad2811 Astro/UnifiTV + jadwaltv.net)
     * as a single clean standard XMLTV feed ready to paste into Sparkle TV (http://127.0.0.1:8765/epg.xml or /epg.xml.gz).
     */
    static byte[] exportCombinedXmltv(boolean gzip) {
        LiveEpg inst = latestInstance;
        if (inst != null && inst.byChannel.isEmpty()) {
            inst.refreshIfNeeded();
            for (int i = 0; i < 20 && inst.byChannel.isEmpty(); i++) {
                try { Thread.sleep(250); } catch (InterruptedException ignored) { break; }
            }
        }
        Map<String, List<Slot>> channels = inst != null ? inst.byChannel : Collections.emptyMap();
        Map<String, String> names = inst != null ? inst.displayNameByChannel : Collections.emptyMap();
        Map<String, String> icons = inst != null ? inst.iconByChannel : Collections.emptyMap();

        // Map priority pretty display names
        Map<String, String> prioNames = new HashMap<>();
        for (String[] p : PRIORITY_CHANNELS) prioNames.put(p[0], p[1]);

        List<String> keys = new ArrayList<>(channels.keySet());
        Collections.sort(keys);

        StringBuilder sb = new StringBuilder(256 * 1024);
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append("<tv generator-info-name=\"CleanYourTV-Combined-EPG\">\n");

        // 1. Emit <channel> definitions
        for (String key : keys) {
            List<Slot> slots = channels.get(key);
            if (slots == null || slots.isEmpty()) continue;
            String cid = key + ".cleanyourtv";
            sb.append("  <channel id=\"").append(xmlEsc(cid)).append("\">\n");
            LinkedHashSet<String> dns = new LinkedHashSet<>();
            String[] extra = EXPORT_DISPLAY_ALIASES.get(key);
            if (extra != null) Collections.addAll(dns, extra);
            String pn = prioNames.get(key);
            if (pn != null) dns.add(pn);
            String orig = names.get(key);
            if (orig != null && !orig.isEmpty()) dns.add(orig);
            if (dns.isEmpty()) dns.add(key.toUpperCase(Locale.ROOT));
            for (String dn : dns) {
                sb.append("    <display-name>").append(xmlEsc(dn)).append("</display-name>\n");
            }
            String ic = icons.get(key);
            if (ic != null && !ic.isEmpty()) {
                sb.append("    <icon src=\"").append(xmlEsc(ic)).append("\" />\n");
            }
            sb.append("  </channel>\n");
        }

        // 2. Emit <programme> items (sorted by start time per channel)
        for (String key : keys) {
            List<Slot> rawSlots = channels.get(key);
            if (rawSlots == null || rawSlots.isEmpty()) continue;
            List<Slot> slots = new ArrayList<>(rawSlots);
            Collections.sort(slots, (a, b) -> Long.compare(a.startMs, b.startMs));
            String cid = key + ".cleanyourtv";
            for (Slot s : slots) {
                if (s.stopMs <= s.startMs || isGarbageTitle(s.title, key)) continue;
                String st = XMLTV_TS_FMT.format(ZonedDateTime.ofInstant(Instant.ofEpochMilli(s.startMs), WIB));
                String en = XMLTV_TS_FMT.format(ZonedDateTime.ofInstant(Instant.ofEpochMilli(s.stopMs), WIB));
                sb.append("  <programme start=\"").append(st).append("\" stop=\"").append(en)
                        .append("\" channel=\"").append(xmlEsc(cid)).append("\">\n")
                        .append("    <title lang=\"id\">").append(xmlEsc(s.title)).append("</title>\n")
                        .append("  </programme>\n");
            }
        }
        sb.append("</tv>\n");

        byte[] raw = sb.toString().getBytes(StandardCharsets.UTF_8);
        if (!gzip) return raw;
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(raw.length / 4);
            try (GZIPOutputStream gzos = new GZIPOutputStream(bos)) {
                gzos.write(raw);
            }
            return bos.toByteArray();
        } catch (Throwable ignored) {
            return raw;
        }
    }

    private static String xmlEsc(String s) {
        if (s == null) return "";
        StringBuilder out = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&': out.append("&amp;"); break;
                case '<': out.append("&lt;"); break;
                case '>': out.append("&gt;"); break;
                case '"': out.append("&quot;"); break;
                case '\'': out.append("&apos;"); break;
                default:
                    if (c >= 0x20 || c == '\t' || c == '\n' || c == '\r') out.append(c);
            }
        }
        return out.toString();
    }
}
