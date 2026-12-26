package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Prayer times provider prioritizing official Kemenag RI schedules for Indonesia:
 * 1. Kemenag RI Bimas Islam (via MyQuran API v2 by city ID)
 * 2. AlAdhan official Kemenag RI method=20 (by GPS lat/lon)
 * 3. Fallback to built-in Prayer Times add-on ContentProvider
 *    (content://com.majnioui.tv.prayer.provider/today).
 */
final class PrayerHome {
    private static final String TAG = "TvHomePrayerKemenag";
    private static final String PREFS = "kemenag_prayer_cache_v1";
    static final Uri CONTENT_URI = Uri.parse("content://com.majnioui.tv.prayer.provider/today");
    private static final String[] LABELS_ID = {"Subuh", "Syuruq", "Dzuhur", "Ashar", "Maghrib", "Isya"};
    private static final String[] LABELS_AR = {"الفجر", "الشروق", "الظهر", "العصر", "المغرب", "العشاء"};
    private static final int[] FIVE_PRAYERS = {0, 2, 3, 4, 5};

    /** Authentic short Qur'anic verses for Slide 2 of the Home Prayer widget: {arabic, idTranslation, surahRef}. */
    static final String[][] AYAH_SLIDES = {
            {"فَإِنَّ مَعَ الْعُسْرِ يُسْرًا ، إِنَّ مَعَ الْعُسْرِ يُسْرًا",
             "\"Maka sesungguhnya beserta kesulitan ada kemudahan.\"",
             "QS. AL-INSYIRAH: 5–6"},
            {"لَا يُكَلِّفُ اللَّهُ نَفْسًا إِلَّا وُسْعَهَا",
             "\"Allah tidak membebani seseorang melainkan sesuai kesanggupannya.\"",
             "QS. AL-BAQARAH: 286"},
            {"أَلَا بِذِكْرِ اللَّهِ تَطْمَئِنُّ الْقُلُوبُ",
             "\"Ingatlah, hanya dengan mengingat Allah hati menjadi tenteram.\"",
             "QS. AR-RA'D: 28"},
            {"لَئِنْ شَكَرْتُمْ لَأَزِيدَنَّكُمْ",
             "\"Sesungguhnya jika kamu bersyukur, niscaya Aku akan menambah (nikmat) kepadamu.\"",
             "QS. IBRAHIM: 7"},
            {"فَاذْكُرُونِي أَذْكُرْكُمْ وَاشْكُرُوا لِي وَلَا تَكْفُرُونِ",
             "\"Maka ingatlah kepada-Ku, Aku pun akan ingat kepadamu. Bersyukurlah kepada-Ku.\"",
             "QS. AL-BAQARAH: 152"},
            {"حَسْبُنَا اللَّهُ وَنِعْمَ الْوَكِيلُ",
             "\"Cukuplah Allah menjadi penolong kami dan Dia sebaik-baik pelindung.\"",
             "QS. ALI 'IMRAN: 173"},
            {"وَمَنْ يَتَوَكَّلْ عَلَى اللَّهِ فَهُوَ حَسْبُهُ",
             "\"Barangsiapa bertawakal kepada Allah, niscaya Allah akan mencukupkan (keperluannya).\"",
             "QS. AT-TALAQ: 3"},
            {"ادْعُونِي أَسْتَجِبْ لَكُمْ",
             "\"Berdoalah kepada-Ku, niscaya akan Aku perkenankan bagimu.\"",
             "QS. GHAFIR: 60"},
            {"إِنَّ اللَّهَ مَعَ الصَّابِرِينَ",
             "\"Sesungguhnya Allah beserta orang-orang yang sabar.\"",
             "QS. AL-BAQARAH: 153"},
            {"وَلَا تَيْأَسُوا مِنْ رَوْحِ اللَّهِ",
             "\"Dan janganlah kamu berputus asa dari rahmat Allah.\"",
             "QS. YUSUF: 87"},
            {"وَبَشِّرِ الصَّابِرِينَ",
             "\"Dan sampaikanlah kabar gembira kepada orang-orang yang sabar.\"",
             "QS. AL-BAQARAH: 155"},
            {"إِنَّ الصَّلَاةَ تَنْهَىٰ عَنِ الْفَحْشَاءِ وَالْمُنْكَرِ",
             "\"Sesungguhnya sholat itu mencegah dari perbuatan keji dan mungkar.\"",
             "QS. AL-ANKABUT: 45"},
            {"وَاسْتَعِينُوا بِالصَّبْرِ وَالصَّلَاةِ",
             "\"Dan mohonlah pertolongan (kepada Allah) dengan sabar dan sholat.\"",
             "QS. AL-BAQARAH: 45"},
            {"وَقُلْ رَبِّ زِدْنِي عِلْمًا",
             "\"Dan katakanlah: Ya Tuhanku, tambahkanlah kepadaku ilmu pengetahuan.\"",
             "QS. TAHA: 114"},
            {"رَبَّنَا آتِنَا فِي الدُّنْيَا حَسَنَةً وَفِي الْآخِرَةِ حَسَنَةً",
             "\"Ya Tuhan kami, berilah kami kebaikan di dunia dan kebaikan di akhirat.\"",
             "QS. AL-BAQARAH: 201"},
            {"وَهُوَ مَعَكُمْ أَيْنَ مَا كُنْتُمْ",
             "\"Dan Dia bersama kamu di mana saja kamu berada.\"",
             "QS. AL-HADID: 4"},
            {"إِنَّ رَحْمَتَ اللَّهِ قَرِيبٌ مِنَ الْمُحْسِنِينَ",
             "\"Sesungguhnya rahmat Allah sangat dekat kepada orang yang berbuat kebaikan.\"",
             "QS. AL-A'RAF: 56"},
            {"فَإِذَا فَرَغْتَ فَانْصَبْ ، وَإِلَىٰ رَبِّكَ فَارْغَبْ",
             "\"Apabila engkau telah selesai (dari suatu urusan), tetaplah bekerja keras dan hanya kepada Tuhanmulah engkau berharap.\"",
             "QS. AL-INSYIRAH: 7–8"},
            {"وَمَا تَوْفِيقِي إِلَّا بِاللَّهِ ۚ عَلَيْهِ تَوَكَّلْتُ",
             "\"Tidak ada taufik bagiku melainkan dengan (pertolongan) Allah. Kepada-Nya aku bertawakal.\"",
             "QS. HUD: 88"},
            {"وَلَسَوْفَ يُعْطِيكَ رَبُّكَ فَتَرْضَىٰ",
             "\"Dan sungguh, kelak Tuhanmu pasti memberikan karunia-Nya kepadamu, sehingga engkau menjadi puas.\"",
             "QS. AD-DUHA: 5"}
    };
    private static final int DEFAULT_ACCENT = 0xFF2BB673;

    private static final String[] HIJRI_MONTHS_ID = {
            "", "Muharram", "Safar", "Rabiul Awal", "Rabiul Akhir",
            "Jumadil Awal", "Jumadil Akhir", "Rajab", "Sya'ban",
            "Ramadhan", "Syawal", "Zulkaidah", "Zulhijjah"
    };

    static final class Data {
        final String place;
        final String date;
        final String hijri;
        final String[] times;
        final int[] minutes;
        final int accent;
        final String exactImsak;

        Data(String place, String date, String hijri, String[] times, int[] minutes, int accent) {
            this(place, date, hijri, times, minutes, accent, "");
        }

        Data(String place, String date, String hijri, String[] times, int[] minutes, int accent, String exactImsak) {
            this.place = place;
            this.date = date;
            this.hijri = hijri;
            this.times = times;
            this.minutes = minutes;
            this.accent = accent;
            this.exactImsak = exactImsak == null ? "" : exactImsak;
        }
    }

    private final Context appContext;
    private final Handler mainHandler;
    private final Runnable onChange;
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tvhome-prayer");
        t.setDaemon(true);
        return t;
    });
    private final ContentObserver observer;
    private volatile Data cached;
    private volatile String lastSyncedAddonSig = "";
    private boolean observing;

    // Live expanding pool of Qur'anic verses (Kemenag RI via equran.id API v2 across all 114 Surahs),
    // pre-seeded with the 20 offline curated verses so it works instantly even without internet.
    private static final CopyOnWriteArrayList<String[]> AYAH_POOL = new CopyOnWriteArrayList<>(Arrays.asList(AYAH_SLIDES));
    private static volatile long lastAyahFetchMs = 0L;
    private static volatile boolean ayahFetching = false;
    private static final Random AYAH_RNG = new Random();

    private static final String KEY_SLIDE_SCHEDULE_SEC = "widget_slide_schedule_sec";
    private static final String KEY_SLIDE_AYAH_SEC = "widget_slide_ayah_sec";
    static final int DEFAULT_SLIDE_SCHEDULE_SEC = 15;
    static final int DEFAULT_SLIDE_AYAH_SEC = 10;

    static int getSlideScheduleSec(Context ctx) {
        if (ctx == null) return DEFAULT_SLIDE_SCHEDULE_SEC;
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(KEY_SLIDE_SCHEDULE_SEC, DEFAULT_SLIDE_SCHEDULE_SEC);
    }

    static int getSlideAyahSec(Context ctx) {
        if (ctx == null) return DEFAULT_SLIDE_AYAH_SEC;
        int v = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(KEY_SLIDE_AYAH_SEC, DEFAULT_SLIDE_AYAH_SEC);
        return Math.max(3, v);
    }

    static void setSlideDurations(Context ctx, int scheduleSec, int ayahSec) {
        if (ctx == null) return;
        ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt(KEY_SLIDE_SCHEDULE_SEC, Math.max(0, scheduleSec))
                .putInt(KEY_SLIDE_AYAH_SEC, Math.max(3, ayahSec))
                .apply();
    }

    static String slideSummaryLabel(Context ctx) {
        int s1 = getSlideScheduleSec(ctx);
        int s2 = getSlideAyahSec(ctx);
        if (s1 <= 0) return "Slide: Manual";
        return "Slide: " + s1 + "d / " + s2 + "d";
    }

    static int ayahCount() {
        return AYAH_POOL.size();
    }

    static String[] ayahAt(int idx) {
        int n = AYAH_POOL.size();
        if (n <= 0) return AYAH_SLIDES[0];
        return AYAH_POOL.get(((idx % n) + n) % n);
    }

    void fetchMoreAyahsIfNeeded(boolean force) {
        if (io.isShutdown() || ayahFetching) return;
        long now = System.currentTimeMillis();
        if (!force && lastAyahFetchMs > 0 && (now - lastAyahFetchMs) < 3_600_000L && AYAH_POOL.size() > AYAH_SLIDES.length + 10) {
            return;
        }
        ayahFetching = true;
        io.execute(() -> {
            try {
                // Pick 3 fresh random Surahs from all 114 Surahs of the Al-Qur'an (Kemenag RI translation)
                List<String[]> fresh = new ArrayList<>();
                for (int attempt = 0; attempt < 3; attempt++) {
                    int surahNum = 1 + AYAH_RNG.nextInt(114);
                    String body = httpGet("https://equran.id/api/v2/surat/" + surahNum);
                    if (body == null) continue;
                    JSONObject root = new JSONObject(body);
                    JSONObject data = root.optJSONObject("data");
                    if (data == null) continue;
                    String surahName = data.optString("namaLatin", "").trim();
                    JSONArray ayat = data.optJSONArray("ayat");
                    if (surahName.isEmpty() || ayat == null) continue;
                    String refPrefix = "QS. " + surahName.toUpperCase(Locale.ROOT) + ": ";
                    for (int i = 0; i < ayat.length(); i++) {
                        JSONObject a = ayat.optJSONObject(i);
                        if (a == null) continue;
                        String ar = a.optString("teksArab", "").trim();
                        String id = a.optString("teksIndonesia", "").trim();
                        int no = a.optInt("nomorAyat", 0);
                        // Keep concise, impactful verses that render crisply in 1-2 lines on TV
                        if (no <= 0 || ar.length() < 16 || ar.length() > 130 || id.length() < 18 || id.length() > 148) {
                            continue;
                        }
                        fresh.add(new String[]{ar, "\"" + id + "\"", refPrefix + no});
                    }
                }
                if (!fresh.isEmpty()) {
                    Collections.shuffle(fresh, AYAH_RNG);
                    // Build a lively pool: mix up to 60 fresh online verses + curated verses, shuffled
                    List<String[]> merged = new ArrayList<>(fresh.subList(0, Math.min(60, fresh.size())));
                    Collections.addAll(merged, AYAH_SLIDES);
                    Collections.shuffle(merged, AYAH_RNG);
                    AYAH_POOL.clear();
                    AYAH_POOL.addAll(merged);
                    lastAyahFetchMs = System.currentTimeMillis();
                    Log.i(TAG, "Loaded " + fresh.size() + " live Kemenag Qur'an verses (pool=" + AYAH_POOL.size() + ")");
                }
            } catch (Throwable t) {
                Log.w(TAG, "Online Qur'an verse fetch skipped: " + t.getMessage());
            } finally {
                ayahFetching = false;
            }
        });
    }

    PrayerHome(Context ctx, Handler handler, Runnable onChange) {
        this.appContext = ctx.getApplicationContext();
        this.mainHandler = handler;
        this.onChange = onChange;
        this.observer = new ContentObserver(handler) {
            @Override
            public void onChange(boolean selfChange) {
                read();
            }
        };
    }

    Data data() {
        return cached;
    }

    void start() {
        if (!observing) {
            try {
                appContext.getContentResolver().registerContentObserver(CONTENT_URI, true, observer);
                observing = true;
            } catch (Exception ignored) {
            }
        }
        read();
    }

    void stop() {
        if (observing) {
            try {
                appContext.getContentResolver().unregisterContentObserver(observer);
            } catch (Exception ignored) {
            }
            observing = false;
        }
    }

    void shutdown() {
        stop();
        io.shutdownNow();
    }

    void read() {
        if (io.isShutdown()) return;
        io.execute(() -> {
            // 1. Read local Prayer Times add-on (provides hijri, accent, and instant offline fallback)
            Data addon = readAddonProvider();
            String hijri = addon != null ? addon.hijri : "";
            int accent = addon != null && addon.accent != 0 ? addon.accent : DEFAULT_ACCENT;

            // 2. Try official Kemenag RI Bimas Islam (MyQuran v2) -> fallback AlAdhan Kemenag method=20
            DeviceLocation.Info loc = DeviceLocation.get(appContext);
            Data kemenag = fetchKemenagSchedule(loc, hijri, accent);
            if (kemenag == null) {
                kemenag = fetchAlAdhanKemenag(loc, hijri, accent);
            }

            if (kemenag != null) {
                syncKemenagToAddon(kemenag);
            }
            cached = kemenag != null ? kemenag : addon;
            mainHandler.post(onChange);
            fetchMoreAyahsIfNeeded(false);
        });
    }

    private void syncKemenagToAddon(Data d) {
        if (d == null || d.times == null || d.times.length < 6 || d.minutes == null || d.minutes.length < 6) return;
        String sig = d.date + "|" + d.place + "|" + d.times[0] + "|" + d.times[2] + "|" + d.times[3]
                + "|" + d.times[4] + "|" + d.times[5] + "|" + d.exactImsak;
        if (sig.equals(lastSyncedAddonSig)) return;
        lastSyncedAddonSig = sig;
        try {
            android.content.Intent i = new android.content.Intent("com.majnioui.tv.prayer.ACTION_SYNC_TIMES");
            i.setPackage("com.majnioui.tv.prayer");
            i.putExtra("date", d.date);
            i.putExtra("place", d.place);
            i.putExtra("times", d.times);
            i.putExtra("minutes", d.minutes);
            if (d.exactImsak != null && !d.exactImsak.isEmpty()) {
                i.putExtra("imsak", d.exactImsak);
                i.putExtra("imsak_min", parseMinutes(d.exactImsak));
            }
            if (d.hijri != null && !d.hijri.isEmpty()) {
                i.putExtra("hijri", d.hijri);
            }
            appContext.sendBroadcast(i);
            Log.i(TAG, "Broadcasted Kemenag sync to prayer-times add-on: Asr=" + d.times[3] + ", Maghrib=" + d.times[4]);
        } catch (Throwable ignored) {
        }
    }

    private Data readAddonProvider() {
        try (Cursor c = appContext.getContentResolver().query(CONTENT_URI, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String place = getStr(c, "place", "");
                String date = getStr(c, "date", "");
                String hijri = getStr(c, "hijri", "");
                String[] times = {
                        getStr(c, "fajr", ""),
                        getStr(c, "sunrise", ""),
                        getStr(c, "dhuhr", ""),
                        getStr(c, "asr", ""),
                        getStr(c, "maghrib", ""),
                        getStr(c, "isha", "")
                };
                int[] minutes = {
                        getInt(c, "min_fajr", -1),
                        getInt(c, "min_sunrise", -1),
                        getInt(c, "min_dhuhr", -1),
                        getInt(c, "min_asr", -1),
                        getInt(c, "min_maghrib", -1),
                        getInt(c, "min_isha", -1)
                };
                int accent = getInt(c, "accent", DEFAULT_ACCENT);
                if (!times[0].isEmpty()) {
                    return new Data(place, date, hijri, times, minutes, accent, "");
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private Data fetchKemenagSchedule(DeviceLocation.Info loc, String hijri, int accent) {
        try {
            String todayIso = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date());
            String city = (loc != null && loc.city != null && !loc.city.isEmpty())
                    ? loc.city.trim() : DeviceLocation.DEFAULT_CITY;
            String cityNorm = city.toLowerCase(Locale.ROOT);
            SharedPreferences sp = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);

            // Check today's disk cache first
            String cacheKey = cityNorm + "|" + todayIso;
            String cachedJson = sp.getString("jadwal_" + cacheKey, null);
            if (cachedJson != null) {
                Data parsed = parseMyQuranJadwal(cachedJson, city, todayIso, hijri, accent);
                if (parsed != null) return parsed;
            }

            // Resolve Kemenag city ID (cached persistently per city)
            String cityId = sp.getString("city_id_" + cityNorm, "");
            if (cityId.isEmpty()) {
                cityId = lookupKemenagCityId(city);
                if (cityId != null && !cityId.isEmpty()) {
                    sp.edit().putString("city_id_" + cityNorm, cityId).apply();
                }
            }
            if (cityId == null || cityId.isEmpty()) return null;

            String url = "https://api.myquran.com/v2/sholat/jadwal/" + cityId + "/" + todayIso;
            String body = httpGet(url);
            if (body == null) return null;
            Data parsed = parseMyQuranJadwal(body, city, todayIso, hijri, accent);
            if (parsed != null) {
                sp.edit().putString("jadwal_" + cacheKey, body).apply();
                Log.i(TAG, "Loaded Kemenag RI schedule for " + city + " (" + cityId + "): Subuh="
                        + parsed.times[0] + " Dzuhur=" + parsed.times[2] + " Maghrib=" + parsed.times[4]);
            }
            return parsed;
        } catch (Throwable t) {
            Log.w(TAG, "Kemenag schedule fetch error: " + t.getMessage());
            return null;
        }
    }

    private static String lookupKemenagCityId(String city) {
        try {
            String cleaned = city.replaceAll("(?i)^(kota|kab\\.?|kabupaten)\\s+", "").trim();
            if (cleaned.isEmpty()) cleaned = city.trim();
            String url = "https://api.myquran.com/v2/sholat/kota/cari/" + URLEncoder.encode(cleaned, "UTF-8");
            String body = httpGet(url);
            if (body == null) return null;
            JSONObject root = new JSONObject(body);
            if (!root.optBoolean("status", false)) return null;
            JSONArray data = root.optJSONArray("data");
            if (data == null || data.length() == 0) return null;
            String wantKota = ("kota " + cleaned).toLowerCase(Locale.ROOT);
            String bestId = data.getJSONObject(0).optString("id", "");
            for (int i = 0; i < data.length(); i++) {
                JSONObject it = data.optJSONObject(i);
                if (it == null) continue;
                String lok = it.optString("lokasi", "").toLowerCase(Locale.ROOT).trim();
                if (lok.equals(wantKota) || lok.equals(cleaned.toLowerCase(Locale.ROOT))) {
                    return it.optString("id", bestId);
                }
            }
            return bestId;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Data parseMyQuranJadwal(String jsonStr, String fallbackCity, String todayIso,
                                           String hijri, int accent) {
        try {
            JSONObject root = new JSONObject(jsonStr);
            if (!root.optBoolean("status", false)) return null;
            JSONObject data = root.optJSONObject("data");
            JSONObject j = data != null ? data.optJSONObject("jadwal") : null;
            if (j == null) return null;

            String imsak = cleanTime(j.optString("imsak", ""));
            String subuh = cleanTime(j.optString("subuh", ""));
            String terbit = cleanTime(j.optString("terbit", ""));
            String dzuhur = cleanTime(j.optString("dzuhur", ""));
            String ashar = cleanTime(j.optString("ashar", ""));
            String maghrib = cleanTime(j.optString("maghrib", ""));
            String isya = cleanTime(j.optString("isya", ""));
            if (subuh.isEmpty() || dzuhur.isEmpty() || maghrib.isEmpty()) return null;

            String[] times = {subuh, terbit, dzuhur, ashar, maghrib, isya};
            int[] mins = {
                    parseMinutes(subuh), parseMinutes(terbit), parseMinutes(dzuhur),
                    parseMinutes(ashar), parseMinutes(maghrib), parseMinutes(isya)
            };
            if (mins[0] < 0) return null;
            String place = fallbackCity + " · Kemenag";
            return new Data(place, todayIso, hijri, times, mins, accent, imsak);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private Data fetchAlAdhanKemenag(DeviceLocation.Info loc, String hijri, int accent) {
        try {
            double lat = loc != null ? loc.lat : DeviceLocation.DEFAULT_LAT;
            double lon = loc != null ? loc.lon : DeviceLocation.DEFAULT_LON;
            String city = loc != null ? loc.city : DeviceLocation.DEFAULT_CITY;
            String todayDmy = new SimpleDateFormat("dd-MM-yyyy", Locale.ROOT).format(new Date());
            String todayIso = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date());

            String url = String.format(Locale.US,
                    "https://api.aladhan.com/v1/timings/%s?latitude=%.5f&longitude=%.5f&method=20",
                    todayDmy, lat, lon);
            String body = httpGet(url);
            if (body == null) return null;
            JSONObject root = new JSONObject(body);
            JSONObject data = root.optJSONObject("data");
            JSONObject t = data != null ? data.optJSONObject("timings") : null;
            if (t == null) return null;

            String imsak = cleanTime(t.optString("Imsak", ""));
            String subuh = cleanTime(t.optString("Fajr", ""));
            String terbit = cleanTime(t.optString("Sunrise", ""));
            String dzuhur = cleanTime(t.optString("Dhuhr", ""));
            String ashar = cleanTime(t.optString("Asr", ""));
            String maghrib = cleanTime(t.optString("Maghrib", ""));
            String isya = cleanTime(t.optString("Isha", ""));
            if (subuh.isEmpty() || dzuhur.isEmpty()) return null;

            String[] times = {subuh, terbit, dzuhur, ashar, maghrib, isya};
            int[] mins = {
                    parseMinutes(subuh), parseMinutes(terbit), parseMinutes(dzuhur),
                    parseMinutes(ashar), parseMinutes(maghrib), parseMinutes(isya)
            };
            if (mins[0] < 0) return null;
            return new Data(city + " · Kemenag", todayIso, hijri, times, mins, accent, imsak);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String cleanTime(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        int sp = s.indexOf(' ');
        if (sp > 0) s = s.substring(0, sp);
        return s.length() >= 5 ? s.substring(0, 5) : s;
    }

    private static int parseMinutes(String hhmm) {
        if (hhmm == null || hhmm.length() < 4) return -1;
        String[] p = hhmm.split(":");
        if (p.length < 2) return -1;
        try {
            return Integer.parseInt(p[0].trim()) * 60 + Integer.parseInt(p[1].trim());
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static String httpGet(String urlStr) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(7000);
            conn.setRequestProperty("User-Agent", "CleanYourTV/3.0");
            if (conn.getResponseCode() != 200) return null;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                char[] buf = new char[4096];
                int n;
                while ((n = br.read(buf)) >= 0) sb.append(buf, 0, n);
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    static final int IMSAK_INDEX = -2;

    static String imsakTime(Data d) {
        if (d == null) return "";
        if (d.exactImsak != null && !d.exactImsak.isEmpty()) return d.exactImsak;
        if (d.minutes == null || d.minutes.length == 0 || d.minutes[0] < 10) return "";
        int im = d.minutes[0] - 10;
        return String.format(java.util.Locale.ROOT, "%02d:%02d", im / 60, im % 60);
    }

    static int imsakMinute(Data d) {
        if (d == null) return -1;
        if (d.exactImsak != null && !d.exactImsak.isEmpty()) {
            int parsed = parseMinutes(d.exactImsak);
            if (parsed >= 0) return parsed;
        }
        return (d.minutes != null && d.minutes.length > 0 && d.minutes[0] >= 10) ? d.minutes[0] - 10 : -1;
    }

    static int nextPrayerIndex(Data d, int nowMinute) {
        int im = imsakMinute(d);
        if (im >= 0 && im > nowMinute) return IMSAK_INDEX;
        for (int idx : FIVE_PRAYERS) {
            if (d.minutes[idx] > nowMinute) return idx;
        }
        return -1;
    }

    static String label(int idx) {
        if (idx == IMSAK_INDEX) return "Imsak";
        return idx >= 0 && idx < LABELS_ID.length ? LABELS_ID[idx] : "";
    }

    static String arabicLabel(int idx) {
        if (idx == IMSAK_INDEX) return "الإمساك";
        return idx >= 0 && idx < LABELS_AR.length ? LABELS_AR[idx] : "";
    }

    static CharSequence headlineWithArabic(Data d, int nowMinute, boolean darkInk, int accentColor) {
        int nextIdx = nextPrayerIndex(d, nowMinute);
        int targetIdx = nextIdx == IMSAK_INDEX ? IMSAK_INDEX : (nextIdx >= 0 ? nextIdx : 0);
        String name = label(targetIdx);
        String time = targetIdx == IMSAK_INDEX ? imsakTime(d) : d.times[targetIdx];
        String arabic = arabicLabel(targetIdx);

        SpannableStringBuilder sb = new SpannableStringBuilder();
        sb.append(name).append("  ").append(time);
        if (!arabic.isEmpty()) {
            sb.append("   ");
            int start = sb.length();
            sb.append(arabic);
            int arColor = darkInk ? 0xCC035431 : (accentColor != 0 ? accentColor : 0xFF86EFAC);
            sb.setSpan(new ForegroundColorSpan(arColor), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            sb.setSpan(new RelativeSizeSpan(0.86f), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return sb;
    }

    static String countdownText(Data d, int nowMinute) {
        int nextIdx = nextPrayerIndex(d, nowMinute);
        if (nextIdx == IMSAK_INDEX) {
            int left = imsakMinute(d) - nowMinute;
            if (left >= 60) {
                int h = left / 60;
                int m = left % 60;
                return m == 0 ? "dalam " + h + " jam" : "dalam " + h + "j " + m + "m";
            }
            return "dalam " + left + " menit";
        }
        if (nextIdx >= 0) {
            int left = d.minutes[nextIdx] - nowMinute;
            if (left >= 60) {
                int h = left / 60;
                int m = left % 60;
                return m == 0 ? "dalam " + h + " jam" : "dalam " + h + "j " + m + "m";
            }
            return "dalam " + left + " menit";
        }
        String im = imsakTime(d);
        return im.isEmpty() ? "Subuh besok · " + d.times[0] : "Imsak besok · " + im + " · Subuh " + d.times[0];
    }

    static String headlineText(Data d, int nowMinute) {
        int nextIdx = nextPrayerIndex(d, nowMinute);
        if (nextIdx == IMSAK_INDEX) {
            return "Imsak  " + imsakTime(d);
        }
        if (nextIdx >= 0) {
            return label(nextIdx) + "  " + d.times[nextIdx];
        }
        return "Subuh  " + d.times[0];
    }

    static CharSequence formatRow(Data d, int[] indices, int highlightIdx) {
        return formatRow(d, indices, highlightIdx, false, d.accent != 0 ? d.accent : DEFAULT_ACCENT);
    }

    static CharSequence formatRow(Data d, int[] indices, int highlightIdx, boolean darkInk) {
        return formatRow(d, indices, highlightIdx, darkInk,
                darkInk ? 0xFF035431 : (d.accent != 0 ? d.accent : DEFAULT_ACCENT));
    }

    static CharSequence formatRow(Data d, int[] indices, int highlightIdx, boolean darkInk, int accentColor) {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        int dim = darkInk ? 0xD90B0F17 : 0xE6FFFFFF;
        int sep = darkInk ? 0x660B0F17 : 0x73FFFFFF;
        int bright = accentColor != 0 ? accentColor : (darkInk ? 0xFF035431 : DEFAULT_ACCENT);
        for (int i = 0; i < indices.length; i++) {
            int idx = indices[i];
            if (i > 0) {
                int sepStart = sb.length();
                sb.append("  ·  ");
                sb.setSpan(new ForegroundColorSpan(sep), sepStart, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            int start = sb.length();
            String tm = (idx == IMSAK_INDEX) ? imsakTime(d) : d.times[idx];
            sb.append(label(idx)).append(' ').append(tm);
            int color = (idx == highlightIdx) ? bright : dim;
            sb.setSpan(new ForegroundColorSpan(color), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return sb;
    }

    static String hijriToday(Data d) {
        if (d != null && d.hijri != null && !d.hijri.isEmpty()) {
            return d.hijri;
        }
        try {
            java.time.chrono.HijrahDate h = java.time.chrono.HijrahDate.now();
            int day = h.get(java.time.temporal.ChronoField.DAY_OF_MONTH);
            int month = h.get(java.time.temporal.ChronoField.MONTH_OF_YEAR);
            int year = h.get(java.time.temporal.ChronoField.YEAR_OF_ERA);
            String m = (month >= 1 && month <= 12) ? HIJRI_MONTHS_ID[month] : String.valueOf(month);
            return day + " " + m + " " + year + " H";
        } catch (Exception e) {
            return "";
        }
    }

    static int currentMinute() {
        Calendar c = Calendar.getInstance();
        return c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE);
    }

    private static String getStr(Cursor c, String col, String def) {
        int idx = c.getColumnIndex(col);
        if (idx < 0 || c.isNull(idx)) return def;
        return c.getString(idx);
    }

    private static int getInt(Cursor c, String col, int def) {
        int idx = c.getColumnIndex(col);
        if (idx < 0 || c.isNull(idx)) return def;
        return c.getInt(idx);
    }
}
