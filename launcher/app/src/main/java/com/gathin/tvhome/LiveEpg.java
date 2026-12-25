package com.gathin.tvhome;

import android.content.Context;
import android.os.Handler;
import android.util.Log;
import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * Accurate streaming EPG loader for Sparkle TV Recent Channels cards.
 * - Primary feed: epgshare01 Indonesian XMLTV (proper +0700 WIB offsets for 200+ ID channels).
 * - Official MNC Vision schedule supplement for RCTI (missing from public XMLTV feeds).
 * Parses XMLTV timestamps with full timezone-offset conversion to UTC epoch millis so current
 * programmes match live Indonesian broadcasts accurately, and refreshes automatically every 3 hours
 * or on calendar day rollover.
 */
final class LiveEpg {
    private static final String TAG = "TvHomePreview";
    private static final String[][] XMLTV_FEEDS = {
            {"id", "https://epgshare01.online/epgshare01/epg_ripper_ID1.xml.gz", "epg_id_v2.xml.gz"},
            {"my", "https://epgshare01.online/epgshare01/epg_ripper_MY1.xml.gz", "epg_my_v1.xml.gz"},
            {"sg", "https://epgshare01.online/epgshare01/epg_ripper_SG1.xml.gz", "epg_sg_v1.xml.gz"}
    };
    private static final String RCTI_URL = "https://www.jadwaltv.net/channel/rcti";
    private static final long REFRESH_MS = 3 * 3_600_000L;
    private static final ZoneId WIB = ZoneId.of("Asia/Jakarta");
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT);
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT);

    private static final Pattern JADWAL_ROW = Pattern.compile(
            "<tr[^>]*><td>(\\d{2}:\\d{2})WIB</td><td>([^<]+)</td></tr>",
            Pattern.CASE_INSENSITIVE
    );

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
            // Indonesia National FTA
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
            {"cnbc", "CNBC Indonesia"},
            {"cnn", "CNN"},
            // Sports (beIN, SPOTV, Astro)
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
            // Kids & Docs
            {"cartoonnetwork", "Cartoon Network"},
            {"nickelodeon", "Nickelodeon"},
            {"discovery", "Discovery Channel"},
            {"natgeo", "National Geographic"},
            {"bbcearth", "BBC Earth"}
    };

    private static final Map<String, String[]> CHANNEL_ALIASES = new HashMap<>();
    static {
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
        CHANNEL_ALIASES.put("mdtv", new String[]{"nettv", "net"});
        CHANNEL_ALIASES.put("nettv", new String[]{"mdtv", "net"});
        CHANNEL_ALIASES.put("moji", new String[]{"ochannel", "mojitv"});
        CHANNEL_ALIASES.put("gtv", new String[]{"globaltv"});
        CHANNEL_ALIASES.put("btv", new String[]{"beritasatu"});
        CHANNEL_ALIASES.put("rtv", new String[]{"rajawalitv"});
        CHANNEL_ALIASES.put("hbo", new String[]{"hboasia", "hbohd"});
        CHANNEL_ALIASES.put("hbohits", new String[]{"hbohitshd"});
        CHANNEL_ALIASES.put("hbofamily", new String[]{"hbofamilyhd"});
        CHANNEL_ALIASES.put("hbosignature", new String[]{"hbosignaturehd"});
        CHANNEL_ALIASES.put("cinemax", new String[]{"cinemaxhd"});
        CHANNEL_ALIASES.put("axn", new String[]{"axnhd", "sonyaxn"});
        CHANNEL_ALIASES.put("warnertv", new String[]{"warner", "warnertvhd"});
        CHANNEL_ALIASES.put("cnn", new String[]{"cnninternational", "cnnindonesia", "cnnhd"});
        CHANNEL_ALIASES.put("cnnindonesia", new String[]{"cnn", "cnninternational"});
        CHANNEL_ALIASES.put("cnbc", new String[]{"cnbcasia", "cnbcindonesia"});
        CHANNEL_ALIASES.put("cnbcindonesia", new String[]{"cnbc", "cnbcasia"});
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
    private final File rctiCacheFile;
    private final Handler main;
    private final Runnable onUpdated;
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tvhome-epg");
        t.setDaemon(true);
        return t;
    });

    private volatile Map<String, List<Slot>> byChannel = Collections.emptyMap();
    private volatile Map<String, String> iconByChannel = Collections.emptyMap();
    private volatile String loadedDay = "";
    private volatile boolean loading;

    LiveEpg(Context ctx, Handler main, Runnable onUpdated) {
        this.cacheDir = ctx.getCacheDir();
        this.rctiCacheFile = new File(cacheDir, "epg_rcti_v2.txt");
        this.main = main;
        this.onUpdated = onUpdated;
        latestInstance = this;
    }

    static List<ChannelGuide> guideSnapshot() {
        List<ChannelGuide> out = new ArrayList<>();
        LiveEpg inst = latestInstance;
        if (inst == null || inst.byChannel.isEmpty()) return out;
        java.util.Set<String> used = new java.util.HashSet<>();
        for (String[] p : PRIORITY_CHANNELS) {
            List<ShowSlot> shows = inst.upcomingShows(p[0], 18);
            if (!shows.isEmpty()) {
                out.add(new ChannelGuide(p[1], shows));
                used.add(p[0]);
                String[] al = CHANNEL_ALIASES.get(p[0]);
                if (al != null) Collections.addAll(used, al);
            }
        }
        // Include extra regional channels (Indonesia, Astro MY, Singapore) up to 80 total
        List<String> keys = new ArrayList<>(inst.byChannel.keySet());
        Collections.sort(keys);
        for (String k : keys) {
            if (out.size() >= 80) break;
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
        boolean rctiStale = !rctiCacheFile.exists() || rctiCacheFile.length() < 32
                || !today.equals(loadedDay)
                || (System.currentTimeMillis() - rctiCacheFile.lastModified() > REFRESH_MS);
        if (!anyXmlStale && !rctiStale && !byChannel.isEmpty() && today.equals(loadedDay)) return;

        loading = true;
        io.execute(() -> {
            try {
                Map<String, List<Slot>> merged = new HashMap<>();
                Map<String, String> mergedIcons = new HashMap<>();
                for (int fi = 0; fi < XMLTV_FEEDS.length; fi++) {
                    String[] feed = XMLTV_FEEDS[fi];
                    File f = new File(cacheDir, feed[2]);
                    boolean stale = !f.exists() || f.length() < 1024
                            || (System.currentTimeMillis() - f.lastModified() > REFRESH_MS);
                    if (stale) downloadToCache(feed[1], f);
                    if (f.exists() && f.length() > 1024) {
                        Map<String, String> feedIcons = new HashMap<>();
                        Map<String, List<Slot>> feedSlots = parseWindow(f, feedIcons);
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
                        // Publish right after ID1 so Indonesian channels appear immediately!
                        if (fi == 0 && !merged.isEmpty()) {
                            byChannel = new HashMap<>(merged);
                            iconByChannel = new HashMap<>(mergedIcons);
                            main.post(onUpdated);
                        }
                    }
                }
                List<Slot> rctiSlots = loadOrFetchRcti(today, rctiStale);
                if (!rctiSlots.isEmpty()) {
                    merged.put("rcti", rctiSlots);
                }
                if (!merged.isEmpty()) {
                    byChannel = merged;
                    iconByChannel = mergedIcons;
                    loadedDay = today;
                    Log.i(TAG, "LiveEpg multi-region loaded channels=" + merged.size()
                            + " icons=" + mergedIcons.size() + " rctiSlots=" + rctiSlots.size() + " day=" + today);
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
        String base = channelName.trim();
        int sep = Math.max(base.lastIndexOf('|'), base.lastIndexOf(" - "));
        String tail = (sep >= 0 && sep + 1 < base.length())
                ? base.substring(base.charAt(sep) == '|' ? sep + 1 : sep + 3).trim()
                : base;
        for (String key : new String[]{normalise(base), normalise(tail)}) {
            if (key.isEmpty()) continue;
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

    private List<Slot> resolveSlots(String channelName) {
        if (channelName == null || channelName.isEmpty() || byChannel.isEmpty()) return null;
        String base = channelName.trim();
        int sep = Math.max(base.lastIndexOf('|'), base.lastIndexOf(" - "));
        String tail = (sep >= 0 && sep + 1 < base.length())
                ? base.substring(base.charAt(sep) == '|' ? sep + 1 : sep + 3).trim()
                : base;
        String[] candidates = {normalise(base), normalise(tail)};
        for (String key : candidates) {
            if (key.isEmpty()) continue;
            List<Slot> s = byChannel.get(key);
            if (s != null && !s.isEmpty()) return s;
            String[] aliases = CHANNEL_ALIASES.get(key);
            if (aliases != null) {
                for (String a : aliases) {
                    s = byChannel.get(a);
                    if (s != null && !s.isEmpty()) return s;
                }
            }
            if (key.length() > 3 && (key.endsWith("id") || key.endsWith("my") || key.endsWith("sg"))) {
                String trimmed = key.substring(0, key.length() - 2);
                s = byChannel.get(trimmed);
                if (s != null && !s.isEmpty()) return s;
                String[] tal = CHANNEL_ALIASES.get(trimmed);
                if (tal != null) {
                    for (String a : tal) {
                        s = byChannel.get(a);
                        if (s != null && !s.isEmpty()) return s;
                    }
                }
            }
        }
        return null;
    }

    /** Returns the currently airing programme for this channel (e.g. "14:00 · Rumpi: No Secret"), or "". */
    String currentShow(String channelName) {
        List<Slot> slots = resolveSlots(channelName);
        if (slots == null || slots.isEmpty()) return "";
        String key = normalise(channelName);
        long nowMs = System.currentTimeMillis();
        ZoneId localZone = ZoneId.systemDefault();
        for (Slot s : slots) {
            if (s.startMs <= nowMs && s.stopMs > nowMs) {
                if (normalise(s.title).equals(key)) return "";
                String time = TIME_FMT.format(ZonedDateTime.ofInstant(
                        java.time.Instant.ofEpochMilli(s.startMs), localZone));
                return time + " · " + s.title;
            }
        }
        return "";
    }

    /** Returns currently airing + upcoming shows for a channel (for Hold-OK EPG mini-guide & 1-click reminders). */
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
            if (normalise(s.title).equals(key)) continue;
            boolean live = s.startMs <= nowMs && s.stopMs > nowMs;
            String hm = TIME_FMT.format(ZonedDateTime.ofInstant(
                    java.time.Instant.ofEpochMilli(s.startMs), localZone));
            result.add(new ShowSlot(s.startMs, s.stopMs, hm, s.title, live));
            if (result.size() >= maxCount) break;
        }
        return result;
    }

    private void downloadToCache(String urlStr, File destFile) {
        File tmp = new File(destFile.getParentFile(), destFile.getName() + ".tmp");
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(18000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "CleanYourTV/2");
            if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) return;
            try (InputStream in = conn.getInputStream(); FileOutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[16 * 1024];
                int total = 0;
                for (int n = in.read(buf); n >= 0; n = in.read(buf)) {
                    total += n;
                    if (total > 6 * 1024 * 1024) return;
                    out.write(buf, 0, n);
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

    private List<Slot> loadOrFetchRcti(String today, boolean stale) {
        if (!stale) {
            List<Slot> cached = readRctiCache(today);
            if (!cached.isEmpty()) return cached;
        }
        List<Slot> fresh = fetchJadwalTvRcti(today);
        if (!fresh.isEmpty()) {
            writeRctiCache(today, fresh);
            return fresh;
        }
        return readRctiCache(today);
    }

    private static List<Slot> fetchJadwalTvRcti(String dateIso) {
        List<Slot> out = new ArrayList<>();
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(RCTI_URL).openConnection();
            conn.setConnectTimeout(7000);
            conn.setReadTimeout(8000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0");
            if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) return out;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                char[] buf = new char[4096];
                int n;
                while ((n = br.read(buf)) >= 0) {
                    sb.append(buf, 0, n);
                    if (sb.length() > 256 * 1024) break;
                }
            }
            LocalDate day = LocalDate.parse(dateIso, DATE_FMT);
            List<long[]> starts = new ArrayList<>();
            List<String> titles = new ArrayList<>();
            Matcher m = JADWAL_ROW.matcher(sb.toString());
            while (m.find()) {
                String hm = m.group(1);
                String title = decodeHtml(m.group(2)).trim();
                if (hm == null || title.isEmpty()) continue;
                int sh = Integer.parseInt(hm.substring(0, 2));
                int sm = Integer.parseInt(hm.substring(3, 5));
                if (sh > 23 || sm > 59) continue;
                long stMs = day.atTime(sh, sm).atZone(WIB).toInstant().toEpochMilli();
                starts.add(new long[]{stMs});
                titles.add(title);
            }
            long endOfDayMs = day.plusDays(1).atStartOfDay(WIB).toInstant().toEpochMilli();
            for (int i = 0; i < starts.size(); i++) {
                long stMs = starts.get(i)[0];
                long stopMs = (i + 1 < starts.size() && starts.get(i + 1)[0] > stMs)
                        ? starts.get(i + 1)[0]
                        : endOfDayMs;
                out.add(new Slot(stMs, stopMs, titles.get(i)));
            }
        } catch (Throwable t) {
            Log.w(TAG, "fetchJadwalTvRcti error: " + t);
        } finally {
            if (conn != null) conn.disconnect();
        }
        return out;
    }

    private void writeRctiCache(String today, List<Slot> slots) {
        try (FileOutputStream fos = new FileOutputStream(rctiCacheFile)) {
            StringBuilder sb = new StringBuilder();
            sb.append(today).append('\n');
            for (Slot s : slots) {
                sb.append(s.startMs).append('|').append(s.stopMs).append('|')
                        .append(s.title.replace('\n', ' ').replace('|', ' ')).append('\n');
            }
            fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
        }
    }

    private List<Slot> readRctiCache(String expectedDay) {
        List<Slot> out = new ArrayList<>();
        if (!rctiCacheFile.exists()) return out;
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream(rctiCacheFile), StandardCharsets.UTF_8))) {
            String first = br.readLine();
            if (first == null || !expectedDay.equals(first.trim())) return out;
            String line;
            while ((line = br.readLine()) != null) {
                int p1 = line.indexOf('|');
                int p2 = p1 > 0 ? line.indexOf('|', p1 + 1) : -1;
                if (p1 <= 0 || p2 <= p1) continue;
                long st = Long.parseLong(line.substring(0, p1));
                long en = Long.parseLong(line.substring(p1 + 1, p2));
                String title = line.substring(p2 + 1).trim();
                if (!title.isEmpty()) out.add(new Slot(st, en, title));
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
                .replace("&apos;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">");
    }

    private static Map<String, List<Slot>> parseWindow(File gzFile, Map<String, String> iconsOut) throws Exception {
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
                            String norm = normalise(dn);
                            if (!norm.isEmpty()) {
                                idToNormName.put(curChannelId, norm);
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
                        if (normName != null && !normName.isEmpty() && title != null && !title.trim().isEmpty()) {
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

    private static String normalise(String raw) {
        if (raw == null) return "";
        String s = raw.toLowerCase(Locale.ROOT)
                .replaceAll("\\b(fhd|uhd|hd|sd|4k|id|indo|indonesia|tv\\s+nasional)\\b", " ")
                .replaceAll("[^a-z0-9]+", "");
        if ("net".equals(s) || "nettv".equals(s)) return "mdtv";
        if ("trans7".equals(s)) return "trans7";
        return s;
    }
}
