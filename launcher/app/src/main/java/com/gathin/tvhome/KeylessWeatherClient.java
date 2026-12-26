package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * 100% keyless official weather providers (no API key required):
 * 1. BMKG Official Indonesia API (api.bmkg.go.id) for Indonesian cities
 * 2. MET Norway / Yr.no (api.met.no) for accurate global & Indonesian hourly/5-day forecasts
 */
final class KeylessWeatherClient {
    private static final String PREFS = "tvhome_weather_src_v1";
    private static final String KEY_SOURCE = "weather_source"; // auto | bmkg | metno | openmeteo | accuweather
    private static final String KEY_CUR_CACHE = "cur_cache_v1";
    private static final String KEY_CUR_TS = "cur_ts_v1";
    private static final String KEY_AQI_CACHE = "aqi_cache_v1";
    private static final String KEY_AQI_TS = "aqi_ts_v1";
    private static final long CUR_TTL_MS = 20 * 60_000L;
    private static final long AQI_TTL_MS = 30 * 60_000L;
    private static final String UA = "CleanYourTV/3.1 (https://github.com/ihsnazdl/cleanyourtv)";

    static final String SRC_AUTO = "auto";
    static final String SRC_BMKG = "bmkg";
    static final String SRC_METNO = "metno";
    static final String SRC_OPENMETEO = "openmeteo";
    static final String SRC_ACCUWEATHER = "accuweather";

    private static final Map<String, String> BMKG_ADM4 = new HashMap<>();
    static {
        BMKG_ADM4.put("pematangsiantar", "12.72.01.1001");
        BMKG_ADM4.put("siantar", "12.72.01.1001");
        BMKG_ADM4.put("medan", "12.71.01.1001");
        BMKG_ADM4.put("binjai", "12.75.01.1001");
        BMKG_ADM4.put("tebing tinggi", "12.76.01.1001");
        BMKG_ADM4.put("sibolga", "12.73.01.1001");
        BMKG_ADM4.put("padangsidimpuan", "12.77.01.1001");
        BMKG_ADM4.put("simalungun", "12.08.01.1001");
        BMKG_ADM4.put("deli serdang", "12.07.01.2001");
        BMKG_ADM4.put("karo", "12.06.01.1001");
        BMKG_ADM4.put("jakarta", "31.71.01.1001");
        BMKG_ADM4.put("bandung", "32.73.01.1001");
        BMKG_ADM4.put("bogor", "32.71.01.1001");
        BMKG_ADM4.put("depok", "32.76.01.1001");
        BMKG_ADM4.put("bekasi", "32.75.01.1001");
        BMKG_ADM4.put("tangerang", "36.71.01.1001");
        BMKG_ADM4.put("serang", "36.73.01.1001");
        BMKG_ADM4.put("semarang", "33.74.01.1001");
        BMKG_ADM4.put("surakarta", "33.72.01.1001");
        BMKG_ADM4.put("solo", "33.72.01.1001");
        BMKG_ADM4.put("yogyakarta", "34.71.01.1001");
        BMKG_ADM4.put("jogja", "34.71.01.1001");
        BMKG_ADM4.put("surabaya", "35.78.01.1001");
        BMKG_ADM4.put("malang", "35.73.01.1001");
        BMKG_ADM4.put("denpasar", "51.71.01.1001");
        BMKG_ADM4.put("bali", "51.71.01.1001");
        BMKG_ADM4.put("banda aceh", "11.71.01.1001");
        BMKG_ADM4.put("aceh", "11.71.01.1001");
        BMKG_ADM4.put("padang", "13.71.01.1001");
        BMKG_ADM4.put("pekanbaru", "14.71.01.1001");
        BMKG_ADM4.put("batam", "21.71.01.1001");
        BMKG_ADM4.put("jambi", "15.71.01.1001");
        BMKG_ADM4.put("palembang", "16.71.01.1001");
        BMKG_ADM4.put("bengkulu", "17.71.01.1001");
        BMKG_ADM4.put("bandar lampung", "18.71.01.1001");
        BMKG_ADM4.put("lampung", "18.71.01.1001");
        BMKG_ADM4.put("pontianak", "61.71.01.1001");
        BMKG_ADM4.put("banjarmasin", "63.71.01.1001");
        BMKG_ADM4.put("balikpapan", "64.71.01.1001");
        BMKG_ADM4.put("samarinda", "64.72.01.1001");
        BMKG_ADM4.put("makassar", "73.71.01.1001");
        BMKG_ADM4.put("manado", "71.71.01.1001");
        BMKG_ADM4.put("palu", "72.71.01.1001");
        BMKG_ADM4.put("kendari", "74.71.01.1001");
        BMKG_ADM4.put("mataram", "52.71.01.1001");
        BMKG_ADM4.put("kupang", "53.71.01.1001");
        BMKG_ADM4.put("ambon", "81.71.01.1001");
        BMKG_ADM4.put("jayapura", "91.71.01.1001");
    }

    static final class Snapshot {
        String sourceName = "";
        String place = "";
        String condText = "";
        int tempC;
        int feelsLikeC;
        int humidity;
        int windKmh;
        int wmoCode;
        boolean isDay = true;
        final List<Slot> hours = new ArrayList<>();
        final List<Day> days = new ArrayList<>();
    }

    static final class Slot {
        String time;
        int tempC;
        int rainPct;
        int wmoCode;
    }

    static final class Day {
        String dayName;
        String dateShort;
        int wmoCode;
        int minT;
        int maxT;
        int rainPct;
        String descText;
    }

    private static final String[] DAYS_ID = {
            "", "Minggu", "Senin", "Selasa", "Rabu", "Kamis", "Jumat", "Sabtu"
    };

    static String getSource(Context ctx) {
        String s = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_SOURCE, SRC_AUTO);
        return (s == null || s.isEmpty()) ? SRC_AUTO : s;
    }

    static void setSource(Context ctx, String src) {
        ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_SOURCE, src == null ? SRC_AUTO : src)
                .remove(KEY_CUR_TS)
                .apply();
    }

    static final class AqiData {
        final int usAqi;
        final double pm25;
        final double pm10;
        final double ozone;
        final double no2;

        AqiData(int usAqi, double pm25, double pm10, double ozone, double no2) {
            this.usAqi = usAqi;
            this.pm25 = pm25;
            this.pm10 = pm10;
            this.ozone = ozone;
            this.no2 = no2;
        }
    }

    static String aqiCategoryId(int aqi) {
        if (aqi <= 50) return "Baik";
        if (aqi <= 100) return "Sedang";
        if (aqi <= 150) return "Sensitif";
        if (aqi <= 200) return "Tidak Sehat";
        if (aqi <= 300) return "Sangat Buruk";
        return "Berbahaya";
    }

    static int aqiColor(int aqi) {
        if (aqi <= 50) return 0xFF4ADE80;
        if (aqi <= 100) return 0xFFFACC15;
        if (aqi <= 150) return 0xFFFB923C;
        if (aqi <= 200) return 0xFFF87171;
        if (aqi <= 300) return 0xFFC084FC;
        return 0xFFE11D48;
    }

    /** Keyless Open-Meteo Air Quality Index (US AQI, PM2.5, PM10, O3, NO2) with 30-min cache. */
    static AqiData fetchAqiCached(Context ctx, double lat, double lon) {
        SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String key = String.format(Locale.US, "%.2f,%.2f", lat, lon);
        long ts = sp.getLong(KEY_AQI_TS, 0L);
        String cachedRaw = sp.getString(KEY_AQI_CACHE, "");
        if (System.currentTimeMillis() - ts < AQI_TTL_MS && !cachedRaw.isEmpty()) {
            try {
                JSONObject o = new JSONObject(cachedRaw);
                if (key.equals(o.optString("k")) && o.optInt("aqi", -1) >= 0) {
                    return new AqiData(o.optInt("aqi", -1), o.optDouble("pm25", 0),
                            o.optDouble("pm10", 0), o.optDouble("o3", 0), o.optDouble("no2", 0));
                }
            } catch (Throwable ignored) {}
        }
        try {
            String url = String.format(Locale.US,
                    "https://air-quality-api.open-meteo.com/v1/air-quality?latitude=%.4f&longitude=%.4f"
                            + "&current=us_aqi,pm2_5,pm10,ozone,nitrogen_dioxide&timezone=auto",
                    lat, lon);
            String raw = httpGet(url);
            if (raw == null || raw.isEmpty()) return null;
            JSONObject cur = new JSONObject(raw).optJSONObject("current");
            if (cur == null || !cur.has("us_aqi")) return null;
            int aqi = cur.optInt("us_aqi", -1);
            if (aqi < 0) return null;
            AqiData out = new AqiData(
                    aqi,
                    cur.optDouble("pm2_5", 0),
                    cur.optDouble("pm10", 0),
                    cur.optDouble("ozone", 0),
                    cur.optDouble("nitrogen_dioxide", 0)
            );
            JSONObject save = new JSONObject();
            save.put("k", key);
            save.put("aqi", out.usAqi);
            save.put("pm25", out.pm25);
            save.put("pm10", out.pm10);
            save.put("o3", out.ozone);
            save.put("no2", out.no2);
            sp.edit().putString(KEY_AQI_CACHE, save.toString())
                    .putLong(KEY_AQI_TS, System.currentTimeMillis()).apply();
            return out;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static void clearCache(Context ctx) {
        ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .remove(KEY_CUR_TS)
                .remove(KEY_CUR_CACHE)
                .remove(KEY_AQI_TS)
                .remove(KEY_AQI_CACHE)
                .apply();
    }

    static String sourceLabel(String src) {
        if (SRC_BMKG.equals(src)) return "BMKG Resmi";
        if (SRC_METNO.equals(src)) return "MET Norway (Yr.no)";
        if (SRC_OPENMETEO.equals(src)) return "Open-Meteo";
        if (SRC_ACCUWEATHER.equals(src)) return "AccuWeather";
        return "Otomatis (BMKG + Yr.no)";
    }

    static String findBmkgAdm4(String city) {
        if (city == null || city.trim().isEmpty()) return "";
        String low = city.toLowerCase(Locale.ROOT)
                .replace("kota ", "").replace("kabupaten ", "").replace("kab. ", "").trim();
        if (BMKG_ADM4.containsKey(low)) return BMKG_ADM4.get(low);
        for (Map.Entry<String, String> e : BMKG_ADM4.entrySet()) {
            if (low.contains(e.getKey()) || e.getKey().contains(low)) return e.getValue();
        }
        return "";
    }

    /** Cached current weather for Home header (BMKG or MET Norway, zero API key). */
    static Snapshot fetchCurrentCached(Context ctx, double lat, double lon, String city) {
        SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String src = getSource(ctx);
        String key = src + "|" + (city == null ? "" : city.trim().toLowerCase(Locale.ROOT));
        long ts = sp.getLong(KEY_CUR_TS, 0L);
        String cachedRaw = sp.getString(KEY_CUR_CACHE, "");
        if (System.currentTimeMillis() - ts < CUR_TTL_MS && !cachedRaw.isEmpty()) {
            try {
                JSONObject o = new JSONObject(cachedRaw);
                if (key.equals(o.optString("k"))) {
                    Snapshot s = new Snapshot();
                    s.sourceName = o.optString("src", "");
                    s.place = o.optString("pl", city);
                    s.condText = o.optString("tx", "");
                    s.tempC = o.optInt("t", 0);
                    s.feelsLikeC = o.optInt("fl", s.tempC);
                    s.humidity = o.optInt("hu", -1);
                    s.windKmh = o.optInt("ws", -1);
                    s.wmoCode = o.optInt("wmo", 2);
                    s.isDay = o.optBoolean("day", true);
                    return s;
                }
            } catch (Throwable ignored) {}
        }

        Snapshot snap = null;
        if (SRC_BMKG.equals(src) || SRC_AUTO.equals(src)) {
            snap = fetchBmkg(city);
        }
        if (snap == null && (SRC_METNO.equals(src) || SRC_AUTO.equals(src) || SRC_BMKG.equals(src))) {
            snap = fetchMetNorway(lat, lon, city);
        }
        if (snap != null) {
            try {
                JSONObject o = new JSONObject();
                o.put("k", key);
                o.put("src", snap.sourceName);
                o.put("pl", snap.place);
                o.put("tx", snap.condText);
                o.put("t", snap.tempC);
                o.put("fl", snap.feelsLikeC);
                o.put("hu", snap.humidity);
                o.put("ws", snap.windKmh);
                o.put("wmo", snap.wmoCode);
                o.put("day", snap.isDay);
                sp.edit().putString(KEY_CUR_CACHE, o.toString())
                        .putLong(KEY_CUR_TS, System.currentTimeMillis()).apply();
            } catch (Throwable ignored) {}
        }
        return snap;
    }

    /** Official BMKG Indonesia API (https://api.bmkg.go.id/publik/prakiraan-cuaca?adm4=...). */
    static Snapshot fetchBmkg(String city) {
        String adm4 = findBmkgAdm4(city);
        if (adm4.isEmpty()) return null;
        try {
            String raw = httpGet("https://api.bmkg.go.id/publik/prakiraan-cuaca?adm4=" + adm4);
            if (raw == null || raw.isEmpty()) return null;
            JSONObject root = new JSONObject(raw);
            JSONObject lok = root.optJSONObject("lokasi");
            JSONArray dataArr = root.optJSONArray("data");
            if (dataArr == null || dataArr.length() == 0) return null;
            JSONArray cuacaDays = dataArr.getJSONObject(0).optJSONArray("cuaca");
            if (cuacaDays == null || cuacaDays.length() == 0) return null;

            Snapshot out = new Snapshot();
            out.sourceName = "BMKG Resmi";
            String kotkab = lok != null ? lok.optString("kotkab", "") : "";
            out.place = !kotkab.isEmpty()
                    ? kotkab.replace("Kota ", "").replace("Kab. ", "").trim()
                    : (city != null ? city : "Indonesia");

            long nowMs = System.currentTimeMillis();
            SimpleDateFormat utcFmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT);
            utcFmt.setTimeZone(TimeZone.getTimeZone("UTC"));
            SimpleDateFormat ymdFmt = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
            SimpleDateFormat outDateFmt = new SimpleDateFormat("dd MMM", new Locale("id", "ID"));

            JSONObject bestCur = null;
            long bestDiff = Long.MAX_VALUE;
            List<JSONObject> allSlots = new ArrayList<>();

            for (int d = 0; d < cuacaDays.length(); d++) {
                JSONArray daySlots = cuacaDays.optJSONArray(d);
                if (daySlots == null || daySlots.length() == 0) continue;
                int minT = 99, maxT = -99, maxRain = 0, midCode = 2;
                String midDesc = "Berawan";
                String dayYmd = "";
                for (int j = 0; j < daySlots.length(); j++) {
                    JSONObject s = daySlots.optJSONObject(j);
                    if (s == null) continue;
                    allSlots.add(s);
                    int t = (int) Math.round(s.optDouble("t", 26));
                    if (t < minT) minT = t;
                    if (t > maxT) maxT = t;
                    int code = mapBmkgCodeToWmo(s.optInt("weather", 3));
                    int rp = estimateRainPctFromWmo(code);
                    if (rp > maxRain) maxRain = rp;
                    if (j == daySlots.length() / 2) {
                        midCode = code;
                        midDesc = s.optString("weather_desc", "Berawan");
                    }
                    String ldt = s.optString("local_datetime", "");
                    if (dayYmd.isEmpty() && ldt.length() >= 10) dayYmd = ldt.substring(0, 10);
                    String udt = s.optString("utc_datetime", "");
                    try {
                        Date parsed = utcFmt.parse(udt);
                        if (parsed != null) {
                            long diff = Math.abs(parsed.getTime() - nowMs);
                            if (diff < bestDiff) {
                                bestDiff = diff;
                                bestCur = s;
                            }
                        }
                    } catch (Throwable ignored) {}
                }
                if (minT <= maxT) {
                    Day di = new Day();
                    di.minT = minT;
                    di.maxT = maxT;
                    di.wmoCode = midCode;
                    di.rainPct = maxRain;
                    di.descText = midDesc;
                    try {
                        Date p = ymdFmt.parse(dayYmd);
                        if (p != null) {
                            Calendar c = Calendar.getInstance();
                            c.setTime(p);
                            di.dayName = DAYS_ID[c.get(Calendar.DAY_OF_WEEK)];
                            di.dateShort = outDateFmt.format(p);
                        }
                    } catch (Throwable ignored) {
                        di.dayName = dayYmd;
                        di.dateShort = "";
                    }
                    out.days.add(di);
                }
            }

            if (bestCur == null && !allSlots.isEmpty()) bestCur = allSlots.get(0);
            if (bestCur == null) return null;

            out.tempC = (int) Math.round(bestCur.optDouble("t", 26));
            out.feelsLikeC = out.tempC + (bestCur.optInt("hu", 75) >= 85 ? 2 : 0);
            out.humidity = bestCur.optInt("hu", 75);
            out.windKmh = (int) Math.round(bestCur.optDouble("ws", 5.0));
            out.wmoCode = mapBmkgCodeToWmo(bestCur.optInt("weather", 3));
            out.condText = bestCur.optString("weather_desc", "Berawan");
            int hourNow = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
            out.isDay = hourNow >= 6 && hourNow < 18;

            // Upcoming 3-hourly BMKG slots
            for (JSONObject s : allSlots) {
                if (out.hours.size() >= 10) break;
                String udt = s.optString("utc_datetime", "");
                try {
                    Date parsed = utcFmt.parse(udt);
                    if (parsed != null && parsed.getTime() < nowMs - 2 * 3_600_000L) continue;
                } catch (Throwable ignored) {}
                Slot sl = new Slot();
                String ldt = s.optString("local_datetime", "");
                sl.time = ldt.length() >= 16 ? ldt.substring(11, 16) : "";
                sl.tempC = (int) Math.round(s.optDouble("t", out.tempC));
                sl.wmoCode = mapBmkgCodeToWmo(s.optInt("weather", 3));
                sl.rainPct = estimateRainPctFromWmo(sl.wmoCode);
                out.hours.add(sl);
            }
            return out;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** MET Norway / Yr.no Locationforecast 2.0 Compact API (global, 100% keyless). */
    static Snapshot fetchMetNorway(double lat, double lon, String city) {
        try {
            String url = String.format(Locale.US,
                    "https://api.met.no/weatherapi/locationforecast/2.0/compact?lat=%.4f&lon=%.4f", lat, lon);
            String raw = httpGet(url);
            if (raw == null || raw.isEmpty()) return null;
            JSONObject root = new JSONObject(raw);
            JSONObject props = root.optJSONObject("properties");
            JSONArray ts = props != null ? props.optJSONArray("timeseries") : null;
            if (ts == null || ts.length() == 0) return null;

            Snapshot out = new Snapshot();
            out.sourceName = "MET Norway (Yr.no)";
            out.place = (city != null && !city.trim().isEmpty()) ? city.trim() : "Lokasi TV";

            SimpleDateFormat isoUtc = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT);
            isoUtc.setTimeZone(TimeZone.getTimeZone("UTC"));
            SimpleDateFormat localHm = new SimpleDateFormat("HH:mm", Locale.ROOT);
            SimpleDateFormat localYmd = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
            SimpleDateFormat outDateFmt = new SimpleDateFormat("dd MMM", new Locale("id", "ID"));

            long nowMs = System.currentTimeMillis();
            JSONObject first = ts.getJSONObject(0);
            JSONObject fData = first.getJSONObject("data");
            JSONObject inst = fData.getJSONObject("instant").getJSONObject("details");
            out.tempC = (int) Math.round(inst.optDouble("air_temperature", 26));
            out.humidity = (int) Math.round(inst.optDouble("relative_humidity", 75));
            out.windKmh = (int) Math.round(inst.optDouble("wind_speed", 2.0) * 3.6);
            out.feelsLikeC = out.tempC + (out.humidity >= 85 ? 2 : 0);
            String sym0 = extractMetSymbol(fData);
            out.wmoCode = mapMetSymbolToWmo(sym0);
            out.condText = labelForWmo(out.wmoCode);
            int hourNow = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
            out.isDay = hourNow >= 6 && hourNow < 18;

            Map<String, int[]> dayAgg = new LinkedHashMap<>(); // [minT, maxT, maxRain, midCode]
            for (int i = 0; i < ts.length(); i++) {
                JSONObject item = ts.optJSONObject(i);
                if (item == null) continue;
                String tStr = item.optString("time", "");
                Date dt;
                try {
                    dt = isoUtc.parse(tStr);
                } catch (Throwable ignored) {
                    continue;
                }
                if (dt == null) continue;
                JSONObject data = item.optJSONObject("data");
                if (data == null) continue;
                JSONObject dInst = data.optJSONObject("instant") != null
                        ? data.optJSONObject("instant").optJSONObject("details") : null;
                if (dInst == null) continue;
                int temp = (int) Math.round(dInst.optDouble("air_temperature", out.tempC));
                String sym = extractMetSymbol(data);
                int wmo = mapMetSymbolToWmo(sym);
                double precipMm = extractMetPrecipMm(data);
                int rainPct = precipMm >= 2.0 ? 85 : (precipMm >= 0.4 ? 65 : (precipMm > 0.05 ? 40 : estimateRainPctFromWmo(wmo)));

                if (dt.getTime() >= nowMs - 3_600_000L && out.hours.size() < 10) {
                    Slot sl = new Slot();
                    sl.time = localHm.format(dt);
                    sl.tempC = temp;
                    sl.wmoCode = wmo;
                    sl.rainPct = rainPct;
                    out.hours.add(sl);
                }

                String ymd = localYmd.format(dt);
                int[] agg = dayAgg.get(ymd);
                if (agg == null) {
                    agg = new int[]{temp, temp, rainPct, wmo};
                    dayAgg.put(ymd, agg);
                } else {
                    if (temp < agg[0]) agg[0] = temp;
                    if (temp > agg[1]) agg[1] = temp;
                    if (rainPct > agg[2]) agg[2] = rainPct;
                    if (wmo > agg[3]) agg[3] = wmo;
                }
            }

            for (Map.Entry<String, int[]> e : dayAgg.entrySet()) {
                if (out.days.size() >= 5) break;
                Day di = new Day();
                int[] a = e.getValue();
                di.minT = a[0];
                di.maxT = a[1];
                di.rainPct = a[2];
                di.wmoCode = a[3];
                di.descText = labelForWmo(di.wmoCode);
                try {
                    Date p = localYmd.parse(e.getKey());
                    if (p != null) {
                        Calendar c = Calendar.getInstance();
                        c.setTime(p);
                        di.dayName = DAYS_ID[c.get(Calendar.DAY_OF_WEEK)];
                        di.dateShort = outDateFmt.format(p);
                    }
                } catch (Throwable ignored) {
                    di.dayName = e.getKey();
                    di.dateShort = "";
                }
                out.days.add(di);
            }
            return out;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String extractMetSymbol(JSONObject data) {
        for (String k : new String[]{"next_1_hours", "next_6_hours", "next_12_hours"}) {
            JSONObject blk = data.optJSONObject(k);
            JSONObject sum = blk != null ? blk.optJSONObject("summary") : null;
            String sym = sum != null ? sum.optString("symbol_code", "") : "";
            if (!sym.isEmpty()) return sym;
        }
        return "cloudy";
    }

    private static double extractMetPrecipMm(JSONObject data) {
        for (String k : new String[]{"next_1_hours", "next_6_hours"}) {
            JSONObject blk = data.optJSONObject(k);
            JSONObject det = blk != null ? blk.optJSONObject("details") : null;
            if (det != null && det.has("precipitation_amount")) {
                return det.optDouble("precipitation_amount", 0.0);
            }
        }
        return 0.0;
    }

    private static int mapBmkgCodeToWmo(int bmkg) {
        if (bmkg == 0) return 0;
        if (bmkg == 1 || bmkg == 2) return 1;
        if (bmkg == 3 || bmkg == 4) return 3;
        if (bmkg == 5 || bmkg == 10 || bmkg == 45) return 45;
        if (bmkg == 60 || bmkg == 61) return 61;
        if (bmkg == 63) return 63;
        if (bmkg == 65 || bmkg == 80) return 65;
        if (bmkg >= 95) return 95;
        return 2;
    }

    private static int mapMetSymbolToWmo(String sym) {
        String s = sym == null ? "" : sym.toLowerCase(Locale.ROOT);
        if (s.contains("thunder")) return 95;
        if (s.contains("heavyrain")) return 65;
        if (s.contains("lightrain")) return 61;
        if (s.contains("rain")) return 63;
        if (s.contains("fog")) return 45;
        if (s.contains("clearsky")) return 0;
        if (s.contains("fair")) return 1;
        if (s.contains("partlycloudy")) return 2;
        return 3;
    }

    private static int estimateRainPctFromWmo(int wmo) {
        if (wmo >= 95) return 90;
        if (wmo >= 65) return 85;
        if (wmo >= 63) return 75;
        if (wmo >= 61) return 60;
        if (wmo >= 51) return 45;
        if (wmo == 3) return 25;
        if (wmo == 2) return 15;
        return 5;
    }

    private static String labelForWmo(int code) {
        if (code == 0) return "Cerah";
        if (code == 1) return "Cerah Berawan";
        if (code == 2) return "Berawan Sebagian";
        if (code == 3) return "Mendung";
        if (code == 45) return "Berkabut";
        if (code >= 51 && code <= 55) return "Gerimis";
        if (code == 61 || code == 80) return "Hujan Ringan";
        if (code == 63 || code == 81) return "Hujan Sedang";
        if (code == 65 || code == 82) return "Hujan Lebat";
        if (code >= 95) return "Hujan Petir";
        return "Berawan";
    }

    private static String httpGet(String urlStr) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(7000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Accept", "application/json");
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
}
